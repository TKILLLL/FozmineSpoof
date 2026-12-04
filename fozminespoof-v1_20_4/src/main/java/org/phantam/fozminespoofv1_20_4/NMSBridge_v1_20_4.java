package org.phantam.fozminespoofv1_20_4;

import com.mojang.authlib.properties.Property;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.Entity;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.craftbukkit.v1_20_R3.CraftServer;
import org.bukkit.craftbukkit.v1_20_R3.CraftWorld;
import org.bukkit.craftbukkit.v1_20_R3.entity.CraftPlayer;
import org.bukkit.craftbukkit.v1_20_R3.util.CraftChatMessage;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.spigotmc.event.player.PlayerSpawnLocationEvent;
import org.phantam.fozminespoofapi.FozminespoofApi;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofv1_20_4.factory.FakePlayerFactory;
import org.phantam.fozminespoofv1_20_4.factory.FakeServerPlayer;
import org.phantam.fozminespoofv1_20_4.network.FakeNetworkManager;
import org.phantam.fozminespoofv1_20_4.network.FakePlayerPacketSender;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.logging.Level;

/**
 * NMS bridge implementation for Minecraft 1.20.4.
 */
public class NMSBridge_v1_20_4 implements FozminespoofApi {

    private static final Field PLAYERS_BY_UUID_FIELD = findPlayerListMapField("playersByUUID", UUID.class);
    private static final Field PLAYERS_BY_NAME_FIELD = findPlayerListMapField("playersByName", String.class);
    private static final Field LATENCY_FIELD = findLatencyField();

    private final Map<UUID, ServerPlayer> activeFakePlayers = new ConcurrentHashMap<>();
    private final Set<UUID> skinUpdatingUuids = ConcurrentHashMap.newKeySet();
    private final Set<UUID> respawnReplacingUuids = ConcurrentHashMap.newKeySet();
    private final Set<UUID> hiddenTabUuids = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Location> pendingSpawnLocations = new ConcurrentHashMap<>();
    private final AtomicBoolean spawnLocationListenerRegistered = new AtomicBoolean(false);
    private volatile Plugin pluginInstance;

    private static Field findPlayerListMapField(String expectedName, Class<?> expectedKeyType) {
        try {
            Field f = PlayerList.class.getDeclaredField(expectedName);
            f.setAccessible(true);
            return f;
        } catch (NoSuchFieldException ignored) {
            for (Field f : PlayerList.class.getDeclaredFields()) {
                if (!Map.class.isAssignableFrom(f.getType())) continue;
                Type genericType = f.getGenericType();
                if (genericType instanceof ParameterizedType pt) {
                    Type[] args = pt.getActualTypeArguments();
                    if (args.length == 2 && args[0] == expectedKeyType && args[1] == ServerPlayer.class) {
                        f.setAccessible(true);
                        return f;
                    }
                }
            }
            return null;
        }
    }

