package com.hiddenstories.hiddenstoriespipeline.model;

public enum PipelineStatus {
    CREATED,
    RESEARCHING,
    WRITING_SCRIPT,
    REVIEWING,
    GENERATING_VOICE,
    GENERATING_SUBTITLES,
    ASSEMBLING_VIDEO,
    GENERATING_METADATA,
    UPLOADING_YOUTUBE,
    COMPLETED,
    FAILED
}
