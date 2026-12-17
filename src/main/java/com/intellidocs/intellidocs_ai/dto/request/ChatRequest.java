package com.intellidocs.intellidocs_ai.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class ChatRequest {
    @NotBlank(message = "Query cannot be blank")
    @Size(max = 2000, message = "Question must be under 2000 characters")
    private String question;
}
