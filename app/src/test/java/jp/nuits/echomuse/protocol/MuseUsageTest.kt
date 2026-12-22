package jp.nuits.echomuse.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class MuseUsageTest {

    // VM 側のスクリプトが書き出す usage.txt と同じ形式。
    private val sample = """
        used_percent=37
        remaining_percent=63
        resets_at_text=Dec 28 at 6:58 AM UTC
        updated_at=2026-12-22T14:23:30+00:00
    """.trimIndent() + "\n"

    @Test
    fun parsesAllFields() {
        val usage = MuseUsageReader.parse(sample)!!
        assertEquals(63, usage.remainingPercent)
        assertEquals(37, usage.usedPercent)
        assertEquals("Dec 28 at 6:58 AM UTC", usage.resetsAtText)
        assertEquals(Instant.parse("2026-12-22T14:23:30Z"), usage.updatedAt)
    }

    @Test
    fun toleratesCrLfSpacesAndUnknownKeys() {
        val usage = MuseUsageReader.parse("extra=1\r\nremaining_percent = 100 \r\nnot a pair\r\n")!!
        assertEquals(100, usage.remainingPercent)
        assertNull(usage.usedPercent)
        assertEquals("", usage.resetsAtText)
        assertNull(usage.updatedAt)
    }

    @Test
    fun rejectsMissingOrInvalidRemaining() {
        assertNull(MuseUsageReader.parse(""))
        assertNull(MuseUsageReader.parse("used_percent=10\n"))
        assertNull(MuseUsageReader.parse("remaining_percent=abc\n"))
        assertNull(MuseUsageReader.parse("remaining_percent=101\n"))
        assertNull(MuseUsageReader.parse("remaining_percent=-1\n"))
    }

    @Test
    fun badTimestampIsIgnored() {
        val usage = MuseUsageReader.parse("remaining_percent=5\nupdated_at=yesterday\n")!!
        assertEquals(5, usage.remainingPercent)
        assertNull(usage.updatedAt)
    }

    @Test
    fun staleOnlyWhenOlderThanLimit() {
        val usage = MuseUsageReader.parse(sample)!!
        val at = usage.updatedAt!!.toEpochMilli()
        assertFalse(usage.isStale(at))
        assertFalse(usage.isStale(at + MuseUsage.STALE_MS))
        assertTrue(usage.isStale(at + MuseUsage.STALE_MS + 1))
        // 更新時刻が無いものは古い扱いにしない。
        assertFalse(MuseUsage(remainingPercent = 50).isStale(Long.MAX_VALUE))
    }
}
