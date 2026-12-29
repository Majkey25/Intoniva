package com.tuneitall.tuner.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin

private const val MAX_HARMONICS = 16
private const val MAX_TERMS = MAX_HARMONICS * 2

// Real-valued least squares on the current filtered frame, with a fitted DC offset.
internal fun HarmonicFit.refineFrequency(
    samples: DoubleArray, start: Int, sampleRate: Double, lower: Double, upper: Double,
): Double? {
    val count = samples.size - start
    // ponytail: refine three low partials; model inharmonicity before adding higher ones.
    val harmonics = minOf(3, ((sampleRate / 2.0 - 1e-6) / upper).toInt())
    if (count <= 0 || lower >= upper || harmonics < 1) return null
    var mean = 0.0
    for (index in start until samples.size) mean += samples[index]
    mean /= count
    val steps = ceil((upper - lower) * count * harmonics * 2.0 / sampleRate).toInt().coerceAtLeast(4)
    val spacing = (upper - lower) / steps
    fun score(frequency: Double): Double {
        prepare(samples, start, mean, frequency / sampleRate, harmonics)
        return fittedEnergy(harmonics)
    }
    var best = 0
    var bestScore = Double.NEGATIVE_INFINITY
    for (index in 0..steps) {
        val value = score(lower + index * spacing)
        if (value > bestScore) {
            best = index
            bestScore = value
        }
    }
    if (best == 0 || best == steps || !bestScore.isFinite()) return null
    var left = lower + (best - 1) * spacing
    var right = lower + (best + 1) * spacing
    val ratio = 0.6180339887498949
    var first = right - ratio * (right - left)
    var second = left + ratio * (right - left)
    var firstScore = score(first)
    var secondScore = score(second)
    repeat(16) {
        if (firstScore < secondScore) {
            left = first
            first = second
            firstScore = secondScore
            second = left + ratio * (right - left)
            secondScore = score(second)
        } else {
            right = second
            second = first
            secondScore = firstScore
            first = right - ratio * (right - left)
            firstScore = score(first)
        }
    }
    return (left + right) / 2.0
}

internal fun HarmonicFit.candidateWeights(
    samples: DoubleArray, start: Int, sampleRate: Double, maxFrequency: Double, candidates: List<PitchCandidate>,
): DoubleArray? {
    if (candidates.isEmpty()) return null
    val count = samples.size - start
    var mean = 0.0
    for (index in start until samples.size) mean += samples[index]
    mean /= count
    var energy = 0.0
    for (index in start until samples.size) {
        val centered = samples[index] - mean
        energy += centered * centered
    }
    if (energy <= 0.0) return null
    // Account for the coarse low-pass bandwidth when penalizing fitted model order.
    val effectiveCount = count * 2.0 * minOf(0.4, maxFrequency * 2.5 / sampleRate)
    if (effectiveCount <= 1.0) return null
    val bandwidth = minOf(sampleRate * 0.4, maxFrequency * 2.5)
    val criteria = DoubleArray(candidates.size) { index ->
        val frequency = candidates[index].hertz
        // Include strong upper partials throughout the proposal filter's passband.
        // ponytail: cap order at 16; larger chromatic models need a profiled recursive solver.
        val maximumOrder = minOf(MAX_HARMONICS, (bandwidth / frequency).toInt() + 1,
            ((sampleRate / 2.0 - 1e-6) / frequency).toInt())
        // Each lower order uses a leading block of the same system for this candidate.
        prepare(samples, start, mean, frequency / sampleRate, maximumOrder)
        (1..maximumOrder).minOfOrNull { order ->
            val fitted = fittedEnergy(order)
            val residual = (energy - fitted).coerceAtLeast(energy * 1e-12)
            effectiveCount * ln(residual / energy) + 2.0 * order * ln(effectiveCount)
        } ?: Double.POSITIVE_INFINITY
    }
    val best = criteria.min()
    if (!best.isFinite()) return null
    // Keep finite hypotheses without confusing underflow with a continuation-only zero weight.
    val weights = DoubleArray(criteria.size) {
        if (criteria[it].isFinite()) exp(-0.5 * (criteria[it] - best)).coerceAtLeast(java.lang.Double.MIN_NORMAL) else 0.0
    }
    val total = weights.sum()
    weights.indices.forEach { weights[it] /= total }
    return weights
}

