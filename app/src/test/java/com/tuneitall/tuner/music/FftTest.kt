package com.tuneitall.tuner.music

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FftTest {
    @Test
    fun `every stage layout matches the direct transform`() {
        // Odd and even powers of two take different first stages.
        for (size in listOf(1, 2, 4, 8, 16, 32, 64, 128, 256)) {
            val random = Random(size)
            val real = DoubleArray(size) { random.nextDouble(-1.0, 1.0) }
            val imaginary = DoubleArray(size) { random.nextDouble(-1.0, 1.0) }
            val actualReal = real.copyOf()
            val actualImaginary = imaginary.copyOf()
            fft(actualReal, actualImaginary)
            for (bin in 0 until size) {
                var expectedReal = 0.0
                var expectedImaginary = 0.0
                for (index in 0 until size) {
                    val angle = -2.0 * PI * bin * index / size
                    expectedReal += real[index] * cos(angle) - imaginary[index] * sin(angle)
                    expectedImaginary += real[index] * sin(angle) + imaginary[index] * cos(angle)
                }
                assertEquals(expectedReal, actualReal[bin], 1e-11, "size $size, bin $bin")
                assertEquals(expectedImaginary, actualImaginary[bin], 1e-11, "size $size, bin $bin")
            }
        }
    }

    @Test
    fun `cancellation is checked throughout every large stage`() {
        for (size in listOf(2_048, 4_096, 32_768)) {
            var checks = 0
            fft(DoubleArray(size) { 1.0 }, DoubleArray(size)) { checks++; false }
            val stages = Integer.numberOfTrailingZeros(size) / 2
            assertTrue(checks >= stages * (size / 4 / 256), "size $size was checked only $checks times")
        }
    }

    @Test
    fun `mono features match the same signal analyzed as two channels`() {
        val rate = 48_000
        val mono = sineChord(rate, 2, 110.0, 220.4, 277.18, 329.63)
        val stereo = FloatArray(mono.size * 2) { mono[it / 2] }
        fun analyze(samples: FloatArray, channels: Int): List<HarmonicFrame> =
            StreamingHarmonicFeatureExtractor(rate, channelCount = channels).run {
                accept(samples)
                finish()
            }

        val expected = analyze(stereo, 2)
        val actual = analyze(mono, 1)
        assertEquals(expected.size, actual.size)
        expected.zip(actual).forEach { (first, second) ->
            assertEquals(first.spectralFlatness, second.spectralFlatness, 1e-5f)
            first.noteSalience.indices.forEach { note ->
                assertEquals(first.noteSalience[note], second.noteSalience[note], 1e-5f)
            }
        }
    }
}
