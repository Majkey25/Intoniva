package com.tuneitall.tuner.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import com.tuneitall.tuner.R
import com.tuneitall.tuner.audio.AudioInputError
import com.tuneitall.tuner.model.HeadstockLayout
import com.tuneitall.tuner.model.MidiNote
import com.tuneitall.tuner.model.ReferencePitch
import com.tuneitall.tuner.model.TuningCatalog
import com.tuneitall.tuner.storage.NoteNotation
import com.tuneitall.tuner.tuner.TunerMode
import com.tuneitall.tuner.ui.components.CentsRail
import com.tuneitall.tuner.ui.components.Headstock
import com.tuneitall.tuner.ui.components.defaultHeight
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
    onConfirmStrings: (atStartNotes: Boolean) -> Unit = {},
) {
    val scroll = rememberScrollState()
    BoxWithConstraints(
        modifier = modifier
            .then(if (state.listening) Modifier.keepScreenOn() else Modifier)
            .fillMaxSize()
            .safeDrawingPadding(),
    ) {
        // In landscape and on tablets, one column would push the strings out of sight of the needle.
        val textScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val roomy = maxWidth >= WIDE_LAYOUT_WIDTH * textScale
        val wide = roomy && maxWidth > maxHeight
        val chromatic = state.mode == TunerMode.CHROMATIC
        // Make room for the bottom two pegs before asking the player to scroll.
        val short = !roomy && !chromatic && maxHeight < 700.dp
        val zoom = if (roomy) paneZoom(maxWidth, maxHeight, wide, state.headstockLayout, textScale) else 1f
        // Pass only what each part shows, so a new pitch reading skips everything else.
        val topBar: @Composable () -> Unit = {
            TunerTopBar(
                chromatic = chromatic,
                tuningName = state.tuning.name,
                favorite = state.tuning.id in state.favoriteIds,
                onToggleFavorite = onToggleFavorite,
                onOpenLibrary = onOpenLibrary,
                onOpenSettings = onOpenSettings,
            )
        }
        val readout: @Composable () -> Unit = {
            TunerReadout(
                state = state,
                short = short,
                onConfirmStrings = onConfirmStrings,
                onRequestMicrophonePermission = onRequestMicrophonePermission,
                onRetryAudio = onRetryAudio,
                onOpenApplicationSettings = onOpenApplicationSettings,
            )
        }
        val strings: @Composable () -> Unit = { TunerStrings(state, onStringSelected, onResetChecks) }
        Box(
            contentAlignment = Alignment.TopCenter,
            modifier = Modifier.fillMaxSize().verticalScroll(scroll),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (short) 2.dp else 6.dp),
                modifier = Modifier
                    .widthIn(max = (if (wide) WIDE_CONTENT_MAX_WIDTH else COLUMN_MAX_WIDTH) * zoom)
                    .fillMaxWidth()
                    .padding(horizontal = SCREEN_PADDING, vertical = if (short) 4.dp else 8.dp),
            ) {
                if (wide) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(PANE_GAP),
                    ) {
                        Box(Modifier.weight(1f)) { topBar() }
                        Box(Modifier.weight(1f)) { ModeSelector(selected = state.mode, onSelected = onModeSelected) }
                    }
                } else {
                    topBar()
                    ModeSelector(selected = state.mode, onSelected = onModeSelected)
                }
                when {
                    chromatic -> Pane(zoom, Modifier.widthIn(max = COLUMN_MAX_WIDTH), readout)
                    wide -> Row(horizontalArrangement = Arrangement.spacedBy(PANE_GAP)) {
                        Pane(zoom, Modifier.weight(1f), readout)
                        Pane(zoom, Modifier.weight(1f), strings)
                    }
                    else -> {
                        Pane(zoom, content = readout)
                        Pane(zoom, content = strings)
                    }
                }
            }
        }
    }
}

/** Enlarges text, scale and pegs together. The bars keep the size that they have on the other screens. */
@Composable
private fun Pane(zoom: Float, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    Box(modifier) {
        CompositionLocalProvider(LocalDensity provides Density(density.density * zoom, density.fontScale), content)
    }
}

