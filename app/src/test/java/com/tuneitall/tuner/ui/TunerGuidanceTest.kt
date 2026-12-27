package com.tuneitall.tuner.ui

import com.tuneitall.tuner.audio.PitchEstimate
import com.tuneitall.tuner.model.MidiNote
import com.tuneitall.tuner.model.ReferencePitch
import com.tuneitall.tuner.model.TuningCatalog
import com.tuneitall.tuner.model.TuningPreset
import com.tuneitall.tuner.storage.NoteNotation
import com.tuneitall.tuner.storage.RetuneCodec
import com.tuneitall.tuner.storage.SavedStrings
import com.tuneitall.tuner.tuner.StringMatch
import com.tuneitall.tuner.tuner.TunerEngine
import com.tuneitall.tuner.tuner.TunerMode
import com.tuneitall.tuner.tuner.TunerReading
import com.tuneitall.tuner.tuner.retuneStarts
import kotlin.math.abs
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TunerGuidanceTest {
    private val standard = requireNotNull(TuningCatalog.byId("guitar-6-standard"))
    private val dropC = requireNotNull(TuningCatalog.byId("guitar-6-drop-c"))
    private val lowCSharp = requireNotNull(TuningCatalog.byId("guitar-6-standard-c-sharp"))

    @Test
    fun `a stale retune cannot ask to tighten a selected string six semitones`() {
        val stale = state(lowCSharp).copy(unconfirmedStrings = (0..5).toSet()).withSelectedString(5)
        val unrelated = hear(stale, G3_HERTZ)
        assertEquals(TunerCue.CHECK_STRING, unrelated.guidance().cue)
        assertTrue(unrelated.pegMoves(unrelated.guidance()).isEmpty())
    }

    @Test
    fun `a manual choice cannot survive an expired retune in the same process`() {
        val manual = state(standard).withTuning(lowCSharp).withSelectedString(4)
        val encoded = RetuneCodec.encode(manual.savedStrings, 0)
        val expired = manual.withSavedStrings(RetuneCodec.decode(encoded, RetuneCodec.MAX_AGE_MILLIS + 1))
        assertTrue(expired.asksForStrings)
        assertFalse(expired.autoPaused)
        assertNoDirection(hear(expired, G3_HERTZ))
        assertEquals(TunerGuidance(TunerCue.DOWN, 3), hear(expired.withSelectedString(3), G3_HERTZ).guidance())
    }

    @Test
    fun `a tap identifies the overshot peg without trusting its old pitch`() {
        val retune = state(lowCSharp).withTuning(standard)
        val sample = reading(0.0, StringMatch.AMBIGUOUS)
        val selected = retune.copy(reading = sample).withSelectedString(3)
        assertEquals(TunerGuidance(TunerCue.DOWN, 2), hear(selected, 220.0).guidance())
        assertFalse(selected.withChecks(setOf(3)).unsureStrings.contains(3))
        assertEquals(TunerCue.CHECK_STRING, hear(retune.withSelectedString(3), 220.0).guidance().cue)
    }

    @Test
    fun `a distant reading gets a direction only when the string is known`() {
        fun guide(cents: Double, match: StringMatch) = state(standard).copy(reading = reading(cents, match)).guidance()

        assertEquals(TunerGuidance(TunerCue.DOWN, 4), guide(400.0, StringMatch.KNOWN))
        assertEquals(TunerGuidance(TunerCue.UP, 2), guide(-160.0, StringMatch.KNOWN))
        assertEquals(TunerGuidance(TunerCue.CHECK_STRING), guide(-160.0, StringMatch.NEAREST))
        assertEquals(TunerGuidance(TunerCue.CHOOSE_STRING), guide(0.0, StringMatch.AMBIGUOUS))
        for (match in listOf(StringMatch.KNOWN, StringMatch.NEAREST)) {
            assertEquals(TunerGuidance(TunerCue.UP), guide(-100.0, match))
            assertEquals(TunerGuidance(TunerCue.HOLD), guide(2.0, match))
        }
    }

    @Test
    fun `another string near the selected target gets no direction`() {
        val retuning = state(lowCSharp).copy(startNotes = standard.notesLowToHigh)
        // The player selected string 2, but untouched string 3 sounds. It has to go down to E3, not up to G sharp 3.
        val manual = hear(retuning.copy(mode = TunerMode.MANUAL, selectedString = 4), 196.0)
        assertEquals(StringMatch.NEAREST, manual.reading?.match)
        assertEquals(-99.98, requireNotNull(manual.reading).cents, 0.01)
        assertEquals(TunerGuidance(TunerCue.CHECK_STRING), manual.guidance())

        assertEquals(TunerGuidance(TunerCue.DOWN, 3), hear(retuning, 196.0).guidance())
        // The selected string itself keeps its direction on the whole way down.
        val selected = hear(retuning.copy(mode = TunerMode.MANUAL, selectedString = 4), 246.94)
        assertEquals(TunerGuidance(TunerCue.DOWN, 3), selected.guidance())
        assertEquals(
            TunerGuidance(TunerCue.DOWN),
            hear(retuning.copy(mode = TunerMode.CHROMATIC), 199.0).guidance(),
        )
    }

    @Test
    fun `a saved retune restores the safe direction and the progress`() {
        val saved = state(lowCSharp).copy(startNotes = standard.notesLowToHigh).withChecks(setOf(0, 1))
        val restored = restart(saved, ageMillis = RetuneCodec.MAX_AGE_MILLIS)

        assertEquals(saved.startNotes, restored.startNotes)
        assertEquals(setOf(0, 1), restored.checkedStrings)
        assertEquals(listOf(0, 0, -3, -3, -3, -3), restored.pendingMoves)
        assertEquals(2, restored.hintedString)
        assertFalse(restored.asksForStrings)
        assertEquals(TunerGuidance(TunerCue.DOWN, 3), hear(restored, G3_HERTZ).guidance())

        // A finished tuning starts each session with new checks and never asks, however old it is.
        val finished = saved.withChecks(lowCSharp.notesLowToHigh.indices.toSet())
        val nextWeek = restart(finished, ageMillis = 7 * RetuneCodec.MAX_AGE_MILLIS)
        assertNull(nextWeek.startNotes)
        assertEquals(emptySet(), nextWeek.checkedStrings)
        assertFalse(nextWeek.asksForStrings)
    }

    @Test
    fun `an expired retune gives no direction until the player confirms the strings`() {
        val saved = state(lowCSharp).copy(startNotes = standard.notesLowToHigh).withChecks(setOf(0))
        val expired = restart(saved, ageMillis = RetuneCodec.MAX_AGE_MILLIS + 1)

        assertTrue(expired.asksForStrings)
        assertEquals(TunerCue.CHOOSE_STRING, expired.guidance().cue, "The question does not wait for a pitch")
        assertNoDirection(hear(expired, G3_HERTZ))
        assertEquals(emptySet(), expired.checkedStrings)
        assertNull(expired.nextString)

        // The notes were kept, so one answer continues the retune, and the answer lasts.
        assertEquals(saved.startNotes, expired.resumableNotes)
        val continued = restart(expired.withConfirmedStrings(atStartNotes = true), ageMillis = 1_000)
        assertEquals(saved.startNotes, continued.startNotes)
        assertEquals(TunerGuidance(TunerCue.DOWN, 3), hear(continued, G3_HERTZ).guidance())

        val near = restart(expired.withConfirmedStrings(atStartNotes = false), ageMillis = 1_000)
        assertNull(near.startNotes)
        assertFalse(near.asksForStrings)
        assertEquals(TunerGuidance(TunerCue.HOLD), hear(near, 207.65).guidance())

        // An unanswered question must not expire into trust after the next save.
        assertTrue(restart(expired.withChecks(setOf(5)), ageMillis = 1_000).asksForStrings)
    }

    @Test
    fun `an update without a record asks only about an unusual tuning`() {
        assertFalse(state(standard).withSavedStrings(null).asksForStrings)

        val updated = state(lowCSharp).withSavedStrings(null)
        assertTrue(updated.asksForStrings)
        assertNull(updated.resumableNotes, "There is nothing to continue")
        assertNoDirection(hear(updated, G3_HERTZ))
        assertNoDirection(hear(updated, 207.65), "An exact target can be another string on its way")

        // A record that cannot be read proves nothing, even for the usual tuning.
        assertTrue(state(standard).withSavedStrings(SavedStrings(emptyList())).asksForStrings)
    }

    @Test
    fun `tapping each string is enough to confirm an unsure instrument`() {
        var current = state(lowCSharp).withSavedStrings(null)
        for (string in listOf(3, 0, 1, 2, 4, 5)) {
            assertTrue(current.asksForStrings)
            val tapped = current.withSelectedString(string)
            assertTrue(tapped.autoPaused)
            assertFalse(tapped.asksForStrings)
            val heard = hear(tapped, hertz(standard.notesLowToHigh[string].value.toDouble()))
            assertEquals(TunerGuidance(TunerCue.DOWN, 3), heard.guidance(), "string index $string")
            assertEquals(string, heard.namedString(heard.guidance()))

            val tuned = hear(tapped, hertz(lowCSharp.notesLowToHigh[string].value.toDouble()))
            current = tuned.withChecks(tuned.checksAfter(tuned.reading, confirmed = true)).withMode(TunerMode.AUTO)
        }
        assertFalse(current.asksForStrings)
        assertNull(current.startNotes)
        assertEquals(SavedStrings(lowCSharp.notesLowToHigh), current.savedStrings)
    }

    @Test
    fun `looking at an unrelated tuning does not invent a history`() {
        val standardA = preset("guitar-6-standard-a")
        val bass = preset("bass-4-standard")

        // Seven semitones are too far for the same strings, but the old notes stay valid for the next choice.
        val far = state(standard).withTuning(standardA)
        assertTrue(far.asksForStrings)
        assertNull(far.resumableNotes)
        assertNoDirection(hear(far, G3_HERTZ))
        val back = far.withTuning(lowCSharp)
        assertEquals(standard.notesLowToHigh, back.startNotes)
        assertEquals(TunerGuidance(TunerCue.DOWN, 3), hear(back, G3_HERTZ).guidance())
        assertFalse(far.withTuning(standard).asksForStrings)

        // The bass replaces the notes of the guitar, so an unusual guitar tuning needs an answer.
        val viaBass = state(standard).withTuning(bass)
        assertFalse(viaBass.asksForStrings)
        assertNoDirection(hear(viaBass.withTuning(lowCSharp), G3_HERTZ))
        assertFalse(viaBass.withTuning(standard).asksForStrings)
    }

    @Test
    fun `an unsure instrument stays unsure after another tuning is selected`() {
        val moved = state(lowCSharp).withSavedStrings(null).withTuning(dropC)
        assertTrue(moved.asksForStrings)
        assertEquals(lowCSharp.notesLowToHigh, moved.resumableNotes)
        assertNoDirection(hear(moved, G3_HERTZ))
    }

    @Test
    fun `pegs show the live distance of the known string and nothing for an unknown one`() {
        val retuning = state(lowCSharp).copy(startNotes = standard.notesLowToHigh)
        fun moves(shown: TunerUiState) = shown.pegMoves(shown.guidance())

        assertEquals(List(6) { -3 }, moves(retuning))
        // String 3 is already on its way down. Its planned three semitones would be wrong now.
        assertEquals(listOf(-3, -3, -3, -2, -3, -3), moves(hear(retuning, hertz(53.8))))
        assertEquals(listOf(-3, -3, -3, 0, -3, -3), moves(hear(retuning, hertz(52.0))))

        // G3 fits strings 2 and 3 after a change to Standard C.
        val tied = hear(state(preset("guitar-6-standard-c")).copy(startNotes = standard.notesLowToHigh), G3_HERTZ)
        assertNoDirection(tied)
        val mismatch = hear(retuning.copy(mode = TunerMode.MANUAL, selectedString = 4), G3_HERTZ)
        assertEquals(emptyList(), moves(mismatch))
        assertEquals(4, mismatch.namedString(mismatch.guidance()), "The selected string stays highlighted")
        assertEquals(lowCSharp.notesLowToHigh[4], mismatch.shownNote(mismatch.guidance()))
    }

    @Test
    fun `a far pitch in Auto highlights no string and shows the note that sounds`() {
        val far = hear(state(standard), hertz(47.0))
        assertEquals(TunerCue.CHECK_STRING, far.guidance().cue)
        assertNoDirection(far)
    }

    @Test
    fun `a tap during a retune pauses Auto until that string is in tune and silent`() {
        val retuning = state(dropC).copy(startNotes = standard.notesLowToHigh)
        assertEquals(0, retuning.hintedString)

        val tapped = retuning.withSelectedString(3)
        assertEquals(TunerMode.MANUAL, tapped.mode)
        assertTrue(tapped.autoPaused)
        assertNull(tapped.hintedString, "The tapped string comes before the next one")
        assertFalse(tapped.resumesAuto)

        val note = dropC.notesLowToHigh[3]
        val tuned = TunerReading(note, note, 174.61, 0.0, inTune = true, match = StringMatch.KNOWN)
        val sounding = tapped.copy(reading = tuned).withChecks(tapped.checksAfter(tuned, confirmed = true))
        assertFalse(sounding.resumesAuto)
        assertEquals(0, sounding.hintedString)
        assertTrue(sounding.copy(reading = null).resumesAuto)

        // The next string can start before silence. Its pitch must not undo the check.
        val other = tuned.copy(cents = -300.0, inTune = false, match = StringMatch.NEAREST)
        assertEquals(setOf(3), sounding.checksAfter(other, confirmed = false))
        assertTrue(sounding.copy(reading = other).resumesAuto)

        val resumed = sounding.withMode(TunerMode.AUTO)
        assertFalse(resumed.autoPaused)
        assertEquals(0, resumed.hintedString)
        // A second tap on a checked string waits for a new check, but keeps its retune progress.
        val again = resumed.withSelectedString(3)
        assertFalse(again.resumesAuto)
        assertEquals(resumed.startNotes, again.startNotes)
    }

    @Test
    fun `a tap outside a retune selects Manual for good`() {
        val tapped = state(standard).copy(checkedStrings = setOf(3)).withSelectedString(3)
        assertEquals(TunerMode.MANUAL, tapped.mode)
        assertFalse(tapped.autoPaused)
        assertEquals(setOf(3), tapped.checkedStrings)
        assertFalse(state(dropC).copy(mode = TunerMode.MANUAL, startNotes = standard.notesLowToHigh).withSelectedString(3).autoPaused)
    }

    @Test
    fun `a full retune never names another string or turns a peg the wrong way`() {
        var frames = 0
        for (from in TuningCatalog.presets) {
            for (to in TuningCatalog.presets) {
                val starts = retuneStarts(from, from.notesLowToHigh, to) ?: continue
                frames += followSuggestedOrder(state(to).copy(startNotes = starts), "${from.id} to ${to.id}")
            }
        }
        assertTrue(frames > 10_000, "Only $frames readings were checked")
    }

    private fun followSuggestedOrder(initial: TunerUiState, change: String): Int {
        var state = initial
        var now = 0L
        var frames = 0
        val engine = TunerEngine { now }
        while (true) {
            val string = state.nextString ?: break
            val target = state.tuning.notesLowToHigh[string]
            var pitch = state.knownNotes[string].value.toDouble()
            val wrongWay = if (target.value < pitch) TunerCue.UP else TunerCue.DOWN
            while (abs(target.value - pitch) > 0.01) {
                // The player plucks again while turning the peg.
                now += if (frames++ % 7 == 0) 500L else 43L
                val heard = engine.update(
                    PitchEstimate(440.0 * 2.0.pow((pitch - 69.0) / 12.0), 0.95, 0.2),
                    TunerMode.AUTO, state.tuning, 0, state.referencePitch, state.audioSettings, state.startNotes,
                )
                val cue = state.copy(reading = heard).guidance().cue
                assertNotEquals(wrongWay, cue, "$change, string index $string at $pitch")
                if (cue != TunerCue.CHOOSE_STRING) {
                    assertEquals(target, heard.target, "$change, string index $string at $pitch")
                }
                pitch += (target.value - pitch).coerceIn(-0.1, 0.1)
            }
            state = state.withChecks(state.checkedStrings + string)
        }
        assertNull(state.startNotes, change)
        return frames
    }

    @Test
    fun `confirmed strings start at their target even after the check is lost`() {
        val retuning = state(dropC).copy(startNotes = standard.notesLowToHigh)
        assertEquals(listOf(-4, -2, -2, -2, -2, -2), retuning.pendingMoves)
        assertEquals(0, retuning.nextString)

        val checked = retuning.withChecks(setOf(0))
        assertEquals(listOf(0, -2, -2, -2, -2, -2), checked.pendingMoves)
        assertEquals(1, checked.nextString)
        assertEquals(checked.startNotes, checked.withChecks(emptySet()).startNotes)
        assertEquals(checked.startNotes, checked.withoutReading().startNotes)

        val finished = checked.withChecks(dropC.notesLowToHigh.indices.toSet())
        assertNull(finished.startNotes)
        assertNull(finished.nextString)
        assertEquals(dropC.notesLowToHigh, finished.knownNotes)
    }

    @Test
    fun `raising starts with the highest string`() {
        val raising = state(standard).copy(startNotes = dropC.notesLowToHigh)
        assertEquals(5, raising.nextString)
        assertEquals(4, raising.withChecks(setOf(5)).nextString)
    }

    @Test
    fun `an ambiguous reading selects and checks no string`() {
        val note = standard.notesLowToHigh[0]
        val sample = TunerReading(note, note, 82.41, 0.0, inTune = false, match = StringMatch.AMBIGUOUS)
        val ambiguous = state(standard).copy(reading = sample, checkedStrings = setOf(0))
        assertNull(ambiguous.activeStringIndex)
        assertEquals(setOf(0), ambiguous.checksAfter(sample, confirmed = false))
    }

    @Test
    fun `a tracker reset keeps an overshot string unconfirmed until a new check`() {
        val retune = state(lowCSharp).withTuning(standard)
        val engine = TunerEngine()
        for (pitch in 520..570) {
            engine.update(
                PitchEstimate(hertz(pitch / 10.0), 0.95, 0.2), TunerMode.AUTO, standard, 0,
                retune.referencePitch, retune.audioSettings, retune.startNotes,
            )
        }
        val uncertain = retune.copy(checkedStrings = setOf(3)).withUnresolvedPegs(engine.unresolvedPegs)
        engine.reset()
        assertTrue(uncertain.checkedStrings.isEmpty())
        val restored = restart(uncertain, 1)
        assertEquals(setOf(3), restored.unsureStrings)
        assertNoDirection(hear(restored, 220.0))
        assertEquals(TunerGuidance(TunerCue.DOWN, 2), hear(restored.withSelectedString(3), 220.0).guidance())
    }

    /** Saves [last] and reads it again in a new session. */
    private fun restart(last: TunerUiState, ageMillis: Long): TunerUiState {
        val saved = requireNotNull(RetuneCodec.decode(RetuneCodec.encode(last.savedStrings, 0), ageMillis))
        return state(last.tuning).withSavedStrings(saved)
    }

    private fun assertNoDirection(state: TunerUiState, message: String? = null) {
        val guidance = state.guidance()
        assertFalse(guidance.stringKnown, message)
        assertNull(state.namedString(guidance), message)
        assertEquals(emptyList(), state.pegMoves(guidance), message)
        assertEquals(state.reading?.detected, state.shownNote(guidance), message)
        assertEquals(false, state.reading?.inTune, message)
    }

    private fun hertz(pitch: Double): Double = 440.0 * 2.0.pow((pitch - 69.0) / 12.0)

    private fun preset(id: String): TuningPreset = requireNotNull(TuningCatalog.byId(id))

    private fun hear(state: TunerUiState, hertz: Double): TunerUiState = state.copy(
        reading = TunerEngine().update(
            PitchEstimate(hertz, 0.95, 0.2), state.mode, state.tuning, state.selectedString,
            state.referencePitch, state.audioSettings, state.startNotes, state.unsureStrings,
        ),
    )

    private fun reading(cents: Double, match: StringMatch): TunerReading =
        TunerReading(MidiNote(40), MidiNote(40), 82.41, cents, inTune = false, match = match)

    private fun state(tuning: TuningPreset) = TunerUiState(
        mode = TunerMode.AUTO,
        tuning = tuning,
        selectedString = 0,
        headstockLayout = tuning.layouts.first(),
        referencePitch = ReferencePitch(440.0),
        notation = NoteNotation.SHARPS,
        favoriteIds = emptySet(),
        customTunings = emptyList(),
        reading = null,
        microphoneGranted = true,
        microphonePermanentlyDenied = false,
        listening = true,
        referenceTonePlaying = false,
        error = null,
    )

    private companion object {
        const val G3_HERTZ = 196.0
    }
}
