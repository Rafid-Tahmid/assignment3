// Checks that decoding and effects drain and stop cleanly, including with audio.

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
import java.util.function.BooleanSupplier;
import java.util.function.IntUnaryOperator;

import org.bytedeco.javacv.FFmpegFrameRecorder;
import org.bytedeco.javacv.Frame;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DecodedFramePipelineTest {
    @TempDir
    Path temporaryDirectory;
    private Path video;

    @Test
    void buffersAnAudioBurstWithoutStarvingUpcomingVideo() throws Exception {
        // This fixture stores three audio packets between its first two video frames.
        DecodedFramePipeline source = new DecodedFramePipeline(
                mixedVideo().toFile(), List.of(), 7, 1, true);
        try {
            source.start();
            // Model a paced audio consumer: video needs to advance before audio is drained.
            for (int number = 0; number < 3; number++) {
                try (FramePacket frame = receive(source)) {
                    assertEquals(number, frame.info().frameNumber());
                    assertPixels(frame.frame(), (number + 1) * 10);
                }
            }
            await(source::inputEnded);
            assertFalse(source.isFinished(), "Buffered sound must not be lost at video EOF");
            int bytes = 0;
            AudioPacket audio;
            while ((audio = source.pollAudio()) != null) {
                bytes += audio.samples().length;
            }
            assertEquals(3_072 * 4, bytes);
            assertTrue(source.isFinished());
        } finally {
            stop(source);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void drainsBoundedAudioAndVideoTogetherWhenCaptureIsEnabled(boolean captureAudio) throws Exception {
        Path mixed = mixedVideo();
        DecodedFramePipeline source = captureAudio
                ? new DecodedFramePipeline(mixed.toFile(), List.of(pixelEffect(value -> value + 1)), 7, 1, true)
                : new DecodedFramePipeline(mixed.toFile(), List.of(pixelEffect(value -> value + 1)), 7, 1);
        ByteArrayOutputStream samples = new ByteArrayOutputStream();
        int frameCount = 0;
        int sampleFrames = 0;
        try {
            source.start();
            long deadline = System.nanoTime() + SECONDS.toNanos(5);
            while (!source.isFinished()) {
                FramePacket frame = source.poll();
                AudioPacket audio = source.pollAudio();
                if (frame != null) {
                    try (frame) {
                        assertEquals(frameCount, frame.info().frameNumber());
                        assertEquals(7, frame.generation());
                        assertPixels(frame.frame(), (++frameCount) * 10 + 1);
                    }
                }
                if (audio != null) {
                    assertTrue(captureAudio);
                    assertEquals(48_000, audio.sampleRate());
                    assertEquals(2, audio.channels());
                    assertEquals(7, audio.generation());
                    long expectedTimestamp = Math.round(sampleFrames * 1_000_000.0 / 48_000);
                    assertTrue(Math.abs(expectedTimestamp - audio.timestampUs()) <= 1);
                    sampleFrames += audio.samples().length / 4;
                    samples.writeBytes(audio.samples());
                }
                assertTrue(System.nanoTime() < deadline, "Coordinator did not drain both streams");
                if (frame == null && audio == null) {
                    Thread.sleep(1);
                }
            }
            assertEquals(3, frameCount);
            assertTrue(source.inputEnded());
            assertNull(source.poll());
            assertNull(source.pollAudio());
            assertNull(source.failure());
            if (captureAudio) {
                assertEquals(3_072, sampleFrames);
                ByteBuffer pcm = ByteBuffer.wrap(samples.toByteArray()).order(ByteOrder.LITTLE_ENDIAN);
                for (int sample = 0; sample < sampleFrames; sample++) {
                    assertEquals((short) (sample % 2_000 - 1_000), pcm.getShort());
                    assertEquals((short) (1_000 - sample % 2_000), pcm.getShort());
                }
            } else {
                assertEquals(0, samples.size());
            }
        } finally {
            stop(source);
        }
    }

    @Test
    void pendingAudioPreventsCompletionAfterVideoHasDrained() throws Exception {
        DecodedFramePipeline source = new DecodedFramePipeline(
                mixedVideo().toFile(), List.of(), 7, 16, true);
        try {
            source.start();
            await(source::inputEnded);
            for (int number = 0; number < 3; number++) {
                try (FramePacket frame = receive(source)) {
                    assertEquals(number, frame.info().frameNumber());
                }
            }
            assertFalse(source.isFinished(), "Queued audio must prevent completion");
            int bytes = 0;
            AudioPacket audio;
            while ((audio = source.pollAudio()) != null) {
                bytes += audio.samples().length;
            }
            assertEquals(3_072 * 4, bytes);
            assertTrue(source.isFinished());
        } finally {
            stop(source);
        }
    }

    @Test
    void stoppingMixedDecodingLeavesDeliveredAudioUsable() throws Exception {
        DecodedFramePipeline source = new DecodedFramePipeline(
                mixedVideo().toFile(), List.of(), 7, 1, true);
        try {
            source.start();
            AudioPacket received;
            long deadline = System.nanoTime() + SECONDS.toNanos(5);
            while ((received = source.pollAudio()) == null) {
                try (FramePacket frame = source.poll()) {
                    // Video may arrive first and must not block the audio producer.
                }
                assertTrue(System.nanoTime() < deadline, "No audio reached the consumer");
                Thread.sleep(1);
            }
            byte[] beforeStop = received.samples().clone();
            source.requestStop();
            assertTrue(source.awaitStopped(5, SECONDS));
            assertArrayEquals(beforeStop, received.samples());
            assertNull(source.failure());
            assertThrows(IllegalStateException.class, source::pollAudio);
        } finally {
            stop(source);
        }
    }

    private Path mixedVideo() throws Exception {
        Path file = temporaryDirectory.resolve("mixed.avi");
        try (var input = Objects.requireNonNull(getClass().getResourceAsStream("/mixed-audio.avi"))) {
            Files.copy(input, file);
        }
        return file;
    }

    @Test
    void seeksMixedInputBeforeProcessingAndKeepsAudioOnTheMediaTimeline() throws Exception {
        DecodedFramePipeline source = new DecodedFramePipeline(mixedVideo().toFile(),
                List.of(pixelEffect(value -> value + 1)), 9, 1, true, 41_667);
        int frameCount = 0;
        int audioFrames = 0;
        try {
            assertNull(source.mediaInfo());
            source.start();
            long deadline = System.nanoTime() + SECONDS.toNanos(5);
            while (!source.isFinished()) {
                try (FramePacket frame = source.poll()) {
                    if (frame != null) {
                        int frameNumber = ++frameCount;
                        assertEquals(frameNumber, frame.info().frameNumber());
                        assertEquals(Math.round(frameNumber * 1_000_000.0 / 24),
                                frame.info().timestampUs(), 1);
                        assertEquals(9, frame.generation());
                        assertPixels(frame.frame(), (frameNumber + 1) * 10 + 1);
                    }
                }
                AudioPacket audio = source.pollAudio();
                if (audio != null) {
                    assertEquals(9, audio.generation());
                    assertEquals(48_000, audio.sampleRate());
                    assertEquals(2, audio.channels());
                    assertTrue(audio.timestampUs() >= 41_666);
                    int offset = (int) Math.round(audio.timestampUs() * 48_000.0 / 1_000_000);
                    ByteBuffer pcm = ByteBuffer.wrap(audio.samples()).order(ByteOrder.LITTLE_ENDIAN);
                    while (pcm.hasRemaining()) {
                        assertEquals((short) (offset % 2_000 - 1_000), pcm.getShort());
                        assertEquals((short) (1_000 - offset % 2_000), pcm.getShort());
                        offset++;
                        audioFrames++;
                    }
                }
                assertTrue(System.nanoTime() < deadline, "Seeked streams did not drain");
                Thread.sleep(1);
            }
            assertEquals(2, frameCount);
            assertTrue(audioFrames > 0);
            assertEquals(new FrameDecoder.MediaInfo(125_000, true), source.mediaInfo());
            assertNull(source.failure());
        } finally {
            stop(source);
        }
    }

    @BeforeEach
    void createVideo() throws Exception {
        video = temporaryDirectory.resolve("frames.avi");
        try (Frame source = new Frame(16, 16, Frame.DEPTH_UBYTE, 3);
                FFmpegFrameRecorder recorder = new FFmpegFrameRecorder(video.toFile(), 16, 16)) {
            recorder.setFormat("avi");
            recorder.setVideoCodec(AV_CODEC_ID_RAWVIDEO);
            recorder.setPixelFormat(AV_PIX_FMT_BGR24);
            recorder.setFrameRate(24);
            recorder.start();
            ByteBuffer pixels = (ByteBuffer) source.image[0];
            for (int number = 1; number <= 3; number++) {
                for (int index = 0; index < pixels.capacity(); index++) {
                    pixels.put(index, (byte) (number * 10));
                }
                recorder.record(source);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void decodesAndDrainsOutputAfterEofWithOrWithoutEffects(boolean effects) throws Exception {
        List<FrameProcessor> processors = effects
                ? List.of(pixelEffect(value -> value + 1), pixelEffect(value -> value * 2))
                : List.of();
        DecodedFramePipeline source = new DecodedFramePipeline(video.toFile(), processors, 7, 3);

        try {
            assertNull(source.videoInfo());
            source.start();
            await(source::inputEnded);
            assertFalse(source.isFinished(), "EOF must not discard pending output");
            InfoVideo metadata = source.videoInfo();
            assertNotNull(metadata);
            assertEquals("frames", metadata.mediaName());
            assertEquals(16, metadata.imageWidth());
            assertEquals(16, metadata.imageHeight());
            assertEquals(3, metadata.imageChannels());
            assertEquals(AV_PIX_FMT_BGR24, metadata.pixelFormat());

            long previousTimestamp = -1;
            for (int number = 1; number <= 3; number++) {
                try (FramePacket packet = receive(source)) {
                    assertEquals(number - 1, packet.info().frameNumber());
                    assertTrue(packet.info().timestampUs() > previousTimestamp);
                    previousTimestamp = packet.info().timestampUs();
                    assertEquals(7, packet.generation());
                    assertEquals(metadata.imageStride(), packet.frame().imageStride);
                    int expected = effects ? (number * 10 + 1) * 2 : number * 10;
                    assertPixels(packet.frame(), expected);
                }
            }
            assertTrue(source.isFinished());
            assertNull(source.poll());
            assertNull(source.failure());
        } finally {
            stop(source);
        }
    }

    @Test
    void processingFailureStopsBothWorkerGroupsAndKeepsItsCause() throws Exception {
        RuntimeException expected = new RuntimeException("Effect failed");
        FrameProcessor failing = new FrameProcessor() {
            @Override
            public void process(Frame frame, InfoFrame info) {
                throw expected;
            }
        };
        DecodedFramePipeline source = new DecodedFramePipeline(
                video.toFile(), List.of(failing), 7, 1);
        try {
            source.start();
            await(() -> source.failure() != null);
            assertSame(expected, source.failure());
            assertTrue(source.awaitStopped(5, SECONDS));
            IllegalStateException rejected = assertThrows(IllegalStateException.class, source::poll);
            assertSame(expected, rejected.getCause());
        } finally {
            stop(source);
        }
    }

    @Test
    void decoderFailureBeforeMetadataStopsTheForwarder() throws Exception {
        DecodedFramePipeline source = new DecodedFramePipeline(
                temporaryDirectory.resolve("missing.avi").toFile(), List.of(), 7, 1);
        try {
            source.start();
            await(() -> source.failure() != null);
            assertNull(source.videoInfo());
            assertFalse(source.inputEnded());
            assertTrue(source.awaitStopped(5, SECONDS));
            assertThrows(IllegalStateException.class, source::poll);
        } finally {
            stop(source);
        }
    }

    @Test
    void stopInterruptsAnActiveEffectAndWaitsForAllWorkers() throws Exception {
        CountDownLatch processing = new CountDownLatch(1);
        CountDownLatch gate = new CountDownLatch(1);
        FrameProcessor waiting = new FrameProcessor() {
            @Override
            public void process(Frame frame, InfoFrame info) throws Exception {
                processing.countDown();
                if (!gate.await(10, SECONDS)) {
                    throw new IllegalStateException("Effect gate was not released");
                }
            }
        };
        DecodedFramePipeline source = new DecodedFramePipeline(
                video.toFile(), List.of(waiting), 7, 1);
        try {
            source.start();
            assertTrue(processing.await(5, SECONDS));
            assertFalse(source.isFinished());
            source.requestStop();
            assertTrue(source.awaitStopped(5, SECONDS));
            assertNull(source.failure());
            assertThrows(IllegalStateException.class, source::poll);
            assertThrows(IllegalStateException.class, source::start);
        } finally {
            gate.countDown();
            stop(source);
        }
    }

    private static FrameProcessor pixelEffect(IntUnaryOperator operation) {
        return new FrameProcessor() {
            @Override
            public void process(Frame frame, InfoFrame info) {
                assertNotNull(videoInfo, "Stage metadata was not initialized");
                assertEquals(frame.imageStride, videoInfo.imageStride());
                ByteBuffer pixels = (ByteBuffer) frame.image[0];
                for (int y = 0; y < frame.imageHeight; y++) {
                    for (int x = 0; x < frame.imageWidth * 3; x++) {
                        int index = y * frame.imageStride + x;
                        pixels.put(index, (byte) operation.applyAsInt(Byte.toUnsignedInt(pixels.get(index))));
                    }
                }
            }
        };
    }

    private static void assertPixels(Frame frame, int expected) {
        ByteBuffer pixels = (ByteBuffer) frame.image[0];
        for (int y = 0; y < frame.imageHeight; y++) {
            for (int x = 0; x < frame.imageWidth * 3; x++) {
                assertEquals(expected, Byte.toUnsignedInt(pixels.get(y * frame.imageStride + x)));
            }
        }
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "Timed out waiting for pipeline state");
            Thread.sleep(1);
        }
    }

    private static FramePacket receive(DecodedFramePipeline source) throws InterruptedException {
        long deadline = System.nanoTime() + SECONDS.toNanos(5);
        FramePacket packet;
        while ((packet = source.poll()) == null) {
            assertTrue(System.nanoTime() < deadline, "Timed out waiting for output");
            Thread.sleep(1);
        }
        return packet;
    }

    private static void stop(DecodedFramePipeline source) throws InterruptedException {
        source.requestStop();
        assertTrue(source.awaitStopped(5, SECONDS), "Decoded pipeline did not stop");
    }
}
