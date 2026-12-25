// Runs one player version for the GUI comparison and collects timing and frame samples.

// OpenAI Codex assisted with testing this project.

/*
 * COMP3011 Assignment 2.
 * Author: Rafid — a1933540
 */
package comp3011;

import comp3011.baseline.SingleThreadVideoPlayerModel;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.zip.CRC32;
import javafx.animation.AnimationTimer;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Bounds;
import javafx.scene.Scene;
import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.bytedeco.javacv.FFmpegFrameGrabber;

/** One real-window comparison run. The integration test launches a fresh JVM per run. */
public final class GuiPlaybackProbe {
    private final CompletableFuture<Void> finished = new CompletableFuture<>();
    private final List<Long> gaps = new ArrayList<>();
    private final List<Long> pulses = new ArrayList<>();
    private final List<Long> latencies = new ArrayList<>();
    private final List<Long> timestamps = new ArrayList<>();
    private final List<Long> hashes = new ArrayList<>();
    private Object model;
    private Runnable play;
    private Runnable shutdown;
    private Stage stage;
    private VideoPlayerView view;
    private AnimationTimer pulseTimer;
    private int warmup, lastFrame, count, resizeRequests;
    private long launched, firstImage, started, ended, previousImage, previousPulse;

    public static void main(String[] args) throws Exception {
        new GuiPlaybackProbe().run(args);
    }

    private void run(String[] args) throws Exception {
        warmup = Integer.parseInt(args[3]);
        lastFrame = warmup + Integer.parseInt(args[4]);
        int timeout = Integer.parseInt(args[5]);
        Path result = Path.of(args[6]);
        // Complete native extraction before any cancellable model work.
        FFmpegFrameGrabber.tryLoad();
        CompletableFuture<Void> ready = new CompletableFuture<>();
        Platform.startup(() -> {
            Thread.currentThread().setUncaughtExceptionHandler(
                    (thread, failure) -> finished.completeExceptionally(failure));
            Platform.setImplicitExit(false);
            ready.complete(null);
        });
        ready.get(15, TimeUnit.SECONDS);
        var scheduler = Executors.newSingleThreadScheduledExecutor();
        AtomicBoolean pending = new AtomicBoolean();
        try {
            onJavaFX(() -> open(args[0], new File(args[1]), args[2]));
            scheduler.scheduleAtFixedRate(() -> {
                if (!pending.compareAndSet(false, true)) return;
                long submitted = System.nanoTime();
                Platform.runLater(() -> {
                    pending.set(false);
                    if (started == 0 || ended != 0) return;
                    latencies.add(System.nanoTime() - submitted);
                    resizeRequests++;
                    stage.setWidth(resizeRequests % 2 == 0 ? 720 : 680);
                    stage.setHeight(resizeRequests % 2 == 0 ? 460 : 430);
                });
            }, 100, 100, TimeUnit.MILLISECONDS);
            finished.get(timeout, TimeUnit.SECONDS);
            onJavaFX(() -> {
                stage.getScene().getRoot().applyCss();
                stage.getScene().getRoot().layout();
                Bounds controls = view.getForwardFiveButton().localToScene(
                        view.getForwardFiveButton().getBoundsInLocal());
                require(view.getForwardFiveButton().isVisible() && controls.getMinX() >= 0
                        && controls.getMaxX() <= stage.getScene().getWidth() && controls.getMinY() >= 0
                        && controls.getMaxY() <= stage.getScene().getHeight(), "Controls outside resized scene");
            });
        } finally {
            scheduler.shutdownNow();
            onJavaFX(() -> {
                if (shutdown != null) shutdown.run();
                if (pulseTimer != null) pulseTimer.stop();
                if (stage != null) stage.close();
            });
            try {
                if (model instanceof VideoPlayerModel) {
                    var field = VideoPlayerModel.class.getDeclaredField("lifecycle");
                    field.setAccessible(true);
                    require(((ExecutorService) field.get(model)).awaitTermination(15, TimeUnit.SECONDS),
                            "Worker owners did not terminate");
                }
            } finally {
                Platform.exit();
            }
        }
        require(timestamps.size() == lastFrame, "Missing callbacks");
        require(!latencies.isEmpty() && resizeRequests > 0, "No GUI resize/heartbeat measured");
        Properties data = new Properties();
        data.setProperty("variant", args[0]);
        data.setProperty("effects", args[2]);
        data.setProperty("elapsed_ns", Long.toString(ended - started));
        data.setProperty("first_image_ns", Long.toString(firstImage - launched));
        data.setProperty("measured_intervals", Integer.toString(lastFrame - warmup));
        data.setProperty("timestamps_us", timestamps.toString());
        data.setProperty("sampled_image_crc32", hashes.toString());
        data.setProperty("frame_gaps_ns", gaps.toString());
        data.setProperty("pulse_gaps_ns", pulses.toString());
        data.setProperty("gui_latency_ns", latencies.toString());
        data.setProperty("resize_requests", Integer.toString(resizeRequests));
        data.setProperty("available_processors", Integer.toString(Runtime.getRuntime().availableProcessors()));
        try (var output = Files.newOutputStream(result)) {
            data.store(output, "Real-window playback; callbacks are not independent screen capture");
        }
    }

