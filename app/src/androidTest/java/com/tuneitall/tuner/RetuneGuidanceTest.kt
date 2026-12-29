package com.tuneitall.tuner

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.tuneitall.tuner.audio.PitchEstimate
import com.tuneitall.tuner.audio.YinPitchDetector
import com.tuneitall.tuner.model.MidiNote
import com.tuneitall.tuner.model.TuningCatalog
import com.tuneitall.tuner.model.TuningPreset
import com.tuneitall.tuner.storage.NoteNotation
import com.tuneitall.tuner.storage.UserPreferences
import com.tuneitall.tuner.tuner.MusicMath
import com.tuneitall.tuner.tuner.StringMatch
import com.tuneitall.tuner.tuner.TunerEngine
import com.tuneitall.tuner.tuner.TunerMode
import com.tuneitall.tuner.tuner.TunerReading
import com.tuneitall.tuner.tuner.pitchSearchRange
import com.tuneitall.tuner.ui.DetectionCallbackToken
import com.tuneitall.tuner.ui.TunerScreen
import com.tuneitall.tuner.ui.TunerUiState
import com.tuneitall.tuner.ui.TunerViewModel
import com.tuneitall.tuner.ui.TuningLibraryScreen
import com.tuneitall.tuner.ui.asksForStrings
import com.tuneitall.tuner.ui.formatNote
import com.tuneitall.tuner.ui.theme.TuneItAllTheme
import java.io.File
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Synthetic strings pass through the production detector, engine and screens. No microphone and no playback. */
class RetuneGuidanceTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val standard = preset("guitar-6-standard")
    private val lowCSharp = preset("guitar-6-standard-c-sharp")

    @Before
    @After
    fun clearPreferences() {
        context.getSharedPreferences("tuneitall_preferences", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun anUntouchedStringIsLoweredAfterATuningChange() {
        var state by mutableStateOf(hear(retuneFromStandardTo("guitar-6-standard-c-sharp"), G3_HERTZ))
        compose.setContent { TuneItAllTheme { Tuner(state) } }

        // The nearest new note is G♯3 on string 2, one semitone up. String 3 has to go down to E3.
        val lower = plural(R.plurals.guide_down_semitones, 3)
        compose.onNodeWithTag("tuner_subject").assertTextEquals(string(3, "E3"))
        compose.onNodeWithTag("tuner_direction").assertTextEquals(lower)
        compose.onNodeWithTag("detected_note").assertContentDescriptionEquals("E3")
        assertTrue("A known target needs its band", railShowsTarget())
        compose.onNodeWithContentDescription(string(3, "E3")).assertIsSelected().assert(hasState(lower))
        compose.onNodeWithTag("headstock_move_3", useUnmergedTree = true).assertTextEquals("3")
        compose.onNodeWithTag("string_hint").assertTextEquals(context.getString(R.string.guide_heard, "G3"))
        capture("retune_lower_string_3")

        compose.runOnIdle {
            val tuned = hear(state, E3_HERTZ).copy(tuningConfirmed = true)
            state = tuned.withChecks(tuned.checksAfter(tuned.reading, confirmed = true))
        }
        compose.onNodeWithTag("tuner_direction").assertTextEquals(context.getString(R.string.in_tune))
        compose.onNodeWithTag("headstock_move_3", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("headstock_move_6", useUnmergedTree = true).assertTextEquals("3")
        compose.onNodeWithTag("string_hint").assertTextEquals(context.getString(R.string.next_string, 6, "C♯2"))
        capture("retune_string_3_done")
    }

    @Test
    fun aPitchThatFitsTwoStringsAsksThePlayerToTapOne() {
        // G3 is the old note of string 3 and the new note of string 2.
        val state = hear(retuneFromStandardTo("guitar-6-standard-c"), G3_HERTZ)
        var tapped: Int? = null
        compose.setContent { TuneItAllTheme { Tuner(state) { tapped = it } } }

        compose.onNodeWithTag("tuner_direction").assertTextEquals(context.getString(R.string.guide_choose))
        compose.onNodeWithTag("detected_note").assertContentDescriptionEquals("G3")
        compose.onNodeWithTag("strings_question").assertDoesNotExist()
        assertNoTargetShown("G3")
        compose.onNodeWithTag("string_hint").assertDoesNotExist()
        capture("retune_choose_string")
        compose.onNodeWithContentDescription(string(3, "D♯3")).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(3, tapped) }
    }

    @Test
    fun manualModeGivesNoDirectionToAnotherString() {
        // String 2 is selected, but untouched string 3 sounds one semitone below the new note of string 2.
        val retuning = retuneFromStandardTo("guitar-6-standard-c-sharp")
        val state = hear(retuning.copy(mode = TunerMode.MANUAL, selectedString = 4), G3_HERTZ)
        compose.setContent { TuneItAllTheme { Tuner(state) } }

        compose.onNodeWithTag("tuner_direction").assertTextEquals(context.getString(R.string.guide_play_string, 2))
        compose.onNodeWithTag("detected_note").assertContentDescriptionEquals("G♯3")
        compose.onNodeWithContentDescription(string(2, "G♯3")).assertIsSelected()
        assertNoTargetShown("G3")
        compose.onNodeWithTag("string_hint").assertTextEquals(context.getString(R.string.tap_string_to_hear))
        capture("retune_manual_check_string")
    }

    @Test
    fun anUnfinishedRetuneKeepsItsProgressInANewProcess() {
        var shown by mutableStateOf<TunerUiState?>(null)
        val viewModel = newViewModel()
        val store = ViewModelStore().apply { put("retune-restore", viewModel) }
        compose.setContent { shown?.let { TuneItAllTheme { Tuner(it) } } }
        try {
            compose.runOnIdle {
                viewModel.selectTuning(lowCSharp)
                viewModel.selectStringAndPlayReference(0)
                playUntilConfirmedAndSilent(viewModel, lowCSharp.notesLowToHigh[0])
            }
            compose.waitUntil(2_000) { viewModel.uiState.value.mode == TunerMode.AUTO }
        } finally {
            compose.runOnIdle { store.clear() }
        }

        // A new view model reads only what the previous process saved.
        val restored = newViewModel()
        val state = restored.uiState.value.copy(microphoneGranted = true, listening = true)
        assertEquals(lowCSharp.id, state.tuning.id)
        assertEquals(listOf(lowCSharp.notesLowToHigh[0]) + standard.notesLowToHigh.drop(1), state.startNotes)
        compose.runOnIdle { shown = hear(state, G3_HERTZ) }
        compose.onNodeWithTag("strings_question").assertDoesNotExist()
        compose.onNodeWithTag("tuner_subject").assertTextEquals(string(3, "E3"))
        compose.onNodeWithTag("tuner_direction").assertTextEquals(plural(R.plurals.guide_down_semitones, 3))
        // The finished string looks finished, and the next one follows it.
        compose.onNodeWithTag("string_progress").assertTextEquals(context.getString(R.string.checked_strings, 1, 6))
        compose.onNodeWithTag("string_hint").assertTextEquals(context.getString(R.string.guide_heard, "G3"))
        compose.onNodeWithContentDescription(string(6, "C♯2")).assert(hasState(context.getString(R.string.in_tune)))
        compose.onNodeWithTag("headstock_move_6", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("headstock_move_5", useUnmergedTree = true).assertTextEquals("3")
        capture("retune_restored")

        compose.runOnIdle { restored.selectTuning(standard) }
        assertEquals(listOf(3, 0, 0, 0, 0, 0), newViewModel().uiState.value.pendingMoves)
    }

    @Test
    fun anExpiredRetuneAsksBeforeItGivesADirection() {
        savePreviousSession(record = "${System.currentTimeMillis() - DAY_MILLIS - 1_000}:37+,45,50,55,59,64")
        val viewModel = newViewModel()
        compose.setContent { TuneItAllTheme { TunerHearing(viewModel, G3_HERTZ) } }

        // The nearest target is one semitone above G3, on string 2. Tightening string 2 or 3 would be wrong.
        compose.onNodeWithTag("tuner_direction").assertTextEquals(context.getString(R.string.guide_choose))
        compose.onNodeWithTag("tuner_subject").assertTextEquals(context.getString(R.string.guide_heard, "G3"))
        compose.onNodeWithTag("cents_ruler").assertDoesNotExist()
        assertNoPegMoves()
        compose.onNodeWithTag("string_progress").assertTextEquals(context.getString(R.string.checked_strings, 0, 6))
        compose.onNodeWithTag("strings_near_tuning")
            .assertTextEquals(context.getString(R.string.strings_near_tuning, lowCSharp.name))
        val unchanged = context.getString(R.string.strings_unchanged, "C♯2 A2 D3 G3 B3 E4")
        capture("retune_confirm_strings")

        compose.onNodeWithTag("strings_unchanged").assertTextEquals(unchanged).performScrollTo().performClick()
        compose.onNodeWithTag("strings_question").assertDoesNotExist()
        compose.onNodeWithTag("tuner_subject").assertTextEquals(string(3, "E3"))
        compose.onNodeWithTag("tuner_direction").assertTextEquals(plural(R.plurals.guide_down_semitones, 3))
        assertEquals("The answer must last", emptySet<Int>(), newViewModel().uiState.value.unsureStrings)
    }

    @Test
    fun anUpdateWithoutAHistoryAcceptsATappedStringOrOneAnswer() {
        // Version 0.7.0 saved only the tuning.
        savePreviousSession(record = null)
        val viewModel = newViewModel()
        compose.setContent { TuneItAllTheme { TunerHearing(viewModel, G3_HERTZ) } }

        compose.onNodeWithTag("tuner_direction").assertTextEquals(context.getString(R.string.guide_choose))
        compose.onNodeWithTag("strings_unchanged").assertDoesNotExist()
        assertNoPegMoves()

        // The view model is in the background, so the tap plays no reference tone.
        compose.onNodeWithContentDescription(string(3, "E3")).performScrollTo().performClick()
        compose.onNodeWithTag("tuner_subject").assertTextEquals(string(3, "E3"))
        compose.onNodeWithTag("tuner_direction").assertTextEquals(plural(R.plurals.guide_down_semitones, 3))
        compose.onNodeWithTag("headstock_move_3", useUnmergedTree = true).assertTextEquals("3")
        assertTrue("One tapped string says nothing about the others", newViewModel().uiState.value.asksForStrings)

        compose.runOnIdle { viewModel.selectMode(TunerMode.AUTO) }
        compose.onNodeWithTag("strings_near_tuning").performScrollTo().performClick()
        compose.onNodeWithTag("cents_ruler").assertExists()
        assertFalse("The answer must last", newViewModel().uiState.value.asksForStrings)
    }

    @Test
    fun aRetuneCanExpireWhileTheProcessStaysAlive() {
        val viewModel = newViewModel()
        compose.setContent { }
        compose.runOnIdle {
            viewModel.selectTuning(lowCSharp)
            // onStart would open the microphone.
            val expire = TunerViewModel::class.java.getDeclaredMethod("expireStartNotes").apply { isAccessible = true }
            expire.invoke(viewModel)
            assertFalse(viewModel.uiState.value.asksForStrings)

            savePreviousSession(record = "${System.currentTimeMillis() - DAY_MILLIS - 1_000}:40,45,50,55,59,64")
            expire.invoke(viewModel)
            assertTrue(viewModel.uiState.value.asksForStrings)
            assertEquals(standard.notesLowToHigh, viewModel.uiState.value.resumableNotes)
        }
    }

    @Test
    fun screenReadersHearOnlyAnInstructionThatLasts() {
        val sounding = hear(retuneFromStandardTo("guitar-6-standard-c-sharp"), G3_HERTZ)
        val silent = sounding.copy(reading = null)
        var state by mutableStateOf(sounding)
        compose.setContent { TuneItAllTheme { Tuner(state) } }
        val spoken = compose.onNodeWithTag("tuner_guidance")
        val lower = "${string(3, "E3")}, ${plural(R.plurals.guide_down_semitones, 3)}"
        val live = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        spoken.assertContentDescriptionEquals(lower).assert(live)

        compose.mainClock.autoAdvance = false
        repeat(4) { step ->
            compose.runOnIdle { state = if (step % 2 == 0) silent else sounding }
            compose.mainClock.advanceTimeBy(200L)
            spoken.assertContentDescriptionEquals(lower)
        }
        // The end of a pluck changes the text for touch exploration but is not announced.
        compose.runOnIdle { state = silent }
        compose.mainClock.advanceTimeBy(1_000L)
        spoken.assertContentDescriptionEquals(context.getString(R.string.guide_listening))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun aTappedStringReturnsToAutoAndItsProgressIsSaved() {
        val viewModel = newViewModel()
        val store = ViewModelStore().apply { put("retune-tap", viewModel) }
        val lowC = preset("guitar-6-standard-c")
        compose.setContent { }
        try {
            compose.runOnIdle {
                viewModel.selectTuning(lowC)
                // The view model is in the background, so the tap plays no reference tone.
                viewModel.selectStringAndPlayReference(3)
                assertEquals(TunerMode.MANUAL, viewModel.uiState.value.mode)
                assertEquals("A tap must not save Manual", TunerMode.AUTO, UserPreferences(context).mode)
                playUntilConfirmedAndSilent(viewModel, lowC.notesLowToHigh[3])
            }
            compose.waitUntil(2_000) { viewModel.uiState.value.mode == TunerMode.AUTO }

            val expected = standard.notesLowToHigh.toMutableList().apply { set(3, lowC.notesLowToHigh[3]) }
            assertEquals(expected, viewModel.uiState.value.startNotes)
            assertEquals(expected, newViewModel().uiState.value.startNotes)
        } finally {
            compose.runOnIdle { store.clear() }
        }
    }

    @Test
    fun libraryMarksTheCurrentTuningAndCountsTheStringsThatChange() {
        val dropD = preset("guitar-6-drop-d")
        val bass = preset("bass-4-standard")
        compose.setContent {
            TuneItAllTheme {
                TuningLibraryScreen(
                    presets = listOf(standard, dropD, bass), favoriteIds = emptySet(), notation = NoteNotation.SHARPS,
                    onSelect = {}, onToggleFavorite = {}, onCreateCustom = {}, onBack = {}, current = standard,
                )
            }
        }

        compose.onNodeWithTag("tuning_item_${standard.id}").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("tuning_item_${dropD.id}").performScrollTo()
            .assert(hasState(plural(R.plurals.strings_to_retune, 1)))
        compose.onNodeWithTag("tuning_item_${bass.id}").performScrollTo()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
    }

    @Test
    fun wideScreensShowTheScaleBesideTheStringsAndUseTheHeight() {
        val state = hear(retuneFromStandardTo("guitar-6-standard-c-sharp"), G3_HERTZ)
        var size by mutableStateOf(DpSize(1_280.dp, 720.dp))
        compose.setContent { Screen(size) { Tuner(state) } }

        val captures = listOf(
            DpSize(1_280.dp, 720.dp) to "retune_wide_tablet",
            DpSize(900.dp, 560.dp) to "retune_wide",
            DpSize(840.dp, 400.dp) to "retune_wide_phone",
        )
        for ((next, name) in captures) {
            compose.runOnIdle { size = next }
            for (tag in listOf("tuner_status", "detected_note", "tuner_guidance", "cents_ruler", "headstock")) {
                assertNotClipped("$name $tag", compose.onNodeWithTag(tag))
            }
            val screen = compose.onNodeWithTag("screen").fetchSemanticsNode().boundsInRoot
            val note = compose.onNodeWithTag("detected_note").fetchSemanticsNode().boundsInRoot
            val scale = compose.onNodeWithTag("cents_ruler").fetchSemanticsNode().boundsInRoot
            val headstock = compose.onNodeWithTag("headstock").fetchSemanticsNode().boundsInRoot
            assertTrue("$name: strings must sit beside the scale", maxOf(scale.right, note.right) <= headstock.left)
            assertTrue("$name leaves the lower part empty", headstock.bottom - screen.top > screen.height * 0.65f)
            capture(name, compose.onNodeWithTag("screen"))
        }
    }

    @Test
    fun compactScreensShowTheInstructionAndEveryStringWithoutScrolling() {
        val known = hear(retuneFromStandardTo("guitar-6-standard-c-sharp"), G3_HERTZ)
        val unsure = hear(known.copy(unconfirmedStrings = known.tuning.notesLowToHigh.indices.toSet()), G3_HERTZ)
        var size by mutableStateOf(DpSize(360.dp, 640.dp))
        var state by mutableStateOf(known)
        compose.setContent { Screen(size) { key(size, state) { Tuner(state) } } }

        for ((next, name) in listOf(DpSize(360.dp, 640.dp) to "small", DpSize(412.dp, 800.dp) to "phone")) {
            for ((shown, answer) in listOf(known to "cents_ruler", unsure to "strings_question")) {
                compose.runOnIdle { size = next; state = shown }
                for (tag in listOf("tuner_status", "detected_note", "tuner_guidance", answer)) {
                    assertNotClipped("$name $tag", compose.onNodeWithTag(tag))
                }
                capture("retune_compact_${name}_$answer", compose.onNodeWithTag("screen"))
                known.tuning.notesLowToHigh.forEachIndexed { index, note ->
                    val peg = compose.onNodeWithContentDescription(string(6 - index, formatNote(note, NoteNotation.SHARPS)))
                    assertNotClipped("$name $answer string ${6 - index}", peg)
                }
            }
        }
    }

    /** Checks everything that would look like a distance to a target. */
    private fun assertNoTargetShown(heard: String) {
        compose.onNodeWithTag("tuner_subject").assertTextEquals(context.getString(R.string.guide_heard, heard))
        compose.onNodeWithTag("signed_cents").assertTextEquals(context.getString(R.string.waiting_for_string))
        assertFalse("The scale must show neither a needle nor a target band", railShowsTarget())
        assertNoPegMoves()
    }

    private fun assertNoPegMoves() {
        for (number in 1..6) {
            compose.onNodeWithTag("headstock_move_$number", useUnmergedTree = true).assertDoesNotExist()
        }
    }

    /** Samples a point beside the center tick that only the target band or a centered needle can color. */
    private fun railShowsTarget(): Boolean {
        val rail = compose.onNodeWithTag("cents_rail_canvas").captureToImage().toPixelMap()
        val dp = rail.height / 42f
        return rail[(rail.width / 2f + 1.5f * dp).toInt(), (rail.height * 0.55f - 10f * dp).toInt()] != rail[0, 0]
    }

    /** The bounds in the root are cut by the screen and by scrolling. The size is not. */
    private fun assertNotClipped(name: String, node: SemanticsNodeInteraction) {
        val semantics = node.fetchSemanticsNode()
        assertEquals("$name is cut off", semantics.size.width.toFloat(), semantics.boundsInRoot.width, 1f)
        assertEquals("$name is cut off", semantics.size.height.toFloat(), semantics.boundsInRoot.height, 1f)
    }

    /** Writes what an earlier process left behind. A null [record] stands for a version without one. */
    private fun savePreviousSession(record: String?) {
        val editor = context.getSharedPreferences("tuneitall_preferences", Context.MODE_PRIVATE).edit()
        editor.putString("last_tuning_id", lowCSharp.id)
        if (record != null) editor.putString("retune_start_notes", record)
        assertTrue(editor.commit())
    }

    /** Uses the real selection path. Cleared preferences start at Standard E in Auto mode. */
    private fun retuneFromStandardTo(id: String): TunerUiState {
        val viewModel = newViewModel()
        viewModel.selectTuning(preset(id))
        val state = viewModel.uiState.value
        assertEquals(TunerMode.AUTO, state.mode)
        assertEquals(standard.notesLowToHigh, state.startNotes)
        return state.copy(microphoneGranted = true, listening = true)
    }

    private fun newViewModel() = TunerViewModel(ApplicationProvider.getApplicationContext<Application>())

    /** Call this on Main. While Main waits, only the final silence stays queued, so no confirmation sound plays. */
    @Suppress("UNCHECKED_CAST")
    private fun playUntilConfirmedAndSilent(viewModel: TunerViewModel, note: MidiNote) {
        fun field(name: String) = TunerViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        val publish = TunerViewModel::class.java.getDeclaredMethod(
            "publishReadingLocked", DetectionCallbackToken::class.java, TunerReading::class.java, java.lang.Long.TYPE,
        ).apply { isAccessible = true }
        val mutableState = field("mutableUiState").get(viewModel) as MutableStateFlow<TunerUiState>
        field("foreground").setBoolean(viewModel, true)
        mutableState.value = mutableState.value.copy(listening = true)
        val captured = DetectionCallbackToken(
            mutableState.value,
            field("audioSessionGeneration").getLong(viewModel),
            field("detectionContextRevision").getLong(viewModel),
        )
        val hertz = MusicMath.frequency(note, mutableState.value.referencePitch)
        val tuned = TunerReading(note, note, hertz, 0.0, inTune = true, match = StringMatch.KNOWN)
        val lock = requireNotNull(field("pitchPipelineLock").get(viewModel))
        val worker = FutureTask<Unit> {
            synchronized(lock) {
                for (time in 0L..1_100L step 100L) publish.invoke(viewModel, captured, tuned, time)
                for (time in 1_200L..2_400L step 100L) publish.invoke(viewModel, captured, null, time)
            }
        }
        Thread(worker).start()
        worker.get(2, TimeUnit.SECONDS)
    }

    private fun hear(state: TunerUiState, hertz: Double): TunerUiState {
        val samples = ShortArray(8_192) { (sin(2.0 * PI * hertz * it / SAMPLE_RATE) * 12_000).toInt().toShort() }
        val range = pitchSearchRange(
            state.mode, state.tuning, state.selectedString, state.referencePitch, state.startNotes, state.unsureStrings,
        )
        val frame = YinPitchDetector().analyze(samples, SAMPLE_RATE, range.minHertz, range.maxHertz)
        val pitch = requireNotNull(frame.candidates.maxByOrNull { it.probability })
        assertEquals("The detector must hear the synthetic string", hertz, pitch.hertz, 0.5)
        val reading = TunerEngine().update(
            PitchEstimate(pitch.hertz, pitch.probability, frame.rms), state.mode, state.tuning, state.selectedString,
            state.referencePitch, state.audioSettings, state.startNotes, state.unsureStrings,
        )
        return state.copy(reading = reading)
    }

    @Composable
    private fun Tuner(
        state: TunerUiState,
        onConfirmStrings: (Boolean) -> Unit = {},
        onStringSelected: (Int) -> Unit = {},
    ) {
        Surface {
            TunerScreen(
                state = state, onModeSelected = {}, onStringSelected = onStringSelected, onToggleFavorite = {},
                onOpenLibrary = {}, onOpenSettings = {}, onOpenApplicationSettings = {},
                onConfirmStrings = onConfirmStrings,
            )
        }
    }

    /** Follows the state of [viewModel] while the same string keeps sounding. */
    @Composable
    private fun TunerHearing(viewModel: TunerViewModel, hertz: Double) {
        val state by viewModel.uiState.collectAsState()
        val heard = remember(state) { hear(state.copy(microphoneGranted = true, listening = true), hertz) }
        Tuner(heard, viewModel::confirmStrings, viewModel::selectStringAndPlayReference)
    }

    /** Scales a screen of this size to the test device, so nothing is cut off at the edge of the display. */
    @Composable
    private fun Screen(size: DpSize, content: @Composable () -> Unit) {
        BoxWithConstraints {
            val density = minOf(constraints.maxWidth / size.width.value, constraints.maxHeight / size.height.value)
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 1f)) {
                TuneItAllTheme { Box(Modifier.requiredSize(size).testTag("screen")) { content() } }
            }
        }
    }

    /** Opt in with the instrumentation argument `captureRetune=true`. */
    private fun capture(name: String, node: SemanticsNodeInteraction = compose.onRoot()) {
        if (InstrumentationRegistry.getArguments().getString("captureRetune") != "true") return
        val directory = File(context.getExternalFilesDir(null), "retune-captures")
        check(directory.mkdirs() || directory.isDirectory)
        val bitmap = node.captureToImage().asAndroidBitmap()
        File(directory, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private fun hasState(text: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text)

    private fun plural(id: Int, count: Int): String = context.resources.getQuantityString(id, count, count)

    private fun string(number: Int, note: String): String =
        context.getString(R.string.string_button_description, number, note)

    private fun preset(id: String): TuningPreset = requireNotNull(TuningCatalog.byId(id))

    private companion object {
        const val DAY_MILLIS = 24 * 60 * 60 * 1_000L
        const val SAMPLE_RATE = 48_000
        const val G3_HERTZ = 195.998
        const val E3_HERTZ = 164.814
    }
}
