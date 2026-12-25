// Owns a copy of decoded 16-bit PCM samples and their playback timing.

/*
 * COMP3011 Assignment 2.
 * Author: Rafid — a1933540
 */
package comp3011;

import java.nio.ShortBuffer;
import java.util.Objects;

import org.bytedeco.javacv.Frame;

/** Copied, interleaved signed 16-bit PCM in little-endian order. */
public final class AudioPacket {
    private final byte[] samples;
    private final long timestampUs;
    private final long generation;
    private final int sampleRate;
    private final int channels;

    private AudioPacket(byte[] samples, long timestampUs, long generation,
            int sampleRate, int channels) {
        this.samples = samples;
        this.timestampUs = timestampUs;
        this.generation = generation;
        this.sampleRate = sampleRate;
        this.channels = channels;
    }

    public static AudioPacket copyOf(Frame source, long timestampUs, long generation) {
        Objects.requireNonNull(source, "source");
        int channels = source.audioChannels;
        if (source.sampleRate <= 0 || channels <= 0) {
            throw new IllegalArgumentException("Audio requires a positive sample rate and channel count");
        }
        if (source.samples == null || (source.samples.length != 1 && source.samples.length != channels)) {
            throw new IllegalArgumentException("Audio requires one packed buffer or one buffer per channel");
        }

        ShortBuffer[] inputs = new ShortBuffer[source.samples.length];
        for (int index = 0; index < inputs.length; index++) {
            if (!(source.samples[index] instanceof ShortBuffer buffer)) {
                throw new IllegalArgumentException("Audio packets require 16-bit samples");
            }
            inputs[index] = buffer.duplicate();
        }

        int sampleFrames;
        if (inputs.length == 1) {
            if (inputs[0].remaining() % channels != 0) {
                throw new IllegalArgumentException("Packed audio contains an incomplete sample frame");
            }
            sampleFrames = inputs[0].remaining() / channels;
        } else {
            sampleFrames = inputs[0].remaining();
            for (ShortBuffer input : inputs) {
                if (input.remaining() != sampleFrames) {
                    throw new IllegalArgumentException("Audio channel buffers must have equal lengths");
                }
            }
        }

        byte[] samples = new byte[Math.multiplyExact(Math.multiplyExact(sampleFrames, channels), Short.BYTES)];
        int offset = 0;
        for (int sample = 0; sample < sampleFrames; sample++) {
            for (int channel = 0; channel < channels; channel++) {
                short value = inputs[inputs.length == 1 ? 0 : channel].get();
                samples[offset++] = (byte) value;
                samples[offset++] = (byte) (value >>> 8);
            }
        }
        return new AudioPacket(samples, timestampUs, generation, source.sampleRate, channels);
    }

    // Only the current owner may use or modify these bytes.
    public byte[] samples() {
        return samples;
    }

    public long timestampUs() {
        return timestampUs;
    }

    public long generation() {
        return generation;
    }

    public int sampleRate() {
        return sampleRate;
    }

    public int channels() {
        return channels;
    }
}
