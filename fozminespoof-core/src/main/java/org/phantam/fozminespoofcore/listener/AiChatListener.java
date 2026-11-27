package org.phantam.fozminespoofcore.listener;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.chat.BotSelector;
import org.phantam.fozminespoofcore.chat.ai.AiChatProcessor;
import org.phantam.fozminespoofcore.chat.ai.ServerContextTracker;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.utils.StringUtils;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Listens for public chat events to record live context and route messages across:
 * (1) dedicated AI Help Bot queries, (2) explicit/fuzzy bot mentions, (3) active multi-turn follow-ups,
 * and (4) open/general public chat reactions. Runs at MONITOR priority so cancelled/muted chat never triggers AI.
 */
public class AiChatListener implements Listener {

    private static final Pattern EMAIL_OR_URL_PATTERN = Pattern.compile(
            "(?i)(?:https?://\\S+|\\bwww\\.\\S+|\\S+@\\S+\\.\\S+)"
    );
    private static final Pattern NON_TOKEN_PRESERVE_UNDERSCORE = Pattern.compile("[^\\p{L}\\p{N}_\\s]");
    private static final Pattern MULTI_SPACE_PATTERN = Pattern.compile("\\s+");

    // Broadcast/open-chat phrases addressed to the whole server rather than a single active-session bot.
    private static final List<String> GENERAL_BROADCAST_PHRASES = List.of(
            "moi nguoi", "anh em", "cac ban", "ca nha", "ai biet", "co ai", "ai co",
            "ai di", "ai ban", "ai mua", "ai trade", "ai giup", "cho hoi", "xin hoi"
    );

    private static final Set<String> GENERAL_BROADCAST_TOKENS = Set.of(
            "everyone", "everybody", "anyone", "anybody", "folks", "guys", "yall", "all",
            "ae", "mng", "mn"
    );

    enum ChatRoute {
        HELP_BOT,
        DIRECT_MENTION,
        ACTIVE_SESSION,
        GENERAL_CHAT,
        NONE
    }

    private final FozmineSpoofCore plugin;
    private final AiConfig aiConfig;
    private final AiChatProcessor aiProcessor;
    @SuppressWarnings("unused")
    private final BotSelector botSelector;

