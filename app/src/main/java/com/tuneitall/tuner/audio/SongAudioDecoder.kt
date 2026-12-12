package com.tuneitall.tuner.audio

import android.content.Context
import android.database.Cursor
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import com.tuneitall.tuner.music.NoteRange
import com.tuneitall.tuner.music.SongAnalysisMode
import com.tuneitall.tuner.music.SongEvent
import com.tuneitall.tuner.music.StreamingHarmonicFeatureExtractor
import com.tuneitall.tuner.music.StreamingTempoAnalyzer
import com.tuneitall.tuner.music.TempoEstimate
import com.tuneitall.tuner.music.analyzeChords
import com.tuneitall.tuner.music.analyzeNotes
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

enum class SongDecodeError {
    NO_AUDIO_TRACK,
    TOO_LONG,
    UNSUPPORTED_PCM,
    DECODE_FAILED,
}

class SongDecodeException(val reason: SongDecodeError, cause: Throwable? = null) : Exception(reason.name, cause)

data class SongAnalysisResult(
    val durationMillis: Long,
    val events: List<SongEvent>,
    val sourceFile: File? = null,
)

class SongAudioDecoder(context: Context) {
    private val applicationContext = context.applicationContext

    init {
        synchronized(cacheLock) {
            if (!cachePrepared) {
                applicationContext.cacheDir.listFiles().orEmpty()
                    .filter { it.isFile && it.name.startsWith("song-import-") }
                    .forEach { it.delete() }
                cachePrepared = true
            }
        }
    }

    fun analyze(
        uri: Uri,
        mode: SongAnalysisMode = SongAnalysisMode.CHORDS,
        noteRange: NoteRange = NoteRange.ANY,
        isCancelled: () -> Boolean = { false },
        onProgress: (Int) -> Unit = {},
        onDisplayName: (String) -> Unit = {},
        retainSource: Boolean = false,
        retainedFile: File? = null,
    ): SongAnalysisResult = SongImportSession(isCancelled).use { session ->
        session.check()
        if (retainedFile == null) onDisplayName(audioDisplayName(applicationContext, uri, session))
        val cancelled = { session.check(); false }
        var sourceFile: File? = null
        var completed = false
        try {
            var extractor: StreamingHarmonicFeatureExtractor? = null
            val durationMillis = decode(uri, session, onProgress, retainedFile = retainedFile, retainSource = { file ->
                if (retainSource) sourceFile = file
                retainSource
            }) { sampleRate, channels, samples ->
                val activeExtractor = extractor ?: StreamingHarmonicFeatureExtractor(
                    sampleRate, isCancelled = cancelled, channelCount = channels,
                    includeLowestNoteMargin = mode == SongAnalysisMode.NOTES,
                ).also { extractor = it }
                activeExtractor.accept(samples)
            }
            val frames = extractor?.finish().orEmpty()
            onProgress(95)
            val events = when (mode) {
                SongAnalysisMode.CHORDS, SongAnalysisMode.POWER -> analyzeChords(frames, mode, durationMillis, cancelled)
                SongAnalysisMode.NOTES -> analyzeNotes(frames, noteRange, durationMillis, cancelled)
            }
            session.check()
            onProgress(100)
            SongAnalysisResult(durationMillis, events, sourceFile).also { completed = true }
        } finally {
            if (!completed) sourceFile?.delete()
        }
    }

    fun analyzeTempo(
        uri: Uri,
        isCancelled: () -> Boolean = { false },
        onProgress: (Int) -> Unit = {},
        onDisplayName: (String) -> Unit = {},
    ): TempoEstimate? = SongImportSession(isCancelled).use { session ->
        session.check()
        onDisplayName(audioDisplayName(applicationContext, uri, session))
        val cancelled = { session.check(); false }
        var analyzer: StreamingTempoAnalyzer? = null
        decode(uri, session, onProgress) { sampleRate, channels, samples ->
            val activeAnalyzer = analyzer ?: StreamingTempoAnalyzer(
                sampleRate, isCancelled = cancelled, channelCount = channels,
            ).also { analyzer = it }
            activeAnalyzer.accept(samples)
        }
        val result = analyzer?.finish()
        session.check()
        onProgress(100)
        result
    }

