// Checks that moving frames between workers keeps their pixels and order intact.

// OpenAI Codex assisted with testing this project.


/*
 * COMP3011 Assignment 2.
 * Author: Rafid — a1933540
 */
package comp3011;

import static org.junit.jupiter.api.Assertions.*;
import static java.util.concurrent.TimeUnit.SECONDS;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.bytedeco.javacv.Frame;
import org.junit.jupiter.api.Test;

class FrameHandoffTest {

	@Test
	void packetsKeepTheirPixelsAndOrderAcrossWorkers() throws Exception {
		BlockingQueue<FramePacket> queue = new ArrayBlockingQueue<>(1);
		ExecutorService workers = Executors.newFixedThreadPool(2);

		try {
			Future<?> producer = workers.submit(() -> {
				try (Frame source = new Frame(1, 1, Frame.DEPTH_UBYTE, 3)) {
					ByteBuffer pixels = (ByteBuffer) source.image[0];

					for (int number = 1; number <= 3; number++) {
						pixels.put(0, (byte) number);

						FramePacket packet = FramePacket.copyOf(source, new InfoFrame(number, number * 1_000L), 0);

						pixels.put(0, (byte) 99);
						boolean handedOver = false;

						try {
							queue.put(packet);
							handedOver = true;
						} finally {
							// A failed handoff leaves cleanup with the sender.
							if (!handedOver) {
								packet.close();
							}
						}
					}
				}
				return null;
			});

			Future<List<Integer>> consumer = workers.submit(() -> {
				List<Integer> received = new ArrayList<>();

				for (int count = 0; count < 3; count++) {
					try (FramePacket packet = queue.take()) {
						int number = packet.info().frameNumber();
						ByteBuffer pixels = (ByteBuffer) packet.frame().image[0];

						assertEquals(number, Byte.toUnsignedInt(pixels.get(0)));
						assertEquals(number * 1_000L, packet.info().timestampUs());
						assertEquals(0L, packet.generation());

						received.add(number);
					}
				}

				return received;
			});

			producer.get(5, SECONDS);
			assertEquals(List.of(1, 2, 3), consumer.get(5, SECONDS));
		} finally {
			workers.shutdownNow();

			if (!workers.awaitTermination(5, SECONDS)) {
				throw new IllegalStateException("Workers did not stop");
			}

			// Workers have stopped, so leftover packets can be closed safely.
			FramePacket leftover;
			while ((leftover = queue.poll()) != null) {
				leftover.close();
			}
		}
	}
}