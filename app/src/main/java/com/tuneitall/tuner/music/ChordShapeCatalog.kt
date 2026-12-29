package com.tuneitall.tuner.music

import android.content.res.Resources
import com.tuneitall.tuner.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class ChordShapeCatalog internal constructor(
    private val shapes: Map<String, Map<Chord, ChordVoicing>>,
) {
    fun shape(tuningId: String, chord: Chord): ChordVoicing? =
        if (chord.bassPitchClass == null) shapes[tuningId]?.get(chord) else null

    fun supports(tuningId: String): Boolean = tuningId in shapes

    /** Writes the bundled table format. Tests regenerate it from the pinned chords-db snapshot. */
    internal fun encode(): String = buildString {
        shapes.forEach { (tuningId, voicings) ->
            voicings.forEach { (chord, voicing) ->
                val lists = listOf(voicing.frets, voicing.fingers, voicing.barres).joinToString("|") { it.joinToString(",") }
                append("$tuningId|${chord.rootPitchClass}|${chord.quality.name}|$lists|${voicing.baseFret}\n")
            }
        }
    }

    companion object {
        private val loadMutex = Mutex()
        private var loadedCatalog: ChordShapeCatalog? = null

        suspend fun load(resources: Resources): ChordShapeCatalog = withContext(Dispatchers.IO) {
            loadMutex.withLock {
                loadedCatalog ?: fromResources(resources).also { loadedCatalog = it }
            }
        }

        fun decode(table: String): ChordShapeCatalog {
            val shapes = LinkedHashMap<String, MutableMap<Chord, ChordVoicing>>()
            table.lineSequence().filter(String::isNotEmpty).forEach { line ->
                val fields = line.split('|')
                require(fields.size == 7) { "Chord table row must have seven fields: $line" }
                val chord = Chord(fields[1].toInt(), ChordQuality.valueOf(fields[2]))
                shapes.getOrPut(fields[0], ::LinkedHashMap)[chord] = ChordVoicing(
                    frets = fields[3].toIntList(),
                    fingers = fields[4].toIntList(),
                    barres = fields[5].toIntList(),
                    baseFret = fields[6].toInt(),
                )
            }
            return ChordShapeCatalog(shapes)
        }

        fun fromResources(resources: Resources): ChordShapeCatalog = decode(
            resources.openRawResource(R.raw.chord_shapes).bufferedReader(Charsets.UTF_8).use { it.readText() },
        )
    }
}

private fun String.toIntList(): List<Int> = if (isEmpty()) emptyList() else split(',').map(String::toInt)
