package com.tuneitall.tuner.ui

import com.tuneitall.tuner.model.Instrument
import com.tuneitall.tuner.model.TuningPreset
import com.tuneitall.tuner.storage.NoteNotation

/** Index both spellings once so a search is independent of the displayed notation. */
internal class TuningSearch(presets: List<TuningPreset>) {
    private val entries = presets.map { preset ->
        val keys = buildSet {
            for (notation in NoteNotation.entries) {
                val notes = preset.notesLowToHigh.map { noteParts(it, notation) }
                add(notes.joinToString(" ", " ", " ") { it.letter + it.accidental + it.octave })
                add(notes.joinToString(" ", " ", " ") { it.letter + it.accidental })
            }
        }
        Entry(preset, normalizeName(preset.name), keys)
    }

    fun find(
        query: String,
        instrument: Instrument?,
        stringCount: Int?,
        favoritesOnly: Boolean,
        favorites: Set<String>,
    ): List<TuningPreset> {
        val name = normalizeName(query)
        val sequence = noteSequence(query)
        val pinned = mutableListOf<TuningPreset>()
        val others = mutableListOf<TuningPreset>()
        for ((preset, title, spellings) in entries) {
            if (instrument != null && preset.instrument != instrument) continue
            if (stringCount != null && preset.notesLowToHigh.size != stringCount) continue
            val favorite = preset.id in favorites
            if (favoritesOnly && !favorite) continue
            if (name !in title && (sequence == null || spellings.none { sequence in it })) continue
            if (favorite) pinned.add(preset) else others.add(preset)
        }
        return pinned.apply { addAll(others) }
    }

    private fun normalizeName(value: String) = value.trim().lowercase().replace('♯', '#').replace('♭', 'b')

    // Keep uppercase B separate from a flat. In a compact lowercase run such as eadgbe, b is a note.
    private fun noteSequence(query: String): String? {
        val text = query.trim().replace('#', '♯')
        val input = if (text.length > 2 && text.drop(1).all { it in 'a'..'g' }) text.uppercase() else text
        val result = StringBuilder(" ")
        var index = 0
        while (index < input.length) {
            val c = input[index++]
            if (c.isWhitespace() || c == ',') continue
            if (c.uppercaseChar() !in 'A'..'G') return null
            result.append(c.uppercaseChar())
            when (input.getOrNull(index)) {
                '♯' -> { result.append('♯'); index++ }
                '♭', 'b' -> { result.append('♭'); index++ }
            }
            if (input.getOrNull(index) == '-') result.append(input[index++])
            while (index < input.length && input[index].isDigit()) result.append(input[index++])
            result.append(' ')
        }
        return result.toString().takeIf { it.length > 1 }
    }

    private data class Entry(val preset: TuningPreset, val title: String, val spellings: Set<String>)
}
