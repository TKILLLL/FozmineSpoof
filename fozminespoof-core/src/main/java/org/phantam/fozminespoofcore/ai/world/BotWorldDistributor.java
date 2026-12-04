package org.phantam.fozminespoofcore.ai.world;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;
import org.phantam.fozminespoofcore.config.ConfigManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Resolves eligible survival worlds (always excluding {@code botworld} and configured blacklists),
 * distributes bots via {@link StaggeredWorldPlacementQueue}, and safely returns bots to {@code botworld}
 * when AI behavior is disabled.
 */
public class BotWorldDistributor {

    private static final String DEFAULT_BOT_WORLD_NAME = "botworld";

    private final AiBehaviorConfig config;
    private final ConfigManager coreConfig;
    private final StaggeredWorldPlacementQueue placementQueue;
    private final Supplier<List<World>> worldSupplier;
    private final Function<String, World> worldLookup;
    private final BiConsumer<Player, Location> teleportAction;
    private final Logger logger;
    private final Random random;

    private volatile Consumer<Player> restoreGodModeCallback;
    private volatile Function<UUID, Player> liveBotLookup;

    public BotWorldDistributor(AiBehaviorConfig config,
                               ConfigManager coreConfig,
                               StaggeredWorldPlacementQueue placementQueue,
                               Logger logger) {
        this(config, coreConfig, placementQueue,
                BotWorldDistributor::defaultWorldSupplier,
                null,
                defaultTeleportAction(),
                logger,
                null);
    }

    public BotWorldDistributor(AiBehaviorConfig config,
                               ConfigManager coreConfig,
                               StaggeredWorldPlacementQueue placementQueue,
                               Supplier<List<World>> worldSupplier,
                               Function<String, World> worldLookup,
                               BiConsumer<Player, Location> teleportAction,
                               Logger logger,
                               Random random) {
        this.config = Objects.requireNonNull(config, "config");
        this.coreConfig = coreConfig;
        this.placementQueue = Objects.requireNonNull(placementQueue, "placementQueue");
        this.worldSupplier = worldSupplier != null ? worldSupplier : BotWorldDistributor::defaultWorldSupplier;
        this.worldLookup = worldLookup;
        this.teleportAction = teleportAction != null ? teleportAction : defaultTeleportAction();
        this.logger = logger != null ? logger : Logger.getLogger(BotWorldDistributor.class.getName());
        this.random = random;
    }

    /**
     * Registers the survival lifecycle callback used to restore god-mode when returning bots to {@code botworld}.
     */
    public void setRestoreGodModeCallback(Consumer<Player> restoreGodModeCallback) {
        this.restoreGodModeCallback = restoreGodModeCallback;
    }

    /**
     * Registers an optional live bot lookup (e.g., via {@code FakePlayerManager}) so queued
     * placements always resolve the latest entity handle even after async skin replacement.
     */
    public void setLiveBotLookup(Function<UUID, Player> liveBotLookup) {
        this.liveBotLookup = liveBotLookup;
    }

    /**
     * Returns all loaded worlds eligible for autonomous bot survival placement.
     * Strictly excludes {@code botworld} (even if omitted from YAML), excludes {@code worlds.world-blacklist},
     * and applies {@code worlds.active-worlds} when non-empty.
     */
    public List<World> getEligibleWorlds() {
        List<World> allWorlds = safeSupplyWorlds();
        if (allWorlds.isEmpty()) {
            return List.of();
        }

        String botWorldLower = resolveBotWorldName().toLowerCase(Locale.ROOT);
        Set<String> blacklistLower = toLowerSet(config.getWorldBlacklist());
        Set<String> activeLower = toLowerSet(config.getActiveWorlds());
        boolean filterByActive = !activeLower.isEmpty();

        List<World> eligible = new ArrayList<>();
        for (World world : allWorlds) {
            if (world == null || world.getName() == null || world.getName().isBlank()) {
                continue;
            }
            String lower = world.getName().trim().toLowerCase(Locale.ROOT);
            if (lower.equals(botWorldLower) || blacklistLower.contains(lower)) {
                continue;
            }
            if (filterByActive && !activeLower.contains(lower)) {
                continue;
            }
            eligible.add(world);
        }
        return eligible;
    }

    public List<String> getEligibleWorldNames() {
        List<World> worlds = getEligibleWorlds();
        if (worlds.isEmpty()) {
            return List.of();
        }
        List<String> names = new ArrayList<>(worlds.size());
        for (World world : worlds) {
            names.add(world.getName());
        }
        return names;
    }

