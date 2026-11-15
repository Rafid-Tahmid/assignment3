/*
 * Starter code supplied for Adelaide University COMP3011 Assignment 2.
 * Students are free to modify this file for assessment purposes.
 * 
 * Authors:
 *   1. Simon Ratcliffe, in collaboration with GPT-5.6 Terra
 *   2. Rafid — a1933540
 *
 * Copyright 2026 Simon Ratcliffe
 *
 * Modified by Rafid: coordinate worker playback and clock-paced JavaFX presentation.
 */
package comp3011;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import org.bytedeco.javacv.FFmpegFrameGrabber;

import javafx.animation.AnimationTimer;
import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;

/**
 * JavaFX control and presentation for the worker pipeline.
 *
 * <p>Public controls and callbacks belong to JavaFX. Decoding, effect processing
 * and device output belong to PlaybackSession's workers. A single lifecycle
 * executor waits for old owners before starting another generation with the same
 * processor instances; it never joins on JavaFX. Only the current session is
 * polled, so retired generations cannot publish images into the view.</p>
 */
public class VideoPlayerModel {
    private static final long NO_SEEK_REQUEST = -1;
    private static final long FIVE_SECONDS_US = 5_000_000L;

    private final List<FrameProcessor> frameProcessors = new ArrayList<>();
    private final BiConsumer<Integer, Integer> videoSizeChangedHandler;
    private final Consumer<Image> frameReadyHandler;
    private final Consumer<String> statusChangedHandler;
    private final BiConsumer<Boolean, Boolean> playbackStateChangedHandler;
    private final Consumer<Boolean> audioOutputStateChangedHandler;
    private final ExecutorService lifecycle = Executors.newSingleThreadExecutor();
    private final AnimationTimer playbackTimer = new AnimationTimer() {
        @Override
        public void handle(long now) {
            pumpPlayback();
        }
    };

    private File videoFile;
    private PlaybackSession session;
    private long generation;
    private boolean playbackOpen;
    private boolean pauseRequested;
    private boolean audioOutputEnabled;
    private boolean sizeNotified;
    private boolean closed;
    private long currentTimestampUs;
    private long videoDurationUs = NO_SEEK_REQUEST;
    private int videoFrameDurationUs;
    private long logicalPlaybackBaseUs;
    private Long firstVideoTimestampUs;
    private long relativeSeekBaseUs = NO_SEEK_REQUEST;
    private int[] presentationPixels = new int[0];

    public VideoPlayerModel(boolean audioEnabled, List<EffectOption> effectOptions,
            BiConsumer<Integer, Integer> videoSizeChangedHandler, Consumer<Image> frameReadyHandler,
            Consumer<String> statusChangedHandler, BiConsumer<Boolean, Boolean> playbackStateChangedHandler,
            Consumer<Boolean> audioOutputStateChangedHandler) {
        audioOutputEnabled = audioEnabled;
        this.videoSizeChangedHandler = videoSizeChangedHandler;
        this.frameReadyHandler = frameReadyHandler;
        this.statusChangedHandler = statusChangedHandler;
        this.playbackStateChangedHandler = playbackStateChangedHandler;
        this.audioOutputStateChangedHandler = audioOutputStateChangedHandler;
        // Keep construction order and instance identity, including repeated effects.
        for (EffectOption option : effectOptions) {
            frameProcessors.add(option.createProcessor());
        }
    }

    public void play(File file) {
        if (closed) {
            return;
        }
        videoFile = file;
        videoDurationUs = NO_SEEK_REQUEST;
        videoFrameDurationUs = 0;
        // Seeking the same file must preserve the user's window size and position.
        sizeNotified = false;
        startPlayback(0, false, 0);
    }

    public void startOver() {
        if (videoFile != null && !closed) {
            seekTo(0);
        }
    }

    public void backFiveSeconds() {
        seekRelative(-FIVE_SECONDS_US);
    }

    public void forwardFiveSeconds() {
        seekRelative(FIVE_SECONDS_US);
    }

