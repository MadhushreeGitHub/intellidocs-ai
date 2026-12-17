package com.intellidocs.intellidocs_ai.dto.response;

import lombok.Builder;
import lombok.Data;

import java.util.List;
import java.util.UUID;

@Data
@Builder
public class ChatResponse {
    private UUID conversationId;
    private UUID messageId;           // the assistant message's id
    private String answer;
    private List<SourceDto> sources;   // the citations, inline

    @Data
    @Builder
    public static class SourceDto {
        private UUID chunkId;
        private UUID documentId;
        private double score;
        private String preview;            // first ~120 chars of the cited chunk
    }
}
