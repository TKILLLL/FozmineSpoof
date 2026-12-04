package org.phantam.fozminespoofcore.chat.ai;

import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.scheduler.BukkitTask;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;
import org.phantam.fozminespoofcore.chat.TranslatorService;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.config.ChatConfig;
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
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Core orchestrator for AI-driven chat interactions between players and simulated bots.
 * Delegates prompt construction ({@link AiPromptBuilder}), output sanitization ({@link AiOutputSanitizer}),
 * dialogue parsing ({@link AiDialogueParser}), anti-repetition filtering ({@link AiAntiRepetitionMemory}),
 * and dual-mode language enforcement ({@link AiLanguageService}).
 */
public class AiChatProcessor {

    private static final int MAX_CHAT_LENGTH = AiOutputSanitizer.MAX_CHAT_LENGTH;
    static final int AI_HELP_MIN_MAX_INPUT_LENGTH = 300;
    private static final long IN_FLIGHT_STALE_MS = 45_000L;
    private static final long AI_TO_AI_BUSY_STALE_MS = 120_000L;
    private static final int GENERAL_CHAT_MIN_OUTPUT_TOKENS = 320;
    private static final int AI_TO_AI_MIN_OUTPUT_TOKENS = 450;
    static final int RECENT_AI_TO_AI_TOPICS_MEMORY = 6;
    private static final int MAX_RECENT_AI_TO_AI_SPEAKERS = 16;

    static final String NATURAL_STYLE_DIRECTIVE = AiPromptBuilder.NATURAL_STYLE_DIRECTIVE;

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

    private static final Pattern MULTI_SPACE_PATTERN = Pattern.compile("\\s+");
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

    private static final Set<String> QUESTION_SINGLE_TOKENS_UNACCENTED = Set.of(
            "sao", "anyone", "anybody"
    );

    private static final Set<String> QUESTION_SINGLE_TOKENS_ACCENTED = Set.of(
            "đâu", "nào", "gì", "sao", "mấy"
    );

    private static final Set<String> ENGLISH_LEADING_QUESTION_WORDS = Set.of(
            "how", "what", "where", "who", "why", "when", "which"
    );

    private final FozmineSpoofCore plugin;
    private final Logger logger;
    private final AiConfig aiConfig;
    private final AiPersonalityManager personalityManager;
    private final AiProviderService providerService;
    private final AiTrafficController trafficControllerOverride;
    private final ServerContextTracker contextTrackerOverride;
    private final AiLanguageService languageService;
    private final AiPromptBuilder promptBuilder;
    private final AiOutputSanitizer outputSanitizer;
    private final AiAntiRepetitionMemory antiRepetitionMemory;
    private final MessageCoalescer messageCoalescer;
    private final BukkitTask cleanupTask;
    private volatile BiConsumer<UUID, String> pmReplyCallback;

    // Fallback per-player rate limiting tracking (used only if AiTrafficController is unavailable)
    private final Map<UUID, Deque<Long>> rateLimits = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastRateLimitWarnTime = new ConcurrentHashMap<>();

    private final Map<String, Long> inFlightRequests = new ConcurrentHashMap<>();
    private final Map<String, Long> busyAiToAiBots = new ConcurrentHashMap<>();
    private final Deque<Integer> recentAiToAiTopicIndices = new ArrayDeque<>(RECENT_AI_TO_AI_TOPICS_MEMORY);
    private final Deque<String> recentAiToAiSpeakers = new ArrayDeque<>();

