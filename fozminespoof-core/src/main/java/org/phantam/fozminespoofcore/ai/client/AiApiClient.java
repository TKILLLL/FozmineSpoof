package org.phantam.fozminespoofcore.ai.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionRequest;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionResponse;
import org.phantam.fozminespoofcore.ai.model.BehaviorSummarySnapshot;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;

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
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Objects;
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
import java.util.function.LongSupplier;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Asynchronous HTTP client for LLM-driven batch bot decisions and server behavior profile synthesis.
 * Supports Gemini, OpenAI, Groq, and OpenAI-compatible custom endpoints with structured JSON mode,
 * sliding-window RPM rate limiting, upstream HTTP 429 cooldowns, non-blocking transient retries,
 * and automatic API key redaction in all logs and exception summaries.
 */
public class AiApiClient {

    static final String DEFAULT_OPENAI_ENDPOINT = "https://api.openai.com/v1/chat/completions";
    static final String DEFAULT_GROQ_ENDPOINT = "https://api.groq.com/openai/v1/chat/completions";
    static final String DEFAULT_GEMINI_MODELS_BASE = "https://generativelanguage.googleapis.com/v1beta/models/";

    static final String DEFAULT_GEMINI_MODEL = "gemini-2.5-flash";
    static final String DEFAULT_OPENAI_MODEL = "gpt-4o-mini";
    static final String DEFAULT_GROQ_MODEL = "llama-3.3-70b-versatile";

    private static final String PLACEHOLDER_API_KEY = "YOUR_API_KEY_HERE";
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final int MAX_TRANSIENT_HTTP_RETRIES = 2;
    private static final int MAX_TIMEOUT_RETRIES = 1;
    private static final long DEFAULT_BASE_RETRY_DELAY_MS = 1_200L;
    private static final long DEFAULT_429_COOLDOWN_MS = 10_000L;
    private static final long RATE_LIMIT_WINDOW_MS = 60_000L;
    private static final int REASONING_MIN_TOKEN_HEADROOM = 512;
    private static final int GEMINI_25_PRO_MIN_THINKING_BUDGET = 128;
    private static final int GEMINI_25_PRO_EXTRA_HEADROOM = 256;
    private static final int MAX_ERROR_SUMMARY_LENGTH = 400;

    private static final Pattern CODE_FENCE_PATTERN = Pattern.compile(
            "```(?:[a-zA-Z0-9_-]+)?\\s*([\\s\\S]*?)```",
            Pattern.MULTILINE
    );

    private static final String BATCH_DECISION_SYSTEM_PROMPT = """
            You are a Minecraft multiplayer bot strategic coordinator.
            Given the learned ServerBehaviorProfile and a batch of bot snapshots, assign each bot a realistic,
            human-like next strategic action.
            Respond strictly with valid JSON matching:
            {"decisions":[{"botId":"...","state":"IDLE|WANDER|MOVE_TO|MINE|GATHER|ATTACK|FLEE|EAT|CHAT|LOOK_AROUND|FOLLOW|SOCIALIZE","targetX":0.0,"targetY":64.0,"targetZ":0.0,"targetEntity":null,"chatMessage":null,"durationTicks":80,"urgency":0.5,"reason":"..."}]}
            Keep targetX/Y/Z null unless state is MOVE_TO, MINE, GATHER, or FLEE. Keep chatMessage short and natural when state is CHAT or SOCIALIZE.
            """.trim();

    private static final String PROFILE_SYNTHESIS_SYSTEM_PROMPT = """
            You are a Minecraft server player behavior analyst.
            Given the current ServerBehaviorProfile and newly observed human player statistics, synthesize an updated profile.
            Respond strictly with valid JSON containing ONLY these exact snake_case fields:
            {"detected_gamemode_style":"SURVIVAL","sprint_jump_probability":0.35,"retreat_health_threshold":0.25,"eat_food_threshold":14,"avg_combat_strafe_intensity":0.40,"idle_look_frequency":0.30,"common_commands":["/spawn"],"chat_tone_summary":"casual survival gamer","sample_count":150}
            """.trim();

