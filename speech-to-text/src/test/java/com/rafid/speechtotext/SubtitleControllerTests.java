// Checks timed subtitle responses and rejects missing or empty uploads.

// OpenAI Codex assisted with testing this project.

package com.rafid.speechtotext;

import java.util.List;

import com.rafid.speechtotext.controller.SubtitleController;
import com.rafid.speechtotext.model.SubtitleResponse;
import com.rafid.speechtotext.service.TranscriptionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(SubtitleController.class)
class SubtitleControllerTests {

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private TranscriptionService transcriptionService;

	@Test
	void audioUploadReturnsTimedSubtitles() throws Exception {
		MockMultipartFile audio = new MockMultipartFile("audio", "recording.wav", "audio/wav", new byte[] { 1 });

		SubtitleResponse response = new SubtitleResponse(3.0,
				List.of(new SubtitleResponse.Cue(0.5, 2.5, "Hello everyone.")));

		when(transcriptionService.transcribeSubtitles(any())).thenReturn(response);
		mockMvc.perform(multipart("/api/v1/subtitles").file(audio)).andExpect(status().isOk())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
				.andExpect(jsonPath("$.duration").value(3.0)).andExpect(jsonPath("$.subtitles.length()").value(1))
				.andExpect(jsonPath("$.subtitles[0].start").value(0.5))
				.andExpect(jsonPath("$.subtitles[0].end").value(2.5))
				.andExpect(jsonPath("$.subtitles[0].text").value("Hello everyone."));

		verify(transcriptionService).transcribeSubtitles(audio);
	}

	@Test
	void emptyAudioReturnsBadRequest() throws Exception {
		MockMultipartFile audio = new MockMultipartFile("audio", "empty.wav", "audio/wav", new byte[0]);

		mockMvc.perform(multipart("/api/v1/subtitles").file(audio)).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.message").value("A non-empty audio file is required."));

		verifyNoInteractions(transcriptionService);
	}

	@Test
	void missingAudioReturnsBadRequest() throws Exception {
		mockMvc.perform(multipart("/api/v1/subtitles")).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.message").value("A non-empty audio file is required."));

		verifyNoInteractions(transcriptionService);
	}
}
