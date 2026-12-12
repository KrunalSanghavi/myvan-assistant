package io.github.krunalsanghavi.myvan.core.obd

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ElmCodecTest {
    // #91: every ELM327 bus or adapter error counts towards stopping, like a timeout.
    @Test
    fun busFaults() {
        for (r in listOf("CAN ERROR", "BUS BUSY", "BUFFER FULL", "BUS ERROR", "<DATA ERROR", "7E8 03 41 0C <RX ERROR",
            "FB ERROR", "ERR94", "LV RESET", "can error")) {
            assertTrue(ElmCodec.isBusFault(r), r)
        }
        for (r in listOf("410C1AF8", "NO DATA", "OK", "ELM327 v1.5", "12.6V", "?")) assertFalse(ElmCodec.isBusFault(r), r)
    }
}
