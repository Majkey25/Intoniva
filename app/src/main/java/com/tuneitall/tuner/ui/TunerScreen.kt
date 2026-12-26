package com.tuneitall.tuner.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlin.math.abs
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import com.tuneitall.tuner.R
import com.tuneitall.tuner.audio.AudioInputError
import com.tuneitall.tuner.model.HeadstockLayout
import com.tuneitall.tuner.model.ReferencePitch
import com.tuneitall.tuner.model.TuningCatalog
import com.tuneitall.tuner.storage.NoteNotation
import com.tuneitall.tuner.tuner.TunerMode
import com.tuneitall.tuner.ui.components.CentsRail
import com.tuneitall.tuner.ui.components.Headstock
import com.tuneitall.tuner.ui.theme.TuneItAllTheme
import com.tuneitall.tuner.ui.theme.inTuneColor
import com.tuneitall.tuner.ui.theme.errorBackgroundColor
import com.tuneitall.tuner.ui.theme.mutedBackgroundColor

@Composable
fun TunerScreen(
    state: TunerUiState,
    onModeSelected: (TunerMode) -> Unit,
    onStringSelected: (Int) -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenApplicationSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onRequestMicrophonePermission: () -> Unit = {},
    onRetryAudio: () -> Unit = {},
    onResetChecks: () -> Unit = {},
) {
    val currentNote = state.reading?.target ?: state.tuning.notesLowToHigh
        .getOrNull(state.selectedString)
        ?.takeIf { state.mode == TunerMode.MANUAL }
    val favorite = state.tuning.id in state.favoriteIds
    val confirmed = state.tuningConfirmed && state.reading?.inTune == true

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .then(if (state.listening) Modifier.keepScreenOn() else Modifier)
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        // Pass only what each part shows, so a new pitch reading skips everything else.
        TunerTopBar(
            chromatic = state.mode == TunerMode.CHROMATIC,
            tuningName = state.tuning.name,
            favorite = favorite,
            onToggleFavorite = onToggleFavorite,
            onOpenLibrary = onOpenLibrary,
            onOpenSettings = onOpenSettings,
        )

        ModeSelector(selected = state.mode, onSelected = onModeSelected)

        TunerStatusRow(state)

        DetectedNote(
            note = currentNote,
            notation = state.notation,
            confirmed = confirmed,
        )

        CentsRail(
            cents = state.reading?.cents,
            tolerance = state.audioSettings.inTuneCents,
            inTune = state.reading?.inTune == true,
            idleText = stringResource(
                if (state.mode == TunerMode.CHROMATIC) R.string.play_any_note else R.string.no_pitch_detected,
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        MicrophoneStatus(
            granted = state.microphoneGranted,
            permanentlyDenied = state.microphonePermanentlyDenied,
            error = state.error,
            onRequestMicrophonePermission = onRequestMicrophonePermission,
            onRetryAudio = onRetryAudio,
            onOpenApplicationSettings = onOpenApplicationSettings,
        )

        if (state.mode != TunerMode.CHROMATIC) {
            StringProgress(state.checkedStrings.size, state.tuning.notesLowToHigh.size, onResetChecks)

            Headstock(
                layout = state.headstockLayout,
                notes = state.tuning.notesLowToHigh,
                selectedIndex = state.activeStringIndex,
                checkedStrings = state.checkedStrings,
                confirmed = confirmed,
                notation = state.notation,
                onStringSelected = onStringSelected,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun StringProgress(count: Int, total: Int, onReset: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.checked_strings, count, total),
                style = MaterialTheme.typography.labelLarge,
                color = if (count == total) inTuneColor() else MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.testTag("string_progress"),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                repeat(total) { index ->
                    val fill = if (index < count) inTuneColor() else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.14f)
                    Box(Modifier.weight(1f).heightIn(min = 4.dp).background(fill, RoundedCornerShape(2.dp)))
                }
            }
        }
        IconButton(onClick = onReset, enabled = count > 0, modifier = Modifier.testTag("reset_strings")) {
            Icon(painterResource(R.drawable.ic_setting_restart_alt), stringResource(R.string.reset_string_checks))
        }
    }
    Text(
        text = stringResource(R.string.tap_string_to_hear),
        color = MaterialTheme.colorScheme.onBackground,
        style = MaterialTheme.typography.bodySmall,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun TunerStatusRow(state: TunerUiState) {
    val reading = state.reading
    val direction = when {
        state.referenceTonePlaying -> R.string.guide_reference
        reading == null -> if (state.listening) R.string.guide_listening else R.string.guide_paused
        reading.inTune -> if (state.tuningConfirmed) R.string.in_tune else R.string.guide_hold
        abs(reading.cents) > 100 -> R.string.guide_check
        abs(reading.cents) <= state.audioSettings.inTuneCents -> R.string.guide_hold
        reading.cents < 0 -> R.string.guide_up
        else -> R.string.guide_down
    }
    val stacked = LocalDensity.current.fontScale > 1.4f
    if (stacked) DirectionLabel(direction, Modifier.fillMaxWidth())
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().testTag("tuner_status"),
    ) {
        androidx.compose.runtime.key(reading?.target) {
            FrequencyLabel(reading?.hertz, Modifier.weight(1f))
        }
        if (!stacked) DirectionLabel(direction, Modifier.weight(1.45f))
        Text(
            text = stringResource(R.string.reference_pitch_value, state.referencePitch.hertz),
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.End,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.weight(1.25f).testTag("tuner_status_reference"),
        )
    }
}

@Composable
private fun DirectionLabel(direction: Int, modifier: Modifier) {
    val color = MaterialTheme.colorScheme.onBackground
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier,
    ) {
        val check = direction == R.string.in_tune
        val showIcon = check || direction == R.string.guide_up || direction == R.string.guide_down
        if (showIcon) {
            Icon(
                painterResource(if (check) R.drawable.ic_pitch_check else R.drawable.ic_pitch_up),
                contentDescription = null,
                tint = if (check) inTuneColor() else color,
                modifier = Modifier.size(20.dp).rotate(if (direction == R.string.guide_down) 180f else 0f),
            )
        }
        Text(
            text = stringResource(direction),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = color,
            textAlign = TextAlign.Center,
            modifier = (if (showIcon && LocalDensity.current.fontScale <= 1.4f) Modifier else Modifier.fillMaxWidth())
                .testTag("tuner_direction"),
        )
    }
}

