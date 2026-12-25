// Checks when an excerpt can reuse cached cues and when it still needs Whisper.

// OpenAI Codex assisted with testing this project.

package com.rafid.speechtotext;

import com.rafid.speechtotext.model.SubtitleResponse;
import com.rafid.speechtotext.model.SubtitleResponse.Cue;
import com.rafid.speechtotext.service.GlobalStatsService;
import com.rafid.speechtotext.service.OpenAiTranscriptionService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class SubtitleExcerptCachingTests {
    private static final int SAMPLE_RATE = 16_000;
    private static final int SAMPLES_PER_FRAME = 160;
    private static final String ENDPOINT = "https://api.openai.com/v1/audio/transcriptions";

    @Test
    void excerptReusesTwoChunksAndRetimesTheirCues() throws IOException {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GlobalStatsService stats = new GlobalStatsService();
        var service = new OpenAiTranscriptionService(builder, stats, UUID.randomUUID().toString());
        byte[] pcm = sampleAudio(20);

        expectCue(server, "First.", 8, 9);
        expectCue(server, "Second.", 1, 3);
        service.transcribeSubtitles(audioChunk(pcm, 0));
        service.transcribeSubtitles(audioChunk(pcm, 10));

        SubtitleResponse excerpt = service.transcribeSubtitles(audioChunk(pcm, 7));

        assertEquals(10.0, excerpt.duration());
        assertEquals(List.of(new Cue(1.0, 2.0, "First."), new Cue(4.0, 6.0, "Second.")), excerpt.subtitles());
        assertEquals(20.0, stats.getUsageSeconds());
        server.verify();
    }

    @Test
    void incompleteMatchStillCallsWhisper() throws IOException {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GlobalStatsService stats = new GlobalStatsService();
        var service = new OpenAiTranscriptionService(builder, stats, UUID.randomUUID().toString());
        byte[] pcm = sampleAudio(20);

        expectCue(server, "First.", 8, 9);
        expectCue(server, "Full excerpt.", 0, 2);
        service.transcribeSubtitles(audioChunk(pcm, 0));

        SubtitleResponse excerpt = service.transcribeSubtitles(audioChunk(pcm, 7));

        assertEquals(List.of(new Cue(0.0, 2.0, "Full excerpt.")), excerpt.subtitles());
        assertEquals(20.0, stats.getUsageSeconds());
        server.verify();
    }

    private static void expectCue(MockRestServiceServer server, String text, int start, int end) {
        server.expect(requestTo(ENDPOINT)).andRespond(withSuccess("""
                {"text":"%s","duration":10.0,"segments":[
                  {"id":0,"start":%d,"end":%d,"text":"%s","no_speech_prob":0.01,"avg_logprob":-0.2}
                ]}
                """.formatted(text, start, end, text), MediaType.APPLICATION_JSON));
    }

    private static byte[] sampleAudio(int seconds) {
        byte[] pcm = new byte[seconds * SAMPLE_RATE * Short.BYTES];
        Random random = new Random(42);
        for (int index = 0; index < pcm.length; index += Short.BYTES * SAMPLES_PER_FRAME) {
            int gain = random.nextInt(100, 10_000);
            for (int sample = 0; sample < SAMPLES_PER_FRAME; sample++) {
                int value = random.nextInt(-gain, gain);
                int offset = index + sample * Short.BYTES;
                pcm[offset] = (byte) value;
                pcm[offset + 1] = (byte) (value >> 8);
            }
        }
        return pcm;
    }

    private static MockMultipartFile audioChunk(byte[] pcm, int startSecond) throws IOException {
        int start = startSecond * SAMPLE_RATE * Short.BYTES;
        int sampleCount = 10 * SAMPLE_RATE;
        var samples = new ByteArrayInputStream(pcm, start, sampleCount * Short.BYTES);
        var wav = new ByteArrayOutputStream();
        AudioFormat format = new AudioFormat(SAMPLE_RATE, 16, 1, true, false);
        try (var input = new AudioInputStream(samples, format, sampleCount)) {
            AudioSystem.write(input, AudioFileFormat.Type.WAVE, wav);
        }
        return new MockMultipartFile("audio", "chunk.wav", "audio/wav", wav.toByteArray());
    }
}
