package org.phantam.fozminespoofcore.chat.ai;

import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.utils.ColorUtils;
import org.phantam.fozminespoofcore.utils.StringUtils;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Core processor for AI-driven chat interactions between players and simulated bots.
 * Features cross-lingual adaptation, thread-safe rate limiting, and command-safe output sanitization.
 */
public class AiChatProcessor {

    private static final int MAX_CHAT_LENGTH = 256;
    private static final long IN_FLIGHT_STALE_MS = 30_000L;
    private static final Pattern VIETNAMESE_DIACRITICS_PATTERN = Pattern.compile(
            "[àáạảãâầấậẩẫăằắặẳẵèéẹẻẽêềếệểễìíịỉĩòóọỏõôồốộổỗơờớợởỡùúụủũưừứựửữỳýỵỷỹđĐ]"
    );
    private static final Pattern CONTROL_CHARS_PATTERN = Pattern.compile("[\\p{Cntrl}]+");
    private static final Pattern MULTI_SPACE_PATTERN = Pattern.compile("\\s+");
    private static final Pattern TEMPLATE_PLACEHOLDER_PATTERN = Pattern.compile(
            "\\{bot}|\\{name}|%fakeplayer_name%|\\{message}|%fakeplayer_message%"
    );

    // Unambiguously Vietnamese unaccented words (excludes common English words such as "the", "do", "lag", "farm", "cave", "admin").
    private static final Set<String> VIETNAMESE_UNACCENTED_KEYWORDS = Set.of(
            "sao", "khong", "hok", "lam", "dau", "cho", "hoi", "huong",
            "giup", "minh", "tui", "trai", "quy", "mua", "tien", "xu",
            "lenh", "nao", "nhe", "nha", "nhi", "xin", "chao", "khoang",
            "cuop", "kham", "pha", "duoc", "nhieu", "vay", "chu", "nguoi",
            "choi", "cua", "kia", "luon", "chua", "biet", "khac", "khg", "ko"
    );

    private final FozmineSpoofCore plugin;
    private final AiConfig aiConfig;
    private final AiPersonalityManager personalityManager;
    private final AiProviderService providerService;
    private final BukkitTask cleanupTask;

    // Rate limiting tracking: Player UUID -> Deque of request epoch timestamps (synchronized per deque)
    private final Map<UUID, Deque<Long>> rateLimits = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastRateLimitWarnTime = new ConcurrentHashMap<>();

    // Millisecond-precision cooldowns
    private final Map<UUID, Long> playerCooldowns = new ConcurrentHashMap<>();
    private final Map<String, Long> botSenderCooldowns = new ConcurrentHashMap<>();
    // Prevents duplicate provider calls while a response for the same player/bot pair is pending: key -> startEpochMs.
    private final Map<String, Long> inFlightRequests = new ConcurrentHashMap<>();

    // Active multi-turn conversation sessions: Key format "PlayerUUID:botname"
    private final Map<String, ConversationSession> activeSessions = new ConcurrentHashMap<>();

    public record ConversationSession(
            UUID playerUuid,
            String botName,
            long startTime,
            long lastInteractionTime,
            int turnsCompleted,
            List<AiProviderService.ChatMessage> history
    ) {
        public ConversationSession withNewTurn(String userMsg, String botReply, long timestamp) {
            List<AiProviderService.ChatMessage> updated = new ArrayList<>(this.history);
            updated.add(new AiProviderService.ChatMessage("user", userMsg, timestamp));
            updated.add(new AiProviderService.ChatMessage("assistant", botReply, timestamp));
            return new ConversationSession(playerUuid, botName, startTime, timestamp, turnsCompleted + 1, updated);
        }
    }

    record DialogueTurn(String speakerName, String content, long timestamp) {}

    public AiChatProcessor(FozmineSpoofCore plugin, AiConfig aiConfig, AiPersonalityManager personalityManager) {
        this(plugin, aiConfig, personalityManager, new AiProviderService(plugin.getLogger()), true);
    }