@Composable
private fun FrequencyLabel(hertz: Double?, modifier: Modifier) {
    // Limit text layout and screen-reader updates while keeping the needle at full speed.
    val latest by rememberUpdatedState(hertz)
    val shown by produceState(hertz) {
        snapshotFlow { latest }.conflate().collect {
            value = it
            delay(250L)
        }
    }
    Text(
        text = if (hertz == null) stringResource(R.string.no_frequency)
            else stringResource(R.string.measured_frequency, shown ?: hertz),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = modifier.testTag("tuner_frequency"),
    )
}

@Composable
private fun DetectedNote(
    note: com.tuneitall.tuner.model.MidiNote?,
    notation: NoteNotation,
    confirmed: Boolean,
) {
    val parts = note?.let { noteParts(it, notation) }
    val color = MaterialTheme.colorScheme.onBackground
    val confirmationColor = inTuneColor()
    val textScale = LocalDensity.current.fontScale
    val description = note?.let { formatNote(it, notation) } ?: "—"
    val confirmationProgress by animateFloatAsState(
        targetValue = if (confirmed) 1f else 0f,
        animationSpec = tween(220),
        label = "tuner confirmation",
    )
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .width(184.dp * textScale)
            .testTag("detected_note")
            .clearAndSetSemantics { contentDescription = description },
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer {
                    alpha = confirmationProgress
                    scaleX = 0.8f + confirmationProgress * 0.2f
                    scaleY = scaleX
                }
                .background(confirmationColor.copy(alpha = 0.14f), RoundedCornerShape(28.dp))
                .border(2.dp, confirmationColor, RoundedCornerShape(28.dp))
                .testTag("tuner_confirmation_feedback"),
        )
        if (parts == null) {
            Text(
                text = "—",
                style = MaterialTheme.typography.displayLarge.copy(fontSize = 82.sp, lineHeight = 88.sp),
                fontWeight = FontWeight.SemiBold,
                color = color,
            )
        } else {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    Text(
                        text = parts.letter,
                        textAlign = TextAlign.End,
                        style = MaterialTheme.typography.displayLarge.copy(fontSize = 82.sp, lineHeight = 88.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = color,
                        modifier = Modifier
                            .width(72.dp * textScale)
                            .testTag("detected_note_letter"),
                    )
                    Text(
                        text = parts.accidental,
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = color,
                        modifier = Modifier
                            .width(24.dp * textScale)
                            .testTag("detected_note_accidental"),
                    )
                    Text(
                        text = parts.octave,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Medium,
                        color = color,
                        modifier = Modifier
                            .width(32.dp * textScale)
                            .testTag("detected_note_octave"),
                    )
                }
            }
        }
    }
}

@Composable
private fun TunerTopBar(
    chromatic: Boolean,
    tuningName: String,
    favorite: Boolean,
    onToggleFavorite: () -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val stacked = !chromatic && LocalDensity.current.fontScale > 1.4f
    val favoriteDescription = stringResource(if (favorite) R.string.remove_favorite else R.string.add_favorite)
    val chooseTuningDescription = stringResource(R.string.choose_tuning_current, tuningName)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (chromatic) {
            Text(
                stringResource(R.string.chromatic_tuner),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
        } else {
            OutlinedButton(
                onClick = onOpenLibrary,
                contentPadding = if (stacked) PaddingValues(12.dp) else ButtonDefaults.ContentPadding,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onBackground),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 56.dp)
                    .testTag("tuning_picker")
                    .semantics {
                        contentDescription = chooseTuningDescription
                    },
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = tuningName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(R.string.choose_tuning),
                        style = MaterialTheme.typography.labelSmall,
                        color = mutedBackgroundColor(),
                    )
                }
                Icon(painterResource(R.drawable.ic_expand_more), contentDescription = null)
            }
        }
        val actions: @Composable () -> Unit = {
            if (!chromatic) FavoriteButton(favorite, favoriteDescription, onToggleFavorite)
            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier.testTag("tuner_settings"),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_settings),
                    contentDescription = stringResource(R.string.settings),
                    modifier = Modifier.size(24.dp).testTag("tuner_settings_icon"),
                )
            }
        }
        if (stacked) Column { actions() } else Row { actions() }
    }
}

