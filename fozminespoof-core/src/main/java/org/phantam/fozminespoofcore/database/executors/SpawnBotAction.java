package org.phantam.fozminespoofcore.database.executors;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerLoginEvent;
import org.phantam.fozminespoofapi.database.IFakePlayerDatabase;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.chat.FakePlayerBroadcaster;
import org.phantam.fozminespoofcore.manager.BotLifecycleManager;
import org.phantam.fozminespoofcore.manager.FakePlayerRegistry;
import org.phantam.fozminespoofcore.utils.JoinActionExecutor;

import java.net.InetAddress;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * Asynchronous action pipeline that spawns a fake player entity into the server world.
 */
public class SpawnBotAction implements org.phantam.fozminespoofapi.action.IBotAction<String, Boolean> {

    private final FozmineSpoofCore plugin;
    private final IFakePlayerDatabase database;
    private final FakePlayerRegistry registry;
    private final FakePlayerBroadcaster broadcaster;
    private BotLifecycleManager lifecycle;

    public SpawnBotAction(FozmineSpoofCore plugin, IFakePlayerDatabase database,
                          FakePlayerRegistry registry, FakePlayerBroadcaster broadcaster) {
        this.plugin = plugin;
        this.database = database;
        this.registry = registry;
        this.broadcaster = broadcaster;
    }

    @Override
    public Boolean execute(String name) {
        throw new UnsupportedOperationException("SpawnBotAction must be executed asynchronously via executeAsync");
    }