    private fun decode(
        uri: Uri,
        session: SongImportSession,
        onProgress: (Int) -> Unit,
        retainedFile: File? = null,
        retainSource: (File) -> Boolean = { false },
        onSamples: (Int, Int, FloatArray) -> Unit,
    ): Long {
        session.check()
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var source: File? = null
        var sourceRetained = false
        try {
            val inputFile = retainedFile ?: File.createTempFile("song-import-", ".audio", applicationContext.cacheDir).also {
                source = it
                stageSource(uri, session, it)
            }
            session.budget.sourceSize(inputFile.length())
            session.check()
            extractor.setDataSource(inputFile.absolutePath)
            session.check()
            val trackIndex = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw SongDecodeException(SongDecodeError.NO_AUDIO_TRACK)
            val inputFormat = extractor.getTrackFormat(trackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)
                ?: throw SongDecodeException(SongDecodeError.NO_AUDIO_TRACK)
            val durationMicros = inputFormat.longOrDefault(MediaFormat.KEY_DURATION, -1L)
            if (durationMicros > MAX_DURATION_MICROS) throw SongDecodeException(SongDecodeError.TOO_LONG)
            val decodedClock = DecodedAudioClock()
            val inputRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val inputChannels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            DecodedAudioClock().accept(inputRate, 0, inputChannels)
            if (durationMicros > 0 && durationMicros / 1_000_000.0 * inputRate * inputChannels >
                SongImportBudget.MAX_CHANNEL_SAMPLES
            ) throw SongDecodeException(SongDecodeError.TOO_LONG)

            extractor.selectTrack(trackIndex)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()
            session.budget.beginDecoding()

            val bufferInfo = MediaCodec.BufferInfo()
            var inputEnded = false
            var inputTimeOriginUs: Long? = null
            var outputEnded = false
            var outputFormat = inputFormat
            var lastProgress = -1
            // Both analyzers consume the samples synchronously. Each import owns its buffer.
            var samples = FloatArray(0)
            val checkActive = session::check

            while (!outputEnded) {
                session.check()
                var producedOutput = false
                if (!inputEnded) {
                    val inputIndex = codec.dequeueInputBuffer(CODEC_TIMEOUT_MICROS)
                    if (inputIndex >= 0) {
                        val inputBuffer = requireNotNull(codec.getInputBuffer(inputIndex))
                        val size = extractor.readSampleData(inputBuffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEnded = true
                        } else {
                            val sourceTimeUs = extractor.sampleTime
                            // Some extractors report negative timestamps for AAC priming packets.
                            val originUs = inputTimeOriginUs ?: minOf(sourceTimeUs, 0L).also { inputTimeOriginUs = it }
                            val timestampUs = Math.subtractExact(sourceTimeUs, originUs)
                            session.budget.packet(size, timestampUs)
                            codec.queueInputBuffer(inputIndex, 0, size, timestampUs, extractor.sampleFlags)
                            extractor.advance()
                        }
                    }
                }

                when (val outputIndex = codec.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_MICROS)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> outputFormat = codec.outputFormat
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (outputIndex >= 0) {
                        if (bufferInfo.size > 0) {
                            if (bufferInfo.size > SongImportBudget.MAX_PCM_BYTES) {
                                throw SongDecodeException(SongDecodeError.DECODE_FAILED)
                            }
                            val outputBuffer = requireNotNull(codec.getOutputBuffer(outputIndex))
                            outputBuffer.position(bufferInfo.offset)
                            outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                            val pcm = outputBuffer.slice().order(ByteOrder.nativeOrder())
                            val sampleRate = outputFormat.intOrDefault(
                                MediaFormat.KEY_SAMPLE_RATE,
                                inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                            )
                            val channels = outputFormat.intOrDefault(
                                MediaFormat.KEY_CHANNEL_COUNT,
                                inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                            )
                            val encoding = outputFormat.intOrDefault(
                                MediaFormat.KEY_PCM_ENCODING,
                                AudioFormat.ENCODING_PCM_16BIT,
                            )
                            decodedClock.accept(sampleRate, 0, channels)
                            samples = decodePcmSamples(pcm, channels, encoding, samples, checkActive)
                            var gap = decodedClock.gapBefore(bufferInfo.presentationTimeUs)
                            if (gap > 0) {
                                decodedClock.accept(sampleRate, gap, channels)
                                val chunkFrames = minOf(gap, 4_096)
                                val silence = FloatArray(chunkFrames * channels)
                                while (gap > 0) {
                                    session.check()
                                    val count = minOf(gap, chunkFrames)
                                    onSamples(sampleRate, channels, if (count == chunkFrames) silence else silence.copyOf(count * channels))
                                    gap -= count
                                }
                            }
                            decodedClock.accept(sampleRate, samples.size / channels, channels)
                            onSamples(sampleRate, channels, samples)
                            session.check()
                            producedOutput = true
                            if (durationMicros > 0L) {
                                val progress = decodedClock.progress(durationMicros)
                                if (progress > lastProgress) {
                                    lastProgress = progress
                                    onProgress(progress)
                                }
                            }
                        }
                        outputEnded = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        codec.releaseOutputBuffer(outputIndex, false)
                    }
                }
                session.budget.decoding(producedOutput)
            }
            session.check()
            onProgress(90)
            sourceRetained = source?.let(retainSource) ?: false
            return decodedClock.durationMillis
        } catch (error: CancellationException) {
            throw error
        } catch (error: SongDecodeException) {
            throw error
        } catch (error: Exception) {
            session.check()
            throw SongDecodeException(SongDecodeError.DECODE_FAILED, error)
        } finally {
            codec?.let { activeCodec ->
                runCatching { activeCodec.stop() }
                runCatching { activeCodec.release() }
            }
            runCatching { extractor.release() }
            if (!sourceRetained) source?.delete()
        }
    }

    private fun stageSource(uri: Uri, session: SongImportSession, staged: File) {
        val descriptor = applicationContext.contentResolver.openAssetFileDescriptor(uri, "r", session.signal)
            ?: throw SongDecodeException(SongDecodeError.DECODE_FAILED)
        descriptor.use {
            session.attach(descriptor)
            session.budget.sourceSize(descriptor.declaredLength)
            val fd = descriptor.fileDescriptor
            val poll = StructPollfd().apply { this.fd = fd; events = OsConstants.POLLIN.toShort() }
            val polls = arrayOf(poll)
            descriptor.createInputStream().use { input ->
                staged.outputStream().use { output ->
                    val buffer = ByteArray(65_536)
                    var total = 0L
                    while (true) {
                        session.check()
                        if (descriptor.declaredLength >= 0 && total >= descriptor.declaredLength) break
                        val ready = Os.poll(polls, 100)
                        session.check()
                        if (ready == 0) continue
                        if (poll.revents.toInt() and (OsConstants.POLLERR or OsConstants.POLLNVAL) != 0) {
                            throw SongDecodeException(SongDecodeError.DECODE_FAILED)
                        }
                        val count = try {
                            input.read(buffer)
                        } catch (error: IOException) {
                            if ((error.cause as? ErrnoException)?.errno == OsConstants.EAGAIN) 0 else throw error
                        }
                        session.check()
                        if (count < 0) {
                            if (descriptor.declaredLength >= 0 && total < descriptor.declaredLength) {
                                throw SongDecodeException(SongDecodeError.DECODE_FAILED)
                            }
                            break
                        }
                        if (count == 0) continue
                        total += count
                        session.budget.sourceSize(total)
                        output.write(buffer, 0, count)
                    }
                }
            }
        }
    }

    private companion object {
        val cacheLock = Any()
        var cachePrepared = false
    }
}

