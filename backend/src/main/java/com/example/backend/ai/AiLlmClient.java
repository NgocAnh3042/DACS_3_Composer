package com.example.backend.ai;

import java.util.Map;

/** Abstraction gọi LLM (Groq/Gemini) để test offline bằng mock/stub không cần mạng. */
public interface AiLlmClient {
    record LlmResult(
            Map<String, Object> json,
            String model,
            int promptTokens,
            int completionTokens,
            int totalTokens) { }

    boolean isConfigured();

    LlmResult generateJson(String systemInstruction, Map<String, Object> payload, Map<String, Object> jsonSchema, int maxTokens);

    default LlmResult analyzeImageJson(String systemInstruction, String userText, String imageUrl, int maxTokens) {
        throw new UnsupportedOperationException("Vision analysis is not implemented");
    }
}
