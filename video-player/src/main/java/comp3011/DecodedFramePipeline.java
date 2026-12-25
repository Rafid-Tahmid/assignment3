// Runs the decoder and effects together and hands off their queued output.

/*
 * COMP3011 Assignment 2.
 * Author: Rafid — a1933540
 */
package comp3011;

import java.io.File;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Owns one decoding run. The caller closes video packets returned by poll(). */
public final class DecodedFramePipeline {
    // Covers the measured half-second AAC burst without enlarging video queues.
    private static final int MIN_AUDIO_QUEUE_CAPACITY = 32;

    private final List<FrameProcessor> processors;
    private final int capacity;
    private final BlockingQueue<FramePacket> decoded;
    private final BlockingQueue<AudioPacket> audio;
    private final FrameDecoder decoder;
    private final ExecutorService workers;

    private FramePipeline pipeline;
    private InfoVideo videoInfo;
    private Throwable failure;
    private boolean started;
    private boolean stopRequested;
    private boolean decoderFinished;
    private boolean inputEnded;
    private long forwardedCount;
    private long receivedCount;

    public DecodedFramePipeline(File file, List<FrameProcessor> processors,
            long generation, int capacity) {
        this(file, processors, generation, capacity, false);
    }

    // Audio capture requires a consumer draining both outputs from startup.
    public DecodedFramePipeline(File file, List<FrameProcessor> processors,
            long generation, int capacity, boolean captureAudio) {
        this(file, processors, generation, capacity, captureAudio, 0);
    }

    public DecodedFramePipeline(File file, List<FrameProcessor> processors,
            long generation, int capacity, boolean captureAudio, long startTimestampUs) {
        Objects.requireNonNull(file, "file");
        this.processors = List.copyOf(processors);
        if (capacity < 1) {
            throw new IllegalArgumentException("Queue capacity must be positive");
        }
        this.capacity = capacity;
        decoded = new ArrayBlockingQueue<>(capacity);
        audio = captureAudio ? new ArrayBlockingQueue<>(Math.max(capacity, MIN_AUDIO_QUEUE_CAPACITY)) : null;
        decoder = new FrameDecoder(file, generation, decoded, audio, startTimestampUs);
        workers = Executors.newFixedThreadPool(2);
    }

    public synchronized void start() {
        if (started || stopRequested) {
            throw new IllegalStateException("Decoded pipeline cannot be started again");
        }
        started = true;
        try {
            workers.execute(() -> runTask(this::decode));
            workers.execute(() -> runTask(this::forward));
        } catch (RuntimeException | Error e) {
            reportFailure(e);
            throw e;
        }
    }

    public synchronized InfoVideo videoInfo() {
        return videoInfo;
    }

    public FrameDecoder.MediaInfo mediaInfo() {
        return decoder.mediaInfo();
    }

    public synchronized FramePacket poll() {
        checkRunning();
        FramePacket packet;
        try {
            packet = pipeline == null ? null : pipeline.poll();
        } catch (RuntimeException | Error e) {
            // A stage can fail between the state check and the queue read.
            reportFailure(e);
            throw e;
        }
        if (packet != null) {
            receivedCount++;
        }
        return packet;
    }

    public synchronized boolean inputEnded() {
        return inputEnded;
    }

    public synchronized AudioPacket pollAudio() {
        checkRunning();
        return audio == null ? null : audio.poll();
    }

    // Returned packets may still be waiting for display or caller cleanup.
    public synchronized boolean isFinished() {
        checkRunning();
        return inputEnded && forwardedCount == receivedCount && (audio == null || audio.isEmpty());
    }

    public synchronized Throwable failure() {
        if (failure == null && !stopRequested && pipeline != null) {
            Throwable cause = pipeline.failure();
            if (cause != null) {
                reportFailure(cause);
            }
        }
        return failure;
    }

    public synchronized void requestStop() {
        if (!stopRequested) {
            stopRequested = true;
            if (pipeline != null) {
                pipeline.requestStop();
            }
            workers.shutdownNow();
        }
    }

    // Call off the GUI and worker threads. A timeout leaves queued packets intact.
    public boolean awaitStopped(long timeout, TimeUnit unit) throws InterruptedException {
        Objects.requireNonNull(unit, "unit");
        synchronized (this) {
            if (!stopRequested) {
                throw new IllegalStateException("Request stop before waiting");
            }
        }
        long remainingNs = unit.toNanos(timeout);
        long startNs = System.nanoTime();
        if (!workers.awaitTermination(remainingNs, TimeUnit.NANOSECONDS)) {
            return false;
        }
        remainingNs = Math.max(0, remainingNs - (System.nanoTime() - startNs));

        FramePipeline active;
        synchronized (this) {
            active = pipeline;
        }
        if (active != null && !active.awaitStopped(remainingNs, TimeUnit.NANOSECONDS)) {
            return false;
        }
        synchronized (this) {
            FramePacket packet;
            while ((packet = decoded.poll()) != null) {
                packet.close();
            }
            if (audio != null) {
                audio.clear();
            }
        }
        return true;
    }

    private Void decode() throws Exception {
        decoder.call();
        synchronized (this) {
            if (!stopRequested) {
                if (!decoder.inputEnded()) {
                    throw new IllegalStateException("Decoder ended before EOF");
                }
                decoderFinished = true;
            }
        }
        return null;
    }

    private Void forward() throws Exception {
        while (true) {
            FramePacket packet = decoded.poll(20, TimeUnit.MILLISECONDS);
            if (packet == null) {
                synchronized (this) {
                    checkRunning();
                    if (decoderFinished && decoded.isEmpty()) {
                        inputEnded = true;
                        workers.shutdown();
                        return null;
                    }
                }
                continue;
            }

            boolean forwarded = false;
            try {
                FramePipeline active;
                synchronized (this) {
                    checkRunning();
                    if (pipeline == null) {
                        videoInfo = Objects.requireNonNull(decoder.videoInfo(), "videoInfo");
                        pipeline = new FramePipeline(processors, videoInfo, capacity);
                        pipeline.start();
                    }
                    active = pipeline;
                }

                // Stop must be able to acquire our lock while this waits for space.
                active.put(packet);
                forwarded = true;
                synchronized (this) {
                    forwardedCount++;
                }
            } finally {
                if (!forwarded) {
                    packet.close();
                }
            }
        }
    }

    private void runTask(Callable<Void> task) {
        try {
            task.call();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            reportFailure(e);
        } catch (Exception e) {
            reportFailure(e);
        } catch (Error e) {
            reportFailure(e);
            throw e;
        }
    }

    private synchronized void reportFailure(Throwable cause) {
        if (!stopRequested) {
            Throwable processingFailure = pipeline == null ? null : pipeline.failure();
            failure = processingFailure == null ? cause : processingFailure;
            requestStop();
        }
    }

    // Called while holding our lock; pipeline methods never call back into this class.
    private void checkRunning() {
        Throwable cause = failure();
        if (cause != null) {
            throw new IllegalStateException("Decoded pipeline failed", cause);
        }
        if (!started || stopRequested) {
            throw new IllegalStateException("Decoded pipeline is not running");
        }
    }
}
