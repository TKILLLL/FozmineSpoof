package org.phantam.fozminespoofcore.ai.world;

import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;
import java.util.logging.Logger;

/**
 * Finds safe survival placement {@link Location}s strictly within already-loaded chunks.
 * Never triggers synchronous chunk loads ({@code world.isChunkLoaded(cx, cz)} is verified
 * before any block lookup).
 */
public class LoadedChunkSafeLocator {

    public static final int NETHER_CEILING_Y = 122;
    public static final double SPAWN_PROXIMITY_RADIUS = 96.0;
    public static final int DEFAULT_MAX_PROBES_PER_TICK = 8;

    static final Set<Material> HAZARDOUS_BLOCKS = Collections.unmodifiableSet(EnumSet.of(
            Material.LAVA,
            Material.MAGMA_BLOCK,
            Material.FIRE,
            Material.SOUL_FIRE,
            Material.CACTUS,
            Material.SWEET_BERRY_BUSH,
            Material.POWDER_SNOW,
            Material.CAMPFIRE,
            Material.SOUL_CAMPFIRE
    ));

    private static final int[][] COLUMN_OFFSETS = {
            {8, 8},
            {4, 4},
            {12, 12},
            {4, 12},
            {12, 4}
    };

    /**
     * Chunk coordinate pair in chunk-space (block >> 4).
     */
    public record ChunkCoord(int x, int z) {
    }

    /**
     * Result of a budgeted safe-location search, including how many column probes were consumed.
     */
    public record ProbeResult(Location location, int probesUsed) {
        public boolean isFound() {
            return location != null;
        }
    }

    /**
     * Injectable world access abstraction isolating Bukkit chunk/block calls for safe,
     * deterministic unit testing without a live server.
     */
    public interface WorldAccess {

        List<ChunkCoord> getLoadedChunks(World world);

        boolean isChunkLoaded(World world, int chunkX, int chunkZ);

        /**
         * Returns the block {@link Material} at {@code (x, y, z)} ONLY if its chunk is loaded,
         * or {@code null} when unloaded/unavailable.
         */
        Material getBlockType(World world, int x, int y, int z);

        /**
         * Returns the block {@link Material} at {@code (x, y, z)}, enforcing loaded-chunk safety
         * when {@code requireLoadedChunks} is {@code true}.
         */
        default Material getBlockType(World world, int x, int y, int z, boolean requireLoadedChunks) {
            return getBlockType(world, x, y, z);
        }

        Location getSpawnLocation(World world);

        List<Player> getPlayers(World world);

        World.Environment getEnvironment(World world);

        int getMinHeight(World world);

        int getMaxHeight(World world);
    }

    /**
     * Default Bukkit/Paper implementation of {@link WorldAccess}.
     * Always verifies {@link World#isChunkLoaded(int, int)} before touching any block.
     */
    public static class BukkitWorldAccess implements WorldAccess {

        @Override
        public List<ChunkCoord> getLoadedChunks(World world) {
            if (world == null) {
                return List.of();
            }
            try {
                Chunk[] loaded = world.getLoadedChunks();
                if (loaded == null || loaded.length == 0) {
                    return List.of();
                }
                List<ChunkCoord> coords = new ArrayList<>(loaded.length);
                for (Chunk chunk : loaded) {
                    if (chunk != null) {
                        coords.add(new ChunkCoord(chunk.getX(), chunk.getZ()));
                    }
                }
                return coords;
            } catch (Throwable ignored) {
                return List.of();
            }
        }

        @Override
        public boolean isChunkLoaded(World world, int chunkX, int chunkZ) {
            if (world == null) {
                return false;
            }
            try {
                return world.isChunkLoaded(chunkX, chunkZ);
            } catch (Throwable ignored) {
                return false;
            }
        }

        @Override
        public Material getBlockType(World world, int x, int y, int z) {
            return getBlockType(world, x, y, z, true);
        }

        @Override
        public Material getBlockType(World world, int x, int y, int z, boolean requireLoadedChunks) {
            if (world == null) {
                return null;
            }
            int chunkX = x >> 4;
            int chunkZ = z >> 4;
            try {
                if (requireLoadedChunks && !world.isChunkLoaded(chunkX, chunkZ)) {
                    return null;
                }
                return world.getBlockAt(x, y, z).getType();
            } catch (Throwable ignored) {
                return null;
            }
        }

        @Override
        public Location getSpawnLocation(World world) {
            if (world == null) {
                return null;
            }
            try {
                return world.getSpawnLocation();
            } catch (Throwable ignored) {
                return null;
            }
        }

