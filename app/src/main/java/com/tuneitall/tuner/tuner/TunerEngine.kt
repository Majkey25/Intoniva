package com.tuneitall.tuner.tuner

import com.tuneitall.tuner.audio.PitchEstimate
import com.tuneitall.tuner.audio.TunerAudioSettings
import com.tuneitall.tuner.model.MidiNote
import com.tuneitall.tuner.model.ReferencePitch
import com.tuneitall.tuner.model.TuningPreset
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow

enum class TunerMode {
    AUTO,
    MANUAL,
    CHROMATIC,
}

data class TunerReading(
    val detected: MidiNote,
    val target: MidiNote,
    val hertz: Double,
    val cents: Double,
    val inTune: Boolean,
    val match: StringMatch = StringMatch.NEAREST,
)

class TunerEngine(private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private val needleSmoother = NeedleSmoother()
    private var context: EngineContext? = null
    private var currentTarget: MidiNote? = null
    private var smoothedDetected: MidiNote? = null
    private var lastPitchMillis: Long? = null
    private var retune: RetuneTracker? = null
    internal val unresolvedPegs: Set<Int> get() = retune?.unresolvedPegs.orEmpty()

    /**
     * [startNotes] holds the last known note of each string while the instrument moves to [tuning]. The app has no
     * reliable note for the strings in [unsureStrings]. While there are any, only the player can name the string.
     */
    fun update(
        estimate: PitchEstimate,
        mode: TunerMode,
        tuning: TuningPreset,
        selectedString: Int,
        referencePitch: ReferencePitch,
        settings: TunerAudioSettings,
        startNotes: List<MidiNote>? = null,
        unsureStrings: Set<Int> = emptySet(),
    ): TunerReading {
        require(selectedString in tuning.notesLowToHigh.indices) { "Selected string is outside the tuning" }
        require(startNotes == null || startNotes.size == tuning.notesLowToHigh.size) {
            "Every string needs a start note"
        }
        val now = clockMillis()
        val next = EngineContext(mode, tuning, selectedString, referencePitch, settings)
        if (context != next) {
            reset()
            context = next
        } else if (lastPitchMillis?.let { now - it > NEEDLE_RESET_GAP_MILLIS } == true) {
            startNewPluck()
        }
        lastPitchMillis = now

        val detected = MusicMath.nearestMidi(estimate.hertz, referencePitch)
        if (detected != smoothedDetected) {
            needleSmoother.reset()
            smoothedDetected = detected
        }
        val hertz = needleSmoother.add(estimate.hertz, settings.needleStability)
        val (target, match) = when (mode) {
            TunerMode.AUTO -> when {
                // An unsure string can sound at any pitch, even at the exact target of another one.
                unsureStrings.isNotEmpty() -> MatchedTarget(detected, StringMatch.AMBIGUOUS)
                startNotes != null -> followRetune(hertz, detected, tuning, startNotes, referencePitch)
                else -> {
                    val closest = closestTuningNote(hertz, tuning, referencePitch)
                    MatchedTarget(applyHysteresis(closest, hertz, referencePitch), StringMatch.NEAREST)
                }
            }
            TunerMode.MANUAL -> {
                val selected = tuning.notesLowToHigh[selectedString].also { currentTarget = it }
                // The detector needs a search margin. That margin is not part of the supported retune.
                val distance = abs(MusicMath.fractionalMidi(hertz, referencePitch) - selected.value)
                val match = when {
                    distance > MAX_RETUNE_SEMITONES + TOLERANCE_SEMITONES -> StringMatch.NEAREST
                    selectedString in unsureStrings -> StringMatch.KNOWN
                    else -> selectedStringMatch(hertz, tuning, selectedString, startNotes, referencePitch)
                }
                MatchedTarget(selected, match)
            }
            TunerMode.CHROMATIC -> MatchedTarget(applyHysteresis(detected, hertz, referencePitch), StringMatch.NEAREST)
        }
        val targetHertz = MusicMath.frequency(target, referencePitch)
        val cents = MusicMath.cents(hertz, targetHertz)
        val observedCents = MusicMath.cents(estimate.hertz, targetHertz)
        return TunerReading(
            detected = detected,
            target = target,
            hertz = hertz,
            cents = cents,
            inTune = match != StringMatch.AMBIGUOUS &&
                abs(cents) <= settings.inTuneCents && abs(observedCents) <= settings.inTuneCents,
            match = match,
        )
    }

    fun reset() {
        context = null
        retune = null
        startNewPluck()
    }

    private fun startNewPluck() {
        currentTarget = null
        smoothedDetected = null
        lastPitchMillis = null
        needleSmoother.reset()
        retune?.startNewPluck()
    }

    private fun followRetune(
        hertz: Double,
        detected: MidiNote,
        tuning: TuningPreset,
        startNotes: List<MidiNote>,
        referencePitch: ReferencePitch,
    ): MatchedTarget {
        val tracker = retune ?: RetuneTracker(startNotes, tuning.notesLowToHigh).also { retune = it }
        val found = tracker.update(MusicMath.fractionalMidi(hertz, referencePitch), startNotes)
        val target = found.string?.let { tuning.notesLowToHigh[it] }
        currentTarget = target
        // Without a known string, show the note that sounds.
        return MatchedTarget(target ?: detected, found.match)
    }

    /** A pitch that fits another string better probably came from that string, whatever the player selected. */
    private fun selectedStringMatch(
        hertz: Double,
        tuning: TuningPreset,
        selectedString: Int,
        startNotes: List<MidiNote>?,
        referencePitch: ReferencePitch,
    ): StringMatch {
        val pitch = MusicMath.fractionalMidi(hertz, referencePitch)
        val targets = tuning.notesLowToHigh
        val starts = startNotes ?: targets
        fun fits(string: Int): Boolean = pathDistance(starts[string], targets[string], pitch) <= TOLERANCE_SEMITONES
        return if (fits(selectedString) || targets.indices.none { fits(it) }) StringMatch.KNOWN else StringMatch.NEAREST
    }

    private fun closestTuningNote(
        hertz: Double,
        tuning: TuningPreset,
        referencePitch: ReferencePitch,
    ): MidiNote {
        // Measure the pitch in fractional semitones once, even on a nine-string instrument.
        val pitch = MusicMath.fractionalMidi(hertz, referencePitch)
        var closest = tuning.notesLowToHigh.first()
        var closestDistance = abs(pitch - closest.value)
        for (index in 1 until tuning.notesLowToHigh.size) {
            val note = tuning.notesLowToHigh[index]
            val distance = abs(pitch - note.value)
            if (distance < closestDistance) {
                closest = note
                closestDistance = distance
            }
        }
        return closest
    }

    private fun applyHysteresis(
        candidate: MidiNote,
        hertz: Double,
        referencePitch: ReferencePitch,
    ): MidiNote {
        val previous = currentTarget
        if (previous == null || previous == candidate) {
            currentTarget = candidate
            return candidate
        }

        val candidateDistance = distanceInCents(hertz, candidate, referencePitch)
        val previousDistance = distanceInCents(hertz, previous, referencePitch)
        if (candidateDistance + TARGET_HYSTERESIS_CENTS < previousDistance) currentTarget = candidate
        return requireNotNull(currentTarget)
    }

    private fun distanceInCents(
        hertz: Double,
        note: MidiNote,
        referencePitch: ReferencePitch,
    ): Double = abs(MusicMath.cents(hertz, MusicMath.frequency(note, referencePitch)))

    private data class MatchedTarget(val note: MidiNote, val match: StringMatch)

    private data class EngineContext(
        val mode: TunerMode,
        val tuning: TuningPreset,
        val selectedString: Int,
        val referencePitch: ReferencePitch,
        val settings: TunerAudioSettings,
    )

    private class NeedleSmoother {
        private var smoothedLogHertz: Double? = null

        fun add(value: Double, needleStability: Int): Double {
            val next = log2(value)
            val current = smoothedLogHertz ?: return value.also { smoothedLogHertz = next }
            val factor = 0.15 + (100 - needleStability) * 0.0065
            val smoothed = current + (next - current) * factor
            smoothedLogHertz = smoothed
            return 2.0.pow(smoothed)
        }

        fun reset() {
            smoothedLogHertz = null
        }
    }

    private companion object {
        const val NEEDLE_RESET_GAP_MILLIS = 200L
        const val TARGET_HYSTERESIS_CENTS = 8.0
    }
}
