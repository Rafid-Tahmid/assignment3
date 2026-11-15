package com.rafid.speechtotext.service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import com.rafid.speechtotext.model.SubtitleResponse;
import com.rafid.speechtotext.model.OpenAiTranscriptionResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.multipart.MultipartFile;

@Service
@Profile("!local")
public class OpenAiTranscriptionService implements TranscriptionService {

	private static final Logger logger = LoggerFactory.getLogger(OpenAiTranscriptionService.class);

	private static final String OPENAI_BASE_URL = "https://api.openai.com";
	private static final String TRANSCRIPTION_PATH = "/v1/audio/transcriptions";
	private static final String MODEL = "whisper-1";

	private final RestClient restClient;
	private final GlobalStatsService globalStatsService;

	public OpenAiTranscriptionService(RestClient.Builder restClientBuilder, GlobalStatsService globalStatsService,
			@Value("${OPENAI_API_KEY}") String apiKey) {

		/*
		 * Fail safely if TITAN does not supply the required environment value. The key
		 * itself must never appear in this message or in application logs.
		 */
		if (!StringUtils.hasText(apiKey)) {
			throw new IllegalArgumentException("OPENAI_API_KEY is required for OpenAI transcription");
		}

		this.restClient = restClientBuilder.baseUrl(OPENAI_BASE_URL)
				.defaultHeaders(headers -> headers.setBearerAuth(apiKey)).build();
		this.globalStatsService = globalStatsService;
	}

	@Override
	public String transcribe(MultipartFile audio) {
		return requestTranscription(audio).text();
	}
	
	@Override
	public SubtitleResponse transcribeSubtitles(MultipartFile audio) {
		OpenAiTranscriptionResponse response = requestTranscription(audio);

		if (response.segments() == null) {
			throw new IllegalStateException("OpenAI returned no segment timing data");
		}

		List<SubtitleResponse.Cue> subtitles = new ArrayList<>();

		for (OpenAiTranscriptionResponse.Segment segment : response.segments()) {
			boolean likelySilence = segment.noSpeechProb() > 0.6 && segment.avgLogProb() < -1.0;

			if (likelySilence || !StringUtils.hasText(segment.text())) {
				continue;
			}

			subtitles.add(new SubtitleResponse.Cue(segment.start(), segment.end(), segment.text().strip()));
		}

		return new SubtitleResponse(response.duration(), List.copyOf(subtitles));
	}

	/*
	 * this method sends the HTTP request, validates the response, and records
	 * usage. Its new return type allows it to return text and timings together.
	 */
	private OpenAiTranscriptionResponse requestTranscription(MultipartFile audio) {
		MultiValueMap<String, Object> requestBody = new LinkedMultiValueMap<>();

		HttpHeaders fileHeaders = new HttpHeaders();
		fileHeaders.setContentType(resolveContentType(audio));

		/*
		 * OpenAI calls the uploaded part "file", whereas our browser-facing controller
		 * calls its multipart field "audio".
		 */
		requestBody.add("file", new HttpEntity<>(audio.getResource(), fileHeaders));
		requestBody.add("model", MODEL);
		requestBody.add("response_format", "verbose_json");
		requestBody.add("timestamp_granularities[]", "word");
		requestBody.add("timestamp_granularities[]", "segment");

		long startedAt = System.nanoTime();

		/*
		 * Log only safe request metadata. Never log the API key, audio contents or
		 * returned transcription.
		 */
		logger.info("OpenAI transcription request started: {} bytes, content type {}", audio.getSize(),
				audio.getContentType());

		try {
			OpenAiTranscriptionResponse response = restClient.post().uri(TRANSCRIPTION_PATH)
					.contentType(MediaType.MULTIPART_FORM_DATA).body(requestBody).retrieve()
					.body(OpenAiTranscriptionResponse.class);

			if (response == null || response.text() == null) {
				throw new IllegalStateException("OpenAI returned no transcription response");
			}

			Double durationSeconds = response.duration();

			if (durationSeconds == null || !Double.isFinite(durationSeconds) || durationSeconds < 0) {
				throw new IllegalStateException("OpenAI returned an invalid audio duration");
			}

			globalStatsService.recordAudioUsage(durationSeconds);

			logger.info("OpenAI transcription request completed in {} ms with {} characters", elapsedMillis(startedAt),
					response.text().length());

			return response;
		} catch (RestClientResponseException exception) {
			logger.warn("OpenAI returned HTTP {} after {} ms", exception.getStatusCode().value(),
					elapsedMillis(startedAt));
			throw exception;
		} catch (RestClientException exception) {
			logger.warn("OpenAI request failed after {} ms: {}", elapsedMillis(startedAt),
					exception.getClass().getSimpleName());
			throw exception;
		}
	}

	private static long elapsedMillis(long startedAt) {
		return Duration.ofNanos(System.nanoTime() - startedAt).toMillis();
	}

	private MediaType resolveContentType(MultipartFile audio) {
		if (!StringUtils.hasText(audio.getContentType())) {
			return MediaType.APPLICATION_OCTET_STREAM;
		}

		return MediaType.parseMediaType(audio.getContentType());
	}
}