internal class DecodedAudioClock {
    private var sampleRate = 0
    private var channelCount = 0
    private var sampleCount = 0L
    private var startTimeUs: Long? = null

    val durationMillis: Long
        get() = if (sampleRate == 0) 0L else sampleCount * MILLIS_PER_SECOND / sampleRate

    fun progress(durationMicros: Long): Int =
        if (durationMicros > 0L) (durationMillis * 90_000L / durationMicros).coerceIn(0L, 89L).toInt() else 0

    fun gapBefore(presentationTimeUs: Long): Int {
        val origin = startTimeUs ?: presentationTimeUs.also { startTimeUs = it }
        if (presentationTimeUs <= origin) return 0
        val elapsedUs = presentationTimeUs - origin
        if (elapsedUs !in 0L..MAX_DURATION_MICROS) throw SongDecodeException(SongDecodeError.TOO_LONG)
        val currentFrame = (elapsedUs * sampleRate + 500_000L) / 1_000_000L
        val gapFrames = currentFrame - sampleCount
        // Ignore small timestamp jitter in otherwise contiguous audio.
        return if (gapFrames > sampleRate / 500) gapFrames.toInt() else 0
    }

    fun accept(rate: Int, count: Int, channels: Int) {
        if (rate !in 8_000..192_000 || channels !in 1..8 || count < 0 ||
            (sampleRate != 0 && rate != sampleRate) || (channelCount != 0 && channels != channelCount)
        ) {
            throw SongDecodeException(SongDecodeError.UNSUPPORTED_PCM)
        }
        if (sampleCount + count > rate * MAX_DURATION_SECONDS ||
            (sampleCount + count) * channels > SongImportBudget.MAX_CHANNEL_SAMPLES
        ) {
            throw SongDecodeException(SongDecodeError.TOO_LONG)
        }
        sampleRate = rate
        channelCount = channels
        sampleCount += count
    }
}