    private static Field findLatencyField() {
        try {
            Field f = ServerCommonPacketListenerImpl.class.getDeclaredField("latency");
            f.setAccessible(true);
            return f;
        } catch (NoSuchFieldException ignored) {
            for (Field f : ServerCommonPacketListenerImpl.class.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && f.getType() == int.class) {
                    f.setAccessible(true);
                    return f;
                }
            }
            return null;
        }
    }

    private static void setConnectionLatency(ServerPlayer player, int latency) {
        if (LATENCY_FIELD == null || player == null || player.connection == null) {
            return;
        }
        try {
            LATENCY_FIELD.setInt(player.connection, latency);
        } catch (Exception ignored) {
        }
    }

    private Plugin getPluginInstance() {
        Plugin plugin = pluginInstance;
        if (plugin == null) {
            plugin = Bukkit.getPluginManager().getPlugin("fozminespoof-core");
            if (plugin == null) {
                plugin = org.bukkit.plugin.java.JavaPlugin.getProvidingPlugin(getClass());
            }
            pluginInstance = plugin;
        }
        return plugin;
    }

    private void ensureSpawnLocationListenerRegistered(Plugin plugin) {
        if (plugin == null || !plugin.isEnabled()) {
            return;
        }
        if (spawnLocationListenerRegistered.compareAndSet(false, true)) {
            try {
                Bukkit.getPluginManager().registerEvents(new Listener() {
                    @EventHandler(priority = EventPriority.HIGHEST)
                    public void onBotSpawnLocation(PlayerSpawnLocationEvent event) {
                        Location target = pendingSpawnLocations.get(event.getPlayer().getUniqueId());
                        if (target != null) {
                            event.setSpawnLocation(target.clone());
                        }
                    }

                    @EventHandler(priority = EventPriority.MONITOR)
                    public void onFakePlayerRespawn(PlayerRespawnEvent event) {
                        UUID uuid = event.getPlayer().getUniqueId();
                        if (!respawnReplacingUuids.contains(uuid) && activeFakePlayers.containsKey(uuid)) {
                            boolean wasMortal = isBotMortalMode(uuid);
                            if (event.getPlayer() instanceof CraftPlayer craftPlayer) {
                                activeFakePlayers.put(uuid, craftPlayer.getHandle());
                                if (wasMortal) {
                                    setBotMortalMode(uuid, true);
                                }
                            }
                        }
                    }
                }, plugin);
            } catch (RuntimeException e) {
                spawnLocationListenerRegistered.set(false);
                throw e;
            }
        }
    }

    private void abortPrePlaceSpawn(UUID uuid, ServerPlayer fakePlayer, Player bukkitPlayer, Plugin plugin) {
        activeFakePlayers.remove(uuid, fakePlayer);
        if (plugin != null && bukkitPlayer != null) {
            bukkitPlayer.removeMetadata("NPC", plugin);
        }
        if (fakePlayer.connection != null && fakePlayer.connection.connection != null) {
            Connection conn = fakePlayer.connection.connection;
            if (conn instanceof FakeNetworkManager fakeNet) {
                fakeNet.closeFakeChannel();
            } else if (conn.channel instanceof EmbeddedChannel embedded) {
                try {
                    embedded.finishAndReleaseAll();
                } catch (Exception ignored) {
                }
            }
        }
    }

    @Override
    public Player spawnPlayer(String name, UUID uuid, Location loc, boolean hideTab) {
        return spawnPlayer(name, uuid, loc, hideTab, null);
    }

    @Override
    public Player spawnPlayer(String name, UUID uuid, Location loc, boolean hideTab, Predicate<Player> prePlaceCheck) {
        if (name == null || uuid == null || loc == null || loc.getWorld() == null) {
            Bukkit.getLogger().log(Level.WARNING, "[NMSBridge_v1_20_4] spawnPlayer aborted: null name, uuid, location, or world");
            return null;
        }

        DebugLogger.log(Bukkit.getLogger(), "NMSBridge_v1_20_4: spawnPlayer(%s, %s, hideTab=%s)", name, uuid, hideTab);

        if (activeFakePlayers.containsKey(uuid)) {
            despawnPlayer(uuid);
        }

        MinecraftServer server = ((CraftServer) Bukkit.getServer()).getServer();
        ServerLevel level = ((CraftWorld) loc.getWorld()).getHandle();

        ServerPlayer fakePlayer = FakePlayerFactory.create(server, level, name, uuid, loc);
        activeFakePlayers.put(uuid, fakePlayer);

        Player bukkitPlayer = fakePlayer.getBukkitEntity();
        bukkitPlayer.setPersistent(false);
        Plugin plugin = getPluginInstance();
        if (plugin != null) {
            bukkitPlayer.setMetadata("NPC", new FixedMetadataValue(plugin, true));
        }

        if (prePlaceCheck != null) {
            boolean allowed;
            try {
                allowed = prePlaceCheck.test(bukkitPlayer);
            } catch (RuntimeException e) {
                abortPrePlaceSpawn(uuid, fakePlayer, bukkitPlayer, plugin);
                throw e;
            }
            if (!allowed) {
                abortPrePlaceSpawn(uuid, fakePlayer, bukkitPlayer, plugin);
                return null;
            }
        }

        ensureSpawnLocationListenerRegistered(plugin);
        pendingSpawnLocations.put(uuid, loc.clone());
        try {
            Connection connection = fakePlayer.connection.connection;
            CommonListenerCookie cookie = CommonListenerCookie.createInitial(fakePlayer.getGameProfile());
            server.getPlayerList().placeNewPlayer(connection, fakePlayer, cookie);
        } catch (RuntimeException e) {
            activeFakePlayers.remove(uuid, fakePlayer);
            cleanupFakePlayer(server, fakePlayer);
            throw e;
        } finally {
            pendingSpawnLocations.remove(uuid);
        }

        int initialLatency = ThreadLocalRandom.current().nextInt(20, 201);
        setConnectionLatency(fakePlayer, initialLatency);

        FakePlayerPacketSender packetSender = new FakePlayerPacketSender(server.getPlayerList());
        packetSender.sendSpawnPackets(fakePlayer, name, hideTab);
        if (hideTab) {
            hiddenTabUuids.add(uuid);
        } else {
            hiddenTabUuids.remove(uuid);
        }

        DebugLogger.log(Bukkit.getLogger(), "NMSBridge_v1_20_4: spawnPlayer completed for %s", name);

        return bukkitPlayer;
    }

    @Override
    public void despawnPlayer(UUID uuid) {
        if (uuid == null) return;
        DebugLogger.log(Bukkit.getLogger(), "NMSBridge_v1_20_4: despawnPlayer(%s)", uuid);

        ServerPlayer fakePlayer = activeFakePlayers.remove(uuid);
        hiddenTabUuids.remove(uuid);
        if (fakePlayer == null) {
            DebugLogger.log(Bukkit.getLogger(), "NMSBridge_v1_20_4: despawnPlayer(%s) not found", uuid);
            return;
        }

        MinecraftServer server = ((CraftServer) Bukkit.getServer()).getServer();

        FakePlayerPacketSender packetSender = new FakePlayerPacketSender(server.getPlayerList());
        packetSender.sendDespawnPackets(uuid, fakePlayer.getId());

        cleanupFakePlayer(server, fakePlayer);

        DebugLogger.log(Bukkit.getLogger(), "NMSBridge_v1_20_4: despawnPlayer completed for %s", uuid);
    }

    @Override
    public void updatePlayerSkin(UUID uuid, String texture, String signature, boolean hideTab) {
        updatePlayerSkinAndGet(uuid, texture, signature, hideTab);
    }

    @Override
    public Player updatePlayerSkinAndGet(UUID uuid, String texture, String signature, boolean hideTab) {
        if (uuid == null || texture == null || texture.isBlank()) {
            DebugLogger.log(Bukkit.getLogger(), "NMSBridge_v1_20_4: updatePlayerSkinAndGet(%s) skipped - invalid uuid or blank texture", uuid);
            return null;
        }

        DebugLogger.log(Bukkit.getLogger(), "NMSBridge_v1_20_4: updatePlayerSkinAndGet(%s, hideTab=%s)", uuid, hideTab);

        ServerPlayer oldPlayer = activeFakePlayers.get(uuid);
        if (oldPlayer == null) {
            DebugLogger.log(Bukkit.getLogger(), "NMSBridge_v1_20_4: updatePlayerSkinAndGet(%s) player not found", uuid);
            return null;
        }

        boolean wasMortal = isBotMortalMode(uuid);
        SurvivalStateSnapshot survivalSnapshot = wasMortal ? captureSurvivalState(oldPlayer.getBukkitEntity()) : null;
        MinecraftServer server = ((CraftServer) Bukkit.getServer()).getServer();
        ServerLevel level = oldPlayer.serverLevel();
        Location currentLoc = oldPlayer.getBukkitEntity().getLocation();
        String name = oldPlayer.getGameProfile().getName();
        int prevLatency = oldPlayer.connection != null ? oldPlayer.connection.latency() : 0;
        int preservedLatency = prevLatency > 0 ? prevLatency : ThreadLocalRandom.current().nextInt(20, 201);

        FakePlayerPacketSender packetSender = new FakePlayerPacketSender(server.getPlayerList());

        skinUpdatingUuids.add(uuid);
        try {
            packetSender.sendDespawnPackets(uuid, oldPlayer.getId());
            cleanupFakePlayer(server, oldPlayer);

            ServerPlayer newPlayer = FakePlayerFactory.create(server, level, name, uuid, currentLoc, texture, signature);
            activeFakePlayers.put(uuid, newPlayer);

            Player bukkitPlayer = newPlayer.getBukkitEntity();
            bukkitPlayer.setPersistent(false);
            Plugin plugin = getPluginInstance();
            if (plugin != null) {
                bukkitPlayer.setMetadata("NPC", new FixedMetadataValue(plugin, true));
            }

            ensureSpawnLocationListenerRegistered(plugin);
            pendingSpawnLocations.put(uuid, currentLoc.clone());
            try {
                Connection connection = newPlayer.connection.connection;
                CommonListenerCookie cookie = CommonListenerCookie.createInitial(newPlayer.getGameProfile());
                server.getPlayerList().placeNewPlayer(connection, newPlayer, cookie);
            } catch (RuntimeException e) {
                activeFakePlayers.remove(uuid, newPlayer);
                cleanupFakePlayer(server, newPlayer);
                throw e;
            } finally {
                pendingSpawnLocations.remove(uuid);
            }

            setConnectionLatency(newPlayer, preservedLatency);
            if (wasMortal) {
                setBotMortalMode(uuid, true);
                restoreSurvivalState(bukkitPlayer, survivalSnapshot);
            }
            if (hideTab) {
                hiddenTabUuids.add(uuid);
            } else {
                hiddenTabUuids.remove(uuid);
            }
            packetSender.sendSpawnPackets(newPlayer, name, hideTab);

            Bukkit.getLogger().log(Level.INFO, "[NMSBridge] Updated skin for player '" + name + "'");
            DebugLogger.log(Bukkit.getLogger(), "NMSBridge_v1_20_4: updatePlayerSkinAndGet completed for %s", name);
            return bukkitPlayer;
        } catch (RuntimeException e) {
            activeFakePlayers.remove(uuid, oldPlayer);
            throw e;
        } finally {
            skinUpdatingUuids.remove(uuid);
        }
    }

    @Override
    public boolean isSkinUpdating(UUID uuid) {
        return uuid != null && skinUpdatingUuids.contains(uuid);
    }

    @Override
    public void sendKeepAlivePackets() {
        sendKeepAlivePackets(false);
    }

    @Override
    public void sendKeepAlivePackets(boolean hideTab) {
        if (activeFakePlayers.isEmpty()) {
            DebugLogger.logFine(Bukkit.getLogger(), "NMSBridge_v1_20_4: sendKeepAlivePackets - no active players");
            return;
        }

        DebugLogger.log(Bukkit.getLogger(), "NMSBridge_v1_20_4: sendKeepAlivePackets - %d active players (hideTab=%s)",
                activeFakePlayers.size(), hideTab);

        MinecraftServer server = ((CraftServer) Bukkit.getServer()).getServer();
        if (server == null) {
            DebugLogger.log(Bukkit.getLogger(), "NMSBridge_v1_20_4: sendKeepAlivePackets - server is null");
            return;
        }

        FakePlayerPacketSender packetSender = new FakePlayerPacketSender(server.getPlayerList());

        activeFakePlayers.forEach((uuid, fakePlayer) ->
                packetSender.sendSpawnPackets(fakePlayer, fakePlayer.getGameProfile().getName(), hideTab)
        );

        DebugLogger.logFine(Bukkit.getLogger(), "NMSBridge_v1_20_4: sendKeepAlivePackets completed");
    }

    @Override
    public void broadcastNMSChat(Player player, String message) {
        if (player == null || message == null || message.trim().isEmpty()) {
            DebugLogger.logFine(Bukkit.getLogger(), "NMSBridge_v1_20_4: broadcastNMSChat - invalid input");
            return;
        }

        DebugLogger.log(Bukkit.getLogger(), "NMSBridge_v1_20_4: broadcastNMSChat - %s: %s", player.getName(), message);

        try {
            MinecraftServer server = ((CraftServer) Bukkit.getServer()).getServer();

            net.minecraft.network.chat.Component[] components = CraftChatMessage.fromString(message);
            if (components.length == 0) {
                return;
            }

            net.minecraft.network.chat.MutableComponent finalComponent = net.minecraft.network.chat.Component.empty();
            for (net.minecraft.network.chat.Component comp : components) {
                finalComponent.append(comp);
            }

            server.getPlayerList().broadcastSystemMessage(finalComponent, false);
            DebugLogger.logFine(Bukkit.getLogger(), "NMSBridge_v1_20_4: broadcastNMSChat - sent");

        } catch (Exception e) {
            Bukkit.getLogger().log(Level.SEVERE, "[NMSBridge] Failed to broadcast NMS chat for player " + player.getName() + ": " + e.getMessage(), e);
            DebugLogger.log(Bukkit.getLogger(), "NMSBridge_v1_20_4: broadcastNMSChat - error: %s", e.getMessage());
        }
    }

    @Override
    public void updatePlayerLatency(UUID uuid, int latency) {
        if (uuid == null) return;
        ServerPlayer fakePlayer = activeFakePlayers.get(uuid);
        if (fakePlayer == null) return;

        setConnectionLatency(fakePlayer, latency);

        MinecraftServer server = ((CraftServer) Bukkit.getServer()).getServer();
        ClientboundPlayerInfoUpdatePacket.Entry entry = new ClientboundPlayerInfoUpdatePacket.Entry(
                fakePlayer.getUUID(),
                fakePlayer.getGameProfile(),
                true,
                latency,
                fakePlayer.gameMode.getGameModeForPlayer(),
                fakePlayer.getTabListDisplayName(),
                null
        );

        ClientboundPlayerInfoUpdatePacket latencyPacket = new ClientboundPlayerInfoUpdatePacket(
                EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LATENCY),
                List.of(entry)
        );

        FakePlayerPacketSender packetSender = new FakePlayerPacketSender(server.getPlayerList());
        packetSender.sendLatencyPacket(fakePlayer.getUUID(), latencyPacket);
    }

    @Override
    public int getFakePlayersCount() {
        int count = activeFakePlayers.size();
        DebugLogger.logFine(Bukkit.getLogger(), "NMSBridge_v1_20_4: getFakePlayersCount = %d", count);
        return count;
    }

    @Override
    public boolean isFakePlayer(UUID uuid) {
        boolean isFake = uuid != null && activeFakePlayers.containsKey(uuid);
        DebugLogger.logFine(Bukkit.getLogger(), "NMSBridge_v1_20_4: isFakePlayer(%s) = %b", uuid, isFake);
        return isFake;
    }

    @Override
    public void setBotMortalMode(UUID uuid, boolean mortal) {
        if (uuid == null) return;
        ServerPlayer fakePlayer = activeFakePlayers.get(uuid);
        if (fakePlayer == null) return;

        if (fakePlayer instanceof FakeServerPlayer fsp) {
            fsp.setMortalMode(mortal);
        } else {
            fakePlayer.setInvulnerable(!mortal);
        }

        Player bukkitPlayer = fakePlayer.getBukkitEntity();
        if (bukkitPlayer != null) {
            bukkitPlayer.setInvulnerable(!mortal);
            if (mortal && bukkitPlayer.getGameMode() != org.bukkit.GameMode.SURVIVAL) {
                bukkitPlayer.setGameMode(org.bukkit.GameMode.SURVIVAL);
            }
        }
    }

    @Override
    public boolean isBotMortalMode(UUID uuid) {
        if (uuid == null) return false;
        ServerPlayer fakePlayer = activeFakePlayers.get(uuid);
        return fakePlayer instanceof FakeServerPlayer fsp && fsp.isMortalMode();
    }

    @Override
    public Player respawnFakePlayer(UUID uuid) {
        if (uuid == null) return null;
        ServerPlayer oldPlayer = activeFakePlayers.get(uuid);
        if (oldPlayer == null) return null;

        boolean wasMortal = isBotMortalMode(uuid);
        boolean hideTab = hiddenTabUuids.contains(uuid);
        MinecraftServer server = ((CraftServer) Bukkit.getServer()).getServer();
        ServerLevel level = oldPlayer.serverLevel();
        Location respawnLoc = (level != null && level.getWorld() != null)
                ? level.getWorld().getSpawnLocation()
                : oldPlayer.getBukkitEntity().getLocation();
        String name = oldPlayer.getGameProfile().getName();
        String[] tex = extractTextureAndSignature(oldPlayer);
        int prevLatency = oldPlayer.connection != null ? oldPlayer.connection.latency() : 0;
        int preservedLatency = prevLatency > 0 ? prevLatency : ThreadLocalRandom.current().nextInt(20, 201);

        FakePlayerPacketSender packetSender = new FakePlayerPacketSender(server.getPlayerList());
        respawnReplacingUuids.add(uuid);
        try {
            packetSender.sendDespawnPackets(uuid, oldPlayer.getId());
            cleanupFakePlayer(server, oldPlayer);

            ServerPlayer newPlayer = FakePlayerFactory.create(server, level, name, uuid, respawnLoc, tex[0], tex[1]);
            activeFakePlayers.put(uuid, newPlayer);

            Player bukkitPlayer = newPlayer.getBukkitEntity();
            bukkitPlayer.setPersistent(false);
            Plugin plugin = getPluginInstance();
            if (plugin != null) {
                bukkitPlayer.setMetadata("NPC", new FixedMetadataValue(plugin, true));
            }

            ensureSpawnLocationListenerRegistered(plugin);
            pendingSpawnLocations.put(uuid, respawnLoc.clone());
            try {
                Connection connection = newPlayer.connection.connection;
                CommonListenerCookie cookie = CommonListenerCookie.createInitial(newPlayer.getGameProfile());
                server.getPlayerList().placeNewPlayer(connection, newPlayer, cookie);
            } catch (RuntimeException e) {
                activeFakePlayers.remove(uuid, newPlayer);
                cleanupFakePlayer(server, newPlayer);
                throw e;
            } finally {
                pendingSpawnLocations.remove(uuid);
            }

            setConnectionLatency(newPlayer, preservedLatency);
            if (wasMortal) {
                setBotMortalMode(uuid, true);
            }
            packetSender.sendSpawnPackets(newPlayer, name, hideTab);
            return bukkitPlayer;
        } finally {
            respawnReplacingUuids.remove(uuid);
        }
    }

    private static String[] extractTextureAndSignature(ServerPlayer player) {
        if (player == null || player.getGameProfile() == null) {
            return new String[]{null, null};
        }
        Collection<Property> props = player.getGameProfile().getProperties().get("textures");
        if (props != null) {
            for (Property prop : props) {
                if (prop != null) {
                    return new String[]{prop.value(), prop.signature()};
                }
            }
        }
        return new String[]{null, null};
    }

    private record SurvivalStateSnapshot(
            double health,
            int foodLevel,
            float saturation,
            float exhaustion,
            int heldSlot,
            ItemStack[] contents,
            Collection<PotionEffect> effects,
            int fireTicks,
            float fallDistance
    ) {}

    private static SurvivalStateSnapshot captureSurvivalState(Player oldBukkit) {
        if (oldBukkit == null) {
            return null;
        }
        ItemStack[] raw = oldBukkit.getInventory().getContents();
        ItemStack[] cloned = new ItemStack[raw.length];
        for (int i = 0; i < raw.length; i++) {
            cloned[i] = raw[i] != null ? raw[i].clone() : null;
        }
        return new SurvivalStateSnapshot(
                oldBukkit.getHealth(),
                oldBukkit.getFoodLevel(),
                oldBukkit.getSaturation(),
                oldBukkit.getExhaustion(),
                oldBukkit.getInventory().getHeldItemSlot(),
                cloned,
                new ArrayList<>(oldBukkit.getActivePotionEffects()),
                oldBukkit.getFireTicks(),
                oldBukkit.getFallDistance()
        );
    }

    @SuppressWarnings("deprecation")
    private static void restoreSurvivalState(Player newBukkit, SurvivalStateSnapshot snap) {
        if (newBukkit == null || snap == null) {
            return;
        }
        try {
            if (snap.contents() != null) {
                ItemStack[] copy = new ItemStack[snap.contents().length];
                for (int i = 0; i < snap.contents().length; i++) {
                    copy[i] = snap.contents()[i] != null ? snap.contents()[i].clone() : null;
                }
                newBukkit.getInventory().setContents(copy);
            }
            newBukkit.getInventory().setHeldItemSlot(snap.heldSlot());
        } catch (Throwable ignored) {
        }
        try {
            double maxHp = newBukkit.getMaxHealth();
            if (snap.health() > 0.0 && maxHp > 0.0) {
                newBukkit.setHealth(Math.min(snap.health(), maxHp));
            }
            newBukkit.setFoodLevel(Math.max(0, Math.min(20, snap.foodLevel())));
            newBukkit.setSaturation(snap.saturation());
            newBukkit.setExhaustion(snap.exhaustion());
            newBukkit.setFireTicks(snap.fireTicks());
            newBukkit.setFallDistance(snap.fallDistance());
        } catch (Throwable ignored) {
        }
        try {
            if (snap.effects() != null && !snap.effects().isEmpty()) {
                newBukkit.addPotionEffects(snap.effects());
            }
        } catch (Throwable ignored) {
        }
    }

    private void cleanupFakePlayer(MinecraftServer server, ServerPlayer fakePlayer) {
        if (fakePlayer == null) return;

        CraftPlayer bukkitPlayer = fakePlayer.getBukkitEntity();
        if (bukkitPlayer != null) {
            Plugin plugin = getPluginInstance();
            if (plugin != null) {
                bukkitPlayer.removeMetadata("NPC", plugin);
            }
        }

        PlayerList playerList = server.getPlayerList();
        playerList.getPlayers().remove(fakePlayer);
        removeFromPlayerListMaps(playerList, fakePlayer);

        try {
            server.getCustomBossEvents().onPlayerDisconnect(fakePlayer);
        } catch (Exception ignored) {
        }
        try {
            CraftServer craftServer = (CraftServer) Bukkit.getServer();
            if (craftServer.getScoreboardManager() != null && bukkitPlayer != null) {
                craftServer.getScoreboardManager().removePlayer(bukkitPlayer);
            }
        } catch (Exception ignored) {
        }
        try {
            fakePlayer.getAdvancements().stopListening();
        } catch (Exception ignored) {
        }
        try {
            fakePlayer.retireScheduler();
        } catch (Exception ignored) {
        }

        ServerLevel level = fakePlayer.serverLevel();
        if (level != null) {
            level.removePlayerImmediately(fakePlayer, Entity.RemovalReason.DISCARDED);
        }
        fakePlayer.discard();

        if (fakePlayer.connection != null && fakePlayer.connection.connection != null) {
            Connection conn = fakePlayer.connection.connection;
            if (conn instanceof FakeNetworkManager fakeNet) {
                fakeNet.closeFakeChannel();
            } else if (conn.channel instanceof EmbeddedChannel embedded) {
                try {
                    embedded.finishAndReleaseAll();
                    embedded.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void removeFromPlayerListMaps(PlayerList playerList, ServerPlayer fakePlayer) {
        UUID uuid = fakePlayer.getUUID();
        if (PLAYERS_BY_UUID_FIELD != null) {
            try {
                Map<UUID, ServerPlayer> byUuid = (Map<UUID, ServerPlayer>) PLAYERS_BY_UUID_FIELD.get(playerList);
                if (byUuid != null && byUuid.get(uuid) == fakePlayer) {
                    byUuid.remove(uuid);
                }
            } catch (Exception ignored) {
            }
        }
        if (PLAYERS_BY_NAME_FIELD != null) {
            try {
                Map<String, ServerPlayer> byName = (Map<String, ServerPlayer>) PLAYERS_BY_NAME_FIELD.get(playerList);
                String key = fakePlayer.getScoreboardName().toLowerCase(Locale.ROOT);
                if (byName != null && byName.get(key) == fakePlayer) {
                    byName.remove(key);
                }
            } catch (Exception ignored) {
            }
        }
    }
}
