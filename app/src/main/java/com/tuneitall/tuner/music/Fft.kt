package com.tuneitall.tuner.music

import com.tuneitall.tuner.audio.BloodDsp
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal fun fft(real: DoubleArray, imaginary: DoubleArray, isCancelled: () -> Boolean = { false }) {
    require(real.size == imaginary.size && real.size.countOneBits() == 1)
    checkAnalysisCancellation(isCancelled)
    if (real.size > 1) {
        val plan = FftPlan.forSize(real.size)
        val transformed = BloodDsp.available && real.size >= 4 &&
            BloodDsp.transform(real, imaginary, plan.twiddles) { checkAnalysisCancellation(isCancelled) }
        if (!transformed) plan.transform(real, imaginary, isCancelled)
    }
    checkAnalysisCancellation(isCancelled)
}

/** Bit-reversal order and twiddle factors for one size. A plan is read-only after construction, so threads share it. */
internal class FftPlan private constructor(private val size: Int) {
    private val reversed = IntArray(size)

    // Six consecutive values per butterfly, stage after stage: cos and sin of k, 2k and 3k steps.
    val twiddles: DoubleArray
    private val startsWithPairs = Integer.numberOfTrailingZeros(size) % 2 == 1

    init {
        val shift = Integer.numberOfLeadingZeros(size) + 1
        for (index in reversed.indices) reversed[index] = Integer.reverse(index) ushr shift
        val firstQuarter = if (startsWithPairs) 2 else 1
        twiddles = DoubleArray(generateSequence(firstQuarter) { it * 4 }.takeWhile { it < size }.sum() * 6)
        var position = 0
        var quarter = firstQuarter
        while (quarter < size) {
            for (index in 0 until quarter) {
                for (multiple in 1..3) {
                    val angle = -2.0 * PI * multiple * index / (4 * quarter)
                    twiddles[position++] = cos(angle)
                    twiddles[position++] = sin(angle)
                }
            }
            quarter *= 4
        }
    }

    fun transform(real: DoubleArray, imaginary: DoubleArray, isCancelled: () -> Boolean) {
        for (index in 0 until size) {
            val other = reversed[index]
            if (index < other) {
                val realValue = real[index]
                real[index] = real[other]
                real[other] = realValue
                val imaginaryValue = imaginary[index]
                imaginary[index] = imaginary[other]
                imaginary[other] = imaginaryValue
            }
        }
        var quarter = 1
        if (startsWithPairs) {
            for (even in 0 until size step 2) {
                val oddReal = real[even + 1]
                val oddImaginary = imaginary[even + 1]
                real[even + 1] = real[even] - oddReal
                imaginary[even + 1] = imaginary[even] - oddImaginary
                real[even] += oddReal
                imaginary[even] += oddImaginary
            }
            quarter = 2
        }
        var stageStart = 0
        while (quarter < size) {
            checkAnalysisCancellation(isCancelled)
            radixFourStage(real, imaginary, quarter, stageStart, isCancelled)
            stageStart += 6 * quarter
            quarter *= 4
        }
    }

    private fun radixFourStage(
        real: DoubleArray,
        imaginary: DoubleArray,
        quarter: Int,
        stageStart: Int,
        isCancelled: () -> Boolean,
    ) {
        val twiddles = twiddles
        // One stage of a large transform is long enough to miss an import deadline between checks.
        var untilCheck = BUTTERFLIES_PER_CHECK
        for (block in 0 until size step 4 * quarter) {
            var position = stageStart
            for (first in block until block + quarter) {
                if (untilCheck-- == 0) {
                    checkAnalysisCancellation(isCancelled)
                    untilCheck = BUTTERFLIES_PER_CHECK - 1
                }
                val second = first + quarter
                val third = second + quarter
                val fourth = third + quarter
                // Bit reversal swaps the middle quarters, so the second one takes the doubled angle.
                val cosineOne = twiddles[position]
                val sineOne = twiddles[position + 1]
                val cosineTwo = twiddles[position + 2]
                val sineTwo = twiddles[position + 3]
                val cosineThree = twiddles[position + 4]
                val sineThree = twiddles[position + 5]
                position += 6
                val secondReal = real[second] * cosineTwo - imaginary[second] * sineTwo
                val secondImaginary = real[second] * sineTwo + imaginary[second] * cosineTwo
                val thirdReal = real[third] * cosineOne - imaginary[third] * sineOne
                val thirdImaginary = real[third] * sineOne + imaginary[third] * cosineOne
                val fourthReal = real[fourth] * cosineThree - imaginary[fourth] * sineThree
                val fourthImaginary = real[fourth] * sineThree + imaginary[fourth] * cosineThree
                val evenSumReal = real[first] + secondReal
                val evenSumImaginary = imaginary[first] + secondImaginary
                val evenDifferenceReal = real[first] - secondReal
                val evenDifferenceImaginary = imaginary[first] - secondImaginary
                val oddSumReal = thirdReal + fourthReal
                val oddSumImaginary = thirdImaginary + fourthImaginary
                val oddDifferenceReal = thirdReal - fourthReal
                val oddDifferenceImaginary = thirdImaginary - fourthImaginary
                real[first] = evenSumReal + oddSumReal
                imaginary[first] = evenSumImaginary + oddSumImaginary
                real[second] = evenDifferenceReal + oddDifferenceImaginary
                imaginary[second] = evenDifferenceImaginary - oddDifferenceReal
                real[third] = evenSumReal - oddSumReal
                imaginary[third] = evenSumImaginary - oddSumImaginary
                real[fourth] = evenDifferenceReal - oddDifferenceImaginary
                imaginary[fourth] = evenDifferenceImaginary + oddDifferenceReal
            }
        }
    }

    companion object {
        private const val BUTTERFLIES_PER_CHECK = 256
        private val plans = AtomicReferenceArray<FftPlan>(Int.SIZE_BITS)

        fun forSize(size: Int): FftPlan {
            require(size > 1 && size.countOneBits() == 1)
            val index = Integer.numberOfTrailingZeros(size)
            // Two threads may build the same plan once; both results are identical.
            return plans.get(index) ?: FftPlan(size).also { plans.set(index, it) }
        }
    }
}
