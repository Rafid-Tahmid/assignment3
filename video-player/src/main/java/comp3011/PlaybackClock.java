// Shared media clock that keeps audio and video on the same timeline.

/*
 * COMP3011 Assignment 2.
 * Author: Rafid — a1933540
 */
package comp3011;

import java.util.Objects;
import java.util.function.LongSupplier;

/** Shared media time for audio and video; all positions are in microseconds. */
public final class PlaybackClock {
    private final LongSupplier nanoTime;
    private boolean started;
    private boolean paused;
    private long mediaOriginUs;
    private long timeOriginNs;
    private long pauseStartedNs;

    public PlaybackClock() {
        this(System::nanoTime);
    }

    PlaybackClock(LongSupplier nanoTime) {
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
    }

    public synchronized void reset(long mediaTimestampUs, boolean initiallyPaused) {
        long now = nanoTime.getAsLong();
        mediaOriginUs = mediaTimestampUs;
        timeOriginNs = now;
        pauseStartedNs = now;
        paused = initiallyPaused;
        started = true;
    }

    public synchronized long positionUs() {
        checkStarted();
        long now = paused ? pauseStartedNs : nanoTime.getAsLong();
        return Math.addExact(mediaOriginUs, (now - timeOriginNs) / 1_000L);
    }

    public synchronized void pause() {
        checkStarted();
        if (!paused) {
            pauseStartedNs = nanoTime.getAsLong();
            paused = true;
        }
    }

    public synchronized void resume() {
        checkStarted();
        if (paused) {
            // Move the time origin, preserving elapsed fractions of a microsecond.
            timeOriginNs += nanoTime.getAsLong() - pauseStartedNs;
            paused = false;
        }
    }

    public synchronized boolean isDue(long timestampUs, long leadUs) {
        if (leadUs < 0) {
            throw new IllegalArgumentException("Playback lead must not be negative");
        }
        if (!started || paused) {
            return false;
        }
        long position = positionUs();
        long latest = position > Long.MAX_VALUE - leadUs ? Long.MAX_VALUE : position + leadUs;
        return timestampUs <= latest;
    }

    private void checkStarted() {
        if (!started) {
            throw new IllegalStateException("Reset the playback clock before use");
        }
    }
}
