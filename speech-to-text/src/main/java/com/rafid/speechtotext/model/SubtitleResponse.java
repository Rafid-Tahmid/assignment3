// Subtitle response with the audio duration and a list of timed cues.

package com.rafid.speechtotext.model;

import java.util.List;

public record SubtitleResponse(
        double duration,
        List<Cue> subtitles) {

    public record Cue(
            double start,
            double end,
            String text) {
    }
}