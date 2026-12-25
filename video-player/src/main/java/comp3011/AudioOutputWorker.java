// Feeds queued audio to the sound device at the right playback time.

/*
 * COMP3011 Assignment 2.
 * Author: Rafid — a1933540
 */
package comp3011;

import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.function.Supplier;

/** Submit once. Only this worker accesses its sound device. */
public final class AudioOutputWorker implements Callable<Void> {
    private static final long AUDIO_LEAD_US = 30_000;

    private final DecodedFramePipeline source;
    private final PlaybackClock clock;
    private final long generation;
    private final Supplier<AudioPlayer> outputFactory;
    private boolean enabled;
    private boolean paused;
    private boolean started;
    private long muteVersion;
    private Thread worker;
    private volatile boolean stopRequested;
    private volatile boolean finished;
    private volatile Throwable failure;
    private volatile Long firstTimestampUs;

    public AudioOutputWorker(DecodedFramePipeline source, PlaybackClock clock,
            long generation, boolean enabled) {
        this(source, clock, generation, enabled, AudioPlayer::new);
    }

    AudioOutputWorker(DecodedFramePipeline source, PlaybackClock clock, long generation,
            boolean enabled, Supplier<AudioPlayer> outputFactory) {
        this.source = Objects.requireNonNull(source, "source");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.generation = generation;
        this.enabled = enabled;
        this.outputFactory = Objects.requireNonNull(outputFactory, "outputFactory");
    }

    public synchronized void pause() {
        clock.pause();
        paused = true;
        notifyAll();
    }

    public synchronized void resume() {
        clock.resume();
        paused = false;
        notifyAll();
    }

    public synchronized void setEnabled(boolean enabled) {
        if (this.enabled != enabled) {
            this.enabled = enabled;
            muteVersion++;
            notifyAll();
        }
    }

    public synchronized void requestStop() {
        stopRequested = true;
        source.requestStop();
        if (worker != null) {
            worker.interrupt();
        }
        notifyAll();
    }

    public Long firstTimestampUs() {
        return firstTimestampUs;
    }

    public boolean isFinished() {
        return finished;
    }

    public Throwable failure() {
        return failure;
    }

    @Override
    public Void call() throws Exception {
        synchronized (this) {
            if (started) {
                throw new IllegalStateException("Audio worker cannot be started again");
            }
            started = true;
            if (stopRequested) {
                return null;
            }
            worker = Thread.currentThread();
        }

        boolean drained = false;
        try (AudioPlayer output = Objects.requireNonNull(outputFactory.get(), "output")) {
            AudioPacket pending = null;
            int offset = 0;
            int rate = 0;
            int channels = 0;
            long appliedMute = 0;
            boolean devicePaused = false;
            boolean trimPastAudio = false;

            while (!Thread.currentThread().isInterrupted() && !stopRequested) {
                Controls controls = controls();
                if (controls.muteVersion() != appliedMute) {
                    output.flush();
                    pending = null;
                    offset = 0;
                    trimPastAudio = true;
                    appliedMute = controls.muteVersion();
                }
                if (devicePaused != controls.paused()) {
                    if (controls.paused()) {
                        output.pause();
                    } else {
                        output.resume();
                    }
                    devicePaused = controls.paused();
                }
                if (pending == null) {
                    pending = source.pollAudio();
                    offset = 0;
                }
                if (pending == null) {
                    if (source.isFinished() && output.isDrained()) {
                        drained = true;
                        break;
                    }
                    waitForWork();
                    continue;
                }
                if (pending.generation() != generation) {
                    pending = null;
                    continue;
                }
                if (rate != pending.sampleRate() || channels != pending.channels()) {
                    if (rate != 0) {
                        output.close();
                    }
                    output.open(pending.sampleRate(), pending.channels());
                    rate = pending.sampleRate();
                    channels = pending.channels();
                    if (devicePaused) {
                        output.pause();
                    }
                }
                if (firstTimestampUs == null) {
                    firstTimestampUs = pending.timestampUs();
                }
                if (!controls.enabled()) {
                    pending = null;
                    continue;
                }
                int frameSize = channels * Short.BYTES;
                long timestamp = pending.timestampUs() + (offset / frameSize) * 1_000_000L / rate;
                if (controls.paused() || !clock.isDue(timestamp, AUDIO_LEAD_US)) {
                    waitForWork();
                    continue;
                }
                if (trimPastAudio) {
                    long lateUs = Math.max(0, clock.positionUs() - pending.timestampUs());
                    long skipFrames = (lateUs * rate + 999_999L) / 1_000_000L;
                    if (skipFrames >= pending.samples().length / frameSize) {
                        pending = null;
                        continue;
                    }
                    offset = Math.max(offset, (int) skipFrames * frameSize);
                    trimPastAudio = false;
                }
                int sliceBytes = Math.max(1, rate / 100) * frameSize;
                int requested = Math.min(sliceBytes, pending.samples().length - offset);
                int written = output.write(pending.samples(), offset, requested);
                if (written < 0 || written > requested || written % frameSize != 0) {
                    throw new IllegalStateException("Audio device returned an invalid byte count");
                }
                offset += written;
                if (offset == pending.samples().length) {
                    pending = null;
                } else if (written == 0) {
                    waitForWork();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            if (!stopRequested) {
                recordFailure(e);
                throw e;
            }
        } catch (Error e) {
            recordFailure(e);
            throw e;
        } finally {
            if (!drained) {
                source.requestStop();
            }
            synchronized (this) {
                worker = null;
                finished = drained && failure == null && !stopRequested;
            }
        }
        return null;
    }

    private void recordFailure(Throwable cause) {
        Throwable sourceFailure = source.failure();
        failure = sourceFailure == null ? cause : sourceFailure;
        source.requestStop();
    }

    private synchronized Controls controls() {
        return new Controls(enabled, paused, muteVersion);
    }

    private synchronized void waitForWork() throws InterruptedException {
        if (!stopRequested) {
            wait(2L);
        }
    }

    private record Controls(boolean enabled, boolean paused, long muteVersion) {
    }
}
