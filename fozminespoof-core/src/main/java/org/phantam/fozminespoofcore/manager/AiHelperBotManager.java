package org.phantam.fozminespoofcore.manager;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.config.AiConfig;

import java.util.Objects;

/**
 * Manages the creation and removal of the dedicated AI helper bot (e.g., @FozmineBot).
 * Spawn status is derived directly from {@link FakePlayerManager#isBotOnline(String)}.
 */
public class AiHelperBotManager {

    private final FozmineSpoofCore plugin;
    private final AiConfig aiConfig;
    private volatile String helperBotName;

    public AiHelperBotManager(FozmineSpoofCore plugin, AiConfig aiConfig) {
        this.plugin = plugin;
        this.aiConfig = aiConfig;
        this.helperBotName = aiConfig != null ? aiConfig.getAiHelpBotName() : null;
    }

    /**
     * Checks the configuration and spawns or removes the helper bot accordingly.
     * Should be called after initial cache load and on reload.
     */
    public void updateHelperBot() {
        if (aiConfig == null || plugin.getFakePlayerManager() == null) {
            return;
        }

        boolean shouldBeEnabled = aiConfig.isAiHelpEnabled() && aiConfig.isEnabled();
        String currentName = aiConfig.getAiHelpBotName();
        String previousName = this.helperBotName;

        // If the configured bot name changed, remove the old helper bot first
        if (previousName != null && !previousName.isBlank() && !Objects.equals(currentName, previousName)) {
            if (plugin.getFakePlayerManager().isBotOnline(previousName)
                    || plugin.getFakePlayerManager().getBotData(previousName) != null) {
                removeHelperBot(previousName);
            }
        }
        this.helperBotName = currentName;

        if (shouldBeEnabled) {
            if (!isHelperBotSpawned()) {
                spawnHelperBot();
            }
        } else if (currentName != null && !currentName.isBlank()) {
            if (plugin.getFakePlayerManager().isBotOnline(currentName)
                    || plugin.getFakePlayerManager().getBotData(currentName) != null) {
                removeHelperBot(currentName);
            }
        }
    }

    private void spawnHelperBot() {
        String targetName = this.helperBotName;
        if (targetName == null || targetName.isBlank()) {
            DebugLogger.log(plugin.getLogger(), "AiHelperBotManager: helper bot name is empty, cannot spawn.");
            return;
        }

        FakePlayerManager fpm = plugin.getFakePlayerManager();
        FakePlayerData existing = fpm.getBotData(targetName);

        if (existing != null && fpm.isBotOnline(existing.getName())) {
            DebugLogger.log(plugin.getLogger(), "AiHelperBotManager: helper bot %s is already online.", existing.getName());
            return;
        }

        String canonicalName = (existing != null) ? existing.getName() : targetName;

        if (existing == null) {
            Location loc = getSpawnLocation();
            if (loc == null) {
                DebugLogger.log(plugin.getLogger(), "AiHelperBotManager: cannot determine spawn location.");
                return;
            }
            if (!fpm.addBot(canonicalName, loc)) {
                plugin.getLogger().warning("[AiHelperBotManager] Failed to add helper bot '" + canonicalName + "' (invalid name format or duplicate).");
                return;
            }
            DebugLogger.log(plugin.getLogger(), "AiHelperBotManager: added helper bot %s to database.", canonicalName);
        }

        fpm.spawnBotAsync(canonicalName, success -> {
            if (Boolean.TRUE.equals(success)) {
                DebugLogger.log(plugin.getLogger(), "AiHelperBotManager: helper bot %s spawned successfully.", canonicalName);
            } else {
                DebugLogger.log(plugin.getLogger(), "AiHelperBotManager: failed to spawn helper bot %s.", canonicalName);
            }
        });
    }

    private void removeHelperBot(String targetName) {
        if (targetName == null || targetName.isBlank()) {
            return;
        }
        // removeBot already handles despawning + deleting from database without double-despawning
        plugin.getFakePlayerManager().removeBot(targetName);
        DebugLogger.log(plugin.getLogger(), "AiHelperBotManager: removed helper bot %s.", targetName);
    }

    private Location getSpawnLocation() {
        String worldName = plugin.getConfigManager().getBotWorldName();
        World world = Bukkit.getWorld(worldName);
        if (world == null && !Bukkit.getWorlds().isEmpty()) {
            world = Bukkit.getWorlds().get(0);
        }
        return world != null ? world.getSpawnLocation() : null;
    }

    public boolean isHelperBotSpawned() {
        String name = this.helperBotName;
        return name != null && !name.isBlank()
                && plugin.getFakePlayerManager() != null
                && plugin.getFakePlayerManager().isBotOnline(name);
    }

    public String getHelperBotName() {
        return helperBotName;
    }
}
