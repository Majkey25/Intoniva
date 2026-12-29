package com.tuneitall.tuner.tuner

import com.tuneitall.tuner.audio.PitchEstimate
import com.tuneitall.tuner.audio.TunerAudioSettings
import com.tuneitall.tuner.model.MidiNote
import com.tuneitall.tuner.model.ReferencePitch
import com.tuneitall.tuner.model.TuningCatalog
import com.tuneitall.tuner.model.TuningPreset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RetuneTrackerTest {
    private val standard = preset("guitar-6-standard")
    private val lowC = preset("guitar-6-standard-c")
    private val lowB = preset("guitar-6-standard-b")
    private val reference = ReferencePitch(440.0)

    @Test
    fun `an untouched string is never mistaken for another one after any supported tuning change`() {
        var changes = 0
        for (from in TuningCatalog.presets) {
            for (to in TuningCatalog.presets) {
                val starts = retuneStarts(from, from.notesLowToHigh, to) ?: continue
                changes++
                starts.forEachIndexed { index, start ->
                    for (offset in listOf(-0.3, 0.0, 0.3)) {
                        val match = RetuneTracker(starts, to.notesLowToHigh).update(start.value + offset, starts)
                        // Asking the player is safe. Naming another string is not.
                        val target = match.string?.let { to.notesLowToHigh[it] } ?: to.notesLowToHigh[index]
                        assertEquals(to.notesLowToHigh[index], target, "${from.id} to ${to.id}, string index $index")
                    }
                }
            }
        }
        assertTrue(changes > 300, "Only $changes tuning changes were checked")
    }

    @Test
    fun `the low E goes down to C instead of up to the neighboring F`() {
        val untouched = hear(TunerEngine(), 40.0, lowC, startNotes = null)
        assertEquals(MidiNote(41), untouched.target, "Without start notes, the nearest target is the wrong string")
        assertTrue(untouched.cents < 0.0)

        val guided = hear(TunerEngine(), 40.0, lowC, standard.notesLowToHigh)
        assertEquals(MidiNote(36), guided.target)
        assertEquals(StringMatch.KNOWN, guided.match)
        assertEquals(400.0, guided.cents, 1e-6)
    }

    @Test
    fun `a pitch that fits two strings is not confirmed until the peg moves`() {
        val engine = TunerEngine()
        // An untouched string 6 and a finished string 5 are both E2.
        val tied = hear(engine, 40.0, lowB, standard.notesLowToHigh)
        assertEquals(StringMatch.AMBIGUOUS, tied.match)
        assertFalse(tied.inTune)
        assertEquals(MidiNote(40), tied.target)

        var reading = tied
        var pitch = 40.0
        while (pitch > 39.0) {
            pitch -= 0.1
            reading = hear(engine, pitch, lowB, standard.notesLowToHigh)
        }
        assertEquals(MidiNote(35), reading.target)
        assertEquals(StringMatch.KNOWN, reading.match)
    }

    @Test
    fun `a silent turn after a tie cannot send the player further past the target`() {
        val starts = standard.notesLowToHigh
        for (gap in listOf(20L, 300L)) {
            var now = 0L
            val engine = TunerEngine { now }
            // Either string 3 moving down from G3 or string 2 arriving at F sharp 3.
            assertEquals(StringMatch.AMBIGUOUS, hear(engine, 54.4, lowB, starts).match)
            now += gap
            // Below the D3 target, a guess of string 4 would tell the player to go even lower.
            repeat(3) {
                val reading = hear(engine, 49.4, lowB, starts)
                assertEquals(StringMatch.AMBIGUOUS, reading.match)
                assertFalse(reading.inTune)
                assertTrue(engine.unresolvedPegs.isEmpty())
                now += 20
            }
        }
    }

    @Test
    fun `plucking the same open note twice still allows a continuous turn to reach the goal`() {
        val starts = standard.notesLowToHigh
        for (start in listOf(40, 50)) {
            var now = 0L
            val engine = TunerEngine { now }
            val first = if (start == 40) 40.0 else 54.4
            assertEquals(StringMatch.AMBIGUOUS, hear(engine, first, lowB, starts).match)
            now += 300
            val goal = start - 5
            for (step in start * 10 downTo goal * 10) {
                val reading = hear(engine, step / 10.0, lowB, starts)
                if (step <= start * 10 - 10) {
                    assertEquals(StringMatch.KNOWN, reading.match)
                    assertEquals(MidiNote(goal), reading.target)
                }
                now += 20
            }
            val beyond = hear(engine, goal - 0.6, lowB, starts)
            if (start == 40) {
                // There is no lower neighbor. Keep guiding the lowest string back up to B1.
                assertEquals(StringMatch.KNOWN, beyond.match)
                assertEquals(MidiNote(35), beyond.target)
                assertTrue(beyond.cents < 0)
            } else {
                assertEquals(StringMatch.AMBIGUOUS, beyond.match)
                assertEquals(setOf(2), engine.unresolvedPegs)
            }
        }
    }

    @Test
    fun `a repeated open string can reach its target for every supported retuning`() {
        for (from in TuningCatalog.presets) {
            for (to in TuningCatalog.presets) {
                val starts = retuneStarts(from, from.notesLowToHigh, to) ?: continue
                val targets = to.notesLowToHigh
                for (i in starts.indices) {
                    if (starts[i] == targets[i]) continue
                    val tracker = RetuneTracker(starts, targets)
                    val start = starts[i].value * 10
                    val goal = targets[i].value * 10
                    tracker.update(start / 10.0, starts)
                    tracker.startNewPluck()
                    val path = if (goal > start) start..goal else start downTo goal
                    for (step in path) {
                        val match = tracker.update(step / 10.0, starts)
                        if (step == goal || match.string != null) {
                            assertEquals(targets[i], match.string?.let { targets[it] }, "${from.id} to ${to.id}, string $i at $step")
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `a continuous turn through a tied target cannot point further past it`() {
        fun checkTurn(from: TuningPreset, to: TuningPreset, tenths: IntProgression) {
            val starts = from.notesLowToHigh
            val tracker = RetuneTracker(starts, to.notesLowToHigh)
            for (step in tenths) {
                val match = tracker.update(step / 10.0, starts)
                assertEquals(StringMatch.AMBIGUOUS, match.match, "pitch ${step / 10.0}")
                assertNull(match.string)
            }
            tracker.startNewPluck()
            val next = tracker.update(tenths.last / 10.0, starts)
            assertEquals(StringMatch.AMBIGUOUS, next.match)
            assertNull(next.string)
        }

        checkTurn(lowB, standard, 548..556)
        checkTurn(standard, lowB, 542 downTo 534)
    }

    @Test
    fun `a second tied pluck cannot point further past a possible target`() {
        val starts = standard.notesLowToHigh
        for ((first, start, end) in listOf(
            Triple(54.4, 540, 534),
            Triple(54.4, 498, 490),
            Triple(59.0, 544, 534),
        )) {
            val tracker = RetuneTracker(starts, lowB.notesLowToHigh)
            assertEquals(StringMatch.AMBIGUOUS, tracker.update(first, starts).match)
            tracker.startNewPluck()
            for (step in start downTo end) {
                assertEquals(StringMatch.AMBIGUOUS, tracker.update(step / 10.0, starts).match)
            }
        }
    }

    @Test
    fun `a silent partial turn must not confirm the neighboring string`() {
        val starts = standard.notesLowToHigh
        for (previous in listOf(55.0, 54.6, 45.0, null)) {
            val tracker = RetuneTracker(starts, lowB.notesLowToHigh)
            if (previous != null) {
                tracker.update(previous, starts)
                tracker.startNewPluck()
            }
            repeat(5) { assertEquals(StringMatch.AMBIGUOUS, tracker.update(53.98, starts).match) }
        }
    }

    @Test
    fun `a pluck halfway through a known turn does not flag an untouched neighbor`() {
        val starts = standard.notesLowToHigh
        val tracker = RetuneTracker(starts, preset("guitar-6-standard-d").notesLowToHigh)
        tracker.update(45.0, starts)
        tracker.startNewPluck()
        for (step in 400 downTo 390) tracker.update(step / 10.0, starts)
        tracker.startNewPluck()
        assertEquals(RetuneMatch(0, StringMatch.KNOWN), tracker.update(39.0, starts))
        assertTrue(tracker.unresolvedPegs.isEmpty())
    }

    @Test
    fun `a note heard before another string cannot clear a possible overshoot`() {
        fun checkTurn(from: TuningPreset, to: TuningPreset, first: Double, other: Double, last: Double) {
            val starts = from.notesLowToHigh
            val tracker = RetuneTracker(starts, to.notesLowToHigh)
            assertEquals(StringMatch.KNOWN, tracker.update(first, starts).match)
            tracker.startNewPluck()
            assertEquals(StringMatch.KNOWN, tracker.update(other, starts).match)
            tracker.startNewPluck()
            assertEquals(StringMatch.AMBIGUOUS, tracker.update(last, starts).match)
        }
        checkTurn(standard, preset("guitar-6-standard-d"), 54.4, 59.0, 54.0)
        checkTurn(lowC, standard, 55.6, 51.0, 55.9)
    }

    @Test
    fun `a silent turn can land on the open note of a neighboring string`() {
        val starts = standard.notesLowToHigh
        for (next in listOf(55.5, 55.2, 55.0)) {
            val tracker = RetuneTracker(starts, lowB.notesLowToHigh)
            assertEquals(4, tracker.update(57.5, starts).string)
            tracker.startNewPluck()
            repeat(3) { assertEquals(StringMatch.AMBIGUOUS, tracker.update(next, starts).match) }
        }
    }

    @Test
    fun `a later tie cannot hide an overshoot of a string heard moving`() {
        val starts = standard.notesLowToHigh
        val tracker = RetuneTracker(starts, lowB.notesLowToHigh)
        assertEquals(3, tracker.update(51.0, starts).string)
        tracker.startNewPluck()
        assertEquals(StringMatch.AMBIGUOUS, tracker.update(50.0, starts).match)
        tracker.startNewPluck()
        assertEquals(StringMatch.AMBIGUOUS, tracker.update(49.4, starts).match)
        assertEquals(setOf(3), tracker.unresolvedPegs)
    }

    @Test
    fun `a turn that started beyond a tied target cannot silently switch to a third string`() {
        val starts = standard.notesLowToHigh
        val tracker = RetuneTracker(starts, lowB.notesLowToHigh)
        tracker.update(54.4, starts)
        tracker.startNewPluck()
        for (step in 494 downTo 444) {
            assertEquals(StringMatch.AMBIGUOUS, tracker.update(step / 10.0, starts).match)
        }
        assertEquals(setOf(2), tracker.unresolvedPegs)
        tracker.startNewPluck()
        assertEquals(StringMatch.AMBIGUOUS, tracker.update(44.4, starts).match)
    }

    @Test
    fun `a second pause while waiting for the string cannot introduce a wrong direction`() {
        val starts = standard.notesLowToHigh
        for (repeatLast in listOf(false, true)) {
            var now = 0L
            val engine = TunerEngine { now }
            hear(engine, 54.4, lowB, starts)
            now += 300
            for (step in 494 downTo 451) {
                assertEquals(StringMatch.AMBIGUOUS, hear(engine, step / 10.0, lowB, starts).match)
                now += 20
            }
            now += 300
            if (repeatLast) {
                hear(engine, 45.1, lowB, starts)
                now += 20
            }
            assertEquals(StringMatch.AMBIGUOUS, hear(engine, 44.4, lowB, starts).match)
            assertEquals(setOf(2), engine.unresolvedPegs)
        }
    }

    @Test
    fun `plucking again halfway through a known turn keeps its target`() {
        val starts = standard.notesLowToHigh
        val tracker = RetuneTracker(starts, lowB.notesLowToHigh)
        tracker.update(40.0, starts)
        tracker.startNewPluck()
        for (step in 400 downTo 380) tracker.update(step / 10.0, starts)
        tracker.startNewPluck()
        for (step in 380 downTo 350) {
            assertEquals(RetuneMatch(0, StringMatch.KNOWN), tracker.update(step / 10.0, starts))
        }
    }

    @Test
    fun `a G string near the B string target cannot confirm B after another pluck`() {
        val starts = standard.notesLowToHigh
        for (pitch in listOf(53.9, 53.98, 53.99)) {
            val tracker = RetuneTracker(starts, lowB.notesLowToHigh)
            tracker.update(59.0, starts)
            tracker.startNewPluck()
            for (step in 550 downTo 540) tracker.update(step / 10.0, starts)
            tracker.update(pitch, starts)
            tracker.startNewPluck()
            val reading = tracker.update(pitch, starts)
            assertTrue(reading.string == null || reading.string == 3)
        }
    }

    @Test
    fun `a new pluck can resolve without forgetting a different possible turn`() {
        val starts = standard.notesLowToHigh
        for (sequence in listOf(
            listOf(50.0, 41.0, 39.0),
            listOf(45.0, 50.0, 39.4),
            listOf(54.4, 59.0, 48.9),
            listOf(54.4, 50.0, 45.0, 49.4),
        )) {
            val tracker = RetuneTracker(starts, lowB.notesLowToHigh)
            for (pitch in sequence.dropLast(1)) {
                tracker.update(pitch, starts)
                tracker.startNewPluck()
            }
            assertEquals(StringMatch.AMBIGUOUS, tracker.update(sequence.last(), starts).match, sequence.toString())
        }
    }

    @Test
    fun `one other open string does not block a continuous turn from the next open note`() {
        val starts = standard.notesLowToHigh
        for ((other, open, goal) in listOf(Triple(50, 40, 35), Triple(59, 50, 45), Triple(59, 55, 50))) {
            val tracker = RetuneTracker(starts, lowB.notesLowToHigh)
            tracker.update(other.toDouble(), starts)
            tracker.startNewPluck()
            for (step in open * 10 downTo goal * 10) {
                val match = tracker.update(step / 10.0, starts)
                // The B string can also sound at F sharp 3 (54) while the G string moves down.
                val neighbor = if (open == 55) 54 else open
                if (step < neighbor * 10 - 5) assertEquals(StringMatch.KNOWN, match.match)
                match.string?.let { assertEquals(MidiNote(goal), lowB.notesLowToHigh[it]) }
            }
        }
    }

    @Test
    fun `overshooting a continuous turn does not start tightening the next string`() {
        val starts = preset("guitar-6-standard-c-sharp").notesLowToHigh
        val tracker = RetuneTracker(starts, standard.notesLowToHigh)
        for (tenth in 520..550) {
            assertEquals(3, tracker.update(tenth / 10.0, starts).string)
        }
        for (tenth in 558..560) {
            assertEquals(StringMatch.AMBIGUOUS, tracker.update(tenth / 10.0, starts).match)
        }
        assertEquals(3, tracker.update(55.0, starts).string)
        tracker.startNewPluck()
        assertEquals(StringMatch.AMBIGUOUS, tracker.update(56.0, starts).match)
        assertEquals(StringMatch.AMBIGUOUS, tracker.update(58.0, starts).match)
    }

    @Test
    fun `pausing after an overshoot does not turn the same pitch into a tightening prompt`() {
        for (tenth in listOf(560, 566, 570, 580)) checkOvershoot(tenth)
    }

    @Test
    fun `the same peg can move further past its target in silence`() {
        val starts = preset("guitar-6-standard-c-sharp").notesLowToHigh
        val tracker = RetuneTracker(starts, standard.notesLowToHigh)
        for (tenth in 520..566) tracker.update(tenth / 10.0, starts)
        tracker.startNewPluck()
        assertEquals(StringMatch.AMBIGUOUS, tracker.update(58.2, starts).match)
        assertEquals(3, tracker.update(55.0, starts).string)
        tracker.startNewPluck()
        assertEquals(5, tracker.update(64.0, starts).string)
    }

    @Test
    fun `a turn in silence stays ambiguous after plucking another string`() {
        val starts = preset("guitar-6-standard-c-sharp").notesLowToHigh
        for (end in listOf(552, 566, 570, 580)) {
            val tracker = RetuneTracker(starts, standard.notesLowToHigh)
            for (tenth in 520..end) tracker.update(tenth / 10.0, starts)
            tracker.startNewPluck()
            assertEquals(StringMatch.AMBIGUOUS, tracker.update(57.0, starts).match)
            tracker.startNewPluck()
            assertEquals(5, tracker.update(64.0, starts).string)
            assertEquals(setOf(3), tracker.unresolvedPegs)
            tracker.startNewPluck()
            assertEquals(StringMatch.AMBIGUOUS, tracker.update(57.0, starts).match)
            assertEquals(3, tracker.update(55.0, starts).string)
            assertTrue(tracker.unresolvedPegs.isEmpty())
        }
    }

    @Test
    fun `a repeated pitch just beyond the target cannot resolve an overshoot to the neighbor`() {
        val starts = preset("guitar-6-standard-c-sharp").notesLowToHigh
        val tracker = RetuneTracker(starts, standard.notesLowToHigh)
        for (pitch in listOf(55.0, 56.6, 64.0, 57.0)) {
            tracker.startNewPluck()
            tracker.update(pitch, starts)
        }
        repeat(5) { assertEquals(StringMatch.AMBIGUOUS, tracker.update(55.65, starts).match) }
        assertEquals(3, tracker.update(55.0, starts).string)
    }

    @Test
    fun `a silent turn can cross the target from partway along the path`() {
        val starts = preset("guitar-6-standard-c-sharp").notesLowToHigh
        val tracker = RetuneTracker(starts, standard.notesLowToHigh)
        for (tenth in 520..534) tracker.update(tenth / 10.0, starts)
        tracker.startNewPluck()
        assertEquals(StringMatch.AMBIGUOUS, tracker.update(56.0, starts).match)
    }

    @Test
    fun `moving to the next string leaves a confirmed low E alone`() {
        val targets = standard.notesLowToHigh
        val starts = targets.map { MidiNote(it.value - 1) }.toMutableList()
        val tracker = RetuneTracker(starts, targets)
        for (tenth in 390..400) tracker.update(tenth / 10.0, starts)
        starts[0] = targets[0]
        tracker.startNewPluck()
        assertEquals(RetuneMatch(1, StringMatch.KNOWN), tracker.update(44.0, starts))
        assertTrue(tracker.unresolvedPegs.isEmpty())
    }

    @Test
    fun `a silent crossing stays uncertain when another string interrupts a partial turn`() {
        val starts = preset("guitar-6-standard-c-sharp").notesLowToHigh
        for (end in listOf(526, 534)) {
            for (returnPitch in listOf(56.0, 57.0)) {
                val tracker = RetuneTracker(starts, standard.notesLowToHigh)
                for (step in 520..end) tracker.update(step / 10.0, starts)
                tracker.startNewPluck()
                assertEquals(5, tracker.update(64.0, starts).string)
                tracker.startNewPluck()
                assertEquals(StringMatch.AMBIGUOUS, tracker.update(returnPitch, starts).match)
                assertEquals(setOf(3), tracker.unresolvedPegs)
            }
        }
    }

    @Test
    fun `a confirmed G does not block the neighboring B even one semitone away`() {
        val starts = preset("guitar-6-standard-c-sharp").notesLowToHigh.toMutableList()
        val targets = standard.notesLowToHigh
        val tracker = RetuneTracker(starts, targets)
        for (step in 520..550) tracker.update(step / 10.0, starts)
        starts[3] = targets[3]
        tracker.startNewPluck()
        for (step in 560..590) {
            assertEquals(RetuneMatch(4, StringMatch.KNOWN), tracker.update(step / 10.0, starts))
            assertTrue(tracker.unresolvedPegs.isEmpty())
        }
    }

    @Test
    fun `a quick change after confirming G does not invalidate its check`() {
        val starts = preset("guitar-6-standard-c-sharp").notesLowToHigh.toMutableList()
        val targets = standard.notesLowToHigh
        val tracker = RetuneTracker(starts, targets)
        for (step in 520..550) tracker.update(step / 10.0, starts)
        starts[3] = targets[3]
        assertEquals(StringMatch.AMBIGUOUS, tracker.update(56.0, starts).match)
        assertTrue(tracker.unresolvedPegs.isEmpty())
        tracker.startNewPluck()
        assertEquals(RetuneMatch(4, StringMatch.KNOWN), tracker.update(56.0, starts))
    }

    @Test
    fun `plucking untouched strings in sequence does not register a turn`() {
        for (id in listOf("guitar-6-standard-e-flat", "guitar-6-drop-d", "guitar-6-standard-c-sharp")) {
            val starts = preset(id).notesLowToHigh
            for (offset in listOf(-0.2, 0.0, 0.2)) {
                val tracker = RetuneTracker(starts, standard.notesLowToHigh)
                starts.forEachIndexed { index, note ->
                    tracker.startNewPluck()
                    assertEquals(RetuneMatch(index, StringMatch.KNOWN), tracker.update(note.value + offset, starts))
                    assertTrue(tracker.unresolvedPegs.isEmpty())
                }
            }
        }
    }

    @Test
    fun `an interrupted pluck away from both starting pitches still needs a check`() {
        val starts = preset("guitar-6-standard-c-sharp").notesLowToHigh
        val tracker = RetuneTracker(starts, standard.notesLowToHigh)
        for (pitch in listOf(52.0, 64.0)) {
            tracker.update(pitch, starts)
            tracker.startNewPluck()
        }
        assertEquals(StringMatch.AMBIGUOUS, tracker.update(57.0, starts).match)
        assertEquals(setOf(3), tracker.unresolvedPegs)
    }

    @Test
    fun `a run of open strings can have ties but never leaves a peg marked as overshot`() {
        for (from in TuningCatalog.presets) {
            for (to in TuningCatalog.presets) {
                val starts = retuneStarts(from, from.notesLowToHigh, to) ?: continue
                val targets = to.notesLowToHigh
                for (order in listOf(starts.indices, starts.indices.reversed())) {
                    for (offset in listOf(-0.3, -0.2, 0.0, 0.2, 0.3)) {
                        val tracker = RetuneTracker(starts, targets)
                        for (index in order) {
                            tracker.startNewPluck()
                            val result = tracker.update(starts[index].value + offset, starts)
                            val context = "${from.id} to ${to.id}, string index $index, offset $offset"
                            assertTrue(tracker.unresolvedPegs.isEmpty(), context)
                            result.string?.let { assertEquals(targets[index], targets[it], context) }
                        }
                    }
                }
            }
        }
    }

    private fun checkOvershoot(end: Int) {
        val starts = preset("guitar-6-standard-c-sharp").notesLowToHigh
        var now = 0L
        val engine = TunerEngine { now }
        for (tenth in 520..end) {
            hear(engine, tenth / 10.0, standard, starts)
            now += 20
        }
        now += 300
        repeat(3) {
            val repeated = hear(engine, end / 10.0, standard, starts)
            assertEquals(StringMatch.AMBIGUOUS, repeated.match)
            assertFalse(repeated.inTune)
            now += 20
        }
        assertEquals(MidiNote(55), hear(engine, 55.0, standard, starts).target)
        now += 300
        assertEquals(MidiNote(64), hear(engine, 64.0, standard, starts).target)
    }

    @Test
    fun `another string remains available after pausing beyond the intended note`() {
        val starts = preset("guitar-6-standard-c-sharp").notesLowToHigh
        val tracker = RetuneTracker(starts, standard.notesLowToHigh)
        for (tenth in 520..570) tracker.update(tenth / 10.0, starts)
        tracker.startNewPluck()
        assertEquals(StringMatch.AMBIGUOUS, tracker.update(57.0, starts).match)
        tracker.startNewPluck()
        assertEquals(5, tracker.update(64.0, starts).string)
    }

    @Test
    fun `an overtone far from every string stays unidentified`() {
        val overtone = hear(TunerEngine(), 76.0, lowC, standard.notesLowToHigh)
        assertEquals(StringMatch.NEAREST, overtone.match)
    }

    @Test
    fun `a selected string keeps its direction unless the pitch belongs to another string`() {
        fun select(pitch: Double) = hear(TunerEngine(), pitch, standard, null, TunerMode.MANUAL)
        assertEquals(StringMatch.KNOWN, select(38.0).match)
        assertEquals(StringMatch.NEAREST, select(45.0).match)
    }

    @Test
    fun `an unsure string is never guessed but follows the selection of the player`() {
        val cSharp = preset("guitar-6-standard-c-sharp")
        val unsure = cSharp.notesLowToHigh.indices.toSet()
        // Untouched G3 is one semitone below the new G sharp 3 of string 2. Exact targets prove nothing either.
        for (pitch in listOf(55.0) + cSharp.notesLowToHigh.map { it.value.toDouble() }) {
            val auto = hear(TunerEngine(), pitch, cSharp, startNotes = null, unsureStrings = unsure)
            assertEquals(StringMatch.AMBIGUOUS, auto.match, "pitch $pitch")
            assertFalse(auto.inTune, "pitch $pitch")
        }
        val oneLeft = hear(TunerEngine(), 55.0, cSharp, standard.notesLowToHigh, unsureStrings = setOf(0))
        assertEquals(StringMatch.AMBIGUOUS, oneLeft.match)

        // In Standard C, G3 is also the exact target of string 2. The player still said that it is string 3.
        val selected = hear(
            TunerEngine(), 55.0, lowC, null, TunerMode.MANUAL, selectedString = 3, unsureStrings = setOf(3),
        )
        assertEquals(StringMatch.KNOWN, selected.match)
        assertEquals(400.0, selected.cents, 1e-6)
    }

    @Test
    fun `start notes survive only between tunings the same strings can reach`() {
        val known = standard.notesLowToHigh
        assertEquals(known, retuneStarts(standard, known, lowC))
        assertNull(retuneStarts(standard, known, standard))
        assertNull(retuneStarts(standard, known, preset("guitar-6-standard-a")))
        assertNull(retuneStarts(standard, known, preset("guitar-7-standard")))
        assertNull(retuneStarts(preset("ukulele-standard"), preset("ukulele-standard").notesLowToHigh, preset("violin-standard")))
        // String 6 is still at E2 when the player changes the plan from C to D.
        assertEquals(known, retuneStarts(lowC, known, preset("guitar-6-standard-d")))
    }

    private fun hear(
        engine: TunerEngine,
        pitch: Double,
        tuning: TuningPreset,
        startNotes: List<MidiNote>?,
        mode: TunerMode = TunerMode.AUTO,
        selectedString: Int = 0,
        unsureStrings: Set<Int> = emptySet(),
    ): TunerReading {
        val hertz = 440.0 * Math.pow(2.0, (pitch - 69.0) / 12.0)
        return engine.update(
            PitchEstimate(hertz, 0.95, 0.2), mode, tuning, selectedString, reference, TunerAudioSettings(), startNotes,
            unsureStrings,
        )
    }

    private fun preset(id: String): TuningPreset = requireNotNull(TuningCatalog.byId(id))
}
