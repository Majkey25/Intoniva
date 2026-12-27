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
    // Ties can update several candidate pitches. Only an identified string can show a turn.
    private val lastOnPath = arrayOfNulls<Double>(starts.size)
    private var onPath = false
    private var lastPitch: Double? = null
    private var pluckStart = 0.0
    private var tiedOnPluck = emptyList<Int>()
    private val interruptedTies = mutableSetOf<Int>()
    private var matchedOnPluck = false
    private var waitingForString = false
    private var previousNote = 0.0
    private var previousString: Int? = null

    // An older pitch can also be an overshoot of the string the player just plucked.
    private fun repeatsLastNote(string: Int, pitch: Double): Boolean =
        string == previousString && abs(pitch - previousNote) <= OPEN_NOTE_MARGIN

    // A turn beyond the target can still be heard after a pause or a different pluck.
    // Remember which side of the target the player crossed until that peg returns.
    private val overshoots = mutableMapOf<Int, Double>()
    val unresolvedPegs: Set<Int> get() = overshoots.keys

    /** [starts] can change between calls, because a confirmed string starts at its target. */
    fun update(pitch: Double, starts: List<MidiNote>): RetuneMatch {
        require(starts.size == targets.size && lastHeard.size == targets.size) {
            "Every string needs a start and a target"
        }
        // A large jump starts a new match. It may still be an overshoot.
        if (lastPitch?.let { abs(pitch - it) > PLUCK_JUMP_SEMITONES } == true) startNewPluck()
        if (lastPitch == null) pluckStart = pitch
        lastPitch = pitch

        // Track the movement even when the direction is uncertain. A second pause must not lose an overshoot.
        // Following a string clears the tie, even if this same pluck just crossed a possible target.
        val tiedBefore = tiedOnPluck
        val result = track(pitch, starts)
        val repeated = result.string?.let { repeatsLastNote(it, pluckStart) } == true
        previousString = null
        val string = result.string ?: return result
        // A pluck can start on a tie. Delay the check until a string actually matches.
        if (!matchedOnPluck) {
            matchedOnPluck = true
            interruptedTies.addAll(tiedBefore)
            waitingForString = interruptedTies.any { peg ->
                val goal = targets[peg].value
                val delta = pitch - goal
                targets[peg] != targets[string] && delta * (goal - starts[peg].value) > 0 &&
                    abs(delta) > TOLERANCE_SEMITONES && abs(delta) <= MAX_RETUNE_SEMITONES
            }
        }
        if (waitingForString) {
            val open = starts[string].value
            // A note merely rounding to this pitch could be another string already past its target.
            val turningFromOpen = abs(pluckStart - open) <= OPEN_NOTE_MARGIN &&
                abs(pitch - open) > TOLERANCE_SEMITONES && pathDistance(starts[string], targets[string], pitch) == 0.0
            if (!turningFromOpen && !repeated) return RetuneMatch(null, StringMatch.AMBIGUOUS)
            waitingForString = false
        }
        if (result.match == StringMatch.KNOWN) {
            previousString = string
            previousNote = pitch
            interruptedTies.remove(string)
        }
        return result
    }

    private fun track(pitch: Double, starts: List<MidiNote>): RetuneMatch {
        fun distance(string: Int): Double = pathDistance(starts[string], targets[string], pitch)
        val limit = targets.indices.minOf { distance(it) } + TOLERANCE_SEMITONES
        for ((string, offset) in overshoots) {
            val delta = pitch - targets[string].value
            if (delta * offset > 0 && abs(delta) <= MAX_RETUNE_SEMITONES && distance(string) > TOLERANCE_SEMITONES) {
                current = null
                return RetuneMatch(null, StringMatch.AMBIGUOUS)
            }
        }
        current?.let { held ->
            if (distance(held) <= limit) return follow(held, pitch, distance(held))
            // A continuous peg turn can overshoot into another string's range.
            if (onPath) {
                // Without a pause the sound is ambiguous, but a finished peg needs no new check.
                if (starts[held] != targets[held]) overshoots[held] = pitch - targets[held].value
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
        // Landing near another target after a silent turn does not identify that string.
        val knownPitch = repeatsLastNote(best, pitch)
        val tied = candidates.filter {
            closeness(it) <= closeness(best) + TOLERANCE_SEMITONES ||
                (!knownPitch && starts[it] != targets[it] && distance(it) <= TOLERANCE_SEMITONES)
        }
        onPath = false
        val fitsOpenString = tied.any { abs(pitch - starts[it].value) <= TOLERANCE_SEMITONES }
        // A silent turn can cross the target even if a different string sounded in between.
        // Confirmed pegs have no movement left and must not block their neighbors.
        for (peg in targets.indices) {
            val previous = lastOnPath[peg] ?: continue
            if (starts[peg] == targets[peg] || targets[best] == targets[peg]) continue
            // Returning to a known note does not mean an untouched neighbor has crossed its target.
            if ((fitsOpenString || knownPitch) && abs(previous - starts[peg].value) <= TOLERANCE_SEMITONES) continue
            val goal = targets[peg].value
            val delta = pitch - goal
            if (delta * (goal - starts[peg].value) > 0 &&
                abs(delta) > TOLERANCE_SEMITONES && abs(delta) <= MAX_RETUNE_SEMITONES
            ) {
                overshoots[peg] = delta
                current = null
                return RetuneMatch(null, StringMatch.AMBIGUOUS)
            }
        }
        if (tied.all { targets[it] == targets[best] }) return follow(best, pitch, distance(best))

        current = null
        // Any of them may have moved here, so the next pluck has to consider all of them again.
        tiedOnPluck = tied.filter { distance(it) <= TOLERANCE_SEMITONES }
        tiedOnPluck.forEach { lastHeard[it] = pitch }
        return RetuneMatch(null, StringMatch.AMBIGUOUS)
    }

    fun startNewPluck() {
        interruptedTies.addAll(tiedOnPluck)
        tiedOnPluck = emptyList()
        matchedOnPluck = false
        waitingForString = false
        current = null
        lastPitch = null
    }

    private fun follow(string: Int, pitch: Double, distance: Double): RetuneMatch {
        tiedOnPluck = emptyList()
        current = string
        if (distance <= TOLERANCE_SEMITONES) {
            overshoots.remove(string)
            onPath = true
            lastOnPath[string] = pitch
            lastHeard[string] = pitch
        }
        return RetuneMatch(string, if (onPath) StringMatch.KNOWN else StringMatch.NEAREST)
    }
}

internal data class RetuneMatch(val string: Int?, val match: StringMatch)

internal const val TOLERANCE_SEMITONES = 0.5
internal const val MAX_RETUNE_SEMITONES = 5
// Ten cents is the widest in-tune range the player can select.
private const val OPEN_NOTE_MARGIN = 0.1
private const val PLUCK_JUMP_SEMITONES = 1.5