        @Override
        public List<Player> getPlayers(World world) {
            if (world == null) {
                return List.of();
            }
            try {
                List<Player> players = world.getPlayers();
                return players != null ? players : List.of();
            } catch (Throwable ignored) {
                return List.of();
            }
        }

        @Override
        public World.Environment getEnvironment(World world) {
            if (world == null) {
                return World.Environment.NORMAL;
            }
            try {
                World.Environment env = world.getEnvironment();
                return env != null ? env : World.Environment.NORMAL;
            } catch (Throwable ignored) {
                return World.Environment.NORMAL;
            }
        }

        @Override
        public int getMinHeight(World world) {
            if (world == null) {
                return 0;
            }
            try {
                return world.getMinHeight();
            } catch (Throwable ignored) {
                return 0;
            }
        }

        @Override
        public int getMaxHeight(World world) {
            if (world == null) {
                return 256;
            }
            try {
                int max = world.getMaxHeight();
                return max > getMinHeight(world) ? max : 256;
            } catch (Throwable ignored) {
                return 256;
            }
        }
    }

    private final AiBehaviorConfig config;
    private final WorldAccess worldAccess;
    private final Predicate<UUID> isBot;
    private final Logger logger;
    private final Random random;

    public LoadedChunkSafeLocator(AiBehaviorConfig config, Predicate<UUID> isBot, Logger logger) {
        this(config, new BukkitWorldAccess(), isBot, logger, null);
    }

    public LoadedChunkSafeLocator(AiBehaviorConfig config,
                                  WorldAccess worldAccess,
                                  Predicate<UUID> isBot,
                                  Logger logger,
                                  Random random) {
        this.config = Objects.requireNonNull(config, "config");
        this.worldAccess = worldAccess != null ? worldAccess : new BukkitWorldAccess();
        this.isBot = isBot != null ? isBot : uuid -> false;
        this.logger = logger != null ? logger : Logger.getLogger(LoadedChunkSafeLocator.class.getName());
        this.random = random;
    }

    /**
     * Finds a safe placement {@link Location} inside already-loaded chunks of {@code targetWorld},
     * bounded by {@link AiBehaviorConfig#getMaxLocationProbesPerTick()}.
     */
    public Optional<Location> findSafeLocation(World targetWorld) {
        ProbeResult result = findSafeLocationWithBudget(targetWorld, resolveMaxProbesPerTick());
        return Optional.ofNullable(result.location());
    }

