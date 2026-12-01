package org.phantam.fozminespoofcore.ai.world;

import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

class LoadedChunkSafeLocatorTest {

    @TempDir
    Path tempDir;

    private Logger logger;
    private List<String> logs;

    @BeforeEach
    void setUp() {
        DebugLogger.setDebugEnabled(false);
        logs = new ArrayList<>();
        logger = Logger.getLogger("LoadedChunkSafeLocatorTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                logs.add(record.getMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });
    }

    @AfterEach
    void tearDown() {
        DebugLogger.setDebugEnabled(false);
    }

    private AiBehaviorConfig writeConfig(String yaml) throws Exception {
        Files.writeString(tempDir.resolve("ai-config.yml"), yaml);
        return new AiBehaviorConfig(tempDir.toFile(), logger);
    }

    @Test
    @DisplayName("Tier 1 selects loaded chunk within [minPlayerDistance, maxPlayerDistance] of real non-bot player")
    void testPlayerProximityTierPriority() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                worlds:
                  prefer-near-real-players: true
                  min-player-distance: 24
                  max-player-distance: 80
                  max-location-probes-per-tick: 8
                """);

        World world = mock(World.class);
        when(world.getName()).thenReturn("world");

        UUID realId = UUID.randomUUID();
        UUID botId = UUID.randomUUID();
        Player realPlayer = mock(Player.class);
        when(realPlayer.getUniqueId()).thenReturn(realId);
        when(realPlayer.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(realPlayer.getLocation()).thenReturn(new Location(world, 0.0, 64.0, 0.0));

        // Bot standing far away at (500, 64, 0) must be ignored for Tier 1 proximity
        Player botPlayer = mock(Player.class);
        when(botPlayer.getUniqueId()).thenReturn(botId);
        when(botPlayer.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(botPlayer.getLocation()).thenReturn(new Location(world, 500.0, 64.0, 0.0));

        InMemoryWorldAccess access = new InMemoryWorldAccess(World.Environment.NORMAL, 0, 128);
        access.setSpawnLocation(new Location(world, 0.0, 64.0, 0.0));
        access.setPlayers(List.of(realPlayer, botPlayer));

        // Chunk (0,0) center (8,8) is ~11.3 blocks from real player (< minPlayerDistance=24 -> Tier 2)
        // Chunk (3,0) center (56,8) is ~56.6 blocks from real player (in [24, 80] -> Tier 1!)
        // Chunk (31,0) center (504,8) is near bot only -> Tier 3
        access.addFlatLoadedChunk(0, 0, 64, Material.GRASS_BLOCK);
        access.addFlatLoadedChunk(3, 0, 64, Material.GRASS_BLOCK);
        access.addFlatLoadedChunk(31, 0, 64, Material.GRASS_BLOCK);

        LoadedChunkSafeLocator locator = new LoadedChunkSafeLocator(
                config, access, uuid -> uuid.equals(botId), logger, new Random(42L));

        Optional<Location> found = locator.findSafeLocation(world);
        assertTrue(found.isPresent());
        assertEquals(3, found.get().getBlockX() >> 4, "Must pick Tier 1 chunk near real player");
        assertEquals(0, found.get().getBlockZ() >> 4);
        assertEquals(65.0, found.get().getY(), 1e-6);
    }

    @Test
    @DisplayName("Tier 2 selects loaded chunk near world spawn before distant Tier 3 chunks")
    void testSpawnFallbackTierPriority() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                worlds:
                  prefer-near-real-players: true
                  max-location-probes-per-tick: 8
                """);

        World world = mock(World.class);
        when(world.getName()).thenReturn("world");

        InMemoryWorldAccess access = new InMemoryWorldAccess(World.Environment.NORMAL, 0, 128);
        access.setSpawnLocation(new Location(world, 100.0, 64.0, 100.0));
        access.setPlayers(List.of()); // No real players -> falls back to Tier 2 (near spawn <= 96 blocks)

        // Chunk (6,6) center (104,104) is ~5.6 blocks from spawn -> Tier 2
        // Chunk (40,40) center (648,648) is ~775 blocks from spawn -> Tier 3
        access.addFlatLoadedChunk(40, 40, 64, Material.STONE);
        access.addFlatLoadedChunk(6, 6, 70, Material.GRASS_BLOCK);

        LoadedChunkSafeLocator locator = new LoadedChunkSafeLocator(
                config, access, uuid -> false, logger, new Random(7L));

