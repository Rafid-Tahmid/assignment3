// Checks video frame copies, seeking and interruption while the queue is full.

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

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.bytedeco.javacv.FFmpegFrameRecorder;
import org.bytedeco.javacv.Frame;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class FrameDecoderTest {
    // Narrow frames expose JavaCV's padded-row channel count.
    private static final int WIDTH = 16;
    private static final int HEIGHT = 16;

    @TempDir
    Path temporaryDirectory;
    private Path video;

    @BeforeEach
    void createVideo() throws Exception {
        video = temporaryDirectory.resolve("frames.avi");

        try (Frame source = new Frame(WIDTH, HEIGHT, Frame.DEPTH_UBYTE, 3);
                FFmpegFrameRecorder recorder = new FFmpegFrameRecorder(
                        video.toFile(), WIDTH, HEIGHT)) {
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

    @Test
    void decodesIndependentFramesWithMetadataAndReachesEndOfInput() throws Exception {
        BlockingQueue<FramePacket> output = new ArrayBlockingQueue<>(3);
        FrameDecoder decoder = new FrameDecoder(video.toFile(), 7, output);
        ExecutorService worker = Executors.newSingleThreadExecutor();

        try {
            assertNull(decoder.videoInfo());
            assertNull(decoder.mediaInfo());
            assertFalse(decoder.inputEnded());
            Future<Void> task = worker.submit(decoder);

            // Let all grabs and decoder cleanup finish before reading the copies.
            task.get(10, SECONDS);

            assertTrue(decoder.inputEnded());
            assertEquals(new FrameDecoder.MediaInfo(125_000, false), decoder.mediaInfo());
            assertEquals(3, output.size());
            InfoVideo metadata = decoder.videoInfo();
            assertNotNull(metadata);
            assertEquals("frames", metadata.mediaName());
            assertEquals(WIDTH, metadata.imageWidth());
            assertEquals(HEIGHT, metadata.imageHeight());
            assertEquals(3, metadata.imageChannels());
            assertEquals(Frame.DEPTH_UBYTE, metadata.imageDepth());
            assertEquals(AV_PIX_FMT_BGR24, metadata.pixelFormat());
            assertEquals(24.0, metadata.frameRate(), 0.001);

            long previousTimestampUs = -1;
            for (int number = 1; number <= 3; number++) {
                try (FramePacket packet = output.poll()) {
                    assertNotNull(packet);
                    assertEquals(number - 1, packet.info().frameNumber());
                    assertTrue(packet.info().timestampUs() > previousTimestampUs);
                    previousTimestampUs = packet.info().timestampUs();
                    assertEquals(7L, packet.generation());
                    assertEquals(metadata.imageStride(), packet.frame().imageStride);
                    assertPixels(packet.frame(), number * 10);
                }
            }
            assertNull(output.poll());
        } finally {
            stopAndDrain(worker, output);
        }
    }

    @ParameterizedTest
    @CsvSource({"41667, 1", "83333, 2", "90000, 2"})
    void seeksBeforePublishingFrames(long startTimestampUs, int firstFrame) throws Exception {
        BlockingQueue<FramePacket> output = new ArrayBlockingQueue<>(3);
        FrameDecoder decoder = new FrameDecoder(video.toFile(), 9, output, null, startTimestampUs);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            worker.submit(decoder).get(10, SECONDS);
            assertTrue(decoder.inputEnded());
            assertEquals(3 - firstFrame, output.size());
            assertEquals(new FrameDecoder.MediaInfo(125_000, false), decoder.mediaInfo());
            for (int number = firstFrame; number < 3; number++) {
                try (FramePacket packet = output.poll()) {
                    assertNotNull(packet);
                    assertEquals(number, packet.info().frameNumber());
                    assertEquals(Math.round(number * 1_000_000.0 / 24),
                            packet.info().timestampUs(), 1);
                    assertEquals(9, packet.generation());
                    assertPixels(packet.frame(), (number + 1) * 10);
                }
            }
        } finally {
            stopAndDrain(worker, output);
        }
    }

    @Test
    void interruptionReleasesThePacketWaitingForAFullQueue() throws Exception {
        ObservedQueue output = new ObservedQueue();
        FrameDecoder decoder = new FrameDecoder(video.toFile(), 7, output);
        ExecutorService worker = Executors.newSingleThreadExecutor();

        try {
            Future<Void> task = worker.submit(decoder);
            assertTrue(output.secondPut.await(10, SECONDS),
                    "Decoder did not attempt to publish its second frame");
            assertEquals(1, output.size());
            assertFalse(decoder.inputEnded());

            assertTrue(task.cancel(true));
            worker.shutdownNow();
            assertTrue(worker.awaitTermination(5, SECONDS), "Decoder did not stop");

            assertNotNull(output.waitingPacket);
            assertThrows(IllegalStateException.class, output.waitingPacket::frame);
            assertFalse(decoder.inputEnded(), "Cancellation must not report EOF");

            // The first packet belongs to the queue and must still be usable.
            try (FramePacket queued = output.poll()) {
                assertNotNull(queued);
                assertPixels(queued.frame(), 10);
            }
        } finally {
            stopAndDrain(worker, output);
        }
    }

    private static void assertPixels(Frame frame, int expected) {
        ByteBuffer pixels = (ByteBuffer) frame.image[0];
        for (int y = 0; y < frame.imageHeight; y++) {
            for (int x = 0; x < frame.imageWidth; x++) {
                int base = y * frame.imageStride + x * frame.imageChannels;
                for (int channel = 0; channel < frame.imageChannels; channel++) {
                    assertEquals(expected, Byte.toUnsignedInt(pixels.get(base + channel)));
                }
            }
        }
    }

    private static void stopAndDrain(ExecutorService worker,
            BlockingQueue<FramePacket> output) throws InterruptedException {
        worker.shutdownNow();
        if (!worker.awaitTermination(5, SECONDS)) {
            throw new IllegalStateException("Decoder did not stop before cleanup");
        }
        FramePacket packet;
        while ((packet = output.poll()) != null) {
            packet.close();
        }
    }

    private static class ObservedQueue extends ArrayBlockingQueue<FramePacket> {
        final CountDownLatch secondPut = new CountDownLatch(1);
        volatile FramePacket waitingPacket;
        private int puts;

        ObservedQueue() {
            super(1);
        }

        @Override
        public void put(FramePacket packet) throws InterruptedException {
            if (++puts == 2) {
                waitingPacket = packet;
                secondPut.countDown();
            }
            super.put(packet);
        }
    }
}
