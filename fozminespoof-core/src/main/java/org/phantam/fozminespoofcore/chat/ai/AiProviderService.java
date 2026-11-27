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
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.logging.Logger;

/**
 * Service for fetching AI responses from various providers (OpenAI, Gemini, Custom).
 * Supports conversation memory history, model-aware reasoning parameters, token-headroom overrides
 * for structured multi-bot dialogues, non-blocking transient HTTP 502/503/504 &amp; timeout retries,
 * upstream HTTP 429 backoff reporting, and redacted diagnostics.
 */
public class AiProviderService {

    private static final String PLACEHOLDER_API_KEY = "YOUR_API_KEY_HERE";
    private static final String DEFAULT_OPENAI_ENDPOINT = "https://api.openai.com/v1/chat/completions";
    private static final String DEFAULT_GEMINI_MODELS_BASE = "https://generativelanguage.googleapis.com/v1beta/models/";
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);
    private static final int MAX_TRANSIENT_HTTP_RETRIES = 2;
    private static final int MAX_TIMEOUT_RETRIES = 1;
    private static final long DEFAULT_BASE_RETRY_DELAY_MS = 1_200L;
    private static final int REASONING_MIN_TOKEN_HEADROOM = 512;
    private static final int GEMINI_25_PRO_MIN_THINKING_BUDGET = 128;
    private static final int GEMINI_25_PRO_EXTRA_HEADROOM = 256;
    private static final int MAX_ERROR_SUMMARY_LENGTH = 400;

    private static final AtomicInteger THREAD_COUNTER = new AtomicInteger(1);

    private final ExecutorService httpExecutor;
    private final ScheduledExecutorService retryScheduler;
    private final HttpClient httpClient;
    private final Logger logger;
    private final String openAiEndpointUrl;
    private final String geminiModelsBaseUrl;
    private final Duration requestTimeout;
    private final long baseRetryDelayMs;
    private volatile AiTrafficController trafficController;
    private volatile boolean closed = false;

    public record ChatMessage(String role, String content, long timestamp) {}

    public AiProviderService(Logger logger) {
        this(logger, DEFAULT_OPENAI_ENDPOINT, DEFAULT_GEMINI_MODELS_BASE, null);
    }

    public AiProviderService(Logger logger, AiTrafficController trafficController) {
        this(logger, DEFAULT_OPENAI_ENDPOINT, DEFAULT_GEMINI_MODELS_BASE, trafficController);
    }

    AiProviderService(Logger logger, String openAiEndpointUrl, String geminiModelsBaseUrl) {
        this(logger, openAiEndpointUrl, geminiModelsBaseUrl, null);
    }

    AiProviderService(Logger logger, String openAiEndpointUrl, String geminiModelsBaseUrl,
                      AiTrafficController trafficController) {
        this(logger, openAiEndpointUrl, geminiModelsBaseUrl, trafficController,
                REQUEST_TIMEOUT, DEFAULT_BASE_RETRY_DELAY_MS);
    }

    AiProviderService(Logger logger, String openAiEndpointUrl, String geminiModelsBaseUrl,
                      AiTrafficController trafficController, Duration requestTimeout, long baseRetryDelayMs) {
        this.logger = (logger != null) ? logger : Logger.getLogger(AiProviderService.class.getName());
        this.openAiEndpointUrl = (openAiEndpointUrl != null && !openAiEndpointUrl.isBlank())
                ? openAiEndpointUrl.trim() : DEFAULT_OPENAI_ENDPOINT;
        String base = (geminiModelsBaseUrl != null && !geminiModelsBaseUrl.isBlank())
                ? geminiModelsBaseUrl.trim() : DEFAULT_GEMINI_MODELS_BASE;
        this.geminiModelsBaseUrl = base.endsWith("/") ? base : base + "/";
        this.trafficController = trafficController;
        this.requestTimeout = (requestTimeout != null && !requestTimeout.isNegative() && !requestTimeout.isZero())
                ? requestTimeout : REQUEST_TIMEOUT;
        this.baseRetryDelayMs = Math.max(0L, baseRetryDelayMs);
        this.httpExecutor = Executors.newCachedThreadPool(r -> {
            Thread thread = new Thread(r, "FozmineSpoof-AI-HTTP-" + THREAD_COUNTER.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });
        this.retryScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "FozmineSpoof-AI-Retry-" + THREAD_COUNTER.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .executor(this.httpExecutor)
                .build();
    }

    public void setTrafficController(AiTrafficController trafficController) {
        this.trafficController = trafficController;
    }

    public void shutdown() {
        this.closed = true;
        retryScheduler.shutdownNow();
        httpExecutor.shutdownNow();
    }

    public CompletableFuture<String> fetchAiResponseAsync(AiConfig config, String systemPrompt,
                                                          List<ChatMessage> history, String userMessage) {
        return fetchAiResponseAsync(config, systemPrompt, history, userMessage, 0);
    }

    public CompletableFuture<String> fetchAiResponseAsync(AiConfig config, String systemPrompt,
                                                          List<ChatMessage> history, String userMessage,
                                                          int minOutputTokens) {
        if (config == null || userMessage == null || userMessage.isBlank()) {
            return CompletableFuture.completedFuture(null);
        }

        int safeMinTokens = Math.max(0, minOutputTokens);
        String rawProvider = config.getModelProvider();
        String provider = (rawProvider == null || rawProvider.isBlank())
                ? "GPT" : rawProvider.trim().toUpperCase(Locale.ROOT);
        DebugLogger.log(logger, "AiProviderService: fetching with provider: %s (History size: %d, minOutputTokens: %d)",
                provider, history != null ? history.size() : 0, safeMinTokens);

        return switch (provider) {
            case "GEMINI", "GOOGLE" -> fetchGeminiAsync(config, systemPrompt, history, userMessage, safeMinTokens);
            case "GPT", "OPENAI" -> fetchOpenAiAsync(config, systemPrompt, history, userMessage, safeMinTokens);
            case "CUSTOM", "CUSTOM-LOCAL", "LOCAL", "OLLAMA", "LMSTUDIO", "VLLM" ->
                    fetchCustomLocalAsync(config, systemPrompt, history, userMessage, safeMinTokens);
            default -> {
                logger.warning("[AiProviderService] Unknown AI provider '" + rawProvider
                        + "'. Supported values in chats/ai-chat-bot.yml: GPT, GEMINI, CUSTOM.");
                yield CompletableFuture.completedFuture(null);
            }
        };
    }

    // --------------------- OpenAI ---------------------

    private CompletableFuture<String> fetchOpenAiAsync(AiConfig config, String systemPrompt,
                                                       List<ChatMessage> history, String userMessage,
                                                       int minOutputTokens) {
        var gpt = config.getGptConfig();
        if (gpt == null || gpt.modelName() == null || gpt.modelName().isBlank()) {
            logger.warning("[AiProviderService] OpenAI configuration or model-name is missing.");
            return CompletableFuture.completedFuture(null);
        }

        String apiKey = sanitizeApiKey(config.getApiKey());
        if (apiKey == null) {
            logger.warning("[AiProviderService] OpenAI API key is not configured.");
            return CompletableFuture.completedFuture(null);
        }

        try {
            JsonObject root = buildOpenAiRequestBody(gpt, systemPrompt, history, userMessage, minOutputTokens);
            String jsonPayload = root.toString();
            DebugLogger.logFine(logger, "AiProviderService: OpenAI request prepared (model=%s, history=%d, promptLength=%d)",
                    gpt.modelName().trim(), history != null ? history.size() : 0, userMessage.length());

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(openAiEndpointUrl))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                    .timeout(requestTimeout)
                    .build();

            return sendWithRetry(request, "OpenAI", "", apiKey,
                    body -> parseOpenAIResponse(body, "OpenAI", logger));
        } catch (Exception e) {
            logger.warning("[AiProviderService] Failed to build OpenAI request: "
                    + formatException(e, apiKey));
            return CompletableFuture.completedFuture(null);
        }
    }

    static JsonObject buildOpenAiRequestBody(AiConfig.ProviderConfig gpt, String systemPrompt,
                                             List<ChatMessage> history, String userMessage) {
        return buildOpenAiRequestBody(gpt, systemPrompt, history, userMessage, 0);
    }

    static JsonObject buildOpenAiRequestBody(AiConfig.ProviderConfig gpt, String systemPrompt,
                                             List<ChatMessage> history, String userMessage,
                                             int minOutputTokens) {
        String modelName = gpt.modelName().trim();
        int configuredTokens = Math.max(1, Math.max(gpt.maxTokens(), minOutputTokens));
        boolean reasoningModel = isOpenAiReasoningModel(modelName);

        JsonArray messagesArray = buildOpenAiMessages(systemPrompt, history, userMessage);

        JsonObject root = new JsonObject();
        root.addProperty("model", modelName);
        root.add("messages", messagesArray);

        if (reasoningModel) {
            root.addProperty("max_completion_tokens", Math.max(configuredTokens, REASONING_MIN_TOKEN_HEADROOM));
        } else {
            root.addProperty("max_completion_tokens", configuredTokens);
            root.addProperty("temperature", gpt.temperature());
            root.addProperty("presence_penalty", gpt.presencePenalty());
            root.addProperty("frequency_penalty", gpt.frequencyPenalty());
        }
        return root;
    }

    static boolean isOpenAiReasoningModel(String modelName) {
        if (modelName == null) return false;
        String lower = modelName.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("o1")
                || lower.startsWith("o3")
                || lower.startsWith("o4")
                || lower.startsWith("gpt-5");
    }

    static String parseOpenAIResponse(String json) {
        return parseOpenAIResponse(json, "OpenAI", null);
    }

    static String parseOpenAIResponse(String json, String providerLabel, Logger log) {
        if (json == null || json.isBlank()) {
            if (log != null) {
                log.warning("[AiProviderService] " + providerLabel + " returned an empty HTTP 200 body.");
            }
            return null;
        }
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonObject()) {
                if (log != null) {
                    log.warning("[AiProviderService] " + providerLabel + " returned non-object JSON payload.");
                }
                return null;
            }
            JsonObject root = parsed.getAsJsonObject();

            JsonElement choicesEl = root.get("choices");
            if (choicesEl == null || !choicesEl.isJsonArray()) {
                if (log != null) {
                    log.warning("[AiProviderService] " + providerLabel + " response missing 'choices': "
                            + summarizeErrorBody(json, null));
                }
                return null;
            }
            JsonArray choices = choicesEl.getAsJsonArray();
            if (choices.isEmpty() || !choices.get(0).isJsonObject()) {
                if (log != null) {
                    log.warning("[AiProviderService] " + providerLabel + " returned empty 'choices' array.");
                }
                return null;
            }

            JsonObject first = choices.get(0).getAsJsonObject();
            String finishReason = getOptionalString(first, "finish_reason");
            JsonElement messageEl = first.get("message");
            if (messageEl == null || !messageEl.isJsonObject()) {
                if (log != null) {
                    log.warning("[AiProviderService] " + providerLabel + " choice missing 'message' (finish_reason="
                            + finishReason + ").");
                }
                return null;
            }

            JsonObject messageObj = messageEl.getAsJsonObject();
            JsonElement contentEl = messageObj.get("content");
            if (contentEl != null && !contentEl.isJsonNull() && contentEl.isJsonPrimitive()) {
                String content = contentEl.getAsString();
                if (!content.isBlank()) {
                    return content;
                }
            }

            if (log != null) {
                String refusal = getOptionalString(messageObj, "refusal");
                StringBuilder reason = new StringBuilder("[AiProviderService] ")
                        .append(providerLabel)
                        .append(" returned empty text (finish_reason=")
                        .append(finishReason != null ? finishReason : "unknown");
                if (refusal != null && !refusal.isBlank()) {
                    reason.append(", refusal=").append(refusal);
                }
                reason.append(").");
                if ("length".equalsIgnoreCase(finishReason)) {
                    reason.append(" Consider increasing max-tokens in chats/ai-chat-bot.yml.");
                }
                log.warning(reason.toString());
            }
            return null;
        } catch (Exception e) {
            if (log != null) {
                log.warning("[AiProviderService] Failed to parse " + providerLabel + " response JSON: "
                        + formatException(e, null));
            }
            return null;
        }
    }

    // --------------------- Gemini ---------------------

    private CompletableFuture<String> fetchGeminiAsync(AiConfig config, String systemPrompt,
                                                       List<ChatMessage> history, String userMessage,
                                                       int minOutputTokens) {
        var gemini = config.getGeminiConfig();
        String normalizedModel = (gemini != null) ? normalizeGeminiModelName(gemini.modelName()) : null;
        if (gemini == null || normalizedModel == null) {
            logger.warning("[AiProviderService] Gemini configuration or model-name is missing.");
            return CompletableFuture.completedFuture(null);
        }

        String apiKey = sanitizeApiKey(config.getApiKey());
        if (apiKey == null) {
            logger.warning("[AiProviderService] Gemini API key is not configured.");
            return CompletableFuture.completedFuture(null);
        }

        try {
            String encodedModel = URLEncoder.encode(normalizedModel, StandardCharsets.UTF_8)
                    .replace("+", "%20");
            String url = geminiModelsBaseUrl + encodedModel + ":generateContent";

            JsonObject root = buildGeminiRequestBody(normalizedModel, gemini, systemPrompt, history, userMessage, minOutputTokens);
            String jsonPayload = root.toString();
            DebugLogger.logFine(logger, "AiProviderService: Gemini request prepared (model=%s, history=%d, promptLength=%d)",
                    normalizedModel, history != null ? history.size() : 0, userMessage.length());

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Content-Type", "application/json")
                    .header("x-goog-api-key", apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                    .timeout(requestTimeout)
                    .build();

            return sendWithRetry(request, "Gemini", " (model=" + normalizedModel + ")", apiKey,
                    body -> parseGeminiResponse(body, logger));
        } catch (Exception e) {
            logger.warning("[AiProviderService] Failed to build Gemini request: "
                    + formatException(e, apiKey));
            return CompletableFuture.completedFuture(null);
        }
    }

    static String normalizeGeminiModelName(String rawModelName) {
        if (rawModelName == null) return null;
        String trimmed = rawModelName.trim();
        if (trimmed.regionMatches(true, 0, "models/", 0, "models/".length())) {
            trimmed = trimmed.substring("models/".length()).trim();
        }
        return trimmed.isEmpty() ? null : trimmed;
    }

    static JsonObject buildGeminiRequestBody(String normalizedModel, AiConfig.ProviderConfig gemini,
                                             String systemPrompt, List<ChatMessage> history, String userMessage) {
        return buildGeminiRequestBody(normalizedModel, gemini, systemPrompt, history, userMessage, 0);
    }

    static JsonObject buildGeminiRequestBody(String normalizedModel, AiConfig.ProviderConfig gemini,
                                             String systemPrompt, List<ChatMessage> history, String userMessage,
                                             int minOutputTokens) {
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

        root.add("contents", buildNormalizedGeminiContents(history, userMessage));

        JsonObject genConfig = new JsonObject();
        int requestedTokens = Math.max(gemini.maxTokens(), minOutputTokens);
        applyGeminiGenerationConfig(genConfig, normalizedModel, requestedTokens, gemini.temperature());
        root.add("generationConfig", genConfig);

        return root;
    }

    private record GeminiTurnBuffer(String role, List<String> texts) {}

    /**
     * Normalizes Gemini contents so turns strictly alternate between "user" and "model",
     * merging consecutive same-role turns and ensuring the first turn always has role "user".
     */
    static JsonArray buildNormalizedGeminiContents(List<ChatMessage> history, String userMessage) {
        List<GeminiTurnBuffer> turns = new ArrayList<>();
        if (history != null) {
            for (ChatMessage msg : history) {
                if (msg == null || msg.content() == null || msg.content().isBlank()) continue;
                String role = "assistant".equalsIgnoreCase(msg.role()) || "model".equalsIgnoreCase(msg.role())
                        ? "model" : "user";
                appendOrMergeGeminiTurn(turns, role, msg.content());
            }
        }
        if (userMessage != null && !userMessage.isBlank()) {
            appendOrMergeGeminiTurn(turns, "user", userMessage);
        }

        // Gemini rejects contents arrays starting with role="model" (e.g., AI-to-AI Turn 3).
        if (!turns.isEmpty() && "model".equals(turns.get(0).role())) {
            List<String> starter = new ArrayList<>();
            starter.add("[Conversation started]");
            turns.add(0, new GeminiTurnBuffer("user", starter));
        }

        JsonArray contentsArray = new JsonArray();
        for (GeminiTurnBuffer turn : turns) {
            JsonObject turnObj = new JsonObject();
            turnObj.addProperty("role", turn.role());
            JsonArray parts = new JsonArray();
            for (String text : turn.texts()) {
                JsonObject textObj = new JsonObject();
                textObj.addProperty("text", text);
                parts.add(textObj);
            }
            turnObj.add("parts", parts);
            contentsArray.add(turnObj);
        }
        return contentsArray;
    }

    private static void appendOrMergeGeminiTurn(List<GeminiTurnBuffer> turns, String role, String text) {
        if (!turns.isEmpty() && turns.get(turns.size() - 1).role().equals(role)) {
            turns.get(turns.size() - 1).texts().add(text);
        } else {
            List<String> texts = new ArrayList<>();
            texts.add(text);
            turns.add(new GeminiTurnBuffer(role, texts));
        }
    }

    static void applyGeminiGenerationConfig(JsonObject genConfig, String modelName, int configuredMaxTokens, double temperature) {
        int baseMaxTokens = Math.max(1, configuredMaxTokens);
        String lower = (modelName != null) ? modelName.trim().toLowerCase(Locale.ROOT) : "";

        int effectiveMaxTokens = baseMaxTokens;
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

        genConfig.addProperty("maxOutputTokens", effectiveMaxTokens);
        genConfig.addProperty("temperature", temperature);
    }

    static String parseGeminiResponse(String json) {
        return parseGeminiResponse(json, null);
    }

    static String parseGeminiResponse(String json, Logger log) {
        if (json == null || json.isBlank()) {
            if (log != null) {
                log.warning("[AiProviderService] Gemini returned an empty HTTP 200 body.");
            }
            return null;
        }
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonObject()) {
                if (log != null) {
                    log.warning("[AiProviderService] Gemini returned non-object JSON payload.");
                }
                return null;
            }
            JsonObject root = parsed.getAsJsonObject();

            String blockReason = null;
            JsonElement feedbackEl = root.get("promptFeedback");
            if (feedbackEl != null && feedbackEl.isJsonObject()) {
                blockReason = getOptionalString(feedbackEl.getAsJsonObject(), "blockReason");
            }

            JsonElement candidatesEl = root.get("candidates");
            if (candidatesEl == null || !candidatesEl.isJsonArray()) {
                if (log != null) {
                    log.warning("[AiProviderService] Gemini response missing 'candidates'"
                            + (blockReason != null ? " (promptFeedback.blockReason=" + blockReason + ")" : "")
                            + ": " + summarizeErrorBody(json, null));
                }
                return null;
            }
            JsonArray candidates = candidatesEl.getAsJsonArray();
            if (candidates.isEmpty() || !candidates.get(0).isJsonObject()) {
                if (log != null) {
                    log.warning("[AiProviderService] Gemini returned empty 'candidates' array"
                            + (blockReason != null ? " (promptFeedback.blockReason=" + blockReason + ")" : "") + ".");
                }
                return null;
            }

            JsonObject first = candidates.get(0).getAsJsonObject();
            String finishReason = getOptionalString(first, "finishReason");
            JsonElement contentEl = first.get("content");
            if (contentEl == null || !contentEl.isJsonObject()) {
                if (log != null) {
                    log.warning("[AiProviderService] Gemini candidate missing 'content' (finishReason="
                            + (finishReason != null ? finishReason : "unknown")
                            + (blockReason != null ? ", blockReason=" + blockReason : "") + ").");
                }
                return null;
            }

            JsonElement partsEl = contentEl.getAsJsonObject().get("parts");
            if (partsEl == null || !partsEl.isJsonArray()) {
                if (log != null) {
                    log.warning("[AiProviderService] Gemini candidate missing 'parts' (finishReason="
                            + (finishReason != null ? finishReason : "unknown")
                            + "). If using a thinking model, increase max-tokens in chats/ai-chat-bot.yml.");
                }
                return null;
            }
            JsonArray parts = partsEl.getAsJsonArray();
            if (parts.isEmpty()) {
                if (log != null) {
                    log.warning("[AiProviderService] Gemini returned empty 'parts' array (finishReason="
                            + (finishReason != null ? finishReason : "unknown") + ").");
                }
                return null;
            }

            StringBuilder combined = new StringBuilder();
            boolean sawThoughtPart = false;
            for (JsonElement partEl : parts) {
                if (partEl == null || !partEl.isJsonObject()) continue;
                JsonObject partObj = partEl.getAsJsonObject();
                JsonElement thoughtEl = partObj.get("thought");
                if (thoughtEl != null && thoughtEl.isJsonPrimitive() && thoughtEl.getAsBoolean()) {
                    sawThoughtPart = true;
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

            if (combined.isEmpty()) {
                if (log != null) {
                    log.warning("[AiProviderService] Gemini returned no visible text (finishReason="
                            + (finishReason != null ? finishReason : "unknown")
                            + ", thoughtPartsOnly=" + sawThoughtPart
                            + (blockReason != null ? ", blockReason=" + blockReason : "")
                            + "). Increase max-tokens or verify thinking configuration.");
                }
                return null;
            }
            return combined.toString();
        } catch (Exception e) {
            if (log != null) {
                log.warning("[AiProviderService] Failed to parse Gemini response JSON: "
                        + formatException(e, null));
            }
            return null;
        }
    }

    // --------------------- Custom Local ---------------------

    private CompletableFuture<String> fetchCustomLocalAsync(AiConfig config, String systemPrompt,
                                                            List<ChatMessage> history, String userMessage,
                                                            int minOutputTokens) {
        var custom = config.getCustomConfig();
        if (custom == null || custom.apiUrl() == null || custom.apiUrl().isBlank()) {
            logger.warning("[AiProviderService] Custom AI provider api-url is not configured.");
            return CompletableFuture.completedFuture(null);
        }
        if (custom.modelName() == null || custom.modelName().isBlank()) {
            logger.warning("[AiProviderService] Custom AI provider model-name is not configured.");
            return CompletableFuture.completedFuture(null);
        }

        String apiKey = sanitizeApiKey(config.getApiKey());
        String url = resolveCustomChatCompletionsUrl(custom.apiUrl());

        try {
            JsonObject root = buildCustomRequestBody(custom, systemPrompt, history, userMessage, minOutputTokens);
            String jsonPayload = root.toString();
            DebugLogger.logFine(logger, "AiProviderService: Custom request prepared (model=%s, history=%d, promptLength=%d)",
                    custom.modelName().trim(), history != null ? history.size() : 0, userMessage.length());

            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                    .timeout(requestTimeout);

            if (apiKey != null) {
                reqBuilder.header("Authorization", "Bearer " + apiKey);
            }

            HttpRequest request = reqBuilder.build();

            return sendWithRetry(request, "Custom endpoint", "", apiKey,
                    body -> parseOpenAIResponse(body, "Custom endpoint", logger));
        } catch (Exception e) {
            logger.warning("[AiProviderService] Failed to build Custom endpoint request: "
                    + formatException(e, apiKey));
            return CompletableFuture.completedFuture(null);
        }
    }

    static JsonObject buildCustomRequestBody(AiConfig.CustomProviderConfig custom, String systemPrompt,
                                             List<ChatMessage> history, String userMessage,
                                             int minOutputTokens) {
        JsonArray messagesArray = buildOpenAiMessages(systemPrompt, history, userMessage);

        JsonObject root = new JsonObject();
        root.addProperty("model", custom.modelName().trim());
        root.add("messages", messagesArray);
        root.addProperty("max_tokens", Math.max(1, Math.max(custom.maxTokens(), minOutputTokens)));
        root.addProperty("temperature", custom.temperature());
        return root;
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

    // --------------------- Async Non-Blocking Transient Retry ---------------------

    private CompletableFuture<String> sendWithRetry(HttpRequest request, String providerLabel, String modelTag,
                                                    String apiKey, Function<String, String> responseParser) {
        CompletableFuture<String> result = new CompletableFuture<>();
        executeAttempt(request, providerLabel, modelTag, apiKey, responseParser, 0, 0, result);
        return result;
    }

    private void executeAttempt(HttpRequest request, String providerLabel, String modelTag,
                                String apiKey, Function<String, String> responseParser,
                                int httpRetriesUsed, int timeoutRetriesUsed, CompletableFuture<String> result) {
        if (closed || result.isDone()) {
            result.complete(null);
            return;
        }
        int totalRetriesUsed = httpRetriesUsed + timeoutRetriesUsed;
        try {
            httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                    .whenComplete((response, ex) -> {
                        try {
                            if (ex != null) {
                                if (isHttpTimeoutException(ex)
                                        && timeoutRetriesUsed < MAX_TIMEOUT_RETRIES
                                        && totalRetriesUsed < MAX_TRANSIENT_HTTP_RETRIES
                                        && !closed) {
                                    long delayMs = computeRetryDelayMs(totalRetriesUsed + 1);
                                    DebugLogger.log(logger,
                                            "AiProviderService: %s request timed out%s (timeout attempt %d/%d); retrying in %dms: %s",
                                            providerLabel, modelTag, timeoutRetriesUsed + 1, MAX_TIMEOUT_RETRIES + 1,
                                            delayMs, formatException(ex, apiKey));
                                    scheduleRetry(delayMs, () -> executeAttempt(
                                            request, providerLabel, modelTag, apiKey, responseParser,
                                            httpRetriesUsed, timeoutRetriesUsed + 1, result), result);
                                    return;
                                }
                                String attemptsSuffix = totalRetriesUsed > 0
                                        ? " after " + (totalRetriesUsed + 1) + " attempts" : "";
                                logger.warning("[AiProviderService] " + providerLabel + " request failed" + modelTag
                                        + attemptsSuffix + ": " + formatException(ex, apiKey));
                                result.complete(null);
                                return;
                            }

                            int status = response.statusCode();
                            if (status == 200) {
                                notifyUpstreamSuccess();
                                result.complete(responseParser.apply(response.body()));
                                return;
                            }
                            if (status == 429) {
                                notifyUpstreamRateLimit(parseRetryAfterSeconds(response));
                                logger.warning("[AiProviderService] " + providerLabel + " HTTP 429" + modelTag
                                        + ": " + summarizeErrorBody(response.body(), apiKey));
                                result.complete(null);
                                return;
                            }
                            if (isRetryableTransientStatus(status)
                                    && httpRetriesUsed < MAX_TRANSIENT_HTTP_RETRIES
                                    && totalRetriesUsed < MAX_TRANSIENT_HTTP_RETRIES
                                    && !closed) {
                                long delayMs = computeRetryDelayMs(totalRetriesUsed + 1);
                                DebugLogger.log(logger,
                                        "AiProviderService: %s HTTP %d%s (attempt %d/%d); retrying in %dms: %s",
                                        providerLabel, status, modelTag, httpRetriesUsed + 1, MAX_TRANSIENT_HTTP_RETRIES + 1,
                                        delayMs, summarizeErrorBody(response.body(), apiKey));
                                scheduleRetry(delayMs, () -> executeAttempt(
                                        request, providerLabel, modelTag, apiKey, responseParser,
                                        httpRetriesUsed + 1, timeoutRetriesUsed, result), result);
                                return;
                            }

                            String attemptsSuffix = totalRetriesUsed > 0
                                    ? " after " + (totalRetriesUsed + 1) + " attempts" : "";
                            logger.warning("[AiProviderService] " + providerLabel + " HTTP " + status + modelTag
                                    + attemptsSuffix + ": " + summarizeErrorBody(response.body(), apiKey));
                            result.complete(null);
                        } catch (Throwable unexpected) {
                            logger.warning("[AiProviderService] " + providerLabel + " response handling failed" + modelTag
                                    + ": " + formatException(unexpected, apiKey));
                            result.complete(null);
                        }
                    });
        } catch (Throwable dispatchFailure) {
            if (!closed) {
                logger.warning("[AiProviderService] " + providerLabel + " request dispatch failed" + modelTag
                        + ": " + formatException(dispatchFailure, apiKey));
            }
            result.complete(null);
        }
    }

    private void scheduleRetry(long delayMs, Runnable nextAttempt, CompletableFuture<String> result) {
        if (closed || retryScheduler.isShutdown() || result.isDone()) {
            result.complete(null);
            return;
        }
        try {
            if (delayMs <= 0L) {
                httpExecutor.execute(nextAttempt);
            } else {
                retryScheduler.schedule(nextAttempt, delayMs, TimeUnit.MILLISECONDS);
            }
        } catch (RejectedExecutionException rejected) {
            result.complete(null);
        }
    }

    long computeRetryDelayMs(int retryAttemptNumber) {
        if (baseRetryDelayMs <= 0L) {
            return 0L;
        }
        int shift = Math.max(0, Math.min(4, retryAttemptNumber - 1));
        long nominal = baseRetryDelayMs << shift;
        double jitterFactor = 0.85 + (ThreadLocalRandom.current().nextDouble() * 0.30);
        return Math.max(1L, Math.round(nominal * jitterFactor));
    }

    static boolean isRetryableTransientStatus(int statusCode) {
        return statusCode == 502 || statusCode == 503 || statusCode == 504;
    }

    static boolean isHttpTimeoutException(Throwable ex) {
        Throwable cur = ex;
        for (int depth = 0; cur != null && depth < 16; depth++) {
            if (cur instanceof HttpTimeoutException) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }

    // --------------------- Traffic Controller Hooks & Retry-After ---------------------

    private void notifyUpstreamSuccess() {
        AiTrafficController controller = this.trafficController;
        if (controller != null) {
            controller.recordUpstreamSuccess();
        }
    }

    private void notifyUpstreamRateLimit(int retryAfterSeconds) {
        AiTrafficController controller = this.trafficController;
        if (controller != null) {
            controller.recordUpstreamRateLimit(Math.max(0, retryAfterSeconds));
        }
    }

    static int parseRetryAfterSeconds(HttpResponse<?> response) {
        if (response == null || response.headers() == null) {
            return 0;
        }
        return response.headers().firstValue("Retry-After")
                .map(AiProviderService::parseRetryAfterHeader)
                .orElse(0);
    }

    static int parseRetryAfterHeader(String rawHeader) {
        if (rawHeader == null || rawHeader.isBlank()) {
            return 0;
        }
        String trimmed = rawHeader.trim();
        try {
            int parsed = Integer.parseInt(trimmed);
            return Math.max(0, parsed);
        } catch (NumberFormatException ignored) {
            try {
                ZonedDateTime target = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME);
                long deltaSeconds = Duration.between(Instant.now(), target.toInstant()).getSeconds();
                return (int) Math.max(0L, Math.min(Integer.MAX_VALUE, deltaSeconds));
            } catch (Exception ignoredDate) {
                return 0;
            }
        }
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

    static String summarizeErrorBody(String body, String secret) {
        if (body == null || body.isBlank()) return "<empty body>";
        try {
            JsonElement parsed = JsonParser.parseString(body);
            if (parsed.isJsonObject()) {
                JsonObject root = parsed.getAsJsonObject();
                JsonElement errEl = root.get("error");
                if (errEl != null && errEl.isJsonObject()) {
                    JsonObject errObj = errEl.getAsJsonObject();
                    String status = getOptionalString(errObj, "status");
                    if (status == null || status.isBlank()) {
                        status = getOptionalString(errObj, "type");
                    }
                    String message = getOptionalString(errObj, "message");
                    if (message != null && !message.isBlank()) {
                        String combined = (status != null && !status.isBlank())
                                ? status + " - " + message
                                : message;
                        String cleaned = redactSecret(combined.replaceAll("[\\r\\n]+", " ").trim(), secret);
                        return cleaned.length() > MAX_ERROR_SUMMARY_LENGTH
                                ? cleaned.substring(0, MAX_ERROR_SUMMARY_LENGTH) + "..." : cleaned;
                    }
                }
            }
        } catch (Exception ignored) {
            // Fall through to raw summary
        }
        String cleaned = redactSecret(body.replaceAll("[\\r\\n]+", " ").trim(), secret);
        return cleaned.length() > MAX_ERROR_SUMMARY_LENGTH
                ? cleaned.substring(0, MAX_ERROR_SUMMARY_LENGTH) + "..." : cleaned;
    }

    static String formatException(Throwable ex, String secret) {
        if (ex == null) return "unknown error";
        Throwable cause = ex;
        while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null) {
            cause = cause.getCause();
        }
        String type = cause.getClass().getSimpleName();
        String msg = redactSecret(cause.getMessage(), secret);
        return (msg == null || msg.isBlank()) ? type : type + ": " + msg;
    }

    static String redactSecret(String text, String secret) {
        if (text == null) return "";
        if (secret == null || secret.isEmpty()) return text;
        String redacted = text.replace(secret, "[REDACTED]");
        String encoded = URLEncoder.encode(secret, StandardCharsets.UTF_8);
        if (!encoded.equals(secret)) {
            redacted = redacted.replace(encoded, "[REDACTED]");
        }
        return redacted;
    }

    private static String getOptionalString(JsonObject obj, String key) {
        if (obj == null || key == null) return null;
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) return null;
        return el.getAsString();
    }
}
