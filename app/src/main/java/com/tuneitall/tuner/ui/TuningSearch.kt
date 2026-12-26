package com.tuneitall.tuner.ui

import com.tuneitall.tuner.model.Instrument
import com.tuneitall.tuner.model.TuningPreset

internal class TuningSearch(presets: List<TuningPreset>) {
    private val entries = presets.map { Entry(it, normalizeName(it.name)) }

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
        for ((preset, title) in entries) {
            if (instrument != null && preset.instrument != instrument) continue
            if (stringCount != null && preset.notesLowToHigh.size != stringCount) continue
            val favorite = preset.id in favorites
            if (favoritesOnly && !favorite) continue
            if (name !in title && (sequence == null || !matches(preset, sequence))) continue
            if (favorite) pinned.add(preset) else others.add(preset)
        }
        return pinned.apply { addAll(others) }
    }

    private fun normalizeName(value: String) = value.trim().lowercase().replace('♯', '#').replace('♭', 'b')

    private fun matches(preset: TuningPreset, sequence: List<SearchNote>): Boolean {
        val notes = preset.notesLowToHigh
        return (0..notes.size - sequence.size).any { start ->
            sequence.indices.all { i ->
                val midi = notes[start + i].value
                val note = sequence[i]
                if (note.midi == null) midi % 12 == note.pitchClass else midi == note.midi
            }
        }
    }

    // Uppercase B and the b in compact eadgbe are notes. In Eb the b means flat.
    private fun noteSequence(query: String): List<SearchNote>? {
        val text = query.trim()
        val input = if (text.length > 2 && text.drop(1).all { it in 'a'..'g' }) text.uppercase() else text
        val result = mutableListOf<SearchNote>()
        var index = 0
        while (index < input.length) {
            val c = input[index++]
            if (c.isWhitespace() || c in ",/-") continue
            val pitch = when (c.uppercaseChar()) {
                'C' -> 0
                'D' -> 2
                'E' -> 4
                'F' -> 5
                'G' -> 7
                'A' -> 9
                'B' -> 11
                else -> return null
            }
            val offset = when (input.getOrNull(index)) {
                '#', '♯' -> { index++; 1 }
                '♭', 'b' -> { index++; -1 }
                else -> 0
            }
            val start = index
            if (input.getOrNull(index) == '-' && input.getOrNull(index + 1)?.isDigit() == true) index++
            while (index < input.length && input[index].isDigit()) index++
            val octave = if (index == start) null else input.substring(start, index).toIntOrNull()
                ?.takeIf { it in -1..9 } ?: return null
            result.add(SearchNote((pitch + offset + 12) % 12, octave?.let { 12 * (it + 1) + pitch + offset }))
        }
        return result.takeIf { it.isNotEmpty() }
    }

    private data class SearchNote(val pitchClass: Int, val midi: Int?)
    private data class Entry(val preset: TuningPreset, val title: String)
}
