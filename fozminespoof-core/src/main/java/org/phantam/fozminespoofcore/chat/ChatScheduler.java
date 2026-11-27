package org.phantam.fozminespoofcore.chat;

import org.bukkit.scheduler.BukkitTask;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.config.ChatConfig;
import org.phantam.fozminespoofcore.config.ConfigManager;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;
import org.phantam.fozminespoofcore.tasks.ChatTickerTask;
import org.phantam.fozminespoofcore.utils.Range;

import java.util.logging.Logger;

/**
 * Manages the lifecycle of the automatic bot chat scheduler.
 * Optimized to use recursive exact-tick scheduling (0% idle CPU overhead).
 */
public class ChatScheduler {

    private final FozmineSpoofCore plugin;
    private final MessageLoader messageLoader;
    private final BotSelector botSelector;
    private final BotChatProcessor chatProcessor;
    private final Logger logger;

    private ChatConfig chatConfig;
    private BukkitTask currentTask;
    private volatile boolean running = false;

    public ChatScheduler(FozmineSpoofCore plugin, FakePlayerManager fakePlayerManager,
                         MessageLoader messageLoader, ConfigManager configManager) {
        this.plugin = plugin;
        this.messageLoader = messageLoader;
        this.logger = plugin.getLogger();

        this.botSelector = new BotSelector(fakePlayerManager, logger);
        this.chatProcessor = new BotChatProcessor(plugin, fakePlayerManager, configManager);
    }

    public void start(ChatConfig config) {
        this.stop();
        this.chatConfig = config;

        if (chatConfig == null) {
            logger.warning("[ChatSystem] ChatConfig is null, skipping chat scheduler.");
            return;
        }

        DebugLogger.log(logger, "ChatScheduler: start called, enabled=%s, mode=%s",
                chatConfig.isEnabled(), chatConfig.getMode());

        if (!chatConfig.isEnabled()) {
            logger.info("[ChatSystem] Chat system disabled, skipping random chat scheduler.");
            return;
        }

        if (!plugin.isEnabled()) {
            return;
        }

        this.running = true;
        scheduleNextCycle();
    }

    public void scheduleNextCycle() {
        if (!running || !plugin.isEnabled() || chatConfig == null || !chatConfig.isEnabled()) {
            return;
        }

        if (currentTask != null) {
            currentTask.cancel();
            currentTask = null;
        }

        long delayTicks = resolveNextDelayTicks();
        DebugLogger.log(logger, "ChatScheduler: Next chat cycle sleeping for %d ticks (%.2f seconds)", delayTicks, delayTicks / 20.0);

        ChatTickerTask task = new ChatTickerTask(plugin, chatConfig, botSelector, chatProcessor, messageLoader, this);
        this.currentTask = task.runTaskLater(plugin, delayTicks);
    }

    private long resolveNextDelayTicks() {
        if (chatConfig != null && chatConfig.isAiMode()) {
            AiConfig aiConfig = plugin.getAiConfig();
            Range aiInterval = (aiConfig != null) ? aiConfig.getAiToAiIntervalSeconds() : null;
            if (aiInterval != null) {
                return Math.max(20L, aiInterval.getRandomTicks());
            }
            return Math.max(20L, new Range(45.0, 90.0).getRandomTicks());
        }
        return Math.max(1L, chatConfig.getRandomIntervalTicks());
    }

    public void stop() {
        this.running = false;
        if (currentTask != null) {
            DebugLogger.log(logger, "ChatScheduler: stopping existing chat task");
            currentTask.cancel();
            currentTask = null;
        }
    }
}
