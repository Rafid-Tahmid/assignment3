// Checks copying packed and planar PCM and rejecting unsupported sample types.

// OpenAI Codex assisted with testing this project.

/*
 * COMP3011 Assignment 2.
 * Author: Rafid — a1933540
 */
package comp3011;

import static org.junit.jupiter.api.Assertions.*;

import comp3011.baseline.SingleThreadAudioPlayer;
import java.nio.Buffer;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;

import org.bytedeco.javacv.Frame;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AudioPacketTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void copiesPackedOrPlanarAudioWithoutChangingInputPositions(boolean planar) {
        try (Frame source = new Frame(); SingleThreadAudioPlayer original = new SingleThreadAudioPlayer()) {
            source.sampleRate = 48_000;
            source.audioChannels = 2;
            if (planar) {
                source.samples = new Buffer[] {
                        ShortBuffer.wrap(new short[] {99, 0x1234, -2, 88}).position(1).limit(3),
                        ShortBuffer.wrap(new short[] {99, 0x5678, Short.MIN_VALUE, 88}).position(1).limit(3)};
            } else {
                source.samples = new Buffer[] {ShortBuffer.wrap(new short[] {
                        99, 0x1234, 0x5678, -2, Short.MIN_VALUE, 88}).position(1).limit(5)};
            }

            AudioPacket packet = AudioPacket.copyOf(source, 123_456, 7);
            byte[] expected = {0x34, 0x12, 0x78, 0x56, (byte) 0xfe, (byte) 0xff, 0, (byte) 0x80};
            assertArrayEquals(expected, packet.samples());
            assertArrayEquals(original.copySamples(source), packet.samples());
            assertEquals(48_000, packet.sampleRate());
            assertEquals(2, packet.channels());
            assertEquals(123_456, packet.timestampUs());
            assertEquals(7, packet.generation());
            for (Buffer input : source.samples) {
                assertEquals(1, input.position());
                assertEquals(planar ? 3 : 5, input.limit());
                ((ShortBuffer) input).put(1, (short) 0);
            }
            assertArrayEquals(expected, packet.samples(), "Packet must survive decoder-buffer reuse");
        }
    }

    @Test
    void rejectsSamplesThatAreNotSixteenBitPcm() {
        try (Frame source = new Frame()) {
            source.sampleRate = 48_000;
            source.audioChannels = 1;
            source.samples = new Buffer[] {FloatBuffer.wrap(new float[] {0.5f})};
            assertThrows(IllegalArgumentException.class, () -> AudioPacket.copyOf(source, 0, 7));
        }
    }
}
