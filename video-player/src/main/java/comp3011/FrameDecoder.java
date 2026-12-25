// Reads and seeks video with FFmpeg, then queues copied frames and optional audio.

/*
 * COMP3011 Assignment 2.
 * Author: Rafid — a1933540
 */
package comp3011;

import java.io.File;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;

import org.bytedeco.javacv.FFmpegFrameGrabber;
import org.bytedeco.javacv.Frame;
import org.bytedeco.javacv.FrameGrabber;

/** Submit once; the worker owns the grabber and the caller supplies bounded output queues. */
public final class FrameDecoder implements Callable<Void> {
    private final File file;
    private final long generation;
    private final BlockingQueue<FramePacket> output;
    private final BlockingQueue<AudioPacket> audioOutput;
    private final long startTimestampUs;

    private volatile MediaInfo mediaInfo;
    private volatile InfoVideo videoInfo;
    private volatile boolean inputEnded;

    public FrameDecoder(File file, long generation, BlockingQueue<FramePacket> output) {
        this(file, generation, output, null);
    }

    // A supplied audio queue enables mixed-stream decoding; drain both outputs from startup.
    public FrameDecoder(File file, long generation, BlockingQueue<FramePacket> output,
            BlockingQueue<AudioPacket> audioOutput) {
        this(file, generation, output, audioOutput, 0);
    }

    public FrameDecoder(File file, long generation, BlockingQueue<FramePacket> output,
            BlockingQueue<AudioPacket> audioOutput, long startTimestampUs) {
        this.file = Objects.requireNonNull(file, "file");
        this.generation = generation;
        this.output = Objects.requireNonNull(output, "output");
        this.audioOutput = audioOutput;
        if (startTimestampUs < 0) {
            throw new IllegalArgumentException("Start timestamp must not be negative");
        }
        this.startTimestampUs = startTimestampUs;
    }

    // Available after open, before seeking or waiting for output queue space.
    public MediaInfo mediaInfo() {
        return mediaInfo;
    }

    public InfoVideo videoInfo() {
        return videoInfo;
    }

    public boolean inputEnded() {
        return inputEnded;
    }

    @Override
    public Void call() throws Exception {
        try (FFmpegFrameGrabber grabber = new FFmpegFrameGrabber(file)) {
            grabber.setImageMode(FrameGrabber.ImageMode.COLOR);
            if (audioOutput != null) {
                grabber.setSampleMode(FrameGrabber.SampleMode.SHORT);
            }
            grabber.start();
            long durationUs = grabber.getLengthInTime();
            mediaInfo = new MediaInfo(durationUs > 0 ? durationUs : -1, grabber.hasAudio());
            if (startTimestampUs > 0) {
                long frameDurationUs = grabber.getFrameRate() > 0
                        ? Math.round(1_000_000.0 / grabber.getFrameRate()) : 0;
                boolean finalFrame = durationUs > 0 && frameDurationUs > 0
                        && startTimestampUs >= durationUs - frameDurationUs;
                // Video-priority seeking can consume audio; reserve it for video-only/end previews.
                if (audioOutput == null || !mediaInfo.hasAudio() || finalFrame) {
                    grabber.setVideoTimestamp(startTimestampUs);
                } else {
                    grabber.setTimestamp(startTimestampUs);
                }
            }

            while (!Thread.currentThread().isInterrupted()) {
                Frame source = audioOutput == null ? grabber.grabImage() : grabber.grab();
                if (source == null) {
                    inputEnded = true;
                    break;
                }
                long timestampUs = grabber.getTimestamp();
                if (audioOutput != null && source.samples != null) {
                    AudioPacket audio = AudioPacket.copyOf(source, timestampUs, generation);
                    if (audio.samples().length > 0) {
                        audioOutput.put(audio);
                    }
                }
                if (source.image == null) {
                    continue;
                }

                // COLOR output is BGR24; row padding belongs to imageStride, not channels.
                source.imageChannels = 3;

                if (videoInfo == null) {
                    videoInfo = readVideoInfo(grabber, source);
                }

                InfoFrame info = new InfoFrame(grabber.getFrameNumber(), timestampUs);
                FramePacket packet = FramePacket.copyOf(source, info, generation);
                boolean forwarded = false;

                try {
                    output.put(packet);
                    forwarded = true;
                } finally {
                    // A failed handoff leaves this worker responsible for the copy.
                    if (!forwarded) {
                        packet.close();
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        return null;
    }

    /** File metadata; durationUs is -1 when no positive duration is reported. */
    public record MediaInfo(long durationUs, boolean hasAudio) { }

    private InfoVideo readVideoInfo(FFmpegFrameGrabber grabber, Frame frame) {
        String mediaName = file.getName();
        int extensionStart = mediaName.lastIndexOf('.');
        if (extensionStart > 0) {
            mediaName = mediaName.substring(0, extensionStart);
        }

        double frameRate = grabber.getFrameRate();
        int intFrameRate = (int) Math.round(frameRate);
        int frameDurationUs = frameRate > 0
                ? (int) Math.round(1_000_000.0 / frameRate) : 0;

        return new InfoVideo(mediaName, grabber.getLengthInVideoFrames(),
                frame.imageWidth, frame.imageHeight, frame.imageDepth,
                frame.imageChannels, frame.imageStride, frameRate, intFrameRate,
                frameDurationUs, grabber.getPixelFormat());
    }
}