    public AiChatListener(FozmineSpoofCore plugin, AiConfig aiConfig, AiChatProcessor aiProcessor, BotSelector botSelector) {
        this.plugin = plugin;
        this.aiConfig = aiConfig;
        this.aiProcessor = aiProcessor;
        this.botSelector = botSelector;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerChat(AsyncPlayerChatEvent event) {
        if (!plugin.isEnabled() || aiConfig == null) {
            return;
        }

        Player sender = event.getPlayer();
        if (sender == null || isBotSender(sender)) {
            return;
        }

        String rawMessage = event.getMessage();
        if (rawMessage == null || rawMessage.isBlank()) {
            return;
        }

        // Always feed real player chat into the live ServerContextTracker ring buffer.
        ServerContextTracker contextTracker = plugin.getServerContextTracker();
        if (contextTracker != null) {
            contextTracker.recordChat(sender.getName(), false, rawMessage);
        }

        String helpBotName = aiConfig.getAiHelpBotName();
        String tagPrefix = (aiConfig.getAiHelpTagPrefix() != null) ? aiConfig.getAiHelpTagPrefix() : "@";
        boolean helpConfigured = aiConfig.isAiHelpEnabled() && helpBotName != null && !helpBotName.isBlank();

        if (!aiConfig.isEnabled() || aiProcessor == null) {
            if (helpConfigured && isBotMentioned(rawMessage, helpBotName, tagPrefix)) {
                DebugLogger.log(plugin.getLogger(),
                        "AiChatListener: Ignored mention of AI Help Bot '%s' from %s because chat-system.mode is not 'ai' (or chat-system is disabled).",
                        helpBotName, sender.getName());
            }
            return;
        }

        // 1. Evaluate dedicated AI Help Bot mentions
        if (helpConfigured && isBotMentioned(rawMessage, helpBotName, tagPrefix)) {
            Player helpBot = (plugin.getFakePlayerManager() != null)
                    ? plugin.getFakePlayerManager().getOnlineBotEntity(helpBotName) : null;
            if (helpBot != null && helpBot.isOnline()) {
                DebugLogger.log(plugin.getLogger(), "AiChatListener: Player %s queried AI Help Bot %s",
                        sender.getName(), helpBot.getName());
                aiProcessor.processPlayerToAiChatAsync(sender, helpBot, rawMessage, true, false);
            } else {
                plugin.getLogger().warning("[AiChatListener] Player " + sender.getName()
                        + " mentioned AI Help Bot '" + helpBotName
                        + "', but the helper bot is not online.");
            }
            // Do not fall through to fuzzy player-to-ai matching when the help bot was explicitly addressed.
            return;
        }

        // 2. Evaluate organic Player-to-AI mentions across ALL online bots (thread-safe snapshot)
        if (!aiConfig.isPlayerToAiEnabled()) {
            DebugLogger.logFine(plugin.getLogger(), "AiChatListener: player-to-ai is disabled; skipping message from %s.",
                    sender.getName());
            return;
        }

        if (plugin.getFakePlayerManager() == null) {
            return;
        }

        Collection<FakePlayerData> onlineBotsData = plugin.getFakePlayerManager().getOnlineBotsData();
        if (onlineBotsData == null || onlineBotsData.isEmpty()) {
            DebugLogger.logFine(plugin.getLogger(), "AiChatListener: no online bots available for %s.", sender.getName());
            return;
        }

        Player bestMatchedBot = null;
        double highestScore = 0.0;
        double threshold = aiConfig.getNameSimilarityThreshold();

        for (FakePlayerData botData : onlineBotsData) {
            if (botData == null || botData.getName() == null || botData.getName().isBlank()) {
                continue;
            }
            String botName = botData.getName();
            if (helpConfigured && botName.equalsIgnoreCase(helpBotName)) {
                continue;
            }

            Player bot = plugin.getFakePlayerManager().getOnlineBotEntity(botName);
            if (bot == null || !bot.isOnline()) {
                continue;
            }

            double score = getMentionScore(rawMessage, botName);
            if (score >= threshold && score > highestScore) {
                highestScore = score;
                bestMatchedBot = bot;
                if (highestScore >= 1.0) {
                    break;
                }
            }
        }

        if (bestMatchedBot != null) {
            DebugLogger.log(plugin.getLogger(), "AiChatListener: Player %s mentioned %s (Score: %.2f)",
                    sender.getName(), bestMatchedBot.getName(), highestScore);
            aiProcessor.processPlayerToAiChatAsync(sender, bestMatchedBot, rawMessage, false, false);
            return;
        }

        // 3. Continue an active multi-turn conversation unless the player is broadcasting to everyone
        if (!isGeneralBroadcastMessage(rawMessage)) {
            String activeSessionBotName = aiProcessor.findActiveSessionBotForPlayer(sender.getUniqueId());
            if (activeSessionBotName != null) {
                Player activeBot = plugin.getFakePlayerManager().getOnlineBotEntity(activeSessionBotName);
                if (activeBot != null && activeBot.isOnline()) {
                    DebugLogger.log(plugin.getLogger(), "AiChatListener: Continuing active AI session for %s with %s",
                            sender.getName(), activeBot.getName());
                    aiProcessor.processPlayerToAiChatAsync(sender, activeBot, rawMessage, false, false);
                    return;
                }
            }
        }

        // 4. Open / general public chat (e.g., "hôm nay mọi người thế nào", "sao để mua rank")
        aiProcessor.processGeneralPlayerChatAsync(sender, rawMessage);
    }

    private boolean isBotSender(Player sender) {
        return (plugin.getBridge() != null && plugin.getBridge().isFakePlayer(sender.getUniqueId()))
                || sender.hasMetadata("NPC")
                || (plugin.getFakePlayerManager() != null && plugin.getFakePlayerManager().isBotOnline(sender.getName()));
    }

    /**
     * Classifies routing priority for pure-JVM testing and clear decision boundaries:
     * HELP_BOT > DIRECT_MENTION > ACTIVE_SESSION (when not general broadcast) > GENERAL_CHAT.
     */
    static ChatRoute classifyRoute(String rawMessage, boolean helpConfigured, String helpBotName, String tagPrefix,
                                   boolean hasDirectBotMatch, boolean hasActiveSessionBot, boolean generalChatEnabled) {
        if (rawMessage == null || rawMessage.isBlank()) {
            return ChatRoute.NONE;
        }
        if (helpConfigured && isBotMentioned(rawMessage, helpBotName, tagPrefix)) {
            return ChatRoute.HELP_BOT;
        }
        if (hasDirectBotMatch) {
            return ChatRoute.DIRECT_MENTION;
        }
        if (hasActiveSessionBot && !isGeneralBroadcastMessage(rawMessage)) {
            return ChatRoute.ACTIVE_SESSION;
        }
        return generalChatEnabled ? ChatRoute.GENERAL_CHAT : ChatRoute.NONE;
    }

    /**
     * Returns {@code true} when a message addresses the server at large (e.g. "mọi người", "everyone",
     * "ae", "ai biết", "anyone") so it routes to open general chat rather than an old 1-on-1 session.
     */
    static boolean isGeneralBroadcastMessage(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        String cleaned = StringUtils.cleanMessage(message);
        if (cleaned.isEmpty()) {
            return false;
        }
        String padded = " " + cleaned + " ";
        for (String phrase : GENERAL_BROADCAST_PHRASES) {
            if (padded.contains(" " + phrase + " ")) {
                return true;
            }
        }
        for (String token : cleaned.split("\\s+")) {
            if (GENERAL_BROADCAST_TOKENS.contains(token)) {
                return true;
            }
        }
        return false;
    }

    static boolean isBotMentioned(String message, String botName, String tagPrefix) {
        if (message == null || message.isBlank() || botName == null || botName.isBlank()) {
            return false;
        }
        String lowerMsg = message.toLowerCase(Locale.ROOT);
        String lowerBot = botName.toLowerCase(Locale.ROOT);

        if (tagPrefix != null && !tagPrefix.isEmpty()) {
            String lowerPrefix = tagPrefix.toLowerCase(Locale.ROOT);
            Pattern tagPattern = Pattern.compile(
                    "(?:^|\\s)" + Pattern.quote(lowerPrefix + lowerBot) + "(?![a-zA-Z0-9_./\\\\-])",
                    Pattern.CASE_INSENSITIVE
            );
            if (tagPattern.matcher(lowerMsg).find()) {
                return true;
            }
        }

        // Reject email/URL segments such as "foo@FozmineBot.com" or "https://FozmineBot.net"
        return Pattern.compile(
                        "(?<![a-zA-Z0-9_@./\\\\-])" + Pattern.quote(lowerBot) + "(?![a-zA-Z0-9_./\\\\-])",
                        Pattern.CASE_INSENSITIVE)
                .matcher(lowerMsg)
                .find();
    }

    static double getMentionScore(String message, String botName) {
        if (message == null || message.isBlank() || botName == null || botName.isBlank()) {
            return 0.0;
        }
        String lowerMsg = message.toLowerCase(Locale.ROOT);
        String lowerBot = botName.toLowerCase(Locale.ROOT);

        if (Pattern.compile("(?:^|\\s)@" + Pattern.quote(lowerBot) + "(?![a-zA-Z0-9_./\\\\-])", Pattern.CASE_INSENSITIVE)
                .matcher(lowerMsg).find()
                || Pattern.compile("(?<![a-zA-Z0-9_@./\\\\-])" + Pattern.quote(lowerBot) + "(?![a-zA-Z0-9_./\\\\-])", Pattern.CASE_INSENSITIVE)
                .matcher(lowerMsg).find()) {
            return 1.0;
        }

        String normalizedTokens = normalizeForMentionTokens(message);
        if (normalizedTokens.isEmpty()) {
            return 0.0;
        }
        String[] words = normalizedTokens.split("\\s+");
        String lowerBotNoUnderscore = lowerBot.replace("_", "");
        boolean hasUnderscore = lowerBot.indexOf('_') >= 0;
        double maxSimilarity = 0.0;

        for (int i = 0; i < words.length; i++) {
            String word = words[i];
            if (word.length() >= 3) {
                maxSimilarity = Math.max(maxSimilarity, computeSimilarity(word, lowerBot));
                if (hasUnderscore && lowerBotNoUnderscore.length() >= 3) {
                    maxSimilarity = Math.max(maxSimilarity, computeSimilarity(word.replace("_", ""), lowerBotNoUnderscore));
                }
            }
            if (hasUnderscore && i + 1 < words.length) {
                String pairUnderscore = word + "_" + words[i + 1];
                maxSimilarity = Math.max(maxSimilarity, computeSimilarity(pairUnderscore, lowerBot));
            }
        }
        return maxSimilarity;
    }

    private static String normalizeForMentionTokens(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String withoutEmailsUrls = EMAIL_OR_URL_PATTERN.matcher(raw).replaceAll(" ");
        String lower = withoutEmailsUrls.toLowerCase(Locale.ROOT);
        String unaccented = StringUtils.stripDiacritics(lower);
        String cleaned = NON_TOKEN_PRESERVE_UNDERSCORE.matcher(unaccented).replaceAll(" ");
        return MULTI_SPACE_PATTERN.matcher(cleaned).replaceAll(" ").trim();
    }

    private static double computeSimilarity(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) return 0.0;
        int dist = StringUtils.levenshteinDistance(a, b);
        return 1.0 - ((double) dist / Math.max(a.length(), b.length()));
    }
}
