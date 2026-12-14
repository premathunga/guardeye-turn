package com.guardeye.app.alerts

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Lightweight on-device motion and sound detector with cooldown throttling
 * to avoid flooding FCM alerts.
 */
class MotionSoundDetector(
    private val motionPixelDeltaThreshold: Int = 28,
    private val motionChangedRatioThreshold: Double = 0.08,
    private val soundRmsThreshold: Double = 2200.0,
    private val cooldownMillis: Long = 30_000L,
    private val timeProvider: () -> Long = { System.currentTimeMillis() }
) {
    private var previousLumaSample: ByteArray? = null
    private var lastMotionAlertMillis: Long = 0L
    private var lastSoundAlertMillis: Long = 0L

    fun processLumaFrame(lumaBytes: ByteArray, sampleStride: Int = 8): Boolean {
        if (lumaBytes.isEmpty() || sampleStride <= 0) return false

        val sampledSize = (lumaBytes.size + sampleStride - 1) / sampleStride
        val current = ByteArray(sampledSize)
        var outIndex = 0
        var i = 0
        while (i < lumaBytes.size) {
            current[outIndex++] = lumaBytes[i]
            i += sampleStride
        }

        val previous = previousLumaSample
        previousLumaSample = current
        if (previous == null || previous.size != current.size) {
            return false
        }

        var changedPixels = 0
        for (idx in current.indices) {
            val prevVal = previous[idx].toInt() and 0xFF
            val currVal = current[idx].toInt() and 0xFF
            if (abs(currVal - prevVal) >= motionPixelDeltaThreshold) {
                changedPixels++
            }
        }

        val ratio = changedPixels.toDouble() / current.size.toDouble()
        if (ratio < motionChangedRatioThreshold) return false

        val now = timeProvider()
        if (now - lastMotionAlertMillis < cooldownMillis) return false
        lastMotionAlertMillis = now
        return true
    }

    fun processPcm16Audio(samples: ShortArray): Boolean {
        if (samples.isEmpty()) return false
        var sumSquares = 0.0
        for (sample in samples) {
            val d = sample.toDouble()
            sumSquares += d * d
        }
        val rms = sqrt(sumSquares / samples.size.toDouble())
        if (rms < soundRmsThreshold) return false

        val now = timeProvider()
        if (now - lastSoundAlertMillis < cooldownMillis) return false
        lastSoundAlertMillis = now
        return true
    }

    fun reset() {
        previousLumaSample = null
        lastMotionAlertMillis = 0L
        lastSoundAlertMillis = 0L
    }
}