private fun audioDisplayName(context: Context, uri: Uri, session: SongImportSession): String {
    var cursor: Cursor? = null
    return try {
        cursor = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null, session.signal)
        if (cursor?.moveToFirst() == true) cursor.getString(0).orEmpty() else uri.lastPathSegment.orEmpty()
    } catch (_: RuntimeException) {
        uri.lastPathSegment.orEmpty()
    } finally {
        cursor?.close()
    }.take(256).ifBlank { "Audio" }.also { session.check() }
}

internal fun decodePcmSamples(
    buffer: ByteBuffer,
    channelCount: Int,
    encoding: Int,
    reuse: FloatArray? = null,
    checkActive: () -> Unit = {},
): FloatArray {
    checkActive()
    if (channelCount !in 1..8) throw SongDecodeException(SongDecodeError.UNSUPPORTED_PCM)
    if (buffer.remaining() > SongImportBudget.MAX_PCM_BYTES) throw SongDecodeException(SongDecodeError.DECODE_FAILED)
    val sampleBytes = when (encoding) {
        AudioFormat.ENCODING_PCM_16BIT -> Short.SIZE_BYTES
        AudioFormat.ENCODING_PCM_FLOAT -> Float.SIZE_BYTES
        else -> throw SongDecodeException(SongDecodeError.UNSUPPORTED_PCM)
    }
    require(buffer.remaining() % (sampleBytes * channelCount) == 0) {
        "PCM buffer must contain complete frames"
    }
    val input = buffer.slice().order(ByteOrder.nativeOrder())
    val size = input.remaining() / sampleBytes
    val samples = reuse?.takeIf { it.size == size } ?: FloatArray(size)
    for (index in samples.indices) {
        if (index > 0 && index % 4_096 == 0) checkActive()
        samples[index] = if (encoding == AudioFormat.ENCODING_PCM_16BIT) {
            input.short / 32_768f
        } else {
            val sample = input.float
            require(sample.isFinite()) { "PCM float samples must be finite" }
            sample.coerceIn(-1f, 1f)
        }
    }
    return samples
}

private fun MediaFormat.intOrDefault(key: String, default: Int): Int = if (containsKey(key)) getInteger(key) else default

private fun MediaFormat.longOrDefault(key: String, default: Long): Long = if (containsKey(key)) getLong(key) else default

private const val CODEC_TIMEOUT_MICROS = 10_000L
private const val MAX_DURATION_SECONDS = 30L * 60L
private const val MAX_DURATION_MICROS = MAX_DURATION_SECONDS * 1_000_000L
private const val MILLIS_PER_SECOND = 1_000L
