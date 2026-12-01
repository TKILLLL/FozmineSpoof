package org.phantam.fozminespoofcore.ai.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * {@link AiProviderAdapter} implementation for OpenAI, Groq, and OpenAI-compatible custom
 * Chat Completions endpoints (Ollama, LM Studio, vLLM, etc.) with {@code response_format: json_object}.
 */
public class OpenAiCompatibleProviderAdapter implements AiProviderAdapter {

    static final String DEFAULT_OPENAI_ENDPOINT = "https://api.openai.com/v1/chat/completions";
    static final String DEFAULT_GROQ_ENDPOINT = "https://api.groq.com/openai/v1/chat/completions";
    static final String DEFAULT_OPENAI_MODEL = "gpt-4o-mini";
    static final String DEFAULT_GROQ_MODEL = "llama-3.3-70b-versatile";
    static final int REASONING_MIN_TOKEN_HEADROOM = 512;

    private final String providerId;
    private final String providerLabel;
    private final String defaultEndpoint;
    private final String defaultModel;
    private final boolean useMaxCompletionTokens;
    private final boolean requiresApiKey;
    private final boolean appendChatCompletionsPath;

    public OpenAiCompatibleProviderAdapter(String providerId,
                                           String providerLabel,
                                           String defaultEndpoint,
                                           String defaultModel,
                                           boolean useMaxCompletionTokens,
                                           boolean requiresApiKey,
                                           boolean appendChatCompletionsPath) {
        this.providerId = Objects.requireNonNull(providerId, "providerId");
        this.providerLabel = (providerLabel != null && !providerLabel.isBlank()) ? providerLabel : providerId;
        this.defaultEndpoint = defaultEndpoint != null ? defaultEndpoint.trim() : "";
        this.defaultModel = defaultModel != null ? defaultModel.trim() : "";
        this.useMaxCompletionTokens = useMaxCompletionTokens;
        this.requiresApiKey = requiresApiKey;
        this.appendChatCompletionsPath = appendChatCompletionsPath;
    }

    public static OpenAiCompatibleProviderAdapter openAi(String endpointOverride) {
        String ep = (endpointOverride != null && !endpointOverride.isBlank())
                ? endpointOverride.trim() : DEFAULT_OPENAI_ENDPOINT;
        return new OpenAiCompatibleProviderAdapter(
                "OPENAI", "OpenAI", ep, DEFAULT_OPENAI_MODEL, true, true, false
        );
    }

    public static OpenAiCompatibleProviderAdapter groq(String endpointOverride) {
        String ep = (endpointOverride != null && !endpointOverride.isBlank())
                ? endpointOverride.trim() : DEFAULT_GROQ_ENDPOINT;
        return new OpenAiCompatibleProviderAdapter(
                "GROQ", "Groq", ep, DEFAULT_GROQ_MODEL, false, true, false
        );
    }

    public static OpenAiCompatibleProviderAdapter custom() {
        return new OpenAiCompatibleProviderAdapter(
                "CUSTOM", "Custom endpoint", "", "", false, false, true
        );
    }

    @Override
    public String providerId() {
        return providerId;
    }

    @Override
    public boolean isReady(String apiKey, String endpoint, String model) {
        if (requiresApiKey) {
            return apiKey != null && !apiKey.isBlank();
        }
        return AiProviderAdapter.isValidHttpUri(endpoint) && model != null && !model.isBlank();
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
        String effectiveModel = (model != null && !model.isBlank()) ? model.trim() : defaultModel;
        String url;
        if (appendChatCompletionsPath) {
            url = resolveCustomChatCompletionsUrl(endpoint);
        } else {
            url = AiProviderAdapter.isValidHttpUri(endpoint) ? endpoint.trim() : defaultEndpoint;
        }

        JsonObject body = buildRequestBody(
                effectiveModel, systemPrompt, userPrompt, maxTokens, temperature, useMaxCompletionTokens);
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .timeout(timeout);
        if (apiKey != null && !apiKey.isBlank()) {
            builder.header("Authorization", "Bearer " + apiKey);
        }

        return new PreparedRequest(
                builder.build(),
                providerLabel,
                " (model=" + effectiveModel + ")",
                AiProviderAdapter.extractTargetHost(url),
                effectiveModel
        );
    }

