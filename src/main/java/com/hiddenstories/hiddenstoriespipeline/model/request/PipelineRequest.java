package com.hiddenstories.hiddenstoriespipeline.model.request;

public record PipelineRequest(
        String episodeId,
        String destination,
        String nextDestination) {
}
