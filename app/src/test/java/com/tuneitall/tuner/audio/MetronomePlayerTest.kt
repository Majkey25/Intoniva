package com.tuneitall.tuner.audio

import com.tuneitall.tuner.metronome.Bpm
import com.tuneitall.tuner.metronome.MetronomeSettings
import com.tuneitall.tuner.metronome.PulseKind
import com.tuneitall.tuner.metronome.applyStopFade
import com.tuneitall.tuner.metronome.createClickBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MetronomePlayerTest {
    @Test
    fun `click mixing saturates PCM16 and clips to the target buffer`() {
        val saturated = shortArrayOf(32_000, -32_000, 100)
        mixClick(saturated, shortArrayOf(10_000, -10_000, -500), targetOffset = 0, volume = 100)
        assertContentEquals(shortArrayOf(Short.MAX_VALUE, Short.MIN_VALUE, -400), saturated)

        val clipped = ShortArray(2)
        mixClick(clipped, shortArrayOf(100, 200, 300), targetOffset = -1, volume = 50)
        assertContentEquals(shortArrayOf(100, 150), clipped)
    }

    @Test
    fun `stream stop fades immediately for ten milliseconds then stays silent`() {
        val buffer = ShortArray(1_024) { 12_000 }

        applyStreamStopFade(buffer, fadeFrames = 480)

        assertEquals(12_000, buffer.first().toInt())
        assertEquals(0, buffer[479].toInt())
        assertTrue(buffer.copyOfRange(480, buffer.size).all { it == 0.toShort() })
    }

    @Test
    fun `repeated start keeps one output session and releases it once`() {
        val output = FakeOutput(writeDelayMillis = 1L)
        val creations = AtomicInteger()
        val player = testPlayer(output, onCreate = { creations.incrementAndGet() })

        player.start(MetronomeSettings())
        player.start(MetronomeSettings(bpm = Bpm(137)))
        assertEquals(MetronomeStopResult.STOPPED, player.stop())

        assertEquals(1, creations.get())
        assertEquals(1, output.playCount.get())
        assertEquals(1, output.stopCount.get())
        assertEquals(1, output.releaseCount.get())
    }

    @Test
    fun `captured stop completion never stops a later playback session`() {
        val outputs = listOf(FakeOutput(writeDelayMillis = 1L), FakeOutput(writeDelayMillis = 1L))
        val creations = AtomicInteger()
        val player = MetronomePlayer(
            outputFactory = { outputs[creations.getAndIncrement()] },
            setAudioThreadPriority = {},
        )

        try {
            player.start(MetronomeSettings())
            val finishOldStop = player.captureStop()
            assertTrue(waitUntil { !player.running })
            player.start(MetronomeSettings())

            assertEquals(MetronomeStopResult.STOPPED, finishOldStop())
            assertTrue(player.running)
            assertEquals(0, outputs[1].stopCount.get())
            assertEquals(0, outputs[1].releaseCount.get())
        } finally {
            player.stop()
        }
    }

    @Test
    fun `stop controls do not wait for native play and retain output ownership`() {
        val output = FakeOutput(blockPlay = true, blockPlaybackRead = true)
        val player = testPlayer(output, startupTimeoutMillis = 5_000L)
        val startFailure = AtomicReference<Throwable?>()
        val finishStop = AtomicReference<() -> MetronomeStopResult>()
        val stopStatus = AtomicReference<MetronomePlayerStatus>()
        val phase = AtomicReference<Double>()
        val stopCaptured = CountDownLatch(1)
        val starter = Thread {
            try {
                player.start(MetronomeSettings())
            } catch (error: Throwable) {
                startFailure.set(error)
            }
        }
        val stopper = Thread {
            phase.set(player.phase())
            player.requestStop()
            finishStop.set(player.captureStop())
            stopStatus.set(player.status)
            stopCaptured.countDown()
        }

        try {
            starter.start()
            assertTrue(output.playEntered.await(1, TimeUnit.SECONDS))
            stopper.start()
            assertTrue(stopCaptured.await(1, TimeUnit.SECONDS), "Stop controls waited for native play")
            assertEquals(0.0, phase.get())
            assertEquals(1L, output.playbackReadEntered.count)
            assertTrue(requireNotNull(stopStatus.get()).running)
            assertTrue(requireNotNull(stopStatus.get()).stopping)
            assertEquals(0, output.releaseCount.get())
            assertFailsWith<IllegalStateException> { player.start(MetronomeSettings()) }

            output.allowPlaybackRead.countDown()
            output.allowPlay.countDown()
            starter.join(1_000L)
            assertFalse(starter.isAlive)
            assertEquals(null, startFailure.get())
            assertEquals(MetronomeStopResult.STOPPED, requireNotNull(finishStop.get())())
            assertEquals(1, output.playCount.get())
            assertEquals(1, output.stopCount.get())
            assertEquals(1, output.releaseCount.get())
        } finally {
            output.allowPlaybackRead.countDown()
            output.allowPlay.countDown()
            starter.join(1_000L)
            stopper.join(1_000L)
            player.stop()
        }
    }

    @Test
    fun `startup timeout retains live stopping worker and rejects restart`() {
        val priorityEntered = CountDownLatch(1)
        val allowPriority = CountDownLatch(1)
        val output = FakeOutput()
        val player = testPlayer(
            output,
            startupTimeoutMillis = 20L,
            stopTimeoutMillis = 200L,
            fadeDrainTimeoutMillis = 10L,
            setPriority = {
                priorityEntered.countDown()
                allowPriority.await()
            },
        )

        val startedAt = System.nanoTime()
        assertFailsWith<IllegalStateException> { player.start(MetronomeSettings()) }
        val elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000L
        assertTrue(elapsedMillis < 100L, "elapsedMillis=$elapsedMillis")
        assertTrue(priorityEntered.await(1, TimeUnit.SECONDS))
        assertTrue(player.status.running)
        assertTrue(player.status.stopping)
        assertFailsWith<IllegalStateException> { player.start(MetronomeSettings()) }

        allowPriority.countDown()
        assertTrue(waitUntil { !player.status.running })
        assertNotNull(player.status.failure)
        assertEquals(MetronomeStopResult.FAILED, player.stop())
        assertEquals(0, output.playCount.get())
        assertEquals(0, output.stopCount.get())
        assertEquals(0, output.releaseCount.get())
    }

    @Test
    fun `concurrent stop is not blocked by startup wait`() {
        val priorityEntered = CountDownLatch(1)
        val allowPriority = CountDownLatch(1)
        val player = testPlayer(
            FakeOutput(),
            startupTimeoutMillis = 500L,
            stopTimeoutMillis = 20L,
            fadeDrainTimeoutMillis = 10L,
            setPriority = {
                priorityEntered.countDown()
                allowPriority.await()
            },
        )
        val startFailure = AtomicReference<Throwable?>()
        val starter = Thread {
            try {
                player.start(MetronomeSettings())
            } catch (error: Throwable) {
                startFailure.set(error)
            }
        }
        starter.start()
        assertTrue(priorityEntered.await(1, TimeUnit.SECONDS))

        val startedAt = System.nanoTime()
        assertEquals(MetronomeStopResult.STOPPING, player.stop())
        val elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000L
        assertTrue(elapsedMillis < 150L, "elapsedMillis=$elapsedMillis")

        allowPriority.countDown()
        starter.join(1_000L)
        assertFalse(starter.isAlive)
        assertEquals(MetronomeStopResult.STOPPED, player.stop())
    }

    @Test
    fun `stop winning pre create claim prevents output creation`() {
        val atPreCreate = CountDownLatch(1)
        val allowCreate = CountDownLatch(1)
        val output = FakeOutput()
        val creations = AtomicInteger()
        val player = testPlayer(
            output,
            startupTimeoutMillis = 500L,
            stopTimeoutMillis = 20L,
            fadeDrainTimeoutMillis = 10L,
            onCreate = { creations.incrementAndGet() },
            beforeCreate = {
                atPreCreate.countDown()
                allowCreate.await()
            },
        )
        val startFailure = AtomicReference<Throwable?>()
        val starter = Thread {
            try {
                player.start(MetronomeSettings())
            } catch (error: Throwable) {
                startFailure.set(error)
            }
        }
        starter.start()
        assertTrue(atPreCreate.await(1, TimeUnit.SECONDS))

        assertEquals(MetronomeStopResult.STOPPING, player.stop())
        allowCreate.countDown()
        starter.join(1_000L)

        assertFalse(starter.isAlive)
        assertNotNull(startFailure.get())
        assertEquals(0, creations.get())
        assertEquals(0, output.playCount.get())
        assertEquals(0, output.releaseCount.get())
    }

    @Test
    fun `cancellation winning pre session claim prevents worker reservation`() {
        val atSessionClaim = CountDownLatch(1)
        val allowSessionClaim = CountDownLatch(1)
        val cancelled = AtomicBoolean()
        val output = FakeOutput()
        val creations = AtomicInteger()
        val player = testPlayer(
            output,
            onCreate = { creations.incrementAndGet() },
            beforeSessionClaim = {
                atSessionClaim.countDown()
                allowSessionClaim.await()
            },
        )
        val startFailure = AtomicReference<Throwable?>()
        val starter = Thread {
            try {
                player.start(MetronomeSettings()) { cancelled.get() }
            } catch (error: Throwable) {
                startFailure.set(error)
            }
        }

        starter.start()
        assertTrue(atSessionClaim.await(1, TimeUnit.SECONDS))
        cancelled.set(true)
        allowSessionClaim.countDown()
        starter.join(1_000L)

        assertFalse(starter.isAlive)
        assertNotNull(startFailure.get())
        assertFalse(player.status.running)
        assertEquals(0, creations.get())
        assertEquals(0, output.playCount.get())
    }

    @Test
    fun `stop winning pre play guard prevents native play`() {
        val atPrePlay = CountDownLatch(1)
        val allowPlay = CountDownLatch(1)
        val output = FakeOutput()
        val creations = AtomicInteger()
        val player = testPlayer(
            output,
            startupTimeoutMillis = 500L,
            stopTimeoutMillis = 20L,
            fadeDrainTimeoutMillis = 10L,
            onCreate = { creations.incrementAndGet() },
            beforePlay = {
                atPrePlay.countDown()
                allowPlay.await()
            },
        )
        val startFailure = AtomicReference<Throwable?>()
        val starter = Thread {
            try {
                player.start(MetronomeSettings())
            } catch (error: Throwable) {
                startFailure.set(error)
            }
        }
        starter.start()
        assertTrue(atPrePlay.await(1, TimeUnit.SECONDS))

        assertEquals(MetronomeStopResult.STOPPING, player.stop())
        allowPlay.countDown()
        starter.join(1_000L)

        assertFalse(starter.isAlive)
        assertNotNull(startFailure.get())
        assertEquals(1, creations.get())
        assertEquals(0, output.playCount.get())
        assertEquals(1, output.releaseCount.get())
    }

    @Test
    fun `stop timeout retains ownership until blocked write exits`() {
        val output = FakeOutput(blockWriteCall = 2)
        val player = testPlayer(output, stopTimeoutMillis = 20L, fadeDrainTimeoutMillis = 10L)
        player.start(MetronomeSettings())
        assertTrue(output.writeBlocked.await(1, TimeUnit.SECONDS))

        assertEquals(MetronomeStopResult.STOPPING, player.stop())
        assertTrue(player.status.running)
        assertTrue(player.status.stopping)
        assertFailsWith<IllegalStateException> { player.start(MetronomeSettings()) }

        output.allowWrite.countDown()
        assertTrue(output.released.await(1, TimeUnit.SECONDS))
        assertEquals(MetronomeStopResult.STOPPED, player.stop())
        assertEquals(1, output.releaseCount.get())
    }

    @Test
    fun `request stop returns immediately and worker retains ownership until exit`() {
        val output = FakeOutput(blockWriteCall = 2)
        val player = testPlayer(output, stopTimeoutMillis = 500L, fadeDrainTimeoutMillis = 10L)
        player.start(MetronomeSettings())
        assertTrue(output.writeBlocked.await(1, TimeUnit.SECONDS))

        val startedAt = System.nanoTime()
        player.requestStop()
        val elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000L

        assertTrue(elapsedMillis < 150L, "elapsedMillis=$elapsedMillis")
        assertTrue(player.status.running)
        assertTrue(player.status.stopping)
        assertEquals(0, output.releaseCount.get())

        output.allowWrite.countDown()
        assertTrue(output.released.await(1, TimeUnit.SECONDS))
        assertTrue(waitUntil { !player.status.running })
        assertFalse(player.status.running)
        assertEquals(1, output.releaseCount.get())
    }

    @Test
    fun `stop before the streaming threshold does not wait for playback to begin`() {
        val output = FakeOutput(blockWriteCall = 2, startThresholdFrames = 4_096)

        stopDuringWrite(output, MetronomeSettings())

        assertEquals(2_048L, output.framesWritten.get())
        assertTrue(output.discarded)
        assertEquals(1, output.releaseCount.get())
    }

    @Test
    fun `stop during silence never starts a new beat or subdivision in the fade`() {
        // The next pulse is at frame 7200, just 32 frames into the final buffer.
        listOf(
            MetronomeSettings(bpm = Bpm(400)),
            MetronomeSettings(bpm = Bpm(200), subdivision = 2),
        ).forEach { settings ->
            val output = FakeOutput(blockWriteCall = 7)

            stopDuringWrite(output, settings)

            assertEquals(8_192L, output.framesWritten.get())
            assertEquals(0, output.lastWrite.maxOf { abs(it.toInt()) }, settings.toString())
        }
    }

    @Test
    fun `stop after a partial write never queues the next beat`() {
        // The eighth write ends exactly where the second beat would start.
        val output = FakeOutput(blockWriteCall = 8, blockedWriteLimit = 32)

        stopDuringWrite(output, MetronomeSettings(bpm = Bpm(400)))

        assertEquals(7_200L + 1_024, output.framesWritten.get())
        assertEquals(0, output.lastWrite.maxOf { abs(it.toInt()) })
    }

    @Test
    fun `stop after rendering an unwritten beat fades only the previous subdivision`() {
        val settings = MetronomeSettings(bpm = Bpm(400), subdivision = 4, volume = 100)
        val stream = MetronomeStream(settings)
        val buffer = ShortArray(1_024)
        repeat(7) { stream.render(buffer) }
        val startFrame = stream.render(buffer)

        stream.renderStopFade(buffer, startFrame)

        // The subdivision at 5400 is still ringing when the next beat at 7200 is cancelled.
        val previous = createClickBuffer(settings.sound, PulseKind.SUBDIVISION, 48_000)
        val offset = startFrame.toInt() - 5_400
        val tail = previous.copyOfRange(offset, offset + 480)
        applyStopFade(tail, tail.size)
        assertContentEquals(tail.copyOf(buffer.size), buffer)
    }

    @Test
    fun `final fade reaches playback head before stop and release`() {
        val output = FakeOutput(blockWriteCall = 2, holdPlaybackWriteCall = 3, startThresholdFrames = 2_048)
        val player = testPlayer(
            output,
            startupTimeoutMillis = 1_000L,
            stopTimeoutMillis = 2_000L,
            fadeDrainTimeoutMillis = 1_500L,
        )
        player.start(MetronomeSettings())
        assertTrue(output.writeBlocked.await(1, TimeUnit.SECONDS))
        val result = AtomicReference<MetronomeStopResult>()
        val stopper = Thread { result.set(player.stop()) }

        stopper.start()
        assertTrue(waitUntil { player.status.stopping })
        output.allowWrite.countDown()
        assertTrue(output.fadeWritten.await(1, TimeUnit.SECONDS))
        assertEquals(0, output.stopCount.get())
        assertEquals(0, output.releaseCount.get())
        assertTrue(output.heldWriteWasFade)
        assertTrue(stopper.isAlive)

        output.renderFade()
        stopper.join(1_000L)
        assertFalse(stopper.isAlive)
        assertEquals(MetronomeStopResult.STOPPED, result.get(), player.status.failure)
        assertEquals(1, output.stopCount.get())
        assertEquals(1, output.releaseCount.get())
    }

    @Test
    fun `fade drain timeout is reported after one release`() {
        val output = FakeOutput(blockWriteCall = 2, holdPlaybackWriteCall = 3)
        val player = testPlayer(output, stopTimeoutMillis = 100L, fadeDrainTimeoutMillis = 20L)
        player.start(MetronomeSettings())
        assertTrue(output.writeBlocked.await(1, TimeUnit.SECONDS))
        val result = AtomicReference<MetronomeStopResult>()
        val stopper = Thread { result.set(player.stop()) }

        stopper.start()
        assertTrue(waitUntil { player.status.stopping })
        output.allowWrite.countDown()
        stopper.join(1_000L)

        assertEquals(MetronomeStopResult.FAILED, result.get())
        assertTrue(player.status.failure?.contains("fade") == true)
        assertEquals(1, output.stopCount.get())
        assertEquals(1, output.releaseCount.get())
    }

    @Test
    fun `worker failure is reported and releases output once`() {
        val output = FakeOutput(blockWriteCall = 2, failWriteCall = 2)
        val player = testPlayer(output)
        player.start(MetronomeSettings())

        assertTrue(output.writeBlocked.await(1, TimeUnit.SECONDS))
        output.allowWrite.countDown()
        assertTrue(output.released.await(1, TimeUnit.SECONDS))
        assertNotNull(player.status.failure)
        assertEquals(MetronomeStopResult.FAILED, player.stop())
        assertEquals(1, output.releaseCount.get())
    }

    @Test
    fun `phase position read does not block rendering and tolerates output release`() {
        val output = FakeOutput(blockWriteCall = 2, failWriteCall = 3, blockPlaybackRead = true)
        val player = testPlayer(output)
        val phase = AtomicReference<Double?>()
        val phaseFailure = AtomicReference<Throwable?>()
        val reader = Thread {
            try {
                phase.set(player.phase())
            } catch (error: Throwable) {
                phaseFailure.set(error)
            }
        }

        try {
            player.start(MetronomeSettings())
            assertTrue(output.writeBlocked.await(1, TimeUnit.SECONDS))
            reader.start()
            assertTrue(output.playbackReadEntered.await(1, TimeUnit.SECONDS))

            output.allowWrite.countDown()
            assertTrue(output.released.await(1, TimeUnit.SECONDS))
            output.allowPlaybackRead.countDown()
            reader.join(1_000L)

            assertFalse(reader.isAlive)
            assertEquals(null, phaseFailure.get())
            assertEquals(0.0, phase.get())
            assertEquals(MetronomeStopResult.FAILED, player.stop())
            assertEquals(1, output.releaseCount.get())
        } finally {
            output.allowWrite.countDown()
            output.allowPlaybackRead.countDown()
            reader.join(1_000L)
            player.stop()
        }
    }

    @Test
    fun `phase position read does not block stop controls`() {
        val output = FakeOutput(blockWriteCall = 2, blockPlaybackRead = true)
        val player = testPlayer(output)
        val finishStop = AtomicReference<() -> MetronomeStopResult>()
        val stopCaptured = CountDownLatch(1)
        val reader = Thread { player.phase() }
        val stopper = Thread {
            player.requestStop()
            finishStop.set(player.captureStop())
            stopCaptured.countDown()
        }

        try {
            player.start(MetronomeSettings())
            assertTrue(output.writeBlocked.await(1, TimeUnit.SECONDS))
            reader.start()
            assertTrue(output.playbackReadEntered.await(1, TimeUnit.SECONDS))

            stopper.start()
            assertTrue(stopCaptured.await(1, TimeUnit.SECONDS), "Stop controls waited for playback position")
            assertTrue(player.status.stopping)
            assertEquals(0, output.releaseCount.get())

            output.allowPlaybackRead.countDown()
            output.allowWrite.countDown()
            reader.join(1_000L)
            stopper.join(1_000L)
            assertFalse(reader.isAlive)
            assertFalse(stopper.isAlive)
            assertEquals(MetronomeStopResult.STOPPED, requireNotNull(finishStop.get())())
            assertEquals(1, output.releaseCount.get())
        } finally {
            output.allowPlaybackRead.countDown()
            output.allowWrite.countDown()
            reader.join(1_000L)
            stopper.join(1_000L)
            player.stop()
        }
    }

    @Test
    fun `stream update starts at next main beat`() {
        val stream = MetronomeStream(MetronomeSettings(bpm = Bpm(120), subdivision = 1))
        val rendered = ShortArray(40_960)
        val buffer = ShortArray(1_024)

        stream.render(buffer).also { buffer.copyInto(rendered, it.toInt()) }
        stream.update(MetronomeSettings(bpm = Bpm(120), subdivision = 2))
        repeat(39) {
            stream.render(buffer).also { start -> buffer.copyInto(rendered, start.toInt()) }
        }

        assertTrue(rendered.copyOfRange(12_000, 12_500).all { it == 0.toShort() })
        assertTrue(rendered.copyOfRange(24_000, 24_500).any { it != 0.toShort() })
        assertTrue(rendered.copyOfRange(36_000, 36_500).any { it != 0.toShort() })
    }

    @Test
    fun `stream phase reaches alternating endpoints on audible main beats`() {
        val stream = MetronomeStream(MetronomeSettings(bpm = Bpm(400)))
        val buffer = ShortArray(1_024)

        repeat(8) { stream.render(buffer) }

        assertEquals(-1.0, stream.phaseAt(0), 0.0)
        assertEquals(1.0, stream.phaseAt(7_200), 0.0)
    }

    @Test
    fun `playback frame counter unwraps once under concurrent reads`() {
        val counter = PlaybackFrameCounter()
        assertEquals(0xffff_fffeL, counter.update(-2))
        val ready = CountDownLatch(2)
        val go = CountDownLatch(1)
        val first = Thread {
            ready.countDown()
            go.await()
            counter.update(1)
        }
        val second = Thread {
            ready.countDown()
            go.await()
            counter.update(2)
        }
        first.start()
        second.start()
        assertTrue(ready.await(1, TimeUnit.SECONDS))
        go.countDown()
        first.join()
        second.join()

        assertEquals(0x1_0000_0003L, counter.update(3))
    }

    private fun stopDuringWrite(output: FakeOutput, settings: MetronomeSettings) {
        val player = testPlayer(output)
        try {
            player.start(settings)
            assertTrue(output.writeBlocked.await(1, TimeUnit.SECONDS))
            player.requestStop()
        } finally {
            output.allowWrite.countDown()
            assertEquals(MetronomeStopResult.STOPPED, player.stop(), player.status.failure)
        }
    }

    private fun testPlayer(
        output: FakeOutput,
        startupTimeoutMillis: Long = 200L,
        stopTimeoutMillis: Long = 200L,
        fadeDrainTimeoutMillis: Long = 150L,
        setPriority: () -> Unit = {},
        onCreate: () -> Unit = {},
        beforeCreate: () -> Unit = {},
        beforePlay: () -> Unit = {},
        beforeSessionClaim: () -> Unit = {},
    ) = MetronomePlayer(
        outputFactory = {
            onCreate()
            output
        },
        setAudioThreadPriority = setPriority,
        startupTimeoutMillis = startupTimeoutMillis,
        stopTimeoutMillis = stopTimeoutMillis,
        fadeDrainTimeoutMillis = fadeDrainTimeoutMillis,
        beforeCreate = beforeCreate,
        beforePlay = beforePlay,
        beforeSessionClaim = beforeSessionClaim,
    )

    private fun waitUntil(predicate: () -> Boolean): Boolean {
        repeat(100) {
            if (predicate()) return true
            Thread.sleep(5L)
        }
        return predicate()
    }

    private class FakeOutput(
        private val blockWriteCall: Int? = null,
        private val failWriteCall: Int? = null,
        private val holdPlaybackWriteCall: Int? = null,
        private val writeDelayMillis: Long = 0L,
        private val blockPlaybackRead: Boolean = false,
        private val blockPlay: Boolean = false,
        override val startThresholdFrames: Int = 1,
        private val blockedWriteLimit: Int = Int.MAX_VALUE,
    ) : MetronomeOutput {
        private val framePosition = AtomicLong()
        val framesWritten = AtomicLong()
        var lastWrite = ShortArray(0)
            private set
        var discarded = false
            private set
        private val writeCount = AtomicInteger()
        private val fadeEndFrame = AtomicLong(-1L)
        val playCount = AtomicInteger()
        val stopCount = AtomicInteger()
        val releaseCount = AtomicInteger()
        val writeBlocked = CountDownLatch(1)
        val allowWrite = CountDownLatch(1)
        val fadeWritten = CountDownLatch(1)
        val released = CountDownLatch(1)
        val playbackReadEntered = CountDownLatch(1)
        val allowPlaybackRead = CountDownLatch(1)
        val playEntered = CountDownLatch(1)
        val allowPlay = CountDownLatch(1)
        @Volatile
        var heldWriteWasFade = false
            private set

        override val playbackHeadPosition: Int
            get() {
                if (blockPlaybackRead) {
                    playbackReadEntered.countDown()
                    allowPlaybackRead.await()
                    check(releaseCount.get() == 0) { "Metronome output was released" }
                }
                return if (framesWritten.get() < startThresholdFrames) 0 else framePosition.get().toInt()
            }

        override fun write(buffer: ShortArray, offset: Int, size: Int): Int {
            val call = writeCount.incrementAndGet()
            if (call == blockWriteCall) {
                writeBlocked.countDown()
                allowWrite.await()
            }
            if (call == failWriteCall) throw IllegalStateException("forced write failure")
            if (writeDelayMillis > 0L) Thread.sleep(writeDelayMillis)
            val accepted = if (call == blockWriteCall) minOf(size, blockedWriteLimit) else size
            val copy = buffer.copyOfRange(offset, offset + accepted)
            lastWrite = copy
            val startFrame = framesWritten.getAndAdd(accepted.toLong())
            if (call == holdPlaybackWriteCall) {
                heldWriteWasFade = accepted >= 480 &&
                    copy.any { it != 0.toShort() } &&
                    copy[479] == 0.toShort() &&
                    copy.copyOfRange(480, accepted).all { it == 0.toShort() }
                fadeEndFrame.set(startFrame + 480L)
                fadeWritten.countDown()
            } else {
                framePosition.set(startFrame + accepted)
            }
            return accepted
        }

        override fun play() {
            playCount.incrementAndGet()
            if (blockPlay) {
                playEntered.countDown()
                allowPlay.await()
            }
        }

        override fun discardPending() {
            discarded = true
        }

        override fun stop() {
            stopCount.incrementAndGet()
        }

        override fun release() {
            releaseCount.incrementAndGet()
            released.countDown()
        }

        fun renderFade() {
            framePosition.set(fadeEndFrame.get())
        }
    }
}
