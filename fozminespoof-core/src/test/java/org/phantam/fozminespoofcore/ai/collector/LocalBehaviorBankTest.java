package org.phantam.fozminespoofcore.ai.collector;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.BehaviorSummarySnapshot;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.MotionClip;

import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class LocalBehaviorBankTest {

    @TempDir
    Path tempDir;

    private Logger newSilentLogger() {
        Logger logger = Logger.getLogger("LocalBehaviorBankTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        return logger;
    }

    private static MotionClip clip(double health, double food, double dist, double entityType,
                                   boolean frontBlocked, ContextVector.HeldItemCategory held,
                                   String tag, long ts, List<MotionClip.TickFrame> frames) {
        ContextVector ctx = new ContextVector(health, food, dist, entityType, frontBlocked, held);
        return new MotionClip(ctx, tag, ts, frames);
    }

    private static MotionClip.TickFrame frame(float dYaw, float dPitch, float fwd, float strafe,
                                              boolean jump, boolean sprint, boolean sneak, boolean swing) {
        return new MotionClip.TickFrame(dYaw, dPitch, fwd, strafe, jump, sprint, sneak, swing);
    }

    @Test
    @DisplayName("Ring buffer evicts oldest clips on overflow while maintaining configured capacity")
    void testRingBufferEviction() throws Exception {
        Path storage = tempDir.resolve("small_ring.bin");
        LocalBehaviorBank smallBank = new LocalBehaviorBank(4, storage, 40, 30, newSilentLogger());

        for (int i = 1; i <= 7; i++) {
            smallBank.addClip(clip(i / 10.0, 0.8, 0.5, 0.0, false,
                    ContextVector.HeldItemCategory.EMPTY, "WANDER_" + i, i * 100L,
                    List.of(frame(0f, 0f, 0.215f, 0f, false, false, false, false))));
        }

        assertEquals(4, smallBank.size());
        assertEquals(7, smallBank.getNewSamplesSinceLastLearn());

        // Oldest 3 (WANDER_1..3) must be evicted; WANDER_4..7 remain
        ContextVector query = new ContextVector(0.1, 0.8, 0.5, 0.0, false, ContextVector.HeldItemCategory.EMPTY);
        List<MotionClip> all = smallBank.findNearest(query, 10, null);
        assertEquals(4, all.size());
        List<String> tags = all.stream().map(MotionClip::getActionTag).toList();
        assertFalse(tags.contains("WANDER_1"));
        assertFalse(tags.contains("WANDER_2"));
        assertFalse(tags.contains("WANDER_3"));
        assertTrue(tags.containsAll(List.of("WANDER_4", "WANDER_5", "WANDER_6", "WANDER_7")));

        // Verify config-backed bank honors clamped capacity [5000, 10000]
        Files.writeString(tempDir.resolve("ai-behavior.yml"), """
                enabled: true
                collector:
                  bank-capacity: 5000
                  data-directory: "data"
                """);
        AiBehaviorConfig config = new AiBehaviorConfig(tempDir.toFile(), newSilentLogger(), null);
        LocalBehaviorBank fullBank = new LocalBehaviorBank(config, newSilentLogger());
        assertEquals(5000, fullBank.getCapacity());
        for (int i = 0; i < 5025; i++) {
            fullBank.addClip(clip(1.0, 1.0, 1.0, 0.0, false,
                    ContextVector.HeldItemCategory.EMPTY, "WANDER", i, List.of()));
        }
        assertEquals(5000, fullBank.size());
    }

    @Test
    @DisplayName("Euclidean k-NN returns exact nearest neighbors ordered by distance and weighted sampling favors closest")
    void testKnnAccuracyAndWeightedSampling() {
        LocalBehaviorBank bank = new LocalBehaviorBank(50, tempDir.resolve("knn.bin"), 40, 30, newSilentLogger());

        MotionClip exact = clip(0.5, 0.5, 0.2, 1.0, false, ContextVector.HeldItemCategory.WEAPON, "ATTACK", 10L, List.of());
        MotionClip close = clip(0.52, 0.5, 0.22, 1.0, false, ContextVector.HeldItemCategory.WEAPON, "ATTACK", 20L, List.of());
        MotionClip medium = clip(0.8, 0.8, 0.5, 0.5, false, ContextVector.HeldItemCategory.TOOL, "MINE", 30L, List.of());
        MotionClip far = clip(1.0, 1.0, 1.0, 0.0, true, ContextVector.HeldItemCategory.FOOD, "EAT", 40L, List.of());

        bank.addClips(List.of(far, medium, exact, close));

        ContextVector query = new ContextVector(0.5, 0.5, 0.2, 1.0, false, ContextVector.HeldItemCategory.WEAPON);
        List<MotionClip> top2 = bank.findNearest(query, 2, null);

        assertEquals(2, top2.size());
        assertEquals(exact, top2.get(0));
        assertEquals(close, top2.get(1));

        // Weighted sampling with fixed seed should overwhelmingly pick exact over far
        Random rng = new Random(42L);
        int exactPicks = 0;
        for (int i = 0; i < 100; i++) {
            Optional<MotionClip> picked = bank.sampleNearestWeighted(query, 3, null, rng);
            assertTrue(picked.isPresent());
            if (picked.get().equals(exact)) {
                exactPicks++;
            }
        }
        assertTrue(exactPicks > 80, "Expected exact match to dominate inverse-distance weights, got " + exactPicks);
        assertTrue(bank.findNearest(query, 0, null).isEmpty());
        assertTrue(bank.sampleNearestWeighted(null, 3, null, rng).isEmpty());
    }

    @Test
    @DisplayName("preferredActionTag filters strictly to matching action tags (case-insensitive)")
    void testActionTagFiltering() {
        LocalBehaviorBank bank = new LocalBehaviorBank(50, tempDir.resolve("tags.bin"), 40, 30, newSilentLogger());

        MotionClip closestIdle = clip(0.5, 0.5, 0.5, 0.0, false, ContextVector.HeldItemCategory.EMPTY, "IDLE", 1L, List.of());
        MotionClip attack1 = clip(0.9, 0.9, 0.1, 1.0, false, ContextVector.HeldItemCategory.WEAPON, "ATTACK", 2L, List.of());
        MotionClip attack2 = clip(0.7, 0.8, 0.2, 1.0, false, ContextVector.HeldItemCategory.WEAPON, "ATTACK", 3L, List.of());
        MotionClip mine1 = clip(1.0, 1.0, 1.0, 0.0, true, ContextVector.HeldItemCategory.TOOL, "MINE", 4L, List.of());

        bank.addClips(List.of(closestIdle, attack1, attack2, mine1));

        ContextVector query = new ContextVector(0.5, 0.5, 0.5, 0.0, false, ContextVector.HeldItemCategory.EMPTY);
        List<MotionClip> attacks = bank.findNearest(query, 5, "attack");

        assertEquals(2, attacks.size());
        assertTrue(attacks.stream().allMatch(c -> "ATTACK".equals(c.getActionTag())));
        assertEquals(attack2, attacks.get(0));
        assertEquals(attack1, attacks.get(1));

        // Non-existent tag returns empty rather than leaking unrelated tags
        assertTrue(bank.findNearest(query, 3, "FLEE").isEmpty());
        assertTrue(bank.sampleNearestWeighted(query, 3, "FLEE", new Random(1L)).isEmpty());
    }

    @Test
    @DisplayName("Binary saveAtomically and loadFromDisk round-trips clips and statistics without leftover .tmp files")
    void testBinarySaveLoadRoundTrip() throws Exception {
        Path dataFile = tempDir.resolve("data").resolve(LocalBehaviorBank.DATA_FILE_NAME);
        LocalBehaviorBank source = new LocalBehaviorBank(100, dataFile, 40, 30, newSilentLogger());

        MotionClip clip1 = clip(0.9, 0.8, 0.4, 0.5, false, ContextVector.HeldItemCategory.WEAPON,
                "ATTACK", 1000L, List.of(
                        frame(4.0f, -1.0f, 0.28f, 0.14f, true, true, false, true),
                        frame(-2.5f, 0.5f, 0.215f, -0.28f, false, true, false, false)
                ));
        MotionClip clip2 = clip(1.0, 1.0, 1.0, 0.0, false, ContextVector.HeldItemCategory.EMPTY,
                "IDLE", 2000L, List.of(
                        frame(5.0f, 1.0f, 0.0f, 0.0f, false, false, false, false),
                        frame(0.0f, 0.0f, 0.0f, 0.0f, false, false, false, false)
                ));

        source.addClips(List.of(clip1, clip2));
        source.recordEatObservation(12);
        source.recordEatObservation(16);
        source.recordRetreatObservation(0.25);
        source.recordCommand("/spawn");
        source.recordCommand("/spawn");
        source.recordCommand("/home");
        source.recordChatSnippet("anyone wanna go mining?");

        assertTrue(source.saveAtomically());
        assertTrue(Files.exists(dataFile));

        // Ensure no leftover .tmp files remain in parent directory
        try (var stream = Files.list(dataFile.getParent())) {
            List<Path> tmpFiles = stream.filter(p -> p.getFileName().toString().endsWith(".tmp")).toList();
            assertTrue(tmpFiles.isEmpty(), "Leftover temp files found: " + tmpFiles);
        }

        // Load into a brand-new instance
        LocalBehaviorBank restored = new LocalBehaviorBank(100, dataFile, 40, 30, newSilentLogger());
        assertEquals(2, restored.size());
        assertEquals(2, restored.getNewSamplesSinceLastLearn());

        BehaviorSummarySnapshot snap = restored.snapshotSummary();
        assertEquals(2, snap.totalClips());
        assertEquals(14.0, snap.avgEatFoodLevel(), 1e-6);
        assertEquals(2, snap.eatObservationCount());
        assertEquals(0.25, snap.avgRetreatHealthRatio(), 1e-6);
        assertEquals(1, snap.retreatObservationCount());
        assertEquals(2, snap.commandCounts().get("/spawn"));
        assertEquals(1, snap.commandCounts().get("/home"));
        assertEquals(List.of("anyone wanna go mining?"), snap.recentChatSamples());
        assertEquals(List.of(clip1, clip2), restored.findNearest(clip1.getContext(), 2, null));
    }

    @Test
    @DisplayName("Corrupt or truncated learned_data.bin triggers warning and clean reset without throwing")
    void testCorruptAndTruncatedRecovery() throws Exception {
        Logger logger = newSilentLogger();
        List<String> warnings = new ArrayList<>();
        logger.addHandler(new Handler() {
            @Override public void publish(LogRecord record) {
                warnings.add(record.getMessage());
            }
            @Override public void flush() {}
            @Override public void close() {}
        });

        Path badMagicFile = tempDir.resolve("bad_magic.bin");
        Files.writeString(badMagicFile, "NOT_FZMB_CORRUPT_DATA");

        LocalBehaviorBank bank1 = new LocalBehaviorBank(100, badMagicFile, 40, 30, logger);
        assertEquals(0, bank1.size());
        assertFalse(warnings.isEmpty(), "Expected warning log on corrupt magic header");

        // Truncated valid-magic file
        Path truncatedFile = tempDir.resolve("truncated.bin");
        try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(truncatedFile))) {
            out.writeBytes("FZMB");
            out.writeInt(1); // version
            out.writeInt(5); // newSamples
            out.writeInt(10); // claims 10 clips but ends abruptly
        }

        warnings.clear();
        LocalBehaviorBank bank2 = new LocalBehaviorBank(100, truncatedFile, 40, 30, logger);
        assertEquals(0, bank2.size());
        assertEquals(0, bank2.getNewSamplesSinceLastLearn());
        assertFalse(warnings.isEmpty(), "Expected warning log on truncated EOF");
    }

    @Test
    @DisplayName("snapshotSummary aggregates rates/counts accurately and markProfileLearned resets delta counter")
    void testStatsSnapshotAndMarkLearned() {
        LocalBehaviorBank bank = new LocalBehaviorBank(100, tempDir.resolve("stats.bin"), 2, 2, newSilentLogger());

        // 2 moving clips: 1 sprint-jump, 1 walk-only -> sprintJumpRate = 0.5
        bank.addClip(clip(1.0, 1.0, 1.0, 0.0, false, ContextVector.HeldItemCategory.EMPTY, "WANDER", 1L, List.of(
                frame(0f, 0f, 0.28f, 0f, true, true, false, false),
                frame(0f, 0f, 0.28f, 0f, false, true, false, false)
        )));
        bank.addClip(clip(1.0, 1.0, 1.0, 0.0, false, ContextVector.HeldItemCategory.EMPTY, "WANDER", 2L, List.of(
                frame(0f, 0f, 0.215f, 0f, false, false, false, false)
        )));

        // 1 combat clip with full strafe (0.28) + 0 strafe -> avg intensity = 0.5
        bank.addClip(clip(0.8, 0.9, 0.2, 1.0, false, ContextVector.HeldItemCategory.WEAPON, "ATTACK", 3L, List.of(
                frame(2f, 0f, 0.215f, 0.28f, false, true, false, true),
                frame(-2f, 0f, 0.215f, 0.0f, false, true, false, false)
        )));

        // 1 idle clip with 1 look frame and 1 static frame -> idleLookFrequency = 0.5
        bank.addClip(clip(1.0, 1.0, 1.0, 0.0, false, ContextVector.HeldItemCategory.EMPTY, "IDLE", 4L, List.of(
                frame(6.0f, 0f, 0f, 0f, false, false, false, false),
                frame(0f, 0f, 0f, 0f, false, false, false, false)
        )));

        bank.recordEatObservation(10);
        bank.recordEatObservation(14);
        bank.recordRetreatObservation(0.20);
        bank.recordRetreatObservation(0.30);
        bank.recordCommand("/spawn");
        bank.recordCommand("/home");
        bank.recordCommand("/home");
        bank.recordCommand("/is");
        bank.recordChatSnippet("chat 1");
        bank.recordChatSnippet("chat 2");
        bank.recordChatSnippet("chat 3");

        BehaviorSummarySnapshot snap = bank.snapshotSummary();
        assertEquals(4, snap.totalClips());
        assertEquals(4, snap.newSamplesSinceLastLearn());
        // Moving clips: WANDER(1) sprint-jump, WANDER(2) walk, ATTACK(3) sprinting -> 1 / 3
        assertEquals(1.0 / 3.0, snap.observedSprintJumpRate(), 1e-6);
        assertEquals(0.5, snap.observedCombatStrafeIntensity(), 1e-6);
        assertEquals(0.5, snap.observedIdleLookFrequency(), 1e-6);
        assertEquals(12.0, snap.avgEatFoodLevel(), 1e-6);
        assertEquals(2, snap.eatObservationCount());
        assertEquals(0.25, snap.avgRetreatHealthRatio(), 1e-6);
        assertEquals(2, snap.retreatObservationCount());
        assertEquals(2, snap.actionTagCounts().get("WANDER"));
        assertEquals(1, snap.actionTagCounts().get("ATTACK"));
        assertEquals(1, snap.actionTagCounts().get("IDLE"));
        // Bounded top 2 commands and last 2 chats per maxCommandSamplesPerBatch=2, maxChatSamplesPerBatch=2
        assertEquals(2, snap.commandCounts().size());
        assertEquals(2, snap.commandCounts().get("/home"));
        assertEquals(List.of("chat 2", "chat 3"), snap.recentChatSamples());

        bank.markProfileLearned();
        assertEquals(0, bank.getNewSamplesSinceLastLearn());
    }

    @Test
    @DisplayName("Concurrent writers and k-NN readers operate safely under ReadWriteLock")
    void testConcurrentAccess() throws Exception {
        LocalBehaviorBank bank = new LocalBehaviorBank(256, tempDir.resolve("concurrent.bin"), 40, 30, newSilentLogger());
        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch latch = new CountDownLatch(threads);
        AtomicInteger errors = new AtomicInteger();

        for (int t = 0; t < threads; t++) {
            final int workerId = t;
            pool.submit(() -> {
                try {
                    for (int i = 0; i < 150; i++) {
                        if (workerId % 2 == 0) {
                            bank.addClip(clip((i % 10) / 10.0, 0.8, 0.3, 0.5, false,
                                    ContextVector.HeldItemCategory.WEAPON, "ATTACK", i, List.of()));
                        } else {
                            bank.findNearest(new ContextVector(0.5, 0.8, 0.3, 0.5, false,
                                    ContextVector.HeldItemCategory.WEAPON), 5, null);
                            bank.snapshotSummary();
                        }
                    }
                } catch (Throwable ex) {
                    errors.incrementAndGet();
                } finally {
                    latch.countDown();
                }
            });
        }

        assertTrue(latch.await(10, TimeUnit.SECONDS));
        pool.shutdownNow();
        assertEquals(0, errors.get());
        assertEquals(256, bank.size());
    }
}
