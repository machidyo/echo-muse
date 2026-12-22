package jp.nuits.echomuse.protocol

import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

/**
 * Muse の週間利用枠の残量。VM 側のスクリプトが 15 分ごとに
 * ~/workspace/gadgets/usage/usage.txt へ key=value 形式で書き出したものを読む。
 */
data class MuseUsage(
    val remainingPercent: Int,
    val usedPercent: Int? = null,
    val resetsAtText: String = "",
    val updatedAt: Instant? = null,
) {
    /** 書き出しが止まっている（[staleMs] より古い）かどうか。更新時刻が無い場合は古い扱いにしない。 */
    fun isStale(nowMs: Long, staleMs: Long = STALE_MS): Boolean {
        val at = updatedAt ?: return false
        return nowMs - at.toEpochMilli() > staleMs
    }

    companion object {
        /** VM 側は 15 分ごとに更新するので、1 時間更新が無ければ古いとみなす。 */
        const val STALE_MS: Long = 60 * 60_000L
    }
}

object MuseUsageReader {
    /** VM のホームからの相対パス。読むのはこの 1 ファイルだけ。 */
    const val USAGE_FILE = "workspace/gadgets/usage/usage.txt"

    // 公式 SDK（esp32/components/muse_apps/muse_apps_vm.c）と同じ読み方:
    // デーモンの GET /fs/raw/<ホームからの相対パス> を Range 付きで呼ぶ。
    private const val RAW_PREFIX = "/fs/raw/"
    private const val APP_ID = "hatch-web"
    private const val MAX_BYTES = 4096

    /** usage.txt の中身を解析する。remaining_percent が 0〜100 の整数で読めなければ null。 */
    fun parse(text: String): MuseUsage? {
        val values = HashMap<String, String>()
        for (line in text.lineSequence()) {
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            values[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
        }
        val remaining = values["remaining_percent"]?.toIntOrNull()?.takeIf { it in 0..100 } ?: return null
        return MuseUsage(
            remainingPercent = remaining,
            usedPercent = values["used_percent"]?.toIntOrNull()?.takeIf { it in 0..100 },
            resetsAtText = values["resets_at_text"].orEmpty(),
            updatedAt = values["updated_at"]?.let {
                try {
                    OffsetDateTime.parse(it).toInstant()
                } catch (_: Exception) {
                    null
                }
            },
        )
    }

    /** 取得結果。[usage] が null のときは [detail] に理由（HTTP ステータスなど）が入る。 */
    data class Result(val usage: MuseUsage?, val detail: String)

    suspend fun fetch(session: LinkSession): Result {
        val headers = listOf(
            NoiseHeader("x-request-id", UUID.randomUUID().toString()),
            NoiseHeader("x-app-id", APP_ID),
            NoiseHeader("Range", "bytes=0-${MAX_BYTES - 1}"),
        )
        val (status, body) = try {
            session.request("GET", RAW_PREFIX + USAGE_FILE, ByteArray(0), headers, NoiseServiceType.DAEMON, 15_000L)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result(null, "request failed: ${e.javaClass.simpleName}")
        }
        if (status != 200 && status != 206) return Result(null, "http=$status")
        if (body.size > MAX_BYTES) return Result(null, "too large: ${body.size} bytes")
        val usage = parse(String(body, Charsets.UTF_8)) ?: return Result(null, "unparsable (${body.size} bytes)")
        return Result(usage, "ok")
    }
}
