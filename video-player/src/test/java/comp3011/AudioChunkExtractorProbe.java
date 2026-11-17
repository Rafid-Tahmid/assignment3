//Manually exercises those pieces together
package comp3011;

import java.nio.file.Path;
import java.nio.file.Files;

public class AudioChunkExtractorProbe {

	public static void main(String[] args) throws Exception {
		if (args.length != 2) {
			throw new IllegalArgumentException("Provide the video path and starting time in seconds");
		}

		Path video = Path.of(args[0]); // video path
		long startUs = Math.round(Double.parseDouble(args[1]) * 1_000_000.0); // converts the seconds that ill put as
																				// second arg

		AudioChunk chunk = new AudioChunkExtractor().extract(video, startUs, 10_000_000L); // 10 sec from the provided
																							// sec.

		System.out.println("WAV file: " + chunk.wavFile());
		System.out.println("Video start: " + chunk.startSeconds() + " seconds");
		System.out.println("Duration: " + chunk.durationUs() / 1_000_000.0 + " seconds");
		try (SubtitleClient client = new SubtitleClient()) {
			String json = client.transcribe(chunk);
			System.out.println("Server response:");
			System.out.println(json);
		} finally {
			Files.deleteIfExists(chunk.wavFile());
		}
	}
}
