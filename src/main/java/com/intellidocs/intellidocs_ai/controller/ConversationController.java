package com.intellidocs.intellidocs_ai.controller;

import com.intellidocs.intellidocs_ai.common.ApiResponse;
import com.intellidocs.intellidocs_ai.dto.request.ChatRequest;
import com.intellidocs.intellidocs_ai.dto.response.ChatResponse;
import com.intellidocs.intellidocs_ai.service.rag.ConversationService;
import com.intellidocs.intellidocs_ai.tenant.TenantContext;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/conversations")
@RequiredArgsConstructor
public class ConversationController {

    private final ConversationService conversationService;

    // Start a NEW conversation with the first question
    @PostMapping
    public ResponseEntity<ApiResponse<ChatResponse>> start(@Valid @RequestBody ChatRequest request) {
        return ResponseEntity.ok(ApiResponse.ok("answer generated",
                runChat(null, request.getQuestion())));
    }

    // Ask a FOLLOW-UP in an existing conversation
    @PostMapping("/{conversationId}/messages")
    public ResponseEntity<ApiResponse<ChatResponse>> followUp(
            @PathVariable UUID conversationId,
            @Valid @RequestBody ChatRequest request) {
        return ResponseEntity.ok(ApiResponse.ok("answer generated",
                runChat(conversationId, request.getQuestion())));
    }

    // LIST my conversations
    @GetMapping
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> list() {
        List<Map<String, Object>> conversations = conversationService
                .listConversations(currentUserId()).stream()
                .map(c -> Map.<String, Object>of(
                        "id", c.getId(),
                        "title", c.getTitle(),
                        "updatedAt", c.getUpdatedAt()))
                .toList();
        return ResponseEntity.ok(ApiResponse.ok("conversations", conversations));
    }

    // GET one conversation's full message history
    @GetMapping("/{conversationId}")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> history(
            @PathVariable UUID conversationId) {
        List<Map<String, Object>> messages = conversationService
                .getHistory(conversationId).stream()
                .map(m -> Map.<String, Object>of(
                        "role", m.getRole(),
                        "content", m.getContent(),
                        "createdAt", m.getCreatedAt()))
                .toList();
        return ResponseEntity.ok(ApiResponse.ok("history", messages));
    }

    // GET answer in stream
    @PostMapping(value = "/{conversationId}/messages/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<String> stream(@PathVariable UUID conversationId, @Valid @RequestBody ChatRequest request){
        UUID userId = currentUserId();
        UUID tenantId =  currentTenantId();
         return conversationService.chatStream(tenantId,
                 userId,
                 conversationId,
                 request.getQuestion());

    }

    // --- helpers ---
    private ChatResponse runChat(UUID conversationId, String question) {
        UUID tenantId = UUID.fromString(TenantContext.getTenantId());
        ConversationService.ChatResult result = conversationService.chat(tenantId, currentUserId(), conversationId, question);

        List<ChatResponse.SourceDto> sources = result.sources().stream()
                .map(sc -> ChatResponse.SourceDto.builder()
                        .chunkId(sc.chunk().getId())
                        .documentId(sc.chunk().getDocumentId())
                        .score(sc.score())
                        .preview(sc.chunk().getContent().substring(0,
                                Math.min(120, sc.chunk().getContent().length())))
                        .build())
                .toList();

        return ChatResponse.builder()
                .conversationId(result.conversationId())
                .messageId(result.messageId())
                .answer(result.answer())
                .sources(sources)
                .build();
    }

    private UUID currentUserId() {
        return UUID.fromString(
                SecurityContextHolder.getContext().getAuthentication().getPrincipal().toString());
    }

    private UUID currentTenantId() {
        return UUID.fromString(TenantContext.getTenantId());
    }
}
