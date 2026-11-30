package org.phantam.fozminespoofcore.chat.ai;

import org.phantam.fozminespoofcore.utils.StringUtils;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Bounded thread-safe sliding-window memory tracking recent global and per-bot chat lines
 * to prevent echo-chamber repetition before broadcasting.
 */
public class AiAntiRepetitionMemory {

    public static final int DEFAULT_MAX_GLOBAL_HISTORY = 30;
    public static final int DEFAULT_MAX_PER_BOT_HISTORY = 10;
    public static final double DEFAULT_JACCARD_THRESHOLD = 0.65;
    public static final long DEFAULT_TTL_MS = 10 * 60_000L;
    private static final int MIN_SUBSTRING_NORMALIZED_CHARS = 14;
    private static final int MIN_SUBSTRING_TOKENS = 3;

    private record Entry(String botNameLower, String rawMessage, String normalized, Set<String> tokens, long timestampMs) {}

    public record CheckResult(boolean repetitive, String reason, double similarity, String matchedEntry) {
        public static CheckResult accepted() {
            return new CheckResult(false, "", 0.0, "");
        }
    }

    private final int maxGlobalHistory;
    private final int maxPerBotHistory;
    private final double jaccardThreshold;
    private final long ttlMs;
    private final LongSupplier clockMillis;

    private final Deque<Entry> globalHistory = new ArrayDeque<>();
    private final Map<String, Deque<Entry>> perBotHistory = new HashMap<>();

    public AiAntiRepetitionMemory() {
        this(DEFAULT_MAX_GLOBAL_HISTORY, DEFAULT_MAX_PER_BOT_HISTORY, DEFAULT_JACCARD_THRESHOLD,
                DEFAULT_TTL_MS, System::currentTimeMillis);
    }

    public AiAntiRepetitionMemory(int maxGlobalHistory, int maxPerBotHistory, double jaccardThreshold,
                                  long ttlMs, LongSupplier clockMillis) {
        this.maxGlobalHistory = Math.max(1, maxGlobalHistory);
        this.maxPerBotHistory = Math.max(1, maxPerBotHistory);
        this.jaccardThreshold = (Double.isFinite(jaccardThreshold) && jaccardThreshold > 0.0 && jaccardThreshold <= 1.0)
                ? jaccardThreshold : DEFAULT_JACCARD_THRESHOLD;
        this.ttlMs = Math.max(0L, ttlMs);
        this.clockMillis = (clockMillis != null) ? clockMillis : System::currentTimeMillis;
    }

    /**
     * Checks whether {@code message} from {@code botName} echoes a recent global or per-bot message
     * without recording it.
     */
    public synchronized CheckResult check(String botName, String message) {
        if (message == null || message.isBlank()) {
            return new CheckResult(true, "blank message", 1.0, "");
        }
        long now = clockMillis.getAsLong();
        pruneExpiredLocked(now);

        String normalized = StringUtils.cleanMessage(message);
        if (normalized.isEmpty()) {
            return CheckResult.accepted();
        }
        Set<String> tokens = tokenize(normalized);
        String botLower = normalizeBot(botName);

        if (botLower != null) {
            Deque<Entry> botEntries = perBotHistory.get(botLower);
            if (botEntries != null) {
                CheckResult botMatch = matchAgainstPool("per-bot", botEntries, normalized, tokens);
                if (botMatch.repetitive()) {
                    return botMatch;
                }
            }
        }

        return matchAgainstPool("global", globalHistory, normalized, tokens);
    }

    /**
     * Records a broadcast chat line from {@code botName} into both global and per-bot sliding windows.
     */
    public synchronized void record(String botName, String message) {
        if (message == null || message.isBlank()) {
            return;
        }
        long now = clockMillis.getAsLong();
        pruneExpiredLocked(now);

        String normalized = StringUtils.cleanMessage(message);
        if (normalized.isEmpty()) {
            return;
        }
        Set<String> tokens = tokenize(normalized);
        String botLower = normalizeBot(botName);
        Entry entry = new Entry(botLower != null ? botLower : "", message.trim(), normalized, tokens, now);

        globalHistory.addLast(entry);
        while (globalHistory.size() > maxGlobalHistory) {
            globalHistory.pollFirst();
        }

        if (botLower != null) {
            Deque<Entry> botDeque = perBotHistory.computeIfAbsent(botLower, k -> new ArrayDeque<>());
            botDeque.addLast(entry);
            while (botDeque.size() > maxPerBotHistory) {
                botDeque.pollFirst();
            }
        }
    }