    public void togglePause() {
        if (closed) {
            return;
        }
        if (!playbackOpen) {
            if (videoFile != null) {
                startPlayback(displayableSeekTimestamp(currentTimestampUs), false, currentTimestampUs);
            }
            return;
        }
        pauseRequested = !pauseRequested;
        relativeSeekBaseUs = NO_SEEK_REQUEST;
        session.setPaused(pauseRequested);
        notifyPlaybackStateChanged();
    }

    public void toggleAudioOutput() {
        audioOutputEnabled = !audioOutputEnabled;
        if (session != null) {
            session.setEnabled(audioOutputEnabled);
        }
        audioOutputStateChangedHandler.accept(audioOutputEnabled);
    }

    public boolean isAudioOutputEnabled() {
        return audioOutputEnabled;
    }

    public void stopPlayback() {
        retireSession();
        currentTimestampUs = 0;
        relativeSeekBaseUs = NO_SEEK_REQUEST;
        pauseRequested = false;
        statusChangedHandler.accept("Stopped");
        frameReadyHandler.accept(null);
        notifyPlaybackStateChanged();
    }

    public void shutdown() {
        if (!closed) {
            closed = true;
            retireSession();
            // Let queued cleanup finish; native owners must close their own resources.
            lifecycle.shutdown();
        }
    }

    private void seekRelative(long offsetUs) {
        if (videoFile == null || closed) {
            return;
        }
        long base = relativeSeekBaseUs != NO_SEEK_REQUEST ? relativeSeekBaseUs : currentTimestampUs;
        seekTo(base + offsetUs);
    }

    private void seekTo(long timestampUs) {
        long logicalTimestampUs = clampSeekTimestamp(timestampUs);
        startPlayback(displayableSeekTimestamp(logicalTimestampUs), pauseRequested, logicalTimestampUs);
    }

    private void startPlayback(long startTimestampUs, boolean initiallyPaused, long logicalTimestampUs) {
        PlaybackSession previous = detachSession();
        pauseRequested = initiallyPaused;
        currentTimestampUs = logicalTimestampUs;
        logicalPlaybackBaseUs = logicalTimestampUs;
        relativeSeekBaseUs = logicalTimestampUs;
        firstVideoTimestampUs = null;
        PlaybackSession next = new PlaybackSession(videoFile, frameProcessors, ++generation,
                startTimestampUs, audioOutputEnabled, initiallyPaused);
        session = next;
        playbackOpen = true;
        statusChangedHandler.accept(videoFile.getName());
        lifecycle.execute(() -> replaceSession(previous, next));
        playbackTimer.start();
        notifyPlaybackStateChanged();
    }

    private void pumpPlayback() {
        PlaybackSession active = session;
        if (!playbackOpen || active == null) {
            return;
        }
        try {
            Throwable failure = active.failure();
            if (failure != null) {
                handlePlaybackError(failure);
                return;
            }
            FrameDecoder.MediaInfo media = active.mediaInfo();
            if (media != null) {
                videoDurationUs = media.durationUs();
            }
            InfoVideo video = active.videoInfo();
            if (video != null && !sizeNotified) {
                videoFrameDurationUs = video.frameDurationUs();
                sizeNotified = true;
                videoSizeChangedHandler.accept(video.imageWidth(), video.imageHeight());
            }
            try (FramePacket frame = active.pollFrame()) {
                if (frame != null) {
                    displayFrame(active, frame, video);
                }
            }
            if (active.isFinished()) {
                finishPlayback();
            }
        } catch (Exception e) {
            Throwable failure = active.failure();
            handlePlaybackError(failure == null ? e : failure);
        }
    }

    private void displayFrame(PlaybackSession active, FramePacket frame, InfoVideo video) {
        if (firstVideoTimestampUs == null) {
            firstVideoTimestampUs = frame.info().timestampUs();
        }
        currentTimestampUs = clampSeekTimestamp(logicalPlaybackBaseUs
                + Math.max(0, frame.info().timestampUs() - firstVideoTimestampUs));
        // Preserve the exact requested base after a paused seek, including at EOF.
        if (!pauseRequested) {
            relativeSeekBaseUs = NO_SEEK_REQUEST;
        }
        if (video != null && video.intFrameRate() > 0
                && frame.info().frameNumber() % video.intFrameRate() == 0) {
            long headroomUs = active.displayedHeadroomUs();
            System.out.printf("Frame headroom is %s%5dus\u001B[0m out of %dus spare.%n",
                    headroomUs < 0 ? "\u001B[31m" : "\u001B[32m", headroomUs, video.frameDurationUs());
        }
        int pixelCount = Math.multiplyExact(frame.frame().imageWidth, frame.frame().imageHeight);
        if (presentationPixels.length < pixelCount) {
            presentationPixels = new int[pixelCount];
        }
        frameReadyHandler.accept(copyImage(frame, presentationPixels));
    }

