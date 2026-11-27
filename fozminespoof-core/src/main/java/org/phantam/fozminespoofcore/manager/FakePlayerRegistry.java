package org.phantam.fozminespoofcore.manager;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofapi.utils.DebugLogger;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe registry for online fake players.
 * Maintains an atomic mapping from lowercase name to both the data object and Bukkit Player entity.
 */
public class FakePlayerRegistry {

    private record Entry(FakePlayerData data, Player entity) {}

    private final Map<String, Entry> onlineBots = new ConcurrentHashMap<>();

    /**
     * Registers a fake player as online.
     *
     * @param data   the player data
     * @param entity the Bukkit Player entity
     */
    public void register(FakePlayerData data, Player entity) {
        Objects.requireNonNull(data, "data");
        String key = keyOf(data.getName());
        onlineBots.put(key, new Entry(data, entity));
        if (DebugLogger.isDebugEnabled()) {
            DebugLogger.logFine(Bukkit.getLogger(), "FakePlayerRegistry: registered %s (uuid=%s)",
                    data.getName(), data.getUuid());
        }
    }

    /**
     * Atomically updates the Bukkit Player entity reference for an already-registered online bot
     * (e.g., after an NMS bridge skin update replaces the underlying ServerPlayer).
     *
     * @param name      the bot name
     * @param newEntity the replacement Bukkit Player entity
     */
    public void updateEntity(String name, Player newEntity) {
        if (name == null || newEntity == null) {
            return;
        }
        String key = keyOf(name);
        Entry updated = onlineBots.computeIfPresent(key, (k, existing) -> new Entry(existing.data(), newEntity));
        if (updated != null && DebugLogger.isDebugEnabled()) {
            DebugLogger.logFine(Bukkit.getLogger(), "FakePlayerRegistry: updated entity reference for %s", name);
        }
    }

    /**
     * Unregisters a fake player (removes from online state).
     *
     * @param name the player name
     */
    public void unregister(String name) {
        if (name == null) return;
        String key = keyOf(name);
        Entry removed = onlineBots.remove(key);
        if (DebugLogger.isDebugEnabled()) {
            if (removed != null) {
                DebugLogger.logFine(Bukkit.getLogger(), "FakePlayerRegistry: unregistered %s", name);
            } else {
                DebugLogger.logFine(Bukkit.getLogger(), "FakePlayerRegistry: unregister called for %s but not found", name);
            }
        }
    }

    /**
     * Clears all registrations.
     */
    public void clearAll() {
        int size = onlineBots.size();
        onlineBots.clear();
        if (DebugLogger.isDebugEnabled()) {
            DebugLogger.log(Bukkit.getLogger(), "FakePlayerRegistry: cleared all (%d entries)", size);
        }
    }

    /**
     * Returns the data for a given name, or null if not online.
     *
     * @param name the player name
     * @return the data, or null
     */
    public FakePlayerData getData(String name) {
        if (name == null) return null;
        Entry entry = onlineBots.get(keyOf(name));
        FakePlayerData data = (entry != null) ? entry.data() : null;
        if (DebugLogger.isDebugEnabled()) {
            DebugLogger.logFine(Bukkit.getLogger(), "FakePlayerRegistry: getData %s -> %s",
                    name, data != null ? "found" : "null");
        }
        return data;
    }

    /**
     * Returns the Bukkit Player entity for a given name, or null if not online.
     *
     * @param name the player name
     * @return the Player, or null
     */
    public Player getEntity(String name) {
        if (name == null) return null;
        Entry entry = onlineBots.get(keyOf(name));
        Player player = (entry != null) ? entry.entity() : null;
        if (DebugLogger.isDebugEnabled()) {
            DebugLogger.logFine(Bukkit.getLogger(), "FakePlayerRegistry: getEntity %s -> %s",
                    name, player != null ? "found" : "null");
        }
        return player;
    }

    /**
     * Returns a collection of all online player names in their canonical casing.
     *
     * @return collection of canonical names
     */
    public Collection<String> getOnlineNames() {
        List<String> names = new ArrayList<>(onlineBots.size());
        for (Entry entry : onlineBots.values()) {
            if (entry != null && entry.data() != null && entry.data().getName() != null) {
                names.add(entry.data().getName());
            }
        }
        if (DebugLogger.isDebugEnabled()) {
            DebugLogger.logFine(Bukkit.getLogger(), "FakePlayerRegistry: getOnlineNames -> %d names", names.size());
        }
        return names;
    }

    /**
     * Returns a collection of all online player data objects.
     *
     * @return collection of data
     */
    public Collection<FakePlayerData> getOnlineData() {
        List<FakePlayerData> data = new ArrayList<>(onlineBots.size());
        for (Entry entry : onlineBots.values()) {
            if (entry != null && entry.data() != null) {
                data.add(entry.data());
            }
        }
        if (DebugLogger.isDebugEnabled()) {
            DebugLogger.logFine(Bukkit.getLogger(), "FakePlayerRegistry: getOnlineData -> %d bots", data.size());
        }
        return data;
    }

    /**
     * Checks if a player is currently online (registered).
     *
     * @param name the player name
     * @return true if online
     */
    public boolean isOnline(String name) {
        boolean online = name != null && onlineBots.containsKey(keyOf(name));
        if (DebugLogger.isDebugEnabled()) {
            DebugLogger.logFine(Bukkit.getLogger(), "FakePlayerRegistry: isOnline %s -> %s", name, online);
        }
        return online;
    }

    private static String keyOf(String name) {
        return Objects.requireNonNull(name, "name").toLowerCase(Locale.ROOT);
    }
}