    @Override
    public String extractResponseText(String responseBody, Logger logger) {
        return parseOpenAiText(responseBody, providerLabel, logger);
    }

    @Override
    public String extractFinishReason(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return null;
        }
        try {
            JsonElement parsed = JsonParser.parseString(responseBody);
            if (!parsed.isJsonObject()) {
                return null;
            }
            JsonElement choicesEl = parsed.getAsJsonObject().get("choices");
            if (choicesEl == null || !choicesEl.isJsonArray() || choicesEl.getAsJsonArray().isEmpty()) {
                return null;
            }
            JsonObject first = choicesEl.getAsJsonArray().get(0).getAsJsonObject();
            JsonElement reasonEl = first.get("finish_reason");
            if (reasonEl != null && reasonEl.isJsonPrimitive()) {
                String reason = reasonEl.getAsString();
                return reason.isBlank() ? null : reason.trim();
            }
            return null;
        } catch (Exception ignored) {
            return null;
        }
    }

    static JsonObject buildRequestBody(String modelName,
                                       String systemPrompt,
                                       String userPrompt,
                                       int maxTokens,
                                       double temperature,
                                       boolean useMaxCompletionTokens) {
        JsonObject root = new JsonObject();
        root.addProperty("model", modelName);

        JsonArray messages = new JsonArray();
        if (systemPrompt != null && !systemPrompt.isBlank()) {
            JsonObject sysObj = new JsonObject();
            sysObj.addProperty("role", "system");
            sysObj.addProperty("content", systemPrompt);
            messages.add(sysObj);
        }
        JsonObject userObj = new JsonObject();
        userObj.addProperty("role", "user");
        userObj.addProperty("content", userPrompt != null ? userPrompt : "");
        messages.add(userObj);
        root.add("messages", messages);

        JsonObject responseFormat = new JsonObject();
        responseFormat.addProperty("type", "json_object");
        root.add("response_format", responseFormat);

        int safeTokens = Math.max(1, maxTokens);
        if (useMaxCompletionTokens) {
            if (isOpenAiReasoningModel(modelName)) {
                root.addProperty("max_completion_tokens", Math.max(safeTokens, REASONING_MIN_TOKEN_HEADROOM));
            } else {
                root.addProperty("max_completion_tokens", safeTokens);
                root.addProperty("temperature", temperature);
            }
        } else {
            root.addProperty("max_tokens", safeTokens);
            root.addProperty("temperature", temperature);
        }

        return root;
    }

    static boolean isOpenAiReasoningModel(String modelName) {
        if (modelName == null) {
            return false;
        }
        String lower = modelName.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("o1")
                || lower.startsWith("o3")
                || lower.startsWith("o4")
                || lower.startsWith("gpt-5");
    }

    static String resolveCustomChatCompletionsUrl(String rawApiUrl) {
        if (rawApiUrl == null) {
            return "";
        }
        String normalized = rawApiUrl.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized.endsWith("/chat/completions")
                ? normalized
                : normalized + "/chat/completions";
    }

    static String parseOpenAiText(String json, String providerLabel, Logger log) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonObject()) {
                return null;
            }
            JsonObject root = parsed.getAsJsonObject();
            JsonElement choicesEl = root.get("choices");
            if (choicesEl == null || !choicesEl.isJsonArray() || choicesEl.getAsJsonArray().isEmpty()) {
                return null;
            }
            JsonObject first = choicesEl.getAsJsonArray().get(0).getAsJsonObject();
            JsonElement messageEl = first.get("message");
            if (messageEl == null || !messageEl.isJsonObject()) {
                return null;
            }
            JsonElement contentEl = messageEl.getAsJsonObject().get("content");
            if (contentEl != null && contentEl.isJsonPrimitive()) {
                String content = contentEl.getAsString();
                return content.isBlank() ? null : content;
            }
            return null;
        } catch (Exception e) {
            if (log != null) {
                log.warning("[AiApiClient] Failed to parse " + providerLabel + " response JSON: "
                        + AiProviderAdapter.redactSecret(e.getClass().getSimpleName() + ": " + e.getMessage(), null));
            }
            return null;
        }
    }
}
