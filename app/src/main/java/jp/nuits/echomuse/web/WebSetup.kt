package jp.nuits.echomuse.web

import jp.nuits.echomuse.board.IcsFeedPolicy
import jp.nuits.echomuse.board.IcsUrlReject
import jp.nuits.echomuse.board.IcsUrlsValidation
import jp.nuits.echomuse.board.ipv4LiteralBytes
import jp.nuits.echomuse.board.isPublicIpBytes
import jp.nuits.echomuse.board.isPublicInetAddress
import jp.nuits.echomuse.board.validateCalendarUrlsText
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The web setup page: a tiny, short-lived HTTP server the device
 * itself hosts on the home LAN so the user can paste the standby
 * calendar's ICS addresses from a phone or PC browser instead of
 * typing them on the device. It exists only while the settings
 * screen's Web設定ページ is open, and the device screen shows the
 * PIN, a QR code and the access URL for that one session.
 *
 * Security shape (the page is an input path for secret URLs, so
 * it is treated as hostile-input surface):
 * - The session lasts at most SESSION_MS and is started only
 *   from the on-device settings screen; the standby screen never
 *   shows the PIN.
 * - A fresh 6-digit PIN per session gates the form; wrong PINs
 *   are counted and the session dies at MAX_PIN_ATTEMPTS. The QR
 *   code carries the URL only, never the PIN.
 * - Each form carries a random session token (CSRF); the save
 *   form's token is issued only after PIN authentication, is
 *   rotated on every render, and is single-use. Saving works
 *   only via POST, and a successful save closes the session.
 * - The stored addresses are never served before authentication:
 *   the PIN form does not contain them.
 * - Responses forbid scripts and framing (CSP default-src
 *   'none', nosniff, no-store); every value reflected into the
 *   HTML is escaped; the page loads no external resource and
 *   contains no script at all.
 * - Saving goes through the same IcsFeedPolicy validation as the
 *   settings dialog and the adb receiver (validateCalendarUrlsText
 *   + EchoMuseRuntime.setCalendarIcsUrls), so no surface can
 *   store an address the policy rejects.
 * - The socket accepts only LAN (non-public) source addresses.
 *
 * The request-handling core (WebSetupCore) is pure and unit
 * tested; WebSetupServer is the thin socket shell around it.
 */

object WebSetupPolicy {
    /** Fixed listen port, so the URL shown on the device is the
     *  same every session: http://<device-lan-ip>:18080/ */
    const val PORT = 18080

    /** A session lives at most this long (5 minutes). */
    const val SESSION_MS = 300_000L

    /** Wrong PIN entries tolerated before the session dies. */
    const val MAX_PIN_ATTEMPTS = 5

    /** Request body cap (the ICS text itself is capped at 8000
     *  characters by IcsFeedPolicy; this leaves form overhead). */
    const val MAX_REQUEST_BYTES = 32_768
    const val MAX_HEADER_BYTES = 8_192
}

/** Escapes a string for inclusion in the served HTML. Applied to
 *  every value the pages reflect (submitted text, stored text). */
fun escapeHtml(s: String): String {
    val sb = StringBuilder(s.length + 16)
    for (c in s) {
        when (c) {
            '&' -> sb.append("&amp;")
            '<' -> sb.append("&lt;")
            '>' -> sb.append("&gt;")
            '"' -> sb.append("&quot;")
            '\'' -> sb.append("&#39;")
            else -> sb.append(c)
        }
    }
    return sb.toString()
}

/** Decodes one application/x-www-form-urlencoded component
 *  (%XX as UTF-8 bytes, '+' as space; a malformed % is literal). */
