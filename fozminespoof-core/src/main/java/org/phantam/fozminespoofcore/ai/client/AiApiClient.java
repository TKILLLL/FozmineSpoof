package org.phantam.fozminespoofcore.ai.client;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionRequest;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionResponse;
import org.phantam.fozminespoofcore.ai.model.BehaviorSummarySnapshot;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;
import org.phantam.fozminespoofcore.chat.ai.AiTrafficController;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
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
 * Delegates request/response wire formats to {@link AiProviderAdapter} strategies and prompt assembly
 * to {@link AiBehaviorPromptBuilder}, optionally routing calls through a shared {@link AiTrafficController}
 * with priority scheduling and upstream HTTP 429 backoff coordination.
 */
public class AiApiClient {

    static final String DEFAULT_OPENAI_ENDPOINT = OpenAiCompatibleProviderAdapter.DEFAULT_OPENAI_ENDPOINT;
    static final String DEFAULT_GROQ_ENDPOINT = OpenAiCompatibleProviderAdapter.DEFAULT_GROQ_ENDPOINT;
    static final String DEFAULT_GEMINI_MODELS_BASE = GeminiProviderAdapter.DEFAULT_GEMINI_MODELS_BASE;

    static final String DEFAULT_GEMINI_MODEL = GeminiProviderAdapter.DEFAULT_GEMINI_MODEL;
    static final String DEFAULT_OPENAI_MODEL = OpenAiCompatibleProviderAdapter.DEFAULT_OPENAI_MODEL;
    static final String DEFAULT_GROQ_MODEL = OpenAiCompatibleProviderAdapter.DEFAULT_GROQ_MODEL;

    private static final String PLACEHOLDER_API_KEY = "YOUR_API_KEY_HERE";
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final int MAX_TRANSIENT_HTTP_RETRIES = 2;
    private static final int MAX_TIMEOUT_RETRIES = 1;
    private static final long DEFAULT_BASE_RETRY_DELAY_MS = 1_200L;
    private static final long DEFAULT_429_COOLDOWN_MS = 10_000L;
    private static final long RATE_LIMIT_WINDOW_MS = 60_000L;
    private static final int MAX_ERROR_SUMMARY_LENGTH = 400;

    private static final Pattern CODE_FENCE_PATTERN = Pattern.compile(
            "```(?:[a-zA-Z0-9_-]+)?\\s*([\\s\\S]*?)```",
            Pattern.MULTILINE
    );

    private static final AtomicInteger THREAD_COUNTER = new AtomicInteger(1);

    private final AiBehaviorConfig config;
    private final Logger logger;
    private final AiTrafficController trafficController;
    private final Map<String, AiProviderAdapter> adapters;
    private final Duration requestTimeoutOverride;
    private final long baseRetryDelayMs;
    private final LongSupplier clockMillis;

    private final ExecutorService httpExecutor;
    private final ScheduledExecutorService retryScheduler;
    private final HttpClient httpClient;
    private final Set<CompletableFuture<?>> activeFutures = ConcurrentHashMap.newKeySet();

    private final Object rateLimitLock = new Object();
    private final Deque<Long> requestTimestampsMs = new ArrayDeque<>();
    private volatile long rateLimitedUntilMs = 0L;
    private volatile boolean closed = false;

    public AiApiClient(AiBehaviorConfig config, Logger logger) {
        this(config, logger, (AiTrafficController) null);
    }

    public AiApiClient(AiBehaviorConfig config, Logger logger, AiTrafficController trafficController) {
        this(config, logger, DEFAULT_OPENAI_ENDPOINT, DEFAULT_GROQ_ENDPOINT, DEFAULT_GEMINI_MODELS_BASE,
                null, DEFAULT_BASE_RETRY_DELAY_MS, System::currentTimeMillis, trafficController);
    }

    AiApiClient(AiBehaviorConfig config, Logger logger,
                String openAiEndpointUrl, String geminiModelsBaseUrl) {
        this(config, logger, openAiEndpointUrl, openAiEndpointUrl, geminiModelsBaseUrl,
                null, DEFAULT_BASE_RETRY_DELAY_MS, System::currentTimeMillis, null);
    }

