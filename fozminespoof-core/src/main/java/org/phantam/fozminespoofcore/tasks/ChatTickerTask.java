package org.phantam.fozminespoofcore.tasks;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitRunnable;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.chat.BotChatProcessor;
import org.phantam.fozminespoofcore.chat.BotSelector;
import org.phantam.fozminespoofcore.chat.ChatScheduler;
import org.phantam.fozminespoofcore.chat.MessageLoader;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.config.ChatConfig;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;

/**
 * Scheduled task executing periodic simulated chatter (AI-to-AI ambient banter or standard chat cycles).
 */
public class ChatTickerTask extends BukkitRunnable {

    private final FozmineSpoofCore plugin;
    private final ChatConfig chatConfig;
    private final BotSelector botSelector;
    private final BotChatProcessor chatProcessor;
    private final MessageLoader messageLoader;
    private final ChatScheduler scheduler;

    public ChatTickerTask(FozmineSpoofCore plugin, ChatConfig chatConfig, BotSelector botSelector,
                          BotChatProcessor chatProcessor, MessageLoader messageLoader, ChatScheduler scheduler) {
        this.plugin = plugin;
        this.chatConfig = chatConfig;
        this.botSelector = botSelector;
        this.chatProcessor = chatProcessor;
        this.messageLoader = messageLoader;
        this.scheduler = scheduler;
    }

    @Override
    public void run() {
        if (!plugin.isEnabled()) {
            return;
        }
        try {
            if (chatConfig == null || !chatConfig.isEnabled()) {
                return;
            }

            if ("ai".equalsIgnoreCase(chatConfig.getMode())) {
                executeAiToAiCycle();
            } else {
                executeNormalChatCycle();
            }
        } catch (Exception e) {
            plugin.getLogger().log(Level.WARNING, "[ChatTickerTask] Error during chat cycle: " + e.getMessage(), e);
        } finally {
            if (plugin.isEnabled() && chatConfig != null && chatConfig.isEnabled()) {
                scheduler.scheduleNextCycle();
            }
        }
    }

    private int countRealPlayers() {
        FakePlayerManager fpm = plugin.getFakePlayerManager();
        int realPlayers = 0;
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player == null) {
                continue;
            }
            if (fpm != null && fpm.isBotOnline(player.getName())) {
                continue;
            }
            if (plugin.getBridge() != null && plugin.getBridge().isFakePlayer(player.getUniqueId())) {
                continue;
            }
            realPlayers++;
        }
        return realPlayers;
    }

    /**
     * Executes autonomous ambient conversation between simulated fake players.
     */
    private void executeAiToAiCycle() {
        if (plugin.getFakePlayerManager() == null) {
            return;
        }

        int realPlayers = countRealPlayers();

        // Safeguard: Do not spend API tokens if real player count is below threshold
        if (realPlayers < chatConfig.getMinRealPlayers()) {
            DebugLogger.log(plugin.getLogger(),
                    "AiToAiCycle: Skipped. Real players (%d) < Required min-real-players (%d) - API tokens conserved.",
                    realPlayers, chatConfig.getMinRealPlayers());
            return;
        }

        AiConfig aiConfig = plugin.getAiConfig();
        if (aiConfig == null || !aiConfig.isEnabled() || !aiConfig.isAiToAiEnabled()) {
            DebugLogger.log(plugin.getLogger(), "AiToAiCycle: Skipped. AI-to-AI mode is disabled in ai-chat-bot.yml");
            return;
        }

        if (!aiConfig.isInActiveHours()) {
            DebugLogger.log(plugin.getLogger(), "AiToAiCycle: Skipped. Current time is outside active operational hours.");
            return;
        }

        // Probability check for initiating ambient banter
        double initiateChance = aiConfig.getAiToAiInitiateChance();
        double roll = ThreadLocalRandom.current().nextDouble();
        if (initiateChance <= 0.0 || roll >= initiateChance) {
            DebugLogger.log(plugin.getLogger(),
                    "AiToAiCycle: Initiation probability roll failed (roll=%.3f >= chance=%.3f).",
                    roll, initiateChance);
            return;
        }

        if (plugin.getAiChatProcessor() == null) {
            return;
        }

        DebugLogger.log(plugin.getLogger(), "AiToAiCycle: Triggering context-aware AI-to-AI conversations.");
        plugin.getAiChatProcessor().triggerAiToAiConversations();
    }

    /**
     * Executes standard periodic chat broadcast using pre-loaded template phrases.
     */
    private void executeNormalChatCycle() {
        if (plugin.getFakePlayerManager() == null) {
            return;
        }

        int realPlayers = countRealPlayers();

        if (realPlayers < chatConfig.getMinRealPlayers()) {
            DebugLogger.log(plugin.getLogger(),
                    "ChatCycle: Skipped. Real players (%d) < Required min-real-players (%d)",
                    realPlayers, chatConfig.getMinRealPlayers());
            return;
        }

        List<Player> speakingBots = botSelector.selectRandomBots(chatConfig.getRandomBotsPerInterval());

        if (speakingBots.isEmpty()) {
            DebugLogger.log(plugin.getLogger(), "ChatCycle: No bots available to chat.");
            return;
        }

        long accumDelayTicks = 0L;

        for (Player bot : speakingBots) {
            String rawMessage = messageLoader.getRandomMessage();
            if (rawMessage == null) continue;

            final long scheduledDelay = accumDelayTicks;

            if (scheduledDelay <= 0) {
                chatProcessor.processChatAsync(bot, rawMessage, chatConfig);
            } else {
                Bukkit.getScheduler().runTaskLater(plugin,
                        () -> chatProcessor.processChatAsync(bot, rawMessage, chatConfig),
                        scheduledDelay);
            }

            accumDelayTicks += chatConfig.getRandomDelayTicks();
        }
    }
}
