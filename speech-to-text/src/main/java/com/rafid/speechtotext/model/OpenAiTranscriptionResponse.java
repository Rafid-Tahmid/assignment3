// Reads transcript text, duration and word or segment timings from OpenAI's JSON.

package com.rafid.speechtotext.model;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonIgnoreProperties(ignoreUnknown = true)
public record OpenAiTranscriptionResponse(
        String text,
        Double duration,
        List<Word> words,
        List<Segment> segments) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Word(String word, double start, double end) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Segment(
            int id,
            double start,
            double end,
            String text,
            @JsonProperty("avg_logprob") double avgLogProb,
            @JsonProperty("no_speech_prob") double noSpeechProb) {
    }
}