    AiApiClient(AiBehaviorConfig config, Logger logger,
                String openAiEndpointUrl, String groqEndpointUrl, String geminiModelsBaseUrl) {
        this(config, logger, openAiEndpointUrl, groqEndpointUrl, geminiModelsBaseUrl,
                null, DEFAULT_BASE_RETRY_DELAY_MS, System::currentTimeMillis, null);
    }

    AiApiClient(AiBehaviorConfig config, Logger logger,
                String openAiEndpointUrl, String groqEndpointUrl, String geminiModelsBaseUrl,
                Duration requestTimeoutOverride, long baseRetryDelayMs, LongSupplier clockMillis) {
        this(config, logger, openAiEndpointUrl, groqEndpointUrl, geminiModelsBaseUrl,
                requestTimeoutOverride, baseRetryDelayMs, clockMillis, null);
    }

    AiApiClient(AiBehaviorConfig config, Logger logger,
                String openAiEndpointUrl, String groqEndpointUrl, String geminiModelsBaseUrl,
                Duration requestTimeoutOverride, long baseRetryDelayMs, LongSupplier clockMillis,
                AiTrafficController trafficController) {
        this.config = Objects.requireNonNull(config, "config");
        this.logger = (logger != null) ? logger : Logger.getLogger(AiApiClient.class.getName());
        this.trafficController = trafficController;
        this.adapters = Map.of(
                "GEMINI", new GeminiProviderAdapter(nonBlankOrDefault(geminiModelsBaseUrl, DEFAULT_GEMINI_MODELS_BASE)),
                "OPENAI", OpenAiCompatibleProviderAdapter.openAi(nonBlankOrDefault(openAiEndpointUrl, DEFAULT_OPENAI_ENDPOINT)),
                "GROQ", OpenAiCompatibleProviderAdapter.groq(nonBlankOrDefault(groqEndpointUrl, DEFAULT_GROQ_ENDPOINT)),
                "CUSTOM", OpenAiCompatibleProviderAdapter.custom()
        );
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
        String systemPrompt = AiBehaviorPromptBuilder.buildBatchDecisionSystemPrompt(config);
        String userPayload = AiBehaviorPromptBuilder.buildBatchDecisionUserPrompt(request);
        int effectiveMaxTokens = resolveBatchDecisionMaxTokens(request);
        return executeStructuredJsonRequest(
                AiDebugTracer.Category.BEHAVIOR,
                AiTrafficController.Priority.BEHAVIOR_BATCH,
                systemPrompt,
                userPayload,
                effectiveMaxTokens,
                AiBehaviorPromptBuilder.buildBatchDecisionResponseSchema(),
                rawText -> {
                    BatchDecisionResponse parsed = BatchDecisionResponse.parseLenient(rawText);
                    return (parsed != null && !parsed.decisions().isEmpty()) ? parsed : null;
                }
        );
    }

    int resolveBatchDecisionMaxTokens(BatchDecisionRequest request) {
        int botsCount = (request != null && request.bots() != null) ? request.bots().size() : 0;
        return Math.min(4096, Math.max(config.getMaxTokens(), 420 + botsCount * 260));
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
        String systemPrompt = AiBehaviorPromptBuilder.buildProfileSynthesisSystemPrompt();
        String userPrompt = AiBehaviorPromptBuilder.buildProfileSynthesisUserPrompt(currentProfile, snapshot, config);
        return executeStructuredJsonRequest(
                AiDebugTracer.Category.LEARN,
                AiTrafficController.Priority.PROFILE_LEARN,
                systemPrompt,
                userPrompt,
                Math.max(1, config.getMaxTokens()),
                AiBehaviorPromptBuilder.buildProfileSynthesisResponseSchema(),
                AiApiClient::parseProfileResponse
        );
    }

    /**
     * Shuts down HTTP and retry executor services cleanly.
     */
    public void shutdown() {
        this.closed = true;
        for (CompletableFuture<?> future : activeFutures) {
            future.complete(null);
        }
        activeFutures.clear();
        retryScheduler.shutdownNow();
        httpExecutor.shutdownNow();
    }

