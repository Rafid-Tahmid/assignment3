// Checks that a frame copy owns its pixels and can be closed safely.

// OpenAI Codex assisted with testing this project.


/*
 * COMP3011 Assignment 2.
 * Author: Rafid — a1933540
 */
package comp3011;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;

import org.bytedeco.javacv.Frame;
import org.junit.jupiter.api.Test;

class FramePacketTest {

	@Test
	void changingTheSourceDoesNotChangeTheCopy() {
		try (Frame source = new Frame(1, 1, Frame.DEPTH_UBYTE, 3)) {
			ByteBuffer sourcePixels = (ByteBuffer) source.image[0];
			sourcePixels.put(0, (byte) 10);

			InfoFrame info = new InfoFrame(7, 250_000);

			try (FramePacket packet = FramePacket.copyOf(source, info, 2)) {
				sourcePixels.put(0, (byte) 99);

				ByteBuffer copiedPixels = (ByteBuffer) packet.frame().image[0];

				assertEquals(10, Byte.toUnsignedInt(copiedPixels.get(0)));
				assertEquals(info, packet.info());
				assertEquals(2L, packet.generation());
			}

			// Closing the copy must leave the source usable.
			sourcePixels.put(0, (byte) 42);
			assertEquals(42, Byte.toUnsignedInt(sourcePixels.get(0)));
		}
	}

	@Test
	void closingTwiceIsSafeAndClosedPixelsCannotBeAccessed() {
		try (Frame source = new Frame(1, 1, Frame.DEPTH_UBYTE, 3)) {
			FramePacket packet = FramePacket.copyOf(source, new InfoFrame(1, 0), 0);

			packet.close();

			assertDoesNotThrow(packet::close);
			assertThrows(IllegalStateException.class, packet::frame);
		}
	}
}