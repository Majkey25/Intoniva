package com.tuneitall.tuner.ui

import com.tuneitall.tuner.model.MidiNote
import com.tuneitall.tuner.tuner.StringMatch
import com.tuneitall.tuner.tuner.TunerMode
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class TunerCue {
    REFERENCE,
    LISTENING,
    PAUSED,
    IN_TUNE,
    HOLD,
    UP,
    DOWN,
    CHECK_STRING,
    CHOOSE_STRING,
}

/** What the player should do now. [semitones] is set when a known string is more than a semitone away. */
internal data class TunerGuidance(val cue: TunerCue, val semitones: Int? = null) {
    /** False when the pitch cannot be compared with a target, because it may come from another string. */
    val stringKnown: Boolean
        get() = cue != TunerCue.CHECK_STRING && cue != TunerCue.CHOOSE_STRING
}

/** True while Auto waits for the player to say where the strings are. */
internal val TunerUiState.asksForStrings: Boolean
    get() = mode == TunerMode.AUTO && unsureStrings.isNotEmpty()

internal fun TunerUiState.guidance(): TunerGuidance {
    if (referenceTonePlaying) return TunerGuidance(TunerCue.REFERENCE)
    val sample = reading ?: return TunerGuidance(
        when {
            !listening -> TunerCue.PAUSED
            asksForStrings -> TunerCue.CHOOSE_STRING
            else -> TunerCue.LISTENING
        },
    )
    if (sample.match == StringMatch.AMBIGUOUS) return TunerGuidance(TunerCue.CHOOSE_STRING)
    if (sample.inTune) return TunerGuidance(if (tuningConfirmed) TunerCue.IN_TUNE else TunerCue.HOLD)
    val distance = abs(sample.cents)
    if (distance <= audioSettings.inTuneCents) return TunerGuidance(TunerCue.HOLD)
    // Even a near target gives no safe direction to another string.
    if (sample.fromOtherString) return TunerGuidance(TunerCue.CHECK_STRING)
    val direction = if (sample.cents < 0) TunerCue.UP else TunerCue.DOWN
    return when {
        distance <= CENTS_PER_SEMITONE -> TunerGuidance(direction)
        sample.match == StringMatch.KNOWN -> TunerGuidance(direction, (distance / CENTS_PER_SEMITONE).roundToInt())
        // The nearest target may belong to another string. A wrong direction can break this one.
        else -> TunerGuidance(TunerCue.CHECK_STRING)
    }
}

/** The string to highlight and name. Null when Auto cannot tell the strings apart. */
internal fun TunerUiState.namedString(guidance: TunerGuidance): Int? =
    activeStringIndex.takeIf { guidance.stringKnown || mode == TunerMode.MANUAL }

/** The target of a known string. Otherwise the note that sounds, unless the player selected the target. */
internal fun TunerUiState.shownNote(guidance: TunerGuidance): MidiNote? {
    val manual = mode == TunerMode.MANUAL
    val sample = reading ?: return tuning.notesLowToHigh[selectedString].takeIf { manual }
    return if (guidance.stringKnown || manual) sample.target else sample.detected
}

/**
 * The semitones to show on each peg, negative for down. The string that sounds shows its live distance and the others
 * their planned move. Without a known string there are none, because each would look like an answer to the pitch.
 */
internal fun TunerUiState.pegMoves(guidance: TunerGuidance): List<Int> {
    if (!guidance.stringKnown) return emptyList()
    val planned = pendingMoves
    val sounding = activeStringIndex.takeIf { reading != null && !referenceTonePlaying } ?: return planned
    val live = when (guidance.cue) {
        TunerCue.UP -> guidance.semitones ?: 0
        TunerCue.DOWN -> -(guidance.semitones ?: 0)
        else -> 0
    }
    return tuning.notesLowToHigh.indices.map { if (it == sounding) live else planned.getOrElse(it) { 0 } }
}

private const val CENTS_PER_SEMITONE = 100.0