        Optional<Location> found = locator.findSafeLocation(world);
        assertTrue(found.isPresent());
        assertEquals(6, found.get().getBlockX() >> 4, "Must prefer Tier 2 chunk near spawn over Tier 3");
        assertEquals(6, found.get().getBlockZ() >> 4);
        assertEquals(71.0, found.get().getY(), 1e-6);
    }

    @Test
    @DisplayName("Unloaded chunks are NEVER queried via BukkitWorldAccess or World#getBlockAt / getHighestBlockYAt")
    void testUnloadedChunkNeverQueried() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                worlds:
                  max-location-probes-per-tick: 8
                """);

        World world = mock(World.class);
        when(world.getName()).thenReturn("world");
        Chunk unloadedHandle = mock(Chunk.class);
        when(unloadedHandle.getX()).thenReturn(2);
        when(unloadedHandle.getZ()).thenReturn(2);
        when(world.getLoadedChunks()).thenReturn(new Chunk[]{unloadedHandle});
        // Simulate chunk becoming unloaded before block probe
        when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(false);

        DebugLogger.setDebugEnabled(true);
        LoadedChunkSafeLocator locator = new LoadedChunkSafeLocator(config, uuid -> false, logger);
        Optional<Location> found = locator.findSafeLocation(world);

        assertTrue(found.isEmpty());
        verify(world, never()).getBlockAt(anyInt(), anyInt(), anyInt());
        verify(world, never()).getBlockAt(any(Location.class));
        verify(world, never()).getHighestBlockYAt(anyInt(), anyInt());
        verify(world, never()).getHighestBlockYAt(any(Location.class));
        assertTrue(logs.stream().anyMatch(msg -> msg.contains("[AI-WORLD]")),
                "Must emit [AI-WORLD] trace when 0 safe loaded chunks are found");

        // Also test BukkitWorldAccess.getBlockType directly on unloaded coords
        LoadedChunkSafeLocator.BukkitWorldAccess bukkitAccess = new LoadedChunkSafeLocator.BukkitWorldAccess();
        assertNull(bukkitAccess.getBlockType(world, 32, 64, 32));
        verify(world, never()).getBlockAt(anyInt(), anyInt(), anyInt());
    }

    @Test
    @DisplayName("Nether ceiling avoidance strictly requires spawn Y < 122")
    void testNetherCeilingAvoidance() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                worlds:
                  max-location-probes-per-tick: 8
                """);

        World nether = mock(World.class);
        when(nether.getName()).thenReturn("world_nether");

        // Scenario A: Only roof at Y=125 exists -> must return empty
        InMemoryWorldAccess roofOnly = new InMemoryWorldAccess(World.Environment.NETHER, 0, 128);
        roofOnly.markChunkLoaded(0, 0);
        roofOnly.setColumnBlock(8, 124, 8, Material.BEDROCK); // y=125 would be >= 122 (forbidden)

        LoadedChunkSafeLocator roofLocator = new LoadedChunkSafeLocator(
                config, roofOnly, uuid -> false, logger, new Random(1L));
        assertTrue(roofLocator.findSafeLocation(nether).isEmpty(),
                "Nether roof >= 122 must never be chosen as safe spawn");

        // Scenario B: Both roof (Y=125) and safe lower cavern (Y=60) exist -> must pick Y=60 (< 122)
        roofOnly.setColumnBlock(8, 59, 8, Material.NETHERRACK);
        Optional<Location> found = roofLocator.findSafeLocation(nether);
        assertTrue(found.isPresent());
        assertTrue(found.get().getY() < LoadedChunkSafeLocator.NETHER_CEILING_Y,
                "Nether spawn Y must be strictly < 122, got " + found.get().getY());
        assertEquals(60.0, found.get().getY(), 1e-6);
    }

    @Test
    @DisplayName("Rejects all hazardous blocks at ground or feet/head")
    void testHazardBlockAvoidance() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                worlds:
                  max-location-probes-per-tick: 8
                """);

        World world = mock(World.class);
        when(world.getName()).thenReturn("world");

        List<Material> hazards = List.of(
                Material.LAVA,
                Material.MAGMA_BLOCK,
                Material.FIRE,
                Material.SOUL_FIRE,
                Material.CACTUS,
                Material.SWEET_BERRY_BUSH,
                Material.POWDER_SNOW,
                Material.CAMPFIRE,
                Material.SOUL_CAMPFIRE
        );

        for (Material hazard : hazards) {
            InMemoryWorldAccess access = new InMemoryWorldAccess(World.Environment.NORMAL, 0, 128);
            access.markChunkLoaded(0, 0);
            for (int lx = 0; lx < 16; lx++) {
                for (int lz = 0; lz < 16; lz++) {
                    if (hazard.isSolid()) {
                        access.setColumnBlock(lx, 63, lz, hazard);
                    } else {
                        access.setColumnBlock(lx, 63, lz, Material.STONE);
                        access.setColumnBlock(lx, 64, lz, hazard);
                    }
                }
            }
            LoadedChunkSafeLocator locator = new LoadedChunkSafeLocator(
                    config, access, uuid -> false, logger, new Random(1L));
            assertTrue(locator.findSafeLocation(world).isEmpty(),
                    "Hazard material " + hazard + " must be rejected as unsafe");
        }
    }

    @Test
    @DisplayName("Enforces maxLocationProbesPerTick hard cap across column scans")
    void testMaxProbesLimit() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                worlds:
                  max-location-probes-per-tick: 3
                """);

        World world = mock(World.class);
        when(world.getName()).thenReturn("world");

        InMemoryWorldAccess access = new InMemoryWorldAccess(World.Environment.NORMAL, 0, 128);
        // 10 loaded chunks with no solid ground (all air)
        for (int cx = 0; cx < 10; cx++) {
            access.markChunkLoaded(cx, 0);
        }

        LoadedChunkSafeLocator locator = new LoadedChunkSafeLocator(
                config, access, uuid -> false, logger, new Random(1L));
        LoadedChunkSafeLocator.ProbeResult result = locator.findSafeLocationWithBudget(world, config.getMaxLocationProbesPerTick());

        assertFalse(result.isFound());
        assertEquals(3, result.probesUsed());
        assertEquals(3, access.getDistinctColumnsProbed(),
                "Must stop scanning after hitting maxProbes=3");
    }

    @Test
    @DisplayName("Overworld (-64..320) avoids y=-63 bedrock trap pockets when higher surface exists")
    void testAvoidsOverworldBedrockTrap() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                worlds:
                  max-location-probes-per-tick: 16
                """);

        World world = mock(World.class);
        when(world.getName()).thenReturn("world");

        // Chunk (0,0) has a dark 2-block bedrock pocket at (8,-63,8) under solid rock & ocean, while (4,4) has grass at y=64
        InMemoryWorldAccess access = new InMemoryWorldAccess(World.Environment.NORMAL, -64, 320);
        access.markChunkLoaded(0, 0);
        // Center column (8,8): bedrock at y=-64, 2-block pocket at y=-63..-62, solid deepslate -61..62, water at 63..64
        access.setColumnBlock(8, -64, 8, Material.BEDROCK);
        for (int y = -61; y <= 62; y++) {
            access.setColumnBlock(8, y, 8, Material.DEEPSLATE);
        }
        access.setColumnBlock(8, 63, 8, Material.WATER);
        access.setColumnBlock(8, 64, 8, Material.WATER);
        // Surround (8,8) at y=-63 with solid rock
        access.setColumnBlock(7, -63, 8, Material.DEEPSLATE);
        access.setColumnBlock(9, -63, 8, Material.DEEPSLATE);
        access.setColumnBlock(8, -63, 7, Material.DEEPSLATE);
        access.setColumnBlock(8, -63, 9, Material.DEEPSLATE);

        // Corner offset (4,4) in the same chunk has a clean surface at y=64 -> ground at y=63
        access.setColumnBlock(4, 63, 4, Material.GRASS_BLOCK);

        LoadedChunkSafeLocator locator = new LoadedChunkSafeLocator(
                config, access, uuid -> false, logger, new Random(1L));
        Optional<Location> found = locator.findSafeLocation(world);

        assertTrue(found.isPresent(), "Should locate surface at (4, 64, 4) rather than y=-63 bedrock trap");
        assertTrue(found.get().getY() > -60, "Must avoid y=-63 bedrock trap, got y=" + found.get().getY());
        assertEquals(64.0, found.get().getY(), 1e-6);

        // Even an open bedrock floor in (8,8) with 3+ headroom is deprioritized below (4,4) surface at y=64
        InMemoryWorldAccess openBedrockVsSurface = new InMemoryWorldAccess(World.Environment.NORMAL, -64, 320);
        openBedrockVsSurface.markChunkLoaded(0, 0);
        openBedrockVsSurface.setColumnBlock(8, -64, 8, Material.BEDROCK);
        openBedrockVsSurface.setColumnBlock(4, 63, 4, Material.GRASS_BLOCK);
        LoadedChunkSafeLocator openLocator = new LoadedChunkSafeLocator(
                config, openBedrockVsSurface, uuid -> false, logger, new Random(1L));
        Optional<Location> openFound = openLocator.findSafeLocation(world);
        assertTrue(openFound.isPresent());
        assertEquals(64.0, openFound.get().getY(), 1e-6,
                "Must prefer higher non-bedrock surface at y=64 over open y=-63 bedrock floor");

        // Also verify cramped 2-block bedrock pocket alone (with solid rock above and water surface) is rejected
        InMemoryWorldAccess pocketOnly = new InMemoryWorldAccess(World.Environment.NORMAL, -64, 320);
        pocketOnly.markChunkLoaded(0, 0);
        pocketOnly.setColumnBlock(8, -64, 8, Material.BEDROCK);
        for (int y = -61; y <= 62; y++) {
            pocketOnly.setColumnBlock(8, y, 8, Material.DEEPSLATE);
        }
        pocketOnly.setColumnBlock(8, 63, 8, Material.WATER);
        pocketOnly.setColumnBlock(8, 64, 8, Material.WATER);
        LoadedChunkSafeLocator pocketLocator = new LoadedChunkSafeLocator(
                config, pocketOnly, uuid -> false, logger, new Random(1L));
        assertTrue(pocketLocator.findSafeLocation(world).isEmpty(),
                "Cramped 2-block bedrock pocket must be rejected even when no other surface exists");
    }

    /**
     * Deterministic in-memory WorldAccess test double.
     */
    static final class InMemoryWorldAccess implements LoadedChunkSafeLocator.WorldAccess {
        private final World.Environment environment;
        private final int minHeight;
        private final int maxHeight;
        private final Set<LoadedChunkSafeLocator.ChunkCoord> loadedChunks = new HashSet<>();
        private final Map<Long, Material> blocks = new HashMap<>();
        private final Set<Long> probedColumns = new HashSet<>();
        private final AtomicInteger blockLookups = new AtomicInteger();
        private Location spawnLocation;
        private List<Player> players = List.of();

        InMemoryWorldAccess(World.Environment environment, int minHeight, int maxHeight) {
            this.environment = environment;
            this.minHeight = minHeight;
            this.maxHeight = maxHeight;
        }

        void markChunkLoaded(int cx, int cz) {
            loadedChunks.add(new LoadedChunkSafeLocator.ChunkCoord(cx, cz));
        }

        void addFlatLoadedChunk(int cx, int cz, int groundY, Material groundMaterial) {
            markChunkLoaded(cx, cz);
            for (int lx = 0; lx < 16; lx++) {
                for (int lz = 0; lz < 16; lz++) {
                    setColumnBlock((cx << 4) + lx, groundY, (cz << 4) + lz, groundMaterial);
                }
            }
        }

        void setColumnBlock(int x, int y, int z, Material material) {
            blocks.put(pack(x, y, z), material);
        }

        void setSpawnLocation(Location spawnLocation) {
            this.spawnLocation = spawnLocation;
        }

        void setPlayers(List<Player> players) {
            this.players = players;
        }

        int getDistinctColumnsProbed() {
            return probedColumns.size();
        }

        @Override
        public List<LoadedChunkSafeLocator.ChunkCoord> getLoadedChunks(World world) {
            return new ArrayList<>(loadedChunks);
        }

        @Override
        public boolean isChunkLoaded(World world, int chunkX, int chunkZ) {
            return loadedChunks.contains(new LoadedChunkSafeLocator.ChunkCoord(chunkX, chunkZ));
        }

        @Override
        public Material getBlockType(World world, int x, int y, int z) {
            if (!isChunkLoaded(world, x >> 4, z >> 4)) {
                throw new AssertionError("Unloaded chunk block queried at (" + x + ", " + y + ", " + z + ")");
            }
            blockLookups.incrementAndGet();
            probedColumns.add((((long) x) << 32) ^ (z & 0xffffffffL));
            return blocks.getOrDefault(pack(x, y, z), Material.AIR);
        }

        @Override
        public Location getSpawnLocation(World world) {
            return spawnLocation;
        }

        @Override
        public List<Player> getPlayers(World world) {
            return players;
        }

        @Override
        public World.Environment getEnvironment(World world) {
            return environment;
        }

        @Override
        public int getMinHeight(World world) {
            return minHeight;
        }

        @Override
        public int getMaxHeight(World world) {
            return maxHeight;
        }

        private static long pack(int x, int y, int z) {
            return (((long) x & 0x3FFFFFFL) << 38) | (((long) z & 0x3FFFFFFL) << 12) | ((long) y & 0xFFFL);
        }
    }
}
