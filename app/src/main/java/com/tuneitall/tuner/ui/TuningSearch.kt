package com.tuneitall.tuner.ui

import com.tuneitall.tuner.model.Instrument
import com.tuneitall.tuner.model.TuningPreset
import com.tuneitall.tuner.storage.NoteNotation

/** Index both spellings once so a search is independent of the displayed notation. */
internal class TuningSearch(presets: List<TuningPreset>) {
    private val entries = presets.map { preset ->
        val keys = buildSet {
            add(searchKey(preset.name))
            for (notation in NoteNotation.entries) {
                val notes = preset.notesLowToHigh.map { noteParts(it, notation) }
                add(searchKey(notes.joinToString("") { it.letter + it.accidental + it.octave }))
                add(searchKey(notes.joinToString("") { it.letter + it.accidental }))
            }
        }
        preset to keys
    }

    fun find(
        query: String,
        instrument: Instrument?,
        stringCount: Int?,
        favoritesOnly: Boolean,
        favorites: Set<String>,
    ): List<TuningPreset> {
        val key = searchKey(query)
        val pinned = mutableListOf<TuningPreset>()
        val others = mutableListOf<TuningPreset>()
        for ((preset, keys) in entries) {
            if (instrument != null && preset.instrument != instrument) continue
            if (stringCount != null && preset.notesLowToHigh.size != stringCount) continue
            val favorite = preset.id in favorites
            if (favoritesOnly && !favorite) continue
            if (key.isNotEmpty() && keys.none { key in it }) continue
            if (favorite) pinned.add(preset) else others.add(preset)
        }
        return pinned.apply { addAll(others) }
    }

    private fun searchKey(value: String) = value.lowercase().replace('♯', '#').replace('♭', 'b')
        .filterNot { it.isWhitespace() || it == ',' }
}
