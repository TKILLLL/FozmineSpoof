package org.phantam.fozminespoofcore.chat;

import org.bukkit.Bukkit;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.config.ConfigManager;
import org.phantam.fozminespoofcore.utils.ColorUtils;

import java.util.logging.Logger;

public class FakePlayerBroadcaster {

    private final ConfigManager configManager;
    private final Logger logger;

    public FakePlayerBroadcaster(ConfigManager configManager) {
        this.configManager = configManager;
        this.logger = Bukkit.getLogger();
    }

    public void broadcastJoin(String botName) {
        if (botName == null || botName.isEmpty()) {
            return;
        }
        if (!configManager.isJoinLeaveMessageEnable()) {
            DebugLogger.log(logger, "broadcastJoin: disabled (config false)");
            return;
        }
        String raw = configManager.getJoinMessage();
        if (raw == null || raw.isEmpty()) {
            DebugLogger.log(logger, "broadcastJoin: raw message is null/empty");
            return;
        }
        String formatted = formatMessage(raw, botName);
        DebugLogger.log(logger, "broadcastJoin: broadcasting -> " + formatted);
        broadcast(formatted);
    }

    public void broadcastLeave(String botName) {
        if (botName == null || botName.isEmpty()) {
            return;
        }
        DebugLogger.log(logger, "broadcastLeave: called for " + botName);
        if (!configManager.isJoinLeaveMessageEnable()) {
            DebugLogger.log(logger, "broadcastLeave: disabled (config false)");
            return;
        }
        String raw = configManager.getLeaveMessage();
        DebugLogger.log(logger, "broadcastLeave: raw message = '" + raw + "'");
        if (raw == null || raw.isEmpty()) {
            DebugLogger.log(logger, "broadcastLeave: raw message is null/empty, skipping");
            return;
        }
        String formatted = formatMessage(raw, botName);
        DebugLogger.log(logger, "broadcastLeave: final message = '" + formatted + "'");
        broadcast(formatted);
    }

    static String formatMessage(String rawTemplate, String botName) {
        String coloredTemplate = ColorUtils.colorize(rawTemplate);
        return coloredTemplate
                .replace("%fakeplayer_name%", botName)
                .replace("{name}", botName)
                .replace("{bot}", botName);
    }

    private void broadcast(String coloredMessage) {
        if (coloredMessage == null || coloredMessage.isEmpty()) {
            DebugLogger.log(logger, "broadcast: message empty, skipping");
            return;
        }
        Bukkit.broadcastMessage(coloredMessage);
        DebugLogger.log(logger, "broadcast: sent -> " + coloredMessage);
    }
}