    public void executeAsync(String name, Consumer<Boolean> callback) {
        if (name == null || name.isBlank() || !plugin.isEnabled()) {
            safeAccept(callback, false);
            return;
        }

        FakePlayerData cachedData = (plugin.getFakePlayerManager() != null)
                ? plugin.getFakePlayerManager().getBotData(name)
                : null;

        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            if (!plugin.isEnabled()) {
                return;
            }

            FakePlayerData data = cachedData;
            if (data == null) {
                Optional<FakePlayerData> opt = database.loadFakePlayer(name);
                if (opt.isEmpty()) {
                    runOnMainIfEnabled(() -> safeAccept(callback, false));
                    return;
                }
                data = opt.get();
            }

            final FakePlayerData resolvedData = data;
            final String canonicalName = resolvedData.getName();
            final InetAddress address = InetAddress.getLoopbackAddress();
            final UUID uuid = resolvedData.getUuid();

            // Fire async pre-login event to allow validation from security plugins
            AsyncPlayerPreLoginEvent preLoginEvent = new AsyncPlayerPreLoginEvent(
                    canonicalName, address, uuid
            );
            Bukkit.getPluginManager().callEvent(preLoginEvent);

            if (preLoginEvent.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) {
                runOnMainIfEnabled(() -> safeAccept(callback, false));
                return;
            }

            // Transition to main server thread for entity creation and world placement
            runOnMainIfEnabled(() -> {
                if (!plugin.isEnabled()) {
                    safeAccept(callback, false);
                    return;
                }

                // Guard against concurrent duplicate spawns on main thread
                if (registry.isOnline(canonicalName)) {
                    safeAccept(callback, false);
                    return;
                }

                Location forcedLocation = getForceBotWorldLocation();
                if (forcedLocation == null || forcedLocation.getWorld() == null) {
                    plugin.getLogger().warning("[SpawnBotAction] Could not resolve botworld spawn location!");
                    safeAccept(callback, false);
                    return;
                }

                FakePlayerData updatedData = new FakePlayerData.Builder()
                        .name(canonicalName)
                        .uuid(uuid)
                        .world(forcedLocation.getWorld().getName())
                        .location(forcedLocation.getX(), forcedLocation.getY(), forcedLocation.getZ(),
                                forcedLocation.getYaw(), forcedLocation.getPitch())
                        .active(true)
                        .build();

                // Spawn NMS player entity, firing PlayerLoginEvent BEFORE PlayerList.placeNewPlayer (PlayerJoinEvent)
                Player entity;
                try {
                    entity = spawnNpcInBotWorld(updatedData, forcedLocation, address);
                } catch (Exception e) {
                    plugin.getLogger().log(Level.WARNING,
                            "[SpawnBotAction] Failed to spawn bot '" + canonicalName + "': " + e.getMessage(), e);
                    safeAccept(callback, false);
                    return;
                }
                if (entity == null) {
                    safeAccept(callback, false);
                    return;
                }

                // Fallback guard if the bridge did not place the entity directly in the target world
                if (entity.getWorld() != null
                        && !entity.getWorld().getName().equalsIgnoreCase(forcedLocation.getWorld().getName())) {
                    entity.teleport(forcedLocation);
                }

                registry.register(updatedData, entity);

                // Persist active state only after spawn & pre-place login checks succeed
                database.saveFakePlayer(updatedData);
                if (plugin.getFakePlayerManager() != null) {
                    plugin.getFakePlayerManager().updateCache(updatedData);
                }

                // Notify lifecycle manager on successful spawn
                if (lifecycle != null) {
                    lifecycle.onBotSpawn(canonicalName);
                }

                // Apply rank assignment if enabled
                if (plugin.getConfigManager().isRankWeightEnabled() && plugin.getRankWeightManager() != null) {
                    String chosenRank = plugin.getRankWeightManager().getRandomRank(plugin.getConfigManager().getRankWeights());
                    plugin.getRankWeightManager().assignRank(entity, chosenRank);
                }

                // Broadcast join message if configured
                if (plugin.getConfigManager().isJoinLeaveMessageEnable()
                        && "custom".equalsIgnoreCase(plugin.getConfigManager().getJoinLeaveFormat())) {
                    broadcaster.broadcastJoin(canonicalName);
                }

                // Execute post-login commands
                boolean fakeEnabled = plugin.getConfigManager().isFakePlayerJoinCommandsEnabled();
                boolean consoleEnabled = plugin.getConfigManager().isConsoleJoinCommandsEnabled();

                if (fakeEnabled || consoleEnabled) {
                    List<String> fakeCommands = plugin.getConfigManager().getFakePlayerJoinCommands();
                    List<String> consoleCommands = plugin.getConfigManager().getConsoleJoinCommands();

                    if ((fakeCommands != null && !fakeCommands.isEmpty()) ||
                            (consoleCommands != null && !consoleCommands.isEmpty())) {
                        JoinActionExecutor.execute(entity, fakeCommands, fakeEnabled,
                                consoleCommands, consoleEnabled, plugin.getLogger());
                    }
                }

                // Apply skin textures asynchronously if SkinManager is available
                if (plugin.getSkinManager() != null) {
                    plugin.getSkinManager().getSkinAsync(canonicalName).thenAccept(skinOpt -> {
                        skinOpt.ifPresent(skin -> runOnMainIfEnabled(() -> {
                            if (plugin.isEnabled()
                                    && plugin.getBridge() != null
                                    && plugin.getFakePlayerManager() != null
                                    && plugin.getFakePlayerManager().isBotOnline(canonicalName)) {
                                Player updatedEntity = plugin.getBridge().updatePlayerSkinAndGet(
                                        uuid,
                                        skin.value(),
                                        skin.signature(),
                                        plugin.getConfigManager().isHideInTab()
                                );
                                if (updatedEntity != null) {
                                    plugin.getFakePlayerManager().updateOnlineBotEntity(canonicalName, updatedEntity);
                                }
                            }
                        }));
                    });
                }

                safeAccept(callback, true);
            });
        });
    }

    private void runOnMainIfEnabled(Runnable task) {
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    private static void safeAccept(Consumer<Boolean> callback, boolean result) {
        if (callback != null) {
            callback.accept(result);
        }
    }

    private Location getForceBotWorldLocation() {
        String worldName = plugin.getConfigManager().getBotWorldName();
        World world = Bukkit.getWorld(worldName);

        if (world == null && !Bukkit.getWorlds().isEmpty()) {
            world = Bukkit.getWorlds().get(0);
            plugin.getLogger().log(Level.FINE,
                    "[SpawnBotAction] Bot world '" + worldName + "' not found, falling back to default: " + world.getName());
        }

        if (world == null) {
            plugin.getLogger().severe("[SpawnBotAction] No world available for spawning bots!");
            return null;
        }

        return world.getSpawnLocation();
    }

    Player spawnNpcInBotWorld(FakePlayerData data, Location forcedLocation, InetAddress address) {
        if (plugin.getBridge() == null) {
            plugin.getLogger().severe("[SpawnBotAction] NMS bridge is not available!");
            return null;
        }
        if (forcedLocation == null) {
            return null;
        }

        boolean hideTab = plugin.getConfigManager().isHideInTab();
        InetAddress loginAddress = (address != null) ? address : InetAddress.getLoopbackAddress();
        return plugin.getBridge().spawnPlayer(
                data.getName(),
                data.getUuid(),
                forcedLocation,
                hideTab,
                candidate -> firePlayerLoginEvent(candidate, loginAddress)
        );
    }

    boolean firePlayerLoginEvent(Player entity, InetAddress address) {
        PlayerLoginEvent loginEvent = new PlayerLoginEvent(entity, "", address);
        Bukkit.getPluginManager().callEvent(loginEvent);
        return loginEvent.getResult() == PlayerLoginEvent.Result.ALLOWED;
    }

    public void setLifecycleManager(BotLifecycleManager lifecycle) {
        this.lifecycle = lifecycle;
    }
}