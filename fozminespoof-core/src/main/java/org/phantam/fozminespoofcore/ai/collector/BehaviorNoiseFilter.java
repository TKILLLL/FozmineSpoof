package org.phantam.fozminespoofcore.ai.collector;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.phantam.fozminespoofapi.FozminespoofApi;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Filters non-human, AFK, laggy, invalid-gamemode, cross-world, and teleport-spike player samples
 * so {@link PlayerBehaviorCollector} only learns from clean survival/adventure human play.
 */
public class BehaviorNoiseFilter {

    public static final double DEFAULT_TELEPORT_DISTANCE_THRESHOLD_SQ = 64.0;
    static final long DEFAULT_SKIP_TRACE_INTERVAL_MS = 15_000L;

    public enum SkipReason {
        NONE,
        NULL_OR_OFFLINE,
        BOT_OR_NPC,
        DISALLOWED_GAMEMODE,
        HIGH_PING,
        AFK,
        WORLD_MISMATCH,
        TELEPORT_SPIKE,
        INVALID_LOCATION
    }

    private static final class SkipTraceBucket {
        long suppressedCount = 0L;
        long lastTraceMs = Long.MIN_VALUE;
    }

    private final double teleportDistanceThresholdSq;
    private final long skipTraceIntervalMs;
    private final Set<UUID> knownNpcPlayers = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<SkipReason, SkipTraceBucket> skipTraceBuckets = new ConcurrentHashMap<>();

    public BehaviorNoiseFilter() {
        this(DEFAULT_TELEPORT_DISTANCE_THRESHOLD_SQ, DEFAULT_SKIP_TRACE_INTERVAL_MS);
    }

    public BehaviorNoiseFilter(double teleportDistanceThresholdSq) {
        this(teleportDistanceThresholdSq, DEFAULT_SKIP_TRACE_INTERVAL_MS);
    }

    BehaviorNoiseFilter(double teleportDistanceThresholdSq, long skipTraceIntervalMs) {
        this.teleportDistanceThresholdSq = (Double.isFinite(teleportDistanceThresholdSq) && teleportDistanceThresholdSq > 0.0)
                ? teleportDistanceThresholdSq
                : DEFAULT_TELEPORT_DISTANCE_THRESHOLD_SQ;
        this.skipTraceIntervalMs = Math.max(0L, skipTraceIntervalMs);
    }

    public void markKnownNpc(UUID uuid) {
        if (uuid != null) {
            knownNpcPlayers.add(uuid);
        }
    }

    public void unmarkKnownNpc(UUID uuid) {
        if (uuid != null) {
            knownNpcPlayers.remove(uuid);
        }
    }

    public boolean isKnownNpc(UUID uuid) {
        return uuid != null && knownNpcPlayers.contains(uuid);
    }

    public void clear() {
        knownNpcPlayers.clear();
        skipTraceBuckets.clear();
    }

    /**
     * Validates an online sampling candidate against offline, bot/NPC, GameMode, and ping filters.
     */
    public SkipReason validateSampleCandidate(Player player,
                                              FozminespoofApi bridge,
                                              FakePlayerManager fakePlayerManager,
                                              int maxPingMs) {
        if (player == null || !player.isOnline()) {
            return SkipReason.NULL_OR_OFFLINE;
        }
        UUID uuid = player.getUniqueId();
        if (isBotOrNpc(player, bridge, fakePlayerManager)) {
            markKnownNpc(uuid);
            return SkipReason.BOT_OR_NPC;
        }
        unmarkKnownNpc(uuid);

        if (!isAllowedGameMode(player.getGameMode())) {
            return SkipReason.DISALLOWED_GAMEMODE;
        }
        if (!isAcceptablePing(player.getPing(), maxPingMs)) {
            return SkipReason.HIGH_PING;
        }
        return SkipReason.NONE;
    }

    /**
     * Validates a real-time Bukkit event player against null, bot/NPC, GameMode, and ping filters.
     */
    public SkipReason validateRealtimeEvent(Player player,
                                            FozminespoofApi bridge,
                                            FakePlayerManager fakePlayerManager,
                                            int maxPingMs) {
        if (player == null) {
            return SkipReason.NULL_OR_OFFLINE;
        }
        UUID uuid = player.getUniqueId();
        if (isBotOrNpc(player, bridge, fakePlayerManager)) {
            markKnownNpc(uuid);
            return SkipReason.BOT_OR_NPC;
        }
        unmarkKnownNpc(uuid);

        if (!isAllowedGameMode(player.getGameMode())) {
            return SkipReason.DISALLOWED_GAMEMODE;
        }
        if (!isAcceptablePing(player.getPing(), maxPingMs)) {
            return SkipReason.HIGH_PING;
        }
        return SkipReason.NONE;
    }

