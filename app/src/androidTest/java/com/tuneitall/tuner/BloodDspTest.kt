package com.tuneitall.tuner

import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.tuneitall.tuner.audio.BloodDsp
import com.tuneitall.tuner.music.FftPlan
import java.util.concurrent.CancellationException
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BloodDspTest {
    private fun supported(): Boolean {
        val expected = Build.VERSION.SDK_INT >= 28 && Process.is64Bit() &&
            Build.SUPPORTED_64_BIT_ABIS.firstOrNull() == "arm64-v8a"
        assertEquals("DSP library availability", expected, BloodDsp.available)
        return expected
    }

    @Test
    fun nativeTransformMatchesKotlinAndExposesProgressAtCancellation() {
        if (!supported()) return
        for (size in listOf(4, 16, 512, 2048, 4096, 8192, 32768)) {
            val rng = Random(size)
            val real = DoubleArray(size) { rng.nextDouble(-1.0, 1.0) }
            val imag = DoubleArray(size) { rng.nextDouble(-1.0, 1.0) }
            val expectedReal = real.copyOf()
            val expectedImag = imag.copyOf()
            val plan = FftPlan.forSize(size)
            if (size >= 2048) {
                val partialReal = real.copyOf()
                val partialImag = imag.copyOf()
                var checks = 0
                try {
                    BloodDsp.transform(partialReal, partialImag, plan.twiddles) {
                        if (++checks > 1) throw CancellationException()
                    }
                    fail("Missing cancellation")
                } catch (_: CancellationException) {
                    assertEquals(2, checks)
                }
                var referenceChecks = 0
                try {
                    plan.transform(expectedReal, expectedImag) { ++referenceChecks > 1 }
                    fail("Missing reference cancellation")
                } catch (_: CancellationException) {
                    assertEquals(2, referenceChecks)
                }
                assertArrayEquals(expectedReal, partialReal, 1e-10)
                assertArrayEquals(expectedImag, partialImag, 1e-10)
                real.copyInto(expectedReal)
                imag.copyInto(expectedImag)
            }
            plan.transform(expectedReal, expectedImag) { false }
            assertTrue(BloodDsp.transform(real, imag, plan.twiddles) {})
            assertArrayEquals(expectedReal, real, 1e-10)
            assertArrayEquals(expectedImag, imag, 1e-10)
        }
    }

    @Test
    fun nativeDifferenceUsesActualWindowAndPreservesUnusedTail() {
        if (!supported()) return
        val input = DoubleArray(2048) { 4000 + sin(2 * PI * 30.87 * it / 12000) }
        for (max in listOf(47, 127, 128, 501)) {
            val actual = DoubleArray(512) { -1.0 }
            val size = if (max < 128) 0 else input.size
            val table = if (size == 0) null else FftPlan.forSize(size).twiddles
            val start = 13
            assertTrue(BloodDsp.difference(input, start, max, actual, size, table))
            for (lag in 0..max) {
                val expected = (start until input.size - max).sumOf { i ->
                    val delta = input[i] - input[i + lag]
                    delta * delta
                }
                assertEquals(expected, actual[lag], 1e-8)
            }
            assertEquals(-1.0, actual[max + 1], 0.0)
        }
    }

    @Test
    fun fundamentalContributesToBassAndTemplateScoringRejectsSingleNotes() {
        if (!supported()) return
        val notes = FloatArray(88).also { it[0] = 1f }
        val chroma = FloatArray(12)
        val bass = FloatArray(12)
        val harmonics = FloatArray(88)
        assertTrue(BloodDsp.harmony(notes, 1f, harmonics, chroma, bass))
        assertArrayEquals(notes, harmonics, 0f)
        assertEquals(1f, bass[9], 0f)
        assertArrayEquals(chroma, bass, 0f)
        val aMinor = intArrayOf(9, 0x211, 0, 0)
        val score = doubleArrayOf(-1.0)
        assertTrue(BloodDsp.scores(chroma, bass, 0x200, aMinor, score))
        assertEquals(0.0, score[0], 0.0)
        chroma[0] = 1f
        chroma[4] = 1f
        assertTrue(BloodDsp.scores(chroma, bass, 0x211, aMinor, score))
        assertEquals(0.85, score[0], 1e-12)
        assertFalse(BloodDsp.scores(chroma, bass, 0x211, intArrayOf(), score))
    }

    @Test
    fun measureEndToEndTransformCostIncludingJni() {
        if (!supported()) return
        val size = 8192
        val samples = DoubleArray(size) { sin(2 * PI * it * 110.0 / 48000) }
        val plan = FftPlan.forSize(size)
        val real = DoubleArray(size)
        val imag = DoubleArray(size)
        fun run(native: Boolean): Long {
            samples.copyInto(real)
            imag.fill(0.0)
            val start = SystemClock.elapsedRealtimeNanos()
            if (native) assertTrue(BloodDsp.transform(real, imag, plan.twiddles) {})
            else plan.transform(real, imag) { false }
            return SystemClock.elapsedRealtimeNanos() - start
        }
        repeat(24) { run(true); run(false) }
        val kotlin = LongArray(61)
        val blood = LongArray(61)
        for (i in kotlin.indices) {
            if (i % 2 == 0) {
                blood[i] = run(true)
                kotlin[i] = run(false)
            } else {
                kotlin[i] = run(false)
                blood[i] = run(true)
            }
        }
        val result = "FFT size=$size median ns kotlin=${kotlin.sorted()[30]} blood=${blood.sorted()[30]}"
        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
            putString("bloodTiming", result)
        })
    }
}
