package com.example.backend.ai;

import com.example.backend.api.ApiException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Client gọi Groq OpenAI-compatible API hoặc Google Gemini API với timeout an toàn. */
@Component
public class HttpAiLlmClient implements AiLlmClient {
    private static final String GROQ_URL = "https://api.groq.com/openai/v1/chat/completions";
    private static final String GEMINI_BASE = "https://generativelanguage.googleapis.com/v1beta/models/";

    private final AiProperties props;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public HttpAiLlmClient(AiProperties props, ObjectMapper objectMapper) {
        this.props = props;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();
    }

    @Override
    public boolean isConfigured() {
        return !props.getGroqApiKey().isBlank() || !props.getGeminiApiKey().isBlank();
    }

    @Override
    public LlmResult generateJson(String systemInstruction, Map<String, Object> payload, Map<String, Object> jsonSchema, int maxTokens) {
        String pref = props.getProvider().toLowerCase(Locale.ROOT);
        boolean useGemini = "gemini".equals(pref)
                ? !props.getGeminiApiKey().isBlank()
                : props.getGroqApiKey().isBlank() && !props.getGeminiApiKey().isBlank();

        if (!useGemini && props.getGroqApiKey().isBlank()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "provider_unconfigured", "Tính năng tư vấn đang chờ cấu hình khóa AI trên máy chủ.");
        }
        if (useGemini) {
            return callGemini(systemInstruction, payload, jsonSchema, maxTokens);
        }
        return callGroq(systemInstruction, payload, jsonSchema, maxTokens);
    }

    @Override
    public LlmResult analyzeImageJson(String systemInstruction, String userText, String imageUrl, int maxTokens) {
        if (props.getGroqApiKey().isBlank()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "vision_unconfigured",
                    "Tính năng nhận diện ảnh món ăn đang chờ cấu hình khóa AI trên máy chủ.");
        }
        try {
            Map<String, Object> reqBody = new LinkedHashMap<>();
            reqBody.put("model", props.getVisionModel());
            reqBody.put("temperature", 0.2);
            reqBody.put("max_completion_tokens", Math.max(500, maxTokens));
            reqBody.put("response_format", Map.of("type", "json_object"));
            reqBody.put("messages", List.of(
                    Map.of("role", "system", "content", systemInstruction),
                    Map.of("role", "user", "content", List.of(
                            Map.of("type", "text", "text", userText),
                            Map.of("type", "image_url", "image_url", Map.of("url", imageUrl))))));

            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(GROQ_URL))
                    .timeout(Duration.ofMillis(Math.max(props.getTimeoutMs(), 15000)))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + props.getGroqApiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(reqBody)))
                    .build();

            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,
                        "vision_http_" + resp.statusCode(),
                        "AI nhận diện hình ảnh đang bận, bạn thử gửi lại ảnh sau vài giây nhé.");
            }
            JsonNode root = objectMapper.readTree(resp.body());
            JsonNode usage = root.path("usage");
            int pt = usage.path("prompt_tokens").asInt(0);
            int ct = usage.path("completion_tokens").asInt(0);
            int tt = usage.path("total_tokens").asInt(0);
            String content = root.path("choices").path(0).path("message").path("content").asString("");
            if (content.isBlank()) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "vision_invalid_json",
                        "AI chưa đọc trọn vẹn hình ảnh này. Bạn thử chụp rõ món ăn hơn nhé.");
            }
            int firstBrace = content.indexOf('{');
            int lastBrace = content.lastIndexOf('}');
            String jsonPart = (firstBrace >= 0 && lastBrace > firstBrace)
                    ? content.substring(firstBrace, lastBrace + 1)
                    : content;
            Map<String, Object> parsed = objectMapper.readValue(jsonPart, new TypeReference<>() { });
            return new LlmResult(parsed, props.getVisionModel(), pt, ct, tt);
        } catch (ApiException ex) {
            throw ex;
        } catch (HttpTimeoutException ex) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "vision_timeout",
                    "AI nhận diện hình ảnh phản hồi quá lâu, vui lòng thử lại.");
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "vision_invalid_json",
                    "AI chưa đọc trọn vẹn hình ảnh này. Bạn thử chụp rõ món ăn hơn nhé.");
        }
    }

    private LlmResult callGroq(String systemInstruction, Map<String, Object> payload, Map<String, Object> jsonSchema, int maxTokens) {
        try {
            Map<String, Object> schemaCopy = new LinkedHashMap<>(jsonSchema);
            schemaCopy.put("additionalProperties", false);

            Map<String, Object> reqBody = new LinkedHashMap<>();
            reqBody.put("model", props.getGroqModel());
            reqBody.put("messages", List.of(
                    Map.of("role", "system", "content", systemInstruction),
                    Map.of("role", "user", "content", objectMapper.writeValueAsString(payload))));
            reqBody.put("temperature", 0.5);
            reqBody.put("reasoning_effort", "low");
            reqBody.put("max_completion_tokens", Math.max(1536, maxTokens));
            reqBody.put("response_format", Map.of(
                    "type", "json_schema",
                    "json_schema", Map.of("name", "meal_advice", "strict", true, "schema", schemaCopy)));

            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(GROQ_URL))
                    .timeout(Duration.ofMillis(props.getTimeoutMs()))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + props.getGroqApiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(reqBody)))
                    .build();

            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            int status = resp.statusCode();
            if (status != 200) {
                String reason = switch (status) {
                    case 429 -> "provider_quota";
                    case 401, 403 -> "provider_access";
                    default -> "provider_http_" + status;
                };
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, reason, "Groq chưa thể xử lý yêu cầu.");
            }
            JsonNode root = objectMapper.readTree(resp.body());
            JsonNode usage = root.path("usage");
            int pt = usage.path("prompt_tokens").asInt(0);
            int ct = usage.path("completion_tokens").asInt(0);
            int tt = usage.path("total_tokens").asInt(0);

            JsonNode choice = root.path("choices").path(0);
            String finish = choice.path("finish_reason").asString("");
            String content = choice.path("message").path("content").asString("");
            if (!"stop".equals(finish) || content.isBlank()) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "invalid_plan", "Groq trả kết quả chưa hoàn chỉnh.");
            }
            Map<String, Object> parsed = objectMapper.readValue(content, new TypeReference<>() { });
            return new LlmResult(parsed, props.getGroqModel(), pt, ct, tt);
        } catch (ApiException ex) {
            throw ex;
        } catch (HttpTimeoutException ex) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "provider_timeout", "Groq phản hồi quá lâu.");
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "provider_error", "Groq tạm thời gián đoạn.");
        }
    }

    private LlmResult callGemini(String systemInstruction, Map<String, Object> payload, Map<String, Object> jsonSchema, int maxTokens) {
        try {
            String model = props.getGeminiModel();
            Map<String, Object> genConfig = new LinkedHashMap<>();
            genConfig.put("temperature", 0.1);
            genConfig.put("maxOutputTokens", maxTokens);
            genConfig.put("responseMimeType", "application/json");
            genConfig.put("responseJsonSchema", jsonSchema);
            if (model.startsWith("gemini-2.5-flash")) {
                genConfig.put("thinkingConfig", Map.of("thinkingBudget", 0));
            }

            Map<String, Object> reqBody = new LinkedHashMap<>();
            reqBody.put("systemInstruction", Map.of("parts", List.of(Map.of("text", systemInstruction))));
            reqBody.put("contents", List.of(Map.of("role", "user",
                    "parts", List.of(Map.of("text", objectMapper.writeValueAsString(payload))))));
            reqBody.put("generationConfig", genConfig);

            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(GEMINI_BASE + model + ":generateContent"))
                    .timeout(Duration.ofMillis(props.getTimeoutMs()))
                    .header("Content-Type", "application/json")
                    .header("x-goog-api-key", props.getGeminiApiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(reqBody)))
                    .build();

            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            int status = resp.statusCode();
            if (status == 429) {
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "provider_quota", "Gemini đang hết hạn mức hoặc quá tải. Vui lòng thử lại sau.");
            }
            if (status != 200) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "provider_http_" + status, "Chưa kết nối được Gemini. Vui lòng thử lại.");
            }
            JsonNode root = objectMapper.readTree(resp.body());
            JsonNode candidate = root.path("candidates").path(0);
            if (!"STOP".equals(candidate.path("finishReason").asString(""))) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "incomplete_output", "Gemini chưa tạo được gợi ý hoàn chỉnh. Hãy đổi cách hỏi.");
            }
            StringBuilder text = new StringBuilder();
            for (JsonNode part : candidate.path("content").path("parts")) {
                if (!part.path("thought").asBoolean(false)) {
                    text.append(part.path("text").asString(""));
                }
            }
            Map<String, Object> parsed = objectMapper.readValue(text.toString(), new TypeReference<>() { });
            return new LlmResult(parsed, model, 0, 0, 0);
        } catch (ApiException ex) {
            throw ex;
        } catch (HttpTimeoutException ex) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "provider_timeout", "Gemini phản hồi quá lâu. Vui lòng thử lại sau ít phút.");
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "provider_error", "Chưa kết nối được Gemini. Vui lòng thử lại.");
        }
    }
}
