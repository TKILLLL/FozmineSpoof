package org.phantam.fozminespoofcore.chat.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.config.AiConfig;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

/**
 * Service for fetching AI responses from various providers (OpenAI, Gemini, Custom).
 * Supports conversation memory history.
 */
public class AiProviderService {

    private static final String PLACEHOLDER_API_KEY = "YOUR_API_KEY_HERE";
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(6);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(8);

    private final HttpClient httpClient;
    private final Logger logger;

    public record ChatMessage(String role, String content, long timestamp) {}

    public AiProviderService(Logger logger) {
        this.logger = (logger != null) ? logger : Logger.getLogger(AiProviderService.class.getName());
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .build();
    }

    public CompletableFuture<String> fetchAiResponseAsync(AiConfig config, String systemPrompt, List<ChatMessage> history, String userMessage) {
        if (config == null || userMessage == null || userMessage.isBlank()) {
            return CompletableFuture.completedFuture(null);
        }

        String provider = config.getModelProvider() == null
                ? "GPT" : config.getModelProvider().toUpperCase(Locale.ROOT);
        DebugLogger.log(logger, "AiProviderService: fetching with provider: %s (History size: %d)", provider, history != null ? history.size() : 0);

        return switch (provider) {
            case "GEMINI" -> fetchGeminiAsync(config, systemPrompt, history, userMessage);
            case "CUSTOM" -> fetchCustomLocalAsync(config, systemPrompt, history, userMessage);
            default -> fetchOpenAiAsync(config, systemPrompt, history, userMessage);
        };
    }

    // --------------------- OpenAI ---------------------

    private CompletableFuture<String> fetchOpenAiAsync(AiConfig config, String systemPrompt, List<ChatMessage> history, String userMessage) {
        var gpt = config.getGptConfig();
        if (gpt == null) {
            logger.warning("[AiProviderService] OpenAI configuration is missing.");
            return CompletableFuture.completedFuture(null);
        }

        String apiKey = sanitizeApiKey(config.getApiKey());
        if (apiKey == null) {
            logger.warning("[AiProviderService] OpenAI API key is not configured.");
            return CompletableFuture.completedFuture(null);
        }

        try {
            JsonArray messagesArray = buildOpenAiMessages(systemPrompt, history, userMessage);

            JsonObject root = new JsonObject();
            root.addProperty("model", gpt.modelName());
            root.add("messages", messagesArray);
            root.addProperty("max_tokens", gpt.maxTokens());
            root.addProperty("temperature", gpt.temperature());
            root.addProperty("presence_penalty", gpt.presencePenalty());
            root.addProperty("frequency_penalty", gpt.frequencyPenalty());

            String jsonPayload = root.toString();
            DebugLogger.logFine(logger, "AiProviderService: OpenAI request prepared (history=%d, promptLength=%d)",
                    history != null ? history.size() : 0, userMessage.length());

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.openai.com/v1/chat/completions"))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                    .timeout(REQUEST_TIMEOUT)
                    .build();

            return httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                    .thenApply(response -> {
                        if (response.statusCode() == 200) {
                            return parseOpenAIResponse(response.body());
                        }
                        logger.warning("[AiProviderService] OpenAI HTTP " + response.statusCode()
                                + ": " + summarizeErrorBody(response.body(), apiKey));
                        return null;
                    })
                    .exceptionally(ex -> {
                        logger.warning("[AiProviderService] OpenAI request failed: "
                                + redactSecret(ex.getMessage(), apiKey));
                        return null;
                    });
        } catch (Exception e) {
            logger.warning("[AiProviderService] Failed to build OpenAI request: "
                    + redactSecret(e.getMessage(), apiKey));
            return CompletableFuture.completedFuture(null);
        }
    }

    static String parseOpenAIResponse(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonObject()) return null;
            JsonObject root = parsed.getAsJsonObject();

            JsonElement choicesEl = root.get("choices");
            if (choicesEl == null || !choicesEl.isJsonArray()) return null;
            JsonArray choices = choicesEl.getAsJsonArray();
            if (choices.isEmpty() || !choices.get(0).isJsonObject()) return null;

            JsonObject first = choices.get(0).getAsJsonObject();
            JsonElement messageEl = first.get("message");
            if (messageEl == null || !messageEl.isJsonObject()) return null;

