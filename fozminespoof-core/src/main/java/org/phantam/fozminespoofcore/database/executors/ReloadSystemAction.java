package org.phantam.fozminespoofcore.database.executors;

import org.bukkit.entity.Player;
import org.phantam.fozminespoofapi.database.IFakePlayerDatabase;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.manager.FakePlayerRegistry;

import java.util.logging.Level;

/**
 * Re-synchronises online bot registry state with the RAM cache and schedules ordered
 * auto-healing writes for any missing database entries without blocking the main thread.
 */
public class ReloadSystemAction implements org.phantam.fozminespoofapi.action.IBotAction<Void, Void> {

    private final FozmineSpoofCore plugin;
    private final IFakePlayerDatabase database;
    private final FakePlayerRegistry registry;

    public ReloadSystemAction(FozmineSpoofCore plugin, IFakePlayerDatabase database,
                              FakePlayerRegistry registry) {
        this.plugin = plugin;
        this.database = database;
        this.registry = registry;
    }

    @Override
    public Void execute(Void unused) {
        DebugLogger.log(plugin.getLogger(), "ReloadSystemAction: starting system reload");

        int refreshed = 0;
        for (FakePlayerData onlineData : registry.getOnlineData()) {
            if (onlineData == null || onlineData.getName() == null) continue;
            String canonicalName = onlineData.getName();

            FakePlayerData cachedData = (plugin.getFakePlayerManager() != null)
                    ? plugin.getFakePlayerManager().getBotData(canonicalName)
                    : null;

            if (cachedData == null) {
                // Auto-heal missing DB record via the database's FIFO write executor so any
                // subsequent loadAllPlayers() barrier observes the healed record.
                FakePlayerData dataToSave = onlineData.withActive(true);
                database.saveFakePlayer(dataToSave);
                cachedData = dataToSave;
                if (plugin.getFakePlayerManager() != null) {
                    plugin.getFakePlayerManager().updateCache(dataToSave);
                }
                DebugLogger.log(plugin.getLogger(), "ReloadSystemAction: auto-healed missing DB record for %s", canonicalName);
            } else if (!cachedData.isActive()) {
                cachedData = cachedData.withActive(true);
                database.saveFakePlayer(cachedData);
                if (plugin.getFakePlayerManager() != null) {
                    plugin.getFakePlayerManager().updateCache(cachedData);
                }
            }

            Player entity = registry.getEntity(canonicalName);
            if (entity != null) {
                registry.register(cachedData, entity);
                if (plugin.getFakePlayerManager() != null) {
                    plugin.getFakePlayerManager().updateCache(cachedData);
                }
                refreshed++;
            } else {
                plugin.getLogger().log(Level.WARNING,
                        "[ReloadSystemAction] Bot '" + canonicalName + "' has no live entity during reload");
            }
        }

        DebugLogger.log(plugin.getLogger(), "ReloadSystemAction: reload complete, %d bots refreshed", refreshed);
        return null;
    }
}