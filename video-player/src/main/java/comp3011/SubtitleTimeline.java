// Stores cues by chunk and looks up the text for the current playback time.

package comp3011;

import java.util.List; //Holds the cues returned for one chunk
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

public final class SubtitleTimeline {
	// Each entry associates a chunk’s starting time with its subtitles:
	private final NavigableMap<Long, List<SubtitleCue>> chunks = new TreeMap<>();

	public void storeChunk(long chunkStartUs, List<SubtitleCue> subtitles) {
		if (chunkStartUs < 0) {
			throw new IllegalArgumentException("Chunk start must not be negative");
		}
		// Stores the result under its starting time. List.copyOf() prevents later
		// changes to the supplied list from changing our stored result.
		chunks.put(chunkStartUs, List.copyOf(subtitles));
	}

	public boolean hasChunk(long chunkStartUs) {
		// Checks whether that chunk has already been processed.
		return chunks.containsKey(chunkStartUs);
	}

	public String textAt(long playbackTimeUs) {
		// chunks.floorEntry(playbackTimeUs); Finds the latest stored chunk starting at
		// or before the current play-back time.
		// For example, at video time 33 seconds, it can select the chunk starting at 30
		// seconds.
		// Map.Entry<Long, List<SubtitleCue>> entry Holds that
		// chunk’s starting time and its list of cues.
		Map.Entry<Long, List<SubtitleCue>> entry = chunks.floorEntry(playbackTimeUs);

		if (entry == null) {
			return "";
		}
		// entry.getValue() Retrieves the cue list.
		for (SubtitleCue cue : entry.getValue()) {
			// Finds a cue active at the current time. Its start is included; its end is
			// excluded. That lets one subtitle end exactly when another begins.
			if (cue.startUs() <= playbackTimeUs && playbackTimeUs < cue.endUs()) {
				return cue.text();
			}
		}
		// Removes the stored results when we open a different video.
		return "";
	}

	public void clear() {
		chunks.clear();
	}
}