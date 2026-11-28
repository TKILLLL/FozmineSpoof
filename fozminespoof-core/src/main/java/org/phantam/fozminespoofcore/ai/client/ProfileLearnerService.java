package org.phantam.fozminespoofcore.ai.client;

import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.BehaviorBankView;
import org.phantam.fozminespoofcore.ai.model.BehaviorSummarySnapshot;
import org.phantam.fozminespoofcore.ai.model.ProfileProvider;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Slow-loop asynchronous profile learning service.
 * Loads {@code <dataDir>/server_profile.json} on startup (falling back to cold-start defaults),
 * periodically evaluates sample thresholds against {@link BehaviorBankView}, synthesizes updated
 * {@link ServerBehaviorProfile} snapshots via {@link AiApiClient} with local statistical fallback,
 * and atomically persists the merged profile to disk.
 */
public class ProfileLearnerService implements ProfileProvider {

    static final String PROFILE_FILE_NAME = "server_profile.json";
    static final int TIME_TRIGGER_MIN_NEW_SAMPLES = 20;
    private static final long CHECK_PERIOD_SECONDS = 5L;
    private static final AtomicInteger THREAD_COUNTER = new AtomicInteger(1);

    private final AiBehaviorConfig config;
    private final BehaviorBankView bank;
    private final AiApiClient aiApiClient;
    private final Logger logger;
    private final LongSupplier clockMillis;
    private final Path profilePath;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean learningInProgress = new AtomicBoolean(false);

    private volatile ServerBehaviorProfile currentProfile;
    private volatile long lastLearnTimestampMs;
    private volatile ScheduledExecutorService scheduler;
    private volatile ScheduledFuture<?> checkTask;
    private volatile CompletableFuture<ServerBehaviorProfile> inFlightLearnFuture;

    public ProfileLearnerService(AiBehaviorConfig config,
                                 BehaviorBankView bank,
                                 AiApiClient aiApiClient,
                                 Logger logger) {
        this(config, bank, aiApiClient, logger, System::currentTimeMillis);
    }

    ProfileLearnerService(AiBehaviorConfig config,
                          BehaviorBankView bank,
                          AiApiClient aiApiClient,
                          Logger logger,
                          LongSupplier clockMillis) {
        this.config = Objects.requireNonNull(config, "config");
        this.bank = Objects.requireNonNull(bank, "bank");
        this.aiApiClient = aiApiClient;
        this.logger = (logger != null) ? logger : Logger.getLogger(ProfileLearnerService.class.getName());
        this.clockMillis = (clockMillis != null) ? clockMillis : System::currentTimeMillis;
        this.profilePath = config.resolveDataDirectory().resolve(PROFILE_FILE_NAME);
        this.currentProfile = ServerBehaviorProfile.loadFromFile(this.profilePath);
        this.lastLearnTimestampMs = this.clockMillis.getAsLong();
    }