    /**
     * Thread-safe bot/NPC check suitable for async chat events without accessing Bukkit entity metadata.
     */
    public boolean isBotSenderThreadSafe(UUID uuid,
                                         String name,
                                         FozminespoofApi bridge,
                                         FakePlayerManager fakePlayerManager) {
        if (isKnownNpc(uuid)) {
            return true;
        }
        if (bridge != null && uuid != null && bridge.isFakePlayer(uuid)) {
            return true;
        }
        return fakePlayerManager != null && name != null && fakePlayerManager.isBotOnline(name);
    }

    /**
     * Checks whether a {@link Player} belongs to FozmineSpoof or carries external {@code "NPC"} metadata.
     */
    public static boolean isBotOrNpc(Player player, FozminespoofApi bridge, FakePlayerManager fakePlayerManager) {
        if (player == null) {
            return true;
        }
        UUID uuid = player.getUniqueId();
        if (bridge != null && uuid != null && bridge.isFakePlayer(uuid)) {
            return true;
        }
        String name = player.getName();
        if (fakePlayerManager != null && name != null && fakePlayerManager.isBotOnline(name)) {
            return true;
        }
        return player.hasMetadata("NPC");
    }

    public static boolean isAllowedGameMode(GameMode gameMode) {
        return gameMode == GameMode.SURVIVAL || gameMode == GameMode.ADVENTURE;
    }

    public static boolean isAcceptablePing(int pingMs, int maxPingMs) {
        return pingMs >= 0 && pingMs <= maxPingMs;
    }

    public static boolean isAfk(double deltaX,
                                double deltaZ,
                                float deltaYaw,
                                long inactiveDurationMs,
                                long afkThresholdMs) {
        return deltaX == 0.0
                && deltaZ == 0.0
                && deltaYaw == 0.0f
                && inactiveDurationMs > afkThresholdMs;
    }

    public static boolean isWorldMismatch(World expectedWorld, Location currentLoc) {
        if (expectedWorld == null || currentLoc == null || currentLoc.getWorld() == null) {
            return true;
        }
        return !expectedWorld.equals(currentLoc.getWorld());
    }

    public static boolean isFiniteLocation(Location loc) {
        return loc != null
                && Double.isFinite(loc.getX())
                && Double.isFinite(loc.getY())
                && Double.isFinite(loc.getZ())
                && Float.isFinite(loc.getYaw())
                && Float.isFinite(loc.getPitch());
    }

    public boolean isTeleportSpike(double deltaX, double deltaY, double deltaZ) {
        return isTeleportSpike(deltaX, deltaY, deltaZ, teleportDistanceThresholdSq);
    }

    public static boolean isTeleportSpike(double deltaX, double deltaY, double deltaZ, double thresholdSq) {
        if (!Double.isFinite(deltaX) || !Double.isFinite(deltaY) || !Double.isFinite(deltaZ)) {
            return true;
        }
        double distSq = (deltaX * deltaX) + (deltaY * deltaY) + (deltaZ * deltaZ);
        return !Double.isFinite(distSq) || distSq > thresholdSq;
    }

    public static boolean shouldSkipSample(boolean isBotOrNpc,
                                           GameMode gameMode,
                                           int pingMs,
                                           int maxPingMs,
                                           boolean isAfk) {
        return isBotOrNpc
                || !isAllowedGameMode(gameMode)
                || !isAcceptablePing(pingMs, maxPingMs)
                || isAfk;
    }

    /**
     * Records a skip event and emits a rate-limited summary trace (first occurrence, then once per interval)
     * so 10-20Hz sampling never spams debug logs.
     */
    public void recordSkipAndTrace(SkipReason reason, String subjectName, long nowMs, Logger logger) {
        if (reason == null || reason == SkipReason.NONE) {
            return;
        }
        if (!AiDebugTracer.isEnabled() || logger == null) {
            return;
        }
        SkipTraceBucket bucket = skipTraceBuckets.computeIfAbsent(reason, ignored -> new SkipTraceBucket());
        long countToLog;
        boolean isFirst;
        synchronized (bucket) {
            bucket.suppressedCount++;
            isFirst = (bucket.lastTraceMs == Long.MIN_VALUE);
            boolean intervalElapsed = (nowMs - bucket.lastTraceMs) >= skipTraceIntervalMs;
            if (!isFirst && !intervalElapsed) {
                return;
            }
            countToLog = bucket.suppressedCount;
            bucket.suppressedCount = 0L;
            bucket.lastTraceMs = nowMs;
        }
        String safeSubject = (subjectName != null && !subjectName.isBlank()) ? subjectName : "<unknown>";
        AiDebugTracer.trace(AiDebugTracer.Category.COLLECT, logger,
                "Noise filter skipped sample (reason=%s, player=%s, count=%d%s)",
                reason.name(), safeSubject, countToLog, isFirst ? ", first" : ", summary");
    }

    public double getTeleportDistanceThresholdSq() {
        return teleportDistanceThresholdSq;
    }
}
