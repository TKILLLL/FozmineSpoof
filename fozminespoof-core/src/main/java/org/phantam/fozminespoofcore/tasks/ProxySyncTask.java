package org.phantam.fozminespoofcore.tasks;

import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;
import org.phantam.fozminespoofapi.database.IFakePlayerDatabase;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.config.ConfigManager;

import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * Periodically synchronises fake player statistics with the proxy database.
 * Updates active and inactive bot counts for BungeeCord/Waterfall network visibility.
 */
public class ProxySyncTask extends BukkitRunnable {

    private final JavaPlugin plugin;
    private final IFakePlayerDatabase database;
    private final ConfigManager configManager;
    private final Consumer<BukkitTask> nextTaskConsumer;

    public ProxySyncTask(JavaPlugin plugin, IFakePlayerDatabase database, ConfigManager configManager) {
        this(plugin, database, configManager, null);
    }

    public ProxySyncTask(JavaPlugin plugin, IFakePlayerDatabase database, ConfigManager configManager,
                         Consumer<BukkitTask> nextTaskConsumer) {
        this.plugin = plugin;
        this.database = database;
        this.configManager = configManager;
        this.nextTaskConsumer = nextTaskConsumer;
        DebugLogger.log(plugin.getLogger(), "ProxySyncTask: initialized");
    }

    @Override
    public void run() {
        if (!plugin.isEnabled() || !configManager.isProxyEnable()) {
            DebugLogger.log(plugin.getLogger(), "ProxySyncTask: plugin or proxy sync disabled, stopping cycle");
            if (nextTaskConsumer != null) {
                nextTaskConsumer.accept(null);
            }
            return;
        }

        DebugLogger.log(plugin.getLogger(), "ProxySyncTask: sync cycle started");

        try {
            int activeCount = database.getActiveBotCount();
            int inactiveCount = database.getInactiveBotCount();

            DebugLogger.log(plugin.getLogger(), "ProxySyncTask: counts: active=%d, inactive=%d", activeCount, inactiveCount);

            database.sendProxySyncData(
                    configManager.getBungeeName(),      // bungeeName (table prefix)
                    configManager.getBungeeName(),      // serverNodeName (the unique identifier)
                    activeCount,
                    inactiveCount
            );

            plugin.getLogger().log(Level.FINE,
                    "[ProxySyncTask] Synced proxy data: active=" + activeCount + ", inactive=" + inactiveCount);

            DebugLogger.logFine(plugin.getLogger(), "ProxySyncTask: sync data sent");

        } catch (Exception e) {
            plugin.getLogger().log(Level.SEVERE,
                    "[ProxySyncTask] Error syncing proxy data: " + e.getMessage(), e);
            DebugLogger.log(plugin.getLogger(), "ProxySyncTask: error: %s", e.getMessage());
        } finally {
            if (plugin.isEnabled() && configManager.isProxyEnable()) {
                reschedule();
            } else {
                if (nextTaskConsumer != null) {
                    nextTaskConsumer.accept(null);
                }
                DebugLogger.log(plugin.getLogger(), "ProxySyncTask: plugin or proxy sync disabled, not rescheduling");
            }
        }
    }

    /**
     * Schedules the next execution with a random interval from config.
     */
    private void reschedule() {
        int delaySeconds = configManager.getProxyUpdateInterval();
        long delayTicks = Math.max(20L, delaySeconds * 20L);

        BukkitTask next = new ProxySyncTask(plugin, database, configManager, nextTaskConsumer)
                .runTaskLaterAsynchronously(plugin, delayTicks);
        if (nextTaskConsumer != null) {
            nextTaskConsumer.accept(next);
        }

        plugin.getLogger().log(Level.FINE,
                "[ProxySyncTask] Next sync scheduled in " + delaySeconds + " seconds.");

        DebugLogger.logFine(plugin.getLogger(), "ProxySyncTask: rescheduled in %d seconds", delaySeconds);
    }
}