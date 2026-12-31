package com.intellidocs.intellidocs_ai.service.rag;


import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.util.stream.Stream;

/***
 * Calls the Ollama chat model (gemma3) to generate an answer
 * from the assembled RAG prompt. this is the "Generation" Step.
 */

@Slf4j
@Service
public class ChatService {

    private final ChatModel chatModel;

    ///Spring AI creates an "OllamaChatModel" bean when chat is enabled.
    /// We qualify it explicity, like we did for the embadding model.

    public ChatService(@Qualifier("ollamaChatModel") ChatModel chatModel){
        this.chatModel = chatModel;
    }

    public String generateAnswer(String propmt){
        log.info("Generating answer for prompt ({} chars)", propmt.length());
        try {
            String answer = chatModel.call(propmt); // sends prompt, returns generated text
            log.info("Generated Answer: ({} chars)", answer.length());
            return answer;
        }catch (Exception e){
            log.error("Generation failed: {}", e.getMessage());
            throw new RuntimeException("Answer generation failed " + e);
        }

    }

    public Flux<String> generateAnswerStream(String prompt){
        log.info("Generating answer stream for prompt ({} chars)", prompt.length());
        try{
            Flux<String> answerFlux = chatModel.stream(prompt);
            log.info("Generated Stream Answer: ({} chars)", prompt.length());
            return answerFlux;
        }catch (Exception e){
            log.error("Answer Stream Generation failed: {}", e.getMessage());
            throw new RuntimeException("Answer Stream Generation failed " + e);
        }

    }




}