    /**
     * Loads the persisted profile if present and starts the async slow-loop learning scheduler.
     */
    public synchronized void start() {
        this.currentProfile = ServerBehaviorProfile.loadFromFile(this.profilePath);
        if (!running.compareAndSet(false, true)) {
            return;
        }
        this.lastLearnTimestampMs = clockMillis.getAsLong();
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "FozmineSpoof-AI-Learner-" + THREAD_COUNTER.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });
        this.checkTask = this.scheduler.scheduleAtFixedRate(
                this::safeEvaluateScheduledTrigger,
                CHECK_PERIOD_SECONDS,
                CHECK_PERIOD_SECONDS,
                TimeUnit.SECONDS
        );
        DebugLogger.log(logger, "ProfileLearnerService: started (path=%s, sampleCount=%d)",
                profilePath, currentProfile.getSampleCount());
    }

    /**
     * Stops the slow-loop learning scheduler cleanly.
     */
    public synchronized void stop() {
        running.set(false);
        ScheduledFuture<?> task = this.checkTask;
        this.checkTask = null;
        if (task != null) {
            task.cancel(false);
        }
        ScheduledExecutorService exec = this.scheduler;
        this.scheduler = null;
        if (exec != null) {
            exec.shutdownNow();
        }
    }

    @Override
    public ServerBehaviorProfile getCurrentProfile() {
        return currentProfile;
    }

    /**
     * Evaluates threshold conditions and triggers async learning if due.
     *
     * @return the in-flight learning future if triggered, or {@code null} if thresholds were not met
     */
    CompletableFuture<ServerBehaviorProfile> evaluateScheduledTrigger() {
        if (!config.isEnabled() || !config.isLearningEnabled()) {
            return null;
        }
        int newSamples = bank.getNewSamplesSinceLastLearn();
        long elapsedMs = Math.max(0L, clockMillis.getAsLong() - lastLearnTimestampMs);
        long intervalMs = Math.max(1L, config.getLearningIntervalSeconds()) * 1000L;

        boolean sampleThresholdMet = newSamples >= Math.max(1, config.getMinNewSamples());
        boolean timeThresholdMet = elapsedMs >= intervalMs && newSamples >= TIME_TRIGGER_MIN_NEW_SAMPLES;

        if (!sampleThresholdMet && !timeThresholdMet) {
            return null;
        }
        return triggerLearnNowAsync();
    }

    /**
     * Immediately triggers asynchronous profile synthesis (guarded against overlapping runs).
     */
    public CompletableFuture<ServerBehaviorProfile> triggerLearnNowAsync() {
        if (!learningInProgress.compareAndSet(false, true)) {
            CompletableFuture<ServerBehaviorProfile> existing = this.inFlightLearnFuture;
            return existing != null ? existing : CompletableFuture.completedFuture(currentProfile);
        }

        final ServerBehaviorProfile baseline = this.currentProfile;
        final BehaviorSummarySnapshot snapshot;
        try {
            snapshot = bank.snapshotSummary();
        } catch (Throwable t) {
            learningInProgress.set(false);
            logger.log(Level.WARNING, "[ProfileLearnerService] Failed to snapshot behavior bank: " + t.getMessage(), t);
            return CompletableFuture.completedFuture(baseline);
        }

        CompletableFuture<ServerBehaviorProfile> future;
        if (aiApiClient != null && aiApiClient.isConfigured() && !aiApiClient.isRateLimited()) {
            future = aiApiClient.requestProfileSynthesis(baseline, snapshot)
                    .handle((aiProfile, ex) -> {
                        if (ex != null) {
                            DebugLogger.log(logger, "ProfileLearnerService: AI synthesis failed (%s), using local stats.",
                                    ex.getMessage());
                        }
                        return completeLearningCycle(baseline, snapshot, aiProfile);
                    });
        } else {
            future = CompletableFuture.supplyAsync(() -> completeLearningCycle(baseline, snapshot, null));
        }

        this.inFlightLearnFuture = future;
        future.whenComplete((result, ex) -> {
            this.inFlightLearnFuture = null;
            this.learningInProgress.set(false);
        });
        return future;
    }

    private ServerBehaviorProfile completeLearningCycle(ServerBehaviorProfile baseline,
                                                        BehaviorSummarySnapshot snapshot,
                                                        ServerBehaviorProfile aiProfile) {
        try {
            int observedTotal = Math.max(
                    snapshot.totalClips(),
                    baseline.getSampleCount() + snapshot.newSamplesSinceLastLearn()
            );

            ServerBehaviorProfile incoming = (aiProfile != null)
                    ? aiProfile.validated()
                    : synthesizeLocally(baseline, snapshot);

            ServerBehaviorProfile merged = baseline.mergeWith(incoming, observedTotal);
            this.currentProfile = merged;
            this.lastLearnTimestampMs = clockMillis.getAsLong();

            bank.markProfileLearned();
            merged.saveAtomically(profilePath);
            DebugLogger.log(logger, "ProfileLearnerService: updated profile (source=%s, samples=%d, style=%s)",
                    aiProfile != null ? "AI" : "LOCAL", merged.getSampleCount(), merged.getDetectedGamemodeStyle());
            return merged;
        } catch (IOException ioEx) {
            logger.log(Level.WARNING, "[ProfileLearnerService] Failed to persist server_profile.json: "
                    + ioEx.getMessage(), ioEx);
            return this.currentProfile;
        } catch (Throwable t) {
            logger.log(Level.WARNING, "[ProfileLearnerService] Unexpected error during profile learning: "
                    + t.getMessage(), t);
            return this.currentProfile;
        }
    }

    /**
     * Synthesizes a {@link ServerBehaviorProfile} purely from observed {@link BehaviorSummarySnapshot} metrics
     * when the remote AI API is unconfigured, rate-limited, or unavailable.
     */
    static ServerBehaviorProfile synthesizeLocally(ServerBehaviorProfile baseline,
                                                   BehaviorSummarySnapshot snapshot) {
        ServerBehaviorProfile safeBase = (baseline != null)
                ? baseline.validated()
                : ServerBehaviorProfile.coldStartDefault();
        if (snapshot == null) {
            return safeBase;
        }

        boolean hasMotionClips = snapshot.totalClips() > 0 || snapshot.newSamplesSinceLastLearn() > 0;
        double sprintJump = (hasMotionClips && snapshot.observedSprintJumpRate() > 0.0)
                ? snapshot.observedSprintJumpRate()
                : safeBase.getSprintJumpProbability();

        boolean hasCombat = snapshot.actionTagCounts().getOrDefault("ATTACK", 0) > 0
                || snapshot.observedCombatStrafeIntensity() > 0.0;
        double strafeIntensity = hasCombat
                ? snapshot.observedCombatStrafeIntensity()
                : safeBase.getAvgCombatStrafeIntensity();

        boolean hasIdle = snapshot.actionTagCounts().getOrDefault("IDLE", 0) > 0
                || snapshot.actionTagCounts().getOrDefault("LOOK_AROUND", 0) > 0
                || snapshot.observedIdleLookFrequency() > 0.0;
        double idleLook = hasIdle
                ? snapshot.observedIdleLookFrequency()
                : safeBase.getIdleLookFrequency();

        double retreatThreshold = snapshot.retreatObservationCount() > 0
                ? snapshot.avgRetreatHealthRatio()
                : safeBase.getRetreatHealthThreshold();

        int eatThreshold = snapshot.eatObservationCount() > 0
                ? (int) Math.round(snapshot.avgEatFoodLevel())
                : safeBase.getEatFoodThreshold();

        List<String> topCommands = snapshot.commandCounts().entrySet().stream()
                .filter(e -> e.getKey() != null && !e.getKey().isBlank() && e.getValue() != null && e.getValue() > 0)
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .limit(10)
                .map(Map.Entry::getKey)
                .toList();
        if (topCommands.isEmpty()) {
            topCommands = safeBase.getCommonCommands();
        }

        String gamemodeStyle = inferGamemodeStyle(safeBase.getDetectedGamemodeStyle(), snapshot.commandCounts());
        int observedTotal = Math.max(snapshot.totalClips(), safeBase.getSampleCount() + snapshot.newSamplesSinceLastLearn());

        return new ServerBehaviorProfile(
                gamemodeStyle,
                sprintJump,
                retreatThreshold,
                eatThreshold,
                strafeIntensity,
                idleLook,
                topCommands,
                safeBase.getChatToneSummary(),
                observedTotal
        ).validated();
    }

    private static String inferGamemodeStyle(String fallbackStyle, Map<String, Integer> commandCounts) {
        if (commandCounts == null || commandCounts.isEmpty()) {
            return fallbackStyle;
        }
        for (String cmd : commandCounts.keySet()) {
            if (cmd == null) {
                continue;
            }
            String lower = cmd.trim().toLowerCase(Locale.ROOT);
            if (lower.startsWith("/is") || lower.startsWith("/island") || lower.startsWith("/ob")) {
                return "SKYBLOCK";
            }
            if (lower.startsWith("/f ") || lower.equals("/f") || lower.startsWith("/faction")) {
                return "FACTIONS";
            }
            if (lower.startsWith("/plot") || lower.startsWith("/p ")) {
                return "CREATIVE_PLOTS";
            }
        }
        return fallbackStyle;
    }

    private void safeEvaluateScheduledTrigger() {
        if (!running.get()) {
            return;
        }
        try {
            evaluateScheduledTrigger();
        } catch (Throwable t) {
            logger.log(Level.WARNING, "[ProfileLearnerService] Scheduled learning check failed: " + t.getMessage(), t);
        }
    }

    Path getProfilePath() {
        return profilePath;
    }

    boolean isLearningInProgress() {
        return learningInProgress.get();
    }
}
