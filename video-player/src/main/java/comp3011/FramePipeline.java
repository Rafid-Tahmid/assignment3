// Runs effect workers with bounded queues and keeps frames in order.

/*
 * COMP3011 Assignment 2.
 * Author: Rafid — a1933540
 */
package comp3011;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

public final class FramePipeline {
	private final List<BlockingQueue<FramePacket>> queues = new ArrayList<>();
	private final List<FrameProcessingStage> stages = new ArrayList<>();
	private final ExecutorService workers;

	private boolean started;
	private boolean stopRequested;
	private Throwable failure;

	public FramePipeline(List<FrameProcessor> processors, InfoVideo videoInfo, int capacity) {
		List<FrameProcessor> selected = List.copyOf(processors);
		Objects.requireNonNull(videoInfo, "videoInfo");

		if (capacity < 1) {
			throw new IllegalArgumentException("Queue capacity must be positive");
		}

		// Leave room for decoding, audio and JavaFX even with many repeated effects.
		int stageCount = Math.min(selected.size(),
				Math.max(1, Runtime.getRuntime().availableProcessors() - 2));

		queues.add(new ArrayBlockingQueue<FramePacket>(capacity) {
			@Override
			public FramePacket take() throws InterruptedException {
				FramePacket packet = super.take();
				// The queue lock is released before taking the pipeline monitor.
				synchronized (FramePipeline.this) {
					FramePipeline.this.notifyAll();
				}
				return packet;
			}
		});
		for (int i = 1; i <= stageCount; i++) {
			queues.add(new ArrayBlockingQueue<>(capacity));
		}

		for (int i = 0; i < stageCount; i++) {
			int from = i * selected.size() / stageCount;
			int to = (i + 1) * selected.size() / stageCount;
			stages.add(new FrameProcessingStage(selected.subList(from, to), videoInfo, queues.get(i), queues.get(i + 1)));
		}

		ThreadFactory factory = Executors.defaultThreadFactory();
		workers = Executors.newFixedThreadPool(Math.max(1, stages.size()), task -> {
			Thread worker = factory.newThread(task);
			// A scheduling hint; the bounded worker count is the actual concurrency limit.
			worker.setPriority(Thread.NORM_PRIORITY - 1);
			return worker;
		});
	}

	public synchronized void start() {
		if (started || stopRequested) {
			throw new IllegalStateException("Frame pipeline cannot be started again");
		}

		started = true;

		try {
			for (FrameProcessingStage stage : stages) {
				workers.execute(() -> runStage(stage));
			}
		} catch (RuntimeException | Error e) {
			fail(e);
			throw e;
		}
	}

	public synchronized boolean offer(FramePacket packet) {
		checkRunning();
		Objects.requireNonNull(packet, "packet");

		return queues.get(0).offer(packet);
	}

	public void put(FramePacket packet) throws InterruptedException {
		Objects.requireNonNull(packet, "packet");

		synchronized (this) {
			while (true) {
				// Cancellation leaves the packet with its producer, even if there is space.
				if (Thread.interrupted()) {
					throw new InterruptedException();
				}
				checkRunning();
				if (queues.get(0).offer(packet)) {
					return;
				}

				// Input take, output poll, stop and failure signal this condition.
				wait();
			}
		}
	}

	public synchronized FramePacket poll() {
		checkRunning();

		FramePacket packet = queues.get(queues.size() - 1).poll();
		if (packet != null) {
			notifyAll();
		}
		return packet;
	}

	public synchronized Throwable failure() {
		return failure;
	}

	public synchronized void requestStop() {
		if (!stopRequested) {
			stopRequested = true;
			workers.shutdownNow();
			notifyAll();
		}
	}

	public boolean awaitStopped(long timeout, TimeUnit unit) throws InterruptedException {
		Objects.requireNonNull(unit, "unit");

		synchronized (this) {
			if (!stopRequested) {
				throw new IllegalStateException("Request stop before waiting");
			}
		}

		// Workers may need the pipeline lock while finishing.
		if (!workers.awaitTermination(timeout, unit)) {
			return false;
		}

		synchronized (this) {
			for (BlockingQueue<FramePacket> queue : queues) {
				FramePacket packet;

				while ((packet = queue.poll()) != null) {
					packet.close();
				}
			}
		}

		return true;
	}

	private void runStage(FrameProcessingStage stage) {
		try {
			stage.call();

			synchronized (this) {
				if (!stopRequested) {
					fail(new IllegalStateException("Effect stage ended before stop"));
				}
			}
		} catch (Exception e) {
			fail(e);
		} catch (Error e) {
			fail(e);
			throw e;
		}
	}

	private synchronized void fail(Throwable cause) {
		if (failure == null) {
			failure = cause;
		}

		requestStop();
	}

	// Called while holding the pipeline lock.
	private void checkRunning() {
		if (failure != null) {
			throw new IllegalStateException("Frame pipeline failed", failure);
		}

		if (!started || stopRequested) {
			throw new IllegalStateException("Frame pipeline is not running");
		}
	}
}
