package headlink.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class SpsLevelTest {
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    // SPS/PPS reales del encoder del teléfono a 60 fps (nivel 4.2) y a 30 fps (4.0), 1920x720.
    private val sps60 = hex("0000000167640" + "02aacb403c02dd3501010106d0a1350" + "0000000168ee06f2c0")
    private val sps30 = hex("0000000167640" + "028acb403c02dd3501010106d0a1350" + "0000000168ee06f2c0")

    @Test fun leeNivel() {
        assertEquals(42, VideoEncoder.spsLevel(sps60))
        assertEquals(40, VideoEncoder.spsLevel(sps30))
    }

    @Test fun rebajaA40SoloSiHaceFalta() {
        assertArrayEquals(sps30, VideoEncoder.capLevel(sps60, 40))
        assertEquals(42, VideoEncoder.spsLevel(sps60)) // no toca el original
        assertArrayEquals(sps30, VideoEncoder.capLevel(sps30, 40))
    }

    @Test fun sinSps() {
        val pps = hex("0000000168ee06f2c0")
        assertEquals(null, VideoEncoder.spsLevel(pps))
        assertArrayEquals(pps, VideoEncoder.capLevel(pps, 40))
    }
}
