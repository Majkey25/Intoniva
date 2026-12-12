package com.tuneitall.tuner.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.size
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.tuneitall.tuner.R
import com.tuneitall.tuner.audio.ReferenceTonePlayer
import com.tuneitall.tuner.model.TuningPreset
import com.tuneitall.tuner.music.Chord
import com.tuneitall.tuner.music.ChordShapeCatalog
import com.tuneitall.tuner.music.NoteTrainingSets
import com.tuneitall.tuner.music.midiToHertz
import com.tuneitall.tuner.music.nextTrainerItem
import com.tuneitall.tuner.music.shuffledChordRound
import com.tuneitall.tuner.music.trainerChoices
import com.tuneitall.tuner.music.trainerVoicings
import com.tuneitall.tuner.music.voicingFrequencies
import com.tuneitall.tuner.storage.NoteNotation
import com.tuneitall.tuner.storage.TrainerStats
import com.tuneitall.tuner.ui.theme.errorBackgroundColor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random

private enum class TrainerExercise { CHORDS, NOTES }
internal enum class TrainerMode { QUIZ, LEARN }

@Composable
fun TrainerScreen(
    stats: TrainerStats,
    tunings: List<TuningPreset>,
    notation: NoteNotation,
    catalog: ChordShapeCatalog,
    onRecord: (Boolean) -> Unit,
    onReset: () -> Unit,
    noteSets: NoteTrainingSets,
    onNoteSetsChanged: (NoteTrainingSets) -> Unit,
) {
    var exercise by rememberSaveable { mutableStateOf(TrainerExercise.CHORDS) }
    var mode by rememberSaveable { mutableStateOf(TrainerMode.QUIZ) }
    var audioFailed by remember { mutableStateOf(false) }
    var repeating by remember { mutableStateOf(false) }
    val player = remember { ReferenceTonePlayer() }
    val dispatcher = remember { Dispatchers.IO.limitedParallelism(1) }
    val scope = rememberCoroutineScope()
    var audioJob by remember { mutableStateOf<Job?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    fun stopAudio() {
        audioJob?.cancel()
        repeating = false
        player.stop()
    }

    fun play(repeat: Boolean = false, action: (() -> Boolean) -> Unit) {
        stopAudio()
        repeating = repeat
        audioJob = scope.launch {
            try {
                withContext(dispatcher) {
                    ensureActive()
                    val context = coroutineContext
                    action { context.isActive }
                }
                audioFailed = false
            } catch (error: CancellationException) {
                throw error
            } catch (_: RuntimeException) {
                repeating = false
                audioFailed = true
            }
        }
    }

    DisposableEffect(player, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) stopAudio()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            audioJob?.cancel()
            player.close()
        }
    }

    val header: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.destination_trainer), Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                var scoreMenu by remember { mutableStateOf(false) }
                Box {
                    TextButton(onClick = { scoreMenu = true }) {
                        Text(stringResource(R.string.trainer_score, stats.correct, stats.attempts),
                            style = MaterialTheme.typography.labelMedium, modifier = Modifier.testTag("trainer_score"))
                        Icon(painterResource(R.drawable.ic_expand_more),
                            stringResource(R.string.trainer_reset_score), Modifier.size(18.dp))
                    }
                    DropdownMenu(expanded = scoreMenu, onDismissRequest = { scoreMenu = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.trainer_reset_score)) }, enabled = stats.attempts > 0,
                            onClick = { onReset(); scoreMenu = false })
                    }
                }
            }
            MusicTabs(
                TrainerExercise.entries, exercise,
                label = { stringResource(if (it == TrainerExercise.CHORDS) R.string.trainer_chords else R.string.trainer_notes) },
                tag = { "trainer_exercise_${it.name.lowercase()}" },
                onSelected = { stopAudio(); exercise = it },
            )
            MusicChoiceGrid(
                TrainerMode.entries, columns = 2, selected = { it == mode },
                label = {
                    stringResource(when {
                        it == TrainerMode.QUIZ -> R.string.trainer_quiz
                        exercise == TrainerExercise.NOTES -> R.string.trainer_listen
                        else -> R.string.trainer_learn
                    })
                },
                tag = { "trainer_mode_${it.name.lowercase()}" },
                onSelected = { stopAudio(); mode = it },
            )
            if (audioFailed) Text(stringResource(R.string.audio_initialization_failed), color = errorBackgroundColor())
        }
    }
    val screenModifier = Modifier.fillMaxSize().safeDrawingPadding()
        .padding(horizontal = 16.dp, vertical = 8.dp).testTag("trainer_screen")
    when (exercise) {
        TrainerExercise.CHORDS -> ChordTrainer(
            mode, tunings, notation, catalog, onRecord, ::stopAudio,
            onPlay = { tuning, chord ->
                catalog.shape(tuning.id, chord)?.let { shape ->
                    play { current -> player.playChord(voicingFrequencies(tuning.notesLowToHigh, shape), current) }
                }
            },
            modifier = screenModifier, header = header,
        )
        TrainerExercise.NOTES -> NoteTrainer(
            mode, noteSets, notation, onNoteSetsChanged, onRecord,
            onPlay = { pitch -> play { current -> player.play(midiToHertz(60 + pitch), current) } },
            onRepeat = { a, b -> play(repeat = true) { current -> player.repeatNotes(midiToHertz(60 + a), midiToHertz(60 + b), current) } },
            onStop = ::stopAudio, repeating = repeating, modifier = screenModifier, header = header,
        )
    }
}