/** The player reads a tablet from a distance, so spare space makes the panes larger while both still fit. */
private fun paneZoom(
    width: Dp,
    height: Dp,
    wide: Boolean,
    headstock: HeadstockLayout,
    textScale: Float,
): Float {
    val contentWidth = width - SCREEN_PADDING * 2
    val paneWidth = if (wide) (contentWidth - PANE_GAP) / 2 else contentWidth
    val stringsHeight = STRING_PROGRESS_HEIGHT + headstock.defaultHeight
    val panesHeight = if (wide) maxOf(READOUT_HEIGHT, stringsHeight) else READOUT_HEIGHT + stringsHeight
    val barsHeight = if (wide) WIDE_BARS_HEIGHT else COLUMN_BARS_HEIGHT
    return minOf(
        paneWidth / (PANE_WIDTH * textScale),
        (height - barsHeight * textScale) / (panesHeight * textScale),
    ).coerceIn(1f, MAX_ZOOM)
}

@Composable
private fun TunerReadout(
    state: TunerUiState,
    short: Boolean,
    onConfirmStrings: (atStartNotes: Boolean) -> Unit,
    onRequestMicrophonePermission: () -> Unit,
    onRetryAudio: () -> Unit,
    onOpenApplicationSettings: () -> Unit,
) {
    val guidance = state.guidance()
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (short) 2.dp else 6.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        TunerStatusRow(state)

        DetectedNote(
            note = state.shownNote(guidance),
            notation = state.notation,
            confirmed = state.stringConfirmed,
            short = short,
        )

        GuidanceLabel(guidance, state)

        if (state.asksForStrings) {
            StringsQuestion(state.tuning.name, state.resumableNotes, state.notation, onConfirmStrings)
        } else {
            // A distance to the target of another string would look like an instruction.
            CentsRail(
                cents = state.reading?.cents?.takeIf { guidance.stringKnown },
                tolerance = state.audioSettings.inTuneCents.takeIf { guidance.stringKnown },
                inTune = state.reading?.inTune == true,
                idleText = stringResource(
                    when {
                        !guidance.stringKnown -> R.string.waiting_for_string
                        state.mode == TunerMode.CHROMATIC -> R.string.play_any_note
                        else -> R.string.no_pitch_detected
                    },
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        MicrophoneStatus(
            granted = state.microphoneGranted,
            permanentlyDenied = state.microphonePermanentlyDenied,
            error = state.error,
            onRequestMicrophonePermission = onRequestMicrophonePermission,
            onRetryAudio = onRetryAudio,
            onOpenApplicationSettings = onOpenApplicationSettings,
        )
    }
}

/** One answer for all strings. Without it, the player can still tap and tune them one by one. */
@Composable
private fun StringsQuestion(
    tuningName: String,
    startNotes: List<MidiNote>?,
    notation: NoteNotation,
    onConfirmStrings: (atStartNotes: Boolean) -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().testTag("strings_question"),
    ) {
        Text(
            text = stringResource(R.string.strings_unknown),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            maxItemsInEachRow = if (LocalDensity.current.fontScale > 1.4f) 1 else 2,
            modifier = Modifier.fillMaxWidth(),
        ) {
            val answer: @Composable (String, String, Boolean) -> Unit = { text, tag, atStartNotes ->
                OutlinedButton(
                    onClick = { onConfirmStrings(atStartNotes) },
                    shape = MaterialTheme.shapes.small,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onBackground),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 56.dp).testTag(tag),
                ) {
                    Text(text, textAlign = TextAlign.Center)
                }
            }
            if (startNotes != null) {
                val notes = startNotes.joinToString(" ") { formatNote(it, notation) }
                answer(stringResource(R.string.strings_unchanged, notes), "strings_unchanged", true)
            }
            answer(stringResource(R.string.strings_near_tuning, tuningName), "strings_near_tuning", false)
        }
    }
}

