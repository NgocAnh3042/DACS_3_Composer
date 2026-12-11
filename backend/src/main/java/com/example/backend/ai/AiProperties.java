package com.example.backend.ai;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Cấu hình tùy chọn cho module trợ lý AI (đọc từ biến môi trường, không lỗi khi bỏ trống). */
@Component
@ConfigurationProperties(prefix = "foodhub.ai")
public class AiProperties {
    private String provider = "groq";
    private String groqApiKey = "";
    private String groqModel = "openai/gpt-oss-120b";
    private String visionModel = "qwen/qwen3.8-27b";
    private String geminiApiKey = "";
    private String geminiModel = "gemini-2.5-flash";
    private int timeoutMs = 8000;

    public String getProvider() { return provider; }
    public void setProvider(String provider) { this.provider = provider == null ? "groq" : provider.trim(); }
    public String getGroqApiKey() { return groqApiKey; }
    public void setGroqApiKey(String groqApiKey) { this.groqApiKey = groqApiKey == null ? "" : groqApiKey.trim(); }
    public String getGroqModel() { return groqModel; }
    public void setGroqModel(String groqModel) { this.groqModel = groqModel == null || groqModel.isBlank() ? "openai/gpt-oss-120b" : groqModel.trim(); }
    public String getVisionModel() { return visionModel; }
    public void setVisionModel(String visionModel) { this.visionModel = visionModel == null || visionModel.isBlank() ? "qwen/qwen3.8-27b" : visionModel.trim(); }
    public String getGeminiApiKey() { return geminiApiKey; }
    public void setGeminiApiKey(String geminiApiKey) { this.geminiApiKey = geminiApiKey == null ? "" : geminiApiKey.trim(); }
    public String getGeminiModel() { return geminiModel; }
    public void setGeminiModel(String geminiModel) { this.geminiModel = geminiModel == null || geminiModel.isBlank() ? "gemini-2.5-flash" : geminiModel.trim(); }
    public int getTimeoutMs() { return timeoutMs; }
    public void setTimeoutMs(int timeoutMs) { this.timeoutMs = Math.max(1500, Math.min(20000, timeoutMs)); }
}
