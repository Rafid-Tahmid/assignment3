// Compares the original and worker players while their windows resize.

// OpenAI Codex assisted with testing this project.

/*
 * COMP3011 Assignment 2.
 * Author: Rafid — a1933540
 */
package comp3011;

import static org.bytedeco.ffmpeg.global.avcodec.AV_CODEC_ID_RAWVIDEO;
import static org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_BGR24;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.GraphicsEnvironment;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import org.bytedeco.javacv.FFmpegFrameRecorder;
import org.bytedeco.javacv.Frame;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Actual paced GUI comparison; run by Failsafe during mvn verify. */
class VideoPlaybackComparisonIT {
    private static final Path REPORT = Path.of("target", "gui-playback-comparison.json");
    private static final Path RUNS = Path.of("target", "gui-playback-comparison");
    private static final List<String> WORKLOADS = List.of("n", "sfwyvdjmbpn",
            "sfwyvdjmbppbmjdvywfsn", "sfwyvdjmbppbmjdvywfssfwyvdjmbppbmjdvywfsn");
    @TempDir Path directory;

    @Test
    void comparesOriginalAndWorkerPlaybackWhileTheWindowResizes() throws Exception {
        Files.createDirectories(RUNS);
        if (GraphicsEnvironment.isHeadless()) {
            Files.writeString(REPORT, "{\"status\":\"SKIPPED_HEADLESS\",\"reason\":\"A display is required\"}\n");
        }
        assumeFalse(GraphicsEnvironment.isHeadless(), "GUI load comparison needs an interactive or virtual display");
        Files.writeString(REPORT, "{\"status\":\"RUNNING\"}\n");
        try {
            Config config = Config.read();
            Path video = createVideo(config);
            String inputHash = sha256(video);
            List<String> cases = new ArrayList<>();
            for (int load = 0; load < WORKLOADS.size(); load++) {
                String effects = WORKLOADS.get(load);
                List<Run> original = new ArrayList<>(), worker = new ArrayList<>();
                for (int round = 0; round < config.rounds; round++) {
                    String prefix = "load-" + load + "-round-" + round;
                    // Alternate the order so one path does not always get the warmer machine.
                    Run before, after;
                    if ((load + round) % 2 == 0) {
                        before = run("original", effects, video, config, prefix);
                        after = run("worker", effects, video, config, prefix);
                    } else {
                        after = run("worker", effects, video, config, prefix);
                        before = run("original", effects, video, config, prefix);
                    }
                    assertEquals(before.data.getProperty("timestamps_us"), after.data.getProperty("timestamps_us"),
                            "Original/worker timestamp sequence differs");
                    assertEquals(before.data.getProperty("sampled_image_crc32"),
                            after.data.getProperty("sampled_image_crc32"), "Sampled full-image pixels differ");
                    original.add(before);
                    worker.add(after);
                }
                double originalFps = config.frames * 1e9 / medianElapsed(original);
                double workerFps = config.frames * 1e9 / medianElapsed(worker);
                double ratio = workerFps / originalFps;
                cases.add("{\"effects\":" + quote(effects) + ",\"sampled_pixels_equal\":true,"
                        + "\"timestamps_equal\":true,\"original_median_fps\":" + number(originalFps)
                        + ",\"worker_median_fps\":" + number(workerFps) + ",\"worker_vs_original\":" + number(ratio)
                        + ",\"original_runs\":" + runsJson(original) + ",\"worker_runs\":" + runsJson(worker) + "}");
                System.out.printf(Locale.ROOT,
                        "GUI comparison [%d effects]: original %.3f fps, worker %.3f fps, ratio %.3fx; samples PASS%n",
                        effects.length(), originalFps, workerFps, ratio);
            }
            String report = "{\n\"status\":\"PASS\",\n\"scope\":" + quote(
                    "Real JavaFX window, paced playback and resizing; callback/GUI-queue timing, not physical screen capture or audio")
                    + ",\n\"baseline\":" + quote("Full Part1 single-thread model at 263f23b; test-only renamed copy; shared current effects/view")
                    + ",\n\"java\":" + quote(System.getProperty("java.version"))
                    + ",\n\"os\":" + quote(System.getProperty("os.name") + " " + System.getProperty("os.arch"))
                    + ",\n\"available_processors\":" + Runtime.getRuntime().availableProcessors()
                    + ",\n\"width\":" + config.width + ",\"height\":" + config.height
                    + ",\"source_fps\":24,\"warmup_frames\":" + config.warmup
                    + ",\"measured_intervals\":" + config.frames + ",\"rounds\":" + config.rounds
                    + ",\n\"media_sha256\":" + quote(inputHash) + ",\"media_bytes\":" + Files.size(video)
                    + ",\n\"cases\":[\n" + String.join(",\n", cases) + "\n]}\n";
            Files.writeString(REPORT, report);
            System.out.println("GUI comparison report: " + REPORT.toAbsolutePath());
        } catch (Exception | AssertionError failure) {
            Files.writeString(REPORT, "{\"status\":\"FAILED\",\"error\":" + quote(failure.toString()) + "}\n");
            throw failure;
        }
    }