    private final AtomicLong generalChatCooldownUntil = new AtomicLong(0L);
    private final AtomicLong generalChatInFlightSince = new AtomicLong(0L);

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
         * {@code maxTurns} turn pairs ({@code maxTurns * 2} messages).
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
     * Lightweight debounce coalescer combining rapid consecutive player messages within a short window.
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
                null, null, null, null, true);
    }

    public AiChatProcessor(FozmineSpoofCore plugin, AiConfig aiConfig, AiPersonalityManager personalityManager,
                           AiLanguageService languageService) {
        this(plugin, aiConfig, personalityManager,
                new AiProviderService(plugin.getLogger(), plugin.getAiTrafficController()),
                null, null, languageService, null, true);
    }

    AiChatProcessor(FozmineSpoofCore plugin, AiConfig aiConfig, AiPersonalityManager personalityManager,
                    AiProviderService providerService, boolean startCleanupTask) {
        this(plugin, aiConfig, personalityManager, providerService, null, null, null, null, startCleanupTask);
    }

    AiChatProcessor(FozmineSpoofCore plugin, AiConfig aiConfig, AiPersonalityManager personalityManager,
                    AiProviderService providerService, AiTrafficController trafficControllerOverride,
                    ServerContextTracker contextTrackerOverride, ScheduledExecutorService coalesceExecutor,
                    boolean startCleanupTask) {
        this(plugin, aiConfig, personalityManager, providerService, trafficControllerOverride,
                contextTrackerOverride, null, coalesceExecutor, startCleanupTask);
    }

    AiChatProcessor(FozmineSpoofCore plugin, AiConfig aiConfig, AiPersonalityManager personalityManager,
                    AiProviderService providerService, AiTrafficController trafficControllerOverride,
                    ServerContextTracker contextTrackerOverride, AiLanguageService languageServiceOverride,
                    ScheduledExecutorService coalesceExecutor, boolean startCleanupTask) {
        this.plugin = plugin;
        this.logger = (plugin != null && plugin.getLogger() != null)
                ? plugin.getLogger()
                : Logger.getLogger(AiChatProcessor.class.getName());
        this.aiConfig = aiConfig;
        this.personalityManager = personalityManager;
        this.providerService = providerService;
        this.trafficControllerOverride = trafficControllerOverride;
        this.contextTrackerOverride = contextTrackerOverride;
        this.languageService = (languageServiceOverride != null)
                ? languageServiceOverride
                : createDefaultLanguageService(plugin, aiConfig, this.logger);
        this.promptBuilder = new AiPromptBuilder(aiConfig, personalityManager, this.languageService);
        this.outputSanitizer = new AiOutputSanitizer();
        this.antiRepetitionMemory = new AiAntiRepetitionMemory();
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

    private static AiLanguageService createDefaultLanguageService(FozmineSpoofCore plugin, AiConfig aiConfig, Logger logger) {
        Supplier<ChatConfig> chatConfigSupplier = () -> {
            if (plugin != null && plugin.getConfigManager() != null && plugin.getConfigManager().getChatConfig() != null) {
                return plugin.getConfigManager().getChatConfig();
            }
            return buildFallbackChatConfig(aiConfig);
        };
        return new AiLanguageService(chatConfigSupplier, new TranslatorService(), logger);
    }

    private static ChatConfig buildFallbackChatConfig(AiConfig aiConfig) {
        if (aiConfig == null) {
            return null;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        String mode = aiConfig.getLangMode();
        String defLang = (aiConfig.getDefaultLanguage() != null && !aiConfig.getDefaultLanguage().isBlank())
                ? aiConfig.getDefaultLanguage().trim().toLowerCase(Locale.ROOT)
                : "en";
        if ("fixed".equalsIgnoreCase(mode)) {
            yaml.set("chat-system.translation-target", defLang);
        } else if ("none".equalsIgnoreCase(mode)) {
            yaml.set("chat-system.translation-target", "none");
        } else {
            yaml.set("chat-system.translation-target", "auto");
        }
        yaml.set("chat-system.fallback-language", defLang);
        yaml.set("chat-system.translation-provider", "none");
        return new ChatConfig(yaml);
    }

    private AiTrafficController getTrafficController() {
        if (trafficControllerOverride != null) return trafficControllerOverride;
        return (plugin != null) ? plugin.getAiTrafficController() : null;
    }

    private ServerContextTracker getContextTracker() {
        if (contextTrackerOverride != null) return contextTrackerOverride;
        return (plugin != null) ? plugin.getServerContextTracker() : null;
    }

    AiLanguageService getLanguageService() {
        return languageService;
    }

    AiAntiRepetitionMemory getAntiRepetitionMemory() {
        return antiRepetitionMemory;
    }

    public void setPmReplyCallback(BiConsumer<UUID, String> pmReplyCallback) {
        this.pmReplyCallback = pmReplyCallback;
    }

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
        antiRepetitionMemory.clear();
        generalChatCooldownUntil.set(0L);
        generalChatInFlightSince.set(0L);
        AiDebugTracer.trace(AiDebugTracer.Category.CONFIG, logger, "AiChatProcessor: runtime state cleared.");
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

    public String findActiveSessionBotForPlayer(UUID playerUuid) {
        if (playerUuid == null) return null;
        String helpBotLower = (aiConfig != null && aiConfig.isAiHelpEnabled() && aiConfig.getAiHelpBotName() != null)
                ? aiConfig.getAiHelpBotName().toLowerCase(Locale.ROOT)
                : null;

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

    public boolean dispatchBehaviorChat(Player bot, String rawMessage) {
        if (bot == null || rawMessage == null || rawMessage.isBlank() || !isBotActive(bot)) {
            return false;
        }
        String botName = bot.getName();
        String safeInitial = sanitizeForPublicBotChat(rawMessage);
        if (safeInitial == null || safeInitial.isBlank()) {
            return false;
        }

        if (languageService != null) {
            ServerContextTracker tracker = getContextTracker();
            String recentLang = (tracker != null && tracker.getSnapshot() != null)
                    ? tracker.getSnapshot().inferredLanguage()
                    : "";
            AiLanguageService.LanguageResolution resolution =
                    languageService.resolveTargetLanguageDetailed(null, recentLang);
            if (resolution != null && resolution.shouldForceTranslate()) {
                final String baseSafe = safeInitial;
                if (plugin != null && plugin.isEnabled() && Bukkit.getServer() != null) {
                    Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                        String enforced = languageService.ensureTargetLanguage(baseSafe, resolution);
                        String candidate = (enforced != null && !enforced.isBlank())
                                ? sanitizeForPublicBotChat(enforced)
                                : baseSafe;
                        if (candidate == null || candidate.isBlank()) {
                            return;
                        }
                        Bukkit.getScheduler().runTask(plugin, () -> {
                            if (plugin.isEnabled() && isBotActive(bot)) {
                                deliverSanitizedBehaviorChat(bot, candidate);
                            }
                        });
                    });
                    return true;
                }
                String enforced = languageService.ensureTargetLanguage(baseSafe, resolution);
                if (enforced != null && !enforced.isBlank()) {
                    safeInitial = sanitizeForPublicBotChat(enforced);
                }
                if (safeInitial == null || safeInitial.isBlank()) {
                    return false;
                }
            }
        }

        return deliverSanitizedBehaviorChat(bot, safeInitial);
    }

    private boolean deliverSanitizedBehaviorChat(Player bot, String safe) {
        String botName = bot.getName();
        AiAntiRepetitionMemory.CheckResult rep = antiRepetitionMemory.checkAndRecord(botName, safe);
        if (rep.repetitive()) {
            AiDebugTracer.trace(AiDebugTracer.Category.BEHAVIOR, logger,
                    "AiChatProcessor suppressed repetitive behavior chat for %s (reason=%s)",
                    botName, rep.reason());
            return false;
        }

        broadcastBotMessage(bot, safe);
        ServerContextTracker tracker = getContextTracker();
        if (tracker != null) {
            tracker.recordChat(botName, true, safe);
        }
        AiDebugTracer.trace(AiDebugTracer.Category.CHAT_GENERAL, logger,
                "Dispatched behavior chat for %s: %s", botName, AiDebugTracer.truncate(safe, 80));
        return true;
    }

    // =========================================================================
    // MODE A1: DIRECT PLAYER-TO-AI, PM & AI-HELP CHAT
    // =========================================================================

    public void processPlayerToAiChatAsync(Player sender, Player bot, String rawMessage, boolean isHelpMode, boolean isPrivateMsg) {
        if (sender == null || bot == null || rawMessage == null || rawMessage.isBlank() || !plugin.isEnabled()) {
            return;
        }
        AiDebugTracer.Category category = resolveChatCategory(isHelpMode, isPrivateMsg);

        if (!aiConfig.isEnabled()) {
            AiDebugTracer.trace(category, logger, "Skipped chat %s -> %s (AI mode disabled).",
                    sender.getName(), bot.getName());
            return;
        }
        if (!isHelpMode && !aiConfig.isInActiveHours()) {
            AiDebugTracer.trace(category, logger, "Skipped chat %s -> %s (outside active hours).",
                    sender.getName(), bot.getName());
            return;
        }

        String cleanedSingle = cleanBotMention(rawMessage, bot.getName(), aiConfig.getAiHelpTagPrefix());
        int effectiveMaxInputLength = resolveEffectiveMaxInputLength(isHelpMode);
        String effectiveRawMessage = rawMessage;
        if (cleanedSingle.length() > effectiveMaxInputLength) {
            if (isHelpMode || isPrivateMsg) {
                AiDebugTracer.trace(category, logger, "Truncated prompt from %s to %s (%d -> %d chars).",
                        sender.getName(), bot.getName(), cleanedSingle.length(), effectiveMaxInputLength);
                cleanedSingle = truncateInputGracefully(cleanedSingle, effectiveMaxInputLength);
                effectiveRawMessage = cleanedSingle;
            } else {
                AiDebugTracer.trace(category, logger, "Skipped chat %s -> %s (prompt length %d > max %d).",
                        sender.getName(), bot.getName(), cleanedSingle.length(), effectiveMaxInputLength);
                return;
            }
        }

        if (aiConfig.isAbortApiOnViolation() && isInputBlocked(cleanedSingle, sender)) {
            AiDebugTracer.trace(category, logger, "Blocked chat %s -> %s (matched input-blacklist).",
                    sender.getName(), bot.getName());
            return;
        }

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
        AiDebugTracer.Category category = resolveChatCategory(isHelpMode, isPrivateMsg);
        if (!plugin.isEnabled() || !sender.isOnline() || !isBotActive(bot)) {
            AiDebugTracer.trace(category, logger, "Skipped dispatch (inactive plugin/sender/bot for %s -> %s).",
                    sender.getName(), bot.getName());
            return;
        }

        long now = System.currentTimeMillis();
        String botName = bot.getName();
        String botNameLower = botName.toLowerCase(Locale.ROOT);
        UUID senderUuid = sender.getUniqueId();
        String sessionKey = senderUuid + ":" + botNameLower;

        if (checkSpatial && !passesSpatialCheck(sender, bot)) {
            return;
        }

        ConversationSession existing = activeSessions.get(sessionKey);
        boolean isExistingSession = (existing != null && !existing.isExpired(now));
        ConversationSession session;

        if (isExistingSession) {
            session = existing;
        } else {
            if (isHelpMode) {
                double helpChance = aiConfig.getAiHelpResponseChance();
                if (helpChance <= 0.0 || (helpChance < 1.0 && ThreadLocalRandom.current().nextDouble() > helpChance)) {
                    AiDebugTracer.trace(category, logger, "Skipped help query %s -> %s (chance=%.2f).",
                            sender.getName(), botName, helpChance);
                    return;
                }
            } else if (!isPrivateMsg) {
                double directChance = aiConfig.getDirectMentionResponseChance();
                if (directChance <= 0.0 || (directChance < 1.0 && ThreadLocalRandom.current().nextDouble() > directChance)) {
                    AiDebugTracer.trace(category, logger, "Skipped direct mention %s -> %s (chance=%.2f).",
                            sender.getName(), botName, directChance);
                    return;
                }
            }
            session = createFreshSession(senderUuid, botNameLower, now);
        }

        AiLanguageService.LanguageResolution langResolution = resolveLanguageDetailed(cleanedUserPrompt);
        String targetLang = langResolution.language();
        AiDebugTracer.trace(AiDebugTracer.Category.LANG, logger,
                "mode=%s bot=%s sender=%s resolved targetLang=%s (confidence=%s)",
                category.name(), botName, sender.getName(), targetLang, langResolution.confidence());

        List<AiProviderService.ChatMessage> history = getCompressedHistory(session);
        AiTrafficController trafficController = getTrafficController();

        String helpCacheKey = (isHelpMode && history.isEmpty())
                ? normalizeHelpCacheKey(cleanedUserPrompt, targetLang)
                : null;
        if (helpCacheKey != null && trafficController != null) {
            String cachedReply = trafficController.getCachedHelpResponse(helpCacheKey);
            if (cachedReply != null && !cachedReply.isBlank()) {
                AiDebugTracer.trace(category, logger,
                        "Cache hit for %s -> %s (lang=%s, key=%s, preview='%s')",
                        sender.getName(), botName, targetLang, helpCacheKey, AiDebugTracer.truncate(cachedReply, 80));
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

        if (inFlightRequests.putIfAbsent(sessionKey, now) != null) {
            AiDebugTracer.trace(category, logger, "Skipped %s -> %s (request already in-flight).",
                    sender.getName(), botName);
            return;
        }

        boolean dispatched = false;
        try {
            if (!isHelpMode && aiConfig.isCloseOnNewPlayerMention()) {
                String suffix = ":" + botNameLower;
                activeSessions.keySet().removeIf(k -> k.endsWith(suffix) && !k.equals(sessionKey));
            }

            AiPersonalityManager.BotProfile profile = getPersonaProfile(bot.getUniqueId(), botName);
            String langHint = aiConfig.getLanguageHint(targetLang);
            String systemPrompt = buildPlayerToAiSystemPrompt(
                    botName, sender.getName(), langResolution, langHint, isHelpMode, isPrivateMsg);

            AiDebugTracer.trace(category, logger,
                    "Submitting request bot=%s sender=%s persona=[%s] style=[%s] targetLang=%s promptSummary='%s'",
                    botName, sender.getName(),
                    profile != null ? profile.personality() : "none",
                    profile != null ? profile.speakingStyle() : "none",
                    targetLang,
                    AiDebugTracer.truncate(cleanedUserPrompt, 80));

            final ConversationSession currentSession = session;
            final String finalSystemPrompt = systemPrompt;
            final AiLanguageService.LanguageResolution finalLangResolution = langResolution;
            final String finalSpeakingStyle = (profile != null) ? profile.speakingStyle() : "";
            final String finalHelpCacheKey = helpCacheKey;

            Supplier<CompletableFuture<?>> asyncWork = () -> executePlayerChatProviderCall(
                    sender, botName, sessionKey, currentSession, finalSystemPrompt, history,
                    cleanedUserPrompt, isHelpMode, isPrivateMsg, finalLangResolution, finalSpeakingStyle, finalHelpCacheKey
            );

            if (trafficController != null) {
                AiTrafficController.Priority priority = isHelpMode
                        ? AiTrafficController.Priority.HELP
                        : AiTrafficController.Priority.PLAYER;
                AiTrafficController.DispatchDecision decision = trafficController.submit(senderUuid, priority, asyncWork);
                switch (decision.result()) {
                    case ACCEPTED, QUEUED -> dispatched = true;
                    case PLAYER_THROTTLED -> {
                        int retrySec = Math.max(1, decision.retryAfterSeconds());
                        AiDebugTracer.trace(category, logger, "Throttled %s (retry in %ds).",
                                sender.getName(), retrySec);
                        handleRateLimit(sender, retrySec);
                    }
                    case QUEUE_FULL -> AiDebugTracer.trace(category, logger,
                            "Dropped %s -> %s (AI traffic queue full).", sender.getName(), botName);
                    case GLOBAL_BACKOFF -> AiDebugTracer.trace(category, logger,
                            "Dropped %s -> %s (upstream global backoff active).", sender.getName(), botName);
                }
            } else {
                long retryAfterSeconds = checkRateLimitAndGetRetrySeconds(senderUuid, now, aiConfig.getRateLimitMaxPerMin());
                if (retryAfterSeconds > 0L) {
                    AiDebugTracer.trace(category, logger, "Rate-limited %s (retry in %ds).",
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
        return buildPlayerToAiSystemPrompt(botName, senderName, detectedLang, langHint, isHelpMode, false);
    }

    String buildPlayerToAiSystemPrompt(String botName, String senderName, String detectedLang,
                                       String langHint, boolean isHelpMode, boolean isPrivateMsg) {
        return promptBuilder.buildPlayerToAiSystemPrompt(
                botName, senderName, detectedLang, langHint, isHelpMode, isPrivateMsg,
                formatLiveServerContext(),
                isHelpMode ? Collections.emptyList() : antiRepetitionMemory.getRecentGlobalLines(5));
    }

    String buildPlayerToAiSystemPrompt(String botName, String senderName,
                                       AiLanguageService.LanguageResolution resolution,
                                       String langHint, boolean isHelpMode, boolean isPrivateMsg) {
        return promptBuilder.buildPlayerToAiSystemPrompt(
                botName, senderName, resolution, langHint, isHelpMode, isPrivateMsg,
                formatLiveServerContext(),
                isHelpMode ? Collections.emptyList() : antiRepetitionMemory.getRecentGlobalLines(5));
    }

    private CompletableFuture<?> executePlayerChatProviderCall(
            Player sender, String botName, String sessionKey, ConversationSession currentSession,
            String systemPrompt, List<AiProviderService.ChatMessage> history, String cleanedUserPrompt,
            boolean isHelpMode, boolean isPrivateMsg, AiLanguageService.LanguageResolution langResolution,
            String speakingStyle, String helpCacheKey) {
        AiDebugTracer.Category category = resolveChatCategory(isHelpMode, isPrivateMsg);
        String targetLang = (langResolution != null) ? langResolution.language() : "";
        if (!plugin.isEnabled() || !sender.isOnline() || resolveLiveBot(botName) == null) {
            inFlightRequests.remove(sessionKey);
            return CompletableFuture.completedFuture(null);
        }

        try {
            return providerService.fetchAiResponseAsync(aiConfig, systemPrompt, history, cleanedUserPrompt)
                    .thenAccept(response -> {
                        if (response == null || response.isBlank()) {
                            AiDebugTracer.trace(category, logger,
                                    "Provider returned empty/null response for %s -> %s.", sender.getName(), botName);
                            if (!isHelpMode) {
                                sendTimeoutMessage(sender, botName, isPrivateMsg, false);
                            }
                            return;
                        }

                        AiOutputSanitizer.SanitizationResult sanResult = outputSanitizer.sanitizeDetailed(
                                response, aiConfig, botName, speakingStyle, isHelpMode);
                        if (!sanResult.isAccepted()) {
                            AiDebugTracer.trace(category, logger,
                                    "Dropped output for %s -> %s: reason=%s rawLen=%d raw='%s'",
                                    botName, sender.getName(), sanResult.dropReason(),
                                    response.length(), AiDebugTracer.truncate(response, 80));
                            return;
                        }

                        String sanitized = sanResult.text();
                        String finalReply = enforceLanguageOnSanitized(
                                sanitized, langResolution, botName, speakingStyle, isHelpMode, category);
                        if (finalReply == null || finalReply.isBlank()) {
                            return;
                        }

                        AiDebugTracer.trace(category, logger,
                                "Reply processed bot=%s targetLang=%s rawLen=%d finalLen=%d raw='%s' final='%s'",
                                botName, targetLang, response.length(), finalReply.length(),
                                AiDebugTracer.truncate(response, 60), AiDebugTracer.truncate(finalReply, 60));

                        if (!isHelpMode && !isPrivateMsg) {
                            AiAntiRepetitionMemory.CheckResult rep = antiRepetitionMemory.checkAndRecord(botName, finalReply);
                            if (rep.repetitive()) {
                                AiDebugTracer.trace(category, logger,
                                        "Anti-repetition blocked reply bot=%s reason=%s matched='%s' candidate='%s'",
                                        botName, rep.reason(), AiDebugTracer.truncate(rep.matchedEntry(), 50),
                                        AiDebugTracer.truncate(finalReply, 50));
                                return;
                            }
                        } else if (helpCacheKey != null) {
                            AiTrafficController tc = getTrafficController();
                            if (tc != null) {
                                tc.cacheHelpResponse(helpCacheKey, finalReply);
                            }
                        }

                        long replyNow = System.currentTimeMillis();
                        ConversationSession updatedSession = currentSession.withNewTurn(cleanedUserPrompt, finalReply, replyNow);
                        activeSessions.put(sessionKey, updatedSession);

                        long delayTicks = calculateTypingDelayTicks(finalReply);
                        final String replyToSend = finalReply;

                        runLaterOnMainThread(() -> {
                            Player liveBot = resolveLiveBot(botName);
                            if (!sender.isOnline() || liveBot == null) {
                                AiDebugTracer.trace(category, logger,
                                        "Skipped dispatch %s -> %s (went offline during typing delay).",
                                        botName, sender.getName());
                                return;
                            }
                            dispatchBotReply(sender, liveBot, replyToSend, isPrivateMsg, isHelpMode);
                            if (!isPrivateMsg) {
                                recordBotPublicChat(liveBot.getName(), replyToSend);
                            }
                        }, delayTicks);
                    })
                    .exceptionally(ex -> {
                        AiDebugTracer.trace(category, logger, "AI completion failed for %s: %s", botName, ex.getMessage());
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
            AiDebugTracer.trace(AiDebugTracer.Category.CHAT_GENERAL, logger,
                    "Skipped general chat from %s (length %d > max %d).",
                    sender.getName(), trimmed.length(), aiConfig.getMaxInputLength());
            return;
        }
        if (aiConfig.isAbortApiOnViolation() && isInputBlocked(trimmed, sender)) {
            AiDebugTracer.trace(AiDebugTracer.Category.CHAT_GENERAL, logger,
                    "Blocked general chat from %s (matched input-blacklist).", sender.getName());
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
            AiDebugTracer.trace(AiDebugTracer.Category.CHAT_GENERAL, logger,
                    "Skipped general chat from %s (question=%b, chance=%.2f roll failed).",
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
            return;
        }

        boolean dispatched = false;
        try {
            AiLanguageService.LanguageResolution langResolution = resolveLanguageDetailed(combinedMessage);
            String targetLang = langResolution.language();
            AiDebugTracer.trace(AiDebugTracer.Category.LANG, logger,
                    "mode=CHAT_GENERAL sender=%s bots=%s resolved targetLang=%s (confidence=%s)",
                    sender.getName(), selectedBots, targetLang, langResolution.confidence());

            String langHint = aiConfig.getLanguageHint(targetLang);
            Range staggerRange = aiConfig.getGeneralChatStaggerDelay();
            if (staggerRange == null) {
                staggerRange = new Range(2.0, 5.0);
            }
            int minDelay = Math.max(1, (int) Math.floor(staggerRange.getMin()));
            int maxDelay = Math.max(minDelay, (int) Math.ceil(staggerRange.getMax()));

            String systemPrompt = buildGeneralChatSystemPrompt(sender.getName(), selectedBots, langResolution, langHint, minDelay, maxDelay);
            String userPrompt = buildGeneralChatUserPrompt(sender.getName(), combinedMessage);

            AiDebugTracer.trace(AiDebugTracer.Category.CHAT_GENERAL, logger,
                    "Submitting general chat sender=%s bots=%s targetLang=%s msgPreview='%s'",
                    sender.getName(), selectedBots, targetLang, AiDebugTracer.truncate(combinedMessage, 80));

            UUID senderUuid = sender.getUniqueId();
            final int finalMinDelay = minDelay;
            final int finalMaxDelay = maxDelay;
            final AiLanguageService.LanguageResolution finalLangResolution = langResolution;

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
                                    AiDebugTracer.trace(AiDebugTracer.Category.CHAT_GENERAL, logger,
                                            "General chat returned no valid scripted lines for %s.", sender.getName());
                                    return;
                                }
                                int maxLines = Math.min(lines.size(), selectedBots.size());
                                List<ScriptedLine> readyLines = prepareValidatedScriptedLines(
                                        lines.subList(0, maxLines), finalLangResolution, AiDebugTracer.Category.CHAT_GENERAL);
                                if (!readyLines.isEmpty()) {
                                    scheduleGeneralChatReplies(sender, senderUuid, combinedMessage, readyLines);
                                }
                            })
                            .exceptionally(ex -> {
                                AiDebugTracer.trace(AiDebugTracer.Category.CHAT_GENERAL, logger,
                                        "General chat provider call failed for %s: %s", sender.getName(), ex.getMessage());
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
                    AiDebugTracer.trace(AiDebugTracer.Category.CHAT_GENERAL, logger,
                            "General chat skipped for %s (traffic result=%s).", sender.getName(), decision.result());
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
                String safeMsg = sanitizeForPublicBotChat(line.message());
                if (safeMsg == null || safeMsg.isBlank()) {
                    return;
                }

                broadcastBotMessage(liveBot, safeMsg);
                recordBotPublicChat(liveBot.getName(), safeMsg);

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
                AiDebugTracer.trace(AiDebugTracer.Category.CHAT_GENERAL, logger,
                        "Dispatched general reply bot=%s to=%s msg='%s'",
                        liveBot.getName(), sender.getName(), AiDebugTracer.truncate(safeMsg, 80));
            }, scheduledTicks);
        }
    }

    String buildGeneralChatSystemPrompt(String senderName, List<String> selectedBots,
                                        String detectedLang, String langHint,
                                        int minDelaySec, int maxDelaySec) {
        return promptBuilder.buildGeneralChatSystemPrompt(
                senderName, selectedBots, detectedLang, langHint, minDelaySec, maxDelaySec,
                formatLiveServerContext(), antiRepetitionMemory.getRecentGlobalLines(5));
    }

    String buildGeneralChatSystemPrompt(String senderName, List<String> selectedBots,
                                        AiLanguageService.LanguageResolution resolution, String langHint,
                                        int minDelaySec, int maxDelaySec) {
        return promptBuilder.buildGeneralChatSystemPrompt(
                senderName, selectedBots, resolution, langHint, minDelaySec, maxDelaySec,
                formatLiveServerContext(), antiRepetitionMemory.getRecentGlobalLines(5));
    }

    static String buildGeneralChatUserPrompt(String senderName, String combinedMessage) {
        return AiPromptBuilder.buildGeneralChatUserPrompt(senderName, combinedMessage);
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

    public void triggerAiToAiConversations() {
        if (!plugin.isEnabled() || aiConfig == null || !aiConfig.isEnabled()
                || !aiConfig.isAiToAiEnabled() || !aiConfig.isInActiveHours()) {
            AiDebugTracer.trace(AiDebugTracer.Category.CHAT_BOT2BOT, logger,
                    "Skipped trigger (disabled or outside active hours).");
            return;
        }

        List<String> eligible = collectEligibleOnlineBots(null);
        if (eligible.size() < 2) {
            AiDebugTracer.trace(AiDebugTracer.Category.CHAT_BOT2BOT, logger,
                    "Skipped trigger (only %d available non-busy bots).", eligible.size());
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

    public void processAiToAiInitiationAsync(Player botA, Player botB) {
        if (!plugin.isEnabled() || !isBotActive(botA) || !isBotActive(botB)) {
            return;
        }
        if (!aiConfig.isEnabled() || !aiConfig.isInActiveHours() || !aiConfig.isAiToAiEnabled()) {
            AiDebugTracer.trace(AiDebugTracer.Category.CHAT_BOT2BOT, logger,
                    "Skipped initiation (disabled or outside active hours).");
            return;
        }
        if (aiConfig.isAnswerInSameWorld() && !botA.getWorld().equals(botB.getWorld())) {
            AiDebugTracer.trace(AiDebugTracer.Category.CHAT_BOT2BOT, logger,
                    "Skipped initiation (%s and %s in different worlds).", botA.getName(), botB.getName());
            return;
        }

        String botAName = botA.getName();
        String botBName = botB.getName();
        if (botAName.equalsIgnoreCase(botBName)) {
            return;
        }

        List<String> pair = List.of(botAName, botBName);
        if (!acquireAiToAiGroup(pair)) {
            AiDebugTracer.trace(AiDebugTracer.Category.CHAT_BOT2BOT, logger,
                    "Skipped initiation (%s or %s already in an AI-to-AI dialogue).", botAName, botBName);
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
            AiLanguageService.LanguageResolution langResolution = resolveAmbientLanguageDetailed(snapshot);
            String targetLang = langResolution.language();
            AiDebugTracer.trace(AiDebugTracer.Category.LANG, logger,
                    "mode=CHAT_BOT2BOT bots=%s resolved targetLang=%s (confidence=%s)",
                    groupBots, targetLang, langResolution.confidence());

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
            final AiLanguageService.LanguageResolution finalLangResolution = langResolution;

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
                                    AiDebugTracer.trace(AiDebugTracer.Category.CHAT_BOT2BOT, logger,
                                            "Provider returned no valid dialogue lines for group %s.", groupBots);
                                    releaseAiToAiGroup(groupLower);
                                    return;
                                }
                                List<ScriptedLine> bounded = lines.size() > finalMaxLines
                                        ? lines.subList(0, finalMaxLines)
                                        : lines;
                                List<ScriptedLine> readyLines = prepareValidatedScriptedLines(
                                        bounded, finalLangResolution, AiDebugTracer.Category.CHAT_BOT2BOT);
                                if (readyLines.isEmpty()) {
                                    releaseAiToAiGroup(groupLower);
                                    return;
                                }
                                scheduleAiToAiPlayback(readyLines, groupLower, groupIndex);
                            })
                            .exceptionally(ex -> {
                                AiDebugTracer.trace(AiDebugTracer.Category.CHAT_BOT2BOT, logger,
                                        "Group %s generation failed: %s", groupBots, ex.getMessage());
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
                    AiDebugTracer.trace(AiDebugTracer.Category.CHAT_BOT2BOT, logger,
                            "Scheduled group %s lines=%d lang=%s topic='%s' status=%s",
                            groupBots, lineCount, targetLang, AiDebugTracer.truncate(topic, 50), decision.result());
                } else {
                    AiDebugTracer.trace(AiDebugTracer.Category.CHAT_BOT2BOT, logger,
                            "Skipped group %s (traffic result=%s).", groupBots, decision.result());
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
                    String safeMsg = sanitizeForPublicBotChat(line.message());
                    if (safeMsg == null || safeMsg.isBlank()) {
                        return;
                    }
                    broadcastBotMessage(liveBot, safeMsg);
                    recordBotPublicChat(liveBot.getName(), safeMsg);
                    AiDebugTracer.trace(AiDebugTracer.Category.CHAT_BOT2BOT, logger,
                            "Dispatched bot=%s msg='%s'", liveBot.getName(), AiDebugTracer.truncate(safeMsg, 80));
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

    List<ScriptedLine> prepareValidatedScriptedLines(List<ScriptedLine> rawLines,
                                                     String targetLang,
                                                     AiDebugTracer.Category category) {
        AiLanguageService.LanguageResolution resolution = (targetLang != null && !targetLang.isBlank())
                ? new AiLanguageService.LanguageResolution(targetLang, AiLanguageService.ResolutionConfidence.FIXED)
                : null;
        return prepareValidatedScriptedLines(rawLines, resolution, category);
    }

    List<ScriptedLine> prepareValidatedScriptedLines(List<ScriptedLine> rawLines,
                                                     AiLanguageService.LanguageResolution resolution,
                                                     AiDebugTracer.Category category) {
        if (rawLines == null || rawLines.isEmpty()) {
            return Collections.emptyList();
        }
        String targetLang = (resolution != null) ? resolution.language() : "";
        List<ScriptedLine> validated = new ArrayList<>(rawLines.size());
        for (ScriptedLine line : rawLines) {
            if (line == null || line.botName() == null || line.message() == null) {
                continue;
            }
            AiPersonalityManager.BotProfile profile = getExistingPersonaProfile(null, line.botName());
            String style = (profile != null) ? profile.speakingStyle() : "";

            AiOutputSanitizer.SanitizationResult san = outputSanitizer.sanitizeDetailed(
                    line.message(), aiConfig, line.botName(), style, false);
            if (!san.isAccepted()) {
                AiDebugTracer.trace(category, logger,
                        "Dropped scripted line bot=%s reason=%s raw='%s'",
                        line.botName(), san.dropReason(), AiDebugTracer.truncate(line.message(), 60));
                continue;
            }

            String enforced = enforceLanguageOnSanitized(
                    san.text(), resolution, line.botName(), style, false, category);
            String publicSafe = sanitizeForPublicBotChat(enforced);
            if (publicSafe == null || publicSafe.isBlank()) {
                continue;
            }

            AiAntiRepetitionMemory.CheckResult rep = antiRepetitionMemory.checkAndRecord(line.botName(), publicSafe);
            if (rep.repetitive()) {
                AiDebugTracer.trace(category, logger,
                        "Anti-repetition blocked scripted line bot=%s reason=%s matched='%s' candidate='%s'",
                        line.botName(), rep.reason(), AiDebugTracer.truncate(rep.matchedEntry(), 50),
                        AiDebugTracer.truncate(publicSafe, 50));
                continue;
            }

            AiDebugTracer.trace(category, logger,
                    "Accepted scripted line bot=%s targetLang=%s rawLen=%d finalLen=%d msg='%s'",
                    line.botName(), targetLang, line.message().length(), publicSafe.length(),
                    AiDebugTracer.truncate(publicSafe, 60));
            validated.add(new ScriptedLine(line.botName(), publicSafe, line.delaySeconds()));
        }
        return validated;
    }

    private String enforceLanguageOnSanitized(String sanitized, AiLanguageService.LanguageResolution resolution,
                                              String botName, String speakingStyle,
                                              boolean isHelpMode, AiDebugTracer.Category category) {
        if (sanitized == null || sanitized.isBlank()) {
            return null;
        }
        if (languageService == null || resolution == null || resolution.language().isBlank()) {
            return sanitized;
        }
        String ensured = languageService.ensureTargetLanguage(sanitized, resolution);
        if (ensured == null || ensured.isBlank()) {
            return sanitized;
        }
        if (!ensured.equals(sanitized)) {
            AiDebugTracer.trace(AiDebugTracer.Category.LANG, logger,
                    "mode=%s bot=%s enforced targetLang=%s '%s' -> '%s'",
                    category.name(), botName, resolution.language(),
                    AiDebugTracer.truncate(sanitized, 50), AiDebugTracer.truncate(ensured, 50));
            String reSanitized = outputSanitizer.sanitizeOutput(ensured, aiConfig, botName, speakingStyle, isHelpMode);
            return (reSanitized != null && !reSanitized.isBlank()) ? reSanitized : ensured;
        }
        return sanitized;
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
        return promptBuilder.buildAiToAiDirectorPrompt(
                participants, lineCount, targetLang, langHint, contextBlock,
                topic, minDelaySec, maxDelaySec, antiRepetitionMemory.getRecentGlobalLines(5));
    }

    String resolveAmbientLanguage(ServerContextTracker.ServerContextSnapshot snapshot) {
        return resolveAmbientLanguageDetailed(snapshot).language();
    }

    AiLanguageService.LanguageResolution resolveAmbientLanguageDetailed(ServerContextTracker.ServerContextSnapshot snapshot) {
        String recentContextLang = (snapshot != null && snapshot.inferredLanguage() != null)
                ? snapshot.inferredLanguage()
                : "";
        return languageService.resolveTargetLanguageDetailed("", recentContextLang);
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
            AiDebugTracer.trace(AiDebugTracer.Category.CHAT_PLAYER, logger,
                    "Skipped %s -> %s (different worlds: %s vs %s).",
                    sender.getName(), bot.getName(), sender.getWorld().getName(), bot.getWorld().getName());
            return false;
        }
        int maxDistance = aiConfig.getMaxHearingDistance();
        if (maxDistance > 0) {
            if (!sender.getWorld().equals(bot.getWorld())) {
                AiDebugTracer.trace(AiDebugTracer.Category.CHAT_PLAYER, logger,
                        "Skipped %s -> %s (different worlds for hearing distance).",
                        sender.getName(), bot.getName());
                return false;
            }
            Location senderLoc = sender.getLocation();
            Location botLoc = bot.getLocation();
            if (senderLoc.distanceSquared(botLoc) > ((long) maxDistance * maxDistance)) {
                AiDebugTracer.trace(AiDebugTracer.Category.CHAT_PLAYER, logger,
                        "Skipped %s -> %s (exceeded max-hearing-distance=%d).",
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
    // DELEGATED PARSING, CLASSIFICATION & LANGUAGE RESOLUTION
    // =========================================================================

    static List<ScriptedLine> parseScriptedDialogue(String raw, List<String> allowedBots, int minDelaySec, int maxDelaySec) {
        List<AiDialogueParser.DialogueLine> parsed = AiDialogueParser.parse(raw, allowedBots, minDelaySec, maxDelaySec);
        if (parsed.isEmpty()) {
            return Collections.emptyList();
        }
        List<ScriptedLine> mapped = new ArrayList<>(parsed.size());
        for (AiDialogueParser.DialogueLine line : parsed) {
            mapped.add(new ScriptedLine(line.botName(), line.message(), line.delaySeconds()));
        }
        return Collections.unmodifiableList(mapped);
    }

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

    String detectLanguage(String text) {
        return languageService.resolveTargetLanguage(text, "");
    }

    String resolveLanguage(String text) {
        return resolveLanguageDetailed(text).language();
    }

    AiLanguageService.LanguageResolution resolveLanguageDetailed(String text) {
        ServerContextTracker tracker = getContextTracker();
        ServerContextTracker.ServerContextSnapshot snapshot = (tracker != null) ? tracker.getSnapshot() : null;
        String recentContextLang = (snapshot != null && snapshot.inferredLanguage() != null)
                ? snapshot.inferredLanguage()
                : "";
        return languageService.resolveTargetLanguageDetailed(text, recentContextLang);
    }

    static String cleanBotMention(String message, String botName, String tagPrefix) {
        return AiOutputSanitizer.cleanBotMention(message, botName, tagPrefix);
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

    // =========================================================================
    // OUTPUT DISPATCH & SAFETY
    // =========================================================================

    void dispatchBotReply(Player sender, Player bot, String text, boolean isPrivateMsg, boolean isHelpMode) {
        AiDebugTracer.Category category = resolveChatCategory(isHelpMode, isPrivateMsg);
        if (isPrivateMsg) {
            boolean delivered = false;
            if (isCustomChatFormat()) {
                String formattedPm = formatColoredTemplate(aiConfig.getPmIncomingFormat(), bot.getName(), text);
                sender.sendMessage(formattedPm);
                delivered = true;
                AiDebugTracer.trace(category, logger, "Dispatched custom PM %s -> %s", bot.getName(), sender.getName());
            } else {
                String cmdPrefix = "msg " + sender.getName() + " ";
                String safePayload = sanitizeForPrivateBotCommand(text, Math.max(1, MAX_CHAT_LENGTH - cmdPrefix.length() - 1));
                if (safePayload != null && !safePayload.isEmpty()) {
                    boolean sent = dispatchNativePrivateMessage(sender, bot, cmdPrefix + safePayload, isHelpMode);
                    if (!sent) {
                        AiDebugTracer.trace(category, logger,
                                "Native /msg dispatch failed for %s -> %s; falling back to pmIncomingFormat.",
                                bot.getName(), sender.getName());
                        String formattedPm = formatColoredTemplate(aiConfig.getPmIncomingFormat(), bot.getName(), text);
                        sender.sendMessage(formattedPm);
                    } else {
                        AiDebugTracer.trace(category, logger, "Dispatched native /msg %s -> %s",
                                bot.getName(), sender.getName());
                    }
                    delivered = true;
                } else if (text != null && !text.isBlank()) {
                    AiDebugTracer.trace(category, logger,
                            "Native /msg payload empty after sanitization for %s -> %s; falling back to pmIncomingFormat.",
                            bot.getName(), sender.getName());
                    String formattedPm = formatColoredTemplate(aiConfig.getPmIncomingFormat(), bot.getName(), text);
                    sender.sendMessage(formattedPm);
                    delivered = true;
                }
            }
            if (delivered && sender.getUniqueId() != null) {
                BiConsumer<UUID, String> callback = this.pmReplyCallback;
                if (callback != null) {
                    callback.accept(sender.getUniqueId(), bot.getName());
                }
            }
            return;
        }

        if (isHelpMode && aiConfig.getAiHelpResponseFormat() != null && !aiConfig.getAiHelpResponseFormat().isBlank()) {
            String formattedHelp = formatColoredTemplate(aiConfig.getAiHelpResponseFormat(), bot.getName(), text);
            broadcastFormattedMessage(bot, formattedHelp);
            AiDebugTracer.trace(category, logger, "Dispatched formatted AI-Help reply from %s", bot.getName());
        } else {
            broadcastBotMessage(bot, text);
            AiDebugTracer.trace(category, logger, "Dispatched public chat reply from %s", bot.getName());
        }
    }

    private boolean dispatchNativePrivateMessage(Player sender, Player bot, String commandLine, boolean isHelpMode) {
        PermissionAttachment tempAtt = null;
        try {
            boolean essentialsEnabled = isEssentialsEnabled();
            boolean needsUrl = isHelpMode && essentialsEnabled && !bot.hasPermission("essentials.msg.url");
            boolean needsFormatPerms = essentialsEnabled && !bot.isOp()
                    && (!bot.hasPermission("essentials.msg.color") || !bot.hasPermission("essentials.msg.format"));
            if (!canBotUseMsgCommand(bot) || needsUrl || needsFormatPerms) {
                tempAtt = bot.addAttachment(plugin);
                if (tempAtt != null) {
                    tempAtt.setPermission("essentials.msg", true);
                    tempAtt.setPermission("essentials.msg.color", true);
                    tempAtt.setPermission("essentials.msg.format", true);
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
            AiDebugTracer.trace(resolveChatCategory(isHelpMode, true), logger,
                    "Native /msg performCommand threw for %s -> %s: %s",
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

    static String formatColoredTemplate(String rawTemplate, String botName, String message) {
        return AiOutputSanitizer.formatColoredTemplate(rawTemplate, botName, message);
    }

    private AiPersonalityManager.BotProfile getPersonaProfile(UUID uuid, String botName) {
        if (personalityManager == null) {
            return null;
        }
        return (uuid != null) ? personalityManager.getProfile(uuid, botName) : personalityManager.getProfile(botName);
    }

    private AiPersonalityManager.BotProfile getExistingPersonaProfile(UUID uuid, String botName) {
        if (personalityManager == null) {
            return null;
        }
        return personalityManager.getExistingProfileOrNull(uuid, botName);
    }

    private static AiDebugTracer.Category resolveChatCategory(boolean isHelpMode, boolean isPrivateMsg) {
        if (isHelpMode) {
            return AiDebugTracer.Category.CHAT_HELP;
        }
        return isPrivateMsg ? AiDebugTracer.Category.CHAT_PM : AiDebugTracer.Category.CHAT_PLAYER;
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
        return outputSanitizer.sanitizeScriptedMessage(rawMessage, aiConfig, null, null);
    }

    String sanitizeOutput(String response, boolean isHelpMode) {
        AiOutputSanitizer.SanitizationResult result = outputSanitizer.sanitizeDetailed(
                response, aiConfig, null, null, isHelpMode);
        if (!result.isAccepted()) {
            AiDebugTracer.trace(isHelpMode ? AiDebugTracer.Category.CHAT_HELP : AiDebugTracer.Category.CHAT_PLAYER,
                    logger, "sanitizeOutput dropped response: %s", result.dropReason());
        }
        return result.text();
    }

    static String sanitizeSingleLine(String text, int maxLength) {
        return AiOutputSanitizer.sanitizeSingleLine(text, maxLength);
    }

    static String stripSectionSigns(String text) {
        return AiOutputSanitizer.stripSectionSigns(text);
    }

    static String sanitizeForPublicBotChat(String text) {
        return AiOutputSanitizer.sanitizeForPublicBotChat(text);
    }

    static String sanitizeForPrivateBotCommand(String text, int maxLength) {
        return AiOutputSanitizer.sanitizeForPrivateBotCommand(text, maxLength);
    }

    void sendTimeoutMessage(Player sender, String botName, boolean isPrivateMsg, boolean isHelpMode) {
        if (isHelpMode) {
            return;
        }
        String rawTimeoutMsg = aiConfig.getTimeoutMessage();
        if (rawTimeoutMsg == null || rawTimeoutMsg.isBlank()) {
            AiDebugTracer.trace(resolveChatCategory(false, isPrivateMsg), logger,
                    "Skipping timeout fallback for %s -> %s (timeout-message is blank).",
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
