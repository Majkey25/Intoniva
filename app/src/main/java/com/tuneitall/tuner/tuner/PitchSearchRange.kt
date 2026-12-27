package com.tuneitall.tuner.tuner

import com.tuneitall.tuner.model.MidiNote
import com.tuneitall.tuner.model.ReferencePitch
import com.tuneitall.tuner.model.TuningPreset
import kotlin.math.pow

internal data class PitchSearchRange(
    val minHertz: Double,
    val maxHertz: Double,
) {
    init {
        require(minHertz.isFinite() && minHertz > 0.0) { "Minimum frequency must be positive and finite" }
        require(maxHertz.isFinite() && maxHertz > minHertz) {
            "Maximum frequency must be finite and greater than minimum frequency"
        }
    }
}

/**
 * Includes [startNotes], because a string is still at its old note when the player starts to retune it. The start of
 * the strings in [unsureStrings] is unknown, so they get the full distance that a string can be retuned.
 */
internal fun pitchSearchRange(
    mode: TunerMode,
    tuning: TuningPreset,
    selectedString: Int,
    referencePitch: ReferencePitch,
    startNotes: List<MidiNote>? = null,
    unsureStrings: Set<Int> = emptySet(),
): PitchSearchRange {
    require(selectedString in tuning.notesLowToHigh.indices) { "Selected string is outside the tuning" }
    val calibration = referencePitch.hertz / ReferencePitch.DEFAULT_HERTZ
    val supportedRange = PitchSearchRange(MIN_FREQUENCY * calibration, MAX_FREQUENCY * calibration)
    if (mode == TunerMode.CHROMATIC) return supportedRange

    val strings = if (mode == TunerMode.MANUAL) listOf(selectedString) else tuning.notesLowToHigh.indices.toList()
    val notes = strings.flatMap { string ->
        val target = tuning.notesLowToHigh[string]
        val reach = if (string in unsureStrings) MAX_RETUNE_SEMITONES else 0
        listOfNotNull(target.movedBy(-reach), target.movedBy(reach), startNotes?.get(string))
    }
    val margin = 2.0.pow(
        (if (mode == TunerMode.MANUAL) MANUAL_MARGIN_SEMITONES else AUTO_MARGIN_SEMITONES) /
            SEMITONES_PER_OCTAVE,
    )
    val minHertz = (MusicMath.frequency(notes.minBy { it.value }, referencePitch) / margin).coerceAtLeast(supportedRange.minHertz)
    val maxHertz = (MusicMath.frequency(notes.maxBy { it.value }, referencePitch) * margin).coerceAtMost(supportedRange.maxHertz)
    return if (minHertz < maxHertz) PitchSearchRange(minHertz, maxHertz) else supportedRange
}

private fun MidiNote.movedBy(semitones: Int): MidiNote =
    MidiNote((value + semitones).coerceIn(MidiNote.MIN_VALUE, MidiNote.MAX_VALUE))

private const val MIN_FREQUENCY = 27.0
private const val MAX_FREQUENCY = 4_300.0
private const val AUTO_MARGIN_SEMITONES = 3.0
private const val MANUAL_MARGIN_SEMITONES = 5.0
private const val SEMITONES_PER_OCTAVE = 12.0