            JsonElement contentEl = messageEl.getAsJsonObject().get("content");
            if (contentEl == null || contentEl.isJsonNull() || !contentEl.isJsonPrimitive()) {
                return null;
            }
            return contentEl.getAsString();
        } catch (Exception e) {
            return null;
        }
    }

    // --------------------- Gemini ---------------------

    private CompletableFuture<String> fetchGeminiAsync(AiConfig config, String systemPrompt, List<ChatMessage> history, String userMessage) {
        var gemini = config.getGeminiConfig();
        if (gemini == null || gemini.modelName() == null || gemini.modelName().isBlank()) {
            logger.warning("[AiProviderService] Gemini configuration or model name is missing.");
            return CompletableFuture.completedFuture(null);
        }

        String apiKey = sanitizeApiKey(config.getApiKey());
        if (apiKey == null) {
            logger.warning("[AiProviderService] Gemini API key is not configured.");
            return CompletableFuture.completedFuture(null);
        }

        try {
            String encodedModel = URLEncoder.encode(gemini.modelName().trim(), StandardCharsets.UTF_8)
                    .replace("+", "%20");
            String url = "https://generativelanguage.googleapis.com/v1beta/models/" + encodedModel + ":generateContent";

            JsonObject root = new JsonObject();

            if (systemPrompt != null && !systemPrompt.isBlank()) {
                JsonObject systemInstruction = new JsonObject();
                JsonArray sysParts = new JsonArray();
                JsonObject sysText = new JsonObject();
                sysText.addProperty("text", systemPrompt);
                sysParts.add(sysText);
                systemInstruction.add("parts", sysParts);
                root.add("system_instruction", systemInstruction);
            }

            JsonArray contentsArray = new JsonArray();

            if (history != null) {
                for (ChatMessage msg : history) {
                    if (msg == null || msg.content() == null || msg.content().isBlank()) continue;
                    JsonObject turn = new JsonObject();
                    turn.addProperty("role", "assistant".equalsIgnoreCase(msg.role()) ? "model" : "user");
                    JsonArray parts = new JsonArray();
                    JsonObject textObj = new JsonObject();
                    textObj.addProperty("text", msg.content());
                    parts.add(textObj);
                    turn.add("parts", parts);
                    contentsArray.add(turn);
                }
            }

            JsonObject currentTurn = new JsonObject();
            currentTurn.addProperty("role", "user");
            JsonArray currentParts = new JsonArray();
            JsonObject currentText = new JsonObject();
            currentText.addProperty("text", userMessage);
            currentParts.add(currentText);
            currentTurn.add("parts", currentParts);
            contentsArray.add(currentTurn);

            root.add("contents", contentsArray);

            JsonObject genConfig = new JsonObject();
            genConfig.addProperty("maxOutputTokens", gemini.maxTokens());
            genConfig.addProperty("temperature", gemini.temperature());
            root.add("generationConfig", genConfig);

            String jsonPayload = root.toString();
            DebugLogger.logFine(logger, "AiProviderService: Gemini request prepared (history=%d, promptLength=%d)",
                    history != null ? history.size() : 0, userMessage.length());

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Content-Type", "application/json")
                    .header("x-goog-api-key", apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                    .timeout(REQUEST_TIMEOUT)
                    .build();

            return httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                    .thenApply(response -> {
                        if (response.statusCode() == 200) {
                            return parseGeminiResponse(response.body());
                        }
                        logger.warning("[AiProviderService] Gemini HTTP " + response.statusCode()
                                + ": " + summarizeErrorBody(response.body(), apiKey));
                        return null;
                    })
                    .exceptionally(ex -> {
                        logger.warning("[AiProviderService] Gemini request failed: "
                                + redactSecret(ex.getMessage(), apiKey));
                        return null;
                    });
        } catch (Exception e) {
            logger.warning("[AiProviderService] Failed to build Gemini request: "
                    + redactSecret(e.getMessage(), apiKey));
            return CompletableFuture.completedFuture(null);
        }
    }

    static String parseGeminiResponse(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonObject()) return null;
            JsonObject root = parsed.getAsJsonObject();

            JsonElement candidatesEl = root.get("candidates");
            if (candidatesEl == null || !candidatesEl.isJsonArray()) return null;
            JsonArray candidates = candidatesEl.getAsJsonArray();
            if (candidates.isEmpty() || !candidates.get(0).isJsonObject()) return null;

            JsonObject first = candidates.get(0).getAsJsonObject();
            JsonElement contentEl = first.get("content");
            if (contentEl == null || !contentEl.isJsonObject()) return null;

            JsonElement partsEl = contentEl.getAsJsonObject().get("parts");
            if (partsEl == null || !partsEl.isJsonArray()) return null;
            JsonArray parts = partsEl.getAsJsonArray();
            if (parts.isEmpty()) return null;

            StringBuilder combined = new StringBuilder();
            for (JsonElement partEl : parts) {
                if (partEl == null || !partEl.isJsonObject()) continue;
                JsonObject partObj = partEl.getAsJsonObject();
                JsonElement thoughtEl = partObj.get("thought");
                if (thoughtEl != null && thoughtEl.isJsonPrimitive() && thoughtEl.getAsBoolean()) {
                    continue;
                }
                JsonElement textEl = partObj.get("text");
                if (textEl != null && !textEl.isJsonNull() && textEl.isJsonPrimitive()) {
                    String piece = textEl.getAsString();
                    if (!piece.isEmpty()) {
                        combined.append(piece);
                    }
                }
            }
            return combined.isEmpty() ? null : combined.toString();
        } catch (Exception e) {
            return null;
        }
    }

    // --------------------- Custom Local ---------------------

    private CompletableFuture<String> fetchCustomLocalAsync(AiConfig config, String systemPrompt, List<ChatMessage> history, String userMessage) {
        var custom = config.getCustomConfig();
        if (custom == null || custom.apiUrl() == null || custom.apiUrl().isBlank()) {
            logger.warning("[AiProviderService] Custom AI provider api-url is not configured.");
            return CompletableFuture.completedFuture(null);
        }

        String apiKey = sanitizeApiKey(config.getApiKey());
        String url = resolveCustomChatCompletionsUrl(custom.apiUrl());

        try {
            JsonArray messagesArray = buildOpenAiMessages(systemPrompt, history, userMessage);

            JsonObject root = new JsonObject();
            root.addProperty("model", custom.modelName());
            root.add("messages", messagesArray);
            root.addProperty("max_tokens", custom.maxTokens());
            root.addProperty("temperature", custom.temperature());

            String jsonPayload = root.toString();
            DebugLogger.logFine(logger, "AiProviderService: Custom request prepared (history=%d, promptLength=%d)",
                    history != null ? history.size() : 0, userMessage.length());

            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                    .timeout(REQUEST_TIMEOUT);

            if (apiKey != null) {
                reqBuilder.header("Authorization", "Bearer " + apiKey);
            }

            HttpRequest request = reqBuilder.build();

            return httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                    .thenApply(response -> {
                        if (response.statusCode() == 200) {
                            return parseOpenAIResponse(response.body());
                        }
                        logger.warning("[AiProviderService] Custom endpoint HTTP " + response.statusCode()
                                + ": " + summarizeErrorBody(response.body(), apiKey));
                        return null;
                    })
                    .exceptionally(ex -> {
                        logger.warning("[AiProviderService] Custom endpoint request failed: "
                                + redactSecret(ex.getMessage(), apiKey));
                        return null;
                    });
        } catch (Exception e) {
            logger.warning("[AiProviderService] Failed to build Custom endpoint request: "
                    + redactSecret(e.getMessage(), apiKey));
            return CompletableFuture.completedFuture(null);
        }
    }

    static String resolveCustomChatCompletionsUrl(String rawApiUrl) {
        String normalized = rawApiUrl.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized.endsWith("/chat/completions")
                ? normalized
                : normalized + "/chat/completions";
    }

    private static JsonArray buildOpenAiMessages(String systemPrompt, List<ChatMessage> history, String userMessage) {
        JsonArray messagesArray = new JsonArray();
        if (systemPrompt != null && !systemPrompt.isBlank()) {
            JsonObject systemObj = new JsonObject();
            systemObj.addProperty("role", "system");
            systemObj.addProperty("content", systemPrompt);
            messagesArray.add(systemObj);
        }

        if (history != null) {
            for (ChatMessage msg : history) {
                if (msg == null || msg.content() == null || msg.content().isBlank()) continue;
                JsonObject histObj = new JsonObject();
                histObj.addProperty("role", msg.role());
                histObj.addProperty("content", msg.content());
                messagesArray.add(histObj);
            }
        }

        JsonObject userObj = new JsonObject();
        userObj.addProperty("role", "user");
        userObj.addProperty("content", userMessage);
        messagesArray.add(userObj);
        return messagesArray;
    }

    static String sanitizeApiKey(String rawKey) {
        if (rawKey == null) return null;
        String trimmed = rawKey.trim();
        if (trimmed.isEmpty() || PLACEHOLDER_API_KEY.equalsIgnoreCase(trimmed)) {
            return null;
        }
        return trimmed;
    }

    private static String summarizeErrorBody(String body, String secret) {
        if (body == null || body.isBlank()) return "<empty body>";
        String cleaned = redactSecret(body.replaceAll("[\\r\\n]+", " ").trim(), secret);
        return cleaned.length() > 200 ? cleaned.substring(0, 200) + "..." : cleaned;
    }

    static String redactSecret(String text, String secret) {
        if (text == null) return "";
        if (secret == null || secret.isEmpty()) return text;
        return text.replace(secret, "[REDACTED]");
    }
}
