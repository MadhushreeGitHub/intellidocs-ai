package com.intellidocs.intellidocs_ai.service.rag;

import com.intellidocs.intellidocs_ai.domain.entity.Conversation;
import com.intellidocs.intellidocs_ai.domain.entity.Message;
import com.intellidocs.intellidocs_ai.domain.entity.MessageSource;
import com.intellidocs.intellidocs_ai.repository.ConversationRepository;
import com.intellidocs.intellidocs_ai.repository.MessageRepository;
import com.intellidocs.intellidocs_ai.repository.MessageSourceRepository;
import com.intellidocs.intellidocs_ai.service.document.EmbeddingService;
import com.intellidocs.intellidocs_ai.service.search.SearchService;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class ConversationService {
    private final PlatformTransactionManager transactionManager;
    private final MessageSourceRepository messageSourceRepository;
    private final ConversationRepository conversationRepository;
    private final MessageRepository messageRepository;
    private final SearchService searchService;
    private final EmbeddingService embeddingService;
    private final ChatService chatService;
    // add to the field list at the top of SearchController:
    private final PromptBuilderService promptBuilderService;
    //private final ConversationService conversationService;

    @Value("${app.rag.history-turns:3}")
    private String historyTurns; //how many recent messages to include

    // A record to carry back what the controller needs
    public record ChatResult(UUID conversationId, UUID messageId,
                             String answer, List<SearchService.ScoredChunk> sources) {}

    //Load the most recent messages for a conversation, oldest first for the prompt
    public List<Message> getRecentHistory(UUID conversationId) {
        var pageable = org.springframework.data.domain.PageRequest.of(0, Integer.parseInt(historyTurns) * 2); // *2: user+assistant per turn
        List<Message> recent = messageRepository.findByConversationIdOrderByCreatedAtDesc(conversationId, pageable);
        java.util.Collections.reverse(recent); //back to chronological order
        return recent;
    }

    // Saves one full Q&A turn: the user question, the assistant answer,
    // and one message_sources row per chunk the answer cited.
    // @Transactional: all writes succeed together or none do
    @Transactional
    public UUID saveTurn(UUID tenantId, UUID userId,UUID conversationId,
                         String question, String answer, List<SearchService.ScoredChunk> citedChunks) {

        // 1. Create the conversation (Day 13: one turn = one new conversation;
        //    Day 14 will reuse an existing conversation for follow-ups)
        UUID convId = conversationId;
        if (convId == null) {
            Conversation conversation = conversationRepository.save(
                    Conversation.builder()
                            .tenantId(tenantId).userId(userId)
                            .title(truncateTitle(question)).build());
            convId = conversation.getId();
        }

        // 2. Save the user's question
        messageRepository.save(Message.builder()
                .conversationId(convId)
                .tenantId(tenantId)
                .role("user")
                .content(question)
                .build());

        //3. Save the assistant's answer
        Message assistantMessage = messageRepository.save(Message.builder()
                .conversationId(convId)
                .tenantId(tenantId)
                .role("assistant")
                .content(answer)
                .build());

        //4. Save one scource row per cited chunk (the citation trail)
        for (SearchService.ScoredChunk scoredChunk : citedChunks) {
            messageSourceRepository.save(MessageSource.builder()
                            .messageId(assistantMessage.getId())
                            .chunkId(scoredChunk.chunk().getId())
                            .score(scoredChunk.score())
                            .build());
        }

        log.info("Saved conversation {} with {} cited sources",
                convId, citedChunks.size());

        return convId;

    }

    private String truncateTitle(String question) {
        return question.length() >= 500?
                question.substring(0, 500):
                question;
    }

    // Full RAG turn: retrieve → augment → generate → save. Returns everything for the response.
    @Transactional
    public ChatResult chat(UUID tenantId, UUID userId, UUID conversationId, String question) {
        // load history if continuing
        List<Message> history = (conversationId != null)
                ? getRecentHistory(conversationId) : List.of();

        // retrieve → augment → generate
        float[] queryVector = embeddingService.embed(question);
        List<SearchService.ScoredChunk> chunks = searchService.semanticSearch(tenantId, queryVector);
        String prompt = promptBuilderService.buildPrompt(question, chunks, history);
        String answer = chatService.generateAnswer(prompt);

        // save (reusing your existing saveTurn logic) — need the assistant messageId back
        UUID convId = (conversationId != null) ? conversationId : createConversation(tenantId, userId, question);
        saveMessage(convId, tenantId, "user", question);
        UUID assistantMsgId = saveMessage(convId, tenantId, "assistant", answer);
        saveSources(assistantMsgId, chunks);

        return new ChatResult(convId, assistantMsgId, answer, chunks);
    }

    public List<Conversation> listConversations(UUID userId) {
        return conversationRepository.findByUserIdOrderByUpdatedAtDesc(userId);
    }

    public List<Message> getHistory(UUID conversationId) {
        return messageRepository.findByConversationIdOrderByCreatedAtAsc(conversationId);
    }

    public List<MessageSource> getSources(UUID messageId) {
        return messageSourceRepository.findByMessageId(messageId);
    }

    public Flux<String> chatStream(UUID tenantId, UUID userId, UUID conversationId, String question) {
        // load history if continuing
        List<Message> history = (conversationId != null)
                ? getRecentHistory(conversationId) : List.of();

        // retrieve → augment → generate
        float[] queryVector = embeddingService.embed(question);
        List<SearchService.ScoredChunk> chunks = searchService.semanticSearch(tenantId, queryVector);
        String prompt = promptBuilderService.buildPrompt(question, chunks, history);
        StringBuilder streamAnswerBuilder = new StringBuilder();

        return chatService
                .generateAnswerStream(prompt)
                .doOnNext(streamAnswerBuilder::append)
                .doOnComplete(() -> {
                    new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                    UUID convId = (conversationId != null) ? conversationId : createConversation(tenantId, userId, question) ;
                    saveMessage(convId, tenantId, "user", question);
                    UUID assistantMsgId = saveMessage(convId, tenantId, "assistant", streamAnswerBuilder.toString());
                    saveSources(assistantMsgId, chunks);
                    });
                });

    }


    // ---- private helpers ----
    private UUID createConversation(UUID tenantId, UUID userId, String firstQuestion) {
        Conversation conversation = conversationRepository.save(
                Conversation.builder()
                        .tenantId(tenantId)
                        .userId(userId)
                        .title(truncateTitle(firstQuestion))
                        .build());
        return conversation.getId();
    }

    private UUID saveMessage(UUID conversationId, UUID tenantId, String role, String content) {
        Message message = messageRepository.save(
                Message.builder()
                        .conversationId(conversationId)
                        .tenantId(tenantId)
                        .role(role)
                        .content(content)
                        .build());
        return message.getId();
    }

    private void saveSources(UUID assistantMessageId, List<SearchService.ScoredChunk> chunks) {
        for (SearchService.ScoredChunk scoredChunk : chunks) {
            messageSourceRepository.save(
                    MessageSource.builder()
                            .messageId(assistantMessageId)
                            .chunkId(scoredChunk.chunk().getId())
                            .score(scoredChunk.score())
                            .build());
        }
    }




}
