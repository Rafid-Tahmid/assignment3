// Checks that the next subtitle takes over at the shared cue boundary.

// OpenAI Codex assisted with testing this project.


/*
 * when two subtitles meet at exactly 32 seconds, the second one should take over immediately.
 */
package comp3011;

import java.util.List;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class SubtitleTimelineTest {

	@Test
	void switchesCuesAtTheSharedBoundary() {
		SubtitleTimeline timeline = new SubtitleTimeline();

		timeline.storeChunk(30_000_000L, List.of(new SubtitleCue(30_000_000L, 32_000_000L, "First line"),
				new SubtitleCue(32_000_000L, 34_000_000L, "Second line")));

		assertEquals("First line", timeline.textAt(31_999_999L));
		assertEquals("Second line", timeline.textAt(32_000_000L));
		assertEquals("", timeline.textAt(34_000_000L));
	}
}