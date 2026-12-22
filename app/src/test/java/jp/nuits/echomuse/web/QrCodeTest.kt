package jp.nuits.echomuse.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class QrCodeTest {

    @Test
    fun shortTextFitsVersion1() {
        val m = QrCode.encodeText("HELLO")
        assertEquals(21, m.size)
        // Finder pattern (top-left): dark border and center, light ring.
        assertTrue(m[0][0])
        assertTrue(m[0][6])
        assertTrue(m[6][0])
        assertFalse(m[1][1])
        assertTrue(m[3][3])
        // Separator is light.
        assertFalse(m[0][7])
        assertFalse(m[7][0])
        // Timing: even dark, odd light.
        assertTrue(m[6][8])
        assertFalse(m[6][9])
        assertTrue(m[8][6])
        assertFalse(m[9][6])
    }

    @Test
    fun lanUrlUsesVersion3() {
        // 29 bytes: over version 2 capacity (26), within version 3 (42).
        val m = QrCode.encodeText("http://192.168.1.106:18080/")
        assertEquals(29, m.size)
    }

    @Test
    fun capacitiesGrowWithVersion() {
        assertEquals(14, QrCode.byteCapacity(1))
        assertEquals(26, QrCode.byteCapacity(2))
        assertEquals(42, QrCode.byteCapacity(3))
        assertEquals(62, QrCode.byteCapacity(4))
        assertEquals(84, QrCode.byteCapacity(5))
        assertEquals(106, QrCode.byteCapacity(6))
    }

    @Test
    fun tooLongTextThrows() {
        try {
            QrCode.encodeText("a".repeat(107))
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun encodingIsDeterministic() {
        val a = QrCode.encodeText("http://192.168.1.106:18080/")
        val b = QrCode.encodeText("http://192.168.1.106:18080/")
        assertEquals(a.size, b.size)
        for (y in a.indices) {
            assertTrue(a[y].contentEquals(b[y]))
        }
    }

    /** Reads the format information's first copy out of a matrix
     *  and returns the 15-bit value. */
    private fun readFormatBits(m: Array<BooleanArray>): Int {
        fun bitAt(x: Int, y: Int): Int = if (m[y][x]) 1 else 0
        var bits = 0
        for (i in 0..5) bits = bits or (bitAt(8, i) shl i)
        bits = bits or (bitAt(8, 7) shl 6)
        bits = bits or (bitAt(8, 8) shl 7)
        bits = bits or (bitAt(7, 8) shl 8)
        for (i in 9 until 15) bits = bits or (bitAt(14 - i, 8) shl i)
        return bits
    }

    private fun maskApplies(mask: Int, x: Int, y: Int): Boolean = when (mask) {
        0 -> (x + y) % 2 == 0
        1 -> y % 2 == 0
        2 -> x % 3 == 0
        3 -> (x + y) % 3 == 0
        4 -> (x / 3 + y / 2) % 2 == 0
        5 -> (x * y) % 2 + (x * y) % 3 == 0
        6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
        7 -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
        else -> error("mask")
    }

    /** Unmasks and reads the codewords back out of a matrix in
     *  placement order, so the payload bitstream can be checked. */
    private fun readCodewords(m: Array<BooleanArray>, version: Int, mask: Int): ByteArray {
        val isFunction = QrCode.functionModules(version)
        val size = m.size
        val bits = ArrayList<Int>()
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (vert in 0 until size) {
                for (j in 0..1) {
                    val x = right - j
                    val upward = ((right + 1) and 2) == 0
                    val y = if (upward) size - 1 - vert else vert
                    if (!isFunction[y][x]) {
                        var dark = m[y][x]
                        if (maskApplies(mask, x, y)) dark = !dark
                        bits.add(if (dark) 1 else 0)
                    }
                }
            }
            right -= 2
        }
        val out = ByteArray(bits.size / 8)
        for (i in out.indices) {
            var v = 0
            for (k in 0..7) v = (v shl 1) or bits[i * 8 + k]
            out[i] = v.toByte()
        }
        return out
    }

    @Test
    fun payloadRoundTrips() {
        val url = "http://192.168.1.106:18080/"
        val m = QrCode.encodeText(url)
        // Format bits are self-consistent: they equal the BCH word
        // for the mask they declare, and the level bits are M (00).
        val format = readFormatBits(m)
        val declared = (format xor 0x5412) ushr 10
        val mask = declared and 0b111
        assertEquals(0, declared ushr 3)
        assertEquals(QrCode.formatBits(mask), format)
        // Single-block versions here: the data codewords lead the
        // interleaved stream, so the payload can be read directly.
        val codewords = readCodewords(m, 3, mask)
        val payload = url.toByteArray(Charsets.UTF_8)
        // Mode (0100) + 8-bit length + payload, at bit level.
        val bits = ArrayList<Int>()
        for (b in codewords) for (i in 7 downTo 0) bits.add((b.toInt() ushr i) and 1)
        assertEquals(listOf(0, 1, 0, 0), bits.subList(0, 4))
        var len = 0
        for (i in 4 until 12) len = (len shl 1) or bits[i]
        assertEquals(payload.size, len)
        for (j in payload.indices) {
            var v = 0
            for (i in 0..7) v = (v shl 1) or bits[12 + j * 8 + i]
            assertEquals(payload[j].toInt() and 0xFF, v)
        }
        // After the terminator and alignment, pad bytes alternate
        // 0xEC, 0x11 up to the data capacity (44 codewords for V3).
        val usedBytes = (12 + payload.size * 8 + 4 + 7) / 8
        for (i in usedBytes until 44) {
            val expected = if ((i - usedBytes) % 2 == 0) 0xEC else 0x11
            assertEquals(expected, codewords[i].toInt() and 0xFF)
        }
    }
}
