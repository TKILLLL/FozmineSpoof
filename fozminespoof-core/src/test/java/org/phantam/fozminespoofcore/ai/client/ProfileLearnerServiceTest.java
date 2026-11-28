package org.phantam.fozminespoofcore.ai.client;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.BehaviorBankView;
import org.phantam.fozminespoofcore.ai.model.BehaviorSummarySnapshot;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link ProfileLearnerService}.
 */
class ProfileLearnerServiceTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Cold-start loads default profile when server_profile.json is absent, or loads existing file")
    void testColdStartAndDiskReload() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                enabled: true
                collector:
                  data-directory: "data"
                """);
        BehaviorBankView bank = mock(BehaviorBankView.class);

        ProfileLearnerService cold = new ProfileLearnerService(config, bank, null, silentLogger());
        assertEquals(ServerBehaviorProfile.coldStartDefault(), cold.getCurrentProfile());

        ServerBehaviorProfile saved = new ServerBehaviorProfile(
                "SKYBLOCK", 0.55, 0.30, 15, 0.62, 0.40,
                List.of("/is", "/spawn"), "friendly skyblock", 240
        );
        saved.saveAtomically(config.resolveDataDirectory().resolve(ProfileLearnerService.PROFILE_FILE_NAME));

        ProfileLearnerService reloaded = new ProfileLearnerService(config, bank, null, silentLogger());
        assertEquals(saved, reloaded.getCurrentProfile());
    }

    @Test
    @DisplayName("150-sample threshold and time-elapsed + 20-sample threshold trigger learning")
    void testThresholdsTriggerLearning() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                enabled: true
                collector:
                  data-directory: "data"
                learning:
                  enabled: true
                  interval-seconds: 180
                  min-new-samples: 150
                """);
        BehaviorBankView bank = mock(BehaviorBankView.class);
        BehaviorSummarySnapshot snapshot = new BehaviorSummarySnapshot(
                150, 150, 0.50, 0.60, 0.35, 16.0, 8, 0.25, 4,
                Map.of("WANDER", 100, "ATTACK", 50),
                Map.of("/spawn", 25),
                List.of("gg")
        );
        when(bank.snapshotSummary()).thenReturn(snapshot);

        AtomicLong clock = new AtomicLong(10_000L);
        ProfileLearnerService service = new ProfileLearnerService(config, bank, null, silentLogger(), clock::get);

        // Below both thresholds -> no trigger
        when(bank.getNewSamplesSinceLastLearn()).thenReturn(50);
        assertNull(service.evaluateScheduledTrigger());

        // >= 150 samples -> immediate trigger
        when(bank.getNewSamplesSinceLastLearn()).thenReturn(150);
        CompletableFuture<ServerBehaviorProfile> f1 = service.evaluateScheduledTrigger();
        assertNotNull(f1);
        ServerBehaviorProfile learned1 = f1.get(5, TimeUnit.SECONDS);
        assertEquals(150, learned1.getSampleCount());
        verify(bank, times(1)).markProfileLearned();

        // Advance >= 180s with only 10 new samples -> does NOT trigger (needs >= 20)
        clock.addAndGet(185_000L);
        when(bank.getNewSamplesSinceLastLearn()).thenReturn(10);
        assertNull(service.evaluateScheduledTrigger());

        // With 25 new samples and >= 180s elapsed -> triggers
        when(bank.getNewSamplesSinceLastLearn()).thenReturn(25);
        CompletableFuture<ServerBehaviorProfile> f2 = service.evaluateScheduledTrigger();
        assertNotNull(f2);
        f2.get(5, TimeUnit.SECONDS);
        verify(bank, times(2)).markProfileLearned();
    }

    @Test
    @DisplayName("AI synthesis merges with baseline, calls markProfileLearned, and writes server_profile.json atomically")
    void testAiSynthesisMergeAndAtomicSave() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                enabled: true
                collector:
                  data-directory: "data"
                """);
        BehaviorBankView bank = mock(BehaviorBankView.class);
        BehaviorSummarySnapshot snapshot = new BehaviorSummarySnapshot(
                300, 160, 0.45, 0.50, 0.25, 14.0, 5, 0.22, 3,
                Map.of("MINE", 120), Map.of("/home", 12), List.of("need iron")
        );
        when(bank.snapshotSummary()).thenReturn(snapshot);

        AiApiClient aiClient = mock(AiApiClient.class);
        when(aiClient.isConfigured()).thenReturn(true);
        when(aiClient.isRateLimited()).thenReturn(false);

        ServerBehaviorProfile aiIncoming = new ServerBehaviorProfile(
                "SMP", 0.70, 0.35, 16, 0.80, 0.45,
                List.of("/home", "/tpa"), "chill survival", 300
        );
        when(aiClient.requestProfileSynthesis(any(), eq(snapshot)))
                .thenReturn(CompletableFuture.completedFuture(aiIncoming));

        ProfileLearnerService service = new ProfileLearnerService(config, bank, aiClient, silentLogger());
        ServerBehaviorProfile result = service.triggerLearnNowAsync().get(5, TimeUnit.SECONDS);

        assertEquals("SMP", result.getDetectedGamemodeStyle());
        assertEquals(300, result.getSampleCount());
        assertEquals(List.of("/home", "/tpa"), result.getCommonCommands());
        verify(bank, times(1)).markProfileLearned();

        Path savedFile = config.resolveDataDirectory().resolve(ProfileLearnerService.PROFILE_FILE_NAME);
        assertTrue(Files.exists(savedFile));
        assertEquals(result, ServerBehaviorProfile.loadFromFile(savedFile));
    }

    @Test
    @DisplayName("Falls back to local statistical synthesis when AI API returns null or is unconfigured")
    void testLocalStatisticalFallbackAndConcurrencyGuard() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                enabled: true
                collector:
                  data-directory: "data"
                """);
        BehaviorBankView bank = mock(BehaviorBankView.class);
        BehaviorSummarySnapshot snapshot = new BehaviorSummarySnapshot(
                180, 180,
                0.72, 0.64, 0.42,
                16.4, 12,
                0.31, 6,
                Map.of("WANDER", 100, "ATTACK", 40, "IDLE", 40),
                Map.of("/is", 35, "/spawn", 20),
                List.of("selling cobble")
        );
        when(bank.snapshotSummary()).thenReturn(snapshot);

        AiApiClient aiClient = mock(AiApiClient.class);
        when(aiClient.isConfigured()).thenReturn(true);
        when(aiClient.isRateLimited()).thenReturn(false);
        CompletableFuture<ServerBehaviorProfile> delayedNull = new CompletableFuture<>();
        when(aiClient.requestProfileSynthesis(any(), eq(snapshot))).thenReturn(delayedNull);

        ProfileLearnerService service = new ProfileLearnerService(config, bank, aiClient, silentLogger());
        CompletableFuture<ServerBehaviorProfile> firstRun = service.triggerLearnNowAsync();
        CompletableFuture<ServerBehaviorProfile> concurrentRun = service.triggerLearnNowAsync();

        // Concurrent trigger must return the same in-flight future without launching a second synthesis
        assertSame(firstRun, concurrentRun);
        verify(aiClient, times(1)).requestProfileSynthesis(any(), any());

        // Complete AI call with null -> local statistical synthesis kicks in
        delayedNull.complete(null);
        ServerBehaviorProfile result = firstRun.get(5, TimeUnit.SECONDS);

        assertEquals("SKYBLOCK", result.getDetectedGamemodeStyle());
        assertEquals(0.72, result.getSprintJumpProbability(), 1e-6);
        assertEquals(0.64, result.getAvgCombatStrafeIntensity(), 1e-6);
        assertEquals(0.42, result.getIdleLookFrequency(), 1e-6);
        assertEquals(16, result.getEatFoodThreshold());
        assertEquals(0.31, result.getRetreatHealthThreshold(), 1e-6);
        assertEquals(List.of("/is", "/spawn"), result.getCommonCommands());
        assertEquals(180, result.getSampleCount());
        verify(bank, times(1)).markProfileLearned();
        assertFalse(service.isLearningInProgress());
    }

    private AiBehaviorConfig writeConfig(String yaml) throws Exception {
        Files.writeString(tempDir.resolve("ai-behavior.yml"), yaml);
        return new AiBehaviorConfig(tempDir.toFile(), silentLogger(), null);
    }

    private static Logger silentLogger() {
        Logger logger = Logger.getLogger("ProfileLearnerServiceTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        return logger;
    }
}
