// Interface shared by the OpenAI and local transcription services.


package com.rafid.speechtotext.service;

import com.rafid.speechtotext.model.SubtitleResponse;
import org.springframework.web.multipart.MultipartFile;

public interface TranscriptionService {

    String transcribe(MultipartFile audio);

    SubtitleResponse transcribeSubtitles(MultipartFile audio);
}