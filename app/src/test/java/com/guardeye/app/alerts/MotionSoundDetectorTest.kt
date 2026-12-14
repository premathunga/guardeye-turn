package com.guardeye.app.alerts

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionSoundDetectorTest {

    @Test
    fun processLumaFrame_triggersOnMotionAndRespectsCooldown() {
        var now = 100_000L
        val detector = MotionSoundDetector(
            motionPixelDeltaThreshold = 20,
            motionChangedRatioThreshold = 0.25,
            cooldownMillis = 30_000L,
            timeProvider = { now }
        )

        val baseline = ByteArray(32) { 20 }
        val moved = ByteArray(32) { if (it < 16) 100 else 20 }

        assertFalse(detector.processLumaFrame(baseline, sampleStride = 1))
        assertTrue(detector.processLumaFrame(moved, sampleStride = 1))

        // Immediate follow-up change is throttled by cooldown
        now += 5_000L
        assertFalse(detector.processLumaFrame(baseline, sampleStride = 1))

        // After cooldown expires, motion triggers again
        now += 30_000L
        assertTrue(detector.processLumaFrame(moved, sampleStride = 1))
    }

    @Test
    fun processPcm16Audio_triggersOnLoudSoundAndRespectsCooldown() {
        var now = 100_000L
        val detector = MotionSoundDetector(
            soundRmsThreshold = 1000.0,
            cooldownMillis = 30_000L,
            timeProvider = { now }
        )

        val quiet = ShortArray(16) { 50 }
        val loud = ShortArray(16) { 5000 }

        assertFalse(detector.processPcm16Audio(quiet))
        assertTrue(detector.processPcm16Audio(loud))

        now += 10_000L
        assertFalse(detector.processPcm16Audio(loud))

        now += 30_000L
        assertTrue(detector.processPcm16Audio(loud))
    }
}