    static Image copyImage(FramePacket packet) {
        return copyImage(packet, new int[Math.multiplyExact(packet.frame().imageWidth, packet.frame().imageHeight)]);
    }

    // The model reuses argb; PixelWriter copies it into each image's independent storage.
    static Image copyImage(FramePacket packet, int[] argb) {
        var frame = packet.frame();
        ByteBuffer pixels = ((ByteBuffer) frame.image[0]).duplicate();
        pixels.clear();
        int destination = 0;
        for (int row = 0; row < frame.imageHeight; row++) {
            int index = row * frame.imageStride;
            for (int x = 0; x < frame.imageWidth; x++) {
                int blue = pixels.get(index++) & 255;
                int green = pixels.get(index++) & 255;
                int red = pixels.get(index++) & 255;
                argb[destination++] = 0xff000000 | (red << 16) | (green << 8) | blue;
            }
        }
        WritableImage image = new WritableImage(frame.imageWidth, frame.imageHeight);
        image.getPixelWriter().setPixels(0, 0, frame.imageWidth, frame.imageHeight,
                PixelFormat.getIntArgbPreInstance(), argb, 0, frame.imageWidth);
        return image;
    }

    private void finishPlayback() {
        long end = videoDurationUs != NO_SEEK_REQUEST ? videoDurationUs : currentTimestampUs;
        retireSession();
        pauseRequested = true;
        currentTimestampUs = end;
        relativeSeekBaseUs = end;
        statusChangedHandler.accept("Playback finished");
        notifyPlaybackStateChanged();
    }

    private void handlePlaybackError(Throwable failure) {
        failure.printStackTrace();
        retireSession();
        pauseRequested = false;
        statusChangedHandler.accept("Error: " + failure.getMessage());
        notifyPlaybackStateChanged();
    }

    private PlaybackSession detachSession() {
        playbackTimer.stop();
        playbackOpen = false;
        PlaybackSession previous = session;
        session = null;
        if (previous != null) {
            previous.requestStop();
        }
        return previous;
    }

    private void retireSession() {
        PlaybackSession previous = detachSession();
        if (previous != null) {
            lifecycle.execute(() -> awaitRetired(previous));
        }
    }

    static void replaceSession(PlaybackSession previous, PlaybackSession next) {
        try {
            awaitRetired(previous);
            // Native extraction must finish off JavaFX and outside cancellable decoder tasks.
            FFmpegFrameGrabber.tryLoad();
            // A rapid seek/stop may already have cancelled this queued generation.
            next.start();
        } catch (Exception | Error e) {
            next.failStartup(e);
        }
    }

    private static void awaitRetired(PlaybackSession previous) {
        if (previous == null) {
            return;
        }
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    if (previous.awaitStopped(250, TimeUnit.MILLISECONDS)) {
                        return;
                    }
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private long clampSeekTimestamp(long timestampUs) {
        long clamped = Math.max(0, timestampUs);
        return videoDurationUs == NO_SEEK_REQUEST ? clamped : Math.min(clamped, videoDurationUs);
    }

    private long displayableSeekTimestamp(long logicalTimestampUs) {
        if (videoDurationUs == NO_SEEK_REQUEST || logicalTimestampUs < videoDurationUs) {
            return logicalTimestampUs;
        }
        return Math.max(0, videoDurationUs - Math.max(1, videoFrameDurationUs));
    }

    private void notifyPlaybackStateChanged() {
        playbackStateChangedHandler.accept(playbackOpen, pauseRequested);
    }
}
