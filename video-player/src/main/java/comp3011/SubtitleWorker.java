// Extracts and uploads subtitle audio on a background thread, one request at a time.


package comp3011;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue; //Limits how many tasks can wait
import java.util.concurrent.Future; //Represents a result that may not be ready yet
import java.util.concurrent.ThreadPoolExecutor; //Runs submitted work on a background thread
import java.util.concurrent.TimeUnit; //Specifies the unit of the executor’s time setting

public final class SubtitleWorker implements AutoCloseable {

	private final URI endpoint;
	private final AudioChunkExtractor extractor = new AudioChunkExtractor();

	// The first two values 1, 1 configure one worker thread. The queue holds at
	// most one
	// waiting task, preventing an unlimited backlog.
	// 0L is the idle timeout setting; it does not make our single core worker
	// expire.
	private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,

			// Creates a named thread. Making it a daemon means it won’t independently keep
			// the application
			// running after everything else exits. We still explicitly close the worker to
			// clean up.
			new ArrayBlockingQueue<>(1), Thread.ofPlatform().name("subtitle-worker").daemon(true).factory());

	// A Future is a handle to work happening elsewhere. It lets the caller
	// check whether processing has finished, retrieve the result, or request
	// cancellation.
	private Future<List<SubtitleCue>> currentTask;
	private boolean closed;

	public SubtitleWorker() {
		this(URI.create("http://localhost:8080/api/v1/subtitles"));
	}

	public SubtitleWorker(URI endpoint) {
		this.endpoint = endpoint;
	}

	// synchronized protects shared fields such as currentTask and closed when
	// callers access them concurrently.
	public synchronized Future<List<SubtitleCue>> request(Path mediaFile, long startUs, long durationUs) {

		if (closed) {
			throw new IllegalStateException("Subtitle worker is closed");
		}

		// Rejects another request while the previous one is pending.
		// Later, our scheduler will check completion before requesting another chunk.
		if (currentTask != null && !currentTask.isDone()) {
			throw new IllegalStateException("A subtitle request is already in progress");
		}

		// Removes cancelled tasks that might still be sitting in the queue.
		executor.purge();

		// Submits the enclosed code to the background thread and returns a Future
		// without waiting for that code to finish.
		currentTask = executor.submit(() -> {
			AudioChunk chunk = extractor.extract(mediaFile, startUs, durationUs);

			try {
				if (Thread.currentThread().isInterrupted()) {
					throw new InterruptedException("Subtitle request cancelled");
				}

				try (SubtitleClient client = new SubtitleClient(endpoint)) {
					PlaybackDiagnostics.log("Uploading subtitle chunk %ds (%d ms of audio)%n",
							TimeUnit.MICROSECONDS.toSeconds(startUs),
							TimeUnit.MICROSECONDS.toMillis(chunk.durationUs()));

					return client.transcribe(chunk);
				}
			} finally { // Deletes the temporary audio after success or failure. Closing the
						// SubtitleClient also happens on the worker thread.
				Files.deleteIfExists(chunk.wavFile());
			}
		});

		return currentTask;
	}

	@Override
	public synchronized void close() {
		closed = true;

		if (currentTask != null) {
			currentTask.cancel(true);
		}

		executor.shutdownNow();
	}
}
