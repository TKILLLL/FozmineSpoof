package org.phantam.fozminespoofapi;

import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.UUID;
import java.util.function.Predicate;

/**
 * Core bridge interface between the plugin core and version-specific NMS implementations.
 * <p>
 * This interface defines the contract for creating, managing, and controlling fake players
 * (NPCs) across different Minecraft versions.
 */
public interface FozminespoofApi {

    /**
     * Spawns a fake player into the server world.
     *
     * @param name    the display name of the fake player
     * @param uuid    the UUID to assign (must be unique)
     * @param loc     the spawn location (world + coordinates)
     * @param hideTab if true, the fake player will not appear in the tab list
     * @return the Bukkit Player representation of the spawned fake player
     */
    Player spawnPlayer(String name, UUID uuid, Location loc, boolean hideTab);

    /**
     * Spawns a fake player into the server world, evaluating an optional pre-placement check
     * (such as {@code PlayerLoginEvent}) after entity construction and before
     * {@code PlayerList.placeNewPlayer} fires {@code PlayerJoinEvent}.
     *
     * @param name          the display name of the fake player
     * @param uuid          the UUID to assign (must be unique)
     * @param loc           the spawn location (world + coordinates)
     * @param hideTab       if true, the fake player will not appear in the tab list
     * @param prePlaceCheck optional predicate invoked before joining the world; returning
     *                      {@code false} aborts spawning without firing join events
     * @return the Bukkit Player representation of the spawned fake player, or {@code null} if aborted
     */
    default Player spawnPlayer(String name, UUID uuid, Location loc, boolean hideTab,
                               Predicate<Player> prePlaceCheck) {
        Player player = spawnPlayer(name, uuid, loc, hideTab);
        if (player != null && prePlaceCheck != null && !prePlaceCheck.test(player)) {
            despawnPlayer(uuid);
            return null;
        }
        return player;
    }

    /**
     * Despawns and removes a fake player from the world and server's player list.
     *
     * @param uuid the UUID of the fake player to remove
     */
    void despawnPlayer(UUID uuid);

    /**
     * Updates the skin texture of an existing fake player.
     *
     * @param uuid      the UUID of the target fake player
     * @param texture   the base64 encoded texture string from Mojang API
     * @param signature the signature associated with the texture
     * @param hideTab   if true, the fake player will not appear in the tab list
     */
    void updatePlayerSkin(UUID uuid, String texture, String signature, boolean hideTab);

    /**
     * Updates the skin texture of an existing fake player and returns the refreshed Bukkit Player handle.
     * <p>
     * Version bridges that replace the underlying entity when applying a skin must override this
     * method and return the replacement {@link Player} so registries can refresh their entity reference.
     *
     * @param uuid      the UUID of the target fake player
     * @param texture   the base64 encoded texture string from Mojang API
     * @param signature the signature associated with the texture
     * @param hideTab   if true, the fake player will not appear in the tab list
     * @return the updated Bukkit Player entity, or {@code null} if missing or invalid
     */
    default Player updatePlayerSkinAndGet(UUID uuid, String texture, String signature, boolean hideTab) {
        updatePlayerSkin(uuid, texture, signature, hideTab);
        return null;
    }

    /**
     * Checks whether a fake player is currently undergoing an in-progress skin replacement.
     *
     * @param uuid the UUID to check
     * @return true if a skin update is currently replacing this fake player
     */
    default boolean isSkinUpdating(UUID uuid) {
        return false;
    }

    /**
     * Returns the number of currently active (spawned) fake players.
     *
     * @return active fake player count
     */
    int getFakePlayersCount();

    /**
     * Checks if a specific UUID belongs to an active fake player.
     *
     * @param uuid the UUID to check
     * @return true if the UUID belongs to an active bot
     */
    boolean isFakePlayer(UUID uuid);

    /**
     * Checks if a Player entity is a fake player managed by this plugin.
     *
     * @param player the Player entity to check
     * @return true if the player is a fake player
     */
    default boolean isFakePlayer(Player player) {
        return player != null && isFakePlayer(player.getUniqueId());
    }

    /**
     * Forces a resend of all spawn and tablist packets for active fake players.
     */
    void sendKeepAlivePackets();

    /**
     * Forces a resend of all spawn and tablist packets for active fake players,
     * respecting whether fake players should be hidden from the tab list.
     *
     * @param hideTab if true, fake players will remain hidden from the tab list
     */
    default void sendKeepAlivePackets(boolean hideTab) {
        sendKeepAlivePackets();
    }

    /**
     * Broadcasts a chat message as if it originated from the given player, using NMS packets.
     *
     * @param player  the fake player who is speaking
     * @param message the chat message to broadcast
     */
    void broadcastNMSChat(Player player, String message);

    /**
     * Broadcasts latency update packets to refresh a fake player's ping bar on clients.
     *
     * @param uuid    the UUID of the fake player
     * @param latency the new ping value in milliseconds
     */
    void updatePlayerLatency(UUID uuid, int latency);

    /**
     * Toggles mortal (survival) mode for an active fake player.
     * When disabled (default), the bot remains in passive god-mode.
     *
     * @param uuid   the UUID of the fake player
     * @param mortal true to enable mortal survival mode, false to restore god-mode
     */
    default void setBotMortalMode(UUID uuid, boolean mortal) {
    }

    /**
     * Checks whether an active fake player is currently in mortal (survival) mode.
     *
     * @param uuid the UUID of the fake player
     * @return true if mortal mode is enabled, false otherwise
     */
    default boolean isBotMortalMode(UUID uuid) {
        return false;
    }

    /**
     * Respawns an active fake player cleanly while preserving fake-player entity tracking,
     * mortality state, and {@code PlayerList} consistency.
     *
     * @param uuid the UUID of the fake player to respawn
     * @return the respawned Bukkit {@link Player} handle, or {@code null} if missing or unsupported
     */
    default Player respawnFakePlayer(UUID uuid) {
        return null;
    }
}