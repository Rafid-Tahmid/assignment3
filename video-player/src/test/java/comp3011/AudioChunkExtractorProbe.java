// Manual console check for audio extraction and subtitle requests on a video.

// OpenAI Codex assisted with testing this project.

//Manually exercises those pieces together
package comp3011;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public class AudioChunkExtractorProbe {

	public static void main(String[] args) throws Exception {
		if (args.length != 2) {
			throw new IllegalArgumentException("Provide the video path and starting time in seconds");
		}

		Path video = Path.of(args[0]);
		long startUs = Math.round(Double.parseDouble(args[1]) * 1_000_000.0);

		try (SubtitleWorker worker = new SubtitleWorker()) {
			Future<List<SubtitleCue>> task = worker.request(video, startUs, 10_000_000L);

			System.out.println("Request submitted; main thread continues.");

			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);

			while (!task.isDone()) {
				if (System.nanoTime() >= deadline) {
					throw new TimeoutException("Subtitle processing did not finish within 45 seconds");
				}

				System.out.println("Main thread is free while subtitles are processing...");
				// Pauses this console program’s main thread for half a second
				// between checks. This avoids continuously polling and flooding the console.
				Thread.sleep(500);
			}
			List<SubtitleCue> subtitles = task.get();

			System.out.println("Subtitles on the video timeline:");

			for (SubtitleCue cue : subtitles) {
				System.out.printf("%.2f–%.2f seconds: %s%n", cue.startUs() / 1_000_000.0, cue.endUs() / 1_000_000.0,
						cue.text());
			}
		}
	}
}