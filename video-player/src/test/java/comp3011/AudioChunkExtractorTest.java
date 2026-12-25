// Checks that the extractor writes the requested section of audio to a WAV.

// OpenAI Codex assisted with testing this project.

package comp3011;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class AudioChunkExtractorTest {

    @TempDir
    Path directory;

    @Test
    void extractsTheRequestedAudioSection() throws Exception {
        int sampleRate = 16_000;
        byte[] sourcePcm = new byte[sampleRate * 2 * Short.BYTES];

        ByteBuffer samples = ByteBuffer.wrap(sourcePcm)
                .order(ByteOrder.LITTLE_ENDIAN);

        for (int index = 0; index < sampleRate * 2; index++) {
            short value = (short) ((index % 257 - 128) * 200); //synthetic test audio
            samples.putShort(value);
        }

        AudioFormat format = new AudioFormat(
                sampleRate, 16, 1, true, false);

        Path sourceFile = directory.resolve("source.wav");

        try (AudioInputStream source = new AudioInputStream(
                new ByteArrayInputStream(sourcePcm),
                format,
                sampleRate * 2L)) {

            AudioSystem.write(
                    source,
                    AudioFileFormat.Type.WAVE,
                    sourceFile.toFile());
        }

        AudioChunkExtractor extractor = new AudioChunkExtractor();

        AudioChunk chunk = extractor.extract(
                sourceFile,
                500_000,
                1_000_000);

        try {
            assertEquals(500_000L, chunk.startUs());
            assertEquals(0.5, chunk.startSeconds(), 0.000001);
            assertEquals(1_000_000L, chunk.durationUs());

            try (AudioInputStream output =
                    AudioSystem.getAudioInputStream(chunk.wavFile().toFile())) {

                assertEquals(16_000.0f, output.getFormat().getSampleRate());
                assertEquals(1, output.getFormat().getChannels());
                assertEquals(16, output.getFormat().getSampleSizeInBits());
                assertEquals(16_000L, output.getFrameLength());

                byte[] expectedPcm = Arrays.copyOfRange(
                        sourcePcm,
                        16_000,
                        48_000);

                assertArrayEquals(expectedPcm, output.readAllBytes());
            }
        } finally {
            Files.deleteIfExists(chunk.wavFile());
        }
    }
}