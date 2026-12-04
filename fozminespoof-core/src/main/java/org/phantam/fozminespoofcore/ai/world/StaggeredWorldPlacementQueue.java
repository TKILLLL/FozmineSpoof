package org.phantam.fozminespoofcore.ai.world;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Thread-safe, deduplicated FIFO placement queue that relocates bots in throttled batches,
 * respects Paper TPS guards, and enforces bounded per-tick chunk probe budgets.
 */
public class StaggeredWorldPlacementQueue {

    public static final int DEFAULT_MAX_RETRIES = 6;

    private static final class PendingPlacement {
        final UUID botId;
        final Supplier<Player> botSupplier;
        final Supplier<World> worldSupplier;
        final Runnable onPlaced;
        int attempts;
        long nextEligibleBatch;

        PendingPlacement(UUID botId,
                         Supplier<Player> botSupplier,
                         Supplier<World> worldSupplier,
                         Runnable onPlaced,
                         long nextEligibleBatch) {
            this.botId = botId;
            this.botSupplier = botSupplier;
            this.worldSupplier = worldSupplier;
            this.onPlaced = onPlaced;
            this.attempts = 0;
            this.nextEligibleBatch = nextEligibleBatch;
        }
    }

    private final AiBehaviorConfig config;
    private final LoadedChunkSafeLocator locator;
    private final DoubleSupplier tpsSupplier;
    private final BiConsumer<Player, Location> teleportAction;
    private final Logger logger;
    private final int maxRetries;

    private final Object queueLock = new Object();
    private final LinkedHashMap<UUID, PendingPlacement> pendingMap = new LinkedHashMap<>();

    private final AtomicLong batchSequence = new AtomicLong(0L);
    private final AtomicLong placedCount = new AtomicLong(0L);
    private final AtomicLong pausedByTpsCount = new AtomicLong(0L);
    private final AtomicLong deferredCount = new AtomicLong(0L);
    private final AtomicLong droppedCount = new AtomicLong(0L);

    private volatile BukkitTask scheduledTask;

    public StaggeredWorldPlacementQueue(AiBehaviorConfig config,
                                        LoadedChunkSafeLocator locator,
                                        Logger logger) {
        this(config, locator, StaggeredWorldPlacementQueue::queryPaperTps, defaultTeleportAction(logger), logger, DEFAULT_MAX_RETRIES);
    }

    public StaggeredWorldPlacementQueue(AiBehaviorConfig config,
                                        LoadedChunkSafeLocator locator,
                                        DoubleSupplier tpsSupplier,
                                        BiConsumer<Player, Location> teleportAction,
                                        Logger logger) {
        this(config, locator, tpsSupplier, teleportAction, logger, DEFAULT_MAX_RETRIES);
    }

    public StaggeredWorldPlacementQueue(AiBehaviorConfig config,
                                        LoadedChunkSafeLocator locator,
                                        DoubleSupplier tpsSupplier,
                                        BiConsumer<Player, Location> teleportAction,
                                        Logger logger,
                                        int maxRetries) {
        this.config = Objects.requireNonNull(config, "config");
        this.locator = Objects.requireNonNull(locator, "locator");
        this.tpsSupplier = tpsSupplier != null ? tpsSupplier : StaggeredWorldPlacementQueue::queryPaperTps;
        this.logger = logger != null ? logger : Logger.getLogger(StaggeredWorldPlacementQueue.class.getName());
        this.teleportAction = teleportAction != null ? teleportAction : defaultTeleportAction(this.logger);
        this.maxRetries = Math.max(1, maxRetries);
    }

    /**
     * Enqueues a bot placement if not already pending. Deduplicates by {@code botId}.
     *
     * @return {@code true} if newly enqueued, {@code false} if already queued or invalid
     */
    public boolean enqueue(UUID botId, Supplier<Player> botSupplier, Supplier<World> worldSupplier) {
        return enqueue(botId, botSupplier, worldSupplier, null);
    }

