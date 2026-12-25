// Owns one run of the decoder, effects and audio, with its own playback clock.

/*
 * COMP3011 Assignment 2.
 * Author: Rafid — a1933540
 */
package comp3011;

import java.io.File;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * One generation of decoding, effects, audio and media time.
 * Queues transfer exclusive packet ownership; pollFrame transfers it to the model.
 * The session monitor protects controls and its held frame, never native work or joins.
 * Replacement must await termination before reusing the same processor instances.
 */
final class PlaybackSession {
    private final long generation;
    private final DecodedFramePipeline source;
    private final PlaybackClock clock;
    private final AudioOutputWorker audio;
    private final ExecutorService audioExecutor = Executors.newSingleThreadExecutor();
    private Future<Void> audioTask;
    private FramePacket pending;
    private boolean started;
    private boolean stopped;
    private boolean paused;
    private boolean enabled;
    private boolean timelineStarted;
    private boolean previewPending = true;
    private Long lastFrameEndUs;
    private Throwable startupFailure;
    private long pendingHeadroomUs;
    private long displayedHeadroomUs;

    PlaybackSession(File file, List<FrameProcessor> processors, long generation,
            long startTimestampUs, boolean enabled, boolean paused) {
        this(file, processors, generation, startTimestampUs, enabled, paused,
                new PlaybackClock(), AudioPlayer::new);
    }

    PlaybackSession(File file, List<FrameProcessor> processors, long generation,
            long startTimestampUs, boolean enabled, boolean paused,
            PlaybackClock clock, Supplier<AudioPlayer> outputFactory) {
        this.generation = generation;
        this.clock = clock;
        this.enabled = enabled;
        this.paused = paused;
        source = new DecodedFramePipeline(file, processors, generation, 1, true, startTimestampUs);
        clock.reset(startTimestampUs, true);
        audio = new AudioOutputWorker(source, clock, generation, enabled && !paused, outputFactory);
        audio.pause();
    }

    // Called by the lifecycle executor after the preceding session really stops.
    synchronized void start() {
        if (stopped) {
            return;
        }
        if (started) {
            throw new IllegalStateException("Session cannot be started again");
        }
        try {
            source.start();
            audioTask = audioExecutor.submit(audio);
            started = true;
        } catch (RuntimeException | Error e) {
            startupFailure = e;
            requestStop();
        }
    }

    synchronized FramePacket pollFrame() {
        if (!started || stopped) {
            return null;
        }
        if (pending == null) {
            pending = source.poll();
            if (pending != null && pending.generation() != generation) {
                pending.close();
                pending = null;
            }
            if (pending != null) {
                pendingHeadroomUs = pending.info().timestampUs() - clock.positionUs();
            }
        }
        if (!timelineStarted) {
            Long audioTimestamp = audio.firstTimestampUs();
            // Discarded sound must not start video deadlines before the first picture.
            boolean audioCanStart = enabled && !paused && audioTimestamp != null;
            if (pending != null || audioCanStart) {
                long origin = pending == null ? audioTimestamp : pending.info().timestampUs();
                if (audioCanStart) {
                    origin = Math.min(origin, audioTimestamp);
                }
                clock.reset(origin, true);
                timelineStarted = true;
                audio.setEnabled(enabled);
                if (!paused) {
                    audio.resume();
                }
                if (pending != null) {
                    pendingHeadroomUs = pending.info().timestampUs() - origin;
                }
            }
        }
        if (pending == null || (paused ? !previewPending : !clock.isDue(pending.info().timestampUs(), 0))) {
            return null;
        }
        FramePacket result = pending;
        pending = null;
        previewPending = false;
        displayedHeadroomUs = pendingHeadroomUs;
        InfoVideo info = source.videoInfo();
        lastFrameEndUs = result.info().timestampUs() + Math.max(0, info.frameDurationUs());
        return result;
    }

    synchronized void setPaused(boolean paused) {
        this.paused = paused;
        // Before a paused preview, draining audio lets the decoder reach its first image.
        audio.setEnabled(enabled && (!paused || timelineStarted));
        if (paused || !timelineStarted) {
            audio.pause();
        } else {
            audio.resume();
        }
    }

    synchronized void setEnabled(boolean enabled) {
        this.enabled = enabled;
        audio.setEnabled(enabled && (!paused || timelineStarted));
    }

    synchronized boolean isFinished() {
        return started && !stopped && (!paused || previewPending) && pending == null && source.isFinished()
                && audio.isFinished() && (lastFrameEndUs == null || clock.isDue(lastFrameEndUs, 0));
    }

    FrameDecoder.MediaInfo mediaInfo() {
        return source.mediaInfo();
    }

    InfoVideo videoInfo() {
        return source.videoInfo();
    }

    synchronized long displayedHeadroomUs() {
        return displayedHeadroomUs;
    }

    synchronized Throwable failure() {
        if (startupFailure != null) {
            return startupFailure;
        }
        Throwable cause = source.failure();
        if (cause != null) {
            return cause;
        }
        if (audio.failure() != null) {
            return audio.failure();
        }
        if (!stopped && audioTask != null && audioTask.isDone() && !audio.isFinished()) {
            try {
                audioTask.get(); // Already done; this does not wait on the GUI thread.
                return new IllegalStateException("Audio worker ended before completion");
            } catch (ExecutionException e) {
                return e.getCause();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return e;
            }
        }
        return null;
    }

    synchronized void failStartup(Throwable cause) {
        startupFailure = cause;
        requestStop();
    }

    synchronized void requestStop() {
        stopped = true;
        if (pending != null) {
            pending.close();
            pending = null;
        }
        audio.requestStop();
        audioExecutor.shutdownNow();
    }

    // Never call on JavaFX or an owner worker. A timeout forbids processor reuse.
    boolean awaitStopped(long timeout, TimeUnit unit) throws InterruptedException {
        long timeoutNs = unit.toNanos(timeout);
        long begin = System.nanoTime();
        if (!source.awaitStopped(timeoutNs, TimeUnit.NANOSECONDS)) {
            return false;
        }
        long remaining = Math.max(0, timeoutNs - (System.nanoTime() - begin));
        return audioExecutor.awaitTermination(remaining, TimeUnit.NANOSECONDS);
    }
}
