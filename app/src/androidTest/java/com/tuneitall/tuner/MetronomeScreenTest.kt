package com.tuneitall.tuner

import android.view.Choreographer
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.Surface
import androidx.lifecycle.Lifecycle
import com.tuneitall.tuner.metronome.Bpm
import com.tuneitall.tuner.metronome.MetronomeSettings
import com.tuneitall.tuner.ui.MetronomeScreen
import com.tuneitall.tuner.ui.MetronomeUiState
import com.tuneitall.tuner.ui.theme.TuneItAllTheme
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MetronomeScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun pendulumOnlyReadsPlaybackWhileVisible() {
        val reads = AtomicInteger()
        compose.setContent {
            TuneItAllTheme(darkTheme = false) {
                MetronomeScreen(
                    state = MetronomeUiState(playing = true),
                    phaseProvider = {
                        reads.incrementAndGet()
                        0.0
                    },
                    onBpmChange = {}, onTap = {}, onStart = {}, onStop = {}, onOpenSettings = {},
                )
            }
        }
        compose.waitUntil(5_000) { reads.get() > 0 }
        val scenario = compose.activityRule.scenario
        scenario.moveToState(Lifecycle.State.CREATED)
        val stopped = reads.get()
        try {
            val frames = CountDownLatch(1)
            compose.runOnUiThread {
                val clock = Choreographer.getInstance()
                clock.postFrameCallback { clock.postFrameCallback { frames.countDown() } }
            }
            assertTrue("No display frames", frames.await(5, TimeUnit.SECONDS))
            assertEquals("The hidden pendulum still reads the player", stopped, reads.get())
        } finally {
            scenario.moveToState(Lifecycle.State.RESUMED)
        }
        compose.waitUntil(5_000) { reads.get() > stopped }
    }

    @Test
    fun mechanicalBodyIsCenteredAndHasUnclippedEdges() {
        compose.setContent {
            TuneItAllTheme(darkTheme = false) {
                Surface(color = Color.White) {
                    MetronomeScreen(MetronomeUiState(), { 0.0 }, {}, onTap = {}, onStart = {}, onStop = {}, onOpenSettings = {})
                }
            }
        }
        val pixels = compose.onNodeWithTag("metronome_body_exact", useUnmergedTree = true).captureToImage().toPixelMap()
        var left = pixels.width
        var right = -1
        var top = pixels.height
        var bottom = -1
        for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
            val pixel = pixels[x, y]
            if (pixel.red < 0.3f && pixel.green < 0.3f && pixel.blue < 0.3f) {
                left = minOf(left, x)
                right = maxOf(right, x)
                top = minOf(top, y)
                bottom = maxOf(bottom, y)
            }
        }
        assertTrue("No metronome artwork was rendered", right > left && bottom > top)
        assertEquals("Metronome is horizontally offset", (pixels.width - 1) / 2f, (left + right) / 2f, 2f)
        assertEquals("Metronome is vertically offset", (pixels.height - 1) / 2f, (top + bottom) / 2f, 2f)
        assertTrue("Metronome touches or crosses its canvas edge", left > 0 && top > 0 && right < pixels.width - 1 && bottom < pixels.height - 1)
    }

    @Test
    fun bpmDraftCommitsOnImeDoneAndBeforeStartingPlayback() {
        var committedBpm = 225
        var playbackBpm: Int? = null
        compose.setContent {
            TuneItAllTheme(darkTheme = false) {
                MetronomeScreen(
                    state = MetronomeUiState(settings = MetronomeSettings(bpm = Bpm(225))),
                    phaseProvider = { 0.0 },
                    onBpmChange = { committedBpm = it },
                    onTap = {},
                    onStart = { playbackBpm = committedBpm },
                    onStop = {},
                    onOpenSettings = {},
                )
            }
        }

        compose.onNodeWithTag("metronome_bpm_input").performTextClearance()
        compose.onNodeWithTag("metronome_bpm_input").performTextInput("400")
        compose.runOnIdle { assertEquals(225, committedBpm) }

        compose.onNodeWithTag("metronome_bpm_input").performImeAction()
        compose.runOnIdle { assertEquals(400, committedBpm) }

        compose.onNodeWithTag("metronome_bpm_input").performTextClearance()
        compose.onNodeWithTag("metronome_bpm_input").performTextInput("135")
        compose.onNodeWithTag("metronome_start_stop").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(135, playbackBpm) }
    }

    @Test
    fun tempoButtonsAdjustTheDraftAndRespectPlaybackLimits() {
        val bpm = androidx.compose.runtime.mutableIntStateOf(120)
        compose.setContent {
            TuneItAllTheme {
                MetronomeScreen(
                    state = MetronomeUiState(settings = MetronomeSettings(bpm = Bpm(bpm.intValue))),
                    phaseProvider = { 0.0 },
                    onBpmChange = { bpm.intValue = it },
                    onTap = {}, onStart = {}, onStop = {}, onOpenSettings = {},
                )
            }
        }
        compose.onNodeWithTag("metronome_bpm_input").performTextClearance()
        compose.onNodeWithTag("metronome_bpm_input").performTextInput("199")
        compose.onNodeWithTag("metronome_bpm_increase").performClick()
        compose.runOnIdle { assertEquals(200, bpm.intValue) }
        compose.onNodeWithTag("tempo_double").performClick()
        compose.runOnIdle { assertEquals(400, bpm.intValue) }
        compose.onNodeWithTag("tempo_double").assertIsNotEnabled()
        compose.onNodeWithTag("tempo_half").performClick()
        compose.runOnIdle { assertEquals(200, bpm.intValue) }
    }

    @Test
    fun rhythmSummaryOpensQuickControlsWithoutGlobalSettingsAction() {
        var globalSettingsCount = 0
        compose.setContent {
            TuneItAllTheme(darkTheme = false) {
                MetronomeScreen(
                    state = MetronomeUiState(),
                    phaseProvider = { 0.0 },
                    onBpmChange = {},
                    onTap = {},
                    onStart = {},
                    onStop = {},
                    onOpenSettings = { globalSettingsCount++ },
                )
            }
        }

        compose.onNodeWithTag("metronome_rhythm_summary").performClick()
        compose.onNodeWithTag("metronome_settings_controls").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, globalSettingsCount) }
    }

    @Test
    fun detectedSongTempoCanBeApplied() {
        var applyCount = 0
        val bpm = androidx.compose.runtime.mutableIntStateOf(132)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            TuneItAllTheme(darkTheme = false) {
                MetronomeScreen(
                    state = MetronomeUiState(
                        settings = MetronomeSettings(bpm = Bpm(bpm.intValue)),
                        detectedBpm = 132, tempoConfidence = 0.88,
                    ),
                    phaseProvider = { 0.0 },
                    onBpmChange = { bpm.intValue = it },
                    onTap = {},
                    onStart = {},
                    onStop = {},
                    onApplyDetectedTempo = {
                        applyCount++
                        bpm.intValue = 132
                    },
                    onOpenSettings = {},
                )
            }
        }

        compose.onNodeWithTag("tempo_choose_audio").assertDoesNotExist()
        compose.onNodeWithTag("tempo_detected").assertDoesNotExist()
        compose.onNodeWithTag("tempo_song_toggle").performScrollTo()
            .assertTextEquals("Get tempo from a song")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .performClick()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        compose.onNodeWithTag("tempo_detected").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("tempo_rhythm_match").assertTextEquals("Rhythm match: 88%")
        compose.onNodeWithTag("tempo_choose_audio").performScrollTo().assertTextEquals("Analyze a song")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("tempo_song_toggle")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        compose.onNodeWithTag("metronome_bpm_input").performScrollTo().performTextClearance()
        compose.onNodeWithTag("metronome_bpm_input").performTextInput("150")
        compose.onNodeWithTag("tempo_apply").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("metronome_bpm_input").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString("132")),
        )
        compose.runOnIdle { assertEquals(1, applyCount) }
        compose.onNodeWithTag("tempo_song_toggle").performScrollTo().performClick()
        compose.onNodeWithTag("tempo_choose_audio").assertDoesNotExist()
        compose.onNodeWithTag("tempo_detected").assertDoesNotExist()
        compose.onNodeWithTag("metronome_bpm_input").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("tempo_song_toggle").performScrollTo().performClick()
        compose.onNodeWithTag("tempo_detected").performScrollTo().assertTextEquals("Detected tempo: 132 BPM")
    }
}