    /**
     * Enqueues a bot placement with an optional completion callback if not already pending.
     *
     * @return {@code true} if newly enqueued, {@code false} if already queued or invalid
     */
    public boolean enqueue(UUID botId,
                           Supplier<Player> botSupplier,
                           Supplier<World> worldSupplier,
                           Runnable onPlaced) {
        if (botId == null || botSupplier == null || worldSupplier == null) {
            return false;
        }
        synchronized (queueLock) {
            if (pendingMap.containsKey(botId)) {
                return false;
            }
            pendingMap.put(botId, new PendingPlacement(botId, botSupplier, worldSupplier, onPlaced, batchSequence.get()));
        }
        AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                "Enqueued bot placement %s (pending=%d)", botId, getPendingCount());
        return true;
    }

    public boolean enqueue(Player bot, World targetWorld, Runnable onPlaced) {
        if (bot == null || targetWorld == null) {
            return false;
        }
        return enqueue(bot.getUniqueId(), () -> bot, () -> targetWorld, onPlaced);
    }

    public boolean cancel(UUID botId) {
        if (botId == null) {
            return false;
        }
        synchronized (queueLock) {
            return pendingMap.remove(botId) != null;
        }
    }

    public void clear() {
        synchronized (queueLock) {
            pendingMap.clear();
        }
    }

    public boolean isPending(UUID botId) {
        if (botId == null) {
            return false;
        }
        synchronized (queueLock) {
            return pendingMap.containsKey(botId);
        }
    }

    public boolean isQueued(UUID botId) {
        return isPending(botId);
    }

    /**
     * Starts periodic batch processing on the Bukkit main thread.
     */
    public synchronized void start(Plugin plugin) {
        if (plugin == null || scheduledTask != null) {
            return;
        }
        long intervalTicks = Math.max(1L, config.getPlacementBatchIntervalTicks());
        scheduledTask = Bukkit.getScheduler().runTaskTimer(plugin, this::processNextBatch, intervalTicks, intervalTicks);
        AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                "Started StaggeredWorldPlacementQueue (batchSize=%d, intervalTicks=%d, minTps=%.1f)",
                config.getPlacementBatchSize(), intervalTicks, config.getMinTpsThreshold());
    }

    /**
     * Stops periodic batch processing.
     */
    public synchronized void stop() {
        if (scheduledTask != null) {
            try {
                scheduledTask.cancel();
            } catch (Throwable ignored) {
            }
            scheduledTask = null;
        }
    }

    public boolean isRunning() {
        return scheduledTask != null;
    }

    /**
     * Processes at most {@code batchSize} eligible queued placements while respecting the
     * TPS guard and per-tick column probe budget. Public for deterministic testing and scheduler invocation.
     *
     * @return number of bots successfully placed in this batch
     */
    public int processNextBatch() {
        if (getPendingCount() == 0) {
            return 0;
        }

        long currentBatch = batchSequence.incrementAndGet();
        double currentTps = readSafeTps();
        double minTps = config.getMinTpsThreshold();
        if (currentTps < minTps) {
            pausedByTpsCount.incrementAndGet();
            AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                    "Placement paused due to low TPS (tps=%.2f < threshold=%.2f, pending=%d)",
                    currentTps, minTps, getPendingCount());
            return 0;
        }

        int batchSize = Math.max(1, config.getPlacementBatchSize());
        int remainingProbes = Math.max(1, config.getMaxLocationProbesPerTick());
        List<PendingPlacement> batchCandidates = pollReadyBatch(batchSize, currentBatch);
        if (batchCandidates.isEmpty()) {
            return 0;
        }

        int placedInBatch = 0;
        List<PendingPlacement> deferredRequeues = new ArrayList<>();
        List<PendingPlacement> unprobedRequeues = new ArrayList<>();

        for (PendingPlacement item : batchCandidates) {
            if (remainingProbes <= 0) {
                unprobedRequeues.add(item);
                continue;
            }

            Player bot = safeSupply(item.botSupplier);
            if (bot == null || !isBotOnline(bot)) {
                droppedCount.incrementAndGet();
                AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                        "Skipped placement for offline/unavailable bot %s.", item.botId);
                continue;
            }

            World targetWorld = safeSupply(item.worldSupplier);
            if (targetWorld == null) {
                deferOrDrop(item, currentBatch, deferredRequeues, "no eligible target world");
                continue;
            }

            LoadedChunkSafeLocator.ProbeResult result = locator.findSafeLocationWithBudget(targetWorld, remainingProbes);
            remainingProbes -= Math.max(0, result.probesUsed());

            if (!result.isFound()) {
                deferOrDrop(item, currentBatch, deferredRequeues, "no safe loaded chunk in '" + safeWorldName(targetWorld) + "'");
                continue;
            }

            boolean teleported = executeTeleport(bot, result.location());
            if (!teleported) {
                deferOrDrop(item, currentBatch, deferredRequeues, "teleport failed");
                continue;
            }

            placedCount.incrementAndGet();
            placedInBatch++;

            if (item.onPlaced != null) {
                try {
                    item.onPlaced.run();
                } catch (Throwable t) {
                    logger.log(Level.WARNING, "[AI-WORLD] Placement callback failed for " + item.botId + ": " + t.getMessage(), t);
                }
            }
        }

        if (!unprobedRequeues.isEmpty() || !deferredRequeues.isEmpty()) {
            synchronized (queueLock) {
                // Re-insert unprobed items (budget exhausted mid-batch) and deferred retries if not re-added during batch
                for (PendingPlacement item : unprobedRequeues) {
                    pendingMap.putIfAbsent(item.botId, item);
                }
                for (PendingPlacement item : deferredRequeues) {
                    pendingMap.putIfAbsent(item.botId, item);
                }
            }
        }

        return placedInBatch;
    }

    private List<PendingPlacement> pollReadyBatch(int batchSize, long currentBatch) {
        List<PendingPlacement> batch = new ArrayList<>(batchSize);
        synchronized (queueLock) {
            Iterator<Map.Entry<UUID, PendingPlacement>> it = pendingMap.entrySet().iterator();
            while (it.hasNext() && batch.size() < batchSize) {
                Map.Entry<UUID, PendingPlacement> entry = it.next();
                PendingPlacement candidate = entry.getValue();
                if (candidate.nextEligibleBatch <= currentBatch) {
                    batch.add(candidate);
                    it.remove();
                }
            }
        }
        return batch;
    }

    private void deferOrDrop(PendingPlacement item,
                             long currentBatch,
                             List<PendingPlacement> deferredRequeues,
                             String reason) {
        item.attempts++;
        deferredCount.incrementAndGet();
        if (item.attempts >= maxRetries) {
            droppedCount.incrementAndGet();
            AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                    "Dropped placement for bot %s after %d attempts (%s).",
                    item.botId, item.attempts, reason);
            return;
        }
        long backoffBatches = item.attempts == 1 ? 1L : Math.min(4L, 1L << Math.min(2, item.attempts - 1));
        item.nextEligibleBatch = currentBatch + backoffBatches;
        deferredRequeues.add(item);
        AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                "Deferred placement for bot %s (attempt %d/%d, retryInBatches=%d, reason=%s).",
                item.botId, item.attempts, maxRetries, backoffBatches, reason);
    }

    private boolean executeTeleport(Player bot, Location destination) {
        try {
            teleportAction.accept(bot, destination);
            return true;
        } catch (Throwable t) {
            logger.log(Level.WARNING, "[AI-WORLD] Failed to teleport bot " + bot.getUniqueId() + ": " + t.getMessage(), t);
            return false;
        }
    }

    private double readSafeTps() {
        try {
            double tps = tpsSupplier.getAsDouble();
            return Double.isFinite(tps) && tps >= 0.0 ? tps : 20.0;
        } catch (Throwable ignored) {
            return 20.0;
        }
    }

    public static double queryPaperTps() {
        try {
            double[] tps = Bukkit.getTPS();
            if (tps != null && tps.length > 0 && Double.isFinite(tps[0])) {
                return tps[0];
            }
        } catch (Throwable ignored) {
            // Spigot or unit test runtime without Paper server singleton
        }
        return 20.0;
    }

    private static BiConsumer<Player, Location> defaultTeleportAction(Logger logger) {
        return (bot, loc) -> {
            if (bot != null && loc != null) {
                bot.teleport(loc);
            }
        };
    }

    private static <T> T safeSupply(Supplier<T> supplier) {
        if (supplier == null) {
            return null;
        }
        try {
            return supplier.get();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isBotOnline(Player bot) {
        try {
            return bot.isOnline();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String safeWorldName(World world) {
        try {
            String name = world.getName();
            return name != null ? name : "unknown";
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    public int getPendingCount() {
        synchronized (queueLock) {
            return pendingMap.size();
        }
    }

    public long getPlacedCount() {
        return placedCount.get();
    }

    public long getPausedByTpsCount() {
        return pausedByTpsCount.get();
    }

    public long getDeferredCount() {
        return deferredCount.get();
    }

    public long getDroppedCount() {
        return droppedCount.get();
    }
}
