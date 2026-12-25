// Matches a WAV excerpt to cached chunks and adjusts their cue times.

package com.rafid.speechtotext.service;

import com.rafid.speechtotext.model.SubtitleResponse;
import com.rafid.speechtotext.model.SubtitleResponse.Cue;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.UnsupportedAudioFileException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

final class SubtitleExcerptMatcher {
    private static final int SAMPLE_RATE = 16_000;
    private static final int SAMPLES_PER_FRAME = 160;
    private static final double FRAME_SECONDS = SAMPLES_PER_FRAME / (double) SAMPLE_RATE;
    private static final int MAX_PCM_BYTES = 10 * SAMPLE_RATE * Short.BYTES;
    private static final int MIN_MATCH_FRAMES = 20;
    private static final int MIN_EXCERPT_FRAMES = 100;
    private static final double MAX_MEAN_ERROR = 0.20;
    private static final double MIN_ENERGY_VARIANCE = 0.04;

    private SubtitleExcerptMatcher() {
    }

    record CachedChunk(Signature signature, SubtitleResponse response) {
    }

    record Signature(double[] energy, double[] detail, double duration) {
        int length() {
            return energy.length;
        }
    }

    private record Match(CachedChunk chunk, int offset, int start, int end, double error) {
    }

    static Signature signature(byte[] wav) { // divides the audio into tiny 10-millisecond slices. For each slice, it
                                             // records how loud it is and how much the sound changes.
        try (AudioInputStream input = AudioSystem.getAudioInputStream(new ByteArrayInputStream(wav))) {
            AudioFormat format = input.getFormat();
            if (!AudioFormat.Encoding.PCM_SIGNED.equals(format.getEncoding())
                    || format.getSampleRate() != SAMPLE_RATE || format.getSampleSizeInBits() != 16
                    || format.getChannels() != 1 || format.getFrameSize() != Short.BYTES || format.isBigEndian()) {
                return null;
            }

            byte[] pcm = input.readNBytes(MAX_PCM_BYTES + Short.BYTES);
            int sampleCount = pcm.length / Short.BYTES;
            if (pcm.length > MAX_PCM_BYTES || sampleCount < MIN_MATCH_FRAMES * SAMPLES_PER_FRAME) {
                return null;
            }

            int frames = sampleCount / SAMPLES_PER_FRAME;
            double[] energy = new double[frames];
            double[] detail = new double[frames];
            for (int frame = 0; frame < frames; frame++) {
                double power = 0;
                double variation = 0;
                int lastSample = 0;
                for (int sample = 0; sample < SAMPLES_PER_FRAME; sample++) {
                    int index = (frame * SAMPLES_PER_FRAME + sample) * Short.BYTES;
                    int value = (short) ((pcm[index] & 0xff) | (pcm[index + 1] << 8));
                    power += (double) value * value;
                    if (sample > 0) {
                        double difference = value - lastSample;
                        variation += difference * difference;
                    }
                    lastSample = value;
                }
                energy[frame] = logLevel(power);
                detail[frame] = logLevel(variation);
            }
            return new Signature(energy, detail, sampleCount / (double) SAMPLE_RATE);
        } catch (UnsupportedAudioFileException | IOException exception) {
            return null;
        }
    }

    private static double logLevel(double power) {
        return Math.log1p(Math.sqrt(power / SAMPLES_PER_FRAME) / 8);
    }

    static SubtitleResponse find(Signature query, Collection<CachedChunk> cachedChunks) {
        if (query == null || query.length() < MIN_EXCERPT_FRAMES) {
            return null;
        }

        int frameCount = query.length();
        Match[] prefixes = new Match[frameCount + 1];
        Match[] suffixes = new Match[frameCount];
        for (CachedChunk chunk : cachedChunks) {
            if (chunk.signature() != null) {
                findMatches(query, chunk, prefixes, suffixes);
            }
        }

        Match first = prefixes[frameCount];
        Match second = null;
        double bestError = first == null ? Double.POSITIVE_INFINITY : first.error();
        for (int boundary = MIN_MATCH_FRAMES; boundary <= frameCount - MIN_MATCH_FRAMES; boundary++) {
            Match prefix = prefixes[boundary];
            Match suffix = suffixes[boundary];
            if (prefix != null && suffix != null && prefix.error() + suffix.error() < bestError) {
                first = prefix;
                second = suffix;
                bestError = prefix.error() + suffix.error();
            }
        }

        if (first == null) {
            return null;
        }

        List<Cue> subtitles = new ArrayList<>();
        appendCues(first, query, subtitles);
        if (second != null) {
            appendCues(second, query, subtitles);
        }
        subtitles.sort(Comparator.comparingDouble(Cue::start));
        return new SubtitleResponse(query.duration(), List.copyOf(subtitles));
    }

    // slides the uploaded audio along each saved chunk and
    // compares those numbers. find() can use one saved
    // chunk or join two, as long as they cover the whole upload.
    private static void findMatches(Signature query, CachedChunk chunk, Match[] prefixes, Match[] suffixes) {

        int cachedLength = chunk.signature().length();
        int frameCount = query.length();
        for (int offset = MIN_MATCH_FRAMES - cachedLength; offset <= frameCount - MIN_MATCH_FRAMES; offset++) {
            int start = Math.max(0, offset);
            int end = Math.min(frameCount, offset + cachedLength);
            // A cached chunk must cover the beginning or end of the upload.
            if (start > 0 && end < frameCount) {
                continue;
            }

            double error = matchError(query, chunk.signature(), offset, start, end);
            Match[] candidates = start == 0 ? prefixes : suffixes;
            int boundary = start == 0 ? end : start;
            Match previous = candidates[boundary];
            if (Double.isFinite(error) && (previous == null || error < previous.error())) {
                candidates[boundary] = new Match(chunk, offset, start, end, error);
            }
        }
    }

    // matchError() compares the energy and detail numbers for the overlapping
    // slices. The closer those numbers are, the lower the error. It rejects alignments
    // whose average difference is too high or whose energy barely changes. That second
    // check helps stop quiet sections from matching just because both are quiet.
    private static double matchError(Signature query, Signature cached, int offset, int start, int end) {
        int length = end - start;
        double error = 0;
        double energySum = 0;
        double energySquared = 0;
        for (int frame = start; frame < end; frame++) {
            int cachedFrame = frame - offset;
            double energy = query.energy()[frame];
            error += (Math.abs(energy - cached.energy()[cachedFrame])
                    + Math.abs(query.detail()[frame] - cached.detail()[cachedFrame])) / 2;
            if (error > MAX_MEAN_ERROR * length) {
                return Double.POSITIVE_INFINITY;
            }
            energySum += energy;
            energySquared += energy * energy;
        }

        double meanEnergy = energySum / length;
        double variance = energySquared / length - meanEnergy * meanEnergy;
        return variance >= MIN_ENERGY_VARIANCE ? error : Double.POSITIVE_INFINITY;
    }

    private static void appendCues(Match match, Signature query, List<Cue> subtitles) {
        double offset = match.offset() * FRAME_SECONDS;
        double coveredStart = match.start() * FRAME_SECONDS;
        double coveredEnd = match.end() == query.length() ? query.duration() : match.end() * FRAME_SECONDS;
        for (Cue cue : match.chunk().response().subtitles()) {
            double start = Math.max(coveredStart, cue.start() + offset);
            double end = Math.min(coveredEnd, cue.end() + offset);
            if (end > start) {
                subtitles.add(new Cue(start, end, cue.text()));
            }
        }
    }
}
