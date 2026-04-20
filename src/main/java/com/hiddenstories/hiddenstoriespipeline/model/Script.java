package com.hiddenstories.hiddenstoriespipeline.model;

import lombok.Data;

import java.util.List;

@Data
public class Script {
    private String rawText;             // full script with markers
    private String ssmlText;            // converted to SSML for ElevenLabs
    private String cleanText;           // no markers, for subtitle reference
    private int wordCount;
    private int estimatedDurationSec;
    private List<VocabItem> keyVocab;
    private List<String> reviewFlags;   // flagged sentences from review step
}