internal data class ResolvedChipColors(
    val container: Color,
    val content: Color,
)

@Composable
internal fun modeSelectorSelectedColors(): ResolvedChipColors = ResolvedChipColors(
    container = MaterialTheme.colorScheme.primaryContainer,
    content = MaterialTheme.colorScheme.onPrimaryContainer,
)

@Composable
private fun ModeSelector(selected: TunerMode, onSelected: (TunerMode) -> Unit) {
    val selectedColors = modeSelectorSelectedColors()
    FlowRow(
        maxItemsInEachRow = if (LocalDensity.current.fontScale > 1.4f) 1 else TunerMode.entries.size,
        modifier = Modifier.fillMaxWidth().selectableGroup()
            .background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.medium)
            .padding(3.dp).testTag("mode_selector"),
    ) {
        TunerMode.entries.forEach { mode ->
            val active = mode == selected
            val label = when (mode) {
                TunerMode.AUTO -> R.string.mode_auto
                TunerMode.MANUAL -> R.string.mode_manual
                TunerMode.CHROMATIC -> R.string.mode_chromatic
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(if (active) selectedColors.container else Color.Transparent)
                    .selectable(active, role = Role.RadioButton) { onSelected(mode) }
                    .padding(horizontal = 3.dp, vertical = 6.dp),
            ) {
                Text(
                    text = stringResource(label),
                    modifier = Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.labelMedium,
                    textAlign = TextAlign.Center,
                    color = if (active) selectedColors.content else MaterialTheme.colorScheme.onSurface,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
private fun MicrophoneStatus(
    granted: Boolean,
    permanentlyDenied: Boolean,
    error: AudioInputError?,
    onRequestMicrophonePermission: () -> Unit,
    onRetryAudio: () -> Unit,
    onOpenApplicationSettings: () -> Unit,
) {
    when {
        permanentlyDenied -> {
            Text(stringResource(R.string.microphone_explanation), style = MaterialTheme.typography.bodySmall)
            TextButton(
                onClick = onOpenApplicationSettings,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onBackground),
            ) {
                Text(stringResource(R.string.open_settings))
            }
        }

        !granted -> {
            Text(stringResource(R.string.microphone_explanation), style = MaterialTheme.typography.bodySmall)
            TextButton(
                onClick = onRequestMicrophonePermission,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onBackground),
                modifier = Modifier.testTag("retry_microphone"),
            ) {
                Text(stringResource(R.string.retry_microphone))
            }
        }

        error != null -> {
            Text(
                text = audioErrorText(error),
                color = errorBackgroundColor(),
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(
                onClick = onRetryAudio,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onBackground),
                modifier = Modifier.testTag("retry_audio"),
            ) {
                Text(stringResource(R.string.retry_microphone))
            }
        }

        else -> Unit
    }
}

@Composable
private fun audioErrorText(error: AudioInputError): String = when (error) {
    AudioInputError.PermissionMissing -> stringResource(R.string.microphone_permission_missing)
    is AudioInputError.InitializationFailed -> stringResource(R.string.audio_initialization_failed)
    is AudioInputError.ReadFailed -> stringResource(R.string.audio_read_failed, error.errorCode)
}

private val previewTuning = requireNotNull(TuningCatalog.byId("guitar-6-standard"))
private val previewState = TunerUiState(
    mode = TunerMode.AUTO,
    tuning = previewTuning,
    selectedString = 0,
    headstockLayout = HeadstockLayout.SPLIT_3_3,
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

@Preview(name = "Phone", widthDp = 432, heightDp = 936, showBackground = true)
@Preview(name = "Compact", widthDp = 360, heightDp = 720, showBackground = true)
@Preview(name = "Large font", widthDp = 432, heightDp = 936, fontScale = 1.3f, showBackground = true)
@Composable
private fun TunerScreenPreview() {
    TuneItAllTheme(darkTheme = true) {
        TunerScreen(
            state = previewState,
            onModeSelected = {},
            onStringSelected = {},
            onToggleFavorite = {},
            onOpenLibrary = {},
            onOpenSettings = {},
            onOpenApplicationSettings = {},
        )
    }
}

@Preview(name = "Light", widthDp = 432, heightDp = 936, showBackground = true)
@Composable
private fun TunerScreenLightPreview() {
    TuneItAllTheme(darkTheme = false) {
        TunerScreen(
            state = previewState,
            onModeSelected = {},
            onStringSelected = {},
            onToggleFavorite = {},
            onOpenLibrary = {},
            onOpenSettings = {},
            onOpenApplicationSettings = {},
        )
    }
}
