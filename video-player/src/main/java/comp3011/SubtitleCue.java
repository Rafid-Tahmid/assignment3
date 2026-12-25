// Subtitle text with start and end times in microseconds.

package comp3011;

public record SubtitleCue(long startUs, long endUs, String text) { // This represents one subtitle ready to place on the
																	// video’s time-line
}