    private static final AtomicInteger THREAD_COUNTER = new AtomicInteger(1);

    private final AiBehaviorConfig config;
    private final Logger logger;
    private final String openAiEndpointUrl;
    private final String groqEndpointUrl;
    private final String geminiModelsBaseUrl;
    private final Duration requestTimeoutOverride;
    private final long baseRetryDelayMs;
    private final LongSupplier clockMillis;

    private final ExecutorService httpExecutor;
    private final ScheduledExecutorService retryScheduler;
    private final HttpClient httpClient;

    private final Object rateLimitLock = new Object();
    private final Deque<Long> requestTimestampsMs = new ArrayDeque<>();
    private volatile long rateLimitedUntilMs = 0L;
    private volatile boolean closed = false;

    public AiApiClient(AiBehaviorConfig config, Logger logger) {
        this(config, logger, DEFAULT_OPENAI_ENDPOINT, DEFAULT_GROQ_ENDPOINT, DEFAULT_GEMINI_MODELS_BASE,
                null, DEFAULT_BASE_RETRY_DELAY_MS, System::currentTimeMillis);
    }

    AiApiClient(AiBehaviorConfig config, Logger logger,
                String openAiEndpointUrl, String geminiModelsBaseUrl) {
        this(config, logger, openAiEndpointUrl, openAiEndpointUrl, geminiModelsBaseUrl,
                null, DEFAULT_BASE_RETRY_DELAY_MS, System::currentTimeMillis);
    }

    AiApiClient(AiBehaviorConfig config, Logger logger,
                String openAiEndpointUrl, String groqEndpointUrl, String geminiModelsBaseUrl) {
        this(config, logger, openAiEndpointUrl, groqEndpointUrl, geminiModelsBaseUrl,
                null, DEFAULT_BASE_RETRY_DELAY_MS, System::currentTimeMillis);
    }

