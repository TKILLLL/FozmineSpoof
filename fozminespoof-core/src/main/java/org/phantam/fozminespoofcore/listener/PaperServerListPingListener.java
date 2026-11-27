package org.phantam.fozminespoofcore.listener;

import com.destroystokyo.paper.event.server.PaperServerListPingEvent;
import com.destroystokyo.paper.profile.PlayerProfile;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofcore.FozmineSpoofCore;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Paper-specific server list ping listener isolated in its own class to preserve Spigot compatibility.
 * Fake players are already registered in NMS {@code PlayerList.players}, so {@code event.getNumPlayers()}
 * already reflects them; this listener avoids double-counting, respects {@code shouldHidePlayers()} and
 * {@code hide-in-tab}, and deduplicates hover sample profiles.
 */
final class PaperServerListPingListener implements Listener {

    private static final int MAX_HOVER_SAMPLE_SIZE = 12;

    private final FozmineSpoofCore plugin;

    private PaperServerListPingListener(FozmineSpoofCore plugin) {
        this.plugin = plugin;
    }

    static void register(FozmineSpoofCore plugin) {
        plugin.getServer().getPluginManager().registerEvents(new PaperServerListPingListener(plugin), plugin);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPaperServerListPing(PaperServerListPingEvent event) {
        if (!plugin.isEnabled() || event.shouldHidePlayers()) {
            return;
        }

        if (plugin.getFakePlayerManager() == null) {
            return;
        }

        Collection<FakePlayerData> onlineBots = plugin.getFakePlayerManager().getOnlineBotsData();
        if (onlineBots == null || onlineBots.isEmpty()) {
            return;
        }

        List<PlayerProfile> sample = event.getPlayerSample();
        if (sample == null) {
            return;
        }

        // When bots are hidden from TabList, omit them from the multiplayer hover sample as well.
        if (plugin.getConfigManager() != null && plugin.getConfigManager().isHideInTab()) {
            Set<UUID> botUuids = new HashSet<>();
            Set<String> botNames = new HashSet<>();
            for (FakePlayerData bot : onlineBots) {
                if (bot == null) continue;
                if (bot.getUuid() != null) botUuids.add(bot.getUuid());
                if (bot.getName() != null) botNames.add(bot.getName().toLowerCase(Locale.ROOT));
            }
            sample.removeIf(profile -> profile != null && (
                    (profile.getId() != null && botUuids.contains(profile.getId()))
                            || (profile.getName() != null && botNames.contains(profile.getName().toLowerCase(Locale.ROOT)))
            ));
            return;
        }

        // Deduplicate against profiles already populated by Paper from PlayerList.players before filling up to 12.
        Set<UUID> existingUuids = new HashSet<>();
        Set<String> existingNames = new HashSet<>();
        for (PlayerProfile existing : sample) {
            if (existing == null) continue;
            if (existing.getId() != null) existingUuids.add(existing.getId());
            if (existing.getName() != null) existingNames.add(existing.getName().toLowerCase(Locale.ROOT));
        }

        if (sample.size() >= MAX_HOVER_SAMPLE_SIZE) {
            return;
        }

        List<FakePlayerData> randomizedBots = new ArrayList<>(onlineBots);
        Collections.shuffle(randomizedBots);

        for (FakePlayerData bot : randomizedBots) {
            if (sample.size() >= MAX_HOVER_SAMPLE_SIZE) {
                break;
            }
            if (bot == null || bot.getName() == null || bot.getUuid() == null) {
                continue;
            }
            String nameLower = bot.getName().toLowerCase(Locale.ROOT);
            if (existingUuids.contains(bot.getUuid()) || existingNames.contains(nameLower)) {
                continue;
            }
            PlayerProfile profile = Bukkit.createProfile(bot.getUuid(), bot.getName());
            sample.add(profile);
            existingUuids.add(bot.getUuid());
            existingNames.add(nameLower);
        }
    }
}
