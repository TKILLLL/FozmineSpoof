package org.phantam.fozminespoofcore.utils;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.phantam.fozminespoofapi.utils.DebugLogger;

import java.util.List;
import java.util.logging.Logger;

public final class JoinActionExecutor {

    private JoinActionExecutor() {
        throw new UnsupportedOperationException("Utility class");
    }

    public static void execute(Player player,
                               List<String> fakePlayerCommands,
                               boolean fakeEnabled,
                               List<String> consoleCommands,
                               boolean consoleEnabled,
                               Logger logger) {
        if (player == null) {
            return;
        }

        String playerName = player.getName();

        if (fakeEnabled && fakePlayerCommands != null && !fakePlayerCommands.isEmpty()) {
            for (String cmd : fakePlayerCommands) {
                String normalized = normalizeCommand(cmd, playerName);
                if (normalized == null) continue;
                try {
                    Bukkit.dispatchCommand(player, normalized);
                    DebugLogger.logFine(logger, "JoinActionExecutor: executed fake command: " + normalized);
                } catch (Exception e) {
                    if (logger != null) {
                        logger.warning("JoinActionExecutor: failed to execute fake command '" + normalized + "': " + e.getMessage());
                    }
                }
            }
        }

        if (consoleEnabled && consoleCommands != null && !consoleCommands.isEmpty()) {
            for (String cmd : consoleCommands) {
                String normalized = normalizeCommand(cmd, playerName);
                if (normalized == null) continue;
                try {
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), normalized);
                    DebugLogger.logFine(logger, "JoinActionExecutor: executed console command: " + normalized);
                } catch (Exception e) {
                    if (logger != null) {
                        logger.warning("JoinActionExecutor: failed to execute console command '" + normalized + "': " + e.getMessage());
                    }
                }
            }
        }
    }

    private static String normalizeCommand(String raw, String playerName) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        while (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1).trim();
        }
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.replace("%fakeplayer_name%", playerName);
    }
}