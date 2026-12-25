// Takes an audio upload and sends back timed subtitle cues.

package com.rafid.speechtotext.controller;

import com.rafid.speechtotext.exception.InvalidAudioUploadException;
import com.rafid.speechtotext.model.SubtitleResponse;
import com.rafid.speechtotext.service.TranscriptionService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/subtitles")
public class SubtitleController {

	private final TranscriptionService transcriptionService;

	public SubtitleController(TranscriptionService transcriptionService) {
		this.transcriptionService = transcriptionService;
	}

	@PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	public SubtitleResponse transcribeSubtitles(@RequestParam("audio") MultipartFile audio) {

		if (audio.isEmpty()) {
			throw new InvalidAudioUploadException();
		}

		return transcriptionService.transcribeSubtitles(audio);
	}
}