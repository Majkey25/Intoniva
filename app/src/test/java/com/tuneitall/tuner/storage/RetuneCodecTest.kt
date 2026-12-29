package com.tuneitall.tuner.storage

import com.tuneitall.tuner.model.MidiNote
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RetuneCodecTest {
    private val notes = listOf(40, 45, 50, 55, 59, 64).map(::MidiNote)

    @Test
    fun `strings survive a restart and are only marked as expired after one day`() {
        val strings = SavedStrings(notes)
        val encoded = RetuneCodec.encode(strings, savedAtMillis = 1_000)
        assertEquals("1000:40,45,50,55,59,64", encoded)
        assertEquals(strings, RetuneCodec.decode(encoded, nowMillis = 1_000))
        assertEquals(strings, RetuneCodec.decode(encoded, nowMillis = 1_000 + RetuneCodec.MAX_AGE_MILLIS))

        // Without the notes, the tuner would take every string for a tuned one.
        val expired = strings.copy(expired = true)
        assertEquals(expired, RetuneCodec.decode(encoded, nowMillis = 1_001 + RetuneCodec.MAX_AGE_MILLIS))
        assertEquals(expired, RetuneCodec.decode(encoded, nowMillis = 999), "The clock moved back")
    }

    @Test
    fun `checked and unconfirmed strings keep their marks`() {
        val strings = SavedStrings(notes, unconfirmed = setOf(2, 5), checked = setOf(0, 1))
        val encoded = RetuneCodec.encode(strings, savedAtMillis = 1_000)
        assertEquals("1000:40+,45+,50?,55,59,64?", encoded)
        assertEquals(strings, RetuneCodec.decode(encoded, nowMillis = 1_000))
    }

    @Test
    fun `damaged values are ignored`() {
        val damagedValues = listOf(
            "", ":", "1000", "1000:", "40,45", "x:40,45", "1000:40,,50", "1000:40,E2", "1000:40,128", "1000:-1",
            "1000:40*", "1000:40?+", "1000:?", "1000:99999999999",
        )
        for (damaged in damagedValues) assertNull(RetuneCodec.decode(damaged, nowMillis = 1_000), damaged)
    }
}
