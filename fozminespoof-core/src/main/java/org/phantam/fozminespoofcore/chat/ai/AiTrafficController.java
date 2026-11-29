package org.phantam.fozminespoofcore.chat.ai;

import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;
import org.phantam.fozminespoofcore.config.AiConfig;

import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Coordinates AI provider request traffic using per-player smooth token buckets,
 * a global RPM token bucket, bounded concurrency permits, a priority queue
 * ({@link Priority#HELP} &gt; {@link Priority#PLAYER} &gt; {@link Priority#BEHAVIOR_BATCH}
 * &gt; {@link Priority#AMBIENT} &gt; {@link Priority#PROFILE_LEARN}),
 * exponential upstream HTTP 429 backoff, and a bounded TTL cache for AI-Help FAQs.
 */
public class AiTrafficController {

    private static final double EPSILON = 1e-9;
    private static final int MAX_HELP_CACHE_ENTRIES = 200;
    private static final int MAX_TRACKED_PLAYER_BUCKETS = 512;
    private static final long IDLE_BUCKET_EVICT_MS = 600_000L;
    private static final int MAX_BACKOFF_SECONDS = 60;
    private static final int[] BACKOFF_SCHEDULE_SECONDS = {5, 10, 20, 30};

    public enum Priority {
        HELP(0),
        PLAYER(1),
        BEHAVIOR_BATCH(2),
        AMBIENT(3),
        PROFILE_LEARN(4);

        public final int rank;

        Priority(int rank) {
            this.rank = rank;
        }

        public boolean isSystemTraffic() {
            return this == BEHAVIOR_BATCH || this == AMBIENT || this == PROFILE_LEARN;
        }
    }

    public enum SubmitResult {
        ACCEPTED,
        QUEUED,
        PLAYER_THROTTLED,
        QUEUE_FULL,
        GLOBAL_BACKOFF
    }

    public record DispatchDecision(SubmitResult result, int retryAfterSeconds) {}

    private static final class TokenBucket {
        double tokens;
        long lastRefillMs;

        TokenBucket(double initialTokens, long nowMs) {
            this.tokens = initialTokens;
            this.lastRefillMs = nowMs;
        }

        void refill(long nowMs, double capacity, int ratePerMinute) {
            if (nowMs > lastRefillMs && ratePerMinute > 0) {
                double elapsedMs = (double) (nowMs - lastRefillMs);
                double added = (elapsedMs * ratePerMinute) / 60_000.0;
                tokens = Math.min(capacity, tokens + added);
                lastRefillMs = nowMs;
            } else if (tokens > capacity) {
                tokens = capacity;
            }
        }
    }

    private static final class QueuedRequest implements Comparable<QueuedRequest> {
        final Priority priority;
        final long sequence;
        final Supplier<CompletableFuture<?>> asyncWork;

        QueuedRequest(Priority priority, long sequence, Supplier<CompletableFuture<?>> asyncWork) {
            this.priority = priority;
            this.sequence = sequence;
            this.asyncWork = asyncWork;
        }

        @Override
        public int compareTo(QueuedRequest other) {
            int cmp = Integer.compare(this.priority.rank, other.priority.rank);
            if (cmp != 0) {
                return cmp;
            }
            return Long.compare(this.sequence, other.sequence);
        }
    }

    private record HelpCacheEntry(String reply, long createdAtMs) {}

    private final AiConfig aiConfig;
    private final Logger logger;
    private final LongSupplier clockMillis;
    private final ScheduledExecutorService scheduler;

    private final Object lock = new Object();
    private final Map<UUID, TokenBucket> playerBuckets = new HashMap<>();
    private final PriorityQueue<QueuedRequest> pendingQueue = new PriorityQueue<>();

    private TokenBucket globalBucket;
    private int inFlight = 0;
    private long sequenceCounter = 0L;
    private long backoffUntilMs = 0L;
    private int consecutiveRateLimits = 0;
    private ScheduledFuture<?> scheduledDrain;
    private long scheduledDrainAtMs = Long.MAX_VALUE;
    private long scheduledDrainGeneration = 0L;
    private boolean draining = false;
    private volatile boolean shutdown = false;

    private final Object cacheLock = new Object();
    private final Map<String, HelpCacheEntry> helpCache = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, HelpCacheEntry> eldest) {
            return size() > MAX_HELP_CACHE_ENTRIES;
        }
    };

    public AiTrafficController(AiConfig aiConfig, Logger logger) {
        this(aiConfig, logger, System::currentTimeMillis, createDefaultScheduler());
    }

    AiTrafficController(AiConfig aiConfig, Logger logger, LongSupplier clockMillis, ScheduledExecutorService scheduler) {
        this.aiConfig = aiConfig;
        this.logger = (logger != null) ? logger : Logger.getLogger(AiTrafficController.class.getName());
        this.clockMillis = (clockMillis != null) ? clockMillis : System::currentTimeMillis;
        this.scheduler = scheduler;
    }

    private static ScheduledExecutorService createDefaultScheduler() {
        return Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "FozmineSpoof-AiTraffic");
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * Submits an asynchronous AI call through per-player token-bucket throttling,
     * upstream 429 backoff checks, global RPM pacing, concurrency caps, and priority queueing.
     */
    public DispatchDecision submit(UUID playerUuid, Priority priority, Supplier<CompletableFuture<?>> asyncWork) {
        if (asyncWork == null) {
            return new DispatchDecision(SubmitResult.QUEUE_FULL, 1);
        }

        Priority effectivePriority = (priority != null) ? priority : Priority.PLAYER;
        boolean executeImmediately = false;

        synchronized (lock) {
            if (shutdown) {
                return new DispatchDecision(SubmitResult.GLOBAL_BACKOFF, 1);
            }

            long now = clockMillis.getAsLong();
            int playerBurst = getPlayerBurstCapacity();
            int playerRefillPerMin = getPlayerRefillPerMinute();
            int globalRpm = getGlobalMaxRequestsPerMinute();
            int maxConcurrent = getMaxConcurrentRequests();
            int maxQueued = getMaxQueuedRequests();

            boolean inBackoff = now < backoffUntilMs;
            int backoffRemainingSeconds = inBackoff
                    ? (int) Math.max(1L, (backoffUntilMs - now + 999L) / 1000L)
                    : 0;

            // Reject system traffic immediately during upstream 429 backoff
            if (effectivePriority.isSystemTraffic() && inBackoff) {
                AiDebugTracer.trace(AiDebugTracer.Category.TRAFFIC, logger,
                        "Rejected %s during global backoff (%ds remaining)", effectivePriority, backoffRemainingSeconds);
                return new DispatchDecision(SubmitResult.GLOBAL_BACKOFF, backoffRemainingSeconds);
            }

            // Smooth per-player token bucket (skipped for system traffic, null UUID, or <= 0 refill rate)
            boolean consumedPlayerToken = false;
            if (!effectivePriority.isSystemTraffic() && playerUuid != null && playerRefillPerMin > 0) {
                TokenBucket bucket = playerBuckets.get(playerUuid);
                if (bucket == null) {
                    if (playerBuckets.size() >= MAX_TRACKED_PLAYER_BUCKETS) {
                        pruneIdlePlayerBucketsLocked(now, playerBurst, playerRefillPerMin);
                    }
                    bucket = new TokenBucket(playerBurst, now);
                    playerBuckets.put(playerUuid, bucket);
                } else {
                    bucket.refill(now, playerBurst, playerRefillPerMin);
                }

                if (bucket.tokens + EPSILON < 1.0) {
                    double needed = Math.max(0.0, 1.0 - bucket.tokens);
                    long waitMs = Math.max(1L, (long) Math.ceil((needed * 60_000.0) / playerRefillPerMin));
                    int retryAfterSeconds = (int) Math.max(1L, (waitMs + 999L) / 1000L);
                    AiDebugTracer.trace(AiDebugTracer.Category.TRAFFIC, logger,
                            "Throttled %s for player=%s (retryAfter=%ds)", effectivePriority, playerUuid, retryAfterSeconds);
                    return new DispatchDecision(SubmitResult.PLAYER_THROTTLED, retryAfterSeconds);
                }

                bucket.tokens = Math.max(0.0, bucket.tokens - 1.0);
                consumedPlayerToken = true;
            }

            // During global backoff, HELP/PLAYER requests queue up (or fail cleanly with token refund if full)
            if (inBackoff) {
                if (pendingQueue.size() >= maxQueued) {
                    if (consumedPlayerToken) {
                        refundPlayerTokenLocked(playerUuid, playerBurst);
                    }
                    AiDebugTracer.trace(AiDebugTracer.Category.TRAFFIC, logger,
                            "Queue full during global backoff for %s (queued=%d/%d)",
                            effectivePriority, pendingQueue.size(), maxQueued);
                    return new DispatchDecision(SubmitResult.GLOBAL_BACKOFF, backoffRemainingSeconds);
                }
                pendingQueue.offer(new QueuedRequest(effectivePriority, sequenceCounter++, asyncWork));
                scheduleDrainLocked(now);
                AiDebugTracer.trace(AiDebugTracer.Category.TRAFFIC, logger,
                        "Queued %s during global backoff (queued=%d/%d)",
                        effectivePriority, pendingQueue.size(), maxQueued);
                return new DispatchDecision(SubmitResult.QUEUED, 0);
            }

            // Check global RPM token bucket and concurrency permits
            TokenBucket gb = null;
            boolean globalTokenAvailable = true;
            if (globalRpm > 0) {
                int globalBurst = computeGlobalBurst(globalRpm, maxConcurrent);
                gb = getOrInitGlobalBucketLocked(now, globalBurst);
                gb.refill(now, globalBurst, globalRpm);
                globalTokenAvailable = (gb.tokens + EPSILON >= 1.0);
            }

            boolean permitAvailable = inFlight < maxConcurrent;
            boolean respectsQueuePriority = pendingQueue.isEmpty()
                    || effectivePriority.rank < pendingQueue.peek().priority.rank;

            if (permitAvailable && globalTokenAvailable && respectsQueuePriority) {
                if (gb != null) {
                    gb.tokens = Math.max(0.0, gb.tokens - 1.0);
                }
                inFlight++;
                executeImmediately = true;
                AiDebugTracer.trace(AiDebugTracer.Category.TRAFFIC, logger,
                        "Accepted %s immediately (inFlight=%d/%d, queued=%d)",
                        effectivePriority, inFlight, maxConcurrent, pendingQueue.size());
            } else {
                // Preserve queue headroom for real players: drop system traffic when queue is >50% full
                if (effectivePriority.isSystemTraffic()
                        && (maxQueued == 0 || pendingQueue.size() * 2 > maxQueued)) {
                    int retryAfter = estimateQueueRetrySecondsLocked(now, globalRpm);
                    AiDebugTracer.trace(AiDebugTracer.Category.TRAFFIC, logger,
                            "Shed system traffic %s at >50%% queue capacity (queued=%d/%d)",
                            effectivePriority, pendingQueue.size(), maxQueued);
                    return new DispatchDecision(SubmitResult.QUEUE_FULL, retryAfter);
                }

                if (pendingQueue.size() >= maxQueued) {
                    if (consumedPlayerToken) {
                        refundPlayerTokenLocked(playerUuid, playerBurst);
                    }
                    int retryAfter = estimateQueueRetrySecondsLocked(now, globalRpm);
                    AiDebugTracer.trace(AiDebugTracer.Category.TRAFFIC, logger,
                            "Queue full for %s (queued=%d/%d, retryAfter=%ds)",
                            effectivePriority, pendingQueue.size(), maxQueued, retryAfter);
                    return new DispatchDecision(SubmitResult.QUEUE_FULL, retryAfter);
                }

                pendingQueue.offer(new QueuedRequest(effectivePriority, sequenceCounter++, asyncWork));
                scheduleDrainLocked(now);
                AiDebugTracer.trace(AiDebugTracer.Category.TRAFFIC, logger,
                        "Queued %s (inFlight=%d/%d, queued=%d/%d)",
                        effectivePriority, inFlight, maxConcurrent, pendingQueue.size(), maxQueued);
                return new DispatchDecision(SubmitResult.QUEUED, 0);
            }
        }

        if (executeImmediately) {
            executeWork(asyncWork);
        }
        return new DispatchDecision(SubmitResult.ACCEPTED, 0);
    }

    /**
     * Records an upstream HTTP 429 rate-limit response and activates exponential global backoff.
     */
    public void recordUpstreamRateLimit(int retryAfterSeconds) {
        boolean shouldWarn = false;
        int appliedSeconds;

        synchronized (lock) {
            int idx = Math.min(consecutiveRateLimits, BACKOFF_SCHEDULE_SECONDS.length - 1);
            consecutiveRateLimits++;
            appliedSeconds = (retryAfterSeconds > 0)
                    ? Math.min(MAX_BACKOFF_SECONDS, retryAfterSeconds)
                    : BACKOFF_SCHEDULE_SECONDS[idx];

            long now = clockMillis.getAsLong();
            long candidateUntil = now + (appliedSeconds * 1000L);
            if (candidateUntil > backoffUntilMs) {
                backoffUntilMs = candidateUntil;
                shouldWarn = true;
            }
            if (!pendingQueue.isEmpty()) {
                scheduleDrainLocked(now);
            }
        }

        if (shouldWarn && logger != null) {
            logger.warning("[AI] Upstream rate limit (HTTP 429) detected; pausing system AI traffic and backing off for "
                    + appliedSeconds + "s.");
            AiDebugTracer.trace(AiDebugTracer.Category.TRAFFIC, logger,
                    "Upstream HTTP 429 backoff activated for %ds (consecutive=%d)",
                    appliedSeconds, consecutiveRateLimits);
        }
    }

    /**
     * Resets the consecutive upstream 429 counter after a successful provider response.
     */
    public void recordUpstreamSuccess() {
        synchronized (lock) {
            consecutiveRateLimits = 0;
        }
    }

    /**
     * Returns a cached AI-Help response for {@code normalizedQuery} if present and unexpired.
     */
    public String getCachedHelpResponse(String normalizedQuery) {
        if (normalizedQuery == null || normalizedQuery.isBlank()) {
            return null;
        }
        int ttlSeconds = getHelpCacheTtlSeconds();
        if (ttlSeconds <= 0) {
            return null;
        }

        long now = clockMillis.getAsLong();
        long ttlMs = ttlSeconds * 1000L;
        synchronized (cacheLock) {
            HelpCacheEntry entry = helpCache.get(normalizedQuery);
            if (entry == null) {
                return null;
            }
            if ((now - entry.createdAtMs()) >= ttlMs) {
                helpCache.remove(normalizedQuery);
                return null;
            }
            return entry.reply();
        }
    }

    /**
     * Caches an AI-Help response in the bounded LRU TTL cache when caching is enabled.
     */
    public void cacheHelpResponse(String normalizedQuery, String reply) {
        if (normalizedQuery == null || normalizedQuery.isBlank() || reply == null || reply.isBlank()) {
            return;
        }
        if (getHelpCacheTtlSeconds() <= 0) {
            return;
        }

        long now = clockMillis.getAsLong();
        synchronized (cacheLock) {
            helpCache.put(normalizedQuery, new HelpCacheEntry(reply, now));
        }
    }

    /**
     * Clears per-player buckets, pending queued requests, help FAQ cache, global token bucket, and backoff state.
     */
    public void reset() {
        synchronized (lock) {
            playerBuckets.clear();
            pendingQueue.clear();
            globalBucket = null;
            backoffUntilMs = 0L;
            consecutiveRateLimits = 0;
            cancelScheduledDrainLocked();
        }
        synchronized (cacheLock) {
            helpCache.clear();
        }
    }

    /**
     * Stops accepting new work, clears queued items, and shuts down the internal daemon scheduler.
     */
    public void shutdown() {
        shutdown = true;
        synchronized (lock) {
            pendingQueue.clear();
            playerBuckets.clear();
            backoffUntilMs = 0L;
            consecutiveRateLimits = 0;
            cancelScheduledDrainLocked();
        }
        synchronized (cacheLock) {
            helpCache.clear();
        }
        if (scheduler != null && !scheduler.isShutdown()) {
            scheduler.shutdownNow();
        }
    }

    private void executeWork(Supplier<CompletableFuture<?>> asyncWork) {
        CompletableFuture<?> future;
        try {
            future = asyncWork.get();
        } catch (Throwable t) {
            onTaskFinished();
            if (logger != null) {
                logger.log(Level.WARNING, "[AI] Traffic controller task execution failed: " + t.getMessage(), t);
            }
            return;
        }

        if (future == null) {
            onTaskFinished();
            return;
        }

        future.whenComplete((result, error) -> onTaskFinished());
    }

    private void onTaskFinished() {
        synchronized (lock) {
            if (inFlight > 0) {
                inFlight--;
            }
        }
        drainQueue();
    }

    private void onScheduledDrain(long generation) {
        synchronized (lock) {
            if (scheduledDrainGeneration == generation) {
                scheduledDrain = null;
                scheduledDrainAtMs = Long.MAX_VALUE;
            }
        }
        drainQueue();
    }

    void drainQueue() {
        synchronized (lock) {
            if (draining) {
                return;
            }
            draining = true;
        }

        try {
            while (true) {
                Supplier<CompletableFuture<?>> nextWork;
                synchronized (lock) {
                    if (shutdown || pendingQueue.isEmpty()) {
                        if (pendingQueue.isEmpty()) {
                            cancelScheduledDrainLocked();
                        }
                        draining = false;
                        return;
                    }

                    long now = clockMillis.getAsLong();
                    if (now < backoffUntilMs) {
                        scheduleDrainLocked(now);
                        draining = false;
                        return;
                    }

                    int maxConcurrent = getMaxConcurrentRequests();
                    if (inFlight >= maxConcurrent) {
                        draining = false;
                        return;
                    }

                    int globalRpm = getGlobalMaxRequestsPerMinute();
                    if (globalRpm > 0) {
                        int globalBurst = computeGlobalBurst(globalRpm, maxConcurrent);
                        TokenBucket gb = getOrInitGlobalBucketLocked(now, globalBurst);
                        gb.refill(now, globalBurst, globalRpm);
                        if (gb.tokens + EPSILON < 1.0) {
                            scheduleDrainLocked(now);
                            draining = false;
                            return;
                        }
                        gb.tokens = Math.max(0.0, gb.tokens - 1.0);
                    }

                    QueuedRequest req = pendingQueue.poll();
                    if (req == null) {
                        draining = false;
                        return;
                    }
                    inFlight++;
                    nextWork = req.asyncWork;
                }

                executeWork(nextWork);
            }
        } catch (Throwable t) {
            synchronized (lock) {
                draining = false;
            }
            throw t;
        }
    }

    private void scheduleDrainLocked(long now) {
        if (shutdown || scheduler == null || scheduler.isShutdown() || pendingQueue.isEmpty()) {
            return;
        }

        long delayMs;
        if (now < backoffUntilMs) {
            delayMs = Math.max(1L, backoffUntilMs - now);
        } else {
            int maxConcurrent = getMaxConcurrentRequests();
            if (inFlight >= maxConcurrent) {
                return;
            }
            int globalRpm = getGlobalMaxRequestsPerMinute();
            if (globalRpm <= 0) {
                delayMs = 1L;
            } else {
                int globalBurst = computeGlobalBurst(globalRpm, maxConcurrent);
                TokenBucket gb = getOrInitGlobalBucketLocked(now, globalBurst);
                gb.refill(now, globalBurst, globalRpm);
                double needed = Math.max(0.0, 1.0 - gb.tokens);
                delayMs = (needed <= EPSILON)
                        ? 1L
                        : Math.max(1L, (long) Math.ceil((needed * 60_000.0) / globalRpm));
            }
        }

        long targetAtMs = now + delayMs;
        boolean obsoletePreBackoff = (now < backoffUntilMs) && (scheduledDrainAtMs < backoffUntilMs);
        if (scheduledDrain != null && !scheduledDrain.isDone()
                && !obsoletePreBackoff
                && scheduledDrainAtMs <= targetAtMs) {
            return;
        }
        cancelScheduledDrainLocked();
        try {
            long generation = ++scheduledDrainGeneration;
            scheduledDrainAtMs = targetAtMs;
            scheduledDrain = scheduler.schedule(() -> onScheduledDrain(generation), delayMs, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException ignored) {
            scheduledDrain = null;
            scheduledDrainAtMs = Long.MAX_VALUE;
        }
    }

    private void cancelScheduledDrainLocked() {
        scheduledDrainGeneration++;
        if (scheduledDrain != null) {
            scheduledDrain.cancel(false);
            scheduledDrain = null;
        }
        scheduledDrainAtMs = Long.MAX_VALUE;
    }

    private TokenBucket getOrInitGlobalBucketLocked(long now, int globalBurst) {
        if (globalBucket == null) {
            globalBucket = new TokenBucket(globalBurst, now);
        }
        return globalBucket;
    }

    private void refundPlayerTokenLocked(UUID playerUuid, int capacity) {
        if (playerUuid == null) {
            return;
        }
        TokenBucket bucket = playerBuckets.get(playerUuid);
        if (bucket != null) {
            bucket.tokens = Math.min(capacity, bucket.tokens + 1.0);
        }
    }

    private void pruneIdlePlayerBucketsLocked(long now, int capacity, int refillPerMin) {
        Iterator<Map.Entry<UUID, TokenBucket>> it = playerBuckets.entrySet().iterator();
        while (it.hasNext()) {
            TokenBucket bucket = it.next().getValue();
            bucket.refill(now, capacity, refillPerMin);
            if ((now - bucket.lastRefillMs) >= IDLE_BUCKET_EVICT_MS || bucket.tokens + EPSILON >= capacity) {
                it.remove();
            }
        }
    }

    private int estimateQueueRetrySecondsLocked(long now, int globalRpm) {
        if (now < backoffUntilMs) {
            return (int) Math.max(1L, (backoffUntilMs - now + 999L) / 1000L);
        }
        if (globalRpm > 0) {
            long msPerToken = Math.max(1_000L, (long) Math.ceil(60_000.0 / globalRpm));
            return (int) Math.max(1L, (msPerToken + 999L) / 1000L);
        }
        return 2;
    }

    static int computeGlobalBurst(int globalRpm, int maxConcurrent) {
        return Math.max(1, Math.min(maxConcurrent, Math.max(2, globalRpm / 3)));
    }

    private int getPlayerBurstCapacity() {
        return (aiConfig != null) ? Math.max(1, aiConfig.getPlayerBurstCapacity()) : 6;
    }

    private int getPlayerRefillPerMinute() {
        return (aiConfig != null) ? aiConfig.getPlayerRefillPerMinute() : 12;
    }

    private int getGlobalMaxRequestsPerMinute() {
        return (aiConfig != null) ? aiConfig.getGlobalMaxRequestsPerMinute() : 20;
    }

    private int getMaxConcurrentRequests() {
        return (aiConfig != null) ? Math.max(1, aiConfig.getMaxConcurrentRequests()) : 3;
    }

    private int getMaxQueuedRequests() {
        return (aiConfig != null) ? Math.max(0, aiConfig.getMaxQueuedRequests()) : 12;
    }

    private int getHelpCacheTtlSeconds() {
        return (aiConfig != null) ? aiConfig.getHelpCacheTtlSeconds() : 300;
    }

    public int getPendingQueueSize() {
        synchronized (lock) {
            return pendingQueue.size();
        }
    }

    public int getInFlightCount() {
        synchronized (lock) {
            return inFlight;
        }
    }

    public boolean isInGlobalBackoff() {
        synchronized (lock) {
            return clockMillis.getAsLong() < backoffUntilMs;
        }
    }

    public long getBackoffRemainingMs() {
        synchronized (lock) {
            return Math.max(0L, backoffUntilMs - clockMillis.getAsLong());
        }
    }
}
