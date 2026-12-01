package org.phantam.fozminespoofcore.ai.plan;

import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe bounded rolling episodic action memory per bot UUID.
 */
public class BotActionMemory {

    public static final int DEFAULT_MAX_ENTRIES = 12;

    /**
     * Immutable episodic memory record of one bot action or milestone.
     */
    public record Entry(
            long timestampMs,
            String action,
            String summary,
            String outcome
    ) {
        public Entry {
            action = sanitizeToken(action, "UNKNOWN");
            summary = sanitizeToken(summary, "");
            outcome = sanitizeToken(outcome, "ok");
        }

        public String toCompactString() {
            String base = summary.isEmpty() ? action : action + "(" + summary + ")";
            return base + "->" + outcome;
        }
    }

    private final int maxEntriesPerBot;
    private final ConcurrentHashMap<UUID, Deque<Entry>> logs = new ConcurrentHashMap<>();

    public BotActionMemory() {
        this(DEFAULT_MAX_ENTRIES);
    }

    public BotActionMemory(AiBehaviorConfig config) {
        this(config != null ? config.getMemoryLogSize() : DEFAULT_MAX_ENTRIES);
    }

    public BotActionMemory(int maxEntriesPerBot) {
        this.maxEntriesPerBot = Math.max(1, maxEntriesPerBot);
    }

    /**
     * Appends an episodic action entry for {@code botId}, evicting the oldest entries beyond the configured cap.
     */
    public void record(UUID botId, String action, String summary, String outcome) {
        if (botId == null) {
            return;
        }
        Entry entry = new Entry(System.currentTimeMillis(), action, summary, outcome);
        Deque<Entry> deque = logs.computeIfAbsent(botId, ignored -> new ArrayDeque<>(maxEntriesPerBot));
        synchronized (deque) {
            deque.addLast(entry);
            while (deque.size() > maxEntriesPerBot) {
                deque.removeFirst();
            }
        }
    }

    /**
     * Returns an immutable snapshot of recent entries for {@code botId} from oldest to newest.
     */
    public List<Entry> getRecentEntries(UUID botId) {
        if (botId == null) {
            return List.of();
        }
        Deque<Entry> deque = logs.get(botId);
        if (deque == null) {
            return List.of();
        }
        synchronized (deque) {
            if (deque.isEmpty()) {
                return List.of();
            }
            return Collections.unmodifiableList(new ArrayList<>(deque));
        }
    }

    /**
     * Formats up to {@code maxEntries} most recent entries as a compact single-line summary
     * suitable for LLM decision prompts.
     */
    public String formatRecentLog(UUID botId, int maxEntries) {
        if (botId == null || maxEntries <= 0) {
            return "";
        }
        List<Entry> all = getRecentEntries(botId);
        if (all.isEmpty()) {
            return "";
        }
        int start = Math.max(0, all.size() - maxEntries);
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < all.size(); i++) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(all.get(i).toCompactString());
        }
        return sb.toString();
    }

    public int getMaxEntriesPerBot() {
        return maxEntriesPerBot;
    }

    public void removeBot(UUID botId) {
        if (botId != null) {
            logs.remove(botId);
        }
    }

    public void clear() {
        logs.clear();
    }

    private static String sanitizeToken(String raw, String fallback) {
        if (raw == null) {
            return fallback;
        }
        String cleaned = raw.replace('\n', ' ').replace('\r', ' ').trim();
        return cleaned.isEmpty() ? fallback : cleaned;
    }
}
