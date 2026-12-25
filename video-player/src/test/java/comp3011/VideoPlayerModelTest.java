// Checks that seeking and paused redraws keep the right image and window size.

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
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.GraphicsEnvironment;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javafx.application.Platform;
import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import org.bytedeco.javacv.FFmpegFrameGrabber;
import org.bytedeco.javacv.FFmpegFrameRecorder;
import org.bytedeco.javacv.Frame;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VideoPlayerModelTest {
    private static boolean ownsToolkit;

    @BeforeAll
    static void startJavaFX() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless(), "The real JavaFX timer needs a display");
        // Native loading must finish before cancellable playback starts.
        FFmpegFrameGrabber.tryLoad();
        FFmpegFrameRecorder.tryLoad();
        CountDownLatch ready = new CountDownLatch(1);
        try {
            Platform.startup(ready::countDown);
            ownsToolkit = true;
        } catch (IllegalStateException alreadyStarted) {
            Platform.runLater(ready::countDown);
        }
        assertTrue(ready.await(10, SECONDS), "JavaFX did not start");
    }

    @AfterAll
    static void stopJavaFX() {
        if (ownsToolkit) {
            Platform.exit();
        }
    }

    @TempDir Path directory;
    private final AtomicInteger images = new AtomicInteger();
    private final AtomicReference<String> status = new AtomicReference<>("");
    private final List<List<Integer>> sizes = new CopyOnWriteArrayList<>();

    @Test
    void seekingKeepsTheWindowSizeUntilAnotherFileIsOpened() throws Exception {
        Path first = video("first.avi", 32, 24, 720);
        Path second = video("second.avi", 48, 16, 720);
        VideoPlayerModel model = onJavaFX(() -> new VideoPlayerModel(false, List.of(),
                (width, height) -> sizes.add(List.of(width, height)),
                image -> { if (image != null) images.incrementAndGet(); },
                status::set, (playing, paused) -> {}, enabled -> {}));
        try {
            nextImage(() -> model.play(first.toFile()));
            assertEquals(List.of(List.of(32, 24)), sizes);

            // Reopening decoder generations must not resize or reposition the window.
            nextImage(model::forwardFiveSeconds);
            nextImage(model::forwardFiveSeconds);
            nextImage(model::backFiveSeconds);
            assertEquals(1, sizes.size(), "Playing seeks reannounced the video size");

            onJavaFX(() -> { model.togglePause(); return null; });
            nextImage(model::forwardFiveSeconds);
            nextImage(model::backFiveSeconds);
            nextImage(() -> {
                model.forwardFiveSeconds();
                model.forwardFiveSeconds();
                model.backFiveSeconds();
            });
            nextImage(model::startOver);
            assertEquals(1, sizes.size(), "Paused or rapid seeks reannounced the video size");

            nextImage(() -> { model.stopPlayback(); model.togglePause(); });
            assertEquals(1, sizes.size(), "Restarting the same file resized the window");

            nextImage(() -> model.play(second.toFile()));
            assertEquals(List.of(List.of(32, 24), List.of(48, 16)), sizes,
                    "Opening another file must announce its dimensions");
        } finally {
            shutdown(model);
        }
    }

    @Test
    void togglingSubtitlesRedrawsTheSamePausedFrame() throws Exception {
        Path clip = video("pause.avi", 160, 90, 120);
        AtomicReference<Image> displayed = new AtomicReference<>();
        VideoPlayerModel model = onJavaFX(() -> new VideoPlayerModel(false, List.of(),
                (width, height) -> {}, image -> {
                    if (image != null) {
                        displayed.set(image);
                        images.incrementAndGet();
                    }
                }, status::set, (playing, paused) -> {}, enabled -> {}));
        var timelineField = VideoPlayerModel.class.getDeclaredField("subtitleTimeline");
        timelineField.setAccessible(true);

        try {
            nextImage(() -> model.play(clip.toFile()));
            onJavaFX(() -> {
                model.togglePause();
                int[] clean = pixels(displayed.get());
                SubtitleTimeline timeline = (SubtitleTimeline) timelineField.get(model);
                timeline.storeChunk(0, List.of(new SubtitleCue(0, 5_000_000, "CC")));

                model.setSubtitlesEnabled(true);
                int[] withSubtitle = pixels(displayed.get());
                assertFalse(Arrays.equals(clean, withSubtitle), "Enabling must draw on the paused frame");

                model.setSubtitlesEnabled(false);
                assertArrayEquals(clean, pixels(displayed.get()), "Disabling must restore the original frame");

                model.setSubtitlesEnabled(true);
                assertArrayEquals(withSubtitle, pixels(displayed.get()), "The same paused frame must be redrawn");
                return null;
            });
        } finally {
            shutdown(model);
        }
    }

    @Test
    void changingEffectsRedrawsThePausedVideoNearItsCurrentPosition() throws Exception {
        Path clip = video("effects.avi", 160, 90, 240);
        AtomicReference<Image> displayed = new AtomicReference<>();
        AtomicReference<Boolean> paused = new AtomicReference<>();
        VideoPlayerModel model = onJavaFX(() -> new VideoPlayerModel(false, List.of(),
                (width, height) -> {}, image -> {
                    if (image != null) {
                        displayed.set(image);
                        images.incrementAndGet();
                    }
                }, status::set, (playing, isPaused) -> paused.set(isPaused), enabled -> {}));
        var timestamp = VideoPlayerModel.class.getDeclaredField("presentedTimestampUs");
        timestamp.setAccessible(true);

        try {
            nextImage(() -> model.play(clip.toFile()));
            nextImage(() -> {
                model.togglePause();
                model.forwardFiveSeconds();
            });
            long seekPosition = onJavaFX(() -> timestamp.getLong(model));
            assertTrue(seekPosition > 4_000_000L);
            nextImage(() -> model.setEffectOptions(List.of(EffectOption.NUMBER)));
            onJavaFX(() -> {
                assertEquals(Boolean.TRUE, paused.get());
                assertEquals(seekPosition, timestamp.getLong(model), 100_000);
                assertTrue(Arrays.stream(pixels(displayed.get())).anyMatch(pixel -> pixel == 0xffffffff));
                return null;
            });

            nextImage(() -> model.setEffectOptions(List.of()));
            onJavaFX(() -> {
                assertEquals(Boolean.TRUE, paused.get());
                assertFalse(Arrays.stream(pixels(displayed.get())).anyMatch(pixel -> pixel == 0xffffffff));
                return null;
            });
        } finally {
            shutdown(model);
        }
    }

    private static int[] pixels(Image image) {
        int width = (int) image.getWidth();
        int height = (int) image.getHeight();
        int[] pixels = new int[width * height];
        image.getPixelReader().getPixels(0, 0, width, height, PixelFormat.getIntArgbInstance(), pixels, 0, width);
        return pixels;
    }

    private static void shutdown(VideoPlayerModel model) throws Exception {
        onJavaFX(() -> { model.shutdown(); return null; });
        // Wait for native owners before JUnit deletes their input files on Windows.
        var field = VideoPlayerModel.class.getDeclaredField("lifecycle");
        field.setAccessible(true);
        assertTrue(((ExecutorService) field.get(model)).awaitTermination(10, SECONDS));
    }

    private void nextImage(Runnable action) throws Exception {
        int before = onJavaFX(() -> {
            int count = images.get();
            action.run();
            return count;
        });
        long deadline = System.nanoTime() + SECONDS.toNanos(10);
        while (images.get() <= before) {
            assertFalse(status.get().startsWith("Error:"), status.get());
            assertTrue(System.nanoTime() < deadline, "No image after control action: " + status.get());
            Thread.sleep(5);
        }
    }

    private static <T> T onJavaFX(Callable<T> action) throws Exception {
        FutureTask<T> result = new FutureTask<>(action);
        Platform.runLater(result);
        return result.get(10, SECONDS);
    }

    private Path video(String name, int width, int height, int frameCount) throws Exception {
        Path file = directory.resolve(name);
        try (FFmpegFrameRecorder recorder = new FFmpegFrameRecorder(file.toFile(), width, height);
                Frame frame = new Frame(width, height, Frame.DEPTH_UBYTE, 3)) {
            recorder.setFormat("avi");
            recorder.setFrameRate(24);
            recorder.setVideoCodec(AV_CODEC_ID_RAWVIDEO);
            recorder.setPixelFormat(AV_PIX_FMT_BGR24);
            recorder.start();
            ByteBuffer pixels = (ByteBuffer) frame.image[0];
            for (int number = 0; number < frameCount; number++) {
                for (int i = 0; i < pixels.capacity(); i++) {
                    pixels.put(i, (byte) number);
                }
                recorder.record(frame);
            }
        }
        return file;
    }
}