    private void open(String variant, File file, String options) {
        view = new VideoPlayerView();
        stage = new Stage();
        stage.setTitle("GUI load comparison: " + variant + " / " + options.length() + " effects");
        stage.setScene(new Scene(view.getRoot(), 720, 430));
        view.setVideoDisplaySize(640, 360);
        stage.show();
        List<EffectOption> effects = options.chars().mapToObj(c -> EffectOption.fromShortOption((char) c)).toList();
        Consumer<String> status = text -> {
            view.setStatus(text);
            if (text.startsWith("Error:") || (text.equals("Playback finished") && ended == 0)) {
                finished.completeExceptionally(new IllegalStateException(text));
            }
        };
        BiConsumer<Boolean, Boolean> state = (playing, paused) -> {
            view.setPlaybackControlsDisabled(!playing);
            if (playing && !paused) view.showPauseAction(); else view.showPlayAction();
        };
        if (variant.equals("original")) {
            var original = new SingleThreadVideoPlayerModel(false, effects,
                    (w, h) -> {}, this::imageReady, status, state, view::showAudioEnabled);
            model = original;
            play = () -> original.play(file);
            shutdown = original::shutdown;
        } else {
            require(variant.equals("worker"), "Unknown comparison variant");
            var worker = new VideoPlayerModel(false, effects,
                    (w, h) -> {}, this::imageReady, status, state, view::showAudioEnabled);
            model = worker;
            play = () -> worker.play(file);
            shutdown = worker::shutdown;
        }
        pulseTimer = new AnimationTimer() {
            @Override public void handle(long now) {
                long time = System.nanoTime();
                if (started != 0 && ended == 0 && previousPulse != 0) pulses.add(time - previousPulse);
                previousPulse = time;
            }
        };
        pulseTimer.start();
        launched = System.nanoTime();
        play.run();
    }

    private void imageReady(Image image) {
        try {
            require(Platform.isFxApplicationThread(), "Image callback outside JavaFX");
            view.setImage(image);
            if (image == null || count >= lastFrame) return;
            long now = System.nanoTime();
            count++;
            if (firstImage == 0) firstImage = now;
            var position = model.getClass().getDeclaredField("currentTimestampUs");
            position.setAccessible(true);
            long timestamp = position.getLong(model);
            // Generated lossless input has one frame per 1/24 second, without seeks.
            long expected = Math.round((count - 1) * 1_000_000.0 / 24);
            require(Math.abs(expected - timestamp) <= 2, "Skipped or reordered video timestamp: " + timestamp);
            timestamps.add(timestamp);
            if (started != 0 && ended == 0) gaps.add(now - previousImage);
            previousImage = now;
            if (count == warmup) started = now;
            if (count == lastFrame) ended = now;
            // Full-image samples are outside the timed interval to avoid timing the checksum.
            if (count <= 2 || count == lastFrame) hashes.add(imageHash(image));
            if (count == lastFrame) {
                PauseTransition paint = new PauseTransition(Duration.millis(200));
                paint.setOnFinished(event -> finished.complete(null));
                paint.play();
            }
        } catch (Throwable failure) {
            finished.completeExceptionally(failure);
        }
    }

    private static long imageHash(Image image) {
        int width = (int) image.getWidth(), height = (int) image.getHeight();
        byte[] pixels = new byte[Math.multiplyExact(Math.multiplyExact(width, height), 4)];
        image.getPixelReader().getPixels(0, 0, width, height,
                PixelFormat.getByteBgraPreInstance(), pixels, 0, width * 4);
        CRC32 crc = new CRC32();
        crc.update(pixels);
        return crc.getValue();
    }

    private static void onJavaFX(Runnable action) throws Exception {
        FutureTask<Void> task = new FutureTask<>(action, null);
        Platform.runLater(task);
        task.get(15, TimeUnit.SECONDS);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
