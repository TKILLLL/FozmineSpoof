package org.phantam.fozminespoofcore.chat.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.scheduler.BukkitTask;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;
import org.phantam.fozminespoofcore.utils.ColorUtils;
import org.phantam.fozminespoofcore.utils.Range;
import org.phantam.fozminespoofcore.utils.StringUtils;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Core processor for AI-driven chat interactions between players and simulated bots.
 * Supports smooth unlimited multi-turn conversations with rolling sliding-window history,
 * priority-queued traffic shaping, rapid message coalescing, open/general player chat reactions,
 * context-aware multi-pair/group AI-to-AI conversations, and command-safe output sanitization.
 */
public class AiChatProcessor {

    private static final int MAX_CHAT_LENGTH = 256;
    static final int AI_HELP_MIN_MAX_INPUT_LENGTH = 300;
    private static final long IN_FLIGHT_STALE_MS = 45_000L;
    private static final long AI_TO_AI_BUSY_STALE_MS = 120_000L;
    private static final int GENERAL_CHAT_MIN_OUTPUT_TOKENS = 320;
    private static final int AI_TO_AI_MIN_OUTPUT_TOKENS = 450;
    private static final int MAX_KB_CONTEXT_CHARS = 600;
    static final int RECENT_AI_TO_AI_TOPICS_MEMORY = 6;
    private static final int MAX_RECENT_AI_TO_AI_SPEAKERS = 16;

    static final String NATURAL_STYLE_DIRECTIVE =
            "Adapt your speaking style naturally to the conversation's language — "
            + "NEVER paste English catchphrases (like 'deadass', 'ngl', 'smh', 'oof') verbatim into non-English sentences, "
            + "and avoid writing entire replies in ALL CAPS.";

    // Diverse 16-topic rotation pool for ambient AI-to-AI conversations (last 6 topics excluded to prevent loops).
    static final List<String> AI_TO_AI_TOPICS = List.of(
            "deep cave diamond hunting at deepslate level (Y -58) and dodging lava",
            "exploring a Nether fortress for blaze rods and wither skeleton skulls",
            "building and decorating a survival base, storage room, or medieval house",
            "enchanting gear at level 30 and rolling for Fortune III or Mending",
            "surviving creepers, skeletons, or phantoms outside at night",
            "farming crops, sugarcane, pumpkins, or automating a redstone farm",
            "exploring an ancient city, lush cave, ruined portal, or trial chamber",
            "comparing armor trims, elytra flying, or preparing for the Ender Dragon",
            "fishing by the river for enchanted books, saddles, or name tags",
            "brewing potions like fire resistance, night vision, or strength for a trip",
            "building an iron golem farm or mob XP grinder",
            "mining ancient debris for netherite with beds or TNT in the Nether",
            "exploring ocean monuments, buried treasure maps, or sunken shipwrecks",
            "taming wolves, horses, cats, or breeding bees and axolotls",
            "setting up a player shop, auction deals, or comparing server economy prices",
            "friendly PvP duel banter, parkour challenges, or showing off builds near spawn"
    );

    private static final Pattern LEGACY_SECTION_CODE_PATTERN = Pattern.compile("(?i)\\u00A7[0-9a-fk-orx]");
    private static final Pattern CONTROL_CHARS_PATTERN = Pattern.compile("[\\p{Cntrl}]+");
    private static final Pattern MULTI_SPACE_PATTERN = Pattern.compile("\\s+");
    private static final Pattern HORIZONTAL_SPACE_PATTERN = Pattern.compile("[ \\t]+");
    private static final Pattern TEMPLATE_PLACEHOLDER_PATTERN = Pattern.compile(
            "\\{bot}|\\{name}|%fakeplayer_name%|\\{message}|%fakeplayer_message%|\\{prefix}"
    );
    private static final Pattern MARKDOWN_FENCE_PATTERN = Pattern.compile("```[a-zA-Z0-9_-]*\\s*([\\s\\S]*?)```");
    private static final Pattern LEADING_LIST_MARKER_PATTERN = Pattern.compile("^\\s*(?:[-*•]|\\d+[.)])\\s*");
    private static final Pattern TRAILING_PUNCTUATION_PATTERN = Pattern.compile("[?!.,;:]+$");

    // Unaccented multi-word phrases indicating a question or open inquiry in Vietnamese or English.
    private static final List<String> QUESTION_PHRASES_UNACCENTED = List.of(
            "nhu nao", "the nao", "o dau", "lam sao", "co ai", "ai biet",
            "bao nhieu", "khi nao", "tai sao", "ai di", "duoc khong", "duoc ko",
            "dc khong", "dc ko", "dc k", "la gi", "cai gi", "cho hoi",
            "xin hoi", "chi minh", "chi tui", "huong dan", "cach lam",
            "cach mua", "mua o dau", "ai ban", "ai mua", "ai trade",
            "how to", "how do", "how can", "how are", "how much", "how many",
            "what is", "what are", "whats", "where is", "where can", "where do",
            "who is", "who wants", "why is", "why do", "can someone", "can anyone",
            "does anyone", "is there", "anyone want", "anybody want",
            "anyone know", "anybody know"
    );

    // Standalone question tokens (checked on unaccented cleaned words).
    private static final Set<String> QUESTION_SINGLE_TOKENS_UNACCENTED = Set.of(
            "sao", "anyone", "anybody"
    );

    // Standalone accented Vietnamese question tokens (checked on original lowercased text).
    private static final Set<String> QUESTION_SINGLE_TOKENS_ACCENTED = Set.of(
            "đâu", "nào", "gì", "sao", "mấy"
    );

    // English sentence-opening interrogatives (checked as leading word).
    private static final Set<String> ENGLISH_LEADING_QUESTION_WORDS = Set.of(
            "how", "what", "where", "who", "why", "when", "which"
    );

    private final FozmineSpoofCore plugin;
    private final AiConfig aiConfig;
    private final AiPersonalityManager personalityManager;
    private final AiProviderService providerService;
    private final AiTrafficController trafficControllerOverride;
    private final ServerContextTracker contextTrackerOverride;
    private final MessageCoalescer messageCoalescer;
    private final BukkitTask cleanupTask;

    // Fallback per-player rate limiting tracking (used only if AiTrafficController is unavailable)
    private final Map<UUID, Deque<Long>> rateLimits = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastRateLimitWarnTime = new ConcurrentHashMap<>();

    // Prevents duplicate provider calls while a response for the same player/bot pair is pending: key -> startEpochMs.
    private final Map<String, Long> inFlightRequests = new ConcurrentHashMap<>();
    // Prevents overlapping AI-to-AI conversations involving the same bot: botNameLower -> acquireEpochMs.
    private final Map<String, Long> busyAiToAiBots = new ConcurrentHashMap<>();
    // Ring buffers keeping recent AI-to-AI topic indices and speaker names so dialogues stay fresh & rotated.
    private final Deque<Integer> recentAiToAiTopicIndices = new ArrayDeque<>(RECENT_AI_TO_AI_TOPICS_MEMORY);
    private final Deque<String> recentAiToAiSpeakers = new ArrayDeque<>();

    // General open-chat gentle pacing
    private final AtomicLong generalChatCooldownUntil = new AtomicLong(0L);
    private final AtomicLong generalChatInFlightSince = new AtomicLong(0L);

    // Active multi-turn conversation sessions: Key format "PlayerUUID:botname"
    final Map<String, ConversationSession> activeSessions = new ConcurrentHashMap<>();

    public record ConversationSession(
            UUID playerUuid,
            String botName,
            long startTime,
            long lastInteractionTime,
            int turnsCompleted,
            int maxTurns,
            long expiryMs,
            List<AiProviderService.ChatMessage> history
    ) {
        /**
         * Appends a new user/assistant turn pair while keeping a rolling sliding window of at most
         * {@code maxTurns} turn pairs ({@code maxTurns * 2} messages), automatically dropping the
         * oldest turn pair when full so conversations can continue indefinitely without blocking.
         */
        public ConversationSession withNewTurn(String userMsg, String botReply, long timestamp) {
            int maxHistoryMessages = Math.max(2, this.maxTurns * 2);
            List<AiProviderService.ChatMessage> updated = new ArrayList<>(this.history.size() + 2);
            updated.addAll(this.history);
            updated.add(new AiProviderService.ChatMessage("user", userMsg, timestamp));
            updated.add(new AiProviderService.ChatMessage("assistant", botReply, timestamp));
            while (updated.size() > maxHistoryMessages) {
                if (updated.size() - maxHistoryMessages >= 2) {
                    updated.remove(0);
                    updated.remove(0);
                } else {
                    updated.remove(0);
                }
            }
            return new ConversationSession(playerUuid, botName, startTime, timestamp,
                    turnsCompleted + 1, maxTurns, expiryMs, Collections.unmodifiableList(updated));
        }

        public boolean isExpired(long now) {
            return (now - lastInteractionTime) > expiryMs;
        }
    }

    public record ScriptedLine(String botName, String message, int delaySeconds) {}

    record DialogueTurn(String speakerName, String content, long timestamp) {}

    /**
     * Lightweight debounce coalescer combining rapid consecutive player messages within a short window
     * into a single newline-joined prompt before invoking the AI pipeline.
     */
    static final class MessageCoalescer {
        private static final int MAX_COALESCED_MESSAGES = 5;
        private static final long MAX_TOTAL_WAIT_CAP_MS = 5_000L;

        private final ScheduledExecutorService scheduler;
        private final boolean ownsScheduler;
        private final Map<String, PendingBatch> batches = new ConcurrentHashMap<>();
        private boolean isShutdown = false;

        private static final class PendingBatch {
            final UUID playerUuid;
            final String directBotName;
            final List<String> messages = new ArrayList<>();
            final long firstAddedMs;
            Consumer<String> onFlush;
            ScheduledFuture<?> future;
            boolean flushed;

            PendingBatch(UUID playerUuid, String directBotName, long firstAddedMs, Consumer<String> onFlush) {
                this.playerUuid = playerUuid;
                this.directBotName = directBotName;
                this.firstAddedMs = firstAddedMs;
                this.onFlush = onFlush;
            }
        }

