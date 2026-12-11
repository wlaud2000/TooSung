package com.project.toosung_back.global.openai.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)   // responseFormat이 null이면 요청에서 빠짐
public record OpenAiChatRequest(
        String model,
        List<Message> messages,
        @JsonProperty("max_tokens") int maxTokens,
        double temperature,
        @JsonProperty("response_format") Map<String, Object> responseFormat
) {
    // 기존 호출부(브리핑·섹터·공시·부동산)용: 응답 형식 지정 없음
    public OpenAiChatRequest(String model, List<Message> messages, int maxTokens, double temperature) {
        this(model, messages, maxTokens, temperature, null);
    }

    public record Message(
            String role,
            String content
    ) {}
}