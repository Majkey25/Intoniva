package com.tuneitall.tuner.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import android.media.AudioFormat
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SongAudioDecoderTest {
    @Test
    fun `aggregate work accepts normal long songs but rejects costly surround audio`() {
        DecodedAudioClock().accept(48_000, 48_000 * 1800, 2)
        SongImportBudget().sourceSize(48_000L * 1800 * 2 * Short.SIZE_BYTES + 44)
        assertEquals(SongDecodeError.TOO_LONG, assertFailsWith<SongDecodeException> {
            DecodedAudioClock().accept(192_000, 192_000 * 1800, 8)
        }.reason)
        assertEquals(SongDecodeError.DECODE_FAILED, assertFailsWith<SongDecodeException> {
            decodePcmSamples(ByteBuffer.allocate(SongImportBudget.MAX_PCM_BYTES + 8), 2,
                AudioFormat.ENCODING_PCM_FLOAT)
        }.reason)
    }

    @Test
    fun `import rejects source packet timestamp stall and elapsed work over budget`() {
        var now = 0L
        val budget = SongImportBudget { now }
        budget.sourceSize(1)
        budget.packet(1024, 0)
        budget.packet(1024, 1)
        assertFailsWith<SongDecodeException> { budget.packet(1, 0) }
        assertFailsWith<SongDecodeException> { budget.sourceSize(SongImportBudget.MAX_SOURCE_BYTES + 1) }
        now = SongImportBudget.MAX_STALL_NANOS - 1
        budget.decoding(true)
        now += SongImportBudget.MAX_STALL_NANOS
        assertFailsWith<SongDecodeException> { budget.decoding(false) }
        now = SongImportBudget.MAX_WORK_NANOS
        assertFailsWith<SongDecodeException> { budget.check() }
        val bytes = SongImportBudget()
        bytes.packet(SongImportBudget.MAX_SOURCE_BYTES.toInt(), 0)
        assertFailsWith<SongDecodeException> { bytes.packet(1, 0) }
        val packets = SongImportBudget()
        repeat(SongImportBudget.MAX_PACKETS) { packets.packet(0, 0) }
        assertFailsWith<SongDecodeException> { packets.packet(0, 0) }
    }

    @Test
    fun `slow staging does not consume the codec output stall budget`() {
        var now = 0L
        val budget = SongImportBudget { now }
        now = 6_000_000_000L
        budget.beginDecoding()
        budget.decoding(false)
        now += SongImportBudget.MAX_STALL_NANOS
        assertFailsWith<SongDecodeException> { budget.decoding(false) }
        now = SongImportBudget.MAX_WORK_NANOS
        assertFailsWith<SongDecodeException> { budget.beginDecoding() }
    }
    @Test
    fun `decoded duration follows frames and rejects format changes and excess frames`() {
        val clock = DecodedAudioClock()
        clock.accept(48_000, 24_000, 2)
        clock.accept(48_000, 24_000, 2)
        assertEquals(1000L, clock.durationMillis)
        assertEquals(SongDecodeError.UNSUPPORTED_PCM,
            assertFailsWith<SongDecodeException> { clock.accept(44_100, 1024, 2) }.reason)
        assertEquals(SongDecodeError.UNSUPPORTED_PCM,
            assertFailsWith<SongDecodeException> { clock.accept(48_000, 1024, 1) }.reason)
        assertEquals(SongDecodeError.TOO_LONG,
            assertFailsWith<SongDecodeException> { clock.accept(48_000, 48_000 * 1800, 2) }.reason)
        assertEquals(1000L, clock.durationMillis)
    }

    @Test
    fun `decoded timestamps preserve forward gaps without padding the original offset or small jitter`() {
        val clock = DecodedAudioClock()
        clock.accept(48_000, 0, 2)
        assertEquals(0, clock.gapBefore(1_000_000L))
        clock.accept(48_000, 24_000, 2)
        assertEquals(0, clock.gapBefore(1_501_000L))
        clock.accept(48_000, 24_000, 2)
        val gap = clock.gapBefore(3_000_000L)
        assertEquals(48_000, gap)
        clock.accept(48_000, gap, 2)
        clock.accept(48_000, 24_000, 2)
        assertEquals(2_500L, clock.durationMillis)
        assertEquals(0, clock.gapBefore(3_499_999L))
        assertFailsWith<SongDecodeException> { clock.gapBefore(Long.MAX_VALUE) }
    }

    @Test
    fun `decode progress follows bounded frames and saturates without wrapping`() {
        val clock = DecodedAudioClock()
        assertEquals(0, clock.progress(1_000_000))
        clock.accept(48_000, 24_000, 2)
        assertEquals(45, clock.progress(1_000_000))
        clock.accept(48_000, 24_000, 2)
        assertEquals(89, clock.progress(1_000_000))
        clock.accept(48_000, 48_000 * 1799, 2)
        assertEquals(89, clock.progress(1))
        assertEquals(89, clock.progress(1_800_000_000))
        for (duration in listOf(Long.MIN_VALUE, -1L, 0L, Long.MAX_VALUE)) {
            assertEquals(0, clock.progress(duration))
        }
    }
    @Test
    fun `pcm16 decoder preserves every channel including opposite polarity`() {
        val source = shortArrayOf(Short.MAX_VALUE, Short.MIN_VALUE, 16_384, -16_384, 0, 8_192)
        val buffer = ByteBuffer.allocate(source.size * Short.SIZE_BYTES).order(ByteOrder.nativeOrder())
        source.forEach(buffer::putShort)
        buffer.flip()

        assertContentEquals(source.map { it / 32_768f }.toFloatArray(),
            decodePcmSamples(buffer, 2, AudioFormat.ENCODING_PCM_16BIT))
        assertEquals(0, buffer.position())
    }

    @Test
    fun `pcm reuses equal sized packets without leaking samples into the final short packet`() {
        val first = decodePcmSamples(floats(1f, -1f, 0.5f, -0.5f), 2, AudioFormat.ENCODING_PCM_FLOAT)
        val next = decodePcmSamples(floats(0.25f, 0f, 0f, 1f), 2, AudioFormat.ENCODING_PCM_FLOAT, first)
        assertSame(first, next)
        assertContentEquals(floatArrayOf(0.25f, 0f, 0f, 1f), next)

        val last = decodePcmSamples(floats(-0.25f, 0.25f), 2, AudioFormat.ENCODING_PCM_FLOAT, next)
        assertContentEquals(floatArrayOf(-0.25f, 0.25f), last)
    }

    @Test
    fun `cancelled pcm stops before conversion or partway through a large packet`() {
        val input = ByteBuffer.allocateDirect(SongImportBudget.MAX_PCM_BYTES)
        val samples = FloatArray(input.remaining() / Short.SIZE_BYTES) { 1f }
        assertFailsWith<CancellationException> {
            decodePcmSamples(input, 2, AudioFormat.ENCODING_PCM_16BIT, samples) { throw CancellationException() }
        }
        assertTrue(samples.all { it == 1f })

        assertFailsWith<CancellationException> {
            decodePcmSamples(input, 2, AudioFormat.ENCODING_PCM_16BIT, samples) {
                if (samples.first() == 0f) throw CancellationException()
            }
        }
        assertTrue(samples.indexOfFirst { it == 1f } in 1..4_096)
        assertEquals(0, input.position())
    }

    @Test
    fun `pcm decoder rejects incomplete frames and invalid formats`() {
        for (channels in listOf(0, 9)) {
            assertEquals(SongDecodeError.UNSUPPORTED_PCM,
                assertFailsWith<SongDecodeException> {
                    decodePcmSamples(ByteBuffer.allocate(0), channels, AudioFormat.ENCODING_PCM_16BIT)
                }.reason)
        }
        for (bytes in listOf(1, 2, 6)) {
            assertFailsWith<IllegalArgumentException> {
                decodePcmSamples(ByteBuffer.allocate(bytes), 2, AudioFormat.ENCODING_PCM_16BIT)
            }
        }
        assertFailsWith<IllegalArgumentException> {
            decodePcmSamples(ByteBuffer.allocate(4), 2, AudioFormat.ENCODING_PCM_FLOAT)
        }
        assertEquals(SongDecodeError.UNSUPPORTED_PCM,
            assertFailsWith<SongDecodeException> {
                decodePcmSamples(ByteBuffer.allocate(0), 1, AudioFormat.ENCODING_PCM_8BIT)
            }.reason)
    }

    @Test
    fun `float PCM remains interleaved and bounded and rejects nonfinite samples`() {
        assertContentEquals(floatArrayOf(1f, -1f, 0.5f, -0.5f, 1f, -1f),
            decodePcmSamples(floats(1f, -1f, 0.5f, -0.5f, 2f, -2f), 2, AudioFormat.ENCODING_PCM_FLOAT))
        for (invalid in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertFailsWith<IllegalArgumentException> {
                decodePcmSamples(floats(0.5f, invalid), 2, AudioFormat.ENCODING_PCM_FLOAT)
            }
        }
        assertContentEquals(FloatArray(0),
            decodePcmSamples(ByteBuffer.allocate(0), 8, AudioFormat.ENCODING_PCM_FLOAT))
    }

    @Test
    fun `mono and multichannel conversion honor the buffer slice without consuming it`() {
        val buffer = floats(0.9f, 0.25f, -0.5f, 0.8f)
        buffer.position(4)
        buffer.limit(12)
        assertContentEquals(floatArrayOf(0.25f, -0.5f),
            decodePcmSamples(buffer, 1, AudioFormat.ENCODING_PCM_FLOAT))
        assertEquals(4, buffer.position())
        assertEquals(12, buffer.limit())
        val surround = FloatArray(8) { it / 8f }
        assertContentEquals(surround, decodePcmSamples(floats(*surround), 8, AudioFormat.ENCODING_PCM_FLOAT))
    }

    private fun floats(vararg samples: Float): ByteBuffer =
        ByteBuffer.allocate(samples.size * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()).apply {
            samples.forEach(::putFloat)
            flip()
        }
}
