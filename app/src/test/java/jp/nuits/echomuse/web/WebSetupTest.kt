package jp.nuits.echomuse.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebSetupTest {

    private var now = 1_000_000L
    private var tokenSeq = 0
    private var stored = "https://calendar.example.com/secret/basic.ics"
    private var savedText: String? = null

    private fun newCore(pin: String = "012345"): WebSetupCore {
        tokenSeq = 0
        savedText = null
        val session = WebSetupSession.forTest(
            pin = pin,
            formToken = "formtok",
            expiresAtMs = now + WebSetupPolicy.SESSION_MS,
        )
        return WebSetupCore(
            session = session,
            nowMs = { now },
            currentUrlsText = { stored },
            saveUrls = { text -> savedText = text; true },
            newToken = { "tok${++tokenSeq}" },
        )
    }

    private fun authenticate(core: WebSetupCore) {
        val resp = core.handle("POST", "/auth", mapOf("token" to "formtok", "pin" to "012345"))
        assertEquals(200, resp.status)
        assertTrue(core.session.authenticated)
    }

    @Test
    fun pinFormDoesNotLeakStoredAddresses() {
        val core = newCore()
        val resp = core.handle("GET", "/", emptyMap())
        assertEquals(200, resp.status)
        assertTrue(resp.html.contains("name=\"pin\""))
        assertTrue(resp.html.contains("value=\"formtok\""))
        // The stored ICS addresses are secrets: they must not be
        // served before PIN authentication.
        assertFalse(resp.html.contains("calendar.example.com"))
    }

    @Test
    fun authRejectsForgedFormTokenWithoutCountingPin() {
        val core = newCore()
        val resp = core.handle("POST", "/auth", mapOf("token" to "forged", "pin" to "012345"))
        assertEquals(403, resp.status)
        assertFalse(core.session.authenticated)
        assertEquals(0, core.session.pinAttempts)
    }

    @Test
    fun wrongPinsAreCountedAndSessionDiesAtLimit() {
        val core = newCore()
        repeat(WebSetupPolicy.MAX_PIN_ATTEMPTS - 1) {
            val resp = core.handle("POST", "/auth", mapOf("token" to "formtok", "pin" to "999999"))
            assertEquals(200, resp.status)
            assertTrue(resp.html.contains("PINが違います"))
            assertFalse(core.session.closed)
        }
        val last = core.handle("POST", "/auth", mapOf("token" to "formtok", "pin" to "999999"))
        assertEquals(403, last.status)
        assertTrue(core.session.closed)
        assertEquals("attempts", core.session.closeReason)
        val after = core.handle("GET", "/", emptyMap())
        assertEquals(410, after.status)
    }

    @Test
    fun editorEscapesStoredText() {
        stored = "https://example.com/\"><script>alert(1)</script>"
        val core = newCore()
        authenticate(core)
        val resp = core.handle("GET", "/", emptyMap())
        assertEquals(200, resp.status)
        assertFalse(resp.html.contains("<script>alert"))
        assertTrue(resp.html.contains("&lt;script&gt;"))
    }

    @Test
    fun saveRequiresAuthentication() {
        val core = newCore()
        val resp = core.handle(
            "POST", "/save",
            mapOf("token" to "whatever", "urls" to "https://example.com/a.ics"),
        )
        assertEquals(403, resp.status)
        assertEquals(null, savedText)
    }

    @Test
    fun saveRejectsWrongToken() {
        val core = newCore()
        authenticate(core)
        val resp = core.handle(
            "POST", "/save",
            mapOf("token" to "forged", "urls" to "https://example.com/a.ics"),
        )
        assertEquals(403, resp.status)
        assertEquals(null, savedText)
        assertFalse(core.session.closed)
    }

    @Test
    fun saveValidationErrorStaysOpenAndRotatesToken() {
        val core = newCore()
        authenticate(core)
        val token = core.session.saveToken!!
        val resp = core.handle(
            "POST", "/save",
            mapOf("token" to token, "urls" to "http://example.com/a.ics"),
        )
        assertEquals(200, resp.status)
        assertTrue(resp.html.contains("https のアドレスだけ使えます"))
        assertFalse(core.session.closed)
        assertEquals(null, savedText)
        // The token was single-use: replaying it must fail.
        val replay = core.handle(
            "POST", "/save",
            mapOf("token" to token, "urls" to "https://example.com/a.ics"),
        )
        assertEquals(403, replay.status)
    }

    @Test
    fun submittedScriptIsEscapedOnErrorPage() {
        val core = newCore()
        authenticate(core)
        val evil = "https://example.com/\"><script>alert(1)</script>"
        val resp = core.handle(
            "POST", "/save",
            mapOf("token" to core.session.saveToken!!, "urls" to evil),
        )
        assertEquals(200, resp.status)
        assertFalse(resp.html.contains("<script>alert"))
        assertTrue(resp.html.contains("&lt;script&gt;"))
        assertEquals(null, savedText)
    }

    @Test
    fun successfulSaveClosesSession() {
        val core = newCore()
        authenticate(core)
        val resp = core.handle(
            "POST", "/save",
            mapOf(
                "token" to core.session.saveToken!!,
                "urls" to "https://example.com/a.ics\nhttps://example.org/b.ics",
            ),
        )
        assertEquals(200, resp.status)
        assertTrue(resp.html.contains("保存しました"))
        assertEquals("https://example.com/a.ics\nhttps://example.org/b.ics", savedText)
        assertTrue(core.session.closed)
        assertEquals("saved", core.session.closeReason)
        assertEquals(2, core.session.savedFeedCount)
        val after = core.handle("GET", "/", emptyMap())
        assertEquals(410, after.status)
    }

    @Test
    fun expiredSessionIsClosed() {
        val core = newCore()
        now += WebSetupPolicy.SESSION_MS + 1
        val resp = core.handle("GET", "/", emptyMap())
        assertEquals(410, resp.status)
        assertTrue(core.session.closed)
        assertEquals("expired", core.session.closeReason)
    }

    @Test
    fun unknownPathsAndMethods() {
        val core = newCore()
        assertEquals(404, core.handle("GET", "/admin", emptyMap()).status)
        assertEquals(404, core.handle("POST", "/", emptyMap()).status)
        assertEquals(405, core.handle("DELETE", "/", emptyMap()).status)
    }

    @Test
    fun escapeHtmlEscapesMarkup() {
        assertEquals(
            "&lt;script&gt;alert(&quot;x&quot;)&lt;/script&gt; &amp; &#39;",
            escapeHtml("<script>alert(\"x\")</script> & '"),
        )
        assertEquals("plain", escapeHtml("plain"))
    }

    @Test
    fun formDecodingHandlesPercentPlusAndUtf8() {
        val form = parseFormUrlEncoded(
            "pin=012345&urls=https%3A%2F%2Fexample.com%2Fa.ics%0Ahttps%3A%2F%2Fb.example%2Fx+y&empty=&noval",
        )
        assertEquals("012345", form["pin"])
        assertEquals("https://example.com/a.ics\nhttps://b.example/x y", form["urls"])
        assertEquals("", form["empty"])
        assertEquals("", form["noval"])
        // A malformed % sequence stays literal instead of throwing.
        assertEquals("100%", parseFormUrlEncoded("a=100%")["a"])
        assertEquals("%zz", parseFormUrlEncoded("a=%zz")["a"])
    }

    @Test
    fun lanIpPickingPrefersWlanAndSkipsPublic() {
        assertEquals(
            "192.168.1.6",
            pickLanIpv4(listOf("eth0" to "192.168.1.5", "wlan0" to "192.168.1.6")),
        )
        assertEquals(
            "192.168.1.5",
            pickLanIpv4(listOf("lo" to "127.0.0.1", "eth0" to "192.168.1.5")),
        )
        assertEquals(null, pickLanIpv4(listOf("eth0" to "8.8.8.8")))
        assertEquals(null, pickLanIpv4(emptyList()))
    }

    @Test
    fun responseHeadCarriesSecurityHeaders() {
        val head = webResponseHead(200, "OK", 42)
        assertTrue(head.startsWith("HTTP/1.1 200 OK\r\n"))
        assertTrue(head.contains("Content-Length: 42\r\n"))
        assertTrue(head.contains("Content-Security-Policy: default-src 'none'"))
        assertTrue(head.contains("form-action 'self'"))
        assertTrue(head.contains("X-Content-Type-Options: nosniff"))
        assertTrue(head.contains("Cache-Control: no-store"))
    }
}