internal fun fillHarmonicProjections(
    samples: DoubleArray, start: Int, mean: Double, frequency: Double, harmonics: Int,
    projections: DoubleArray,
) {
    val omega = 2.0 * PI * frequency
    // The three-partial refinement runs for each frequency probe. Share one sample
    // load across all three reverse Goertzel recurrences, keeping phase relative to start.
    if (harmonics == 3) {
        val c1 = cos(omega)
        val c2 = cos(2 * omega)
        val c3 = cos(3 * omega)
        var a1 = 0.0
        var a2 = 0.0
        var a3 = 0.0
        var b1 = 0.0
        var b2 = 0.0
        var b3 = 0.0
        for (index in samples.lastIndex downTo start) {
            val value = samples[index] - mean
            val next1 = value + 2 * c1 * a1 - b1
            val next2 = value + 2 * c2 * a2 - b2
            val next3 = value + 2 * c3 * a3 - b3
            b1 = a1
            b2 = a2
            b3 = a3
            a1 = next1
            a2 = next2
            a3 = next3
        }
        projections[0] = a1 - c1 * b1
        projections[1] = sin(omega) * b1
        projections[2] = a2 - c2 * b2
        projections[3] = sin(2 * omega) * b2
        projections[4] = a3 - c3 * b3
        projections[5] = sin(3 * omega) * b3
        return
    }
    for (harmonic in 1 until harmonics step 2) {
        val firstCosine = cos(harmonic * omega)
        val secondCosine = cos((harmonic + 1) * omega)
        val firstCoefficient = 2.0 * firstCosine
        val secondCoefficient = 2.0 * secondCosine
        var firstPrevious = 0.0
        var firstBeforePrevious = 0.0
        var secondPrevious = 0.0
        var secondBeforePrevious = 0.0
        for (index in samples.lastIndex downTo start) {
            val value = samples[index] - mean
            val firstCurrent = value + firstCoefficient * firstPrevious - firstBeforePrevious
            val secondCurrent = value + secondCoefficient * secondPrevious - secondBeforePrevious
            firstBeforePrevious = firstPrevious
            firstPrevious = firstCurrent
            secondBeforePrevious = secondPrevious
            secondPrevious = secondCurrent
        }
        projections[2 * (harmonic - 1)] = firstPrevious - firstCosine * firstBeforePrevious
        projections[2 * (harmonic - 1) + 1] = sin(harmonic * omega) * firstBeforePrevious
        projections[2 * harmonic] = secondPrevious - secondCosine * secondBeforePrevious
        projections[2 * harmonic + 1] = sin((harmonic + 1) * omega) * secondBeforePrevious
    }
    if (harmonics % 2 == 1) {
        val harmonic = harmonics
        val cosineStep = cos(harmonic * omega)
        val sineStep = sin(harmonic * omega)
        var cosine = 1.0
        var sine = 0.0
        var cosineProjection = 0.0
        var sineProjection = 0.0
        for (index in start until samples.size) {
            val value = samples[index] - mean
            cosineProjection += value * cosine
            sineProjection += value * sine
            val nextCosine = cosine * cosineStep - sine * sineStep
            sine = sine * cosineStep + cosine * sineStep
            cosine = nextCosine
        }
        projections[2 * (harmonic - 1)] = cosineProjection
        projections[2 * (harmonic - 1) + 1] = sineProjection
    }
}

// Owned by one detector, like its FFT buffers. No samples or results escape through this workspace.
internal class HarmonicFit {
    private val projections = DoubleArray(MAX_TERMS)
    private val cosineSums = DoubleArray(MAX_TERMS + 1)
    private val sineSums = DoubleArray(MAX_TERMS + 1)
    private val gram = Array(MAX_TERMS) { DoubleArray(MAX_TERMS) }
    private val matrix = Array(MAX_TERMS) { DoubleArray(MAX_TERMS + 1) }
    private val coefficients = DoubleArray(MAX_TERMS)
    private var count = 0
    private var preparedOrder = 0

    fun prepare(samples: DoubleArray, start: Int, mean: Double, frequency: Double, harmonics: Int) {
        count = samples.size - start
        preparedOrder = harmonics
        fillHarmonicProjections(samples, start, mean, frequency, harmonics, projections)
        val omega = 2.0 * PI * frequency
        val size = 2 * harmonics
        cosineSums[0] = count.toDouble()
        for (harmonic in 1..size) {
            val halfAngle = harmonic * omega / 2.0
            val scale = sin(count * halfAngle) / sin(halfAngle)
            cosineSums[harmonic] = scale * cos((count - 1) * halfAngle)
            sineSums[harmonic] = scale * sin((count - 1) * halfAngle)
        }
        fun cosineSum(harmonic: Int) = cosineSums[abs(harmonic)]
        fun sineSum(harmonic: Int) = if (harmonic < 0) -sineSums[-harmonic] else sineSums[harmonic]
        for (row in 0 until size) {
            val first = row / 2 + 1
            val firstSum = if (row % 2 == 0) cosineSum(first) else sineSum(first)
            for (column in 0 until size) {
                val second = column / 2 + 1
                val product = when {
                    row % 2 == 0 && column % 2 == 0 -> (cosineSum(first - second) + cosineSum(first + second)) / 2.0
                    row % 2 == 1 && column % 2 == 1 -> (cosineSum(first - second) - cosineSum(first + second)) / 2.0
                    row % 2 == 0 -> (sineSum(second + first) + sineSum(second - first)) / 2.0
                    else -> (sineSum(first + second) + sineSum(first - second)) / 2.0
                }
                val secondSum = if (column % 2 == 0) cosineSum(second) else sineSum(second)
                gram[row][column] = product - firstSum * secondSum / count
            }
        }
    }

    fun fittedEnergy(harmonics: Int): Double {
        check(harmonics in 1..preparedOrder)
        val size = 2 * harmonics
        // Pivoting mutates the selected block. Keep the larger system intact for the next order.
        for (row in 0 until size) {
            gram[row].copyInto(matrix[row], endIndex = size)
            matrix[row][size] = projections[row]
        }
        for (column in 0 until size) {
            // A range selector allocates an iterator for every pivot on Android.
            var pivot = column
            var largest = abs(matrix[column][column])
            for (row in column + 1 until size) {
                val magnitude = abs(matrix[row][column])
                if (magnitude.compareTo(largest) > 0) {
                    pivot = row
                    largest = magnitude
                }
            }
            if (largest < count * 1e-9) return Double.NEGATIVE_INFINITY
            val swap = matrix[column]
            matrix[column] = matrix[pivot]
            matrix[pivot] = swap
            for (row in column + 1 until size) {
                val scale = matrix[row][column] / matrix[column][column]
                for (index in column..size) matrix[row][index] -= scale * matrix[column][index]
            }
        }
        for (row in size - 1 downTo 0) {
            var value = matrix[row][size]
            for (column in row + 1 until size) value -= matrix[row][column] * coefficients[column]
            coefficients[row] = value / matrix[row][row]
        }
        var energy = 0.0
        for (row in 0 until size) energy += projections[row] * coefficients[row]
        return energy
    }
}
