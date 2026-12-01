package org.phantam.fozminespoofcore.ai.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.logging.Logger;

/**
 * {@link AiProviderAdapter} implementation for Google Gemini {@code generateContent} endpoints
 * with structured JSON output and Gemini 2.5/3.x thinking budget headroom.
 */
public class GeminiProviderAdapter implements AiProviderAdapter {

    static final String DEFAULT_GEMINI_MODELS_BASE = "https://generativelanguage.googleapis.com/v1beta/models/";
    static final String DEFAULT_GEMINI_MODEL = "gemini-2.5-flash";
    static final int REASONING_MIN_TOKEN_HEADROOM = 512;
    static final int GEMINI_25_PRO_MIN_THINKING_BUDGET = 128;
    static final int GEMINI_25_PRO_EXTRA_HEADROOM = 256;

    private final String modelsBaseUrl;

    public GeminiProviderAdapter() {
        this(DEFAULT_GEMINI_MODELS_BASE);
    }

    public GeminiProviderAdapter(String modelsBaseUrl) {
        String base = (modelsBaseUrl != null && !modelsBaseUrl.isBlank())
                ? modelsBaseUrl.trim()
                : DEFAULT_GEMINI_MODELS_BASE;
        this.modelsBaseUrl = base.endsWith("/") ? base : base + "/";
    }

    @Override
    public String providerId() {
        return "GEMINI";
    }

    @Override
    public boolean isReady(String apiKey, String endpoint, String model) {
        return apiKey != null && !apiKey.isBlank();
    }

    @Override
    public PreparedRequest buildRequest(String apiKey,
                                        String endpoint,
                                        String model,
                                        String systemPrompt,
                                        String userPrompt,
                                        int maxTokens,
                                        double temperature,
                                        Duration timeout) {
        return buildRequest(apiKey, endpoint, model, systemPrompt, userPrompt, maxTokens, temperature, timeout, null);
    }