@Composable
internal fun ChordTrainer(
    mode: TrainerMode, tunings: List<TuningPreset>, notation: NoteNotation, catalog: ChordShapeCatalog,
    onRecord: (Boolean) -> Unit, onStop: () -> Unit, onPlay: (TuningPreset, Chord) -> Unit,
    modifier: Modifier,
    header: @Composable () -> Unit = {},
) {
    val supported = remember(tunings, catalog) { tunings.filter { catalog.supports(it.id) } }
    require(supported.isNotEmpty())
    var tuningId by rememberSaveable { mutableStateOf("guitar-6-standard") }
    val tuning = supported.firstOrNull { it.id == tuningId } ?: supported.first()
    val voicings = remember(tuning, catalog) { trainerVoicings(tuning, catalog) }
    val chords = remember(voicings) { voicings.keys.toList() }
    val sounds = remember(voicings) { voicings.values.toList() }
    var lessonIndex by rememberSaveable(tuning.id) { mutableIntStateOf(Random.nextInt(chords.size)) }
    var round by rememberSaveable(tuning.id) { mutableStateOf(shuffledChordRound(sounds)) }
    val quizIndex = round.first()
    var choiceSeed by rememberSaveable { mutableIntStateOf(Random.nextInt()) }
    var answeredCorrectly by rememberSaveable(tuning.id, quizIndex) { mutableStateOf<Boolean?>(null) }
    var revealed by rememberSaveable(tuning.id, quizIndex) { mutableStateOf(false) }
    var showPicker by remember { mutableStateOf(false) }
    var showDiagram by remember(mode, tuning.id) { mutableStateOf(false) }
    val chord = chords[if (mode == TrainerMode.LEARN) lessonIndex else quizIndex]

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).testTag("trainer_content"),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            header()
            TuningSelector(supported, tuning.id, onSelected = { onStop(); tuningId = it })
            if (mode == TrainerMode.LEARN) {
                ChordPreview(chord, tuning, notation, catalog, labelTag = "trainer_chord_label")
                OutlinedButton(onClick = { showPicker = true }, modifier = Modifier.fillMaxWidth().testTag("trainer_choose_chord")) {
                    Text(stringResource(R.string.trainer_choose_chord))
                }
            } else {
                val choices = remember(chord, choiceSeed, voicings) {
                    trainerChoices(chord, choiceSeed, sounds[quizIndex], voicings)
                }
                val resolved = answeredCorrectly != null || revealed
                TrainerPrompt(R.string.trainer_question, answeredCorrectly, revealed, formatChord(chord, notation), "trainer_feedback")
                TrainerAnswerGrid(choices, chord.takeIf { resolved }, { formatChord(it, notation) },
                    { "trainer_answer_${formatChord(it, notation)}" }) {
                    if (answeredCorrectly == null && !revealed) { answeredCorrectly = it == chord; onRecord(it == chord) }
                }
                if (resolved) {
                    TextButton(onClick = { showDiagram = true }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                        Text(stringResource(R.string.show_chord_diagrams))
                    }
                } else {
                    TextButton(onClick = { revealed = true }, modifier = Modifier.align(Alignment.CenterHorizontally).testTag("trainer_reveal")) {
                        Text(stringResource(R.string.trainer_show_answer))
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().testTag("trainer_controls"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TrainerPlayButton(R.string.trainer_play_chord, Modifier.weight(1f).testTag("trainer_play")) { onPlay(tuning, chord) }
            OutlinedButton(
                onClick = {
                    onStop()
                    if (mode == TrainerMode.LEARN) {
                        lessonIndex = nextTrainerItem(chords.indices.toList(), lessonIndex)
                        onPlay(tuning, chords[lessonIndex])
                    } else {
                        round = if (round.size == 1) shuffledChordRound(sounds, quizIndex)
                            else round.copyOfRange(1, round.size)
                        choiceSeed = Random.nextInt()
                        answeredCorrectly = null
                        revealed = false
                        showDiagram = false
                        onPlay(tuning, chords[round.first()])
                    }
                },
                modifier = Modifier.weight(1f).heightIn(min = 52.dp).testTag("trainer_next_question"),
            ) { Text(stringResource(R.string.trainer_next)) }
        }
    }
    if (showDiagram) AlertDialog(
        onDismissRequest = { showDiagram = false },
        title = { Text(formatChord(chord, notation)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ChordDiagram(chord, tuning, notation, catalog, Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(onClick = { showDiagram = false }, colors = dialogTextButtonColors()) { Text(stringResource(android.R.string.ok)) } },
    )
    if (showPicker) AlertDialog(
        onDismissRequest = { showPicker = false },
        title = { Text(stringResource(R.string.trainer_choose_chord)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ChordPicker(chords[lessonIndex], notation, isAvailable = chords::contains) { choice ->
                    val index = chords.indexOf(choice)
                    if (index >= 0) { onStop(); lessonIndex = index }
                }
            }
        },
        confirmButton = { TextButton(onClick = { showPicker = false }, colors = dialogTextButtonColors()) { Text(stringResource(android.R.string.ok)) } },
    )
}

@Composable
internal fun TrainerPlayButton(label: Int, modifier: Modifier, enabled: Boolean = true, onPlay: () -> Unit) {
    Button(onClick = onPlay, enabled = enabled, modifier = modifier.heightIn(min = 52.dp),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)) {
        Icon(painterResource(R.drawable.ic_setting_volume_up), null, Modifier.padding(end = 6.dp).size(20.dp))
        Text(stringResource(label), textAlign = TextAlign.Center)
    }
}

@Composable
internal fun <T : Any> TrainerAnswerGrid(
    choices: List<T>, answer: T?, label: (T) -> String, tag: (T) -> String, onAnswer: (T) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val columns = if (choices.size == 3) 3 else 2
    choices.chunked(columns).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { choice ->
                val correct = choice == answer
                OutlinedButton(onClick = { onAnswer(choice) }, enabled = answer == null,
                    contentPadding = PaddingValues(8.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = colors.onBackground,
                        disabledContainerColor = if (correct) colors.primary else colors.surfaceContainerHigh,
                        disabledContentColor = if (correct) colors.onPrimary else colors.onSurfaceVariant,
                    ),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.weight(1f).heightIn(min = 64.dp).testTag(tag(choice))) {
                    Text(label(choice), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center,
                        fontWeight = if (correct) FontWeight.Bold else FontWeight.Medium)
                }
            }
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
internal fun TrainerPrompt(question: Int, correct: Boolean?, revealed: Boolean, answer: String, tag: String) {
    val resolved = correct != null || revealed
    Text(
        when {
            revealed -> stringResource(R.string.trainer_answer_revealed, answer)
            correct == true -> stringResource(R.string.trainer_correct_answer, answer)
            correct == false -> stringResource(R.string.trainer_incorrect, answer)
            else -> stringResource(question)
        },
        color = when (correct) {
            true -> MaterialTheme.colorScheme.primary
            false -> errorBackgroundColor()
            null -> MaterialTheme.colorScheme.onBackground
        },
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }
            .then(if (resolved) Modifier.testTag(tag) else Modifier),
        textAlign = TextAlign.Center,
    )
}
