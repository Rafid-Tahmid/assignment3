// Returns canned transcripts and cues for the local profile.

//temp
package com.rafid.speechtotext.service;

import java.util.List;

import com.rafid.speechtotext.model.SubtitleResponse;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Profile("local")
@Service
public class StubTranscriptionService implements TranscriptionService {

	@Override
	public String transcribe(MultipartFile audio) {
		return "Try the doors on the left, then wait for me by the ticket counter.";
	}

	@Override
	public SubtitleResponse transcribeSubtitles(MultipartFile audio) {
		return new SubtitleResponse(3.0, List.of(new SubtitleResponse.Cue(0.0, 3.0, "Try the doors on the left, then wait for me by the ticket counter.")));
	}
}