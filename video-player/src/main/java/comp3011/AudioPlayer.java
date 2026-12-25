// Opens and controls the Java Sound output line used by the audio worker.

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
 * Modified by Rafid: add worker-owned output controls and aligned writes.
 */
package comp3011;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;

/**
 * Sound-device output owned by AudioOutputWorker. AudioPacket supplies copied PCM;
 * this class opens, writes, pauses, flushes and closes the device on its owner thread.
 */
public class AudioPlayer implements AutoCloseable {
    private static final long WRITE_TRACE_THRESHOLD_NS = 2_000_000L;
    private static final int AUDIO_WARMUP_BYTES = 4096;

    private SourceDataLine line; // Java Sound's audio-output interface - for us a destination, not a source.

    public void open(int sampleRate, int channels) throws LineUnavailableException {
        if (sampleRate <= 0 || channels <= 0) {
            return;
        }

        AudioFormat format = new AudioFormat(sampleRate, 16, channels, true, false);
        line = AudioSystem.getSourceDataLine(format);
        line.open(format);
        line.start();
        warmUpLine();
    }

    public int write(byte[] samples, int offset, int length) {
        if (line == null || samples.length == 0 || length <= 0) {
            return 0;
        }

        // Bounded writes let the audio owner check pause, mute and stop between slices.
        int availableBeforeWrite = line.available();
        int byteCount = Math.min(length, availableBeforeWrite);
        byteCount -= byteCount % line.getFormat().getFrameSize();
        if (byteCount <= 0) {
            return 0;
        }

        long startNs = System.nanoTime();
        int written = line.write(samples, offset, byteCount); // Will block if we get it wrong.
        long elapsedNs = System.nanoTime() - startNs;
        if (elapsedNs >= WRITE_TRACE_THRESHOLD_NS) {
            // Hopefully you'll never see this.
            System.out.printf(
                    "WARNING: Audio write blocked for %dus writing %d bytes, line available before write: %d bytes%n",
                    elapsedNs / 1000,
                    written,
                    availableBeforeWrite);
        }
        return written;
    }

    public void flush() {
        if (line != null) {
            line.flush();
        }
    }

    public void pause() {
        if (line != null) {
            line.stop();
        }
    }

    public void resume() {
        if (line != null) {
            line.start();
        }
    }

    public boolean isDrained() {
        return line == null || line.available() >= line.getBufferSize();
    }

    @Override
    public void close() {
        if (line != null) {
            line.stop();
            line.flush();
            line.close();
            line = null;
        }
    }

    // Why do we have this? Some (many) audio output systems have a long 'wake up' delay before they output the first
    // audio. This is not great for real time playback of audio that is synched with video frames. It can lead to a
    // noticeable lag between the vision and the audio. This method writes a bunch of silence into the audio system
    // then flushes it out as soon as it is written to get any wake up lag out of the way, so that it is hopefully ready
    // for real time output when the real audio bytes start showing up.
    private void warmUpLine() {
        byte[] silence = new byte[Math.min(AUDIO_WARMUP_BYTES, line.getBufferSize())]; // All zeros.
        line.write(silence, 0, silence.length); // May play, but harmless.
        line.flush(); // Get rid of the rest straight away, hopefully warm up is done.
    }

}