internal fun formDecode(s: String): String {
    val bytes = ArrayList<Byte>()
    var i = 0
    while (i < s.length) {
        val c = s[i]
        when {
            c == '+' -> bytes.add(0x20)
            c == '%' && i + 2 < s.length -> {
                val hex = s.substring(i + 1, i + 3)
                val v = hex.toIntOrNull(16)
                if (v != null) {
                    bytes.add(v.toByte())
                    i += 2
                } else {
                    for (b in c.toString().toByteArray(Charsets.UTF_8)) bytes.add(b)
                }
            }
            else -> for (b in c.toString().toByteArray(Charsets.UTF_8)) bytes.add(b)
        }
        i++
    }
    return bytes.toByteArray().toString(Charsets.UTF_8)
}

/** Parses a form-urlencoded request body into name/value pairs. */
fun parseFormUrlEncoded(body: String): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    if (body.isEmpty()) return out
    for (pair in body.split('&')) {
        if (pair.isEmpty()) continue
        val eq = pair.indexOf('=')
        if (eq < 0) {
            out[formDecode(pair)] = ""
        } else {
            out[formDecode(pair.substring(0, eq))] = formDecode(pair.substring(eq + 1))
        }
    }
    return out
}

/** Constant-time string comparison for PINs and tokens. */
internal fun tokensEqual(a: String, b: String): Boolean =
    MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

/** Japanese explanation of an ICS policy rejection, for display
 *  on the web form (the same wording as the settings dialog). */
fun icsRejectMessage(reason: IcsUrlReject): String = when (reason) {
    IcsUrlReject.NOT_HTTPS -> "https のアドレスだけ使えます"
    IcsUrlReject.HAS_USER_INFO -> "認証情報を含むアドレスは使えません"
    IcsUrlReject.MALFORMED -> "アドレスの形式が正しくありません"
    IcsUrlReject.NON_PUBLIC_HOST -> "プライベートなアドレスは使えません"
    IcsUrlReject.TOO_MANY_LINES -> "最大 ${IcsFeedPolicy.MAX_URL_LINES} 件までです"
    IcsUrlReject.LINE_TOO_LONG -> "1件は ${IcsFeedPolicy.MAX_URL_LINE_CHARS} 文字までです"
    IcsUrlReject.TOTAL_TOO_LONG -> "合計 ${IcsFeedPolicy.MAX_URL_TOTAL_CHARS} 文字までです"
}

/**
 * Picks the device's LAN IPv4 address from (interface name,
 * address) candidates: a wlan interface wins, loopback and
 * public addresses are never used (the page is LAN-only).
 */
fun pickLanIpv4(candidates: List<Pair<String, String>>): String? {
    val usable = candidates.filter { (_, addr) ->
        val bytes = ipv4LiteralBytes(addr) ?: return@filter false
        !isPublicIpBytes(bytes) && !addr.startsWith("127.") && addr != "0.0.0.0"
    }
    return usable.firstOrNull { (name, _) -> name.startsWith("wlan") }?.second
        ?: usable.firstOrNull()?.second
}

/** One web setup session: PIN, form token, expiry, attempt and
 *  lifecycle state. Created by the runtime when the user opens
 *  the Web設定ページ on the device. */
class WebSetupSession private constructor(
    val pin: String,
    val formToken: String,
    val expiresAtMs: Long,
) {
    var pinAttempts: Int = 0
        private set
    var authenticated: Boolean = false
        private set
    var saveToken: String? = null
        private set
    var closed: Boolean = false
        private set
    var closeReason: String = ""
        private set
    var savedFeedCount: Int = -1
        private set

    fun recordPinFailure(): Int {
        pinAttempts++
        return pinAttempts
    }

    fun markAuthenticated(newSaveToken: String) {
        authenticated = true
        saveToken = newSaveToken
    }

    fun rotateSaveToken(newSaveToken: String) {
        saveToken = newSaveToken
    }

    fun markSaved(feedCount: Int) {
        savedFeedCount = feedCount
        close("saved")
    }

    fun close(reason: String) {
        if (!closed) {
            closed = true
            closeReason = reason
        }
    }

    companion object {
        private val random = SecureRandom()

        internal fun randomToken(): String {
            val bytes = ByteArray(16)
            random.nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        }

        fun create(nowMs: Long, ttlMs: Long = WebSetupPolicy.SESSION_MS): WebSetupSession =
            WebSetupSession(
                pin = "%06d".format(random.nextInt(1_000_000)),
                formToken = randomToken(),
                expiresAtMs = nowMs + ttlMs,
            )

        /** For tests: a session with a known PIN and token. */
        fun forTest(pin: String, formToken: String, expiresAtMs: Long): WebSetupSession =
            WebSetupSession(pin, formToken, expiresAtMs)
    }
}

