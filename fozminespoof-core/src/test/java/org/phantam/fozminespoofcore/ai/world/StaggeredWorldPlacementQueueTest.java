package org.phantam.fozminespoofcore.ai.world;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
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
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StaggeredWorldPlacementQueueTest {

    @TempDir
    Path tempDir;

    private Logger logger;
    private List<String> logs;

    @BeforeEach
    void setUp() {
        DebugLogger.setDebugEnabled(false);
        logs = new ArrayList<>();
        logger = Logger.getLogger("StaggeredWorldPlacementQueueTest-" + UUID.randomUUID());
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

    private Player mockOnlineBot(UUID id) {
        Player bot = mock(Player.class);
        when(bot.getUniqueId()).thenReturn(id);
        when(bot.isOnline()).thenReturn(true);
        return bot;
    }

    @Test
    @DisplayName("Throttles placements to batchSize per flush in FIFO order and deduplicates duplicate UUIDs")
    void testBatchThrottlingAndDeduplication() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                worlds:
                  placement-batch-size: 2
                  placement-batch-interval-ticks: 20
                  max-location-probes-per-tick: 8
                  min-tps-threshold: 18.0
                """);

        World world = mock(World.class);
        when(world.getName()).thenReturn("world");

        LoadedChunkSafeLocatorTest.InMemoryWorldAccess access =
                new LoadedChunkSafeLocatorTest.InMemoryWorldAccess(World.Environment.NORMAL, 0, 128);
        access.addFlatLoadedChunk(0, 0, 64, Material.GRASS_BLOCK);

        LoadedChunkSafeLocator locator = new LoadedChunkSafeLocator(
                config, access, uuid -> false, logger, new Random(1L));

        List<UUID> placedOrder = new ArrayList<>();
        StaggeredWorldPlacementQueue queue = new StaggeredWorldPlacementQueue(
                config,
                locator,
                () -> 20.0,
                (bot, loc) -> placedOrder.add(bot.getUniqueId()),
                logger
        );

        UUID bot1 = UUID.randomUUID();
        UUID bot2 = UUID.randomUUID();
        UUID bot3 = UUID.randomUUID();
        UUID bot4 = UUID.randomUUID();
        UUID bot5 = UUID.randomUUID();

        assertTrue(queue.enqueue(mockOnlineBot(bot1), world, null));
        assertFalse(queue.enqueue(mockOnlineBot(bot1), world, null), "Duplicate enqueue for same UUID must be ignored");
        assertTrue(queue.enqueue(mockOnlineBot(bot2), world, null));
        assertTrue(queue.enqueue(mockOnlineBot(bot3), world, null));
        assertTrue(queue.enqueue(mockOnlineBot(bot4), world, null));
        assertTrue(queue.enqueue(mockOnlineBot(bot5), world, null));

        assertEquals(5, queue.getPendingCount());

        // Batch 1 -> places 2 (bot1, bot2)
        assertEquals(2, queue.processNextBatch());
        assertEquals(3, queue.getPendingCount());
        assertEquals(2, queue.getPlacedCount());
        assertEquals(List.of(bot1, bot2), placedOrder);

        // Batch 2 -> places 2 (bot3, bot4)
        assertEquals(2, queue.processNextBatch());
        assertEquals(1, queue.getPendingCount());
        assertEquals(4, queue.getPlacedCount());
        assertEquals(List.of(bot1, bot2, bot3, bot4), placedOrder);

        // Batch 3 -> places remaining 1 (bot5)
        assertEquals(1, queue.processNextBatch());
        assertEquals(0, queue.getPendingCount());
        assertEquals(5, queue.getPlacedCount());
        assertEquals(List.of(bot1, bot2, bot3, bot4, bot5), placedOrder);
    }

    @Test
    @DisplayName("TPS guard pauses placement when TPS < threshold and resumes when TPS recovers")
    void testTpsGuardPauseAndResume() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                worlds:
                  placement-batch-size: 2
                  min-tps-threshold: 18.0
                """);

        World world = mock(World.class);
        when(world.getName()).thenReturn("world");

        LoadedChunkSafeLocatorTest.InMemoryWorldAccess access =
                new LoadedChunkSafeLocatorTest.InMemoryWorldAccess(World.Environment.NORMAL, 0, 128);
        access.addFlatLoadedChunk(0, 0, 64, Material.GRASS_BLOCK);

        LoadedChunkSafeLocator locator = new LoadedChunkSafeLocator(
                config, access, uuid -> false, logger, new Random(1L));

        AtomicDouble simulatedTps = new AtomicDouble(16.2);
        List<Location> teleports = new ArrayList<>();
        StaggeredWorldPlacementQueue queue = new StaggeredWorldPlacementQueue(
                config,
                locator,
                simulatedTps::get,
                (bot, loc) -> teleports.add(loc),
                logger
        );

        UUID botId = UUID.randomUUID();
        AtomicInteger callbackCount = new AtomicInteger();
        queue.enqueue(mockOnlineBot(botId), world, callbackCount::incrementAndGet);

        DebugLogger.setDebugEnabled(true);
        assertEquals(0, queue.processNextBatch(), "Must pause when TPS=16.2 < 18.0");
        assertEquals(1, queue.getPausedByTpsCount());
        assertEquals(1, queue.getPendingCount());
        assertEquals(0, queue.getPlacedCount());
        assertTrue(teleports.isEmpty());
        assertTrue(logs.stream().anyMatch(m -> m.contains("[AI-WORLD] Placement paused due to low TPS")),
                "Must log [AI-WORLD] Placement paused due to low TPS");

        // Recover TPS above threshold -> resumes and places bot
        simulatedTps.set(19.5);
        assertEquals(1, queue.processNextBatch());
        assertEquals(0, queue.getPendingCount());
        assertEquals(1, queue.getPlacedCount());
        assertEquals(1, callbackCount.get());
        assertEquals(1, teleports.size());
    }

    @Test
    @DisplayName("Re-queues on temporary lack of loaded chunks and drops after bounded retries")
    void testRetryOnTemporaryNoLoadedChunkAndBoundedRetries() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                worlds:
                  placement-batch-size: 2
                  max-location-probes-per-tick: 4
                  min-tps-threshold: 18.0
                """);

        World world = mock(World.class);
        when(world.getName()).thenReturn("world");

        LoadedChunkSafeLocatorTest.InMemoryWorldAccess access =
                new LoadedChunkSafeLocatorTest.InMemoryWorldAccess(World.Environment.NORMAL, 0, 128);
        LoadedChunkSafeLocator locator = new LoadedChunkSafeLocator(
                config, access, uuid -> false, logger, new Random(1L));

        List<UUID> placed = new ArrayList<>();
        StaggeredWorldPlacementQueue queue = new StaggeredWorldPlacementQueue(
                config,
                locator,
                () -> 20.0,
                (bot, loc) -> placed.add(bot.getUniqueId()),
                logger,
                3
        );

        UUID bot1 = UUID.randomUUID();
        queue.enqueue(mockOnlineBot(bot1), world, null);

        // Batch 1: no loaded chunks yet -> deferred and remains pending
        assertEquals(0, queue.processNextBatch());
        assertEquals(1, queue.getPendingCount());
        assertEquals(1, queue.getDeferredCount());
        assertEquals(0, queue.getPlacedCount());

        // Chunk becomes loaded -> next batch places bot1 immediately
        access.addFlatLoadedChunk(1, 1, 64, Material.STONE);
        assertEquals(1, queue.processNextBatch());
        assertEquals(0, queue.getPendingCount());
        assertEquals(1, queue.getPlacedCount());
        assertEquals(List.of(bot1), placed);

        // Now verify bounded retries drop an impossible placement after maxRetries=3
        World emptyWorld = mock(World.class);
        when(emptyWorld.getName()).thenReturn("empty_world");
        LoadedChunkSafeLocatorTest.InMemoryWorldAccess emptyAccess =
                new LoadedChunkSafeLocatorTest.InMemoryWorldAccess(World.Environment.NORMAL, 0, 128);
        LoadedChunkSafeLocator emptyLocator = new LoadedChunkSafeLocator(
                config, emptyAccess, uuid -> false, logger, new Random(1L));
        StaggeredWorldPlacementQueue boundedQueue = new StaggeredWorldPlacementQueue(
                config,
                emptyLocator,
                () -> 20.0,
                (bot, loc) -> {},
                logger,
                3
        );

        boundedQueue.enqueue(mockOnlineBot(UUID.randomUUID()), emptyWorld, null);
        for (int i = 0; i < 10; i++) {
            boundedQueue.processNextBatch();
        }
        assertEquals(0, boundedQueue.getPendingCount(), "Must drop after bounded retries instead of looping forever");
        assertEquals(1, boundedQueue.getDroppedCount());
        assertEquals(3, boundedQueue.getDeferredCount());
    }

    private static final class AtomicDouble {
        private volatile double value;

        AtomicDouble(double value) {
            this.value = value;
        }

        double get() {
            return value;
        }

        void set(double value) {
            this.value = value;
        }
    }
}