    /**
     * Atomically checks for repetition and records the line when accepted.
     */
    public synchronized CheckResult checkAndRecord(String botName, String message) {
        CheckResult result = check(botName, message);
        if (!result.repetitive()) {
            record(botName, message);
        }
        return result;
    }

    public synchronized boolean isRepetitive(String botName, String message) {
        return check(botName, message).repetitive();
    }

    public synchronized List<String> getRecentGlobalLines(int limit) {
        if (limit <= 0 || globalHistory.isEmpty()) {
            return Collections.emptyList();
        }
        pruneExpiredLocked(clockMillis.getAsLong());
        if (globalHistory.isEmpty()) {
            return Collections.emptyList();
        }
        List<Entry> list = new ArrayList<>(globalHistory);
        int start = Math.max(0, list.size() - limit);
        List<String> recent = new ArrayList<>(list.size() - start);
        for (int i = start; i < list.size(); i++) {
            recent.add(list.get(i).rawMessage());
        }
        return Collections.unmodifiableList(recent);
    }

    public synchronized void clear() {
        globalHistory.clear();
        perBotHistory.clear();
    }

    private CheckResult matchAgainstPool(String scope, Deque<Entry> pool,
                                         String candidateNorm, Set<String> candidateTokens) {
        for (Entry prev : pool) {
            if (prev.normalized().equals(candidateNorm)) {
                return new CheckResult(true, scope + " exact duplicate", 1.0, prev.rawMessage());
            }

            if (candidateNorm.length() >= MIN_SUBSTRING_NORMALIZED_CHARS
                    && prev.normalized().length() >= MIN_SUBSTRING_NORMALIZED_CHARS
                    && candidateTokens.size() >= MIN_SUBSTRING_TOKENS
                    && prev.tokens().size() >= MIN_SUBSTRING_TOKENS
                    && (candidateNorm.contains(prev.normalized()) || prev.normalized().contains(candidateNorm))) {
                return new CheckResult(true, scope + " substring echo", 1.0, prev.rawMessage());
            }

            if (candidateTokens.size() >= 3 && prev.tokens().size() >= 3) {
                double sim = jaccardSimilarity(candidateTokens, prev.tokens());
                if (sim >= jaccardThreshold) {
                    return new CheckResult(true,
                            String.format(Locale.ROOT, "%s jaccard=%.2f >= %.2f", scope, sim, jaccardThreshold),
                            sim, prev.rawMessage());
                }
            }
        }
        return CheckResult.accepted();
    }

    private void pruneExpiredLocked(long now) {
        if (ttlMs <= 0L) {
            return;
        }
        while (!globalHistory.isEmpty() && (now - globalHistory.peekFirst().timestampMs()) > ttlMs) {
            globalHistory.pollFirst();
        }
        perBotHistory.values().removeIf(deque -> {
            while (!deque.isEmpty() && (now - deque.peekFirst().timestampMs()) > ttlMs) {
                deque.pollFirst();
            }
            return deque.isEmpty();
        });
    }

    static double jaccardSimilarity(Set<String> a, Set<String> b) {
        if (a.isEmpty() && b.isEmpty()) {
            return 1.0;
        }
        if (a.isEmpty() || b.isEmpty()) {
            return 0.0;
        }
        int intersection = 0;
        Set<String> smaller = (a.size() <= b.size()) ? a : b;
        Set<String> larger = (a.size() <= b.size()) ? b : a;
        for (String token : smaller) {
            if (larger.contains(token)) {
                intersection++;
            }
        }
        int union = a.size() + b.size() - intersection;
        return (union == 0) ? 0.0 : (double) intersection / (double) union;
    }

    private static Set<String> tokenize(String normalized) {
        if (normalized == null || normalized.isEmpty()) {
            return Set.of();
        }
        String[] parts = normalized.split("\\s+");
        return new HashSet<>(Arrays.asList(parts));
    }

    private static String normalizeBot(String botName) {
        if (botName == null || botName.isBlank()) {
            return null;
        }
        return botName.trim().toLowerCase(Locale.ROOT);
    }
}
