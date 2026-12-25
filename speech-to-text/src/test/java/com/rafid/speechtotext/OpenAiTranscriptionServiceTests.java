// Uses a mock OpenAI server to check uploads, usage and subtitle timing.

// OpenAI Codex assisted with testing this project.

package com.rafid.speechtotext;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import com.rafid.speechtotext.service.GlobalStatsService;
import com.rafid.speechtotext.service.OpenAiTranscriptionService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.rafid.speechtotext.model.SubtitleResponse;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class OpenAiTranscriptionServiceTests {

	@Test
	void sendsAudioToOpenAiAndReturnsTranscribedText() {
		RestClient.Builder restClientBuilder = RestClient.builder();
		MockRestServiceServer mockServer = MockRestServiceServer.bindTo(restClientBuilder).build();

		String testApiKey = UUID.randomUUID().toString();
		GlobalStatsService globalStatsService = new GlobalStatsService();

		OpenAiTranscriptionService service = new OpenAiTranscriptionService(restClientBuilder, globalStatsService,
				testApiKey);

		MockMultipartFile audio = new MockMultipartFile("audio", "recording.webm", "audio/webm",
				"fake audio contents".getBytes(StandardCharsets.UTF_8));

		mockServer.expect(requestTo("https://api.openai.com/v1/audio/transcriptions"))
				.andExpect(method(HttpMethod.POST)).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer " + testApiKey))
				.andExpect(content().contentTypeCompatibleWith(MediaType.MULTIPART_FORM_DATA))
				.andExpect(content().string(containsString("name=\"file\"")))
				.andExpect(content().string(containsString("filename=\"recording.webm\"")))
				.andExpect(content().string(containsString("name=\"model\"")))
				.andExpect(content().string(containsString("\r\n\r\nwhisper-1\r\n")))
				.andExpect(content().string(containsString("name=\"response_format\"")))
				.andExpect(content().string(containsString("\r\n\r\nverbose_json\r\n")))
				.andExpect(content().string(containsString("name=\"timestamp_granularities[]\"")))
				.andExpect(content().string(containsString("\r\n\r\nword\r\n")))
				.andExpect(content().string(containsString("\r\n\r\nsegment\r\n"))).andRespond(withSuccess("""
						{
						  "text": "Expected transcription.",
						  "duration": 2.5,
						  "language": "english",
						  "words": [
						    {
						      "word": "Expected",
						      "start": 0.0,
						      "end": 1.0
						    },
						    {
						      "word": "transcription.",
						      "start": 1.0,
						      "end": 2.5
						    }
						  ],
						  "segments": [
						    {
						      "id": 0,
						      "start": 0.0,
						      "end": 2.5,
						      "text": "Expected transcription.",
						      "avg_logprob": -0.2,
						      "no_speech_prob": 0.01
						    }
						  ]
						}
						""", MediaType.APPLICATION_JSON));

		String transcription = service.transcribe(audio);

		assertEquals("Expected transcription.", transcription);
		assertEquals(2.5, globalStatsService.getUsageSeconds(), 0.000001);

		mockServer.verify();
	}

	@Test
	void silentAudioStillCountsProcessedSeconds() {
		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		GlobalStatsService stats = new GlobalStatsService();
		OpenAiTranscriptionService service = new OpenAiTranscriptionService(builder, stats,
				UUID.randomUUID().toString());
		MockMultipartFile audio = new MockMultipartFile("audio", "silence.wav", "audio/wav", new byte[] { 1 });

		server.expect(requestTo("https://api.openai.com/v1/audio/transcriptions")).andRespond(withSuccess("""
				{"text":"", "duration":1.25, "words":[], "segments":[]}
				""", MediaType.APPLICATION_JSON));

		stats.recordAudioUsage(2.5);
		assertEquals("", service.transcribe(audio));
		assertEquals(3.75, stats.getUsageSeconds(), 0.000001);
		server.verify();
	}

	@Test
	void missingDurationDoesNotChangeUsage() {
		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		GlobalStatsService stats = new GlobalStatsService();
		OpenAiTranscriptionService service = new OpenAiTranscriptionService(builder, stats,
				UUID.randomUUID().toString());
		MockMultipartFile audio = new MockMultipartFile("audio", "recording.wav", "audio/wav", new byte[] { 1 });

		server.expect(requestTo("https://api.openai.com/v1/audio/transcriptions"))
				.andRespond(withSuccess("{\"text\":\"Hello\"}", MediaType.APPLICATION_JSON));

		assertThrows(IllegalStateException.class, () -> service.transcribe(audio));
		assertEquals(0.0, stats.getUsageSeconds(), 0.000001);
		server.verify();
	}

	@ParameterizedTest
	@CsvSource({ "0.8, -1.2, 0", "0.8, -0.3, 1", "0.2, -1.5, 1", "0.6, -1.2, 1", "0.8, -1.0, 1" })
	void filtersSubtitlesUsingBothConfidenceConditions(double noSpeechProb, double avgLogProb, int expectedCount) {

		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

		GlobalStatsService stats = new GlobalStatsService();
		OpenAiTranscriptionService service = new OpenAiTranscriptionService(builder, stats,
				UUID.randomUUID().toString());

		MockMultipartFile audio = new MockMultipartFile("audio", "recording.wav", "audio/wav", new byte[] { 1 });

		String responseJson = """
				{
				  "text": "Hello.",
				  "duration": 2.0,
				  "segments": [
				    {
				      "id": 0,
				      "start": 0.25,
				      "end": 1.75,
				      "text": " Hello. ",
				      "no_speech_prob": %s,
				      "avg_logprob": %s
				    }
				  ]
				}
				""".formatted(noSpeechProb, avgLogProb);

		server.expect(requestTo("https://api.openai.com/v1/audio/transcriptions"))
				.andRespond(withSuccess(responseJson, MediaType.APPLICATION_JSON));

		SubtitleResponse result = service.transcribeSubtitles(audio);

		assertEquals(expectedCount, result.subtitles().size());
		assertEquals(result, service.transcribeSubtitles(audio));

		MockMultipartFile renamedAudio = new MockMultipartFile("audio", "renamed.wav", "audio/wav", new byte[] { 1 });
		assertEquals(result, service.transcribeSubtitles(renamedAudio));
		assertEquals(2.0, result.duration(), 0.000001);

		if (expectedCount == 1) {
			SubtitleResponse.Cue cue = result.subtitles().get(0);

			assertEquals("Hello.", cue.text());
			assertEquals(0.25, cue.start(), 0.000001);
			assertEquals(1.75, cue.end(), 0.000001);
		}

		assertEquals(2.0, stats.getUsageSeconds(), 0.000001);
		server.verify();
	}

	@Test
	void splitsALongCueAtPunctuationUsingTheNextWordsTimestamp() {
		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		GlobalStatsService stats = new GlobalStatsService();
		OpenAiTranscriptionService service = new OpenAiTranscriptionService(builder, stats,
				UUID.randomUUID().toString());
		MockMultipartFile audio = new MockMultipartFile("audio", "recording.wav", "audio/wav", new byte[] { 1 });

		String first = "Meet outside the station at sunset,";
		String second = "and make sure everyone has a ticket before we board.";
		String text = first + " " + second;
		String[] tokens = text.split(" ");
		String wordsJson = IntStream
				.range(0, tokens.length).mapToObj(i -> "{\"word\":\"%s\",\"start\":%s,\"end\":%s}"
						.formatted(tokens[i].replaceAll("[,.]", ""), i * 0.4, i * 0.4 + 0.35))
				.collect(Collectors.joining(","));
		server.expect(requestTo("https://api.openai.com/v1/audio/transcriptions")).andRespond(withSuccess("""
				{"text":"%s", "duration":6.5, "words":[%s],
				 "segments":[{"id":0,"start":0.0,"end":6.5,"text":"%s",
				              "avg_logprob":-0.1,"no_speech_prob":0.0}]}
				""".formatted(text, wordsJson, text), MediaType.APPLICATION_JSON));

		SubtitleResponse result = service.transcribeSubtitles(audio);

		assertEquals(2, result.subtitles().size());
		assertEquals(first, result.subtitles().get(0).text());
		assertEquals(2.35, result.subtitles().get(0).end(), 0.000001);
		assertEquals(second, result.subtitles().get(1).text());
		assertEquals(2.4, result.subtitles().get(1).start(), 0.000001);
		assertEquals(6.5, stats.getUsageSeconds(), 0.000001);
		server.verify();
	}

	@ParameterizedTest
	@CsvSource({ "true, 2", "false, 1" })
	void splitsAnOverlongDurationOnlyWhenUsableWordTimingsExist(boolean hasWordTimings, int expectedCount) {
		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		OpenAiTranscriptionService service = new OpenAiTranscriptionService(builder, new GlobalStatsService(),
				UUID.randomUUID().toString());
		MockMultipartFile audio = new MockMultipartFile("audio", "recording.wav", "audio/wav", new byte[] { 1 });
		String wordsJson = hasWordTimings ? """
				{"word":"Wait","start":0.0,"end":0.8},
				{"word":"for","start":3.2,"end":3.6},
				{"word":"me","start":7.8,"end":8.6}
				""" : "";
		server.expect(requestTo("https://api.openai.com/v1/audio/transcriptions")).andRespond(withSuccess("""
				{"text":"Wait for me.", "duration":9.0, "words":[%s],
				 "segments":[{"id":0,"start":0.0,"end":9.0,"text":"Wait for me.",
				              "avg_logprob":-0.1,"no_speech_prob":0.0}]}
				""".formatted(wordsJson), MediaType.APPLICATION_JSON));

		SubtitleResponse result = service.transcribeSubtitles(audio);

		assertEquals(expectedCount, result.subtitles().size());
		if (hasWordTimings) {
			assertEquals(new SubtitleResponse.Cue(0.0, 3.6, "Wait for"), result.subtitles().get(0));
			assertEquals(new SubtitleResponse.Cue(7.8, 8.8, "me."), result.subtitles().get(1));
		} else {
			assertEquals(new SubtitleResponse.Cue(0.0, 9.0, "Wait for me."), result.subtitles().get(0));
		}
		server.verify();
	}

	@Test
	void rejectsMissingApiKey() {
		GlobalStatsService globalStatsService = new GlobalStatsService();

		assertThrows(IllegalArgumentException.class,
				() -> new OpenAiTranscriptionService(RestClient.builder(), globalStatsService, " "));
	}
}
