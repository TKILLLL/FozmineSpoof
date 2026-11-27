package org.phantam.fozminespoofcore.tasks;

import org.bukkit.scheduler.BukkitRunnable;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Periodically applies natural latency fluctuations (ping jitter) to simulated fake players.
 */
public class PingJitterTask extends BukkitRunnable {

    private final FozmineSpoofCore plugin;
    private final Map<UUID, Integer> basePings = new ConcurrentHashMap<>();

    public PingJitterTask(FozmineSpoofCore plugin) {
        this.plugin = plugin;
    }

    @Override
    public void run() {
        if (!plugin.isEnabled() || plugin.getBridge() == null || plugin.getFakePlayerManager() == null) {
            return;
        }

        var onlineBots = plugin.getFakePlayerManager().getOnlineBotsData();
        if (onlineBots == null || onlineBots.isEmpty()) {
            basePings.clear();
            return;
        }

        Set<UUID> activeUuids = new HashSet<>(onlineBots.size());
        for (FakePlayerData bot : onlineBots) {
            if (bot == null || bot.getUuid() == null) continue;
            UUID uuid = bot.getUuid();
            activeUuids.add(uuid);

            // Assign a persistent base ping for each bot session (30 - 84ms)
            int basePing = basePings.computeIfAbsent(uuid, k -> ThreadLocalRandom.current().nextInt(30, 85));

            // Apply realistic network jitter (-5 to +5 ms)
            int jitter = ThreadLocalRandom.current().nextInt(-5, 6);
            int currentPing = Math.max(15, basePing + jitter);

            plugin.getBridge().updatePlayerLatency(uuid, currentPing);
        }

        // Prune stale entries for bots that have despawned
        basePings.keySet().retainAll(activeUuids);

        DebugLogger.logFine(plugin.getLogger(), "PingJitterTask: updated latencies for %d active bots", activeUuids.size());
    }

    public void removeBot(UUID uuid) {
        if (uuid != null) {
            basePings.remove(uuid);
        }
    }
}