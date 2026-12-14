package com.guardeye.app.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PairingInputTest {

    @Test
    fun parsePairingInput_extractsDeviceIdAndCodeFromQrUri() {
        val uri = DevicePairingRepository.buildPairingUri("dev-123", "AB34CD")
        val parsed = DevicePairingRepository.parsePairingInput(uri)
        assertEquals("dev-123", parsed.deviceId)
        assertEquals("AB34CD", parsed.pairingCode)
    }

    @Test
    fun parsePairingInput_normalizesManualPairingCode() {
        val parsed = DevicePairingRepository.parsePairingInput("  ab34cd ")
        assertNull(parsed.deviceId)
        assertEquals("AB34CD", parsed.pairingCode)
    }
}