/** A response produced by WebSetupCore: HTTP status + HTML body.
 *  The socket layer adds the transport and security headers. */
data class WebHttpResponse(
    val status: Int,
    val reason: String,
    val html: String,
)

/**
 * The pure request handler of the web setup page. [saveUrls]
 * persists a validated address list (the runtime's setter,
 * which re-validates); [currentUrlsText] supplies the stored
 * addresses for the post-authentication editor.
 */
class WebSetupCore(
    val session: WebSetupSession,
    private val nowMs: () -> Long,
    private val currentUrlsText: () -> String,
    private val saveUrls: (String) -> Boolean,
    private val newToken: () -> String = { WebSetupSession.randomToken() },
) {
    val expiresAtMs: Long get() = session.expiresAtMs

    fun handle(method: String, path: String, form: Map<String, String>): WebHttpResponse {
        if (session.closed) {
            return page(410, "Gone", noticePage("この設定ページは終了しました", "端末の設定画面から開き直してください。"))
        }
        if (nowMs() >= session.expiresAtMs) {
            session.close("expired")
            return page(410, "Gone", noticePage("制限時間が過ぎました", "端末の設定画面から開き直してください。"))
        }
        return when {
            method == "GET" && path == "/" ->
                if (session.authenticated) {
                    page(200, "OK", editPage(error = null, prefill = currentUrlsText()))
                } else {
                    page(200, "OK", pinPage(error = null))
                }
            method == "POST" && path == "/auth" -> handleAuth(form)
            method == "POST" && path == "/save" -> handleSave(form)
            method == "GET" || method == "POST" ->
                page(404, "Not Found", noticePage("ページがありません", ""))
            else ->
                page(405, "Method Not Allowed", noticePage("この方法は使えません", ""))
        }
    }

    private fun handleAuth(form: Map<String, String>): WebHttpResponse {
        val token = form["token"] ?: ""
        if (!tokensEqual(token, session.formToken)) {
            // The form did not come from the page we served (or is
            // stale). The PIN is not even evaluated without it.
            return page(403, "Forbidden", noticePage("フォームが無効です", "開き直してください。"))
        }
        val pin = form["pin"] ?: ""
        if (!tokensEqual(pin, session.pin)) {
            val attempts = session.recordPinFailure()
            if (attempts >= WebSetupPolicy.MAX_PIN_ATTEMPTS) {
                session.close("attempts")
                return page(
                    403, "Forbidden",
                    noticePage("PINの試行回数の上限に達しました", "端末の設定画面から開き直してください。"),
                )
            }
            val left = WebSetupPolicy.MAX_PIN_ATTEMPTS - attempts
            return page(200, "OK", pinPage(error = "PINが違います（あと${left}回）"))
        }
        session.markAuthenticated(newToken())
        return page(200, "OK", editPage(error = null, prefill = currentUrlsText()))
    }

    private fun handleSave(form: Map<String, String>): WebHttpResponse {
        if (!session.authenticated) {
            return page(403, "Forbidden", noticePage("先にPINを入力してください", ""))
        }
        val expected = session.saveToken
        val token = form["token"] ?: ""
        if (expected == null || !tokensEqual(token, expected)) {
            return page(403, "Forbidden", noticePage("フォームが無効です", "開き直してください。"))
        }
        val text = form["urls"] ?: ""
        return when (val v = validateCalendarUrlsText(text)) {
            is IcsUrlsValidation.Ng ->
                page(200, "OK", editPage(error = icsRejectMessage(v.reason), prefill = text))
            is IcsUrlsValidation.Ok -> {
                if (saveUrls(text)) {
                    session.markSaved(v.urls.size)
                    page(
                        200, "OK",
                        noticePage("保存しました", "予定カレンダーのアドレスを ${v.urls.size} 件に更新しました。このページは閉じられます。"),
                    )
                } else {
                    page(200, "OK", editPage(error = "保存できませんでした", prefill = text))
                }
            }
        }
    }

    /** Renders the edit page with a fresh single-use save token. */
    private fun editPage(error: String?, prefill: String): String {
        val token = newToken()
        session.rotateSaveToken(token)
        return buildPage(
            "予定カレンダー (ICS) の設定",
            """
            ${error?.let { "<p class=\"err\">${escapeHtml(it)}</p>" } ?: ""}
            <form method="post" action="/save">
            <input type="hidden" name="token" value="${escapeHtml(token)}">
            <p>表示したいカレンダーのICSアドレスを、1行に1つ貼ってください（httpsのみ、最大${IcsFeedPolicy.MAX_URL_LINES}件、1件${IcsFeedPolicy.MAX_URL_LINE_CHARS}文字・合計${IcsFeedPolicy.MAX_URL_TOTAL_CHARS}文字まで）。保存すると現在の登録は上書きされます。</p>
            <textarea name="urls" rows="8" cols="60">${escapeHtml(prefill)}</textarea>
            <p><button type="submit">保存する</button></p>
            </form>
            """.trimIndent(),
        )
    }

    private fun pinPage(error: String?): String = buildPage(
        "Web設定ページ",
        """
        ${error?.let { "<p class=\"err\">${escapeHtml(it)}</p>" } ?: ""}
        <form method="post" action="/auth">
        <input type="hidden" name="token" value="${escapeHtml(session.formToken)}">
        <p>端末の画面に表示されている6桁のPINを入力してください。</p>
        <p><input name="pin" type="text" inputmode="numeric" autocomplete="off" size="8" maxlength="6"></p>
        <p><button type="submit">次へ</button></p>
        </form>
        """.trimIndent(),
    )

    private fun noticePage(title: String, body: String): String =
        buildPage(title, "<p>${escapeHtml(body)}</p>")

    private fun buildPage(title: String, bodyHtml: String): String = """
        <!DOCTYPE html>
        <html lang="ja">
        <head>
        <meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>${escapeHtml(title)}</title>
        <style>
        body { font-family: sans-serif; margin: 2em auto; max-width: 40em; padding: 0 1em; }
        textarea { width: 100%; box-sizing: border-box; }
        .err { color: #b00020; font-weight: bold; }
        button { font-size: 1.1em; padding: 0.4em 1.2em; }
        input { font-size: 1.2em; }
        </style>
        </head>
        <body>
        <h1>${escapeHtml(title)}</h1>
        $bodyHtml
        </body>
        </html>
    """.trimIndent()

    private fun page(status: Int, reason: String, html: String): WebHttpResponse =
        WebHttpResponse(status, reason, html)
}