    AiChatProcessor(FozmineSpoofCore plugin, AiConfig aiConfig, AiPersonalityManager personalityManager,
                    AiProviderService providerService, boolean startCleanupTask) {
        this.plugin = plugin;
        this.aiConfig = aiConfig;
        this.personalityManager = personalityManager;
        this.providerService = providerService;
        this.cleanupTask = startCleanupTask
                ? Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::cleanExpiredSessionsAndLimits, 1200L, 1200L)
                : null;
    }

    public void shutdown() {
        if (cleanupTask != null) {
            cleanupTask.cancel();
        }
        inFlightRequests.clear();
        activeSessions.clear();
        rateLimits.clear();
        playerCooldowns.clear();
        botSenderCooldowns.clear();
        lastRateLimitWarnTime.clear();
    }

    public void processPlayerToAiChatAsync(Player sender, Player bot, String rawMessage, boolean isHelpMode, boolean isPrivateMsg) {
        if (sender == null || bot == null || rawMessage == null || rawMessage.isBlank() || !plugin.isEnabled()) {
            return;
        }

        // 1. Operating status & length checks (thread-safe)
        if (!aiConfig.isEnabled() || !aiConfig.isInActiveHours()) {
            return;
        }
        if (rawMessage.length() > aiConfig.getMaxInputLength()) {
            return;
        }

        // 2. Blacklist verification (abort before touching Bukkit entity state or consuming quota)
        if (isInputBlocked(rawMessage, sender)) {
            return;
        }

        // 3. Spatial checks require main-thread access to World/Location.
        boolean needsSpatialCheck = !isHelpMode
                && (aiConfig.isAnswerInSameWorld() || aiConfig.getMaxHearingDistance() > 0);
        if (needsSpatialCheck && !Bukkit.isPrimaryThread()) {
            runOnMainThread(() -> evaluateAndDispatchPlayerChat(sender, bot, rawMessage, isHelpMode, isPrivateMsg, true));
            return;
        }

        evaluateAndDispatchPlayerChat(sender, bot, rawMessage, isHelpMode, isPrivateMsg, needsSpatialCheck);
    }

    private void evaluateAndDispatchPlayerChat(Player sender, Player bot, String rawMessage,
                                               boolean isHelpMode, boolean isPrivateMsg, boolean checkSpatial) {
        if (!plugin.isEnabled() || !sender.isOnline() || !isBotActive(bot)) {
            return;
        }

        long now = System.currentTimeMillis();
        String botName = bot.getName();
        String botNameLower = botName.toLowerCase(Locale.ROOT);
        UUID senderUuid = sender.getUniqueId();
        String sessionKey = senderUuid + ":" + botNameLower;

        DebugLogger.log(plugin.getLogger(), "AiChatProcessor: Evaluating chat from %s to %s (PM=%b, Help=%b)",
                sender.getName(), botName, isPrivateMsg, isHelpMode);

        // 4. Spatial boundaries (only evaluated on main thread)
        if (checkSpatial) {
            if (aiConfig.isAnswerInSameWorld() && !sender.getWorld().equals(bot.getWorld())) {
                return;
            }
            int maxDistance = aiConfig.getMaxHearingDistance();
            if (maxDistance > 0) {
                if (!sender.getWorld().equals(bot.getWorld())) {
                    return;
                }
                Location senderLoc = sender.getLocation();
                Location botLoc = bot.getLocation();
                if (senderLoc.distanceSquared(botLoc) > ((long) maxDistance * maxDistance)) {
                    return;
                }
            }
        }

        // 5. Cooldown checks (before rate-limit token consumption)
        if (!isHelpMode) {
            Long botNextAvailable = botSenderCooldowns.get(botNameLower);
            if (botNextAvailable != null && now < botNextAvailable) {
                return;
            }

            Long playerNextAvailable = playerCooldowns.get(senderUuid);
            if (playerNextAvailable != null && now < playerNextAvailable) {
                return;
            }
        }

        // 6. Session & probability checks (before rate-limit token consumption & in-flight lock)
        ConversationSession existing = activeSessions.get(sessionKey);
        boolean isExistingSession = (existing != null && (now - existing.lastInteractionTime()) <= aiConfig.getConversationExpiryMs());
        ConversationSession session;

        if (isExistingSession) {
            if (existing.turnsCompleted() >= aiConfig.getMaxResponsesPerSession()) {
                if (isHelpMode) {
                    // Roll over into a fresh help session instead of silently dropping support queries.
                    session = new ConversationSession(senderUuid, botNameLower, now, now, 0, new ArrayList<>());
                } else {
                    activeSessions.remove(sessionKey);
                    return;
                }
            } else {
                session = existing;
            }
        } else {
            if (isHelpMode) {
                double helpChance = aiConfig.getAiHelpResponseChance();
                if (helpChance <= 0.0 || (helpChance < 1.0 && ThreadLocalRandom.current().nextDouble() > helpChance)) {
                    return;
                }
            } else if (!isPrivateMsg) {
                double playerChance = aiConfig.getPlayerToAiChance();
                if (playerChance <= 0.0 || (playerChance < 1.0 && ThreadLocalRandom.current().nextDouble() > playerChance)) {
                    return;
                }
            }
            session = new ConversationSession(senderUuid, botNameLower, now, now, 0, new ArrayList<>());
        }

        // 7. Acquire in-flight lock AFTER all early-return checks
        if (inFlightRequests.putIfAbsent(sessionKey, now) != null) {
            return;
        }

        boolean dispatched = false;
        try {
            // 8. Rate-limit verification LAST (atomic, only when a provider call is actually about to happen)
            if (!checkRateLimit(sender)) {
                handleRateLimit(sender);
                return;
            }

            if (!isHelpMode && aiConfig.isCloseOnNewPlayerMention()) {
                String suffix = ":" + botNameLower;
                activeSessions.keySet().removeIf(k -> k.endsWith(suffix) && !k.equals(sessionKey));
            }

            activeSessions.put(sessionKey, session);

            if (!isHelpMode) {
                playerCooldowns.put(senderUuid, now + aiConfig.getCooldownReceiverMs());
                botSenderCooldowns.put(botNameLower, now + aiConfig.getCooldownSenderMs());
            }

            // 9. Clean up user query by removing bot tag prefix for purer LLM intent understanding
            String cleanedUserPrompt = cleanBotMention(rawMessage, botName, aiConfig.getAiHelpTagPrefix());

            // 10. Multi-language detection & dynamic prompt construction
            String detectedLang = detectLanguage(cleanedUserPrompt);
            String langHint = aiConfig.getLanguageHint(detectedLang);
            var profile = personalityManager.getProfile(botName);

            String systemPrompt;
            if (isHelpMode) {
                String helpTemplate = aiConfig.getAiHelpServerPrompt() != null ? aiConfig.getAiHelpServerPrompt() : "";
                systemPrompt = helpTemplate
                        .replace("{listener}", botName)
                        .replace("{sender}", sender.getName())
                        .replace("{server.knowledge-base}", aiConfig.getFormattedServerKnowledgeBase())
                        .replace("{language_hint}", langHint)
                        .replace("{default_language}", detectedLang);
            } else {
                String ruleTemplate = aiConfig.getSystemRule() != null ? aiConfig.getSystemRule() : "";
                systemPrompt = ruleTemplate
                        .replace("{listener}", botName)
                        .replace("{sender}", sender.getName())
                        .replace("{personality}", profile.personality())
                        .replace("{speaking_style}", profile.speakingStyle())
                        .replace("{description}", profile.currentSituation())
                        .replace("{language_hint}", langHint)
                        .replace("{default_language}", detectedLang);
            }

            List<AiProviderService.ChatMessage> history = getCompressedHistory(session);
            final ConversationSession currentSession = session;

            // 11. Fetch completion from AI Provider
            providerService.fetchAiResponseAsync(aiConfig, systemPrompt, history, cleanedUserPrompt)
                    .thenAccept(response -> {
                        if (response == null || response.isBlank()) {
                            sendTimeoutMessage(sender, bot, isPrivateMsg, isHelpMode);
                            return;
                        }

                        String sanitized = sanitizeOutput(response, isHelpMode);
                        if (sanitized == null || sanitized.isBlank()) {
                            sendTimeoutMessage(sender, bot, isPrivateMsg, isHelpMode);
                            return;
                        }

                        activeSessions.put(sessionKey, currentSession.withNewTurn(cleanedUserPrompt, sanitized, System.currentTimeMillis()));

                        long delayTicks = calculateTypingDelayTicks(sanitized);

                        runLaterOnMainThread(() -> {
                            if (!sender.isOnline() || !isBotActive(bot)) {
                                return;
                            }
                            dispatchBotReply(sender, bot, sanitized, isPrivateMsg, isHelpMode);
                        }, delayTicks);
                    })
                    .exceptionally(ex -> {
                        DebugLogger.log(plugin.getLogger(), "AiChatProcessor: AI completion failed for %s: %s", botName, ex.getMessage());
                        sendTimeoutMessage(sender, bot, isPrivateMsg, isHelpMode);
                        return null;
                    })
                    .whenComplete((ignored, error) -> inFlightRequests.remove(sessionKey));

            dispatched = true;
        } finally {
            if (!dispatched) {
                inFlightRequests.remove(sessionKey);
            }
        }
    }

    /**
     * Advanced language detection supporting accented and unambiguously Vietnamese unaccented keywords.
     */
    String detectLanguage(String text) {
        String mode = aiConfig.getLangMode();
        if (!"auto".equalsIgnoreCase(mode) || text == null || text.isBlank()) {
            return aiConfig.getDefaultLanguage();
        }

        // 1. Check for standard Vietnamese diacritics
        if (VIETNAMESE_DIACRITICS_PATTERN.matcher(text).find()) {
            return "vi";
        }

        // 2. Check for unambiguous unaccented Vietnamese keywords/slang
        String cleaned = StringUtils.cleanMessage(text);
        if (cleaned.isEmpty()) {
            return aiConfig.getDefaultLanguage();
        }
        String[] words = cleaned.split("\\s+");

        for (String word : words) {
            if (VIETNAMESE_UNACCENTED_KEYWORDS.contains(word.toLowerCase(Locale.ROOT))) {
                return "vi";
            }
        }

        return aiConfig.getDefaultLanguage();
    }

    /**
     * Cleans bot tag mentions from the input query without corrupting unrelated words.
     */
    static String cleanBotMention(String message, String botName, String tagPrefix) {
        if (message == null) return "";
        if (botName == null || botName.isBlank()) return message.trim();

        String cleaned = message;
        if (tagPrefix != null && !tagPrefix.isEmpty()) {
            cleaned = cleaned.replaceAll(
                    "(?i)(?:^|(?<=\\s))" + Pattern.quote(tagPrefix + botName) + "(?![a-zA-Z0-9_])",
                    ""
            );
        }
        cleaned = cleaned.replaceAll("(?i)\\b" + Pattern.quote(botName) + "\\b", "");
        cleaned = MULTI_SPACE_PATTERN.matcher(cleaned).replaceAll(" ").trim();
        return cleaned.isEmpty() ? message.trim() : cleaned;
    }

    private List<AiProviderService.ChatMessage> getCompressedHistory(ConversationSession session) {
        if (session == null || session.history().isEmpty()) {
            return Collections.emptyList();
        }
        int maxHistoryMessages = Math.max(2, aiConfig.getMaxResponsesPerSession() * 2);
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

    private boolean checkRateLimit(Player sender) {
        int maxPerMin = aiConfig.getRateLimitMaxPerMin();
        if (maxPerMin <= 0) {
            return false;
        }
        long now = System.currentTimeMillis();
        UUID uuid = sender.getUniqueId();
        Deque<Long> timestamps = rateLimits.computeIfAbsent(uuid, k -> new ArrayDeque<>());
        synchronized (timestamps) {
            while (!timestamps.isEmpty() && now - timestamps.peekFirst() > 60_000L) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= maxPerMin) {
                return false;
            }
            timestamps.addLast(now);
            return true;
        }
    }

    // =========================================================================
    // AI-TO-AI AUTONOMOUS CONVERSATION SUBSYSTEM
    // =========================================================================

    /**
     * Initiates an autonomous public conversation between two simulated fake players (Turn 1).
     */
    public void processAiToAiInitiationAsync(Player botA, Player botB) {
        if (!plugin.isEnabled() || !isBotActive(botA) || !isBotActive(botB)) {
            return;
        }

        if (!aiConfig.isEnabled() || !aiConfig.isInActiveHours() || !aiConfig.isAiToAiEnabled()) {
            return;
        }

        if (aiConfig.isAnswerInSameWorld() && !botA.getWorld().equals(botB.getWorld())) {
            return;
        }

        var profileA = personalityManager.getProfile(botA.getName());
        String lang = aiConfig.getDefaultLanguage();

        String promptTemplate = aiConfig.getAiToAiInitiationPrompt();
        if (promptTemplate == null || promptTemplate.isBlank()) {
            promptTemplate = "[CONTEXT & ROLE] You are a real human Minecraft player named {listener} on a multiplayer server talking to {selectedTarget}.\n" +
                    "[PERSONALITY VIBE] {personality}\n" +
                    "[SPEAKING STYLE] {speaking_style}\n" +
                    "[SITUATION] {description}\n" +
                    "[TASK] Start a very short, natural in-game chat message to {selectedTarget} in language: {default_language}.\n" +
                    "[TOPIC POOL] Mining, diamonds, building, mob fighting, farming, exploring, crafting.\n" +
                    "[CONSTRAINTS] Maximum 5 words. Casual gamer style. No robotic tone.";
        }

        String systemPrompt = promptTemplate
                .replace("{listener}", botA.getName())
                .replace("{selectedTarget}", botB.getName())
                .replace("{personality}", profileA.personality())
                .replace("{speaking_style}", profileA.speakingStyle())
                .replace("{description}", profileA.currentSituation())
                .replace("{default_language}", lang)
                .replace("{language_hint}", aiConfig.getLanguageHint(lang));

        // Ephemeral speaker-tagged dialogue history (no synthetic seed stored).
        List<DialogueTurn> dialogueTurns = new ArrayList<>();
        String seedInput = "Start a short casual chat message to " + botB.getName();

        providerService.fetchAiResponseAsync(aiConfig, systemPrompt, Collections.emptyList(), seedInput)
                .thenAccept(response -> {
                    if (response == null || response.isBlank()) return;

                    String sanitized = sanitizeOutput(response, false);
                    if (sanitized == null || sanitized.isBlank()) return;

                    dialogueTurns.add(new DialogueTurn(botA.getName(), sanitized, System.currentTimeMillis()));

                    long delayTicks = calculateTypingDelayTicks(sanitized);

                    runLaterOnMainThread(() -> {
                        if (!isBotActive(botA) || !isBotActive(botB)) return;

                        broadcastBotMessage(botA, sanitized);
                        DebugLogger.log(plugin.getLogger(), "AiToAi [Turn 1]: %s initiated to %s: '%s'",
                                botA.getName(), botB.getName(), sanitized);

                        // Turn 2: Bot B responds with configured probability
                        double responseChance = aiConfig.getAiToAiResponseChance();
                        if (responseChance > 0.0 && (responseChance >= 1.0 || ThreadLocalRandom.current().nextDouble() <= responseChance)) {
                            long responseDelay = delayTicks + ThreadLocalRandom.current().nextLong(30L, 70L);
                            runLaterOnMainThread(() ->
                                    processAiToAiResponseAsync(botB, botA, sanitized, dialogueTurns, 2), responseDelay);
                        }
                    }, delayTicks);
                })
                .exceptionally(ex -> {
                    DebugLogger.log(plugin.getLogger(), "AiToAi: Initiation failed between %s and %s: %s",
                            botA.getName(), botB.getName(), ex.getMessage());
                    return null;
                });
    }

    /**
     * Handles sequential turns in an autonomous bot-to-bot dialogue (Turn 2 and Turn 3).
     */
    private void processAiToAiResponseAsync(Player responder, Player recipient, String incomingMsg,
                                            List<DialogueTurn> dialogueTurns, int currentTurn) {
        if (!plugin.isEnabled() || !isBotActive(responder) || !isBotActive(recipient)) {
            return;
        }

        if (!aiConfig.isEnabled() || !aiConfig.isInActiveHours()) {
            return;
        }

        var profile = personalityManager.getProfile(responder.getName());
        String lang = detectLanguage(incomingMsg);

        String ruleTemplate = aiConfig.getSystemRule() != null ? aiConfig.getSystemRule() : "";
        String systemPrompt = ruleTemplate
                .replace("{listener}", responder.getName())
                .replace("{sender}", recipient.getName())
                .replace("{personality}", profile.personality())
                .replace("{speaking_style}", profile.speakingStyle())
                .replace("{description}", profile.currentSituation())
                .replace("{language_hint}", aiConfig.getLanguageHint(lang))
                .replace("{default_language}", lang);

        List<AiProviderService.ChatMessage> mappedHistory = buildAiToAiHistory(dialogueTurns, responder.getName());

        providerService.fetchAiResponseAsync(aiConfig, systemPrompt, mappedHistory, incomingMsg)
                .thenAccept(response -> {
                    if (response == null || response.isBlank()) return;

                    String sanitized = sanitizeOutput(response, false);
                    if (sanitized == null || sanitized.isBlank()) return;

                    dialogueTurns.add(new DialogueTurn(responder.getName(), sanitized, System.currentTimeMillis()));

                    long delayTicks = calculateTypingDelayTicks(sanitized);

                    runLaterOnMainThread(() -> {
                        if (!isBotActive(responder) || !isBotActive(recipient)) return;

                        broadcastBotMessage(responder, sanitized);
                        DebugLogger.log(plugin.getLogger(), "AiToAi [Turn %d]: %s replied to %s: '%s'",
                                currentTurn, responder.getName(), recipient.getName(), sanitized);

                        // Turn 3: Optional organic reaction / closure from the original initiator (35% chance)
                        if (currentTurn == 2 && ThreadLocalRandom.current().nextDouble() <= 0.35) {
                            long followUpDelay = delayTicks + ThreadLocalRandom.current().nextLong(30L, 60L);
                            runLaterOnMainThread(() ->
                                    processAiToAiResponseAsync(recipient, responder, sanitized, dialogueTurns, 3), followUpDelay);
                        }
                    }, delayTicks);
                })
                .exceptionally(ex -> {
                    DebugLogger.log(plugin.getLogger(), "AiToAi: Turn %d failed for %s: %s",
                            currentTurn, responder.getName(), ex.getMessage());
                    return null;
                });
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

    private void dispatchBotReply(Player sender, Player bot, String text, boolean isPrivateMsg, boolean isHelpMode) {
        if (isPrivateMsg) {
            if ("custom".equalsIgnoreCase(aiConfig.getChatFormatMethod())) {
                String formattedPm = formatColoredTemplate(aiConfig.getPmIncomingFormat(), bot.getName(), text);
                sender.sendMessage(formattedPm);
            } else {
                String prefix = "/msg " + sender.getName() + " ";
                String safePayload = sanitizeSingleLine(text, Math.max(1, MAX_CHAT_LENGTH - prefix.length()));
                if (safePayload != null && !safePayload.isEmpty()) {
                    bot.chat(prefix + safePayload);
                }
            }
            DebugLogger.log(plugin.getLogger(), "AiChatProcessor: Dispatched PM reply from %s to %s", bot.getName(), sender.getName());
            return;
        }

        if (isHelpMode && aiConfig.getAiHelpResponseFormat() != null && !aiConfig.getAiHelpResponseFormat().isBlank()) {
            String formattedHelp = formatColoredTemplate(aiConfig.getAiHelpResponseFormat(), bot.getName(), text);
            plugin.getBridge().broadcastNMSChat(bot, formattedHelp);
        } else {
            broadcastBotMessage(bot, text);
        }
        DebugLogger.log(plugin.getLogger(), "AiChatProcessor: Dispatched public chat response from %s", bot.getName());
    }

    /**
     * Unified public message dispatcher ensuring identical formatting and command-safe chat dispatch.
     */
    private void broadcastBotMessage(Player bot, String text) {
        if ("custom".equalsIgnoreCase(aiConfig.getChatFormatMethod())) {
            String formatted = formatColoredTemplate(aiConfig.getChatFormat(), bot.getName(), text);
            plugin.getBridge().broadcastNMSChat(bot, formatted);
        } else if (plugin.getConfigManager().isMessageFormatEnable()) {
            String formatted = formatColoredTemplate(plugin.getConfigManager().getChatFormat(), bot.getName(), text);
            plugin.getBridge().broadcastNMSChat(bot, formatted);
        } else {
            String safeChat = sanitizeForPublicBotChat(text);
            if (safeChat != null && !safeChat.isEmpty()) {
                bot.chat(safeChat);
            }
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
                default -> safeMsg;
            };
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private boolean isBotActive(Player bot) {
        return bot != null && bot.isOnline() && plugin.getFakePlayerManager().isBotOnline(bot.getName());
    }

    private void handleRateLimit(Player sender) {
        long now = System.currentTimeMillis();
        UUID uuid = sender.getUniqueId();

        Long lastWarn = lastRateLimitWarnTime.get(uuid);
        if (lastWarn != null && now - lastWarn < 5000L) {
            return;
        }
        lastRateLimitWarnTime.put(uuid, now);

        if (aiConfig.isRateLimitWarnEnabled()) {
            String rawMsg = aiConfig.getRateLimitWarnMessage();
            String msg = (rawMsg != null ? rawMsg : "&cSlow down!").replace("{time}", "60");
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

    String sanitizeOutput(String response, boolean isHelpMode) {
        if (response == null) return null;
        String result = sanitizeSingleLine(response, MAX_CHAT_LENGTH);
        if (result == null || result.isEmpty()) return null;

        if (aiConfig.isBlockCodeBlocks() && (result.contains("```") || result.contains("{") || result.contains("}"))) {
            return null;
        }

        String lower = result.toLowerCase(Locale.ROOT);
        List<String> sensitiveWords = aiConfig.getBlockSensitiveWords();
        if (sensitiveWords != null) {
            for (String sens : sensitiveWords) {
                if (sens == null || sens.isBlank()) continue;
                String pattern = "\\b" + Pattern.quote(sens.toLowerCase(Locale.ROOT)) + "\\b";
                if (Pattern.compile(pattern).matcher(lower).find()) {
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
        return (result == null || result.isEmpty()) ? null : result;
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

    /**
     * Strips leading '/' characters and control chars before invoking Player.chat() for public chat,
     * preventing LLM prompt-injection outputs from executing server commands as the fake player.
     */
    static String sanitizeForPublicBotChat(String text) {
        String singleLine = sanitizeSingleLine(text, MAX_CHAT_LENGTH);
        if (singleLine == null || singleLine.isEmpty()) {
            return null;
        }
        String stripped = singleLine.replaceFirst("^/+", "").trim();
        return stripped.isEmpty() ? null : stripped;
    }

    private void sendTimeoutMessage(Player sender, Player bot, boolean isPrivateMsg, boolean isHelpMode) {
        runOnMainThread(() -> {
            if (!sender.isOnline() || !isBotActive(bot)) {
                return;
            }
            String msg = sanitizeSingleLine(aiConfig.getTimeoutMessage(), MAX_CHAT_LENGTH);
            if (msg == null || msg.isBlank()) return;
            dispatchBotReply(sender, bot, msg, isPrivateMsg, isHelpMode);
        });
    }

    private void runOnMainThread(Runnable task) {
        if (!plugin.isEnabled()) return;
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    private void runLaterOnMainThread(Runnable task, long delayTicks) {
        if (!plugin.isEnabled()) return;
        Bukkit.getScheduler().runTaskLater(plugin, task, Math.max(1L, delayTicks));
    }

    private void cleanExpiredSessionsAndLimits() {
        long now = System.currentTimeMillis();
        long expiryMs = aiConfig.getConversationExpiryMs();

        activeSessions.entrySet().removeIf(entry -> (now - entry.getValue().lastInteractionTime()) > expiryMs);
        playerCooldowns.entrySet().removeIf(entry -> now > entry.getValue());
        botSenderCooldowns.entrySet().removeIf(entry -> now > entry.getValue());
        lastRateLimitWarnTime.entrySet().removeIf(entry -> now - entry.getValue() > 60_000L);
        inFlightRequests.entrySet().removeIf(entry -> (now - entry.getValue()) > IN_FLIGHT_STALE_MS);

        for (UUID uuid : rateLimits.keySet()) {
            rateLimits.computeIfPresent(uuid, (k, queue) -> {
                synchronized (queue) {
                    while (!queue.isEmpty() && now - queue.peekFirst() > 60_000L) {
                        queue.pollFirst();
                    }
                    return queue.isEmpty() ? null : queue;
                }
            });
        }
    }
}
