// Sends uploads to Whisper and reuses cached cues for matching audio.

package com.rafid.speechtotext.service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

import com.rafid.speechtotext.model.SubtitleResponse;
import com.rafid.speechtotext.model.OpenAiTranscriptionResponse;
import com.rafid.speechtotext.service.SubtitleExcerptMatcher.CachedChunk;
import com.rafid.speechtotext.service.SubtitleExcerptMatcher.Signature;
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
	// This stores up to 512 subtitle results in server memory. When it fills up, it
	// drops the result used least recently.
	private static final int MAX_CACHED_CHUNKS = 512;

	private final Map<String, CachedChunk> subtitleCache = Collections
			.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
				@Override
				protected boolean removeEldestEntry(Map.Entry<String, CachedChunk> eldest) {
					return size() > MAX_CACHED_CHUNKS;
				}
			});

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
	public SubtitleResponse transcribeSubtitles(MultipartFile audio) { // cache lookup
		byte[] audioBytes = readAudioBytes(audio);
		String cacheKey = subtitleCacheKey(audioBytes);
		CachedChunk cached = subtitleCache.get(cacheKey);

		if (cached != null) {
			return cached.response();
		}

		Signature signature = SubtitleExcerptMatcher.signature(audioBytes);
		if (signature != null) {
			List<CachedChunk> cachedChunks;
			synchronized (subtitleCache) {
				cachedChunks = List.copyOf(subtitleCache.values());
			}
			SubtitleResponse excerpt = SubtitleExcerptMatcher.find(signature, cachedChunks);
			if (excerpt != null) {
				return cacheSubtitles(cacheKey, null, excerpt);
			}
		}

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

			subtitles.addAll(SubtitleCueSplitter.split(segment, response.words()));
		}

		SubtitleResponse result = new SubtitleResponse(response.duration(), List.copyOf(subtitles));
		return cacheSubtitles(cacheKey, signature, result);
	}

	private SubtitleResponse cacheSubtitles(String key, Signature signature, SubtitleResponse response) {
		CachedChunk previous = subtitleCache.putIfAbsent(key, new CachedChunk(signature, response));
		return previous == null ? response : previous.response();
	}

	private static byte[] readAudioBytes(MultipartFile audio) {
		try {
			return audio.getBytes();
		} catch (IOException exception) {
			throw new UncheckedIOException("Could not read audio for subtitle caching", exception);
		}
	}

	// calculates the SHA-256 fingerprint from the audio bytes. This is the part
	// that makes renaming the file work.
	private static String subtitleCacheKey(byte[] audioBytes) {
		try {
			// .digest(audioBytes) feeds the audio bytes into that hasher. It produces a 32-byte
			// fingerprint. The exact same input bytes always produce the same fingerprint.
			byte[] hash = MessageDigest.getInstance("SHA-256").digest(audioBytes);
			return HexFormat.of().formatHex(hash);
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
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
		logger.debug("OpenAI transcription request started: {} bytes, content type {}", audio.getSize(),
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

			logger.debug("OpenAI transcription request completed in {} ms with {} characters", elapsedMillis(startedAt),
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
