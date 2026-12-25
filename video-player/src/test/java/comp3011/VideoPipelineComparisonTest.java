// Compares frame pixels and processing time for sequential and worker effects.

// OpenAI Codex assisted with testing this project.

/*
 * COMP3011 Assignment 2.
 * Author: Rafid — a1933540
 * Sequential scheduling adapted from Simon Ratcliffe's supplied VideoPlayerModel.
 */
package comp3011;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.bytedeco.ffmpeg.global.avcodec.AV_CODEC_ID_RAWVIDEO;
import static org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_BGR24;
import static org.junit.jupiter.api.Assertions.*;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.locks.LockSupport;
import java.util.zip.CRC32;

import org.bytedeco.javacv.FFmpegFrameGrabber;
import org.bytedeco.javacv.FFmpegFrameRecorder;
import org.bytedeco.javacv.Frame;
import org.bytedeco.javacv.FrameGrabber;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Headless video load comparison; GUI, audio and real-time pacing are excluded. */
class VideoPipelineComparisonTest {
    private static final long GENERATION = 7;
    private static final Path REPORT = Path.of("target", "performance-comparison.json");
    private static final List<String> WORKLOADS = List.of("", "nssnfwyvdjmbp");
    @TempDir Path temporaryDirectory;

    @Test
    void comparesPixelsAndMeasuresSequentialAndWorkerVideoProcessing() throws Exception {
        List<Comparison> comparisons = new ArrayList<>();
        Files.createDirectories(REPORT.getParent());
        Files.writeString(REPORT, "{\"status\":\"RUNNING\"}\n");
        try {
            Config config = Config.read();
            Path video = config.media() == null ? createVideo(config) : Path.of(config.media()).toAbsolutePath();
            assertTrue(Files.isRegularFile(video), "Comparison media must be a regular file");
            String mediaHash = sha256(video);
            for (String options : WORKLOADS) {
                // Reuse identities, never processors concurrently. New instances would change effect seeds.
                List<FrameProcessor> processors = new ArrayList<>();
                for (char option : options.toCharArray()) {
                    processors.add(EffectOption.fromShortOption(option).createProcessor());
                }
                Path reference = temporaryDirectory.resolve("expected-pixels.bin");
                Run expected;
                try (var output = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(reference)))) {
                    expected = sequential(video, processors, config, new Sink(output, null));
                }
                assertTrue(expected.frames() > 0, "Comparison requires at least one video frame");
                try (var input = new DataInputStream(new BufferedInputStream(Files.newInputStream(reference)))) {
                    sameOutput(expected, workers(video, processors, config, new Sink(null, input)));
                    assertEquals(-1, input.read(), "Worker output omitted reference frames");
                }

                // Warm both paths before collecting measurements. Reference disk I/O is not timed below.
                sameOutput(expected, sequential(video, processors, config, new Sink(null, null)));
                sameOutput(expected, workers(video, processors, config, new Sink(null, null)));
                List<Run> sequential = new ArrayList<>();
                List<Run> worker = new ArrayList<>();
                for (int round = 0; round < config.rounds(); round++) {
                    if (round % 2 == 0) {
                        sequential.add(sequential(video, processors, config, new Sink(null, null)));
                        worker.add(workers(video, processors, config, new Sink(null, null)));
                    } else {
                        worker.add(workers(video, processors, config, new Sink(null, null)));
                        sequential.add(sequential(video, processors, config, new Sink(null, null)));
                    }
                    sameOutput(expected, sequential.get(round));
                    sameOutput(expected, worker.get(round));
                }
                Comparison result = new Comparison(options, expected, sequential, worker);
                comparisons.add(result);
                System.out.printf(Locale.ROOT,
                        "Video comparison [%s]: %dx%d, %d frames, pixels PASS; sequential %.2f fps, workers %.2f fps, ratio %.3fx%n",
                        options.isEmpty() ? "no effects" : "-" + options, expected.width(), expected.height(),
                        expected.frames(), result.sequentialFps(), result.workerFps(), result.ratio());
            }
            Files.writeString(REPORT, report(config, video, mediaHash, comparisons));
            System.out.println("Video comparison report: " + REPORT.toAbsolutePath());
        } catch (Exception | AssertionError failure) {
            Files.writeString(REPORT, "{\"status\":\"FAILED\",\"error\":" + quote(failure.toString()) + "}\n");
            throw failure;
        }
    }

    // Mirrors the supplied player's scheduling: decode, ordered effects, consume, then grab again.
    private static Run sequential(Path video, List<FrameProcessor> processors, Config config, Sink sink) throws Exception {
        long begin = System.nanoTime();
        long deadline = begin + SECONDS.toNanos(config.timeoutSeconds());
        try (FFmpegFrameGrabber grabber = new FFmpegFrameGrabber(video.toFile())) {
            grabber.setImageMode(FrameGrabber.ImageMode.COLOR);
            grabber.start();
            InfoVideo metadata = null;
            while (sink.frames < config.frames()) {
                checkDeadline(deadline);
                Frame frame = grabber.grabImage();
                if (frame == null) break;
                frame.imageChannels = 3;
                if (metadata == null) {
                    metadata = videoInfo(video, grabber, frame);
                    for (FrameProcessor processor : processors) processor.initialise(metadata);
                }
                InfoFrame info = new InfoFrame(grabber.getFrameNumber(), grabber.getTimestamp());
                for (FrameProcessor processor : processors) processor.process(frame, info);
                sink.accept(frame, info);
            }
            return sink.result(System.nanoTime() - begin);
        }
    }

    private static Run workers(Path video, List<FrameProcessor> processors, Config config, Sink sink) throws Exception {
        long begin = System.nanoTime();
        long deadline = begin + SECONDS.toNanos(config.timeoutSeconds());
        DecodedFramePipeline source = new DecodedFramePipeline(video.toFile(), processors, GENERATION, 1);
        try {
            source.start();
            while (sink.frames < config.frames() && !source.isFinished()) {
                checkDeadline(deadline);
                Throwable failure = source.failure();
                if (failure != null) throw new IllegalStateException("Comparison worker failed", failure);
                try (FramePacket packet = source.poll()) {
                    if (packet == null) {
                        LockSupport.parkNanos(100_000);
                    } else {
                        assertEquals(GENERATION, packet.generation());
                        sink.accept(packet.frame(), packet.info());
                    }
                }
            }
            return sink.result(System.nanoTime() - begin);
        } finally {
            source.requestStop();
            // A timeout does not authorize reuse of processors still owned by a worker.
            boolean interrupted = Thread.interrupted();
            long stopDeadline = System.nanoTime() + SECONDS.toNanos(10);
            try {
                while (true) {
                    try {
                        assertTrue(source.awaitStopped(Math.max(0, stopDeadline - System.nanoTime()),
                                java.util.concurrent.TimeUnit.NANOSECONDS), "Comparison workers did not terminate");
                        break;
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }

    private static void checkDeadline(long deadline) throws InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException("Comparison interrupted");
        assertTrue(System.nanoTime() < deadline, "Video comparison exceeded its per-run deadline");
    }

    private static void sameOutput(Run expected, Run actual) {
        assertEquals(expected.frames(), actual.frames(), "Compared paths must consume the same frame count");
        assertEquals(expected.width(), actual.width());
        assertEquals(expected.height(), actual.height());
        assertEquals(expected.crc(), actual.crc(), "Measured run changed its frame metadata or visible pixels");
        assertTrue(actual.elapsedNs() > 0);
    }

    private static InfoVideo videoInfo(Path video, FFmpegFrameGrabber grabber, Frame frame) {
        String name = video.getFileName().toString();
        int extension = name.lastIndexOf('.');
        if (extension > 0) name = name.substring(0, extension);
        double rate = grabber.getFrameRate();
        return new InfoVideo(name, grabber.getLengthInVideoFrames(), frame.imageWidth, frame.imageHeight,
                frame.imageDepth, 3, frame.imageStride, rate, (int) Math.round(rate),
                rate > 0 ? (int) Math.round(1_000_000.0 / rate) : 0, grabber.getPixelFormat());
    }

    private Path createVideo(Config config) throws Exception {
        long bytes = (long) config.width() * config.height() * config.frames() * 3;
        assertTrue(bytes <= 1_000_000_000L, "Generated fixture exceeds 1 GB; use fewer/smaller frames");
        Path video = temporaryDirectory.resolve("comparison.avi");
        try (Frame frame = new Frame(config.width(), config.height(), Frame.DEPTH_UBYTE, 3);
                FFmpegFrameRecorder recorder = new FFmpegFrameRecorder(video.toFile(), config.width(), config.height())) {
            recorder.setFormat("avi");
            recorder.setVideoCodec(AV_CODEC_ID_RAWVIDEO);
            recorder.setPixelFormat(AV_PIX_FMT_BGR24);
            recorder.setFrameRate(24);
            recorder.start();
            ByteBuffer pixels = (ByteBuffer) frame.image[0];
            for (int number = 0; number < config.frames(); number++) {
                for (int y = 0; y < config.height(); y++) {
                    for (int x = 0; x < config.width(); x++) {
                        int index = y * frame.imageStride + x * 3;
                        pixels.put(index, (byte) (x + y + number * 7));
                        pixels.put(index + 1, (byte) ((x ^ y) + number * 11));
                        pixels.put(index + 2, (byte) (y * 5 + x / 3 + number * 13));
                    }
                }
                recorder.record(frame);
            }
        }
        return video;
    }

    private static String sha256(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (var input = Files.newInputStream(file)) {
            byte[] buffer = new byte[65_536];
            int read;
            while ((read = input.read(buffer)) != -1) digest.update(buffer, 0, read);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String report(Config config, Path video, String hash, List<Comparison> comparisons) throws Exception {
        List<String> cases = new ArrayList<>();
        for (Comparison comparison : comparisons) {
            cases.add(String.format(Locale.ROOT,
                    "{\"effects\":%s,\"pixel_equality\":true,\"frames\":%d,\"width\":%d,\"height\":%d,"
                    + "\"output_crc32\":%d,\"sequential_elapsed_ns\":%s,\"worker_elapsed_ns\":%s,"
                    + "\"sequential_median_fps\":%.6f,\"worker_median_fps\":%.6f,\"worker_vs_sequential\":%.6f}",
                    quote(comparison.effects()), comparison.reference().frames(), comparison.reference().width(),
                    comparison.reference().height(), comparison.reference().crc(),
                    comparison.sequential().stream().map(Run::elapsedNs).toList(),
                    comparison.worker().stream().map(Run::elapsedNs).toList(),
                    comparison.sequentialFps(), comparison.workerFps(), comparison.ratio()));
        }
        return "{\n  \"status\":\"PASS\",\n  \"scope\":" + quote("Headless video decode + effects + row CRC; excludes GUI, audio and pacing")
                + ",\n  \"baseline\":" + quote("Supplied single-thread scheduling pattern with current effect implementations; same processor identities")
                + ",\n  \"java\":" + quote(System.getProperty("java.version"))
                + ",\n  \"os\":" + quote(System.getProperty("os.name") + " " + System.getProperty("os.arch"))
                + ",\n  \"available_processors\":" + Runtime.getRuntime().availableProcessors()
                + ",\n  \"media\":" + quote(config.media() == null ? "generated deterministic BGR24 AVI at 24 fps" : video.toString())
                + ",\n  \"media_bytes\":" + Files.size(video) + ",\n  \"media_sha256\":" + quote(hash)
                + ",\n  \"frame_limit\":" + config.frames() + ",\n  \"warmup_pairs\":1,\n  \"measured_pairs\":" + config.rounds()
                + ",\n  \"queue_capacity\":1,\n  \"teardown_timed\":false,\n  \"cases\":[\n    " + String.join(",\n    ", cases) + "\n  ]\n}\n";
    }

    private static String quote(String text) {
        StringBuilder result = new StringBuilder("\"");
        for (char character : text.toCharArray()) {
            switch (character) {
                case '"' -> result.append("\\\"");
                case '\\' -> result.append("\\\\");
                case '\n' -> result.append("\\n");
                case '\r' -> result.append("\\r");
                case '\t' -> result.append("\\t");
                default -> {
                    if (character < 32) result.append(String.format(Locale.ROOT, "\\u%04x", (int) character));
                    else result.append(character);
                }
            }
        }
        return result.append('"').toString();
    }

    private record Config(String media, int width, int height, int frames, int rounds, int timeoutSeconds) {
        static Config read() {
            return new Config(System.getProperty("comparison.media"), integer("width", 1280, 16, 4096),
                    integer("height", 720, 16, 2160), integer("frames", 80, 1, 600),
                    integer("rounds", 3, 1, 9), integer("timeoutSeconds", 120, 1, 600));
        }
        private static int integer(String name, int fallback, int minimum, int maximum) {
            int value = Integer.parseInt(System.getProperty("comparison." + name, Integer.toString(fallback)));
            assertTrue(value >= minimum && value <= maximum, "Invalid comparison." + name);
            return value;
        }
    }

    private record Run(long elapsedNs, int frames, long crc, int width, int height) { }

    private record Comparison(String effects, Run reference, List<Run> sequential, List<Run> worker) {
        private static double median(List<Run> runs) {
            long[] values = runs.stream().mapToLong(Run::elapsedNs).sorted().toArray();
            return (values[(values.length - 1) / 2] / 2.0) + (values[values.length / 2] / 2.0);
        }
        double sequentialFps() { return reference.frames() * 1_000_000_000.0 / median(sequential); }
        double workerFps() { return reference.frames() * 1_000_000_000.0 / median(worker); }
        double ratio() { return median(sequential) / median(worker); }
    }

    private static final class Sink {
        private final DataOutputStream reference;
        private final DataInputStream expected;
        private final CRC32 crc = new CRC32();
        private byte[] row;
        private byte[] expectedRow;
        private int width;
        private int height;
        private int frames;

        Sink(DataOutputStream reference, DataInputStream expected) {
            this.reference = reference;
            this.expected = expected;
        }

        void accept(Frame frame, InfoFrame info) throws Exception {
            assertEquals(Frame.DEPTH_UBYTE, frame.imageDepth);
            assertEquals(3, frame.imageChannels);
            if (row == null) {
                width = frame.imageWidth;
                height = frame.imageHeight;
                row = new byte[width * 3];
                expectedRow = expected == null ? null : new byte[row.length];
            }
            assertEquals(width, frame.imageWidth, "Resolution changed during comparison");
            assertEquals(height, frame.imageHeight, "Resolution changed during comparison");
            if (reference != null) {
                reference.writeInt(width);
                reference.writeInt(height);
                reference.writeInt(info.frameNumber());
                reference.writeLong(info.timestampUs());
            }
            if (expected != null) {
                assertEquals(expected.readInt(), width);
                assertEquals(expected.readInt(), height);
                assertEquals(expected.readInt(), info.frameNumber(), "Frame order changed");
                assertEquals(expected.readLong(), info.timestampUs(), "Media timestamp changed");
            }
            for (int shift = 0; shift < Long.SIZE; shift += Byte.SIZE) {
                crc.update((int) (info.timestampUs() >>> shift) & 255);
                crc.update((int) ((long) info.frameNumber() >>> shift) & 255);
            }
            ByteBuffer pixels = (ByteBuffer) frame.image[0];
            for (int y = 0; y < height; y++) {
                pixels.get(y * frame.imageStride, row);
                crc.update(row);
                if (reference != null) reference.write(row);
                if (expected != null) {
                    expected.readFully(expectedRow);
                    int mismatch = Arrays.mismatch(expectedRow, row);
                    if (mismatch >= 0) fail("Pixel mismatch at frame " + info.frameNumber()
                            + ", row " + y + ", byte " + mismatch);
                }
            }
            frames++;
        }

        Run result(long elapsedNs) { return new Run(elapsedNs, frames, crc.getValue(), width, height); }
    }
}