    AiApiClient(AiBehaviorConfig config, Logger logger,
                String openAiEndpointUrl, String groqEndpointUrl, String geminiModelsBaseUrl,
                Duration requestTimeoutOverride, long baseRetryDelayMs, LongSupplier clockMillis) {
        this.config = Objects.requireNonNull(config, "config");
        this.logger = (logger != null) ? logger : Logger.getLogger(AiApiClient.class.getName());
        this.openAiEndpointUrl = nonBlankOrDefault(openAiEndpointUrl, DEFAULT_OPENAI_ENDPOINT);
        this.groqEndpointUrl = nonBlankOrDefault(groqEndpointUrl, DEFAULT_GROQ_ENDPOINT);
        String geminiBase = nonBlankOrDefault(geminiModelsBaseUrl, DEFAULT_GEMINI_MODELS_BASE);
        this.geminiModelsBaseUrl = geminiBase.endsWith("/") ? geminiBase : geminiBase + "/";
        this.requestTimeoutOverride = (requestTimeoutOverride != null
                && !requestTimeoutOverride.isNegative()
                && !requestTimeoutOverride.isZero()) ? requestTimeoutOverride : null;
        this.baseRetryDelayMs = Math.max(0L, baseRetryDelayMs);
        this.clockMillis = (clockMillis != null) ? clockMillis : System::currentTimeMillis;

        this.httpExecutor = Executors.newCachedThreadPool(r -> {
            Thread thread = new Thread(r, "FozmineSpoof-AI-Client-HTTP-" + THREAD_COUNTER.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });
        this.retryScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "FozmineSpoof-AI-Client-Retry-" + THREAD_COUNTER.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .executor(this.httpExecutor)
                .build();
    }

    /**
     * Requests strategic decisions for a batch of bots asynchronously.
     * Returns {@code null} when unconfigured, rate-limited, or if the upstream request fails.
     */
    public CompletableFuture<BatchDecisionResponse> requestBatchDecisions(BatchDecisionRequest request) {
        if (closed || request == null || request.bots().isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        String userPayload = request.toJson();
        return executeStructuredJsonRequest(
                BATCH_DECISION_SYSTEM_PROMPT,
                userPayload,
                rawText -> {
                    BatchDecisionResponse parsed = BatchDecisionResponse.parseLenient(rawText);
                    return (parsed != null && !parsed.decisions().isEmpty()) ? parsed : null;
                }
        );
    }

    /**
     * Requests LLM synthesis of an updated {@link ServerBehaviorProfile} from observed summary metrics.
     * Returns {@code null} when unconfigured, rate-limited, or if the upstream request fails.
     */
    public CompletableFuture<ServerBehaviorProfile> requestProfileSynthesis(ServerBehaviorProfile currentProfile,
                                                                          BehaviorSummarySnapshot snapshot) {
        if (closed || snapshot == null) {
            return CompletableFuture.completedFuture(null);
        }
        ServerBehaviorProfile safeCurrent = (currentProfile != null)
                ? currentProfile.validated()
                : ServerBehaviorProfile.coldStartDefault();

        JsonObject userObj = new JsonObject();
        userObj.add("current_profile", JsonParser.parseString(safeCurrent.toJson()));
        userObj.add("observed_summary", buildSummaryJson(snapshot));

        return executeStructuredJsonRequest(
                PROFILE_SYNTHESIS_SYSTEM_PROMPT,
                userObj.toString(),
                AiApiClient::parseProfileResponse
        );
    }

    /**
     * Shuts down HTTP and retry executor services cleanly.
     */
    public void shutdown() {
        this.closed = true;
        retryScheduler.shutdownNow();
        httpExecutor.shutdownNow();
    }

    /**
     * Returns {@code true} if the configured provider has sufficient credentials/endpoint to execute requests.
     */
    public boolean isConfigured() {
        String provider = normalizeProvider(config.getEffectiveProvider());
        return switch (provider) {
            case "GEMINI", "OPENAI", "GROQ" -> sanitizeApiKey(config.getEffectiveApiKey()) != null;
            case "CUSTOM" -> isValidHttpUri(config.getEffectiveEndpoint())
                    && !config.getEffectiveModel().isBlank();
            default -> false;
        };
    }

    /**
     * Returns {@code true} if requests are currently blocked by either a 429 cooldown or the sliding-window RPM limit.
     */
    public boolean isRateLimited() {
        long now = clockMillis.getAsLong();
        synchronized (rateLimitLock) {
            if (now < rateLimitedUntilMs) {
                return true;
            }
            pruneExpiredTimestampsLocked(now);
            return requestTimestampsMs.size() >= Math.max(1, config.getMaxRequestsPerMinute());
        }
    }

    long getRateLimitedUntilMs() {
        return rateLimitedUntilMs;
    }

    private <T> CompletableFuture<T> executeStructuredJsonRequest(String systemPrompt,
                                                                  String userPrompt,
                                                                  Function<String, T> domainParser) {
        if (closed) {
            return CompletableFuture.completedFuture(null);
        }

        String provider = normalizeProvider(config.getEffectiveProvider());
        String apiKey = sanitizeApiKey(config.getEffectiveApiKey());

        if (!isProviderReady(provider, apiKey)) {
            return CompletableFuture.completedFuture(null);
        }

        if (!tryAcquireRateLimitPermit()) {
            DebugLogger.log(logger, "AiApiClient: skipping %s request due to rate limit / 429 cooldown.", provider);
            return CompletableFuture.completedFuture(null);
        }

        try {
            PreparedRequest prepared = buildHttpRequest(provider, apiKey, systemPrompt, userPrompt);
            if (prepared == null) {
                return CompletableFuture.completedFuture(null);
            }
            return sendWithRetry(prepared.request(), prepared.providerLabel(), prepared.modelTag(), apiKey,
                    body -> {
                        String text = extractProviderText(provider, body);
                        if (text == null || text.isBlank()) {
                            return null;
                        }
                        return domainParser.apply(text);
                    });
        } catch (Exception e) {
            logger.warning("[AiApiClient] Failed to prepare " + provider + " request: "
                    + formatException(e, apiKey));
            return CompletableFuture.completedFuture(null);
        }
    }

    private boolean isProviderReady(String provider, String apiKey) {
        return switch (provider) {
            case "GEMINI", "OPENAI", "GROQ" -> apiKey != null;
            case "CUSTOM" -> isValidHttpUri(config.getEffectiveEndpoint()) && !config.getEffectiveModel().isBlank();
            default -> {
                logger.warning("[AiApiClient] Unsupported AI provider '" + provider + "'.");
                yield false;
            }
        };
    }

    private boolean tryAcquireRateLimitPermit() {
        long now = clockMillis.getAsLong();
        synchronized (rateLimitLock) {
            if (now < rateLimitedUntilMs) {
                return false;
            }
            pruneExpiredTimestampsLocked(now);
            int maxRpm = Math.max(1, config.getMaxRequestsPerMinute());
            if (requestTimestampsMs.size() >= maxRpm) {
                return false;
            }
            requestTimestampsMs.addLast(now);
            return true;
        }
    }

    private void pruneExpiredTimestampsLocked(long nowMs) {
        long cutoff = nowMs - RATE_LIMIT_WINDOW_MS;
        while (!requestTimestampsMs.isEmpty() && requestTimestampsMs.peekFirst() <= cutoff) {
            requestTimestampsMs.pollFirst();
        }
    }

    private void applyRateLimitCooldown(int retryAfterSeconds) {
        long now = clockMillis.getAsLong();
        long durationMs = retryAfterSeconds > 0 ? retryAfterSeconds * 1000L : DEFAULT_429_COOLDOWN_MS;
        long targetUntil = now + durationMs;
        synchronized (rateLimitLock) {
            if (targetUntil > rateLimitedUntilMs) {
                rateLimitedUntilMs = targetUntil;
            }
        }
    }

    private record PreparedRequest(HttpRequest request, String providerLabel, String modelTag) {}

    private PreparedRequest buildHttpRequest(String provider, String apiKey,
                                             String systemPrompt, String userPrompt) {
        Duration timeout = (requestTimeoutOverride != null)
                ? requestTimeoutOverride
                : Duration.ofSeconds(Math.max(1, config.getTimeoutSeconds()));
        int maxTokens = Math.max(1, config.getMaxTokens());
        double temperature = config.getTemperature();

        if ("GEMINI".equals(provider)) {
            String model = normalizeGeminiModelName(config.getEffectiveModel());
            if (model == null) {
                model = DEFAULT_GEMINI_MODEL;
            }
            String encodedModel = URLEncoder.encode(model, StandardCharsets.UTF_8).replace("+", "%20");
            String customEndpoint = config.getEffectiveEndpoint();
            String url = isValidHttpUri(customEndpoint)
                    ? customEndpoint.trim()
                    : geminiModelsBaseUrl + encodedModel + ":generateContent";

            JsonObject body = buildGeminiRequestBody(model, systemPrompt, userPrompt, maxTokens, temperature);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Content-Type", "application/json")
                    .header("x-goog-api-key", apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                    .timeout(timeout)
                    .build();
            return new PreparedRequest(request, "Gemini", " (model=" + model + ")");
        }

        if ("OPENAI".equals(provider)) {
            String model = nonBlankOrDefault(config.getEffectiveModel(), DEFAULT_OPENAI_MODEL);
            String customEndpoint = config.getEffectiveEndpoint();
            String url = isValidHttpUri(customEndpoint) ? customEndpoint.trim() : openAiEndpointUrl;

            JsonObject body = buildOpenAiCompatibleRequestBody(model, systemPrompt, userPrompt,
                    maxTokens, temperature, true);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                    .timeout(timeout)
                    .build();
            return new PreparedRequest(request, "OpenAI", " (model=" + model + ")");
        }

        if ("GROQ".equals(provider)) {
            String model = nonBlankOrDefault(config.getEffectiveModel(), DEFAULT_GROQ_MODEL);
            String customEndpoint = config.getEffectiveEndpoint();
            String url = isValidHttpUri(customEndpoint) ? customEndpoint.trim() : groqEndpointUrl;

            JsonObject body = buildOpenAiCompatibleRequestBody(model, systemPrompt, userPrompt,
                    maxTokens, temperature, false);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                    .timeout(timeout)
                    .build();
            return new PreparedRequest(request, "Groq", " (model=" + model + ")");
        }

        if ("CUSTOM".equals(provider)) {
            String model = config.getEffectiveModel().trim();
            String url = resolveCustomChatCompletionsUrl(config.getEffectiveEndpoint());
            JsonObject body = buildOpenAiCompatibleRequestBody(model, systemPrompt, userPrompt,
                    maxTokens, temperature, false);
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                    .timeout(timeout);
            if (apiKey != null) {
                builder.header("Authorization", "Bearer " + apiKey);
            }
            return new PreparedRequest(builder.build(), "Custom endpoint", " (model=" + model + ")");
        }

        return null;
    }

    static JsonObject buildGeminiRequestBody(String modelName, String systemPrompt, String userPrompt,
                                             int maxTokens, double temperature) {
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
        textPart.addProperty("text", userPrompt);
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
        genConfig.addProperty("maxOutputTokens", effectiveMaxTokens);
        genConfig.addProperty("temperature", temperature);
        root.add("generationConfig", genConfig);

        return root;
    }

    static JsonObject buildOpenAiCompatibleRequestBody(String modelName, String systemPrompt, String userPrompt,
                                                       int maxTokens, double temperature, boolean useMaxCompletionTokens) {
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
        userObj.addProperty("content", userPrompt);
        messages.add(userObj);
        root.add("messages", messages);

        JsonObject responseFormat = new JsonObject();
        responseFormat.addProperty("type", "json_object");
        root.add("response_format", responseFormat);

        int safeTokens = Math.max(1, maxTokens);
        if (useMaxCompletionTokens) {
            boolean reasoningModel = isOpenAiReasoningModel(modelName);
            if (reasoningModel) {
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

    static String normalizeGeminiModelName(String rawModelName) {
        if (rawModelName == null) {
            return null;
        }
        String trimmed = rawModelName.trim();
        if (trimmed.regionMatches(true, 0, "models/", 0, "models/".length())) {
            trimmed = trimmed.substring("models/".length()).trim();
        }
        return trimmed.isEmpty() ? null : trimmed;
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

    private String extractProviderText(String provider, String responseBody) {
        if ("GEMINI".equals(provider)) {
            return parseGeminiText(responseBody, logger);
        }
        return parseOpenAiText(responseBody, provider, logger);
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
                log.warning("[AiApiClient] Failed to parse Gemini response JSON: " + formatException(e, null));
            }
            return null;
        }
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
                        + formatException(e, null));
            }
            return null;
        }
    }

    static ServerBehaviorProfile parseProfileResponse(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return null;
        }
        String candidate = stripCodeFences(rawText.trim());
        try {
            JsonElement parsed = JsonParser.parseString(candidate);
            if (parsed.isJsonObject()) {
                return ServerBehaviorProfile.fromJson(parsed.toString());
            }
        } catch (JsonParseException | IllegalStateException ignored) {
            // Try extracting embedded JSON object below
        }
        int start = candidate.indexOf('{');
        int end = candidate.lastIndexOf('}');
        if (start >= 0 && end > start) {
            try {
                String slice = candidate.substring(start, end + 1);
                JsonElement parsed = JsonParser.parseString(slice);
                if (parsed.isJsonObject()) {
                    return ServerBehaviorProfile.fromJson(parsed.toString());
                }
            } catch (JsonParseException | IllegalStateException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String stripCodeFences(String text) {
        Matcher matcher = CODE_FENCE_PATTERN.matcher(text);
        if (matcher.find()) {
            String inside = matcher.group(1);
            if (inside != null && !inside.isBlank()) {
                return inside.trim();
            }
        }
        return text;
    }

    private JsonObject buildSummaryJson(BehaviorSummarySnapshot snapshot) {
        JsonObject obj = new JsonObject();
        obj.addProperty("total_clips", snapshot.totalClips());
        obj.addProperty("new_samples_since_last_learn", snapshot.newSamplesSinceLastLearn());
        obj.addProperty("observed_sprint_jump_rate", snapshot.observedSprintJumpRate());
        obj.addProperty("observed_combat_strafe_intensity", snapshot.observedCombatStrafeIntensity());
        obj.addProperty("observed_idle_look_frequency", snapshot.observedIdleLookFrequency());
        obj.addProperty("avg_eat_food_level", snapshot.avgEatFoodLevel());
        obj.addProperty("eat_observation_count", snapshot.eatObservationCount());
        obj.addProperty("avg_retreat_health_ratio", snapshot.avgRetreatHealthRatio());
        obj.addProperty("retreat_observation_count", snapshot.retreatObservationCount());

        JsonObject actionTags = new JsonObject();
        snapshot.actionTagCounts().forEach(actionTags::addProperty);
        obj.add("action_tag_counts", actionTags);

        JsonObject commands = new JsonObject();
        int maxCmds = Math.max(0, config.getMaxCommandSamplesPerBatch());
        snapshot.commandCounts().entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .limit(maxCmds)
                .forEach(entry -> commands.addProperty(entry.getKey(), entry.getValue()));
        obj.add("command_counts", commands);

        JsonArray chats = new JsonArray();
        int maxChats = Math.max(0, config.getMaxChatSamplesPerBatch());
        int chatCount = 0;
        for (String sample : snapshot.recentChatSamples()) {
            if (chatCount >= maxChats) {
                break;
            }
            if (sample != null && !sample.isBlank()) {
                chats.add(sample);
                chatCount++;
            }
        }
        obj.add("recent_chat_samples", chats);
        return obj;
    }

    // --------------------- Non-Blocking Retries & Redaction ---------------------

    private <T> CompletableFuture<T> sendWithRetry(HttpRequest request,
                                                   String providerLabel,
                                                   String modelTag,
                                                   String apiKey,
                                                   Function<String, T> responseParser) {
        CompletableFuture<T> result = new CompletableFuture<>();
        executeAttempt(request, providerLabel, modelTag, apiKey, responseParser, 0, 0, result);
        return result;
    }

    private <T> void executeAttempt(HttpRequest request,
                                    String providerLabel,
                                    String modelTag,
                                    String apiKey,
                                    Function<String, T> responseParser,
                                    int httpRetriesUsed,
                                    int timeoutRetriesUsed,
                                    CompletableFuture<T> result) {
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
                                            "AiApiClient: %s request timed out%s (attempt %d/%d); retrying in %dms: %s",
                                            providerLabel, modelTag, timeoutRetriesUsed + 1, MAX_TIMEOUT_RETRIES + 1,
                                            delayMs, formatException(ex, apiKey));
                                    scheduleRetry(delayMs, () -> executeAttempt(
                                            request, providerLabel, modelTag, apiKey, responseParser,
                                            httpRetriesUsed, timeoutRetriesUsed + 1, result), result);
                                    return;
                                }
                                String attemptsSuffix = totalRetriesUsed > 0
                                        ? " after " + (totalRetriesUsed + 1) + " attempts" : "";
                                logger.warning("[AiApiClient] " + providerLabel + " request failed" + modelTag
                                        + attemptsSuffix + ": " + formatException(ex, apiKey));
                                result.complete(null);
                                return;
                            }

                            int status = response.statusCode();
                            if (status == 200) {
                                result.complete(responseParser.apply(response.body()));
                                return;
                            }
                            if (status == 429) {
                                int retryAfter = parseRetryAfterSeconds(response);
                                applyRateLimitCooldown(retryAfter);
                                logger.warning("[AiApiClient] " + providerLabel + " HTTP 429" + modelTag
                                        + " (Retry-After=" + retryAfter + "s): "
                                        + summarizeErrorBody(response.body(), apiKey));
                                result.complete(null);
                                return;
                            }
                            if (isRetryableTransientStatus(status)
                                    && httpRetriesUsed < MAX_TRANSIENT_HTTP_RETRIES
                                    && totalRetriesUsed < MAX_TRANSIENT_HTTP_RETRIES
                                    && !closed) {
                                long delayMs = computeRetryDelayMs(totalRetriesUsed + 1);
                                DebugLogger.log(logger,
                                        "AiApiClient: %s HTTP %d%s (attempt %d/%d); retrying in %dms: %s",
                                        providerLabel, status, modelTag, httpRetriesUsed + 1,
                                        MAX_TRANSIENT_HTTP_RETRIES + 1, delayMs,
                                        summarizeErrorBody(response.body(), apiKey));
                                scheduleRetry(delayMs, () -> executeAttempt(
                                        request, providerLabel, modelTag, apiKey, responseParser,
                                        httpRetriesUsed + 1, timeoutRetriesUsed, result), result);
                                return;
                            }

                            String attemptsSuffix = totalRetriesUsed > 0
                                    ? " after " + (totalRetriesUsed + 1) + " attempts" : "";
                            logger.warning("[AiApiClient] " + providerLabel + " HTTP " + status + modelTag
                                    + attemptsSuffix + ": " + summarizeErrorBody(response.body(), apiKey));
                            result.complete(null);
                        } catch (Throwable unexpected) {
                            logger.warning("[AiApiClient] " + providerLabel + " response handling failed" + modelTag
                                    + ": " + formatException(unexpected, apiKey));
                            result.complete(null);
                        }
                    });
        } catch (Throwable dispatchFailure) {
            if (!closed) {
                logger.warning("[AiApiClient] " + providerLabel + " request dispatch failed" + modelTag
                        + ": " + formatException(dispatchFailure, apiKey));
            }
            result.complete(null);
        }
    }

    private <T> void scheduleRetry(long delayMs, Runnable nextAttempt, CompletableFuture<T> result) {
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

    static int parseRetryAfterSeconds(HttpResponse<?> response) {
        if (response == null || response.headers() == null) {
            return 0;
        }
        return response.headers().firstValue("Retry-After")
                .map(AiApiClient::parseRetryAfterHeader)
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

    static String sanitizeApiKey(String rawKey) {
        if (rawKey == null) {
            return null;
        }
        String trimmed = rawKey.trim();
        if (trimmed.isEmpty() || PLACEHOLDER_API_KEY.equalsIgnoreCase(trimmed)) {
            return null;
        }
        return trimmed;
    }

    static String summarizeErrorBody(String body, String secret) {
        if (body == null || body.isBlank()) {
            return "<empty body>";
        }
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
        if (ex == null) {
            return "unknown error";
        }
        Throwable cause = ex;
        while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null) {
            cause = cause.getCause();
        }
        String type = cause.getClass().getSimpleName();
        String msg = redactSecret(cause.getMessage(), secret);
        return (msg == null || msg.isBlank()) ? type : type + ": " + msg;
    }

    static String redactSecret(String text, String secret) {
        if (text == null) {
            return "";
        }
        if (secret == null || secret.isEmpty()) {
            return text;
        }
        String redacted = text.replace(secret, "[REDACTED]");
        String encoded = URLEncoder.encode(secret, StandardCharsets.UTF_8);
        if (!encoded.equals(secret)) {
            redacted = redacted.replace(encoded, "[REDACTED]");
        }
        return redacted;
    }

    private static String normalizeProvider(String raw) {
        if (raw == null || raw.isBlank()) {
            return "GEMINI";
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "GEMINI", "GOOGLE" -> "GEMINI";
            case "OPENAI", "GPT" -> "OPENAI";
            case "GROQ" -> "GROQ";
            case "CUSTOM", "CUSTOM-LOCAL", "LOCAL", "OLLAMA", "LMSTUDIO", "VLLM" -> "CUSTOM";
            default -> upper;
        };
    }

    private static boolean isValidHttpUri(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(rawUrl.trim());
            String scheme = uri.getScheme();
            return scheme != null
                    && ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    && uri.getHost() != null
                    && !uri.getHost().isBlank();
        } catch (Exception e) {
            return false;
        }
    }

    private static String nonBlankOrDefault(String value, String fallback) {
        return (value != null && !value.isBlank()) ? value.trim() : fallback;
    }

    private static String getOptionalString(JsonObject obj, String key) {
        if (obj == null || key == null) {
            return null;
        }
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) {
            return null;
        }
        return el.getAsString();
    }
}