    private Run run(String variant, String effects, Path video, Config config, String prefix) throws Exception {
        Path result = RUNS.resolve(prefix + "-" + variant + ".properties").toAbsolutePath();
        Path log = RUNS.resolve(prefix + "-" + variant + ".log").toAbsolutePath();
        Files.deleteIfExists(result);
        String java = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process child = new ProcessBuilder(java, "--enable-native-access=ALL-UNNAMED",
                "-XX:ActiveProcessorCount=" + Runtime.getRuntime().availableProcessors(),
                "-cp", classpath, GuiPlaybackProbe.class.getName(), variant, video.toAbsolutePath().toString(),
                effects, Integer.toString(config.warmup), Integer.toString(config.frames),
                Integer.toString(config.timeout), result.toString())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(child.waitFor(config.timeout + 30L, TimeUnit.SECONDS), "GUI child timed out; see " + log);
            assertEquals(0, child.exitValue(), "GUI child failed; see " + log);
            Properties data = new Properties();
            try (var input = Files.newInputStream(result)) { data.load(input); }
            assertEquals(config.frames, Integer.parseInt(data.getProperty("measured_intervals")));
            assertEquals(config.frames, values(data, "frame_gaps_ns").length);
            assertTrue(values(data, "gui_latency_ns").length > 0);
            assertTrue(Integer.parseInt(data.getProperty("resize_requests")) > 0);
            return new Run(data);
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly();
                assertTrue(child.waitFor(10, TimeUnit.SECONDS), "GUI child did not terminate");
            }
        }
    }

    private Path createVideo(Config config) throws Exception {
        int count = config.warmup + config.frames + 8;
        assertTrue((long) config.width * config.height * 3 * count <= 1_000_000_000L,
                "Generated GUI comparison input must be under 1 GB");
        Path file = directory.resolve("gui-comparison.avi");
        FFmpegFrameRecorder.tryLoad();
        try (var recorder = new FFmpegFrameRecorder(file.toFile(), config.width, config.height);
                Frame frame = new Frame(config.width, config.height, Frame.DEPTH_UBYTE, 3)) {
            recorder.setFormat("avi");
            recorder.setFrameRate(24);
            recorder.setVideoCodec(AV_CODEC_ID_RAWVIDEO);
            recorder.setPixelFormat(AV_PIX_FMT_BGR24);
            recorder.start();
            ByteBuffer pixels = ((ByteBuffer) frame.image[0]).duplicate();
            byte[] row = new byte[config.width * 3];
            for (int number = 0; number < count; number++) {
                for (int y = 0; y < config.height; y++) {
                    for (int x = 0; x < config.width; x++) {
                        row[x * 3] = (byte) (x + number * 3);
                        row[x * 3 + 1] = (byte) (y + number * 5);
                        row[x * 3 + 2] = (byte) (x / 8 + y / 8 + number * 7);
                    }
                    pixels.position(y * frame.imageStride);
                    pixels.put(row);
                }
                recorder.record(frame);
            }
        }
        return file;
    }

    private static String runsJson(List<Run> runs) {
        List<String> output = new ArrayList<>();
        for (Run run : runs) {
            Properties p = run.data;
            output.add("{\"elapsed_ns\":" + p.getProperty("elapsed_ns")
                    + ",\"first_image_ns\":" + p.getProperty("first_image_ns")
                    + ",\"resize_requests\":" + p.getProperty("resize_requests")
                    + ",\"frame_gap_p95_ms\":" + number(percentile(values(p, "frame_gaps_ns"), .95) / 1e6)
                    + ",\"frame_gap_max_ms\":" + number(percentile(values(p, "frame_gaps_ns"), 1) / 1e6)
                    + ",\"gui_latency_p95_ms\":" + number(percentile(values(p, "gui_latency_ns"), .95) / 1e6)
                    + ",\"gui_latency_max_ms\":" + number(percentile(values(p, "gui_latency_ns"), 1) / 1e6)
                    + ",\"timestamps_us\":" + p.getProperty("timestamps_us")
                    + ",\"sampled_image_crc32\":" + p.getProperty("sampled_image_crc32")
                    + ",\"frame_gaps_ns\":" + p.getProperty("frame_gaps_ns")
                    + ",\"pulse_gaps_ns\":" + p.getProperty("pulse_gaps_ns")
                    + ",\"gui_latency_ns\":" + p.getProperty("gui_latency_ns") + "}");
        }
        return "[" + String.join(",", output) + "]";
    }

    private static long[] values(Properties data, String key) {
        String list = data.getProperty(key);
        return java.util.Arrays.stream(list.substring(1, list.length() - 1).split(",\\s*"))
                .mapToLong(Long::parseLong).toArray();
    }

    private static long percentile(long[] data, double fraction) {
        java.util.Arrays.sort(data);
        return data[(int) Math.ceil((data.length - 1) * fraction)];
    }

    private static double medianElapsed(List<Run> runs) {
        long[] times = runs.stream().mapToLong(run -> Long.parseLong(run.data.getProperty("elapsed_ns"))).sorted().toArray();
        return times[(times.length - 1) / 2] / 2.0 + times[times.length / 2] / 2.0;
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

    private static String number(double number) { return String.format(Locale.ROOT, "%.6f", number); }
    private static String quote(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r") + "\"";
    }
    private record Run(Properties data) { }
    private record Config(int width, int height, int warmup, int frames, int rounds, int timeout) {
        static Config read() {
            return new Config(integer("width", 1920, 160, 3840), integer("height", 1080, 90, 2160),
                    integer("warmupFrames", 24, 3, 120), integer("frames", 48, 12, 240),
                    integer("rounds", 1, 1, 5), integer("timeoutSeconds", 90, 10, 600));
        }
        static int integer(String name, int fallback, int min, int max) {
            int value = Integer.parseInt(System.getProperty("guiComparison." + name, Integer.toString(fallback)));
            assertTrue(value >= min && value <= max, "Invalid guiComparison." + name);
            return value;
        }
    }
}