    @Override
    public PreparedRequest buildRequest(String apiKey,
                                        String endpoint,
                                        String model,
                                        String systemPrompt,
                                        String userPrompt,
                                        int maxTokens,
                                        double temperature,
                                        Duration timeout,
                                        JsonObject responseSchema) {
        String effectiveModel = normalizeModelName(model);
        if (effectiveModel == null) {
            effectiveModel = DEFAULT_GEMINI_MODEL;
        }
        String encodedModel = URLEncoder.encode(effectiveModel, StandardCharsets.UTF_8).replace("+", "%20");
        String url = AiProviderAdapter.isValidHttpUri(endpoint)
                ? endpoint.trim()
                : modelsBaseUrl + encodedModel + ":generateContent";

        JsonObject body = buildRequestBody(effectiveModel, systemPrompt, userPrompt, maxTokens, temperature, responseSchema);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Content-Type", "application/json")
                .header("x-goog-api-key", apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .timeout(timeout)
                .build();
        return new PreparedRequest(
                request,
                "Gemini",
                " (model=" + effectiveModel + ")",
                AiProviderAdapter.extractTargetHost(url),
                effectiveModel
        );
    }

    @Override
    public String extractResponseText(String responseBody, Logger logger) {
        return parseGeminiText(responseBody, logger);
    }

    @Override
    public String extractFinishReason(String responseBody) {
        return parseGeminiFinishReason(responseBody);
    }

    static JsonObject buildRequestBody(String modelName,
                                       String systemPrompt,
                                       String userPrompt,
                                       int maxTokens,
                                       double temperature) {
        return buildRequestBody(modelName, systemPrompt, userPrompt, maxTokens, temperature, null);
    }

    static JsonObject buildRequestBody(String modelName,
                                       String systemPrompt,
                                       String userPrompt,
                                       int maxTokens,
                                       double temperature,
                                       JsonObject responseSchema) {
        JsonObject root = new JsonObject();

        if (systemPrompt != null && !systemPrompt.isBlank()) {
            JsonObject sysInstr = new JsonObject();
            JsonArray sysParts = new JsonArray();
            JsonObject sysText = new JsonObject();
            sysText.addProperty("text", systemPrompt);
            sysParts.add(sysText);
            sysInstr.add("parts", sysParts);
            root.add("system_instruction", sysInstr);
        }

        JsonArray contents = new JsonArray();
        JsonObject userTurn = new JsonObject();
        userTurn.addProperty("role", "user");
        JsonArray parts = new JsonArray();
        JsonObject textPart = new JsonObject();
        textPart.addProperty("text", userPrompt != null ? userPrompt : "");
        parts.add(textPart);
        userTurn.add("parts", parts);
        contents.add(userTurn);
        root.add("contents", contents);

        JsonObject genConfig = new JsonObject();
        int baseMaxTokens = Math.max(1, maxTokens);
        int effectiveMaxTokens = baseMaxTokens;
        String lower = modelName != null ? modelName.trim().toLowerCase(Locale.ROOT) : "";
        if (lower.startsWith("gemini-2.5")) {
            JsonObject thinkingConfig = new JsonObject();
            if (lower.contains("flash")) {
                thinkingConfig.addProperty("thinkingBudget", 0);
            } else {
                thinkingConfig.addProperty("thinkingBudget", GEMINI_25_PRO_MIN_THINKING_BUDGET);
                effectiveMaxTokens = Math.max(baseMaxTokens, baseMaxTokens + GEMINI_25_PRO_EXTRA_HEADROOM);
            }
            genConfig.add("thinkingConfig", thinkingConfig);
        } else if (lower.startsWith("gemini-3") || lower.startsWith("gemini-4")) {
            JsonObject thinkingConfig = new JsonObject();
            if (lower.contains("flash")) {
                thinkingConfig.addProperty("thinkingLevel", "minimal");
            } else {
                thinkingConfig.addProperty("thinkingLevel", "low");
                effectiveMaxTokens = Math.max(baseMaxTokens, REASONING_MIN_TOKEN_HEADROOM);
            }
            genConfig.add("thinkingConfig", thinkingConfig);
        }

        genConfig.addProperty("responseMimeType", "application/json");
        if (responseSchema != null) {
            genConfig.add("responseSchema", responseSchema);
        }
        genConfig.addProperty("maxOutputTokens", effectiveMaxTokens);
        genConfig.addProperty("temperature", temperature);
        root.add("generationConfig", genConfig);

        return root;
    }

    static String parseGeminiFinishReason(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonObject()) {
                return null;
            }
            JsonObject root = parsed.getAsJsonObject();
            JsonElement candidatesEl = root.get("candidates");
            if (candidatesEl != null && candidatesEl.isJsonArray() && !candidatesEl.getAsJsonArray().isEmpty()) {
                JsonObject first = candidatesEl.getAsJsonArray().get(0).getAsJsonObject();
                JsonElement reasonEl = first.get("finishReason");
                if (reasonEl != null && reasonEl.isJsonPrimitive()) {
                    String reason = reasonEl.getAsString();
                    if (!reason.isBlank()) {
                        return reason.trim();
                    }
                }
            }
            JsonElement feedbackEl = root.get("promptFeedback");
            if (feedbackEl != null && feedbackEl.isJsonObject()) {
                JsonElement blockEl = feedbackEl.getAsJsonObject().get("blockReason");
                if (blockEl != null && blockEl.isJsonPrimitive()) {
                    String block = blockEl.getAsString();
                    if (!block.isBlank()) {
                        return "PROMPT_BLOCKED:" + block.trim();
                    }
                }
            }
            return null;
        } catch (Exception ignored) {
            return null;
        }
    }

    static String normalizeModelName(String rawModelName) {
        if (rawModelName == null) {
            return null;
        }
        String trimmed = rawModelName.trim();
        if (trimmed.regionMatches(true, 0, "models/", 0, "models/".length())) {
            trimmed = trimmed.substring("models/".length()).trim();
        }
        return trimmed.isEmpty() ? null : trimmed;
    }

    static String parseGeminiText(String json, Logger log) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonObject()) {
                return null;
            }
            JsonObject root = parsed.getAsJsonObject();
            JsonElement candidatesEl = root.get("candidates");
            if (candidatesEl == null || !candidatesEl.isJsonArray() || candidatesEl.getAsJsonArray().isEmpty()) {
                return null;
            }
            JsonObject first = candidatesEl.getAsJsonArray().get(0).getAsJsonObject();
            JsonElement contentEl = first.get("content");
            if (contentEl == null || !contentEl.isJsonObject()) {
                return null;
            }
            JsonElement partsEl = contentEl.getAsJsonObject().get("parts");
            if (partsEl == null || !partsEl.isJsonArray()) {
                return null;
            }
            StringBuilder combined = new StringBuilder();
            for (JsonElement partEl : partsEl.getAsJsonArray()) {
                if (partEl == null || !partEl.isJsonObject()) {
                    continue;
                }
                JsonObject partObj = partEl.getAsJsonObject();
                JsonElement thoughtEl = partObj.get("thought");
                if (thoughtEl != null && thoughtEl.isJsonPrimitive() && thoughtEl.getAsBoolean()) {
                    continue;
                }
                JsonElement textEl = partObj.get("text");
                if (textEl != null && textEl.isJsonPrimitive()) {
                    combined.append(textEl.getAsString());
                }
            }
            return combined.isEmpty() ? null : combined.toString();
        } catch (Exception e) {
            if (log != null) {
                log.warning("[AiApiClient] Failed to parse Gemini response JSON: "
                        + AiProviderAdapter.redactSecret(e.getClass().getSimpleName() + ": " + e.getMessage(), null));
            }
            return null;
        }
    }
}
