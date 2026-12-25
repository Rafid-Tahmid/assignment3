// Checks audio timing, output controls and what happens when the device fails.

// OpenAI Codex assisted with testing this project.

/*
 * COMP3011 Assignment 2.
 * Author: Rafid — a1933540
 */
package comp3011;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import org.bytedeco.javacv.FFmpegFrameGrabber;
import org.bytedeco.javacv.FFmpegFrameRecorder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class AudioOutputWorkerTest {
    @BeforeAll
    static void loadFFmpeg() throws Exception {
        // Finish native loading before worker timeouts can interrupt it.
        FFmpegFrameGrabber.tryLoad();
        FFmpegFrameRecorder.tryLoad();
    }

    @TempDir
    Path temporaryDirectory;

    @Test
    void waitsForMediaTimeWritesPartialPacketsAndDrainsBeforeFinishing() throws Exception {
        DecodedFramePipeline source = source();
        AtomicLong now = new AtomicLong();
        PlaybackClock clock = new PlaybackClock(now::get);
        clock.reset(-1_000_000, false);
        FakeOutput output = new FakeOutput();
        output.drained = false;
        AudioOutputWorker audio = new AudioOutputWorker(source, clock, 7, true, () -> output);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            source.start();
            Future<Void> task = executor.submit(audio);
            await(() -> audio.firstTimestampUs() != null, source);
            assertEquals(0L, audio.firstTimestampUs());
            assertEquals(0, output.bytes().length, "Future audio must wait for the clock");

            now.set(2_000_000_000L);
            await(() -> output.bytes().length == 3_072 * 4 && source.isFinished(), source);
            assertFalse(task.isDone(), "Device still has queued audio");
            output.drained = true;
            task.get(5, SECONDS);
            assertTrue(audio.isFinished());
            assertNull(audio.failure());
            assertEquals(1, output.closes);

            ByteBuffer bytes = ByteBuffer.wrap(output.bytes()).order(ByteOrder.LITTLE_ENDIAN);
            for (int sample = 0; sample < 3_072; sample++) {
                assertEquals((short) (sample % 2_000 - 1_000), bytes.getShort());
                assertEquals((short) (1_000 - sample % 2_000), bytes.getShort());
            }
        } finally {
            stop(audio, executor, source);
        }
    }

    @Test
    void appliesPauseResumeAndMuteOnTheDeviceOwnerThread() throws Exception {
        DecodedFramePipeline source = source();
        AtomicLong now = new AtomicLong();
        PlaybackClock clock = new PlaybackClock(now::get);
        clock.reset(0, false);
        FakeOutput output = new FakeOutput();
        output.blockFirstWrite = true;
        AudioOutputWorker audio = new AudioOutputWorker(source, clock, 7, true, () -> output);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            source.start();
            Future<Void> task = executor.submit(audio);
            assertTrue(output.writeEntered.await(5, SECONDS));
            // Controls must return while a device write is still in progress.
            audio.pause();
            now.addAndGet(100_000_000);
            assertEquals(0, clock.positionUs());
            output.releaseWrite.countDown();
            assertTrue(output.pauseApplied.await(5, SECONDS));
            assertEquals(8, output.bytes().length);

            audio.setEnabled(false);
            await(() -> output.flushes >= 1, null);
            assertEquals(8, output.bytes().length, "Muted output must not add PCM");
            audio.resume();
            assertTrue(output.resumeApplied.await(5, SECONDS));
            now.addAndGet(20_000_000);
            assertEquals(20_000, clock.positionUs());
            audio.setEnabled(true);
            await(() -> output.flushes >= 2, null);
            audio.requestStop();
            task.get(5, SECONDS);
            assertNull(audio.failure());
            assertFalse(audio.isFinished(), "Requested stop is not natural completion");
        } finally {
            output.releaseWrite.countDown();
            stop(audio, executor, source);
        }
    }

    private enum DropReason { MUTED, OLD_GENERATION }

    @Test
    void unmutingDoesNotReplayOldQueuedAudioAfterAnInflightWrite() throws Exception {
        DecodedFramePipeline source = source();
        AtomicLong now = new AtomicLong();
        PlaybackClock clock = new PlaybackClock(now::get);
        clock.reset(0, false);
        FakeOutput output = new FakeOutput();
        output.blockFirstWrite = true;
        AudioOutputWorker audio = new AudioOutputWorker(source, clock, 7, true, () -> output);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            source.start();
            Future<Void> task = executor.submit(audio);
            assertTrue(output.writeEntered.await(5, SECONDS));
            audio.setEnabled(false);
            now.set(2_000_000_000L);
            audio.setEnabled(true);
            output.releaseWrite.countDown();
            await(source::isFinished, source);
            task.get(5, SECONDS);
            assertEquals(8, output.bytes().length, "Only the already-started write may finish");
            assertTrue(output.flushes >= 1);
            assertNull(audio.failure());
        } finally {
            output.releaseWrite.countDown();
            stop(audio, executor, source);
        }
    }

    @ParameterizedTest
    @EnumSource(DropReason.class)
    void discardsMutedOrStaleAudioWithoutBlockingVideo(DropReason reason) throws Exception {
        DecodedFramePipeline source = source();
        PlaybackClock clock = new PlaybackClock(() -> 0L);
        clock.reset(1_000_000, false);
        FakeOutput output = new FakeOutput();
        AudioOutputWorker audio = new AudioOutputWorker(source, clock,
                reason == DropReason.OLD_GENERATION ? 8 : 7,
                reason != DropReason.MUTED, () -> output);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            source.start();
            Future<Void> task = executor.submit(audio);
            await(source::isFinished, source);
            task.get(5, SECONDS);
            assertTrue(audio.isFinished());
            assertEquals(0, output.bytes().length);
            assertNull(audio.failure());
            if (reason == DropReason.OLD_GENERATION) {
                assertNull(audio.firstTimestampUs());
                assertEquals(0, output.opens);
            }
        } finally {
            stop(audio, executor, source);
        }
    }

    @Test
    void deviceFailureStopsTheDecoderAndProcessingWorkers() throws Exception {
        DecodedFramePipeline source = source();
        PlaybackClock clock = new PlaybackClock(() -> 0L);
        clock.reset(0, false);
        FakeOutput output = new FakeOutput();
        RuntimeException expected = new RuntimeException("Device unavailable");
        output.openFailure = expected;
        AudioOutputWorker audio = new AudioOutputWorker(source, clock, 7, true, () -> output);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            source.start();
            Future<Void> task = executor.submit(audio);
            ExecutionException error = assertThrows(ExecutionException.class, () -> task.get(5, SECONDS));
            assertSame(expected, error.getCause());
            assertSame(expected, audio.failure());
            assertTrue(source.awaitStopped(5, SECONDS), "Device failure must stop the source");
            assertFalse(audio.isFinished());
        } finally {
            stop(audio, executor, source);
        }
    }

    private DecodedFramePipeline source() throws Exception {
        Path file = temporaryDirectory.resolve("mixed.avi");
        try (var input = Objects.requireNonNull(getClass().getResourceAsStream("/mixed-audio.avi"))) {
            Files.copy(input, file);
        }
        return new DecodedFramePipeline(file.toFile(), List.of(), 7, 1, true);
    }

    private static void await(BooleanSupplier condition, DecodedFramePipeline source)
            throws InterruptedException {
        long deadline = System.nanoTime() + SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (source != null) {
                try (FramePacket packet = source.poll()) {
                    // Simulate the presentation consumer while audio runs separately.
                }
            }
            assertTrue(System.nanoTime() < deadline, "Timed out waiting for audio state");
            Thread.sleep(1);
        }
    }

    private static void stop(AudioOutputWorker audio, ExecutorService executor,
            DecodedFramePipeline source) throws InterruptedException {
        audio.requestStop();
        executor.shutdownNow();
        assertTrue(executor.awaitTermination(5, SECONDS), "Audio worker did not stop");
        assertTrue(source.awaitStopped(5, SECONDS), "Source workers did not stop");
    }

    private static class FakeOutput extends AudioPlayer {
        private final ByteArrayOutputStream history = new ByteArrayOutputStream();
        final CountDownLatch writeEntered = new CountDownLatch(1);
        final CountDownLatch releaseWrite = new CountDownLatch(1);
        final CountDownLatch pauseApplied = new CountDownLatch(1);
        final CountDownLatch resumeApplied = new CountDownLatch(1);
        volatile boolean drained = true;
        volatile int closes;
        volatile int opens;
        volatile int flushes;
        boolean blockFirstWrite;
        RuntimeException openFailure;
        private Thread owner;
        private boolean paused;

        private void checkOwner() {
            if (owner == null) {
                owner = Thread.currentThread();
            }
            assertSame(owner, Thread.currentThread(), "Sound device accessed by another thread");
        }

        @Override
        public void open(int rate, int channels) {
            checkOwner();
            assertEquals(48_000, rate);
            assertEquals(2, channels);
            if (openFailure != null) {
                throw openFailure;
            }
            opens++;
        }

        @Override
        public int write(byte[] samples, int offset, int length) {
            checkOwner();
            assertFalse(paused);
            assertEquals(0, offset % 4);
            assertEquals(0, length % 4);
            if (blockFirstWrite && writeEntered.getCount() > 0) {
                writeEntered.countDown();
                try {
                    if (!releaseWrite.await(5, SECONDS)) {
                        throw new IllegalStateException("Write gate was not released");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return 0;
                }
            }
            int written = Math.min(length, 8);
            synchronized (history) {
                history.write(samples, offset, written);
            }
            return written;
        }

        byte[] bytes() {
            synchronized (history) {
                return history.toByteArray();
            }
        }

        @Override
        public void pause() {
            checkOwner();
            paused = true;
            pauseApplied.countDown();
        }

        @Override
        public void resume() {
            checkOwner();
            paused = false;
            resumeApplied.countDown();
        }

        @Override
        public void flush() {
            checkOwner();
            drained = true;
            flushes++;
        }

        @Override
        public boolean isDrained() {
            checkOwner();
            return drained;
        }

        @Override
        public void close() {
            checkOwner();
            closes++;
        }
    }
}
