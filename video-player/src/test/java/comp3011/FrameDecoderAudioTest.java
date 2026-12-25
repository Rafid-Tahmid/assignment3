// Uses mixed-audio.avi to check that decoding hands off independent video and PCM.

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
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.bytedeco.javacv.FFmpegFrameGrabber;
import org.bytedeco.javacv.FFmpegFrameRecorder;
import org.bytedeco.javacv.Frame;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class FrameDecoderAudioTest {
    @BeforeAll
    static void loadFFmpeg() throws Exception {
        // Finish native loading before worker timeouts can interrupt it.
        FFmpegFrameGrabber.tryLoad();
        FFmpegFrameRecorder.tryLoad();
    }

    private static final int RATE = 48_000;
    private static final int SAMPLE_FRAMES = 3_072;

    @TempDir
    Path temporaryDirectory;

    private enum Mode { AUDIO_AND_VIDEO, VIDEO_ONLY, SILENT_VIDEO }

    @ParameterizedTest
    @EnumSource(Mode.class)
    void decodesBothQueuesWithIndependentPixelsAndPcm(Mode mode) throws Exception {
        Path video = createVideo(mode != Mode.SILENT_VIDEO);
        BlockingQueue<FramePacket> images = new ArrayBlockingQueue<>(1);
        BlockingQueue<AudioPacket> audio = new ArrayBlockingQueue<>(1);
        FrameDecoder decoder = mode == Mode.VIDEO_ONLY
                ? new FrameDecoder(video.toFile(), 7, images)
                : new FrameDecoder(video.toFile(), 7, images, audio);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        List<FramePacket> frames = new ArrayList<>();
        List<AudioPacket> packets = new ArrayList<>();

        try {
            Future<Void> task = worker.submit(decoder);
            long deadline = System.nanoTime() + SECONDS.toNanos(10);
            // Drain both from startup: either capacity-one queue can pause the decoder.
            while (!task.isDone() || !images.isEmpty() || !audio.isEmpty()) {
                FramePacket frame = images.poll();
                AudioPacket packet = audio.poll();
                if (frame != null) {
                    frames.add(frame);
                }
                if (packet != null) {
                    packets.add(packet);
                }
                assertTrue(System.nanoTime() < deadline, "Mixed-stream decoder did not finish");
                if (frame == null && packet == null) {
                    Thread.sleep(1);
                }
            }
            task.get(5, SECONDS);
            worker.shutdown();
            assertTrue(worker.awaitTermination(5, SECONDS));
            assertTrue(decoder.inputEnded());
            assertEquals(new FrameDecoder.MediaInfo(125_000, mode != Mode.SILENT_VIDEO),
                    decoder.mediaInfo());
            assertEquals(3, frames.size());
            assertEquals(3, decoder.videoInfo().imageChannels());
            for (int index = 0; index < frames.size(); index++) {
                FramePacket packet = frames.get(index);
                assertEquals(index, packet.info().frameNumber());
                assertEquals(7, packet.generation());
                ByteBuffer pixels = (ByteBuffer) packet.frame().image[0];
                for (int y = 0; y < 16; y++) {
                    for (int x = 0; x < 16 * 3; x++) {
                        assertEquals((index + 1) * 10,
                                Byte.toUnsignedInt(pixels.get(y * packet.frame().imageStride + x)));
                    }
                }
            }
            if (mode == Mode.AUDIO_AND_VIDEO) {
                assertFalse(packets.isEmpty());
                ByteArrayOutputStream actual = new ByteArrayOutputStream();
                int sampleOffset = 0;
                for (AudioPacket packet : packets) {
                    assertEquals(RATE, packet.sampleRate());
                    assertEquals(2, packet.channels());
                    assertEquals(7, packet.generation());
                    long expectedTimestamp = Math.round(sampleOffset * 1_000_000.0 / RATE);
                    assertTrue(Math.abs(packet.timestampUs() - expectedTimestamp) <= 1,
                            "Audio timestamp does not match its sample position");
                    assertEquals(0, packet.samples().length % 4);
                    sampleOffset += packet.samples().length / 4;
                    actual.writeBytes(packet.samples());
                }
                assertArrayEquals(expectedPcm(), actual.toByteArray());
            } else {
                assertTrue(packets.isEmpty());
            }
        } finally {
            stopAndDrain(worker, images);
            frames.forEach(FramePacket::close);
            audio.clear();
        }
    }

    @Test
    void interruptingAFullAudioQueueStopsWithoutReportingEof() throws Exception {
        Path video = createVideo(true);
        BlockingQueue<FramePacket> images = new ArrayBlockingQueue<>(3);
        ObservedAudioQueue audio = new ObservedAudioQueue();
        FrameDecoder decoder = new FrameDecoder(video.toFile(), 7, images, audio);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            Future<Void> task = worker.submit(decoder);
            assertTrue(audio.secondPut.await(10, SECONDS), "Decoder did not fill its audio queue");
            assertEquals(new FrameDecoder.MediaInfo(125_000, true), decoder.mediaInfo());
            assertFalse(decoder.inputEnded());
            assertTrue(task.cancel(true));
            worker.shutdownNow();
            assertTrue(worker.awaitTermination(5, SECONDS));
            assertFalse(decoder.inputEnded());
            assertEquals(1, audio.size());
            assertNotNull(audio.waitingPacket);
            assertFalse(audio.contains(audio.waitingPacket), "Interrupted put must not transfer ownership");
            AudioPacket first = audio.poll();
            assertNotNull(first);
            assertEquals(RATE, first.sampleRate());
            assertEquals(7, first.generation());
            ByteBuffer samples = ByteBuffer.wrap(first.samples()).order(ByteOrder.LITTLE_ENDIAN);
            assertEquals(leftSample(0), samples.getShort());
            assertEquals(rightSample(0), samples.getShort());
        } finally {
            stopAndDrain(worker, images);
            audio.clear();
        }
    }

    private Path createVideo(boolean audio) throws Exception {
        Path file = temporaryDirectory.resolve("mixed.avi");
        if (audio) {
            // Fixed lossless media avoids JavaCV's native audio-recording crash.
            try (var input = Objects.requireNonNull(
                    getClass().getResourceAsStream("/mixed-audio.avi"))) {
                Files.copy(input, file);
            }
            return file;
        }
        try (Frame source = new Frame(16, 16, Frame.DEPTH_UBYTE, 3);
                FFmpegFrameRecorder recorder = new FFmpegFrameRecorder(file.toFile(), 16, 16)) {
            recorder.setFormat("avi");
            recorder.setVideoCodec(AV_CODEC_ID_RAWVIDEO);
            recorder.setPixelFormat(AV_PIX_FMT_BGR24);
            recorder.setFrameRate(24);
            recorder.start();
            ByteBuffer pixels = (ByteBuffer) source.image[0];
            for (int number = 0; number < 3; number++) {
                for (int index = 0; index < pixels.capacity(); index++) {
                    pixels.put(index, (byte) ((number + 1) * 10));
                }
                recorder.record(source);
            }
        }
        return file;
    }

    private static byte[] expectedPcm() {
        ByteBuffer bytes = ByteBuffer.allocate(SAMPLE_FRAMES * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int index = 0; index < SAMPLE_FRAMES; index++) {
            bytes.putShort(leftSample(index)).putShort(rightSample(index));
        }
        return bytes.array();
    }

    private static short leftSample(int index) {
        return (short) (index % 2_000 - 1_000);
    }

    private static short rightSample(int index) {
        return (short) (1_000 - index % 2_000);
    }

    private static void stopAndDrain(ExecutorService worker, BlockingQueue<FramePacket> images)
            throws InterruptedException {
        worker.shutdownNow();
        assertTrue(worker.awaitTermination(5, SECONDS), "Decoder did not stop before cleanup");
        FramePacket frame;
        while ((frame = images.poll()) != null) {
            frame.close();
        }
    }

    private static class ObservedAudioQueue extends ArrayBlockingQueue<AudioPacket> {
        final CountDownLatch secondPut = new CountDownLatch(1);
        volatile AudioPacket waitingPacket;
        private int puts;

        ObservedAudioQueue() {
            super(1);
        }

        @Override
        public void put(AudioPacket packet) throws InterruptedException {
            if (++puts == 2) {
                waitingPacket = packet;
                secondPut.countDown();
            }
            super.put(packet);
        }
    }
}
