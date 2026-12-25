// Temporary WAV file and its start time and length in the original video.

// Holds the WAV’s location, starting position, and duration
package comp3011;

import java.nio.file.Path;

public record AudioChunk(Path wavFile, long startUs, long durationUs) {

	public double startSeconds() {
		return startUs / 1_000_000.0;
	}
}