/** The response head (status line + headers) for one response.
 *  Every response carries the same security headers: scripts
 *  and framing are forbidden, MIME sniffing is off, and nothing
 *  is cached. */
internal fun webResponseHead(status: Int, reason: String, bodyBytes: Int): String = buildString {
    append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
    append("Content-Type: text/html; charset=utf-8\r\n")
    append("Content-Length: ").append(bodyBytes).append("\r\n")
    append("Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'\r\n")
    append("X-Content-Type-Options: nosniff\r\n")
    append("X-Frame-Options: DENY\r\n")
    append("Referrer-Policy: no-referrer\r\n")
    append("Cache-Control: no-store\r\n")
    append("Connection: close\r\n")
    append("\r\n")
}

/**
 * The socket shell around WebSetupCore: listens on the fixed
 * port until the session closes (saved / expired / attempts /
 * stopped) and serves one connection at a time. Only LAN
 * (non-public) source addresses are accepted. [onClosed] runs
 * once, on the server thread, with the session's close reason.
 */
class WebSetupServer(
    private val core: WebSetupCore,
    private val port: Int = WebSetupPolicy.PORT,
    private val onClosed: (String) -> Unit,
) {
    @Volatile
    private var running = false
    private var socket: ServerSocket? = null
    private var thread: Thread? = null

    fun start() {
        if (thread != null) return
        running = true
        thread = Thread({ runLoop() }, "WebSetupServer").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running = false
        try {
            socket?.close()
        } catch (_: Exception) {
        }
    }

    private fun runLoop() {
        var reason = "stopped"
        try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(port))
            ss.soTimeout = 500
            socket = ss
            try {
                while (running && !core.session.closed &&
                    System.currentTimeMillis() < core.session.expiresAtMs
                ) {
                    val client = try {
                        ss.accept()
                    } catch (e: SocketTimeoutException) {
                        continue
                    } catch (e: Exception) {
                        break
                    }
                    try {
                        handleClient(client)
                    } catch (e: Exception) {
                        // A broken client must not kill the session.
                    } finally {
                        try {
                            client.close()
                        } catch (_: Exception) {
                        }
                    }
                }
            } finally {
                try {
                    ss.close()
                } catch (_: Exception) {
                }
            }
            reason = core.session.closeReason.ifEmpty {
                if (System.currentTimeMillis() >= core.session.expiresAtMs) "expired" else "stopped"
            }
        } catch (e: Exception) {
            reason = "error"
        } finally {
            running = false
            socket = null
            onClosed(reason)
        }
    }

    private fun handleClient(client: java.net.Socket) {
        client.soTimeout = 10_000
        // LAN only: a public source address is never a legitimate
        // user of this page (the device sits behind the home NAT).
        val remote = client.inetAddress
        if (remote != null && isPublicInetAddress(remote)) return
        val input = client.getInputStream()
        val output = client.getOutputStream()
        val request = readRequest(input) ?: return
        val form = if (request.method == "POST") {
            parseFormUrlEncoded(request.body)
        } else {
            emptyMap()
        }
        val response = core.handle(request.method, request.path, form)
        writeResponse(output, response)
    }

    private data class RawRequest(
        val method: String,
        val path: String,
        val body: String,
    )

    private fun readRequest(input: InputStream): RawRequest? {
        // Read the header block byte by byte up to CRLFCRLF.
        val header = ArrayList<Byte>()
        var matched = 0
        val terminator = byteArrayOf(13, 10, 13, 10)
        while (header.size < WebSetupPolicy.MAX_HEADER_BYTES) {
            val b = input.read()
            if (b < 0) return null
            header.add(b.toByte())
            matched = if (b.toByte() == terminator[matched]) matched + 1 else 0
            if (matched == 4) break
        }
        if (matched != 4) return null
        val headerText = header.toByteArray().toString(Charsets.US_ASCII)
        val lines = headerText.split("\r\n")
        val requestParts = lines[0].split(' ')
        if (requestParts.size < 2) return null
        val method = requestParts[0].uppercase()
        val path = requestParts[1].substringBefore('?')
        var contentLength = 0
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon > 0 && line.substring(0, colon).trim().equals("Content-Length", ignoreCase = true)) {
                contentLength = line.substring(colon + 1).trim().toIntOrNull() ?: 0
            }
        }
        if (contentLength < 0 || contentLength > WebSetupPolicy.MAX_REQUEST_BYTES) return null
        val bodyBytes = ByteArray(contentLength)
        var read = 0
        while (read < contentLength) {
            val n = input.read(bodyBytes, read, contentLength - read)
            if (n < 0) return null
            read += n
        }
        return RawRequest(method, path, bodyBytes.toString(Charsets.UTF_8))
    }

    private fun writeResponse(output: OutputStream, response: WebHttpResponse) {
        val body = response.html.toByteArray(Charsets.UTF_8)
        output.write(webResponseHead(response.status, response.reason, body.size).toByteArray(Charsets.US_ASCII))
        output.write(body)
        output.flush()
    }
}
