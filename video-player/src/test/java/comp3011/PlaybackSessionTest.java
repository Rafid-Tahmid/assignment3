// Checks mixed playback timing, pause and seek, and replacing a running session.

// OpenAI Codex assisted with testing this project.

/*
 * COMP3011 Assignment 2.
 * Author: Rafid — a1933540
 */
package comp3011;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.bytedeco.ffmpeg.global.avcodec.AV_CODEC_ID_RAWVIDEO;
import static org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_BGR24;
import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import javafx.scene.image.Image;
import org.bytedeco.javacv.FFmpegFrameGrabber;
import org.bytedeco.javacv.FFmpegFrameRecorder;
import org.bytedeco.javacv.Frame;
import org.bytedeco.javacv.JavaFXFrameConverter;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PlaybackSessionTest {
    @BeforeAll
    static void loadFFmpeg() throws Exception {
        // Finish native loading before worker timeouts can interrupt it.
        FFmpegFrameGrabber.tryLoad();
        FFmpegFrameRecorder.tryLoad();
    }

    @TempDir Path temporaryDirectory;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void onlyEnabledAudioStartsTheClockBeforeDelayedVideo(boolean enabled) throws Exception {
        AtomicLong now = new AtomicLong();
        PlaybackClock clock = new PlaybackClock(now::get);
        FakeOutput output = new FakeOutput();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger processed = new AtomicInteger();
        FrameProcessor delayed = new FrameProcessor() {
            @Override public void process(Frame frame, InfoFrame info) throws Exception {
                if (info.frameNumber() == 0) {
                    entered.countDown();
                    assertTrue(release.await(5, SECONDS), "First video frame was not released");
                }
                processed.incrementAndGet();
            }
        };
        PlaybackSession session = new PlaybackSession(mixedVideo().toFile(), List.of(delayed),
                7, 0, enabled, false, clock, () -> output);
        try {
            session.start();
            assertTrue(entered.await(5, SECONDS));
            // Observe readiness without making the production API expose its audio worker.
            var field = PlaybackSession.class.getDeclaredField("audio");
            field.setAccessible(true);
            AudioOutputWorker audio = (AudioOutputWorker) field.get(session);
            await(() -> audio.firstTimestampUs() != null);

            assertNoFrame(session);
            now.set(500_000_000);
            assertNoFrame(session);
            assertEquals(enabled ? 500_000 : 0, clock.positionUs(),
                    "Discarded audio must not advance video time before the first picture");

            release.countDown();
            assertFrame(receive(session), 0, 7, 10);
            assertEquals(enabled ? -500_000 : 0, session.displayedHeadroomUs());
            await(() -> processed.get() == 3);
            if (!enabled) {
                assertNoFrame(session);
                now.addAndGet(41_667_000);
            }
            assertFrame(receive(session), 1, 7, 20);
            if (!enabled) now.addAndGet(41_667_000);
            assertFrame(receive(session), 2, 7, 30);
            assertNull(session.failure());
        } finally {
            release.countDown();
            stop(session);
        }
    }

    @Test
    void pacesMixedOutputAndWaitsForFinalImageDurationAndDeviceDrain() throws Exception {
        AtomicLong now = new AtomicLong();
        FakeOutput output = new FakeOutput();
        output.drained = false;
        AtomicInteger processed = new AtomicInteger();
        FrameProcessor effect = new FrameProcessor() {
            @Override public void process(Frame frame, InfoFrame info) {
                processed.incrementAndGet();
            }
        };
        PlaybackSession session = session(mixedVideo(), List.of(effect), 7, 0, true, false, now, output);
        try {
            session.start();
            assertFrame(receive(session), 0, 7, 10);
            await(() -> {
                assertNoFrame(session);
                return processed.get() == 3;
            });
            now.set(41_665_000);
            assertNoFrame(session);
            now.set(41_667_000);
            assertFrame(receive(session), 1, 7, 20);
            now.set(83_333_000);
            assertFrame(receive(session), 2, 7, 30);
            await(() -> output.bytes().length == 3_072 * 4);
            assertFalse(session.isFinished(), "Device still holds queued audio");
            output.drained = true;
            now.set(100_000_000);
            assertFalse(session.isFinished(), "The final image must remain for its duration");
            now.set(125_000_000);
            await(session::isFinished);
            assertNull(session.failure());
            ByteBuffer pcm = ByteBuffer.wrap(output.bytes()).order(ByteOrder.LITTLE_ENDIAN);
            for (int sample = 0; sample < 3_072; sample++) {
                assertEquals((short) (sample % 2_000 - 1_000), pcm.getShort());
                assertEquals((short) (1_000 - sample % 2_000), pcm.getShort());
            }
        } finally {
            stop(session);
        }
    }

    @Test
    void normalPauseHoldsTheNextFrameUntilResume() throws Exception {
        AtomicLong now = new AtomicLong();
        FakeOutput output = new FakeOutput();
        PlaybackSession session = session(mixedVideo(), List.of(), 7, 0, true, false, now, output);
        try {
            session.start();
            assertFrame(receive(session), 0, 7, 10);
            session.setPaused(true);
            now.set(1_000_000_000);
            assertNoFrame(session);
            assertFalse(session.isFinished());
            session.setPaused(false);
            assertNoFrame(session);
            now.addAndGet(41_667_000);
            assertFrame(receive(session), 1, 7, 20);
        } finally {
            stop(session);
        }
    }

    @Test
    void pausedSeekShowsOnePreviewAndResumesFromItsTimestamp() throws Exception {
        AtomicLong now = new AtomicLong();
        FakeOutput output = new FakeOutput();
        PlaybackSession session = session(mixedVideo(), List.of(), 9, 41_667, true, true, now, output);
        try {
            session.start();
            assertFrame(receive(session), 1, 9, 20);
            now.set(2_000_000_000);
            assertNoFrame(session);
            assertEquals(0, output.bytes().length, "A paused preview must be silent");
            assertFalse(session.isFinished());
            session.setPaused(false);
            assertNoFrame(session);
            now.addAndGet(41_667_000);
            assertFrame(receive(session), 2, 9, 30);
        } finally {
            stop(session);
        }
    }

    @Test
    void silentInputStartsWithoutWaitingForAudioAndNeverOpensADevice() throws Exception {
        AtomicLong now = new AtomicLong();
        FakeOutput output = new FakeOutput();
        PlaybackSession session = session(silentVideo(), List.of(), 7, 0, true, false, now, output);
        try {
            session.start();
            assertFrame(receive(session), 0, 7, 10);
            now.set(1_000_000_000);
            assertFrame(receive(session), 1, 7, 20);
            assertFrame(receive(session), 2, 7, 30);
            await(session::isFinished);
            assertFalse(session.mediaInfo().hasAudio());
            assertEquals(0, output.opens);
        } finally {
            stop(session);
        }
    }

    @Test
    void pausedEndpointSeekReturnsTheFinalImageAfterAudioHasEnded() throws Exception {
        AtomicLong now = new AtomicLong();
        FakeOutput output = new FakeOutput();
        PlaybackSession session = session(mixedVideo(), List.of(), 9, 90_000, true, true, now, output);
        try {
            session.start();
            assertFrame(receive(session), 2, 9, 30);
            assertFalse(session.isFinished());
            session.setPaused(false);
            now.set(41_667_000);
            await(session::isFinished);
            assertEquals(0, output.bytes().length);
        } finally {
            stop(session);
        }
    }

    @Test
    void mutedInputStillDrainsBothStreams() throws Exception {
        AtomicLong now = new AtomicLong();
        FakeOutput output = new FakeOutput();
        PlaybackSession session = session(mixedVideo(), List.of(), 7, 0, false, false, now, output);
        try {
            session.start();
            assertFrame(receive(session), 0, 7, 10);
            now.set(1_000_000_000);
            assertFrame(receive(session), 1, 7, 20);
            assertFrame(receive(session), 2, 7, 30);
            await(session::isFinished);
            assertEquals(0, output.bytes().length);
            assertTrue(session.mediaInfo().hasAudio());
        } finally {
            stop(session);
        }
    }

    @Test
    void deviceFailureKeepsItsCauseAndStopsSourceWorkers() throws Exception {
        AtomicLong now = new AtomicLong();
        FakeOutput output = new FakeOutput();
        RuntimeException expected = new RuntimeException("Device failed");
        output.openFailure = expected;
        PlaybackSession session = session(mixedVideo(), List.of(), 7, 0, true, false, now, output);
        try {
            session.start();
            await(() -> session.failure() != null);
            assertSame(expected, session.failure());
            session.requestStop();
            assertTrue(session.awaitStopped(5, SECONDS));
            assertFalse(session.isFinished());
        } finally {
            stop(session);
        }
    }

    @Test
    void rapidReplacementWaitsForTheOldEffectAndSkipsCancelledStarts() throws Exception {
        Path video = silentVideo();
        AtomicInteger initializations = new AtomicInteger();
        AtomicBoolean processing = new AtomicBoolean();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        FrameProcessor effect = new FrameProcessor() {
            @Override public void initialise(InfoVideo info) throws Exception {
                assertFalse(processing.get(), "Reinitialized before the old owner stopped");
                super.initialise(info);
                initializations.incrementAndGet();
            }
            @Override public void process(Frame frame, InfoFrame info) throws Exception {
                assertTrue(processing.compareAndSet(false, true));
                try {
                    if (initializations.get() == 1) {
                        entered.countDown();
                        // Model a native/effect call that finishes after interruption.
                        boolean interrupted = false;
                        while (true) {
                            try {
                                assertTrue(release.await(5, SECONDS), "Old effect gate timed out");
                                break;
                            } catch (InterruptedException e) {
                                interrupted = true;
                            }
                        }
                        if (interrupted) Thread.currentThread().interrupt();
                    }
                } finally {
                    processing.set(false);
                }
            }
        };
        PlaybackSession old = session(video, List.of(effect), 1, 0, false, false,
                new AtomicLong(), new FakeOutput());
        PlaybackSession stale = session(video, List.of(effect), 2, 0, false, true,
                new AtomicLong(), new FakeOutput());
        PlaybackSession newest = session(video, List.of(effect), 3, 41_667, false, true,
                new AtomicLong(), new FakeOutput());
        var lifecycle = Executors.newSingleThreadExecutor();
        try {
            old.start();
            assertTrue(entered.await(5, SECONDS));
            old.requestStop();
            assertFalse(old.awaitStopped(10, TimeUnit.MILLISECONDS));
            CountDownLatch replacing = new CountDownLatch(1);
            var first = lifecycle.submit(() -> {
                replacing.countDown();
                VideoPlayerModel.replaceSession(old, stale);
            });
            assertTrue(replacing.await(5, SECONDS));
            stale.requestStop();
            var second = lifecycle.submit(() -> VideoPlayerModel.replaceSession(stale, newest));
            assertFalse(first.isDone());
            assertEquals(1, initializations.get());
            assertNull(newest.videoInfo());
            release.countDown();
            first.get(5, SECONDS);
            second.get(5, SECONDS);
            assertFrame(receive(newest), 1, 3, 20);
            assertEquals(2, initializations.get(), "Cancelled generation must never initialize effects");
            assertNull(stale.mediaInfo());
        } finally {
            release.countDown();
            stop(old);
            stop(stale);
            stop(newest);
            lifecycle.shutdownNow();
            assertTrue(lifecycle.awaitTermination(5, SECONDS));
        }
    }

    @Test
    void bulkImageCopyMatchesTheOriginalConverterAndOutlivesItsPacket() throws Exception {
        Image image;
        try (Frame frame = new Frame(17, 3, Frame.DEPTH_UBYTE, 3)) {
            ByteBuffer pixels = (ByteBuffer) frame.image[0];
            for (int y = 0; y < frame.imageHeight; y++) {
                for (int x = 0; x < frame.imageWidth * 3; x++) {
                    pixels.put(y * frame.imageStride + x, (byte) (x + y * 10 + 200));
                }
            }
            try (FramePacket packet = FramePacket.copyOf(frame, new InfoFrame(1, 0), 7);
                    JavaFXFrameConverter original = new JavaFXFrameConverter()) {
                image = VideoPlayerModel.copyImage(packet);
                Image reference = original.convert(packet.frame());
                for (int y = 0; y < 3; y++) {
                    for (int x = 0; x < 17; x++) {
                        assertEquals(reference.getPixelReader().getArgb(x, y), image.getPixelReader().getArgb(x, y));
                    }
                }
                ((ByteBuffer) packet.frame().image[0]).put(0, (byte) 99);
            }
        }
        assertEquals(0xffcac9c8, image.getPixelReader().getArgb(0, 0));
        assertEquals(0xff0e0d0c, image.getPixelReader().getArgb(16, 2));
    }

    @Test
    void reusingPresentationStorageDoesNotChangeEarlierImages() throws Exception {
        int[] storage = new int[17 * 3];
        Image first;
        Image second;
        try (Frame source = new Frame(17, 3, Frame.DEPTH_UBYTE, 3);
                FramePacket packet = FramePacket.copyOf(source, new InfoFrame(0, 0), 7)) {
            ByteBuffer pixels = (ByteBuffer) packet.frame().image[0];
            for (int y = 0; y < 3; y++) {
                for (int x = 0; x < 17; x++) {
                    int index = y * packet.frame().imageStride + x * 3;
                    pixels.put(index, (byte) 10);
                    pixels.put(index + 1, (byte) 20);
                    pixels.put(index + 2, (byte) 30);
                }
            }
            first = VideoPlayerModel.copyImage(packet, storage);
            for (int y = 0; y < 3; y++) {
                for (int x = 0; x < 17; x++) {
                    int index = y * packet.frame().imageStride + x * 3;
                    pixels.put(index, (byte) 40);
                    pixels.put(index + 1, (byte) 50);
                    pixels.put(index + 2, (byte) 60);
                }
            }
            second = VideoPlayerModel.copyImage(packet, storage);
            java.util.Arrays.fill(storage, 0);
        }
        for (int y = 0; y < 3; y++) {
            for (int x = 0; x < 17; x++) {
                assertEquals(0xff1e140a, first.getPixelReader().getArgb(x, y));
                assertEquals(0xff3c3228, second.getPixelReader().getArgb(x, y));
            }
        }
    }

    private PlaybackSession session(Path file, List<FrameProcessor> processors, long generation,
            long startUs, boolean enabled, boolean paused, AtomicLong now, FakeOutput output) {
        return new PlaybackSession(file.toFile(), processors, generation, startUs, enabled, paused,
                new PlaybackClock(now::get), () -> output);
    }

    private Path mixedVideo() throws Exception {
        Path file = temporaryDirectory.resolve("mixed.avi");
        try (var input = Objects.requireNonNull(getClass().getResourceAsStream("/mixed-audio.avi"))) {
            Files.copy(input, file);
        }
        return file;
    }

    private Path silentVideo() throws Exception {
        Path file = temporaryDirectory.resolve("silent.avi");
        try (Frame frame = new Frame(16, 16, Frame.DEPTH_UBYTE, 3);
                FFmpegFrameRecorder recorder = new FFmpegFrameRecorder(file.toFile(), 16, 16)) {
            recorder.setFormat("avi");
            recorder.setVideoCodec(AV_CODEC_ID_RAWVIDEO);
            recorder.setPixelFormat(AV_PIX_FMT_BGR24);
            recorder.setFrameRate(24);
            recorder.start();
            ByteBuffer pixels = (ByteBuffer) frame.image[0];
            for (int number = 1; number <= 3; number++) {
                for (int index = 0; index < pixels.capacity(); index++) pixels.put(index, (byte) (number * 10));
                recorder.record(frame);
            }
        }
        return file;
    }

    private static FramePacket receive(PlaybackSession session) throws Exception {
        long deadline = System.nanoTime() + SECONDS.toNanos(5);
        FramePacket frame;
        while ((frame = session.pollFrame()) == null) {
            assertNull(session.failure());
            assertTrue(System.nanoTime() < deadline, "No due frame arrived");
            Thread.sleep(1);
        }
        return frame;
    }

    private static void assertNoFrame(PlaybackSession session) {
        try (FramePacket frame = session.pollFrame()) {
            assertNull(frame, "Future or paused video must wait for media time");
        }
    }

    private static void assertFrame(FramePacket packet, int number, long generation, int pixel) {
        try (packet) {
            assertEquals(number, packet.info().frameNumber());
            assertEquals(generation, packet.generation());
            ByteBuffer bytes = (ByteBuffer) packet.frame().image[0];
            for (int y = 0; y < packet.frame().imageHeight; y++) {
                for (int x = 0; x < packet.frame().imageWidth * 3; x++) {
                    assertEquals(pixel, Byte.toUnsignedInt(bytes.get(y * packet.frame().imageStride + x)));
                }
            }
        }
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "Session state did not settle");
            Thread.sleep(1);
        }
    }

    private static void stop(PlaybackSession session) throws Exception {
        session.requestStop();
        assertTrue(session.awaitStopped(5, SECONDS), "Session owners did not stop");
    }

    private static class FakeOutput extends AudioPlayer {
        private final ByteArrayOutputStream history = new ByteArrayOutputStream();
        private Thread owner;
        private boolean paused;
        volatile boolean drained = true;
        volatile int opens;
        RuntimeException openFailure;

        private void checkOwner() {
            if (owner == null) owner = Thread.currentThread();
            assertSame(owner, Thread.currentThread());
        }
        synchronized byte[] bytes() { return history.toByteArray(); }
        @Override public void open(int rate, int channels) {
            checkOwner();
            if (openFailure != null) throw openFailure;
            opens++;
        }
        @Override public synchronized int write(byte[] samples, int offset, int length) {
            checkOwner();
            assertFalse(paused);
            history.write(samples, offset, length);
            return length;
        }
        @Override public void pause() { checkOwner(); paused = true; }
        @Override public void resume() { checkOwner(); paused = false; }
        @Override public void flush() { checkOwner(); }
        @Override public boolean isDrained() { checkOwner(); return drained; }
        @Override public void close() { checkOwner(); }
    }
}
