package com.tuneitall.tuner.tuner

import com.tuneitall.tuner.model.MidiNote
import com.tuneitall.tuner.model.TuningPreset
import kotlin.math.abs

/** How sure the tuner is about which string made the sound. */
enum class StringMatch {
    /** The nearest target. A distant reading can come from another string. */
    NEAREST,

    /** The string is known, so a distant reading still has a safe direction. */
    KNOWN,

    /** Two strings can have this pitch. The player has to choose one. */
    AMBIGUOUS,
}

/**
 * Returns [known] when the strings of [from] can be retuned to [next]. Null means that nothing changes, or that the
 * player picked up another instrument: a string does not survive a change of more than a few semitones.
 */
internal fun retuneStarts(from: TuningPreset, known: List<MidiNote>, next: TuningPreset): List<MidiNote>? {
    val targets = next.notesLowToHigh
    if (next.instrument != from.instrument || known.size != targets.size || known == targets) return null
    return known.takeIf { starts -> starts.zip(targets).all { (start, target) -> withinReach(start, target) } }
}

/** A longer move would break or loosen the string, so it more likely belongs to another instrument. */
internal fun withinReach(start: MidiNote, target: MidiNote): Boolean =
    abs(target.value - start.value) <= MAX_RETUNE_SEMITONES

/** Distance in semitones from [pitch] to the range a string crosses between [start] and [target]. */
internal fun pathDistance(start: MidiNote, target: MidiNote, pitch: Double): Double =
    maxOf(minOf(start.value, target.value) - pitch, pitch - maxOf(start.value, target.value), 0.0)

/**
 * Identifies strings while an instrument moves from one tuning to another.
 *
 * The nearest new note is often wrong here. After a change from Standard E to Standard C, an untouched low E2 is closer
 * to the F2 of string 5 than to its own C2, and tuning it up to F2 can break it. A string can only sound between its
 * old and new note, so this compares those paths. When two strings fit equally well, it reports that instead of
 * guessing.
 */
internal class RetuneTracker(starts: List<MidiNote>, private val targets: List<MidiNote>) {
    private val lastHeard = DoubleArray(starts.size) { starts[it].value.toDouble() }
    private var current: Int? = null
    private var previousPeg: Int? = null
    private var onPath = false
    private var overshooting = false
    private var lastPitch: Double? = null

    /** [starts] can change between calls, because a confirmed string starts at its target. */
    fun update(pitch: Double, starts: List<MidiNote>): RetuneMatch {
        require(starts.size == targets.size && lastHeard.size == targets.size) {
            "Every string needs a start and a target"
        }
        // A tuning peg cannot move this fast. Another string was plucked.
        if (lastPitch?.let { abs(pitch - it) > PLUCK_JUMP_SEMITONES } == true) current = null
        lastPitch = pitch
        overshooting = false

        fun distance(string: Int): Double = pathDistance(starts[string], targets[string], pitch)
        val limit = targets.indices.minOf { distance(it) } + TOLERANCE_SEMITONES
        current?.let { held ->
            if (distance(held) <= limit) return follow(held, pitch, distance(held))
            // A continuous peg turn can overshoot into another string's range.
            if (onPath) {
                overshooting = true
                return RetuneMatch(null, StringMatch.AMBIGUOUS)
            }
        }

        fun closeness(string: Int): Double = minOf(
            abs(pitch - lastHeard[string]),
            abs(pitch - starts[string].value),
            abs(pitch - targets[string].value),
        )
        val candidates = targets.indices.filter { distance(it) <= limit }
        val best = candidates.minBy { closeness(it) }
        val tied = candidates.filter { closeness(it) <= closeness(best) + TOLERANCE_SEMITONES }
        onPath = false
        // A pause resets the needle, but the same string may still be just past its target.
        // Do not turn that overshoot into advice to tighten the adjacent string.
        previousPeg?.let { previous ->
            val goal = targets[previous].value
            if (targets[best] != targets[previous] &&
                abs(lastHeard[previous] - goal) <= PLUCK_JUMP_SEMITONES &&
                abs(pitch - goal) <= PLUCK_JUMP_SEMITONES
            ) {
                current = null
                return RetuneMatch(null, StringMatch.AMBIGUOUS)
            }
        }
        if (tied.all { targets[it] == targets[best] }) return follow(best, pitch, distance(best))

        current = null
        // Any of them may have moved here, so the next pluck has to consider all of them again.
        tied.filter { distance(it) <= TOLERANCE_SEMITONES }.forEach { lastHeard[it] = pitch }
        return RetuneMatch(null, StringMatch.AMBIGUOUS)
    }

    fun startNewPluck() {
        // Silence alone cannot resolve a continuous overshoot. Keep tracking the turn
        // until the pitch returns to its path or jumps to a distinct string.
        if (overshooting) return
        current = null
        lastPitch = null
    }

    private fun follow(string: Int, pitch: Double, distance: Double): RetuneMatch {
        current = string
        if (distance <= TOLERANCE_SEMITONES) {
            onPath = true
            previousPeg = string
            lastHeard[string] = pitch
        }
        return RetuneMatch(string, if (onPath) StringMatch.KNOWN else StringMatch.NEAREST)
    }
}

internal data class RetuneMatch(val string: Int?, val match: StringMatch)

internal const val TOLERANCE_SEMITONES = 0.5
internal const val MAX_RETUNE_SEMITONES = 5
private const val PLUCK_JUMP_SEMITONES = 1.5
