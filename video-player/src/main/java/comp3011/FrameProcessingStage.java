// One worker stage that applies its group of effects in order before passing the frame on.

/*
 * COMP3011 Assignment 2.
 * Author: Rafid — a1933540
 */
package comp3011;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;

public final class FrameProcessingStage implements Callable<Void> {
	private final List<FrameProcessor> processors;
	private final InfoVideo videoInfo;
	private final BlockingQueue<FramePacket> input;
	private final BlockingQueue<FramePacket> output;

	public FrameProcessingStage(FrameProcessor processor, InfoVideo videoInfo, BlockingQueue<FramePacket> input,
			BlockingQueue<FramePacket> output) {
		this(List.of(processor), videoInfo, input, output);
	}

	public FrameProcessingStage(List<FrameProcessor> processors, InfoVideo videoInfo, BlockingQueue<FramePacket> input,
			BlockingQueue<FramePacket> output) {
		this.processors = List.copyOf(processors);
		if (this.processors.isEmpty()) {
			throw new IllegalArgumentException("A stage needs at least one processor");
		}
		this.videoInfo = Objects.requireNonNull(videoInfo, "videoInfo");
		this.input = Objects.requireNonNull(input, "input");
		this.output = Objects.requireNonNull(output, "output");

		if (input == output) {
			throw new IllegalArgumentException("Input and output must be different queues");
		}
	}

	@Override
	public Void call() throws Exception {
		try {
			for (FrameProcessor processor : processors) {
				checkInterrupted();
				processor.initialise(videoInfo);
			}

			while (!Thread.currentThread().isInterrupted()) {	//Keep working while this worker has no interruption request
				FramePacket packet = input.take();
				boolean forwarded = false;

				try {
					for (FrameProcessor processor : processors) {
						checkInterrupted();
						processor.process(packet.frame(), packet.info());
					}

					output.put(packet);
					forwarded = true;
				} finally {
					// After forwarding, cleanup belongs to the next stage.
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

	private static void checkInterrupted() throws InterruptedException {
		if (Thread.currentThread().isInterrupted()) {
			throw new InterruptedException();
		}
	}
}
