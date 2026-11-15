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
		return "This is a stub transcription.";
	}

	@Override
	public SubtitleResponse transcribeSubtitles(MultipartFile audio) {
		return new SubtitleResponse(3.0, List.of(new SubtitleResponse.Cue(0.0, 3.0, "This is a stub subtitle.")));
	}
}