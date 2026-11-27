package org.phantam.fozminespoofcore.database.executors;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerQuitEvent;
import org.phantam.fozminespoofapi.action.IBotAction;
import org.phantam.fozminespoofapi.database.IFakePlayerDatabase;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.chat.FakePlayerBroadcaster;
import org.phantam.fozminespoofcore.manager.BotLifecycleManager;
import org.phantam.fozminespoofcore.manager.FakePlayerRegistry;
import org.phantam.fozminespoofcore.tasks.PingJitterTask;

import java.util.UUID;
import java.util.logging.Level;

/**
 * Action that despawns a fake player from the world and updates its active state.
 * <p>
 * Unregisters the bot from {@link FakePlayerRegistry} BEFORE firing {@link PlayerQuitEvent}
 * (while the NMS bridge still recognizes the UUID as a fake player) so listeners suppress
 * vanilla quit messages without falsely triggering external-quit database writes.
 * </p>
 */
public class DespawnBotAction implements IBotAction<String, Boolean> {

    private final FozmineSpoofCore plugin;
    private final IFakePlayerDatabase database;
    private final FakePlayerRegistry registry;
    private final FakePlayerBroadcaster broadcaster;
    private BotLifecycleManager lifecycle;

    public DespawnBotAction(FozmineSpoofCore plugin, IFakePlayerDatabase database,
                            FakePlayerRegistry registry, FakePlayerBroadcaster broadcaster) {
        this.plugin = plugin;
        this.database = database;
        this.registry = registry;
        this.broadcaster = broadcaster;
    }

    @Override
    public Boolean execute(String name) {
        return execute(name, true);
    }

    /**
     * Despawns a fake player and optionally persists its {@code is_active = false} state.
     *
     * @param name            bot name (case-insensitive)
     * @param persistInactive whether to persist {@code active = false} to the database
     * @return {@code true} if the bot was resolved and despawned, {@code false} otherwise
     */
    public Boolean execute(String name, boolean persistInactive) {
        if (name == null || name.isBlank()) {
            return false;
        }
        DebugLogger.log(plugin.getLogger(), "DespawnBotAction: starting despawn for '%s' (persistInactive=%s)",
                name, persistInactive);

        FakePlayerData data = registry.getData(name);
        if (data == null && plugin.getFakePlayerManager() != null) {
            data = plugin.getFakePlayerManager().getBotData(name);
        }
        if (data == null) {
            plugin.getLogger().log(Level.WARNING,
                    "[DespawnBotAction] Bot '" + name + "' not found in registry or cache");
            return false;
        }

        String canonicalName = data.getName();
        UUID uuid = data.getUuid();
        Player botEntity = registry.getEntity(canonicalName);

        if (persistInactive) {
            FakePlayerData updatedData = data.withActive(false);
            database.saveFakePlayer(updatedData);
        }

        // Unregister BEFORE firing PlayerQuitEvent so handleExternalQuit is NOT invoked for
        // intentional despawns, while bridge.isFakePlayer(uuid) remains true during the event.
        registry.unregister(canonicalName);

        if (botEntity != null) {
            boolean enable = plugin.getConfigManager().isJoinLeaveMessageEnable();
            String format = plugin.getConfigManager().getJoinLeaveFormat();

            String quitMessage;
            if (!enable || "custom".equalsIgnoreCase(format)) {
                quitMessage = null;
            } else {
                quitMessage = botEntity.getName() + " left the game";
            }

            PlayerQuitEvent quitEvent = new PlayerQuitEvent(botEntity, quitMessage);
            Bukkit.getPluginManager().callEvent(quitEvent);

            if (enable) {
                if ("custom".equalsIgnoreCase(format)) {
                    broadcaster.broadcastLeave(canonicalName);
                } else if ("normal".equalsIgnoreCase(format)) {
                    if (quitEvent.getQuitMessage() != null && !quitEvent.getQuitMessage().isEmpty()) {
                        Bukkit.broadcastMessage(quitEvent.getQuitMessage());
                    }
                }
            }
        }

        if (plugin.getConfigManager().isRankWeightEnabled() && plugin.getRankWeightManager() != null) {
            plugin.getRankWeightManager().resetRank(uuid, botEntity);
        }

        if (plugin.getFakePlayerManager() != null) {
            PingJitterTask pingJitterTask = plugin.getFakePlayerManager().getPingJitterTask();
            if (pingJitterTask != null) {
                pingJitterTask.removeBot(uuid);
            }
        }

        if (lifecycle != null) {
            lifecycle.onBotDespawn(canonicalName);
        }

        if (plugin.getBridge() != null) {
            plugin.getBridge().despawnPlayer(uuid);
        } else {
            DebugLogger.log(plugin.getLogger(), "DespawnBotAction: bridge is null, cannot despawn player %s", canonicalName);
        }

        DebugLogger.log(plugin.getLogger(), "DespawnBotAction: despawn completed for %s", canonicalName);
        return true;
    }

    String resolveCanonicalName(String name) {
        if (name == null || name.isBlank()) {
            return name;
        }
        FakePlayerData data = registry.getData(name);
        if (data == null && plugin.getFakePlayerManager() != null) {
            data = plugin.getFakePlayerManager().getBotData(name);
        }
        return data != null ? data.getName() : name;
    }

    boolean isBotOnline(String name) {
        return name != null && registry.isOnline(name);
    }

    public void setLifecycleManager(BotLifecycleManager lifecycle) {
        this.lifecycle = lifecycle;
    }
}