@Composable
private fun TunerStrings(
    state: TunerUiState,
    onStringSelected: (Int) -> Unit,
    onResetChecks: () -> Unit,
) {
    val notes = state.tuning.notesLowToHigh
    val guidance = state.guidance()
    val currentMoves = state.pegMoves(guidance)
    // An equal list keeps its identity, so the headstock skips most readings.
    val moves = remember(currentMoves) { currentMoves }
    val next = state.hintedString
    val heard = state.reading?.takeIf { guidance.stringKnown && it.detected != it.target }?.detected
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        StringProgress(
            count = state.checkedStrings.size,
            total = notes.size,
            hint = when {
                heard != null -> stringResource(R.string.guide_heard, formatNote(heard, state.notation))
                guidance.cue == TunerCue.CHOOSE_STRING && state.reading != null -> null
                guidance.cue == TunerCue.CHOOSE_STRING -> stringResource(R.string.no_pitch_detected)
                next != null -> stringResource(
                    R.string.next_string, instrumentStringNumber(next, notes.size), formatNote(notes[next], state.notation),
                )
                state.checkedStrings.size == notes.size -> stringResource(R.string.recheck_strings)
                else -> stringResource(R.string.tap_string_to_hear)
            },
            onReset = onResetChecks,
        )

        Headstock(
            layout = state.headstockLayout,
            notes = notes,
            selectedIndex = state.namedString(guidance),
            checkedStrings = state.checkedStrings,
            moves = moves,
            confirmed = state.stringConfirmed,
            notation = state.notation,
            onStringSelected = onStringSelected,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private val TunerUiState.stringConfirmed: Boolean
    get() = tuningConfirmed && reading?.inTune == true

@Composable
private fun StringProgress(count: Int, total: Int, hint: String?, onReset: () -> Unit) {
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
            if (hint != null) Text(
                text = hint,
                color = MaterialTheme.colorScheme.onBackground,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("string_hint"),
            )
        }
        IconButton(onClick = onReset, enabled = count > 0, modifier = Modifier.testTag("reset_strings")) {
            Icon(painterResource(R.drawable.ic_setting_restart_alt), stringResource(R.string.reset_string_checks))
        }
    }
}

@Composable
private fun TunerStatusRow(state: TunerUiState) {
    val reading = state.reading
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().testTag("tuner_status"),
    ) {
        androidx.compose.runtime.key(reading?.target) {
            FrequencyLabel(reading?.hertz, Modifier.weight(1f))
        }
        Text(
            text = stringResource(R.string.reference_pitch_value, state.referencePitch.hertz),
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.End,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.weight(1f).testTag("tuner_status_reference"),
        )
    }
}