    /**
     * Finds a safe placement {@link Location} inside already-loaded chunks of {@code targetWorld}
     * while consuming at most {@code maxProbesBudget} column scans.
     */
    public ProbeResult findSafeLocationWithBudget(World targetWorld, int maxProbesBudget) {
        if (targetWorld == null || maxProbesBudget <= 0) {
            return new ProbeResult(null, 0);
        }

        boolean requireLoaded = config.isRequireLoadedChunks();
        List<ChunkCoord> loadedChunks = worldAccess.getLoadedChunks(targetWorld);
        List<ChunkCoord> orderedCandidates;
        if (loadedChunks == null || loadedChunks.isEmpty()) {
            if (requireLoaded) {
                AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                        "No loaded chunks available in world '%s' (0 safe loaded chunks found).",
                        safeWorldName(targetWorld));
                return new ProbeResult(null, 0);
            }
            Location spawnLoc = worldAccess.getSpawnLocation(targetWorld);
            int cx = spawnLoc != null ? (spawnLoc.getBlockX() >> 4) : 0;
            int cz = spawnLoc != null ? (spawnLoc.getBlockZ() >> 4) : 0;
            orderedCandidates = List.of(new ChunkCoord(cx, cz));
        } else {
            orderedCandidates = buildTieredCandidates(targetWorld, loadedChunks, requireLoaded);
        }
        if (orderedCandidates.isEmpty()) {
            AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                    "No loaded chunk candidates found in world '%s'.",
                    safeWorldName(targetWorld));
            return new ProbeResult(null, 0);
        }

        int probesUsed = 0;
        Random rng = activeRandom();
        Location bedrockFallback = null;

        // Pass 1: probe center column of each candidate chunk in tier order (spreads across chunks).
        // Pass 2+: probe additional corner offsets within loaded chunks if budget remains.
        for (int offsetIdx = 0; offsetIdx < COLUMN_OFFSETS.length && probesUsed < maxProbesBudget; offsetIdx++) {
            int localX = COLUMN_OFFSETS[offsetIdx][0];
            int localZ = COLUMN_OFFSETS[offsetIdx][1];

            for (ChunkCoord chunk : orderedCandidates) {
                if (probesUsed >= maxProbesBudget) {
                    break;
                }
                if (chunk == null || (requireLoaded && !worldAccess.isChunkLoaded(targetWorld, chunk.x(), chunk.z()))) {
                    continue;
                }
                probesUsed++;
                int blockX = (chunk.x() << 4) + localX;
                int blockZ = (chunk.z() << 4) + localZ;
                ColumnScanResult scan = scanSafeColumnY(targetWorld, blockX, blockZ, requireLoaded);
                if (scan.primaryY() != null) {
                    int safeY = scan.primaryY();
                    float yaw = rng.nextFloat() * 360.0f;
                    Location found = new Location(targetWorld, blockX + 0.5, safeY, blockZ + 0.5, yaw, 0.0f);
                    AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                            "Located safe loaded-chunk spot in '%s' at (%d, %d, %d) chunk=(%d,%d) probes=%d/%d",
                            safeWorldName(targetWorld), blockX, safeY, blockZ,
                            chunk.x(), chunk.z(), probesUsed, maxProbesBudget);
                    return new ProbeResult(found, probesUsed);
                }
                if (bedrockFallback == null && scan.bedrockFallbackY() != null) {
                    float yaw = rng.nextFloat() * 360.0f;
                    bedrockFallback = new Location(targetWorld, blockX + 0.5, scan.bedrockFallbackY(), blockZ + 0.5, yaw, 0.0f);
                }
            }
        }

        if (bedrockFallback != null) {
            AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                    "Located fallback open bedrock-zone spot in '%s' at (%d, %d, %d) probes=%d/%d",
                    safeWorldName(targetWorld), bedrockFallback.getBlockX(), bedrockFallback.getBlockY(),
                    bedrockFallback.getBlockZ(), probesUsed, maxProbesBudget);
            return new ProbeResult(bedrockFallback, probesUsed);
        }

        AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                "Found 0 safe loaded chunks in '%s' after %d probes (loadedChunks=%d).",
                safeWorldName(targetWorld), probesUsed, loadedChunks != null ? loadedChunks.size() : 0);
        return new ProbeResult(null, probesUsed);
    }

    public static boolean isHazardousMaterial(Material material) {
        return material != null && HAZARDOUS_BLOCKS.contains(material);
    }

    private List<ChunkCoord> buildTieredCandidates(World world, List<ChunkCoord> loadedChunks, boolean requireLoaded) {
        List<Location> realPlayerLocations = collectRealPlayerLocations(world);
        boolean preferPlayers = config.isPreferNearRealPlayers() && !realPlayerLocations.isEmpty();
        int minDist = Math.max(0, config.getMinPlayerDistance());
        int maxDist = Math.max(minDist, config.getMaxPlayerDistance());
        Location spawnLoc = worldAccess.getSpawnLocation(world);

        List<ChunkCoord> tier1 = new ArrayList<>();
        List<ChunkCoord> tier2 = new ArrayList<>();
        List<ChunkCoord> tier3 = new ArrayList<>();

        for (ChunkCoord chunk : loadedChunks) {
            if (chunk == null || (requireLoaded && !worldAccess.isChunkLoaded(world, chunk.x(), chunk.z()))) {
                continue;
            }
            double centerX = (chunk.x() << 4) + 8.0;
            double centerZ = (chunk.z() << 4) + 8.0;

            if (preferPlayers) {
                double nearestDist = minHorizontalDistance(centerX, centerZ, realPlayerLocations);
                if (nearestDist >= minDist && nearestDist <= maxDist) {
                    tier1.add(chunk);
                    continue;
                }
            }

            if (spawnLoc != null && horizontalDistance(centerX, centerZ, spawnLoc.getX(), spawnLoc.getZ()) <= SPAWN_PROXIMITY_RADIUS) {
                tier2.add(chunk);
            } else {
                tier3.add(chunk);
            }
        }

        Random rng = activeRandom();
        Collections.shuffle(tier1, rng);
        Collections.shuffle(tier2, rng);
        Collections.shuffle(tier3, rng);

        List<ChunkCoord> ordered = new ArrayList<>(tier1.size() + tier2.size() + tier3.size());
        ordered.addAll(tier1);
        ordered.addAll(tier2);
        ordered.addAll(tier3);
        return ordered;
    }

    private List<Location> collectRealPlayerLocations(World world) {
        List<Player> players = worldAccess.getPlayers(world);
        if (players == null || players.isEmpty()) {
            return List.of();
        }
        List<Location> result = new ArrayList<>();
        for (Player player : players) {
            if (player == null) {
                continue;
            }
            UUID uuid = player.getUniqueId();
            if (uuid == null || isBot.test(uuid)) {
                continue;
            }
            if (player.getGameMode() == GameMode.SPECTATOR) {
                continue;
            }
            Location loc = player.getLocation();
            if (loc != null) {
                result.add(loc);
            }
        }
        return result;
    }

    private record ColumnScanResult(Integer primaryY, Integer bedrockFallbackY) {
    }

    private Integer findSafeColumnY(World world, int x, int z) {
        ColumnScanResult result = scanSafeColumnY(world, x, z, config.isRequireLoadedChunks());
        return result.primaryY() != null ? result.primaryY() : result.bedrockFallbackY();
    }

    private ColumnScanResult scanSafeColumnY(World world, int x, int z, boolean requireLoaded) {
        int minHeight = worldAccess.getMinHeight(world);
        int maxHeight = worldAccess.getMaxHeight(world);
        if (maxHeight <= minHeight) {
            minHeight = 0;
            maxHeight = 256;
        }

        World.Environment env = worldAccess.getEnvironment(world);
        int minY = minHeight + 1;
        int maxY = maxHeight - 2;
        if (env == World.Environment.NETHER) {
            minY = Math.max(minY, 1);
            maxY = Math.min(maxY, NETHER_CEILING_Y - 1);
        }
        if (maxY < minY) {
            return new ColumnScanResult(null, null);
        }

        Material head = worldAccess.getBlockType(world, x, maxY + 1, z, requireLoaded);
        Material feet = worldAccess.getBlockType(world, x, maxY, z, requireLoaded);
        if (head == null || feet == null) {
            return new ColumnScanResult(null, null);
        }

        boolean avoidBedrockPocket = (env == World.Environment.NORMAL && minHeight < 0);
        int bedrockCeilingY = minHeight + 3;
        boolean sawSolidAbove = head.isSolid() || feet.isSolid();
        Integer bedrockFallbackY = null;

        for (int y = maxY; y >= minY; y--) {
            Material ground = worldAccess.getBlockType(world, x, y - 1, z, requireLoaded);
            if (ground == null) {
                return new ColumnScanResult(null, bedrockFallbackY);
            }
            if (isSafeGround(ground) && isSafeAirSpace(feet) && isSafeAirSpace(head)) {
                if (!avoidBedrockPocket || y > bedrockCeilingY) {
                    return new ColumnScanResult(y, null);
                }
                if (bedrockFallbackY == null && !sawSolidAbove && hasOpenBedrockClearance(world, x, y, z, maxHeight, requireLoaded)) {
                    bedrockFallbackY = y;
                }
            }
            if (ground.isSolid()) {
                sawSolidAbove = true;
            }
            head = feet;
            feet = ground;
        }
        return new ColumnScanResult(null, bedrockFallbackY);
    }

    private boolean hasOpenBedrockClearance(World world, int x, int y, int z, int maxHeight, boolean requireLoaded) {
        if (y + 2 >= maxHeight) {
            return false;
        }
        Material thirdAir = worldAccess.getBlockType(world, x, y + 2, z, requireLoaded);
        if (!isSafeAirSpace(thirdAir)) {
            return false;
        }
        int[][] adj = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] offset : adj) {
            int ax = x + offset[0];
            int az = z + offset[1];
            if (requireLoaded && !worldAccess.isChunkLoaded(world, ax >> 4, az >> 4)) {
                continue;
            }
            if (isSafeAirSpace(worldAccess.getBlockType(world, ax, y, az, requireLoaded))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSafeGround(Material ground) {
        return ground != null && ground.isSolid() && !isHazardousMaterial(ground);
    }

    private static boolean isSafeAirSpace(Material space) {
        return space != null
                && !space.isSolid()
                && !isHazardousMaterial(space)
                && space != Material.WATER;
    }

    private int resolveMaxProbesPerTick() {
        int configured = config.getMaxLocationProbesPerTick();
        return configured > 0 ? configured : DEFAULT_MAX_PROBES_PER_TICK;
    }

    private Random activeRandom() {
        return random != null ? random : ThreadLocalRandom.current();
    }

    private static double minHorizontalDistance(double x, double z, List<Location> targets) {
        double best = Double.MAX_VALUE;
        for (Location target : targets) {
            double dist = horizontalDistance(x, z, target.getX(), target.getZ());
            if (dist < best) {
                best = dist;
            }
        }
        return best;
    }

    private static double horizontalDistance(double x1, double z1, double x2, double z2) {
        return Math.hypot(x1 - x2, z1 - z2);
    }

    private static String safeWorldName(World world) {
        try {
            String name = world.getName();
            return name != null ? name : "unknown";
        } catch (Throwable ignored) {
            return "unknown";
        }
    }
}
