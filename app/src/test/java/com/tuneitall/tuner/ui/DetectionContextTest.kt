package com.tuneitall.tuner.ui

import com.tuneitall.tuner.audio.TunerProfile
import com.tuneitall.tuner.model.ReferencePitch
import com.tuneitall.tuner.model.TuningCatalog
import com.tuneitall.tuner.storage.NoteNotation
import com.tuneitall.tuner.tuner.TunerMode
import com.tuneitall.tuner.tuner.TunerReading
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DetectionContextTest {
    private val standard = requireNotNull(TuningCatalog.byId("guitar-6-standard"))
    private val dropD = requireNotNull(TuningCatalog.byId("guitar-6-drop-d"))
    private val state = TunerUiState(
        mode = TunerMode.AUTO,
        tuning = standard,
        selectedString = 0,
        headstockLayout = standard.layouts.first(),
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
        audioSettings = TunerProfile.BALANCED.settings,
    )

    @Test
    fun `string checks require confirmation, survive silence and clear on loss of tuning`() {
        val note = standard.notesLowToHigh[1]
        val reading = TunerReading(note, note, 110.0, 0.0, true)
        assertTrue(state.checksAfter(reading, false).isEmpty())
        val stable = state.checksAfter(reading, true)
        assertEquals(setOf(1), stable)
        val drift = reading.copy(inTune = false, cents = -12.0)
        val lastFrame = state.checksAfter(drift, true, stable)
        assertEquals(setOf(1), state.checksAfter(null, false, lastFrame))
        assertTrue(state.checksAfter(drift, false, stable).isEmpty())
        assertTrue(state.copy(checkedStrings = stable).withoutReading().checkedStrings.isEmpty())
        assertTrue(state.copy(mode = TunerMode.CHROMATIC).checksAfter(reading, true).isEmpty())
    }

    @Test
    fun `a delayed display still receives checks when the next sample is silence`() {
        val note = standard.notesLowToHigh[1]
        val reading = TunerReading(note, note, 110.0, 0.0, true)
        for (hold in listOf(0L, 1_000L)) {
            val display = com.tuneitall.tuner.tuner.TunerReadingRetainer()
            display.update(reading, 0, hold)
            val checked = state.checksAfter(reading, true)
            val visible = display.update(null, 50, hold)
            assertEquals(if (hold == 0L) null else reading, visible)
            assertEquals(setOf(1), state.checksAfter(null, true, checked))
        }
    }

    @Test
    fun `unison strings need a manual selection and keep their own checks`() {
        val note = standard.notesLowToHigh.first()
        val unison = standard.copy(notesLowToHigh = standard.notesLowToHigh.toMutableList().apply { set(1, note) })
        val reading = TunerReading(note, note, 82.41, 0.0, true)
        val auto = state.copy(tuning = unison, reading = reading)
        assertTrue(auto.checksAfter(reading, true).isEmpty())
        val manual = auto.copy(mode = TunerMode.MANUAL, selectedString = 1)
        assertEquals(1, manual.activeStringIndex)
        assertEquals(setOf(1), manual.checksAfter(reading, true))
    }

    @Test
    fun `detection context rejects every audio-affecting change`() {
        assertTrue(sameDetectionContext(state, state))
        assertFalse(sameDetectionContext(state, state.copy(mode = TunerMode.MANUAL)))
        assertFalse(sameDetectionContext(state, state.copy(tuning = dropD)))
        assertFalse(sameDetectionContext(state, state.copy(selectedString = 1)))
        assertFalse(sameDetectionContext(state, state.copy(referencePitch = ReferencePitch(441.0))))
        assertFalse(
            sameDetectionContext(
                state,
                state.copy(audioSettings = state.audioSettings.copy(noiseRejection = 31)),
            ),
        )
    }

    @Test
    fun `equal fields with a new session or revision are stale`() {
        val captured = DetectionCallbackToken(
            state = state,
            audioSessionGeneration = 10L,
            detectionContextRevision = 20L,
        )

        assertTrue(isCurrentDetectionCallback(captured, state, 10L, 20L))
        assertFalse(isCurrentDetectionCallback(captured, state, 11L, 20L))
        assertFalse(isCurrentDetectionCallback(captured, state, 10L, 21L))
    }

    @Test
    fun `generation change blocks downstream mutation when fields are equal`() {
        val captured = DetectionCallbackToken(
            state = state,
            audioSessionGeneration = 10L,
            detectionContextRevision = 20L,
        )
        var downstreamMutated = false

        val applied = mutateIfCurrentDetectionCallback(captured, state, 11L, 20L) {
            downstreamMutated = true
        }

        assertFalse(applied)
        assertFalse(downstreamMutated)
    }
}