    /**
     * Returns {@code true} if the configured provider has sufficient credentials/endpoint to execute requests.
     */
    public boolean isConfigured() {
        String provider = normalizeProvider(config.getEffectiveProvider());
        AiProviderAdapter adapter = adapters.get(provider);
        if (adapter == null) {
            return false;
        }
        return adapter.isReady(
                sanitizeApiKey(config.getEffectiveApiKey()),
                config.getEffectiveEndpoint(),
                config.getEffectiveModel()
        );
    }

    /**
     * Returns {@code true} if requests are currently blocked by either upstream backoff or the local RPM limit.
     */
    public boolean isRateLimited() {
        if (trafficController != null) {
            return trafficController.isInGlobalBackoff();
        }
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

    private <T> CompletableFuture<T> executeStructuredJsonRequest(AiDebugTracer.Category domainCategory,
                                                                  AiTrafficController.Priority priority,
                                                                  String systemPrompt,
                                                                  String userPrompt,
                                                                  int maxTokens,
                                                                  JsonObject responseSchema,
                                                                  Function<String, T> domainParser) {
        if (closed) {
            return CompletableFuture.completedFuture(null);
        }

        String provider = normalizeProvider(config.getEffectiveProvider());
        AiProviderAdapter adapter = adapters.get(provider);
        String apiKey = sanitizeApiKey(config.getEffectiveApiKey());

        if (adapter == null) {
            logger.warning("[AiApiClient] Unsupported AI provider '" + provider + "'.");
            return CompletableFuture.completedFuture(null);
        }
        if (!adapter.isReady(apiKey, config.getEffectiveEndpoint(), config.getEffectiveModel())) {
            return CompletableFuture.completedFuture(null);
        }

        AiProviderAdapter.PreparedRequest prepared;
        try {
            Duration timeout = (requestTimeoutOverride != null)
                    ? requestTimeoutOverride
                    : Duration.ofSeconds(Math.max(1, config.getTimeoutSeconds()));
            prepared = adapter.buildRequest(
                    apiKey,
                    config.getEffectiveEndpoint(),
                    config.getEffectiveModel(),
                    systemPrompt,
                    userPrompt,
                    Math.max(1, maxTokens),
                    config.getTemperature(),
                    timeout,
                    responseSchema
            );
            if (prepared == null) {
                return CompletableFuture.completedFuture(null);
            }
        } catch (Exception e) {
            logger.warning("[AiApiClient] Failed to prepare " + provider + " request: "
                    + formatException(e, apiKey));
            return CompletableFuture.completedFuture(null);
        }

        Function<String, T> safeParser = body -> {
            String text = adapter.extractResponseText(body, logger);
            String finishReason = adapter.extractFinishReason(body);
            if (text == null || text.isBlank()) {
                AiDebugTracer.trace(domainCategory, logger,
                        "%s returned empty structured text (host=%s, model=%s, finishReason=%s) -> fallback",
                        prepared.providerLabel(), prepared.targetHost(), prepared.modelName(),
                        finishReason != null ? finishReason : "unknown");
                return null;
            }
            T parsed = domainParser.apply(text);
            if (parsed == null) {
                AiDebugTracer.trace(domainCategory, logger,
                        "%s response failed domain parse (host=%s, model=%s, finishReason=%s, preview=%s) -> fallback",
                        prepared.providerLabel(), prepared.targetHost(), prepared.modelName(),
                        finishReason != null ? finishReason : "unknown",
                        formatPreview(text, apiKey));
            }
            return parsed;
        };

        if (trafficController != null) {
            return submitThroughTrafficController(domainCategory, priority, prepared, apiKey, safeParser);
        }

        if (!tryAcquireRateLimitPermit()) {
            AiDebugTracer.trace(AiDebugTracer.Category.TRAFFIC, logger,
                    "Skipped %s %s request due to local RPM limit / 429 cooldown (host=%s, model=%s)",
                    priority.name(), provider, prepared.targetHost(), prepared.modelName());
            return CompletableFuture.completedFuture(null);
        }

        AiDebugTracer.trace(domainCategory, logger,
                "Dispatching %s request to host=%s model=%s",
                prepared.providerLabel(), prepared.targetHost(), prepared.modelName());
        return trackFuture(sendWithRetry(domainCategory, prepared, apiKey, safeParser));
    }

    private <T> CompletableFuture<T> submitThroughTrafficController(AiDebugTracer.Category domainCategory,
                                                                    AiTrafficController.Priority priority,
                                                                    AiProviderAdapter.PreparedRequest prepared,
                                                                    String apiKey,
                                                                    Function<String, T> responseParser) {
        CompletableFuture<T> outerFuture = trackFuture(new CompletableFuture<>());
        AiTrafficController.DispatchDecision decision = trafficController.submit(null, priority, () -> {
            if (closed || outerFuture.isDone()) {
                outerFuture.complete(null);
                return CompletableFuture.completedFuture(null);
            }
            AiDebugTracer.trace(domainCategory, logger,
                    "Executing %s request (priority=%s, host=%s, model=%s)",
                    prepared.providerLabel(), priority.name(), prepared.targetHost(), prepared.modelName());
            CompletableFuture<T> attemptFuture = sendWithRetry(domainCategory, prepared, apiKey, responseParser);
            attemptFuture.whenComplete((val, ex) -> {
                if (ex != null) {
                    outerFuture.complete(null);
                } else {
                    outerFuture.complete(val);
                }
            });
            return attemptFuture;
        });

        AiTrafficController.SubmitResult submitResult = decision.result();
        if (submitResult == AiTrafficController.SubmitResult.ACCEPTED
                || submitResult == AiTrafficController.SubmitResult.QUEUED) {
            AiDebugTracer.trace(AiDebugTracer.Category.TRAFFIC, logger,
                    "TrafficController %s %s (provider=%s, host=%s, model=%s)",
                    submitResult.name(), priority.name(), prepared.providerLabel(),
                    prepared.targetHost(), prepared.modelName());
            return outerFuture;
        }

        AiDebugTracer.trace(AiDebugTracer.Category.TRAFFIC, logger,
                "TrafficController rejected %s (%s, retryAfter=%ds, host=%s, model=%s) -> fallback",
                priority.name(), submitResult.name(), decision.retryAfterSeconds(),
                prepared.targetHost(), prepared.modelName());
        outerFuture.complete(null);
        return outerFuture;
    }

    private <T> CompletableFuture<T> trackFuture(CompletableFuture<T> future) {
        activeFutures.add(future);
        future.whenComplete((r, e) -> activeFutures.remove(future));
        return future;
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

    // --------------------- Non-Blocking Retries & Redaction ---------------------

    private <T> CompletableFuture<T> sendWithRetry(AiDebugTracer.Category domainCategory,
                                                   AiProviderAdapter.PreparedRequest prepared,
                                                   String apiKey,
                                                   Function<String, T> responseParser) {
        CompletableFuture<T> result = new CompletableFuture<>();
        long startedAtMs = clockMillis.getAsLong();
        executeAttempt(domainCategory, prepared, apiKey, responseParser, 0, 0, startedAtMs, result);
        return result;
    }

    private <T> void executeAttempt(AiDebugTracer.Category domainCategory,
                                    AiProviderAdapter.PreparedRequest prepared,
                                    String apiKey,
                                    Function<String, T> responseParser,
                                    int httpRetriesUsed,
                                    int timeoutRetriesUsed,
                                    long startedAtMs,
                                    CompletableFuture<T> result) {
        if (closed || result.isDone()) {
            result.complete(null);
            return;
        }
        HttpRequest request = prepared.request();
        String providerLabel = prepared.providerLabel();
        String modelTag = prepared.modelTag();
        int totalRetriesUsed = httpRetriesUsed + timeoutRetriesUsed;

        try {
            httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                    .whenComplete((response, ex) -> {
                        long latencyMs = Math.max(0L, clockMillis.getAsLong() - startedAtMs);
                        try {
                            if (ex != null) {
                                if (isHttpTimeoutException(ex)
                                        && timeoutRetriesUsed < MAX_TIMEOUT_RETRIES
                                        && totalRetriesUsed < MAX_TRANSIENT_HTTP_RETRIES
                                        && !closed) {
                                    long delayMs = computeRetryDelayMs(totalRetriesUsed + 1);
                                    AiDebugTracer.trace(AiDebugTracer.Category.TRAFFIC, logger,
                                            "%s timeout on host=%s model=%s (attempt %d/%d); retrying in %dms: %s",
                                            providerLabel, prepared.targetHost(), prepared.modelName(),
                                            timeoutRetriesUsed + 1, MAX_TIMEOUT_RETRIES + 1,
                                            delayMs, formatException(ex, apiKey));
                                    scheduleRetry(delayMs, () -> executeAttempt(
                                            domainCategory, prepared, apiKey, responseParser,
                                            httpRetriesUsed, timeoutRetriesUsed + 1, startedAtMs, result), result);
                                    return;
                                }
                                String attemptsSuffix = totalRetriesUsed > 0
                                        ? " after " + (totalRetriesUsed + 1) + " attempts" : "";
                                logger.warning("[AiApiClient] " + providerLabel + " request failed" + modelTag
                                        + attemptsSuffix + ": " + formatException(ex, apiKey));
                                AiDebugTracer.trace(domainCategory, logger,
                                        "%s request failed (host=%s, model=%s, latencyMs=%d, err=%s) -> fallback",
                                        providerLabel, prepared.targetHost(), prepared.modelName(),
                                        latencyMs, formatException(ex, apiKey));
                                result.complete(null);
                                return;
                            }

                            int status = response.statusCode();
                            if (status == 200) {
                                if (trafficController != null) {
                                    trafficController.recordUpstreamSuccess();
                                }
                                AiDebugTracer.trace(domainCategory, logger,
                                        "%s HTTP 200 (host=%s, model=%s, latencyMs=%d)",
                                        providerLabel, prepared.targetHost(), prepared.modelName(), latencyMs);
                                result.complete(responseParser.apply(response.body()));
                                return;
                            }
                            if (status == 429) {
                                int retryAfter = parseRetryAfterSeconds(response);
                                applyRateLimitCooldown(retryAfter);
                                if (trafficController != null) {
                                    trafficController.recordUpstreamRateLimit(retryAfter);
                                }
                                AiDebugTracer.trace(AiDebugTracer.Category.TRAFFIC, logger,
                                        "%s HTTP 429 backoff notified (host=%s, model=%s, retryAfter=%ds, latencyMs=%d)",
                                        providerLabel, prepared.targetHost(), prepared.modelName(),
                                        retryAfter, latencyMs);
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
                                AiDebugTracer.trace(AiDebugTracer.Category.TRAFFIC, logger,
                                        "%s HTTP %d on host=%s model=%s (attempt %d/%d); retrying in %dms: %s",
                                        providerLabel, status, prepared.targetHost(), prepared.modelName(),
                                        httpRetriesUsed + 1, MAX_TRANSIENT_HTTP_RETRIES + 1, delayMs,
                                        summarizeErrorBody(response.body(), apiKey));
                                scheduleRetry(delayMs, () -> executeAttempt(
                                        domainCategory, prepared, apiKey, responseParser,
                                        httpRetriesUsed + 1, timeoutRetriesUsed, startedAtMs, result), result);
                                return;
                            }

                            String attemptsSuffix = totalRetriesUsed > 0
                                    ? " after " + (totalRetriesUsed + 1) + " attempts" : "";
                            logger.warning("[AiApiClient] " + providerLabel + " HTTP " + status + modelTag
                                    + attemptsSuffix + ": " + summarizeErrorBody(response.body(), apiKey));
                            AiDebugTracer.trace(domainCategory, logger,
                                    "%s HTTP %d (host=%s, model=%s, latencyMs=%d) -> fallback",
                                    providerLabel, status, prepared.targetHost(), prepared.modelName(), latencyMs);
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
        return AiProviderAdapter.redactSecret(text, secret);
    }

    static String formatPreview(String text, String secret) {
        if (text == null || text.isBlank()) {
            return "<empty>";
        }
        String singleLine = text.replaceAll("[\\r\\n]+", " ").trim();
        String redacted = AiDebugTracer.redactSecrets(redactSecret(singleLine, secret));
        if (redacted.length() <= 240) {
            return redacted;
        }
        String head = AiDebugTracer.truncate(redacted, 120);
        String tail = redacted.substring(redacted.length() - 120);
        return head + " " + tail;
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
