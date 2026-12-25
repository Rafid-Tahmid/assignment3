// Uses word timings to break long Whisper segments into shorter cues.

package com.rafid.speechtotext.service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import com.rafid.speechtotext.model.OpenAiTranscriptionResponse.Segment;
import com.rafid.speechtotext.model.OpenAiTranscriptionResponse.Word;
import com.rafid.speechtotext.model.SubtitleResponse.Cue;

final class SubtitleCueSplitter {
	private static final int MAX_LINE_LENGTH = 42;
	private static final double MIN_CUE_SECONDS = 1.0;
	private static final double MAX_CUE_SECONDS = 7.0;
	private static final double PAUSE_SECONDS = 0.35;
	private static final Pattern EDGE_PUNCTUATION = Pattern.compile("^\\p{P}+|\\p{P}+$");

	private SubtitleCueSplitter() {
	}

	static List<Cue> split(Segment segment, List<Word> words) {
		String originalText = segment.text().strip();
		Cue original = new Cue(segment.start(), segment.end(), originalText);
		String text = originalText.replaceAll("\\s+", " ");
		if (fitsTwoLines(text) && segment.end() - segment.start() <= MAX_CUE_SECONDS) {
			return List.of(original);
		}

		List<String> tokens = List.of(text.split(" "));
		List<Word> timedWords = wordsInSegment(segment, words);
		if (!matchesTokens(tokens, timedWords)) {
			return List.of(original);
		}

		List<Cue> cues = new ArrayList<>();
		for (int first = 0; first < tokens.size();) {
			double start = Math.max(segment.start(), timedWords.get(first).start());
			int limit = first + 1;
			String caption = tokens.get(first);
			while (limit < tokens.size()) {
				String candidate = caption + " " + tokens.get(limit);
				double candidateEnd = Math.min(segment.end(), timedWords.get(limit).end());
				if (!fitsTwoLines(candidate) || candidateEnd - start > MAX_CUE_SECONDS) {
					break;
				}
				caption = candidate;
				limit++;
			}

			int next = preferredBreak(tokens, timedWords, first, limit, start);
			double nextStart = next < tokens.size() ? timedWords.get(next).start() : segment.end();
			double end = Math.max(timedWords.get(next - 1).end(), start + MIN_CUE_SECONDS);
			// Extend short groups into silence where possible, without covering the next cue.
			end = Math.min(end, Math.min(segment.end(), Math.min(nextStart, start + MAX_CUE_SECONDS)));
			if (end <= start) {
				return List.of(original);
			}

			cues.add(new Cue(start, end, String.join(" ", tokens.subList(first, next))));
			first = next;
		}
		return cues;
	}

	private static List<Word> wordsInSegment(Segment segment, List<Word> words) {
		if (words == null) {
			return List.of();
		}
		return words.stream().filter(word -> {
			if (word == null || word.word() == null || word.word().isBlank()
					|| !Double.isFinite(word.start()) || !Double.isFinite(word.end())
					|| word.start() < 0 || word.end() < word.start()) {
				return false;
			}
			// A word can straddle a segment boundary. Assign it by its midpoint.
			double midpoint = word.start() + (word.end() - word.start()) / 2;
			return midpoint >= segment.start() && midpoint < segment.end();
		}).toList();
	}

	private static boolean matchesTokens(List<String> tokens, List<Word> words) {
		if (tokens.size() != words.size()) {
			return false;
		}
		for (int i = 0; i < tokens.size(); i++) {
			if (!withoutEdgePunctuation(tokens.get(i)).equalsIgnoreCase(withoutEdgePunctuation(words.get(i).word()))
					|| (i > 0 && words.get(i).start() < words.get(i - 1).start())) {
				return false;
			}
		}
		return true;
	}

	private static String withoutEdgePunctuation(String token) {
		return EDGE_PUNCTUATION.matcher(token.strip()).replaceAll("");
	}

	private static int preferredBreak(List<String> tokens, List<Word> words, int first, int limit, double start) {
		if (limit == tokens.size()) {
			return limit;
		}
		for (int next = limit; next > first; next--) {
			Word previous = words.get(next - 1);
			String token = tokens.get(next - 1);
			boolean endsWithPunctuation = ".,!?;:".indexOf(token.charAt(token.length() - 1)) >= 0;
			boolean followedByPause = words.get(next).start() - previous.end() >= PAUSE_SECONDS;
			if (previous.end() - start >= MIN_CUE_SECONDS && (endsWithPunctuation || followedByPause)) {
				return next;
			}
		}
		return limit;
	}

	private static boolean fitsTwoLines(String text) {
		if (text.length() <= MAX_LINE_LENGTH) {
			return true;
		}
		// Use the same limit as the player: a space must separate two lines that fit.
		for (int split = text.length() - MAX_LINE_LENGTH - 1; split <= MAX_LINE_LENGTH; split++) {
			if (text.charAt(split) == ' ') {
				return true;
			}
		}
		return false;
	}
}