        MessageCoalescer() {
            this(Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "FozmineSpoof-AI-Coalescer");
                t.setDaemon(true);
                return t;
            }), true);
        }

        MessageCoalescer(ScheduledExecutorService scheduler, boolean ownsScheduler) {
            this.scheduler = scheduler;
            this.ownsScheduler = ownsScheduler;
        }

        void submit(String key, UUID playerUuid, String directBotName, String message,
                    long coalesceMs, Consumer<String> onFlush) {
            if (message == null || message.isBlank() || onFlush == null) {
                return;
            }
            String trimmed = message.trim();
            if (coalesceMs <= 0L || scheduler == null) {
                onFlush.accept(trimmed);
                return;
            }

            String immediateCombined = null;
            Consumer<String> immediateCallback = null;

            synchronized (this) {
                if (isShutdown) {
                    return;
                }
                long now = System.currentTimeMillis();
                PendingBatch existing = batches.get(key);
                if (existing != null && !existing.flushed) {
                    existing.messages.add(trimmed);
                    existing.onFlush = onFlush;
                    if (existing.future != null) {
                        existing.future.cancel(false);
                        existing.future = null;
                    }
                    long maxWait = Math.min(Math.max(coalesceMs * 2L, coalesceMs), MAX_TOTAL_WAIT_CAP_MS);
                    long remaining = maxWait - (now - existing.firstAddedMs);
                    if (existing.messages.size() >= MAX_COALESCED_MESSAGES || remaining <= 0L) {
                        existing.flushed = true;
                        batches.remove(key);
                        immediateCombined = combineCoalescedMessages(existing.messages);
                        immediateCallback = existing.onFlush;
                    } else {
                        long nextDelay = Math.max(1L, Math.min(coalesceMs, remaining));
                        existing.future = scheduler.schedule(() -> flushBatch(key, existing), nextDelay, TimeUnit.MILLISECONDS);
                    }
                } else {
                    PendingBatch batch = new PendingBatch(playerUuid, directBotName, now, onFlush);
                    batch.messages.add(trimmed);
                    batches.put(key, batch);
                    batch.future = scheduler.schedule(() -> flushBatch(key, batch), coalesceMs, TimeUnit.MILLISECONDS);
                }
            }

            if (immediateCombined != null && !immediateCombined.isBlank() && immediateCallback != null) {
                immediateCallback.accept(immediateCombined);
            }
        }

        private void flushBatch(String key, PendingBatch target) {
            String combined = null;
            Consumer<String> callback = null;
            synchronized (this) {
                if (isShutdown || target.flushed || batches.get(key) != target) {
                    return;
                }
                target.flushed = true;
                batches.remove(key);
                combined = combineCoalescedMessages(target.messages);
                callback = target.onFlush;
            }
            if (combined != null && !combined.isBlank() && callback != null) {
                callback.accept(combined);
            }
        }

        String findPendingDirectBot(UUID playerUuid) {
            if (playerUuid == null) return null;
            synchronized (this) {
                PendingBatch latest = null;
                for (PendingBatch batch : batches.values()) {
                    if (batch == null || batch.flushed || batch.directBotName == null) continue;
                    if (!playerUuid.equals(batch.playerUuid)) continue;
                    if (latest == null || batch.firstAddedMs > latest.firstAddedMs) {
                        latest = batch;
                    }
                }
                return latest != null ? latest.directBotName : null;
            }
        }

        synchronized int pendingCount() {
            return batches.size();
        }

        synchronized void clear() {
            for (PendingBatch batch : batches.values()) {
                batch.flushed = true;
                if (batch.future != null) {
                    batch.future.cancel(false);
                }
            }
            batches.clear();
        }

        void shutdown() {
            synchronized (this) {
                isShutdown = true;
                for (PendingBatch batch : batches.values()) {
                    batch.flushed = true;
                    if (batch.future != null) {
                        batch.future.cancel(false);
                    }
                }
                batches.clear();
            }
            if (ownsScheduler && scheduler != null) {
                scheduler.shutdownNow();
            }
        }
    }

    public AiChatProcessor(FozmineSpoofCore plugin, AiConfig aiConfig, AiPersonalityManager personalityManager) {
        this(plugin, aiConfig, personalityManager,
                new AiProviderService(plugin.getLogger(), plugin.getAiTrafficController()),
                null, null, null, true);
    }

    AiChatProcessor(FozmineSpoofCore plugin, AiConfig aiConfig, AiPersonalityManager personalityManager,
                    AiProviderService providerService, boolean startCleanupTask) {
        this(plugin, aiConfig, personalityManager, providerService, null, null, null, startCleanupTask);
    }

    AiChatProcessor(FozmineSpoofCore plugin, AiConfig aiConfig, AiPersonalityManager personalityManager,
                    AiProviderService providerService, AiTrafficController trafficControllerOverride,
                    ServerContextTracker contextTrackerOverride, ScheduledExecutorService coalesceExecutor,
                    boolean startCleanupTask) {
        this.plugin = plugin;
        this.aiConfig = aiConfig;
        this.personalityManager = personalityManager;
        this.providerService = providerService;
        this.trafficControllerOverride = trafficControllerOverride;
        this.contextTrackerOverride = contextTrackerOverride;
        this.messageCoalescer = (coalesceExecutor != null)
                ? new MessageCoalescer(coalesceExecutor, false)
                : new MessageCoalescer();
        if (this.providerService != null && getTrafficController() != null) {
            this.providerService.setTrafficController(getTrafficController());
        }
        this.cleanupTask = startCleanupTask
                ? Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::cleanExpiredSessionsAndLimits, 1200L, 1200L)
                : null;
    }

    private AiTrafficController getTrafficController() {
        if (trafficControllerOverride != null) return trafficControllerOverride;
        return (plugin != null) ? plugin.getAiTrafficController() : null;
    }

    private ServerContextTracker getContextTracker() {
        if (contextTrackerOverride != null) return contextTrackerOverride;
        return (plugin != null) ? plugin.getServerContextTracker() : null;
    }

    /**
     * Clears transient sessions, coalescing buffers, cooldowns, and in-flight locks safely on {@code /fp reload}.
     */
    public void resetRuntimeState() {
        messageCoalescer.clear();
        inFlightRequests.clear();
        busyAiToAiBots.clear();
        synchronized (recentAiToAiTopicIndices) {
            recentAiToAiTopicIndices.clear();
        }
        synchronized (recentAiToAiSpeakers) {
            recentAiToAiSpeakers.clear();
        }
        activeSessions.clear();
        rateLimits.clear();
        lastRateLimitWarnTime.clear();
        generalChatCooldownUntil.set(0L);
        generalChatInFlightSince.set(0L);
        if (plugin != null && plugin.getLogger() != null) {
            DebugLogger.log(plugin.getLogger(), "AiChatProcessor: runtime state cleared.");
        }
    }

    public void shutdown() {
        if (cleanupTask != null) {
            cleanupTask.cancel();
        }
        messageCoalescer.shutdown();
        if (providerService != null) {
            providerService.shutdown();
        }
        resetRuntimeState();
    }

    /**
     * Finds the most recently active non-help conversation bot (or pending coalesced direct-mention bot)
     * for a player so follow-up messages continue smoothly without repeating the bot's name.
     */
    public String findActiveSessionBotForPlayer(UUID playerUuid) {
        if (playerUuid == null) return null;
        String helpBotLower = (aiConfig != null && aiConfig.isAiHelpEnabled() && aiConfig.getAiHelpBotName() != null)
                ? aiConfig.getAiHelpBotName().toLowerCase(Locale.ROOT)
                : null;

        // Check if the player just directly mentioned a bot within the coalesce window (e.g. "này AirSteve" + "sao bữa k thấy chơi v")
        String pendingDirectBot = messageCoalescer.findPendingDirectBot(playerUuid);
        if (pendingDirectBot != null
                && (helpBotLower == null || !helpBotLower.equalsIgnoreCase(pendingDirectBot))
                && (plugin == null || plugin.getFakePlayerManager() == null
                || plugin.getFakePlayerManager().isBotOnline(pendingDirectBot))) {
            return pendingDirectBot;
        }

        long now = System.currentTimeMillis();
        ConversationSession latest = null;
        for (ConversationSession session : activeSessions.values()) {
            if (session == null || !playerUuid.equals(session.playerUuid())) continue;
            if (session.isExpired(now)) continue;
            if (session.turnsCompleted() <= 0) continue;
            if (helpBotLower != null && helpBotLower.equalsIgnoreCase(session.botName())) continue;
            if (plugin != null && plugin.getFakePlayerManager() != null
                    && !plugin.getFakePlayerManager().isBotOnline(session.botName())) {
                continue;
            }
            if (latest == null || session.lastInteractionTime() > latest.lastInteractionTime()) {
                latest = session;
            }
        }
        return latest != null ? latest.botName() : null;
    }

    // =========================================================================
    // MODE A1: DIRECT PLAYER-TO-AI & AI-HELP CHAT
    // =========================================================================

    public void processPlayerToAiChatAsync(Player sender, Player bot, String rawMessage, boolean isHelpMode, boolean isPrivateMsg) {
        if (sender == null || bot == null || rawMessage == null || rawMessage.isBlank() || !plugin.isEnabled()) {
            return;
        }

        // 1. Operating status checks (thread-safe); AI Help is a 24/7 support desk exempt from active-hours.
        if (!aiConfig.isEnabled()) {
            DebugLogger.log(plugin.getLogger(), "AiChatProcessor: Skipped chat from %s to %s (AI mode disabled).",
                    sender.getName(), bot.getName());
            return;
        }
        if (!isHelpMode && !aiConfig.isInActiveHours()) {
            DebugLogger.log(plugin.getLogger(), "AiChatProcessor: Skipped chat from %s to %s (outside active hours).",
                    sender.getName(), bot.getName());
            return;
        }

        // 2. Clean bot mention BEFORE length & blacklist validation so "@FozmineBot " doesn't eat character budget.
        String cleanedSingle = cleanBotMention(rawMessage, bot.getName(), aiConfig.getAiHelpTagPrefix());
        int effectiveMaxInputLength = resolveEffectiveMaxInputLength(isHelpMode);
        String effectiveRawMessage = rawMessage;
        if (cleanedSingle.length() > effectiveMaxInputLength) {
            if (isHelpMode || isPrivateMsg) {
                DebugLogger.log(plugin.getLogger(),
                        "AiChatProcessor: Truncated %s prompt from %s to %s (%d -> %d chars).",
                        isHelpMode ? "ai-help" : "PM", sender.getName(), bot.getName(),
                        cleanedSingle.length(), effectiveMaxInputLength);
                cleanedSingle = truncateInputGracefully(cleanedSingle, effectiveMaxInputLength);
                effectiveRawMessage = cleanedSingle;
            } else {
                DebugLogger.log(plugin.getLogger(),
                        "AiChatProcessor: Skipped chat from %s to %s (prompt length %d > max-input-length %d).",
                        sender.getName(), bot.getName(), cleanedSingle.length(), effectiveMaxInputLength);
                return;
            }
        }

        // 3. Blacklist verification (honors abort-api-on-violation)
        if (aiConfig.isAbortApiOnViolation() && isInputBlocked(cleanedSingle, sender)) {
            DebugLogger.log(plugin.getLogger(), "AiChatProcessor: Blocked chat from %s to %s (matched input-blacklist).",
                    sender.getName(), bot.getName());
            return;
        }

        // 4. Coalesce rapid consecutive non-help player messages to the same bot into a single API call
        String botName = bot.getName();
        long coalesceMs = aiConfig.getMessageCoalesceMs();
        if (!isHelpMode && coalesceMs > 0L) {
            String coalesceKey = sender.getUniqueId() + (isPrivateMsg ? ":pm:" : ":direct:") + botName.toLowerCase(Locale.ROOT);
            String directBotForFollowup = isPrivateMsg ? null : botName;
            messageCoalescer.submit(coalesceKey, sender.getUniqueId(), directBotForFollowup, effectiveRawMessage, coalesceMs,
                    combinedRaw -> continuePlayerChatAfterCoalesce(sender, botName, combinedRaw, false, isPrivateMsg));
            return;
        }

        continuePlayerChatAfterCoalesce(sender, botName, effectiveRawMessage, isHelpMode, isPrivateMsg);
    }

    int resolveEffectiveMaxInputLength(boolean isHelpMode) {
        int configured = Math.max(1, aiConfig.getMaxInputLength());
        return isHelpMode ? Math.max(configured, AI_HELP_MIN_MAX_INPUT_LENGTH) : configured;
    }

    static String truncateInputGracefully(String text, int maxLength) {
        if (text == null || maxLength <= 0) {
            return "";
        }
        if (text.length() <= maxLength) {
            return text;
        }
        String sliced = text.substring(0, maxLength).trim();
        return sliced.isEmpty() ? text.substring(0, maxLength) : sliced;
    }

    private void continuePlayerChatAfterCoalesce(Player sender, String botName, String combinedRaw,
                                                 boolean isHelpMode, boolean isPrivateMsg) {
        if (!plugin.isEnabled() || !sender.isOnline()) {
            return;
        }
        Player liveBot = resolveLiveBot(botName);
        if (liveBot == null) {
            return;
        }

        String cleanedUserPrompt = cleanBotMention(combinedRaw, liveBot.getName(), aiConfig.getAiHelpTagPrefix());
        int effectiveMax = resolveEffectiveMaxInputLength(isHelpMode);
        int maxCombinedLength = isHelpMode
                ? effectiveMax
                : Math.min(MAX_CHAT_LENGTH, Math.max(effectiveMax, effectiveMax * 2));
        if (cleanedUserPrompt.length() > maxCombinedLength) {
            cleanedUserPrompt = truncateInputGracefully(cleanedUserPrompt, maxCombinedLength);
        }
        if (cleanedUserPrompt.isBlank()) {
            return;
        }

        final String finalPrompt = cleanedUserPrompt;
        // Spatial checks require main-thread access to World/Location; exempt help mode and private messages.
        boolean needsSpatialCheck = !isHelpMode && !isPrivateMsg
                && (aiConfig.isAnswerInSameWorld() || aiConfig.getMaxHearingDistance() > 0);
        if (needsSpatialCheck && !Bukkit.isPrimaryThread()) {
            runOnMainThread(() -> evaluateAndDispatchPlayerChat(sender, liveBot, finalPrompt, isHelpMode, isPrivateMsg, true));
            return;
        }

        evaluateAndDispatchPlayerChat(sender, liveBot, finalPrompt, isHelpMode, isPrivateMsg, needsSpatialCheck);
    }

    private void evaluateAndDispatchPlayerChat(Player sender, Player bot, String cleanedUserPrompt,
                                               boolean isHelpMode, boolean isPrivateMsg, boolean checkSpatial) {
        if (!plugin.isEnabled() || !sender.isOnline() || !isBotActive(bot)) {
            DebugLogger.log(plugin.getLogger(), "AiChatProcessor: Skipped dispatch (plugin/sender/bot inactive for %s -> %s).",
                    sender.getName(), bot.getName());
            return;
        }

        long now = System.currentTimeMillis();
        String botName = bot.getName();
        String botNameLower = botName.toLowerCase(Locale.ROOT);
        UUID senderUuid = sender.getUniqueId();
        String sessionKey = senderUuid + ":" + botNameLower;

        DebugLogger.log(plugin.getLogger(), "AiChatProcessor: Evaluating chat from %s to %s (PM=%b, Help=%b)",
                sender.getName(), botName, isPrivateMsg, isHelpMode);

        // 5. Spatial boundaries (only evaluated on main thread, never for help mode or PMs)
        if (checkSpatial && !passesSpatialCheck(sender, bot)) {
            return;
        }

        // 6. Smooth unlimited session lookup (rolling sliding window; no hard 3-turn lockout wall!)
        ConversationSession existing = activeSessions.get(sessionKey);
        boolean isExistingSession = (existing != null && !existing.isExpired(now));
        ConversationSession session;

        if (isExistingSession) {
            session = existing;
        } else {
            if (isHelpMode) {
                double helpChance = aiConfig.getAiHelpResponseChance();
                if (helpChance <= 0.0 || (helpChance < 1.0 && ThreadLocalRandom.current().nextDouble() > helpChance)) {
                    DebugLogger.log(plugin.getLogger(), "AiChatProcessor: Skipped help query %s -> %s (response-chance=%.2f roll failed).",
                            sender.getName(), botName, helpChance);
                    return;
                }
            } else if (!isPrivateMsg) {
                double directChance = aiConfig.getDirectMentionResponseChance();
                if (directChance <= 0.0 || (directChance < 1.0 && ThreadLocalRandom.current().nextDouble() > directChance)) {
                    DebugLogger.log(plugin.getLogger(), "AiChatProcessor: Skipped direct mention %s -> %s (direct-mention-chance=%.2f roll failed).",
                            sender.getName(), botName, directChance);
                    return;
                }
            }
            session = createFreshSession(senderUuid, botNameLower, now);
        }

        String detectedLang = resolveLanguage(cleanedUserPrompt);
        List<AiProviderService.ChatMessage> history = getCompressedHistory(session);
        AiTrafficController trafficController = getTrafficController();

        // 7. Instant 0-API-cost FAQ cache lookup for single-turn help queries
        String helpCacheKey = (isHelpMode && history.isEmpty())
                ? normalizeHelpCacheKey(cleanedUserPrompt, detectedLang)
                : null;
        if (helpCacheKey != null && trafficController != null) {
            String cachedReply = trafficController.getCachedHelpResponse(helpCacheKey);
            if (cachedReply != null && !cachedReply.isBlank()) {
                DebugLogger.log(plugin.getLogger(), "AiChatProcessor: Served cached AI Help reply for %s (key=%s).",
                        sender.getName(), helpCacheKey);
                activeSessions.put(sessionKey, session.withNewTurn(cleanedUserPrompt, cachedReply, now));
                long fastDelayTicks = Math.min(20L, calculateTypingDelayTicks(cachedReply));
                runLaterOnMainThread(() -> {
                    Player liveBot = resolveLiveBot(botName);
                    if (!sender.isOnline() || liveBot == null) {
                        return;
                    }
                    dispatchBotReply(sender, liveBot, cachedReply, isPrivateMsg, true);
                    if (!isPrivateMsg) {
                        recordBotPublicChat(liveBot.getName(), cachedReply);
                    }
                }, fastDelayTicks);
                return;
            }
        }

        // 8. Acquire in-flight lock AFTER all early-return checks
        if (inFlightRequests.putIfAbsent(sessionKey, now) != null) {
            DebugLogger.log(plugin.getLogger(), "AiChatProcessor: Skipped %s -> %s (request already in-flight).",
                    sender.getName(), botName);
            return;
        }

        boolean dispatched = false;
        try {
            if (!isHelpMode && aiConfig.isCloseOnNewPlayerMention()) {
                String suffix = ":" + botNameLower;
                activeSessions.keySet().removeIf(k -> k.endsWith(suffix) && !k.equals(sessionKey));
            }

            // 9. Multi-language detection & dynamic prompt construction with live ServerContextTracker + compact KB
            String langHint = aiConfig.getLanguageHint(detectedLang);
            String systemPrompt = buildPlayerToAiSystemPrompt(botName, sender.getName(), detectedLang, langHint, isHelpMode);

            final ConversationSession currentSession = session;
            final String finalSystemPrompt = systemPrompt;
            final String finalHelpCacheKey = helpCacheKey;

            Supplier<CompletableFuture<?>> asyncWork = () -> executePlayerChatProviderCall(
                    sender, botName, sessionKey, currentSession, finalSystemPrompt, history,
                    cleanedUserPrompt, isHelpMode, isPrivateMsg, finalHelpCacheKey
            );

            // 10. Submit through AiTrafficController (smooth per-player token bucket + priority queue + global RPM)
            if (trafficController != null) {
                AiTrafficController.Priority priority = isHelpMode
                        ? AiTrafficController.Priority.HELP
                        : AiTrafficController.Priority.PLAYER;
                AiTrafficController.DispatchDecision decision = trafficController.submit(senderUuid, priority, asyncWork);
                switch (decision.result()) {
                    case ACCEPTED, QUEUED -> dispatched = true;
                    case PLAYER_THROTTLED -> {
                        int retrySec = Math.max(1, decision.retryAfterSeconds());
                        DebugLogger.log(plugin.getLogger(), "AiChatProcessor: Throttled %s (retry in %ds).",
                                sender.getName(), retrySec);
                        handleRateLimit(sender, retrySec);
                    }
                    case QUEUE_FULL -> DebugLogger.log(plugin.getLogger(),
                            "AiChatProcessor: Dropped %s -> %s (AI traffic queue full).", sender.getName(), botName);
                    case GLOBAL_BACKOFF -> DebugLogger.log(plugin.getLogger(),
                            "AiChatProcessor: Dropped %s -> %s (upstream global backoff active).", sender.getName(), botName);
                }
            } else {
                long retryAfterSeconds = checkRateLimitAndGetRetrySeconds(senderUuid, now, aiConfig.getRateLimitMaxPerMin());
                if (retryAfterSeconds > 0L) {
                    DebugLogger.log(plugin.getLogger(), "AiChatProcessor: Rate-limited %s (retry in %ds).",
                            sender.getName(), retryAfterSeconds);
                    handleRateLimit(sender, retryAfterSeconds);
                    return;
                }
                asyncWork.get();
                dispatched = true;
            }
        } finally {
            if (!dispatched) {
                inFlightRequests.remove(sessionKey);
            }
        }
    }

    String buildPlayerToAiSystemPrompt(String botName, String senderName, String detectedLang,
                                       String langHint, boolean isHelpMode) {
        String safeBot = (botName != null) ? botName : "";
        String safeSender = (senderName != null) ? senderName : "";
        String safeDetectedLang = (detectedLang != null && !detectedLang.isBlank()) ? detectedLang : "en";
        String safeLangHint = (langHint != null) ? langHint : "";
        String liveContext = formatLiveServerContext();
        if (isHelpMode) {
            String helpTemplate = aiConfig.getAiHelpServerPrompt() != null ? aiConfig.getAiHelpServerPrompt() : "";
            String fullKb = aiConfig.getFormattedServerKnowledgeBase();
            return helpTemplate
                    .replace("{listener}", safeBot)
                    .replace("{sender}", safeSender)
                    .replace("{server.knowledge-base}", fullKb != null ? fullKb : "")
                    .replace("{language_hint}", safeLangHint)
                    .replace("{default_language}", safeDetectedLang)
                    .replace("{server_context}", liveContext);
        }

        var profile = personalityManager.getProfile(safeBot);
        String personality = (profile != null && profile.personality() != null) ? profile.personality() : "";
        String speakingStyle = (profile != null && profile.speakingStyle() != null) ? profile.speakingStyle() : "";
        String situation = (profile != null && profile.currentSituation() != null) ? profile.currentSituation() : "";
        String ruleTemplate = aiConfig.getSystemRule() != null ? aiConfig.getSystemRule() : "";
        boolean hasContextPlaceholder = ruleTemplate.contains("{server_context}");
        boolean hasKbPlaceholder = ruleTemplate.contains("{server.knowledge-base}");
        String kb = getCompactKnowledgeBase();

        String systemPrompt = ruleTemplate
                .replace("{listener}", safeBot)
                .replace("{sender}", safeSender)
                .replace("{personality}", personality)
                .replace("{speaking_style}", speakingStyle)
                .replace("{description}", situation)
                .replace("{language_hint}", safeLangHint)
                .replace("{default_language}", safeDetectedLang)
                .replace("{server_context}", liveContext)
                .replace("{server.knowledge-base}", kb);

        StringBuilder sb = new StringBuilder(systemPrompt);
        if (!hasContextPlaceholder && !liveContext.isBlank()) {
            sb.append("\n\n[LIVE SERVER CONTEXT]\n").append(liveContext);
        }
        if (!hasKbPlaceholder && !kb.isBlank()) {
            sb.append("\n\n[SERVER FACTS (use naturally in casual gamer tone if asked about the server)]\n").append(kb);
        }
        sb.append("\n\n[STYLE ADAPTATION]\n- ").append(NATURAL_STYLE_DIRECTIVE);
        return sb.toString();
    }

    private CompletableFuture<?> executePlayerChatProviderCall(
            Player sender, String botName, String sessionKey, ConversationSession currentSession,
            String systemPrompt, List<AiProviderService.ChatMessage> history, String cleanedUserPrompt,
            boolean isHelpMode, boolean isPrivateMsg, String helpCacheKey) {
        if (!plugin.isEnabled() || !sender.isOnline() || resolveLiveBot(botName) == null) {
            inFlightRequests.remove(sessionKey);
            return CompletableFuture.completedFuture(null);
        }

        try {
            return providerService.fetchAiResponseAsync(aiConfig, systemPrompt, history, cleanedUserPrompt)
                    .thenAccept(response -> {
                        if (response == null || response.isBlank()) {
                            DebugLogger.log(plugin.getLogger(),
                                    "AiChatProcessor: Provider returned empty/null response for %s -> %s (Help=%b, PM=%b).",
                                    sender.getName(), botName, isHelpMode, isPrivateMsg);
                            if (!isHelpMode) {
                                sendTimeoutMessage(sender, botName, isPrivateMsg, false);
                            }
                            return;
                        }

                        String sanitized = sanitizeOutput(response, isHelpMode);
                        if (sanitized == null || sanitized.isBlank()) {
                            DebugLogger.log(plugin.getLogger(),
                                    "AiChatProcessor: Output filtered/dropped for %s -> %s (Help=%b); suppressing reply.",
                                    botName, sender.getName(), isHelpMode);
                            return;
                        }

                        if (helpCacheKey != null) {
                            AiTrafficController tc = getTrafficController();
                            if (tc != null) {
                                tc.cacheHelpResponse(helpCacheKey, sanitized);
                            }
                        }

                        long replyNow = System.currentTimeMillis();
                        ConversationSession updatedSession = currentSession.withNewTurn(cleanedUserPrompt, sanitized, replyNow);
                        activeSessions.put(sessionKey, updatedSession);

                        long delayTicks = calculateTypingDelayTicks(sanitized);

                        runLaterOnMainThread(() -> {
                            Player liveBot = resolveLiveBot(botName);
                            if (!sender.isOnline() || liveBot == null) {
                                DebugLogger.log(plugin.getLogger(),
                                        "AiChatProcessor: Skipped dispatch for %s -> %s (sender or bot went offline during typing delay).",
                                        botName, sender.getName());
                                return;
                            }
                            dispatchBotReply(sender, liveBot, sanitized, isPrivateMsg, isHelpMode);
                            if (!isPrivateMsg) {
                                recordBotPublicChat(liveBot.getName(), sanitized);
                            }
                        }, delayTicks);
                    })
                    .exceptionally(ex -> {
                        DebugLogger.log(plugin.getLogger(), "AiChatProcessor: AI completion failed for %s: %s", botName, ex.getMessage());
                        if (!isHelpMode) {
                            sendTimeoutMessage(sender, botName, isPrivateMsg, false);
                        }
                        return null;
                    })
                    .whenComplete((ignored, error) -> inFlightRequests.remove(sessionKey));
        } catch (Throwable t) {
            inFlightRequests.remove(sessionKey);
            throw t;
        }
    }

    // =========================================================================
    // MODE A2: GENERAL / OPEN PLAYER CHAT REACTIONS (1-CALL STRUCTURED JSON)
    // =========================================================================

    /**
     * Evaluates an unmentioned open public chat message from a real player (e.g. "hôm nay mọi người thế nào",
     * "sao để mua rank", "ai đi mine chung k?") and dispatches 1–k bots reacting naturally via a single
     * structured JSON API call.
     */
    public void processGeneralPlayerChatAsync(Player sender, String message) {
        if (sender == null || message == null || message.isBlank() || !plugin.isEnabled()) {
            return;
        }
        if (!aiConfig.isEnabled() || !aiConfig.isPlayerToAiEnabled()
                || !aiConfig.isGeneralChatEnabled() || !aiConfig.isInActiveHours()) {
            return;
        }

        String trimmed = message.trim();
        if (trimmed.length() > aiConfig.getMaxInputLength()) {
            DebugLogger.log(plugin.getLogger(), "AiChatProcessor: Skipped general chat from %s (length %d > max %d).",
                    sender.getName(), trimmed.length(), aiConfig.getMaxInputLength());
            return;
        }
        if (aiConfig.isAbortApiOnViolation() && isInputBlocked(trimmed, sender)) {
            DebugLogger.log(plugin.getLogger(), "AiChatProcessor: Blocked general chat from %s (matched input-blacklist).",
                    sender.getName());
            return;
        }

        long coalesceMs = aiConfig.getMessageCoalesceMs();
        if (coalesceMs > 0L) {
            String coalesceKey = sender.getUniqueId() + ":general";
            messageCoalescer.submit(coalesceKey, sender.getUniqueId(), null, trimmed, coalesceMs,
                    combined -> prepareGeneralPlayerChat(sender, combined));
        } else {
            prepareGeneralPlayerChat(sender, trimmed);
        }
    }

    private void prepareGeneralPlayerChat(Player sender, String combinedMessage) {
        if (!plugin.isEnabled() || !sender.isOnline() || combinedMessage == null || combinedMessage.isBlank()) {
            return;
        }
        if (!aiConfig.isEnabled() || !aiConfig.isPlayerToAiEnabled()
                || !aiConfig.isGeneralChatEnabled() || !aiConfig.isInActiveHours()) {
            return;
        }

        long now = System.currentTimeMillis();
        if (now < generalChatCooldownUntil.get()) {
            DebugLogger.logFine(plugin.getLogger(), "AiChatProcessor: Skipped general chat from %s (cooldown active).",
                    sender.getName());
            return;
        }

        boolean needsSpatial = aiConfig.isAnswerInSameWorld() || aiConfig.getMaxHearingDistance() > 0;
        if (needsSpatial && !Bukkit.isPrimaryThread()) {
            runOnMainThread(() -> evaluateAndDispatchGeneralChat(sender, combinedMessage, true));
            return;
        }
        evaluateAndDispatchGeneralChat(sender, combinedMessage, needsSpatial);
    }

    private void evaluateAndDispatchGeneralChat(Player sender, String combinedMessage, boolean checkSpatial) {
        if (!plugin.isEnabled() || !sender.isOnline()) {
            return;
        }

        long now = System.currentTimeMillis();
        if (now < generalChatCooldownUntil.get()) {
            return;
        }

        boolean question = isQuestionLike(combinedMessage);
        double chance = question
                ? aiConfig.getGeneralChatQuestionChance()
                : aiConfig.getGeneralChatResponseChance();
        if (chance <= 0.0 || (chance < 1.0 && ThreadLocalRandom.current().nextDouble() > chance)) {
            DebugLogger.log(plugin.getLogger(),
                    "AiChatProcessor: Skipped general chat from %s (question=%b, chance=%.2f roll failed).",
                    sender.getName(), question, chance);
            return;
        }

        List<String> eligibleBots = collectEligibleOnlineBots(checkSpatial ? sender : null);
        if (eligibleBots.isEmpty()) {
            return;
        }

        Collections.shuffle(eligibleBots);
        int respondersTarget = Math.max(1, aiConfig.getGeneralChatRespondersCount());
        List<String> selectedBots = new ArrayList<>(eligibleBots.subList(0, Math.min(respondersTarget, eligibleBots.size())));

        if (!acquireGeneralChatInFlight(now)) {
            DebugLogger.logFine(plugin.getLogger(), "AiChatProcessor: Skipped general chat from %s (another general-chat call in-flight).",
                    sender.getName());
            return;
        }

        boolean dispatched = false;
        try {
            String detectedLang = resolveLanguage(combinedMessage);
            String langHint = aiConfig.getLanguageHint(detectedLang);
            Range staggerRange = aiConfig.getGeneralChatStaggerDelay();
            if (staggerRange == null) {
                staggerRange = new Range(2.0, 5.0);
            }
            int minDelay = Math.max(1, (int) Math.floor(staggerRange.getMin()));
            int maxDelay = Math.max(minDelay, (int) Math.ceil(staggerRange.getMax()));

            String systemPrompt = buildGeneralChatSystemPrompt(sender.getName(), selectedBots, detectedLang, langHint, minDelay, maxDelay);
            String userPrompt = buildGeneralChatUserPrompt(sender.getName(), combinedMessage);

            UUID senderUuid = sender.getUniqueId();
            final int finalMinDelay = minDelay;
            final int finalMaxDelay = maxDelay;

            Supplier<CompletableFuture<?>> asyncWork = () -> {
                if (!plugin.isEnabled() || !sender.isOnline()) {
                    generalChatInFlightSince.set(0L);
                    return CompletableFuture.completedFuture(null);
                }
                try {
                    return providerService.fetchAiResponseAsync(aiConfig, systemPrompt, Collections.emptyList(),
                                    userPrompt, GENERAL_CHAT_MIN_OUTPUT_TOKENS)
                            .thenAccept(raw -> {
                                List<ScriptedLine> lines = parseScriptedDialogue(raw, selectedBots, finalMinDelay, finalMaxDelay);
                                if (lines.isEmpty()) {
                                    DebugLogger.log(plugin.getLogger(),
                                            "AiChatProcessor: General chat returned no valid scripted lines for %s.",
                                            sender.getName());
                                    return;
                                }
                                int maxLines = Math.min(lines.size(), selectedBots.size());
                                scheduleGeneralChatReplies(sender, senderUuid, combinedMessage, lines.subList(0, maxLines));
                            })
                            .exceptionally(ex -> {
                                DebugLogger.log(plugin.getLogger(),
                                        "AiChatProcessor: General chat provider call failed for %s: %s",
                                        sender.getName(), ex.getMessage());
                                return null;
                            })
                            .whenComplete((ignored, error) -> generalChatInFlightSince.set(0L));
                } catch (Throwable t) {
                    generalChatInFlightSince.set(0L);
                    throw t;
                }
            };

            AiTrafficController trafficController = getTrafficController();
            if (trafficController != null) {
                AiTrafficController.DispatchDecision decision = trafficController.submit(
                        senderUuid, AiTrafficController.Priority.PLAYER, asyncWork);
                if (decision.result() == AiTrafficController.SubmitResult.ACCEPTED
                        || decision.result() == AiTrafficController.SubmitResult.QUEUED) {
                    long cooldownMs = Math.max(0L, aiConfig.getGeneralChatCooldownMs());
                    generalChatCooldownUntil.set(now + cooldownMs);
                    dispatched = true;
                } else {
                    DebugLogger.log(plugin.getLogger(),
                            "AiChatProcessor: General chat skipped for %s (traffic result=%s).",
                            sender.getName(), decision.result());
                }
            } else {
                long cooldownMs = Math.max(0L, aiConfig.getGeneralChatCooldownMs());
                generalChatCooldownUntil.set(now + cooldownMs);
                asyncWork.get();
                dispatched = true;
            }
        } finally {
            if (!dispatched) {
                generalChatInFlightSince.set(0L);
            }
        }
    }

    private void scheduleGeneralChatReplies(Player sender, UUID senderUuid, String userMessage, List<ScriptedLine> lines) {
        long cumulativeTicks = 0L;
        for (int i = 0; i < lines.size(); i++) {
            ScriptedLine line = lines.get(i);
            long lineDelayTicks = (i == 0)
                    ? Math.max(20L, calculateTypingDelayTicks(line.message()))
                    : Math.max(20L, line.delaySeconds() * 20L);
            cumulativeTicks += lineDelayTicks;
            final long scheduledTicks = cumulativeTicks;

            runLaterOnMainThread(() -> {
                if (!plugin.isEnabled() || !aiConfig.isEnabled() || !aiConfig.isPlayerToAiEnabled()) {
                    return;
                }
                Player liveBot = resolveLiveBot(line.botName());
                if (liveBot == null) {
                    return;
                }
                String safeMsg = sanitizeScriptedMessage(line.message());
                if (safeMsg == null || safeMsg.isBlank()) {
                    return;
                }

                broadcastBotMessage(liveBot, safeMsg);
                recordBotPublicChat(liveBot.getName(), safeMsg);

                // Seed/update player's active session with the responder so natural follow-ups work immediately.
                if (sender.isOnline()) {
                    long replyNow = System.currentTimeMillis();
                    String botLower = liveBot.getName().toLowerCase(Locale.ROOT);
                    String sessionKey = senderUuid + ":" + botLower;
                    ConversationSession base = activeSessions.get(sessionKey);
                    if (base == null || base.isExpired(replyNow)) {
                        base = createFreshSession(senderUuid, botLower, replyNow);
                    }
                    activeSessions.put(sessionKey, base.withNewTurn(userMessage, safeMsg, replyNow));
                }
                DebugLogger.log(plugin.getLogger(), "AiChatProcessor: General chat reply from %s to %s: '%s'",
                        liveBot.getName(), sender.getName(), safeMsg);
            }, scheduledTicks);
        }
    }

    String buildGeneralChatSystemPrompt(String senderName, List<String> selectedBots,
                                        String detectedLang, String langHint,
                                        int minDelaySec, int maxDelaySec) {
        StringBuilder sb = new StringBuilder();
        sb.append("[ROLE] You are directing ").append(selectedBots.size())
                .append(" real human Minecraft players reacting casually in public server chat to ")
                .append(senderName).append(".\n");

        sb.append("[RESPONDERS]\n");
        for (String botName : selectedBots) {
            var profile = personalityManager.getProfile(botName);
            sb.append("- ").append(botName)
                    .append(" | vibe: ").append(profile.personality())
                    .append(" | style: ").append(profile.speakingStyle())
                    .append(" | doing: ").append(profile.currentSituation())
                    .append('\n');
        }

        String liveContext = formatLiveServerContext();
        if (!liveContext.isBlank()) {
            sb.append("\n[BACKGROUND CHAT CONTEXT — DO NOT answer old topics]\n").append(liveContext).append('\n');
        }

        String kb = getCompactKnowledgeBase();
        if (!kb.isBlank()) {
            sb.append("\n[SERVER FACTS (use naturally in casual gamer slang if player asks about the server)]\n")
                    .append(kb).append('\n');
        }

        sb.append("\n[LANGUAGE MANDATE]\n")
                .append("- Reply ONLY to [CURRENT PLAYER MESSAGE TO REPLY TO NOW] in that exact message's language (detected: ")
                .append(detectedLang).append(").\n")
                .append("- Style hint: ").append(langHint).append('\n')
                .append("- ").append(NATURAL_STYLE_DIRECTIVE).append('\n')
                .append("\n[RULES]\n")
                .append("- Focus strictly on [CURRENT PLAYER MESSAGE TO REPLY TO NOW] from ").append(senderName)
                .append(" — do NOT reply to older messages or unrelated topics from [BACKGROUND CHAT CONTEXT — DO NOT answer old topics].\n")
                .append("- 1 to ").append(selectedBots.size())
                .append(" short authentic Minecraft chat lines (3-15 words each). Never admit being AI/bots.\n")
                .append("- Use ONLY exact responder names listed above. Never start messages with '/' or color codes.\n")
                .append("- Output ONLY a raw JSON array with NO explanation: ")
                .append("[{\"bot\":\"<name>\",\"message\":\"<reply>\",\"delay\":<int ")
                .append(minDelaySec).append("-").append(maxDelaySec).append(">}]");
        return sb.toString();
    }

    static String buildGeneralChatUserPrompt(String senderName, String combinedMessage) {
        return "[CURRENT PLAYER MESSAGE TO REPLY TO NOW]\n"
                + senderName + ": " + combinedMessage
                + "\n\nReply ONLY to [CURRENT PLAYER MESSAGE TO REPLY TO NOW] in that exact message's language.";
    }

    private boolean acquireGeneralChatInFlight(long now) {
        while (true) {
            long current = generalChatInFlightSince.get();
            if (current != 0L && (now - current) <= IN_FLIGHT_STALE_MS) {
                return false;
            }
            if (generalChatInFlightSince.compareAndSet(current, now)) {
                return true;
            }
        }
    }

    // =========================================================================
    // MODE B: CONTEXT-AWARE MULTI-PAIR / GROUP AI-TO-AI CONVERSATION DIRECTOR
    // =========================================================================

    /**
     * Triggers one or more concurrent ambient AI-to-AI group conversations using live server context
     * and 1 structured JSON API call per group, routed through {@link AiTrafficController} at
     * {@link AiTrafficController.Priority#AMBIENT}.
     */
    public void triggerAiToAiConversations() {
        if (!plugin.isEnabled() || aiConfig == null || !aiConfig.isEnabled()
                || !aiConfig.isAiToAiEnabled() || !aiConfig.isInActiveHours()) {
            DebugLogger.log(plugin.getLogger(), "AiToAi: Skipped trigger (disabled or outside active hours).");
            return;
        }

        List<String> eligible = collectEligibleOnlineBots(null);
        if (eligible.size() < 2) {
            DebugLogger.log(plugin.getLogger(), "AiToAi: Skipped trigger (only %d available non-busy bots).", eligible.size());
            return;
        }

        List<String> orderedEligible = orderBotsByAiToAiRotation(eligible);
        int groupCount = Math.max(1, aiConfig.getAiToAiConcurrentGroups());
        List<List<String>> groups = new ArrayList<>(groupCount);
        int cursor = 0;

        for (int g = 0; g < groupCount; g++) {
            int remaining = orderedEligible.size() - cursor;
            if (remaining < 2) {
                break;
            }
            int targetParticipants = Math.max(2, aiConfig.getAiToAiParticipantsPerGroup());
            int count = Math.min(targetParticipants, remaining);
            // Prevent stranding 1 leftover bot when another concurrent group is desired
            if (g + 1 < groupCount && remaining - count == 1 && count > 2) {
                count = remaining - 2;
            }
            List<String> group = new ArrayList<>(orderedEligible.subList(cursor, cursor + count));
            cursor += count;
            if (acquireAiToAiGroup(group)) {
                groups.add(group);
            }
        }

        for (int i = 0; i < groups.size(); i++) {
            dispatchAiToAiGroup(groups.get(i), i);
        }
    }

    /**
     * Backwards-compatible entrypoint initiating an autonomous conversation between two specific bots.
     * Delegates to the upgraded 1-call context-aware JSON dialogue engine.
     */
    public void processAiToAiInitiationAsync(Player botA, Player botB) {
        if (!plugin.isEnabled() || !isBotActive(botA) || !isBotActive(botB)) {
            return;
        }
        if (!aiConfig.isEnabled() || !aiConfig.isInActiveHours() || !aiConfig.isAiToAiEnabled()) {
            DebugLogger.log(plugin.getLogger(), "AiToAi: Skipped initiation (disabled or outside active hours).");
            return;
        }
        if (aiConfig.isAnswerInSameWorld() && !botA.getWorld().equals(botB.getWorld())) {
            DebugLogger.log(plugin.getLogger(), "AiToAi: Skipped initiation (%s and %s in different worlds).",
                    botA.getName(), botB.getName());
            return;
        }

        String botAName = botA.getName();
        String botBName = botB.getName();
        if (botAName.equalsIgnoreCase(botBName)) {
            return;
        }

        List<String> pair = List.of(botAName, botBName);
        if (!acquireAiToAiGroup(pair)) {
            DebugLogger.log(plugin.getLogger(), "AiToAi: Skipped initiation (%s or %s already in an AI-to-AI dialogue).",
                    botAName, botBName);
            return;
        }

        dispatchAiToAiGroup(pair, 0);
    }

    private void dispatchAiToAiGroup(List<String> groupBots, int groupIndex) {
        List<String> groupLower = new ArrayList<>(groupBots.size());
        for (String name : groupBots) {
            groupLower.add(name.toLowerCase(Locale.ROOT));
        }

        boolean dispatched = false;
        try {
            int lineCount = Math.max(2, aiConfig.getAiToAiMessagesPerGroup());
            Range delayRange = aiConfig.getAiToAiLineDelaySeconds();
            if (delayRange == null) {
                delayRange = new Range(3.0, 8.0);
            }
            int minDelay = Math.max(1, (int) Math.floor(delayRange.getMin()));
            int maxDelay = Math.max(minDelay, (int) Math.ceil(delayRange.getMax()));

            ServerContextTracker tracker = getContextTracker();
            ServerContextTracker.ServerContextSnapshot snapshot = (tracker != null) ? tracker.getSnapshot() : null;
            String targetLang = resolveAmbientLanguage(snapshot);
            String langHint = aiConfig.getLanguageHint(targetLang);
            String contextBlock = (aiConfig.isAiToAiContextAware() && tracker != null && snapshot != null)
                    ? tracker.formatForPrompt(snapshot)
                    : "";

            String topic = selectNextAiToAiTopic();
            String systemPrompt = buildAiToAiDirectorPrompt(
                    groupBots, lineCount, targetLang, langHint, contextBlock, topic, minDelay, maxDelay);
            String userPrompt = "Start a fresh " + lineCount + "-line Minecraft multiplayer chat about ("
                    + topic + ") between: " + String.join(", ", groupBots);

            final int finalMinDelay = minDelay;
            final int finalMaxDelay = maxDelay;
            final int finalMaxLines = Math.max(lineCount + 2, 6);

            Supplier<CompletableFuture<?>> asyncWork = () -> {
                if (!plugin.isEnabled() || !aiConfig.isEnabled() || !aiConfig.isAiToAiEnabled() || !aiConfig.isInActiveHours()) {
                    releaseAiToAiGroup(groupLower);
                    return CompletableFuture.completedFuture(null);
                }
                try {
                    return providerService.fetchAiResponseAsync(aiConfig, systemPrompt, Collections.emptyList(),
                                    userPrompt, AI_TO_AI_MIN_OUTPUT_TOKENS)
                            .thenAccept(raw -> {
                                List<ScriptedLine> lines = parseScriptedDialogue(raw, groupBots, finalMinDelay, finalMaxDelay);
                                if (lines.isEmpty()) {
                                    DebugLogger.log(plugin.getLogger(),
                                            "AiToAi: Provider returned no valid dialogue lines for group %s.", groupBots);
                                    releaseAiToAiGroup(groupLower);
                                    return;
                                }
                                List<ScriptedLine> bounded = lines.size() > finalMaxLines
                                        ? lines.subList(0, finalMaxLines)
                                        : lines;
                                scheduleAiToAiPlayback(bounded, groupLower, groupIndex);
                            })
                            .exceptionally(ex -> {
                                DebugLogger.log(plugin.getLogger(),
                                        "AiToAi: Group %s generation failed: %s", groupBots, ex.getMessage());
                                releaseAiToAiGroup(groupLower);
                                return null;
                            });
                } catch (Throwable t) {
                    releaseAiToAiGroup(groupLower);
                    throw t;
                }
            };

            AiTrafficController trafficController = getTrafficController();
            if (trafficController != null) {
                AiTrafficController.DispatchDecision decision = trafficController.submit(
                        null, AiTrafficController.Priority.AMBIENT, asyncWork);
                if (decision.result() == AiTrafficController.SubmitResult.ACCEPTED
                        || decision.result() == AiTrafficController.SubmitResult.QUEUED) {
                    dispatched = true;
                    recordAiToAiSpeakers(groupBots);
                    DebugLogger.log(plugin.getLogger(),
                            "AiToAi: Scheduled group %s (%d lines, lang=%s, status=%s).",
                            groupBots, lineCount, targetLang, decision.result());
                } else {
                    DebugLogger.log(plugin.getLogger(),
                            "AiToAi: Skipped group %s (traffic result=%s).", groupBots, decision.result());
                }
            } else {
                recordAiToAiSpeakers(groupBots);
                asyncWork.get();
                dispatched = true;
            }
        } finally {
            if (!dispatched) {
                releaseAiToAiGroup(groupLower);
            }
        }
    }

    private void scheduleAiToAiPlayback(List<ScriptedLine> lines, List<String> groupLower, int groupIndex) {
        if (lines.isEmpty()) {
            releaseAiToAiGroup(groupLower);
            return;
        }

        AtomicInteger remainingLines = new AtomicInteger(lines.size());
        long cumulativeTicks = Math.max(0L, groupIndex * 40L);

        for (int i = 0; i < lines.size(); i++) {
            ScriptedLine line = lines.get(i);
            long stepTicks = Math.max(20L, line.delaySeconds() * 20L);
            cumulativeTicks += (i == 0) ? Math.min(stepTicks, 60L) : stepTicks;
            final long scheduledTicks = cumulativeTicks;

            boolean scheduled = runLaterOnMainThread(() -> {
                try {
                    if (!plugin.isEnabled() || !aiConfig.isEnabled() || !aiConfig.isAiToAiEnabled()) {
                        return;
                    }
                    Player liveBot = resolveLiveBot(line.botName());
                    if (liveBot == null) {
                        return;
                    }
                    String safeMsg = sanitizeScriptedMessage(line.message());
                    if (safeMsg == null || safeMsg.isBlank()) {
                        return;
                    }
                    broadcastBotMessage(liveBot, safeMsg);
                    recordBotPublicChat(liveBot.getName(), safeMsg);
                    DebugLogger.log(plugin.getLogger(), "AiToAi: %s said '%s'", liveBot.getName(), safeMsg);
                } finally {
                    if (remainingLines.decrementAndGet() <= 0) {
                        releaseAiToAiGroup(groupLower);
                    }
                }
            }, scheduledTicks);

            if (!scheduled) {
                if (remainingLines.decrementAndGet() <= 0) {
                    releaseAiToAiGroup(groupLower);
                }
            }
        }
    }

    String selectNextAiToAiTopic() {
        synchronized (recentAiToAiTopicIndices) {
            List<Integer> candidates = new ArrayList<>(AI_TO_AI_TOPICS.size());
            for (int i = 0; i < AI_TO_AI_TOPICS.size(); i++) {
                if (!recentAiToAiTopicIndices.contains(i)) {
                    candidates.add(i);
                }
            }
            int chosen = candidates.isEmpty()
                    ? ThreadLocalRandom.current().nextInt(AI_TO_AI_TOPICS.size())
                    : candidates.get(ThreadLocalRandom.current().nextInt(candidates.size()));
            while (recentAiToAiTopicIndices.size() >= RECENT_AI_TO_AI_TOPICS_MEMORY) {
                recentAiToAiTopicIndices.pollFirst();
            }
            recentAiToAiTopicIndices.addLast(chosen);
            return AI_TO_AI_TOPICS.get(chosen);
        }
    }

    List<String> orderBotsByAiToAiRotation(List<String> eligible) {
        if (eligible == null || eligible.size() <= 1) {
            return eligible != null ? new ArrayList<>(eligible) : Collections.emptyList();
        }
        Map<String, Integer> recentRank = new HashMap<>();
        synchronized (recentAiToAiSpeakers) {
            int rank = 0;
            for (String lower : recentAiToAiSpeakers) {
                recentRank.put(lower, rank++);
            }
        }
        List<String> fresh = new ArrayList<>();
        List<String> recentlyUsed = new ArrayList<>();
        for (String bot : eligible) {
            if (recentRank.containsKey(bot.toLowerCase(Locale.ROOT))) {
                recentlyUsed.add(bot);
            } else {
                fresh.add(bot);
            }
        }
        Collections.shuffle(fresh);
        recentlyUsed.sort(Comparator.comparingInt(b -> recentRank.getOrDefault(b.toLowerCase(Locale.ROOT), Integer.MAX_VALUE)));

        List<String> ordered = new ArrayList<>(eligible.size());
        ordered.addAll(fresh);
        ordered.addAll(recentlyUsed);
        return ordered;
    }

    void recordAiToAiSpeakers(Collection<String> botNames) {
        if (botNames == null || botNames.isEmpty()) {
            return;
        }
        synchronized (recentAiToAiSpeakers) {
            for (String name : botNames) {
                if (name == null || name.isBlank()) continue;
                String lower = name.toLowerCase(Locale.ROOT);
                recentAiToAiSpeakers.remove(lower);
                recentAiToAiSpeakers.addLast(lower);
            }
            while (recentAiToAiSpeakers.size() > MAX_RECENT_AI_TO_AI_SPEAKERS) {
                recentAiToAiSpeakers.pollFirst();
            }
        }
    }

    String buildAiToAiDirectorPrompt(List<String> participants, int lineCount,
                                     String targetLang, String langHint, String contextBlock,
                                     String topic, int minDelaySec, int maxDelaySec) {
        StringBuilder sb = new StringBuilder();
        sb.append("[ROLE] You are directing an organic, casual Minecraft multiplayer chat between ")
                .append(participants.size()).append(" real human players.\n");

        sb.append("[PARTICIPANTS]\n");
        for (String botName : participants) {
            var profile = personalityManager.getProfile(botName);
            sb.append("- ").append(botName)
                    .append(" | vibe: ").append(profile.personality())
                    .append(" | style: ").append(profile.speakingStyle())
                    .append(" | doing: ").append(profile.currentSituation())
                    .append('\n');
        }

        if (topic != null && !topic.isBlank()) {
            sb.append("\n[SUGGESTED FRESH TOPIC]\n- ").append(topic).append('\n');
        }

        if (contextBlock != null && !contextBlock.isBlank()) {
            sb.append("\n[AMBIENT SERVER CONTEXT — world/time/events only; do NOT recycle old bot chat topics]\n")
                    .append(contextBlock).append('\n');
        }

        sb.append("\n[LANGUAGE DIRECTIVE]\n")
                .append("- Language: ").append(targetLang).append('\n')
                .append("- Slang hint: ").append(langHint).append('\n')
                .append("- ").append(NATURAL_STYLE_DIRECTIVE).append('\n')
                .append("\n[TASK & RULES]\n")
                .append("- Write exactly ").append(lineCount)
                .append(" short, natural back-and-forth public chat lines among ONLY the participants listed above.\n")
                .append("- Start a FRESH conversation about this topic — do NOT repeat recent chat topics (like villager trading) unless directly reacting to a real player or brand-new advancement/death event!\n")
                .append("- Each line should be 3-15 words, casual gamer typing, alternating speakers naturally.\n")
                .append("- Never admit being AI/bots. Never start lines with '/' or Minecraft color codes.\n")
                .append("- Output ONLY a raw JSON array with NO markdown or extra text: ")
                .append("[{\"bot\":\"<exact name>\",\"message\":\"<chat line>\",\"delay\":<int ")
                .append(minDelaySec).append("-").append(maxDelaySec).append(">}]");
        return sb.toString();
    }

    String resolveAmbientLanguage(ServerContextTracker.ServerContextSnapshot snapshot) {
        if ("auto".equalsIgnoreCase(aiConfig.getLangMode())
                && snapshot != null
                && snapshot.inferredLanguage() != null
                && !snapshot.inferredLanguage().isBlank()) {
            return snapshot.inferredLanguage().trim().toLowerCase(Locale.ROOT);
        }
        return aiConfig.getDefaultLanguage();
    }

    private List<String> collectEligibleOnlineBots(Player spatialAnchor) {
        FakePlayerManager fpm = (plugin != null) ? plugin.getFakePlayerManager() : null;
        if (fpm == null) {
            return Collections.emptyList();
        }
        Collection<FakePlayerData> onlineBotsData = fpm.getOnlineBotsData();
        if (onlineBotsData == null || onlineBotsData.isEmpty()) {
            return Collections.emptyList();
        }

        long now = System.currentTimeMillis();
        busyAiToAiBots.entrySet().removeIf(e -> (now - e.getValue()) > AI_TO_AI_BUSY_STALE_MS);

        String helpBotName = (aiConfig.isAiHelpEnabled() && aiConfig.getAiHelpBotName() != null)
                ? aiConfig.getAiHelpBotName().trim() : "";

        List<String> eligible = new ArrayList<>();
        for (FakePlayerData data : onlineBotsData) {
            if (data == null || data.getName() == null || data.getName().isBlank()) continue;
            String name = data.getName();
            if (!helpBotName.isEmpty() && name.equalsIgnoreCase(helpBotName)) continue;
            if (busyAiToAiBots.containsKey(name.toLowerCase(Locale.ROOT))) continue;

            Player liveBot = resolveLiveBot(name);
            if (liveBot == null) continue;
            if (spatialAnchor != null && !passesSpatialCheck(spatialAnchor, liveBot)) continue;

            eligible.add(liveBot.getName());
        }
        return eligible;
    }

    private boolean passesSpatialCheck(Player sender, Player bot) {
        if (aiConfig.isAnswerInSameWorld() && !sender.getWorld().equals(bot.getWorld())) {
            DebugLogger.log(plugin.getLogger(), "AiChatProcessor: Skipped %s -> %s (different worlds: %s vs %s).",
                    sender.getName(), bot.getName(), sender.getWorld().getName(), bot.getWorld().getName());
            return false;
        }
        int maxDistance = aiConfig.getMaxHearingDistance();
        if (maxDistance > 0) {
            if (!sender.getWorld().equals(bot.getWorld())) {
                DebugLogger.log(plugin.getLogger(), "AiChatProcessor: Skipped %s -> %s (different worlds for hearing distance).",
                        sender.getName(), bot.getName());
                return false;
            }
            Location senderLoc = sender.getLocation();
            Location botLoc = bot.getLocation();
            if (senderLoc.distanceSquared(botLoc) > ((long) maxDistance * maxDistance)) {
                DebugLogger.log(plugin.getLogger(), "AiChatProcessor: Skipped %s -> %s (exceeded max-hearing-distance=%d).",
                        sender.getName(), bot.getName(), maxDistance);
                return false;
            }
        }
        return true;
    }

    private boolean acquireAiToAiGroup(List<String> botNames) {
        long now = System.currentTimeMillis();
        List<String> acquired = new ArrayList<>(botNames.size());
        for (String name : botNames) {
            String lower = name.toLowerCase(Locale.ROOT);
            if (busyAiToAiBots.putIfAbsent(lower, now) != null) {
                for (String prev : acquired) {
                    busyAiToAiBots.remove(prev);
                }
                return false;
            }
            acquired.add(lower);
        }
        return true;
    }

    private void releaseAiToAiGroup(List<String> botLowerNames) {
        if (botLowerNames == null) return;
        for (String lower : botLowerNames) {
            busyAiToAiBots.remove(lower);
        }
    }

    // =========================================================================
    // STRUCTURED SCRIPTED DIALOGUE PARSER & QUESTION CLASSIFIER
    // =========================================================================

    /**
     * Parses structured multi-bot dialogue output from an LLM with high resilience:
     * <ol>
     *   <li>Extracts JSON array (even inside markdown fences, prose wrappers, or wrapper objects).</li>
     *   <li>Recovers complete JSON objects if an array was truncated mid-stream.</li>
     *   <li>Falls back to {@code BotName: message} plain-text lines.</li>
     *   <li>Matches bot names case-insensitively to canonical allowed names, drops unknown bots,
     *       and clamps all delays into {@code [minDelaySec, maxDelaySec]}.</li>
     * </ol>
     */
    static List<ScriptedLine> parseScriptedDialogue(String raw, List<String> allowedBots, int minDelaySec, int maxDelaySec) {
        if (raw == null || raw.isBlank() || allowedBots == null || allowedBots.isEmpty()) {
            return Collections.emptyList();
        }

        int minDelay = Math.max(0, Math.min(minDelaySec, maxDelaySec));
        int maxDelay = Math.max(minDelay, Math.max(minDelaySec, maxDelaySec));

        Map<String, String> canonicalBots = new LinkedHashMap<>();
        for (String bot : allowedBots) {
            if (bot != null && !bot.isBlank()) {
                String trimmed = bot.trim();
                canonicalBots.put(trimmed.toLowerCase(Locale.ROOT), trimmed);
            }
        }
        if (canonicalBots.isEmpty()) {
            return Collections.emptyList();
        }

        String candidate = stripMarkdownFence(raw).trim();

        // 1. Try JSON array / wrapper object parse
        List<ScriptedLine> parsedJson = tryParseJsonDialogue(candidate, canonicalBots, minDelay, maxDelay);
        if (!parsedJson.isEmpty()) {
            return Collections.unmodifiableList(parsedJson);
        }

        // 2. Try recovering individual complete {...} JSON objects (handles truncated arrays)
        List<ScriptedLine> recoveredObjects = tryRecoverJsonObjects(candidate, canonicalBots, minDelay, maxDelay);
        if (!recoveredObjects.isEmpty()) {
            return Collections.unmodifiableList(recoveredObjects);
        }

        // 3. Fallback to "BotName: message" lines
        List<ScriptedLine> parsedLines = parseColonSeparatedLines(candidate, canonicalBots, minDelay, maxDelay);
        return Collections.unmodifiableList(parsedLines);
    }

    private static String stripMarkdownFence(String raw) {
        Matcher matcher = MARKDOWN_FENCE_PATTERN.matcher(raw);
        if (matcher.find()) {
            return matcher.group(1);
        }
        return raw;
    }

    private static List<ScriptedLine> tryParseJsonDialogue(String text, Map<String, String> canonicalBots,
                                                           int minDelay, int maxDelay) {
        JsonArray array = extractJsonArray(text);
        if (array == null || array.isEmpty()) {
            return Collections.emptyList();
        }

        List<ScriptedLine> lines = new ArrayList<>(array.size());
        for (JsonElement element : array) {
            ScriptedLine line = parseJsonDialogueObject(element, canonicalBots, minDelay, maxDelay);
            if (line != null) {
                lines.add(line);
            }
        }
        return lines;
    }

    private static JsonArray extractJsonArray(String text) {
        // Direct parse first (handles raw array or wrapper object like {"dialogue":[...]})
        try {
            JsonElement root = JsonParser.parseString(text);
            if (root.isJsonArray()) {
                return root.getAsJsonArray();
            }
            if (root.isJsonObject()) {
                JsonObject obj = root.getAsJsonObject();
                for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                    if (entry.getValue() != null && entry.getValue().isJsonArray()) {
                        return entry.getValue().getAsJsonArray();
                    }
                }
            }
        } catch (Exception ignored) {
            // Fall through to bracket slicing
        }

        int firstBracket = text.indexOf('[');
        int lastBracket = text.lastIndexOf(']');
        if (firstBracket >= 0 && lastBracket > firstBracket) {
            String slice = text.substring(firstBracket, lastBracket + 1);
            try {
                JsonElement sliced = JsonParser.parseString(slice);
                if (sliced.isJsonArray()) {
                    return sliced.getAsJsonArray();
                }
            } catch (Exception ignored) {
                // Fall through to object recovery
            }
        }
        return null;
    }

    private static List<ScriptedLine> tryRecoverJsonObjects(String text, Map<String, String> canonicalBots,
                                                            int minDelay, int maxDelay) {
        List<ScriptedLine> lines = new ArrayList<>();
        boolean inString = false;
        boolean escaped = false;
        int depth = 0;
        int objStart = -1;

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (c == '\\' && inString) {
                escaped = true;
                continue;
            }
            if (c == '"') {
                inString = !inString;
                continue;
            }
            if (inString) {
                continue;
            }
            if (c == '{') {
                if (depth == 0) {
                    objStart = i;
                }
                depth++;
            } else if (c == '}') {
                if (depth > 0) {
                    depth--;
                    if (depth == 0 && objStart >= 0) {
                        String objSlice = text.substring(objStart, i + 1);
                        try {
                            JsonElement el = JsonParser.parseString(objSlice);
                            ScriptedLine line = parseJsonDialogueObject(el, canonicalBots, minDelay, maxDelay);
                            if (line != null) {
                                lines.add(line);
                            }
                        } catch (Exception ignored) {
                            // Skip malformed chunk
                        }
                        objStart = -1;
                    }
                }
            }
        }
        return lines;
    }

    private static ScriptedLine parseJsonDialogueObject(JsonElement element, Map<String, String> canonicalBots,
                                                        int minDelay, int maxDelay) {
        if (element == null || !element.isJsonObject()) {
            return null;
        }
        JsonObject obj = element.getAsJsonObject();

        String rawBot = getFirstString(obj, "bot", "speaker", "name", "player");
        String canonicalBot = matchCanonicalBot(rawBot, canonicalBots);
        if (canonicalBot == null) {
            return null;
        }

        String rawMessage = getFirstString(obj, "message", "text", "content", "msg");
        if (rawMessage == null || rawMessage.isBlank()) {
            return null;
        }
        String cleanMsg = rawMessage.trim();

        int delay = extractClampedDelay(obj, minDelay, maxDelay);
        return new ScriptedLine(canonicalBot, cleanMsg, delay);
    }

    private static List<ScriptedLine> parseColonSeparatedLines(String text, Map<String, String> canonicalBots,
                                                               int minDelay, int maxDelay) {
        List<ScriptedLine> lines = new ArrayList<>();
        String[] rawLines = text.split("\\r?\\n");
        for (String rawLine : rawLines) {
            if (rawLine == null || rawLine.isBlank()) continue;
            String cleaned = LEADING_LIST_MARKER_PATTERN.matcher(rawLine.trim()).replaceFirst("");
            int colonIdx = cleaned.indexOf(':');
            if (colonIdx <= 0 || colonIdx >= cleaned.length() - 1) continue;

            String rawSpeaker = cleaned.substring(0, colonIdx);
            String canonicalBot = matchCanonicalBot(rawSpeaker, canonicalBots);
            if (canonicalBot == null) continue;

            String msg = stripWrappingQuotes(cleaned.substring(colonIdx + 1).trim());
            if (msg.isBlank()) continue;

            lines.add(new ScriptedLine(canonicalBot, msg, minDelay));
        }
        return lines;
    }

    private static String matchCanonicalBot(String rawSpeaker, Map<String, String> canonicalBots) {
        if (rawSpeaker == null || rawSpeaker.isBlank()) {
            return null;
        }
        String normalized = rawSpeaker.trim()
                .replaceAll("^[\\s*`\"'\\[\\(<@]+", "")
                .replaceAll("[\\s*`\"'\\]\\)>]+$", "")
                .trim();
        if (normalized.isEmpty()) {
            return null;
        }
        return canonicalBots.get(normalized.toLowerCase(Locale.ROOT));
    }

    private static String stripWrappingQuotes(String text) {
        if (text.length() >= 2) {
            char first = text.charAt(0);
            char last = text.charAt(text.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return text.substring(1, text.length() - 1).trim();
            }
        }
        return text;
    }

    private static String getFirstString(JsonObject obj, String... keys) {
        for (String key : keys) {
            JsonElement el = obj.get(key);
            if (el != null && !el.isJsonNull() && el.isJsonPrimitive()) {
                String val = el.getAsString();
                if (val != null && !val.isBlank()) {
                    return val;
                }
            }
        }
        return null;
    }

    private static int extractClampedDelay(JsonObject obj, int minDelay, int maxDelay) {
        for (String key : new String[]{"delay", "delay_seconds", "delaySeconds"}) {
            JsonElement el = obj.get(key);
            if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) continue;
            try {
                int parsed;
                if (el.getAsJsonPrimitive().isNumber()) {
                    parsed = (int) Math.round(el.getAsDouble());
                } else {
                    String s = el.getAsString().trim().replaceAll("(?i)s$", "").trim();
                    parsed = (int) Math.round(Double.parseDouble(s));
                }
                return Math.max(minDelay, Math.min(maxDelay, parsed));
            } catch (Exception ignored) {
                // Try next key or fallback
            }
        }
        return minDelay;
    }

    /**
     * Detects whether a public player message looks like a question or open inquiry
     * in Vietnamese or English so general chat responds with higher probability.
     */
    static boolean isQuestionLike(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        String trimmed = message.trim();
        if (trimmed.indexOf('?') >= 0) {
            return true;
        }

        String lower = trimmed.toLowerCase(Locale.ROOT);
        String[] accentedTokens = lower.replaceAll("[^\\p{L}\\p{N}\\s]", " ").trim().split("\\s+");
        for (String token : accentedTokens) {
            if (QUESTION_SINGLE_TOKENS_ACCENTED.contains(token)) {
                return true;
            }
        }

        String cleanedUnaccented = StringUtils.cleanMessage(trimmed);
        if (cleanedUnaccented.isEmpty()) {
            return false;
        }

        String padded = " " + cleanedUnaccented + " ";
        for (String phrase : QUESTION_PHRASES_UNACCENTED) {
            if (padded.contains(" " + phrase + " ")) {
                return true;
            }
        }

        String[] tokens = cleanedUnaccented.split("\\s+");
        if (tokens.length >= 2 && ENGLISH_LEADING_QUESTION_WORDS.contains(tokens[0])) {
            return true;
        }
        for (String token : tokens) {
            if (QUESTION_SINGLE_TOKENS_UNACCENTED.contains(token)) {
                return true;
            }
        }
        return false;
    }

    static String normalizeHelpCacheKey(String cleanedPrompt, String detectedLang) {
        if (cleanedPrompt == null || cleanedPrompt.isBlank()) {
            return "";
        }
        String lang = (detectedLang != null && !detectedLang.isBlank())
                ? detectedLang.trim().toLowerCase(Locale.ROOT)
                : "en";
        String normalized = MULTI_SPACE_PATTERN.matcher(cleanedPrompt.trim().toLowerCase(Locale.ROOT)).replaceAll(" ");
        normalized = TRAILING_PUNCTUATION_PATTERN.matcher(normalized).replaceAll("").trim();
        return lang + ":" + normalized;
    }

    static String combineCoalescedMessages(List<String> messages) {
        if (messages == null || messages.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String msg : messages) {
            if (msg == null || msg.isBlank()) continue;
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(msg.trim());
        }
        return sb.toString();
    }

    private String formatLiveServerContext() {
        ServerContextTracker tracker = getContextTracker();
        if (tracker == null) {
            return "";
        }
        ServerContextTracker.ServerContextSnapshot snapshot = tracker.getSnapshot();
        String formatted = tracker.formatForPrompt(snapshot);
        return (formatted != null) ? formatted.trim() : "";
    }

    private String getCompactKnowledgeBase() {
        String rawKb = aiConfig.getFormattedServerKnowledgeBase();
        if (rawKb == null || rawKb.isBlank() || "No specific server information configured.".equals(rawKb)) {
            return "";
        }
        if (rawKb.length() <= MAX_KB_CONTEXT_CHARS) {
            return rawKb;
        }
        return rawKb.substring(0, MAX_KB_CONTEXT_CHARS).trim();
    }

    private void recordBotPublicChat(String botName, String message) {
        ServerContextTracker tracker = getContextTracker();
        if (tracker != null && botName != null && message != null && !message.isBlank()) {
            tracker.recordChat(botName, true, message);
        }
    }

    private ConversationSession createFreshSession(UUID senderUuid, String botNameLower, long now) {
        int maxHistoryTurns = Math.max(1, aiConfig.getMaxHistoryTurns());
        long expiryMs = Math.max(5_000L, aiConfig.getConversationExpiryMs());
        return new ConversationSession(senderUuid, botNameLower, now, now, 0, maxHistoryTurns, expiryMs, List.of());
    }

    /**
     * Multi-language detection supporting Vietnamese (accented &amp; unaccented), Chinese (CJK),
     * Spanish, German, English, and configured fallback language.
     */
    String detectLanguage(String text) {
        String mode = aiConfig.getLangMode();
        if (!"auto".equalsIgnoreCase(mode) || text == null || text.isBlank()) {
            return aiConfig.getDefaultLanguage();
        }
        String explicit = ServerContextTracker.inferLanguage(text);
        return explicit.isEmpty() ? aiConfig.getDefaultLanguage() : explicit;
    }

    /**
     * Resolves reply language in {@code auto} mode:
     * <ol>
     *   <li>Uses an explicit language detected directly in {@code text} (including unaccented Vietnamese).</li>
     *   <li>If {@code text} is language-neutral (e.g. "haha", "gg", "ok"), inherits
     *       {@link ServerContextTracker.ServerContextSnapshot#inferredLanguage()} before falling back.</li>
     *   <li>Otherwise falls back to {@link AiConfig#getDefaultLanguage()}.</li>
     * </ol>
     */
    String resolveLanguage(String text) {
        String mode = aiConfig.getLangMode();
        if (!"auto".equalsIgnoreCase(mode)) {
            return aiConfig.getDefaultLanguage();
        }
        if (text != null && !text.isBlank()) {
            String explicit = ServerContextTracker.inferLanguage(text);
            if (!explicit.isEmpty()) {
                return explicit;
            }
        }
        ServerContextTracker tracker = getContextTracker();
        ServerContextTracker.ServerContextSnapshot snapshot = (tracker != null) ? tracker.getSnapshot() : null;
        if (snapshot != null && snapshot.inferredLanguage() != null && !snapshot.inferredLanguage().isBlank()) {
            return snapshot.inferredLanguage().trim().toLowerCase(Locale.ROOT);
        }
        return aiConfig.getDefaultLanguage();
    }

    /**
     * Cleans bot tag mentions from the input query without corrupting unrelated words or coalesced newlines.
     */
    static String cleanBotMention(String message, String botName, String tagPrefix) {
        if (message == null) return "";
        if (botName == null || botName.isBlank()) return message.trim();

        if (message.indexOf('\n') >= 0) {
            String[] lines = message.split("\\r?\\n");
            List<String> cleanedLines = new ArrayList<>(lines.length);
            for (String line : lines) {
                String stripped = stripBotMentionFromSingleLine(line, botName, tagPrefix);
                if (!stripped.isEmpty()) {
                    cleanedLines.add(stripped);
                }
            }
            return cleanedLines.isEmpty() ? message.trim() : String.join("\n", cleanedLines);
        }

        String cleaned = stripBotMentionFromSingleLine(message, botName, tagPrefix);
        return cleaned.isEmpty() ? message.trim() : cleaned;
    }

    private static String stripBotMentionFromSingleLine(String line, String botName, String tagPrefix) {
        if (line == null) return "";
        String cleaned = line;
        if (tagPrefix != null && !tagPrefix.isEmpty()) {
            cleaned = cleaned.replaceAll(
                    "(?i)(?:^|(?<=\\s))" + Pattern.quote(tagPrefix + botName) + "(?![a-zA-Z0-9_])",
                    ""
            );
        }
        cleaned = cleaned.replaceAll("(?i)\\b" + Pattern.quote(botName) + "\\b", "");
        cleaned = HORIZONTAL_SPACE_PATTERN.matcher(cleaned).replaceAll(" ").trim();
        cleaned = cleaned.replaceFirst("^[,:;\\-]+\\s*", "").trim();
        return cleaned;
    }

    private List<AiProviderService.ChatMessage> getCompressedHistory(ConversationSession session) {
        if (session == null || session.history().isEmpty()) {
            return Collections.emptyList();
        }
        int maxHistoryMessages = Math.max(2, session.maxTurns() * 2);
        List<AiProviderService.ChatMessage> fullHistory = session.history();
        if (fullHistory.size() <= maxHistoryMessages) {
            return new ArrayList<>(fullHistory);
        }
        return new ArrayList<>(fullHistory.subList(fullHistory.size() - maxHistoryMessages, fullHistory.size()));
    }

    private long calculateTypingDelayTicks(String text) {
        long baseTicks = aiConfig.getTypingDelayTicks();
        long lengthBonusTicks = Math.min(40L, (long) (text.length() * 0.4));
        return Math.max(10L, baseTicks + lengthBonusTicks);
    }

    /**
     * Legacy/fallback per-player rate-limit window used only when no {@link AiTrafficController} is attached.
     *
     * @return {@code 0} when allowed (or when {@code maxPerMin <= 0} disables rate limiting),
     *         otherwise remaining seconds until the oldest request expires.
     */
    long checkRateLimitAndGetRetrySeconds(UUID uuid, long now, int maxPerMin) {
        if (maxPerMin <= 0) {
            return 0L;
        }
        Deque<Long> timestamps = rateLimits.computeIfAbsent(uuid, k -> new ArrayDeque<>());
        synchronized (timestamps) {
            while (!timestamps.isEmpty() && now - timestamps.peekFirst() >= 60_000L) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= maxPerMin) {
                Long oldest = timestamps.peekFirst();
                long remainingMs = (oldest != null) ? Math.max(1_000L, 60_000L - (now - oldest)) : 60_000L;
                return Math.max(1L, (remainingMs + 999L) / 1000L);
            }
            timestamps.addLast(now);
            return 0L;
        }
    }

    /**
     * Maps prior dialogue turns (excluding the latest incoming turn) into accurate responder-relative roles.
     */
    static List<AiProviderService.ChatMessage> buildAiToAiHistory(List<DialogueTurn> dialogueTurns, String responderName) {
        if (dialogueTurns == null || dialogueTurns.size() <= 1) {
            return Collections.emptyList();
        }
        List<AiProviderService.ChatMessage> mapped = new ArrayList<>(dialogueTurns.size() - 1);
        for (int i = 0; i < dialogueTurns.size() - 1; i++) {
            DialogueTurn turn = dialogueTurns.get(i);
            String role = turn.speakerName().equalsIgnoreCase(responderName) ? "assistant" : "user";
            mapped.add(new AiProviderService.ChatMessage(role, turn.content(), turn.timestamp()));
        }
        return mapped;
    }

    void dispatchBotReply(Player sender, Player bot, String text, boolean isPrivateMsg, boolean isHelpMode) {
        if (isPrivateMsg) {
            if (isCustomChatFormat()) {
                String formattedPm = formatColoredTemplate(aiConfig.getPmIncomingFormat(), bot.getName(), text);
                sender.sendMessage(formattedPm);
            } else {
                String cmdPrefix = "msg " + sender.getName() + " ";
                String safePayload = sanitizeForPrivateBotCommand(text, Math.max(1, MAX_CHAT_LENGTH - cmdPrefix.length() - 1));
                if (safePayload != null && !safePayload.isEmpty()) {
                    boolean sent = dispatchNativePrivateMessage(sender, bot, cmdPrefix + safePayload, isHelpMode);
                    if (!sent) {
                        DebugLogger.log(plugin.getLogger(),
                                "AiChatProcessor: Native /msg dispatch failed for %s -> %s; falling back to pmIncomingFormat.",
                                bot.getName(), sender.getName());
                        String formattedPm = formatColoredTemplate(aiConfig.getPmIncomingFormat(), bot.getName(), text);
                        sender.sendMessage(formattedPm);
                    }
                }
            }
            DebugLogger.log(plugin.getLogger(), "AiChatProcessor: Dispatched PM reply from %s to %s", bot.getName(), sender.getName());
            return;
        }

        if (isHelpMode && aiConfig.getAiHelpResponseFormat() != null && !aiConfig.getAiHelpResponseFormat().isBlank()) {
            String formattedHelp = formatColoredTemplate(aiConfig.getAiHelpResponseFormat(), bot.getName(), text);
            broadcastFormattedMessage(bot, formattedHelp);
        } else {
            broadcastBotMessage(bot, text);
        }
        DebugLogger.log(plugin.getLogger(), "AiChatProcessor: Dispatched public chat response from %s", bot.getName());
    }

    private boolean dispatchNativePrivateMessage(Player sender, Player bot, String commandLine, boolean isHelpMode) {
        PermissionAttachment tempAtt = null;
        try {
            boolean needsUrl = isHelpMode && isEssentialsEnabled() && !bot.hasPermission("essentials.msg.url");
            if (!canBotUseMsgCommand(bot) || needsUrl) {
                tempAtt = bot.addAttachment(plugin);
                if (tempAtt != null) {
                    tempAtt.setPermission("essentials.msg", true);
                    tempAtt.setPermission("minecraft.command.msg", true);
                    tempAtt.setPermission("bukkit.command.tell", true);
                    if (isHelpMode) {
                        tempAtt.setPermission("essentials.msg.url", true);
                    }
                }
            }
            if (!canBotUseMsgCommand(bot)) {
                return false;
            }
            return bot.performCommand(commandLine);
        } catch (Exception ex) {
            DebugLogger.log(plugin.getLogger(),
                    "AiChatProcessor: Native /msg performCommand threw for %s -> %s: %s",
                    bot.getName(), sender.getName(), ex.getMessage());
            return false;
        } finally {
            if (tempAtt != null) {
                try {
                    bot.removeAttachment(tempAtt);
                } catch (Exception ignored) {
                    // Best-effort transient attachment cleanup
                }
            }
        }
    }

    private boolean isEssentialsEnabled() {
        return Bukkit.getServer() != null
                && Bukkit.getPluginManager() != null
                && Bukkit.getPluginManager().isPluginEnabled("Essentials");
    }

    private boolean canBotUseMsgCommand(Player bot) {
        if (bot == null) return false;
        if (bot.isOp()) return true;
        if (isEssentialsEnabled()) {
            return bot.hasPermission("essentials.msg");
        }
        return bot.hasPermission("minecraft.command.msg")
                || bot.hasPermission("bukkit.command.tell");
    }

    private boolean isCustomChatFormat() {
        String method = aiConfig.getChatFormatMethod();
        return method != null && "custom".equalsIgnoreCase(method.trim());
    }

    /**
     * Unified public message dispatcher ensuring identical formatting and command-safe chat dispatch.
     */
    private void broadcastBotMessage(Player bot, String text) {
        if (isCustomChatFormat()) {
            String formatted = formatColoredTemplate(aiConfig.getChatFormat(), bot.getName(), text);
            broadcastFormattedMessage(bot, formatted);
        } else if (plugin.getConfigManager() != null && plugin.getConfigManager().isMessageFormatEnable()) {
            String formatted = formatColoredTemplate(plugin.getConfigManager().getChatFormat(), bot.getName(), text);
            broadcastFormattedMessage(bot, formatted);
        } else {
            String safeChat = sanitizeForPublicBotChat(text);
            if (safeChat != null && !safeChat.isEmpty()) {
                bot.chat(safeChat);
            }
        }
    }

    private void broadcastFormattedMessage(Player bot, String formatted) {
        if (plugin.getBridge() != null) {
            plugin.getBridge().broadcastNMSChat(bot, formatted);
        } else {
            Bukkit.broadcastMessage(formatted);
        }
    }

    /**
     * Colorizes the format template FIRST, then performs single-pass placeholder replacement so
     * message payloads cannot inject Minecraft color codes or trigger double placeholder expansion.
     */
    static String formatColoredTemplate(String rawTemplate, String botName, String message) {
        String coloredTemplate = ColorUtils.colorize(rawTemplate != null ? rawTemplate : "{bot}: {message}");
        String safeBot = (botName != null) ? botName : "";
        String safeMsg = (message != null) ? message : "";

        Matcher matcher = TEMPLATE_PLACEHOLDER_PATTERN.matcher(coloredTemplate);
        StringBuilder sb = new StringBuilder(coloredTemplate.length() + safeMsg.length());
        while (matcher.find()) {
            String token = matcher.group();
            String replacement = switch (token) {
                case "{bot}", "{name}", "%fakeplayer_name%" -> safeBot;
                case "{prefix}" -> "";
                default -> safeMsg;
            };
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private boolean isBotActive(Player bot) {
        return bot != null && bot.isOnline()
                && plugin.getFakePlayerManager() != null
                && plugin.getFakePlayerManager().isBotOnline(bot.getName());
    }

    private Player resolveLiveBot(String botName) {
        if (botName == null || plugin.getFakePlayerManager() == null
                || !plugin.getFakePlayerManager().isBotOnline(botName)) {
            return null;
        }
        Player liveBot = plugin.getFakePlayerManager().getOnlineBotEntity(botName);
        return (liveBot != null && liveBot.isOnline()) ? liveBot : null;
    }

    private void handleRateLimit(Player sender, long retryAfterSeconds) {
        long now = System.currentTimeMillis();
        UUID uuid = sender.getUniqueId();

        Long lastWarn = lastRateLimitWarnTime.get(uuid);
        if (lastWarn != null && now - lastWarn < 5000L) {
            return;
        }
        lastRateLimitWarnTime.put(uuid, now);

        if (aiConfig.isRateLimitWarnEnabled()) {
            String rawMsg = aiConfig.getRateLimitWarnMessage();
            String msg = (rawMsg != null ? rawMsg : "&cSlow down!")
                    .replace("{time}", String.valueOf(Math.max(1L, retryAfterSeconds)));
            String colored = ColorUtils.colorize(msg);
            runOnMainThread(() -> {
                if (!sender.isOnline()) return;
                if (aiConfig.isRateLimitWarnActionBar()) {
                    sender.spigot().sendMessage(ChatMessageType.ACTION_BAR, TextComponent.fromLegacyText(colored));
                } else {
                    sender.sendMessage(colored);
                }
            });
        }

        if (aiConfig.isRateLimitPunishmentEnabled()) {
            List<String> cmds = aiConfig.getRateLimitPunishmentCommands();
            if (cmds != null && !cmds.isEmpty()) {
                String playerName = sender.getName();
                runOnMainThread(() -> {
                    for (String cmd : cmds) {
                        if (cmd == null || cmd.isBlank()) continue;
                        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd.replace("{player}", playerName));
                    }
                });
            }
        }
    }

    private boolean isInputBlocked(String rawMessage, Player sender) {
        String blockedWord = findBlockedTerm(rawMessage, aiConfig.getInputBlacklistWords(), aiConfig.isInputBlacklistRegex());
        if (blockedWord == null) {
            return false;
        }

        String rawMsg = aiConfig.getInputBlacklistMessage();
        if (rawMsg != null && !rawMsg.isBlank()) {
            String colored = ColorUtils.colorize(rawMsg.replace("{word}", blockedWord));
            runOnMainThread(() -> {
                if (sender.isOnline()) {
                    sender.sendMessage(colored);
                }
            });
        }
        return true;
    }

    /**
     * Checks whether rawMessage matches any configured blacklist entry using word-boundary semantics
     * so short entries like "op" do not falsely block normal words like "shop" or "stop".
     */
    static String findBlockedTerm(String rawMessage, List<String> blacklistWords, boolean useRegex) {
        if (rawMessage == null || rawMessage.isBlank() || blacklistWords == null || blacklistWords.isEmpty()) {
            return null;
        }

        if (useRegex) {
            for (String pattern : blacklistWords) {
                if (pattern == null || pattern.isBlank()) continue;
                try {
                    String bounded = applyWordBoundariesIfUnanchored(pattern);
                    if (Pattern.compile(bounded, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(rawMessage).find()) {
                        return pattern;
                    }
                } catch (PatternSyntaxException ignored) {
                    // Ignore malformed user regexes cleanly
                }
            }
            return null;
        }

        String cleanedInput = StringUtils.cleanMessage(rawMessage);
        if (cleanedInput.isEmpty()) {
            return null;
        }

        for (String word : blacklistWords) {
            if (word == null || word.isBlank()) continue;
            String cleanedWord = StringUtils.cleanMessage(word);
            if (cleanedWord.isEmpty()) continue;
            if (Pattern.compile("(?:^|\\s)" + Pattern.quote(cleanedWord) + "(?:$|\\s)").matcher(cleanedInput).find()) {
                return word;
            }
        }
        return null;
    }

    private static String applyWordBoundariesIfUnanchored(String pattern) {
        String trimmed = pattern.trim();
        boolean hasExplicitBoundary = trimmed.contains("\\b") || trimmed.contains("\\B")
                || trimmed.startsWith("^") || trimmed.endsWith("$")
                || trimmed.contains("(?<") || trimmed.contains("(?=") || trimmed.contains("(?!");
        if (hasExplicitBoundary) {
            return trimmed;
        }

        StringBuilder sb = new StringBuilder();
        if (isAsciiWordChar(trimmed.charAt(0))) {
            sb.append("(?<![a-zA-Z0-9_])");
        }
        sb.append("(?:").append(trimmed).append(")");
        if (isAsciiWordChar(trimmed.charAt(trimmed.length() - 1))) {
            sb.append("(?![a-zA-Z0-9_])");
        }
        return sb.toString();
    }

    private static boolean isAsciiWordChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_';
    }

    String sanitizeScriptedMessage(String rawMessage) {
        String sanitized = sanitizeOutput(rawMessage, false);
        if (sanitized == null || sanitized.isBlank()) {
            return null;
        }
        return sanitizeForPublicBotChat(sanitized);
    }

    String sanitizeOutput(String response, boolean isHelpMode) {
        if (response == null) return null;
        String result = sanitizeSingleLine(response, MAX_CHAT_LENGTH);
        if (result == null || result.isEmpty()) {
            logDebug("AiChatProcessor: sanitizeOutput dropped blank/control-only response.");
            return null;
        }

        if (aiConfig.isBlockCodeBlocks() && result.contains("```")) {
            logDebug("AiChatProcessor: sanitizeOutput blocked response containing markdown code fence (```).");
            return null;
        }

        String lower = result.toLowerCase(Locale.ROOT);
        List<String> sensitiveWords = aiConfig.getBlockSensitiveWords();
        if (sensitiveWords != null) {
            for (String sens : sensitiveWords) {
                if (sens == null || sens.isBlank()) continue;
                String trimmedSens = sens.trim().toLowerCase(Locale.ROOT);
                // Legacy ai-chat-bot.yml configs included bare "assistant" while ai-help's own prompt
                // defines the helper as "official server support assistant"; allow bare "assistant" in help mode.
                if (isHelpMode && "assistant".equals(trimmedSens)) {
                    continue;
                }
                String pattern = "\\b" + Pattern.quote(trimmedSens) + "\\b";
                if (Pattern.compile(pattern).matcher(lower).find()) {
                    logDebug("AiChatProcessor: sanitizeOutput blocked response matching sensitive word '%s'.", sens);
                    return null;
                }
            }
        }

        if (isHelpMode && aiConfig.isDisableSanitizationForHelp()) {
            return result;
        }

        if ("strip".equalsIgnoreCase(aiConfig.getNonAsciiHandling())) {
            result = result.replaceAll("[^\\x20-\\x7E]", "");
            result = MULTI_SPACE_PATTERN.matcher(result).replaceAll(" ").trim();
        }

        if (!aiConfig.isOverrideBySpeakingStyle()) {
            if (aiConfig.isForceLowercase()) {
                result = result.toLowerCase(Locale.ROOT);
            }
            if (aiConfig.isForceNoPunctuation()) {
                result = result.replaceAll("[.!?,;:]", "");
            }
        }

        result = sanitizeSingleLine(result, MAX_CHAT_LENGTH);
        if (result == null || result.isEmpty()) {
            logDebug("AiChatProcessor: sanitizeOutput produced empty text after formatting rules.");
            return null;
        }
        return result;
    }

    private void logDebug(String format, Object... args) {
        if (plugin != null && plugin.getLogger() != null) {
            DebugLogger.log(plugin.getLogger(), format, args);
        }
    }

    static String sanitizeSingleLine(String text, int maxLength) {
        if (text == null) return null;
        String cleaned = CONTROL_CHARS_PATTERN.matcher(text).replaceAll(" ");
        cleaned = MULTI_SPACE_PATTERN.matcher(cleaned).replaceAll(" ").trim();
        if (cleaned.isEmpty()) {
            return "";
        }
        if (cleaned.length() > maxLength) {
            cleaned = cleaned.substring(0, maxLength).trim();
        }
        return cleaned;
    }

    static String stripSectionSigns(String text) {
        if (text == null) return null;
        String stripped = LEGACY_SECTION_CODE_PATTERN.matcher(text).replaceAll("");
        return stripped.replace("\u00A7", "");
    }

    /**
     * Strips control characters, Minecraft section signs (§), and leading '/' characters before
     * invoking {@code Player.chat()} for public chat, preventing illegal-character disconnects
     * and LLM prompt-injection command execution.
     */
    static String sanitizeForPublicBotChat(String text) {
        String singleLine = sanitizeSingleLine(stripSectionSigns(text), MAX_CHAT_LENGTH);
        if (singleLine == null || singleLine.isEmpty()) {
            return null;
        }
        String stripped = singleLine.replaceFirst("^/+", "").trim();
        return stripped.isEmpty() ? null : stripped;
    }

    static String sanitizeForPrivateBotCommand(String text, int maxLength) {
        String singleLine = sanitizeSingleLine(stripSectionSigns(text), maxLength);
        return (singleLine == null || singleLine.isEmpty()) ? null : singleLine;
    }

    void sendTimeoutMessage(Player sender, String botName, boolean isPrivateMsg, boolean isHelpMode) {
        if (isHelpMode) {
            return;
        }
        String rawTimeoutMsg = aiConfig.getTimeoutMessage();
        if (rawTimeoutMsg == null || rawTimeoutMsg.isBlank()) {
            DebugLogger.log(plugin.getLogger(),
                    "AiChatProcessor: Skipping timeout fallback message for %s -> %s (timeout-message is blank).",
                    botName, sender != null ? sender.getName() : "unknown");
            return;
        }
        String msg = sanitizeSingleLine(rawTimeoutMsg, MAX_CHAT_LENGTH);
        if (msg == null || msg.isBlank()) {
            return;
        }
        runOnMainThread(() -> {
            Player liveBot = resolveLiveBot(botName);
            if (sender == null || !sender.isOnline() || liveBot == null) {
                return;
            }
            dispatchBotReply(sender, liveBot, msg, isPrivateMsg, false);
        });
    }

    private void runOnMainThread(Runnable task) {
        if (!plugin.isEnabled()) return;
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            try {
                Bukkit.getScheduler().runTask(plugin, task);
            } catch (IllegalPluginAccessException ignored) {
                // Plugin disabled concurrently
            }
        }
    }

    private boolean runLaterOnMainThread(Runnable task, long delayTicks) {
        if (!plugin.isEnabled()) return false;
        try {
            Bukkit.getScheduler().runTaskLater(plugin, task, Math.max(1L, delayTicks));
            return true;
        } catch (IllegalPluginAccessException ignored) {
            return false;
        }
    }

    private void cleanExpiredSessionsAndLimits() {
        long now = System.currentTimeMillis();

        activeSessions.entrySet().removeIf(entry -> entry.getValue().isExpired(now));
        lastRateLimitWarnTime.entrySet().removeIf(entry -> now - entry.getValue() > 60_000L);
        inFlightRequests.entrySet().removeIf(entry -> (now - entry.getValue()) > IN_FLIGHT_STALE_MS);
        busyAiToAiBots.entrySet().removeIf(entry -> (now - entry.getValue()) > AI_TO_AI_BUSY_STALE_MS);

        long genStart = generalChatInFlightSince.get();
        if (genStart != 0L && (now - genStart) > IN_FLIGHT_STALE_MS) {
            generalChatInFlightSince.compareAndSet(genStart, 0L);
        }

        for (UUID uuid : rateLimits.keySet()) {
            rateLimits.computeIfPresent(uuid, (k, queue) -> {
                synchronized (queue) {
                    while (!queue.isEmpty() && now - queue.peekFirst() >= 60_000L) {
                        queue.pollFirst();
                    }
                    return queue.isEmpty() ? null : queue;
                }
            });
        }
    }
}
