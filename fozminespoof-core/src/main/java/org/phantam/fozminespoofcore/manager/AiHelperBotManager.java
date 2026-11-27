package org.phantam.fozminespoofcore.manager;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.utils.BotNameProvider;

import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Manages the creation and removal of the dedicated AI helper bot (e.g., @FozmineBot).
 * Spawn status is derived directly from {@link FakePlayerManager#isBotOnline(String)}.
 */
public class AiHelperBotManager {

    private static final Set<String> BUILT_IN_BOT_NAMES_LOWER = BotNameProvider.getMinecraftNames().stream()
            .map(n -> n.toLowerCase(Locale.ROOT))
            .collect(Collectors.toUnmodifiableSet());

    private final FozmineSpoofCore plugin;
    private final AiConfig aiConfig;
    private volatile String helperBotName;
    private volatile String spawningHelperName;

    public AiHelperBotManager(FozmineSpoofCore plugin, AiConfig aiConfig) {
        this.plugin = plugin;
        this.aiConfig = aiConfig;
        this.helperBotName = (aiConfig != null && aiConfig.isEnabled() && aiConfig.isAiHelpEnabled())
                ? normalizeName(aiConfig.getAiHelpBotName())
                : null;
    }

    /**
     * Checks the configuration and spawns or removes the helper bot accordingly.
     * Should be called after initial cache load and after reload cache synchronization completes.
     */
    public void updateHelperBot() {
        if (aiConfig == null || plugin.getFakePlayerManager() == null) {
            return;
        }

        FakePlayerManager fpm = plugin.getFakePlayerManager();
        boolean shouldBeEnabled = aiConfig.isAiHelpEnabled() && aiConfig.isEnabled();
        String currentName = normalizeName(aiConfig.getAiHelpBotName());
        String previousName = this.helperBotName;

        // If previously active helper bot was disabled or renamed, remove it first
        if (previousName != null && (!shouldBeEnabled || !Objects.equals(currentName, previousName))) {
            this.helperBotName = null;
            if (fpm.isBotOnline(previousName) || fpm.getBotData(previousName) != null
                    || previousName.equalsIgnoreCase(this.spawningHelperName)) {
                removeHelperBot(previousName);
            }
        }

        if (shouldBeEnabled) {
            this.helperBotName = currentName;
            if (currentName == null) {
                plugin.getLogger().warning("[AiHelperBotManager] ai-help is enabled, but ai-help.bot-name is blank.");
                syncTabCompletions();
                return;
            }
            if (!isHelperBotSpawned()) {
                spawnHelperBot();
            } else {
                // Re-sync chat tab completions in case tag-prefix or knowledge-base changed on reload
                syncTabCompletions();
            }
        } else {
            this.helperBotName = null;
            // Clean up any leftover custom helper bot persisted from a prior AI-mode session
            // without deleting unrelated built-in pool bots if the admin never activated AI mode.
            if (currentName != null && !Objects.equals(currentName, previousName) && !isBuiltInBotName(currentName)) {
                if (fpm.isBotOnline(currentName) || fpm.getBotData(currentName) != null) {
                    removeHelperBot(currentName);
                    return;
                }
            }
            syncTabCompletions();
        }
    }

    private void spawnHelperBot() {
        String targetName = this.helperBotName;
        if (targetName == null || targetName.isBlank()) {
            plugin.getLogger().warning("[AiHelperBotManager] Helper bot name is empty, cannot spawn.");
            return;
        }

        FakePlayerManager fpm = plugin.getFakePlayerManager();
        if (fpm == null) {
            return;
        }

        FakePlayerData existing = fpm.getBotData(targetName);
        if (existing != null && fpm.isBotOnline(existing.getName())) {
            DebugLogger.log(plugin.getLogger(), "AiHelperBotManager: helper bot %s is already online.", existing.getName());
            return;
        }

        String canonicalName = (existing != null && existing.getName() != null) ? existing.getName() : targetName;

        if (canonicalName.equalsIgnoreCase(this.spawningHelperName) || fpm.isBotSpawning(canonicalName)) {
            DebugLogger.log(plugin.getLogger(), "AiHelperBotManager: helper bot %s spawn is already in flight.", canonicalName);
            return;
        }

        if (existing == null) {
            Location loc = getSpawnLocation();
            if (loc == null) {
                plugin.getLogger().warning("[AiHelperBotManager] Cannot determine spawn location for helper bot '" + canonicalName + "'.");
                return;
            }
            if (!fpm.addBot(canonicalName, loc)) {
                plugin.getLogger().warning("[AiHelperBotManager] Failed to add helper bot '" + canonicalName
                        + "' (invalid name format or duplicate; use 3-16 alphanumeric/underscore characters without '@').");
                return;
            }
            DebugLogger.log(plugin.getLogger(), "AiHelperBotManager: added helper bot %s to database.", canonicalName);
        }

        this.spawningHelperName = canonicalName;
        fpm.spawnBotAsync(canonicalName, success -> {
            if (canonicalName.equalsIgnoreCase(this.spawningHelperName)) {
                this.spawningHelperName = null;
            }
            if (Boolean.TRUE.equals(success)) {
                // Re-verify desired state in case config was reloaded/disabled/renamed while spawn was in flight
                boolean stillDesired = aiConfig.isEnabled()
                        && aiConfig.isAiHelpEnabled()
                        && this.helperBotName != null
                        && canonicalName.equalsIgnoreCase(this.helperBotName);
                if (!stillDesired) {
                    DebugLogger.log(plugin.getLogger(),
                            "AiHelperBotManager: helper bot %s completed spawn after config changed; removing stale helper bot.",
                            canonicalName);
                    removeHelperBot(canonicalName);
                    return;
                }
                plugin.getLogger().info("[AiHelperBotManager] AI Helper Bot '" + canonicalName + "' spawned and is online.");
                syncTabCompletions();
            } else {
                plugin.getLogger().warning("[AiHelperBotManager] Failed to spawn AI Helper Bot '" + canonicalName
                        + "' (check server capacity, login plugins, or botworld configuration).");
            }
        });
    }

    private void removeHelperBot(String targetName) {
        if (targetName == null || targetName.isBlank()) {
            return;
        }
        if (targetName.equalsIgnoreCase(this.spawningHelperName)) {
            this.spawningHelperName = null;
        }
        FakePlayerManager fpm = plugin.getFakePlayerManager();
        if (fpm != null) {
            if (isBuiltInBotName(targetName)) {
                if (fpm.isBotOnline(targetName)) {
                    fpm.despawnBot(targetName);
                }
            } else {
                // removeBot already handles despawning + deleting from database without double-despawning
                fpm.removeBot(targetName);
            }
        }
        DebugLogger.log(plugin.getLogger(), "AiHelperBotManager: removed helper bot %s.", targetName);
        syncTabCompletions();
    }

    private void syncTabCompletions() {
        if (plugin.getChatTabCompleteListener() != null) {
            plugin.getChatTabCompleteListener().syncChatCompletionsForAllPlayers();
        }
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

    public boolean isHelperBotSpawning() {
        return this.spawningHelperName != null;
    }

    public String getHelperBotName() {
        return helperBotName;
    }

    private static String normalizeName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return null;
        }
        return rawName.trim();
    }

    private static boolean isBuiltInBotName(String name) {
        return name != null && BUILT_IN_BOT_NAMES_LOWER.contains(name.toLowerCase(Locale.ROOT));
    }
}