    public Optional<World> pickRandomEligibleWorld() {
        List<World> eligible = getEligibleWorlds();
        if (eligible.isEmpty()) {
            return Optional.empty();
        }
        Random rng = random != null ? random : ThreadLocalRandom.current();
        World selected = eligible.get(rng.nextInt(eligible.size()));
        AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                "Selected eligible survival world '%s' (pool=%d).",
                selected.getName(), eligible.size());
        return Optional.of(selected);
    }

    /**
     * Returns {@code true} if {@code bot} is currently located in {@code botworld},
     * a blacklisted world, or a world outside {@code active-worlds} when configured.
     */
    public boolean isBotInExcludedOrBotWorld(Player bot) {
        if (bot == null) {
            return false;
        }
        World world;
        try {
            world = bot.getWorld();
        } catch (Throwable ignored) {
            return false;
        }
        if (world == null || world.getName() == null) {
            return false;
        }
        String lower = world.getName().trim().toLowerCase(Locale.ROOT);
        String botWorldLower = resolveBotWorldName().toLowerCase(Locale.ROOT);
        if (lower.equals(botWorldLower)) {
            return true;
        }
        Set<String> blacklistLower = toLowerSet(config.getWorldBlacklist());
        if (blacklistLower.contains(lower)) {
            return true;
        }
        Set<String> activeLower = toLowerSet(config.getActiveWorlds());
        return !activeLower.isEmpty() && !activeLower.contains(lower);
    }

    /**
     * Enqueues online bots that need relocation from {@code botworld} or excluded worlds into
     * eligible survival worlds, unless {@code worlds.auto-distribute} is disabled.
     *
     * @return number of bots newly enqueued
     */
    public int distributeOnlineBots(Collection<Player> bots) {
        if (!config.isAutoDistribute()) {
            AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                    "Skipped distributeOnlineBots because worlds.auto-distribute=false.");
            return 0;
        }
        if (bots == null || bots.isEmpty()) {
            return 0;
        }

        int enqueued = 0;
        for (Player bot : bots) {
            if (bot == null || !isBotOnline(bot)) {
                continue;
            }
            World currentWorld = safeGetWorld(bot);
            if (currentWorld == null || isBotInExcludedOrBotWorld(bot)) {
                if (enqueueBotPlacement(bot)) {
                    enqueued++;
                }
            }
        }
        AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                "distributeOnlineBots processed %d bots, enqueued %d for survival placement.",
                bots.size(), enqueued);
        return enqueued;
    }

    public boolean enqueueBotPlacement(Player bot) {
        return enqueueBotPlacement(bot, null);
    }

    /**
     * Enqueues a single bot for staggered safe placement into an eligible survival world.
     */
    public boolean enqueueBotPlacement(Player bot, Runnable onPlaced) {
        if (bot == null || bot.getUniqueId() == null) {
            return false;
        }
        Optional<World> initialTarget = pickRandomEligibleWorld();
        if (initialTarget.isEmpty()) {
            AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                    "Cannot enqueue placement for bot %s: no eligible survival worlds available.",
                    bot.getUniqueId());
            return false;
        }
        World chosen = initialTarget.get();
        UUID botId = bot.getUniqueId();
        boolean added = placementQueue.enqueue(
                botId,
                () -> resolveLiveBot(botId, bot),
                () -> isWorldEligible(chosen) ? chosen : pickRandomEligibleWorld().orElse(null),
                onPlaced
        );
        if (added) {
            AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                    "Queued bot %s for placement in world '%s'.", botId, chosen.getName());
        }
        return added;
    }

    private Player resolveLiveBot(UUID botId, Player fallbackBot) {
        Function<UUID, Player> lookup = this.liveBotLookup;
        if (lookup != null && botId != null) {
            try {
                Player resolved = lookup.apply(botId);
                if (resolved != null && isBotOnline(resolved)) {
                    return resolved;
                }
            } catch (Throwable ignored) {
            }
        }
        if (botId != null && Bukkit.getServer() != null) {
            try {
                Player live = Bukkit.getPlayer(botId);
                if (live != null && isBotOnline(live)) {
                    return live;
                }
            } catch (Throwable ignored) {
            }
        }
        return fallbackBot;
    }

    /**
     * Cancels all pending placements, restores legacy god-mode via the survival lifecycle callback,
     * and safely teleports online bots back to {@code botworld} (e.g., when AI behavior is toggled off).
     *
     * @return number of bots teleported back to {@code botworld}
     */
    public int returnBotsToBotWorld(Collection<Player> bots) {
        placementQueue.clear();
        if (bots == null || bots.isEmpty()) {
            AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                    "returnBotsToBotWorld cleared queue (0 bots supplied).");
            return 0;
        }

        String botWorldName = resolveBotWorldName();
        World botWorld = findWorldByName(botWorldName);
        Location botWorldSpawn = resolveBotWorldSpawn(botWorld);

        int returned = 0;
        Consumer<Player> restoreCallback = this.restoreGodModeCallback;
        for (Player bot : bots) {
            if (bot == null) {
                continue;
            }
            if (restoreCallback != null) {
                try {
                    restoreCallback.accept(bot);
                } catch (Throwable t) {
                    logger.log(Level.WARNING,
                            "[AI-WORLD] Failed restoring god-mode for bot " + bot.getUniqueId() + ": " + t.getMessage(), t);
                }
            }
            if (!isBotOnline(bot) || botWorld == null || botWorldSpawn == null) {
                continue;
            }
            World currentWorld = safeGetWorld(bot);
            if (currentWorld != null && currentWorld.getName() != null
                    && currentWorld.getName().equalsIgnoreCase(botWorldName)) {
                continue;
            }
            try {
                teleportAction.accept(bot, botWorldSpawn);
                returned++;
            } catch (Throwable t) {
                logger.log(Level.WARNING,
                        "[AI-WORLD] Failed returning bot " + bot.getUniqueId() + " to " + botWorldName + ": " + t.getMessage(), t);
            }
        }

        AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                "Returned %d/%d bots to '%s' and cleared placement queue.",
                returned, bots.size(), botWorldName);
        return returned;
    }

    public void onBotDespawn(UUID botId) {
        placementQueue.cancel(botId);
    }

    public void clear() {
        placementQueue.clear();
    }

    public void start(Plugin plugin) {
        placementQueue.start(plugin);
    }

    public void stop() {
        placementQueue.stop();
    }

    public StaggeredWorldPlacementQueue getPlacementQueue() {
        return placementQueue;
    }

    public int getPendingPlacementCount() {
        return placementQueue.getPendingCount();
    }

    public long getPlacedCount() {
        return placementQueue.getPlacedCount();
    }

    public long getPausedByTpsCount() {
        return placementQueue.getPausedByTpsCount();
    }

    public long getDeferredCount() {
        return placementQueue.getDeferredCount();
    }

    public String resolveBotWorldName() {
        if (coreConfig != null && coreConfig.getBotWorldName() != null && !coreConfig.getBotWorldName().isBlank()) {
            return coreConfig.getBotWorldName().trim();
        }
        return DEFAULT_BOT_WORLD_NAME;
    }

    private boolean isWorldEligible(World world) {
        if (world == null || world.getName() == null || world.getName().isBlank()) {
            return false;
        }
        String lower = world.getName().trim().toLowerCase(Locale.ROOT);
        if (lower.equals(resolveBotWorldName().toLowerCase(Locale.ROOT))) {
            return false;
        }
        if (toLowerSet(config.getWorldBlacklist()).contains(lower)) {
            return false;
        }
        Set<String> active = toLowerSet(config.getActiveWorlds());
        return active.isEmpty() || active.contains(lower);
    }

    private World findWorldByName(String worldName) {
        if (worldName == null || worldName.isBlank()) {
            return null;
        }
        for (World world : safeSupplyWorlds()) {
            if (world != null && world.getName() != null && world.getName().equalsIgnoreCase(worldName)) {
                return world;
            }
        }
        if (worldLookup != null) {
            try {
                return worldLookup.apply(worldName);
            } catch (Throwable ignored) {
            }
        }
        try {
            return Bukkit.getWorld(worldName);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Location resolveBotWorldSpawn(World botWorld) {
        if (botWorld == null) {
            return null;
        }
        try {
            Location spawn = botWorld.getSpawnLocation();
            if (spawn != null) {
                return spawn;
            }
        } catch (Throwable ignored) {
        }
        return new Location(botWorld, 0.5, 64.0, 0.5);
    }

    private List<World> safeSupplyWorlds() {
        try {
            List<World> worlds = worldSupplier.get();
            return worlds != null ? worlds : List.of();
        } catch (Throwable ignored) {
            return List.of();
        }
    }

    private static List<World> defaultWorldSupplier() {
        try {
            return Bukkit.getWorlds();
        } catch (Throwable ignored) {
            return List.of();
        }
    }

    private static BiConsumer<Player, Location> defaultTeleportAction() {
        return (bot, loc) -> {
            if (bot != null && loc != null) {
                bot.teleport(loc);
            }
        };
    }

    private static boolean isBotOnline(Player bot) {
        try {
            return bot.isOnline();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static World safeGetWorld(Player bot) {
        try {
            return bot.getWorld();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Set<String> toLowerSet(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Set.of();
        }
        Set<String> set = new HashSet<>(raw.size());
        for (String item : raw) {
            if (item != null && !item.isBlank()) {
                set.add(item.trim().toLowerCase(Locale.ROOT));
            }
        }
        return set;
    }
}
