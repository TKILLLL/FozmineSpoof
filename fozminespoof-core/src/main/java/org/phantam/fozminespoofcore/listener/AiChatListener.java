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
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.utils.StringUtils;

import java.util.Collection;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Listens for public chat events to detect bot mentions or help-desk queries.
 * Employs MONITOR priority so cancelled/muted chat messages never trigger AI calls,
 * and evaluates all online fake players using thread-safe registry snapshots.
 */
public class AiChatListener implements Listener {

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
        if (!plugin.isEnabled() || aiConfig == null || !aiConfig.isEnabled()) {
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

        String helpBotName = aiConfig.getAiHelpBotName();
        boolean helpConfigured = aiConfig.isAiHelpEnabled() && helpBotName != null && !helpBotName.isBlank();

        // 1. Evaluate dedicated AI Help Bot mentions
        if (helpConfigured) {
            String tagPrefix = (aiConfig.getAiHelpTagPrefix() != null) ? aiConfig.getAiHelpTagPrefix() : "@";

            if (isBotMentioned(rawMessage, helpBotName, tagPrefix)) {
                Player helpBot = plugin.getFakePlayerManager().getOnlineBotEntity(helpBotName);
                if (helpBot != null && helpBot.isOnline()) {
                    aiProcessor.processPlayerToAiChatAsync(sender, helpBot, rawMessage, true, false);
                    return;
                }
            }
        }

        // 2. Evaluate organic Player-to-AI mentions across ALL online bots (thread-safe snapshot)
        if (aiConfig.isPlayerToAiEnabled()) {
            Collection<FakePlayerData> onlineBotsData = plugin.getFakePlayerManager().getOnlineBotsData();
            if (onlineBotsData == null || onlineBotsData.isEmpty()) {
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

            // Route to single best matching bot
            if (bestMatchedBot != null) {
                DebugLogger.log(plugin.getLogger(), "AiChatListener: Player %s mentioned %s (Score: %.2f)",
                        sender.getName(), bestMatchedBot.getName(), highestScore);
                aiProcessor.processPlayerToAiChatAsync(sender, bestMatchedBot, rawMessage, false, false);
            }
        }
    }

    private boolean isBotSender(Player sender) {
        return (plugin.getBridge() != null && plugin.getBridge().isFakePlayer(sender.getUniqueId()))
                || sender.hasMetadata("NPC")
                || plugin.getFakePlayerManager().isBotOnline(sender.getName());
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
                    "(?:^|\\s)" + Pattern.quote(lowerPrefix + lowerBot) + "(?![a-zA-Z0-9_])",
                    Pattern.CASE_INSENSITIVE
            );
            if (tagPattern.matcher(lowerMsg).find()) {
                return true;
            }
        }

        return Pattern.compile("\\b" + Pattern.quote(lowerBot) + "\\b", Pattern.CASE_INSENSITIVE)
                .matcher(lowerMsg)
                .find();
    }

    static double getMentionScore(String message, String botName) {
        if (message == null || message.isBlank() || botName == null || botName.isBlank()) {
            return 0.0;
        }
        String lowerMsg = message.toLowerCase(Locale.ROOT);
        String lowerBot = botName.toLowerCase(Locale.ROOT);

        if (Pattern.compile("\\b" + Pattern.quote(lowerBot) + "\\b", Pattern.CASE_INSENSITIVE).matcher(lowerMsg).find()) {
            return 1.0;
        }

        String cleaned = StringUtils.cleanMessage(message);
        if (cleaned.isEmpty()) {
            return 0.0;
        }
        String[] words = cleaned.split("\\s+");
        double maxSimilarity = 0.0;

        for (String word : words) {
            if (word.length() >= 3) {
                int dist = StringUtils.levenshteinDistance(word, lowerBot);
                double similarity = 1.0 - ((double) dist / Math.max(word.length(), lowerBot.length()));
                if (similarity > maxSimilarity) {
                    maxSimilarity = similarity;
                }
            }
        }
        return maxSimilarity;
    }
}
