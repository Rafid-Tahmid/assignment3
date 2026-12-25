// Checks effect processing and cleanup when a worker is interrupted.

// OpenAI Codex assisted with testing this project.

/*
 * COMP3011 Assignment 2.
 * Author: Rafid — a1933540
 */
package comp3011;

import static org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_BGR24;
import static org.junit.jupiter.api.Assertions.*;
import static java.util.concurrent.TimeUnit.SECONDS;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.bytedeco.javacv.Frame;
import org.junit.jupiter.api.Test;

class FrameProcessingStageTest {
	@Test
	void interruptionBetweenGroupedEffectsClosesTheFrameWithoutRunningTheRest() throws Exception {
		BlockingQueue<FramePacket> input = new ArrayBlockingQueue<>(1);
		BlockingQueue<FramePacket> output = new ArrayBlockingQueue<>(1);
		ExecutorService worker = Executors.newSingleThreadExecutor();
		FrameProcessor interrupting = new FrameProcessor() {
			@Override
			public void process(Frame frame, InfoFrame info) {
				Thread.currentThread().interrupt();
			}
		};
		FrameProcessor later = new FrameProcessor() {
			@Override
			public void process(Frame frame, InfoFrame info) {
				fail("An interrupted group must not run its later effects");
			}
		};
		try (Frame source = new Frame(1, 1, Frame.DEPTH_UBYTE, 3)) {
			FramePacket packet = FramePacket.copyOf(source, new InfoFrame(1, 0), 7);
			input.add(packet);
			InfoVideo videoInfo = new InfoVideo("test", 1, 1, 1, Frame.DEPTH_UBYTE, 3,
					source.imageStride, 24.0, 24, 41_667, AV_PIX_FMT_BGR24);
			FrameProcessingStage stage = new FrameProcessingStage(List.of(interrupting, later),
					videoInfo, input, output);
			Future<Boolean> result = worker.submit(() -> {
				stage.call();
				return Thread.currentThread().isInterrupted();
			});
			assertTrue(result.get(5, SECONDS));
			assertNull(output.poll());
			assertThrows(IllegalStateException.class, packet::frame);
		} finally {
			worker.shutdownNow();
			assertTrue(worker.awaitTermination(5, SECONDS));
			for (BlockingQueue<FramePacket> queue : List.of(input, output)) {
				FramePacket packet;
				while ((packet = queue.poll()) != null) packet.close();
			}
		}
	}

	@Test
	void appliesBlackAndWhiteAndStops() throws Exception {
		BlockingQueue<FramePacket> input = new ArrayBlockingQueue<>(1);
		BlockingQueue<FramePacket> output = new ArrayBlockingQueue<>(1);
		ExecutorService worker = Executors.newSingleThreadExecutor();

		try (Frame source = new Frame(1, 1, Frame.DEPTH_UBYTE, 3)) {
			ByteBuffer pixels = (ByteBuffer) source.image[0];
			pixels.put(0, (byte) 10);
			pixels.put(1, (byte) 20);
			pixels.put(2, (byte) 30);

			InfoVideo videoInfo = new InfoVideo("test", 1, 1, 1, Frame.DEPTH_UBYTE, 3, source.imageStride, 24.0, 24,
					41_667, AV_PIX_FMT_BGR24);

			FrameProcessingStage stage = new FrameProcessingStage(new FrameBlackAndWhiter(), videoInfo, input, output);

			Future<Void> task = worker.submit(stage);

			InfoFrame info = new InfoFrame(1, 0);
			FramePacket packet = FramePacket.copyOf(source, info, 7);
			boolean handedOver = false;

			try {
				handedOver = input.offer(packet, 5, SECONDS);
				assertTrue(handedOver, "Input queue did not accept the frame");
			} finally {
				if (!handedOver) {
					packet.close();
				}
			}

			FramePacket result = output.poll(5, SECONDS);

			if (result == null && task.isDone()) {
				task.get(5, SECONDS);
			}
			assertNotNull(result, "No processed frame received");

			try (result) {
				ByteBuffer processed = (ByteBuffer) result.frame().image[0];

				for (int channel = 0; channel < 3; channel++) {
					assertEquals(21, Byte.toUnsignedInt(processed.get(channel)));
				}

				assertEquals(info, result.info());
				assertEquals(7L, result.generation());
			}

			task.cancel(true);
		} finally {
			worker.shutdownNow();

			if (!worker.awaitTermination(5, SECONDS)) {
				throw new IllegalStateException("Stage worker did not stop");
			}

			for (BlockingQueue<FramePacket> queue : List.of(input, output)) {
				FramePacket leftover;
				while ((leftover = queue.poll()) != null) {
					leftover.close();
				}
			}
		}
	}
}
