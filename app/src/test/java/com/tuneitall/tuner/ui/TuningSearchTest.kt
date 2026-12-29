package com.tuneitall.tuner.ui

import com.tuneitall.tuner.model.Instrument
import com.tuneitall.tuner.model.TuningCatalog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TuningSearchTest {
    private val index = TuningSearch(TuningCatalog.presets)

    private fun guitar(query: String) = index.find(query, Instrument.GUITAR, 6, false, emptySet()).map { it.id }

    @Test
    fun `names and note sequences accept keyboard and musical accidentals`() {
        assertTrue("guitar-6-standard" in guitar("e a d g b e"))
        assertTrue("guitar-6-standard" in guitar("eadgbe"))
        assertTrue("guitar-6-standard" in guitar("Eadgbe"))
        assertTrue("guitar-6-standard-e-flat" !in guitar("B2"))
        assertTrue("guitar-6-open-e" !in guitar("E♭"))
        assertTrue("guitar-6-open-e" in guitar("E B"))
        assertTrue("guitar-6-standard" in guitar("E2 A2 D3 G3 B3 E4"))
        assertTrue("guitar-6-drop-c-sharp" in guitar("Drop C#"))
        assertTrue("guitar-6-standard-e-flat" in guitar("Eb Ab Db Gb Bb Eb"))
        assertTrue("guitar-6-standard-e-flat" in guitar("D♯ G♯ C♯ F♯ A♯ D♯"))
        assertTrue(guitar("unknown").isEmpty())
    }

    @Test
    fun `mixed enharmonic names and optional octaves match consecutive strings`() {
        assertTrue("guitar-6-standard-e-flat" in guitar("Eb2 / G♯ / Db3 / F# / Bb3 / D♯"))
        assertTrue("guitar-6-standard" in guitar("E2-A-D3-G-B-E4"))
        assertTrue("guitar-6-standard" !in guitar("E3-A-D3"))
        assertTrue("guitar-6-standard" !in guitar("G3-E4"))
        assertTrue(guitar("E9999999999999999 A").isEmpty())
    }

    @Test
    fun `favorites stay first and filters combine with the query`() {
        val favorites = setOf("bass-4-standard")
        val results = index.find("EADG", null, null, false, favorites)
        assertEquals("bass-4-standard", results.first().id)
        assertTrue(results.size > 1)
        assertTrue(index.find("EADG", Instrument.GUITAR, null, true, favorites).isEmpty())
        assertTrue(index.find("EADG", null, 6, true, favorites).isEmpty())
    }
}
