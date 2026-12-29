package com.tuneitall.tuner.music

import com.tuneitall.tuner.model.TuningPreset
import kotlin.random.Random

enum class NoteBank { LEARNING, LEARNED }

data class NoteTrainingSets(
    val learning: Set<Int> = setOf(0, 2, 4),
    val learned: Set<Int> = emptySet(),
) {
    init {
        require((learning + learned).all { it in 0..11 })
        require(learning.intersect(learned).isEmpty())
    }

    fun notes(bank: NoteBank): Set<Int> = if (bank == NoteBank.LEARNING) learning else learned

    fun update(bank: NoteBank, notes: Set<Int>): NoteTrainingSets = when (bank) {
        NoteBank.LEARNING -> NoteTrainingSets(notes.toSet(), learned - notes)
        NoteBank.LEARNED -> NoteTrainingSets(learning - notes, notes.toSet())
    }
}

fun <T> nextTrainerItem(items: List<T>, previous: T? = null, random: Random = Random.Default): T {
    require(items.isNotEmpty())
    return items.filter { it != previous }.ifEmpty { items }.random(random)
}

internal fun trainerVoicings(tuning: TuningPreset, catalog: ChordShapeCatalog): Map<Chord, Set<Int>> = buildMap {
    for (root in 0..11) {
        for (quality in instructionalChordQualities) {
            val chord = Chord(root, quality)
            val shape = catalog.shape(tuning.id, chord) ?: continue
            put(chord, shape.frets.mapIndexedNotNull { index, fret ->
                if (fret < 0) null else (tuning.notesLowToHigh[index].value + fret) % 12
            }.toSet())
        }
    }
}

internal fun shuffledChordRound(
    sounds: List<Set<Int>>, previous: Int? = null, random: Random = Random.Default,
): IntArray {
    // Two names can describe the same sound, for example C6 and Am7.
    val order = sounds.indices.shuffled(random).distinctBy { sounds[it] }.toIntArray()
    if (previous != null && order.size > 1 && sounds[order.first()] == sounds[previous]) {
        val swap = random.nextInt(1, order.size)
        val first = order[0]
        order[0] = order[swap]
        order[swap] = first
    }
    return order
}
