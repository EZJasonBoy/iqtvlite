package com.cjlhll.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AvcFieldTimingTest {
    // Parameter sets from the 1080i and progressive control streams. No picture data.
    private val interlaced = "67640029ac2b403c0223ef011000003e80000c350e00000301ee6200002b4626ef2e0f8e1350"
    private val progressive = "67640028ac2cac0780227e5c04400000fa000030d438000007270c0000a0669bbcb83e386270"
    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun readsFramePairsRatherThanFieldsWithEitherStartCode() {
        for (prefix in listOf("000001", "00000001")) {
            assertEquals(25f, AvcFieldTiming.readSps(bytes(prefix + interlaced)))
            val ntsc = interlaced.replace("003e80000c350", "003e90000ea60")
            assertEquals(30000f / 1001, AvcFieldTiming.readSps(bytes(prefix + ntsc))!!, 0.001f)
        }
    }

    @Test fun progressiveAndNonSpsHaveNoOverride() {
        assertNull(AvcFieldTiming.readSps(bytes("000001" + progressive)))
        assertNull(AvcFieldTiming.readSps(bytes("0000000168" + interlaced.drop(2))))
        assertNull(AvcFieldTiming.readSps(bytes(interlaced)))
    }

    @Test fun ignoreUnavailableOrVariableTiming() {
        val nal = bytes("000001" + interlaced)
        for (size in 0..22) assertNull("size=$size", AvcFieldTiming.readSps(nal.copyOf(size)))
        assertNull(AvcFieldTiming.readSps(bytes("000001" + interlaced.replace("c350e0", "c35060"))))
    }
}