/** Names the string and tells the player what to do. It is large, because the phone often lies beyond the pegs. */
@Composable
private fun GuidanceLabel(guidance: TunerGuidance, state: TunerUiState) {
    val string = state.namedString(guidance)
    val notes = state.tuning.notesLowToHigh
    val heard = state.reading?.takeUnless { guidance.stringKnown }?.detected
    val subject = when {
        heard != null -> stringResource(R.string.guide_heard, formatNote(heard, state.notation))
        string != null -> stringResource(
            R.string.string_button_description,
            instrumentStringNumber(string, notes.size),
            formatNote(notes[string], state.notation),
        )
        else -> ""
    }
    val instruction = when (guidance.cue) {
        TunerCue.REFERENCE -> stringResource(R.string.guide_reference)
        TunerCue.LISTENING -> stringResource(R.string.guide_listening)
        TunerCue.PAUSED -> stringResource(R.string.guide_paused)
        TunerCue.IN_TUNE -> stringResource(R.string.in_tune)
        TunerCue.HOLD -> stringResource(R.string.guide_hold)
        TunerCue.CHECK_STRING -> string
            ?.let { stringResource(R.string.guide_play_string, instrumentStringNumber(it, notes.size)) }
            ?: stringResource(R.string.guide_check)
        TunerCue.CHOOSE_STRING -> stringResource(R.string.guide_choose)
        TunerCue.UP -> guidance.semitones?.let { pluralStringResource(R.plurals.guide_up_semitones, it, it) }
            ?: stringResource(if (string == null) R.string.guide_up else R.string.guide_up_slightly)
        TunerCue.DOWN -> guidance.semitones?.let { pluralStringResource(R.plurals.guide_down_semitones, it, it) }
            ?: stringResource(if (string == null) R.string.guide_down else R.string.guide_down_slightly)
    }
    val spoken = rememberLastingGuidance(
        SpokenGuidance(
            text = if (subject.isEmpty()) instruction else "$subject, $instruction",
            // Listening returns after each pluck. Hold steady ends in a moment with one of the others.
            announced = guidance.cue in ANNOUNCED_CUES,
        ),
    )
    val inTune = guidance.cue == TunerCue.IN_TUNE
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().testTag("tuner_guidance").semantics {
            contentDescription = spoken.text
            if (spoken.announced) liveRegion = LiveRegionMode.Polite
        },
    ) {
        // Keeps its line when it is empty, so the scale and the pegs do not jump with each pluck.
        Text(
            text = subject,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag("tuner_subject").semantics { hideFromAccessibility() },
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            modifier = Modifier.fillMaxWidth().heightIn(min = 28.dp),
        ) {
            if (inTune || guidance.cue == TunerCue.UP || guidance.cue == TunerCue.DOWN) {
                Icon(
                    painterResource(if (inTune) R.drawable.ic_pitch_check else R.drawable.ic_pitch_up),
                    contentDescription = null,
                    tint = if (inTune) inTuneColor() else MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.size(24.dp).rotate(if (guidance.cue == TunerCue.DOWN) 180f else 0f),
                )
            }
            Text(
                text = instruction,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f, fill = false).testTag("tuner_direction")
                    .semantics { hideFromAccessibility() },
            )
        }
    }
}

private data class SpokenGuidance(val text: String, val announced: Boolean)

/**
 * Passes on only an instruction that lasts. A wavering pitch must not flood a screen reader, and its own voice reaches
 * the microphone.
 */
@Composable
private fun rememberLastingGuidance(current: SpokenGuidance): SpokenGuidance {
    var lasting by remember { mutableStateOf(current) }
    LaunchedEffect(current) {
        delay(SPOKEN_GUIDANCE_MILLIS)
        lasting = current
    }
    return lasting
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
    note: MidiNote?,
    notation: NoteNotation,
    confirmed: Boolean,
    short: Boolean,
) {
    val noteStyle = MaterialTheme.typography.displayLarge.copy(
        fontSize = if (short) 54.sp else 82.sp,
        lineHeight = if (short) 60.sp else 88.sp,
    )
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
                style = noteStyle,
                fontWeight = FontWeight.SemiBold,
                color = color,
            )
        } else {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    Text(
                        text = parts.letter,
                        textAlign = TextAlign.End,
                        style = noteStyle,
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

private val ANNOUNCED_CUES = setOf(
    TunerCue.UP, TunerCue.DOWN, TunerCue.IN_TUNE, TunerCue.CHECK_STRING, TunerCue.CHOOSE_STRING,
)
private const val SPOKEN_GUIDANCE_MILLIS = 600L

private val WIDE_LAYOUT_WIDTH = 600.dp
private val WIDE_CONTENT_MAX_WIDTH = 1_040.dp
private val COLUMN_MAX_WIDTH = 600.dp
private val SCREEN_PADDING = 16.dp
private val PANE_GAP = 24.dp

// The space that each part needs at the default text size, with a second line for a long instruction.
private val PANE_WIDTH = 360.dp
private val READOUT_HEIGHT = 300.dp
private val STRING_PROGRESS_HEIGHT = 70.dp
private val WIDE_BARS_HEIGHT = 80.dp
private val COLUMN_BARS_HEIGHT = 140.dp
private const val MAX_ZOOM = 1.75f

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
@Preview(name = "Landscape", widthDp = 780, heightDp = 360, showBackground = true)
@Preview(name = "Tablet", widthDp = 1280, heightDp = 800, showBackground = true)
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
