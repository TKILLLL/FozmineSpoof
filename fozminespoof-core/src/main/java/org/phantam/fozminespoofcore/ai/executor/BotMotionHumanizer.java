package org.phantam.fozminespoofcore.ai.executor;

import org.bukkit.Location;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.BehaviorBankView;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.MotionClip;
import org.phantam.fozminespoofcore.ai.model.ProfileProvider;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Humanizes fake player head rotation and per-tick motion using recorded {@link MotionClip} playback
 * with procedural cold-start fallback shaped by {@link ServerBehaviorProfile}.
 */
public class BotMotionHumanizer {

    static final int DEFAULT_KNN_K = 5;
    private static final int JUMP_COOLDOWN_TICKS = 10;
    private static final double DEFAULT_MAX_YAW_STEP = 18.0;
    private static final double DEFAULT_MAX_PITCH_STEP = 12.0;
    private static final double DEFAULT_WALK_SPEED = 0.215;
    private static final double DEFAULT_SPRINT_SPEED = 0.28;

    private final AiBehaviorConfig config;
    private final BehaviorBankView behaviorBank;
    private final ProfileProvider profileProvider;
    private final Random injectedRandom;
    private final ConcurrentHashMap<UUID, PlaybackCursor> playbackQueue = new ConcurrentHashMap<>();
    private final AtomicLong noiseStep = new AtomicLong(0L);

    public BotMotionHumanizer(AiBehaviorConfig config,
                              BehaviorBankView behaviorBank,
                              ProfileProvider profileProvider) {
        this(config, behaviorBank, profileProvider, null);
    }

    public BotMotionHumanizer(AiBehaviorConfig config,
                              BehaviorBankView behaviorBank,
                              ProfileProvider profileProvider,
                              Random random) {
        this.config = config;
        this.behaviorBank = behaviorBank;
        this.profileProvider = profileProvider;
        this.injectedRandom = random;
    }

    /**
     * Smoothly interpolates head yaw and pitch from {@code current} toward {@code target},
     * using shortest-angle yaw wraparound, pitch clamping {@code [-90, 90]}, bounded per-tick steps,
     * and subtle Perlin/Gaussian-like micro-jitter that remains strictly within the step bounds.
     */
    public Location smoothLookAt(Location current,
                                 Location target,
                                 double maxYawStepDeg,
                                 double maxPitchStepDeg) {
        if (current == null) {
            return null;
        }
        Location next = current.clone();
        if (target == null) {
            next.setYaw(normalizeYaw(next.getYaw()));
            next.setPitch(clampPitch(next.getPitch()));
            return next;
        }

        double maxYaw = sanitizeStep(maxYawStepDeg, DEFAULT_MAX_YAW_STEP);
        double maxPitch = sanitizeStep(maxPitchStepDeg, DEFAULT_MAX_PITCH_STEP);

        double dx = target.getX() - current.getX();
        double dy = target.getY() - current.getY();
        double dz = target.getZ() - current.getZ();
        double horiz = Math.hypot(dx, dz);

        double curYaw = normalizeYaw(current.getYaw());
        double curPitch = clampPitch(current.getPitch());

        if (horiz < 1e-6 && Math.abs(dy) < 1e-6) {
            next.setYaw((float) curYaw);
            next.setPitch((float) curPitch);
            return next;
        }

        double targetYaw = (horiz < 1e-6) ? curYaw : normalizeYaw(Math.toDegrees(Math.atan2(-dx, dz)));
        double targetPitch = clampPitch(Math.toDegrees(Math.atan2(-dy, Math.max(1e-6, horiz))));

        double rawDeltaYaw = shortestAngleDelta(curYaw, targetYaw);
        double rawDeltaPitch = targetPitch - curPitch;

        double clampedYawStep = clamp(rawDeltaYaw, -maxYaw, maxYaw);
        double clampedPitchStep = clamp(rawDeltaPitch, -maxPitch, maxPitch);

        long stepTick = noiseStep.incrementAndGet();
        double jitterYaw = computeMicroJitter(stepTick, 0.25, Math.min(0.25, maxYaw * 0.15));
        double jitterPitch = computeMicroJitter(stepTick + 37L, 0.15, Math.min(0.15, maxPitch * 0.15));

        double finalYawStep = clamp(clampedYawStep + jitterYaw, -maxYaw, maxYaw);
        double finalPitchStep = clamp(clampedPitchStep + jitterPitch, -maxPitch, maxPitch);

        next.setYaw((float) normalizeYaw(curYaw + finalYawStep));
        next.setPitch((float) clampPitch(curPitch + finalPitchStep));
        return next;
    }

    /**
     * Convenience overload using {@link AiBehaviorConfig#getMaxYawStepDegrees()} and
     * {@link AiBehaviorConfig#getMaxPitchStepDegrees()}.
     */
    public Location smoothLookAt(Location current, Location target) {
        double maxYaw = (config != null) ? config.getMaxYawStepDegrees() : DEFAULT_MAX_YAW_STEP;
        double maxPitch = (config != null) ? config.getMaxPitchStepDegrees() : DEFAULT_MAX_PITCH_STEP;
        return smoothLookAt(current, target, maxYaw, maxPitch);
    }

    /**
     * Returns the next {@link MotionClip.TickFrame} for {@code botId} in the given context and state,
     * consuming the per-bot playback queue, sampling from {@link BehaviorBankView#sampleNearestWeighted},
     * or falling back to procedural motion shaped by {@link ServerBehaviorProfile}.
     */
    public MotionClip.TickFrame nextFrame(UUID botId, ContextVector context, StrategicState state) {
        StrategicState effectiveState = (state != null) ? state : StrategicState.IDLE;
        if (botId == null) {
            return generateColdStartFrame(new PlaybackCursor(), effectiveState);
        }

        PlaybackCursor cursor = playbackQueue.computeIfAbsent(botId, ignored -> new PlaybackCursor());
        synchronized (cursor) {
            if (cursor.lastState != effectiveState) {
                cursor.lastState = effectiveState;
                if (cursor.activeClip != null && !cursor.activeClip.getActionTag().equalsIgnoreCase(effectiveState.name())) {
                    cursor.activeClip = null;
                    cursor.frameIndex = 0;
                }
            }

            cursor.tickCounter++;
            cursor.ticksSinceLastJump++;

            if (cursor.activeClip == null || cursor.frameIndex >= cursor.activeClip.getFrames().size()) {
                cursor.activeClip = pollMatchingClip(cursor, effectiveState);
                cursor.frameIndex = 0;
            }

            if (cursor.activeClip == null && behaviorBank != null && behaviorBank.size() > 0 && context != null) {
                Optional<MotionClip> sampled = behaviorBank.sampleNearestWeighted(
                        context, DEFAULT_KNN_K, effectiveState.name(), random());
                if (sampled != null && sampled.isPresent() && !sampled.get().getFrames().isEmpty()) {
                    cursor.activeClip = sampled.get();
                    cursor.frameIndex = 0;
                }
            }

            if (cursor.activeClip != null && cursor.frameIndex < cursor.activeClip.getFrames().size()) {
                MotionClip.TickFrame frame = cursor.activeClip.getFrames().get(cursor.frameIndex++);
                if (cursor.frameIndex >= cursor.activeClip.getFrames().size()) {
                    cursor.activeClip = null;
                    cursor.frameIndex = 0;
                }
                return frame;
            }

            return generateColdStartFrame(cursor, effectiveState);
        }
    }

    /**
     * Enqueues a {@link MotionClip} onto a bot's playback queue.
     */
    public void enqueueClip(UUID botId, MotionClip clip) {
        if (botId == null || clip == null || clip.getFrames().isEmpty()) {
            return;
        }
        PlaybackCursor cursor = playbackQueue.computeIfAbsent(botId, ignored -> new PlaybackCursor());
        synchronized (cursor) {
            cursor.queuedClips.addLast(clip);
        }
    }

    public boolean hasActiveClip(UUID botId) {
        if (botId == null) {
            return false;
        }
        PlaybackCursor cursor = playbackQueue.get(botId);
        if (cursor == null) {
            return false;
        }
        synchronized (cursor) {
            return cursor.activeClip != null || !cursor.queuedClips.isEmpty();
        }
    }

    PlaybackCursor getCursor(UUID botId) {
        return botId != null ? playbackQueue.get(botId) : null;
    }

    public void removeBot(UUID botId) {
        if (botId != null) {
            playbackQueue.remove(botId);
        }
    }

    public void clear() {
        playbackQueue.clear();
    }

    private MotionClip pollMatchingClip(PlaybackCursor cursor, StrategicState state) {
        while (!cursor.queuedClips.isEmpty()) {
            MotionClip candidate = cursor.queuedClips.pollFirst();
            if (candidate != null && !candidate.getFrames().isEmpty()
                    && (candidate.getActionTag().equalsIgnoreCase(state.name())
                    || state == StrategicState.IDLE)) {
                return candidate;
            }
        }
        return null;
    }

    private MotionClip.TickFrame generateColdStartFrame(PlaybackCursor cursor, StrategicState state) {
        ServerBehaviorProfile profile = currentProfile();
        Random rng = random();

        double sprintJumpProb = profile.getSprintJumpProbability();
        double strafeIntensity = profile.getAvgCombatStrafeIntensity();
        double idleLookFreq = profile.getIdleLookFrequency();

        float walkSpeed = (float) ((config != null) ? config.getWalkSpeedBlocksPerTick() : DEFAULT_WALK_SPEED);
        float sprintSpeed = (float) ((config != null) ? config.getSprintSpeedBlocksPerTick() : DEFAULT_SPRINT_SPEED);

        float deltaYaw = 0.0f;
        float deltaPitch = 0.0f;
        float forwardDelta = 0.0f;
        float strafeDelta = 0.0f;
        boolean jumping = false;
        boolean sprinting = false;
        boolean sneaking = false;
        boolean swinging = false;

        switch (state) {
            case MOVE_TO, WANDER, FLEE, FOLLOW, GATHER -> {
                sprinting = state == StrategicState.FLEE
                        || state == StrategicState.MOVE_TO
                        || state == StrategicState.FOLLOW
                        || sprintJumpProb > 0.25;
                forwardDelta = sprinting ? sprintSpeed : walkSpeed;
                if (sprinting && cursor.ticksSinceLastJump >= JUMP_COOLDOWN_TICKS
                        && rng.nextDouble() < sprintJumpProb) {
                    jumping = true;
                    cursor.ticksSinceLastJump = 0;
                }
                if (rng.nextDouble() < idleLookFreq * 0.25) {
                    deltaYaw = (float) ((rng.nextDouble() - 0.5) * 4.0);
                    deltaPitch = (float) ((rng.nextDouble() - 0.5) * 2.0);
                }
            }
            case ATTACK -> {
                sprinting = true;
                forwardDelta = sprintSpeed * 0.85f;
                cursor.strafePhase += 0.45;
                if (strafeIntensity > 0.0) {
                    double sign = Math.sin(cursor.strafePhase) >= 0.0 ? 1.0 : -1.0;
                    strafeDelta = (float) (sign * walkSpeed * strafeIntensity);
                }
                if (cursor.ticksSinceLastJump >= JUMP_COOLDOWN_TICKS
                        && rng.nextDouble() < sprintJumpProb * 0.7) {
                    jumping = true;
                    cursor.ticksSinceLastJump = 0;
                }
                swinging = (cursor.tickCounter % 12) == 0;
            }
            case MINE, BUILD -> {
                sneaking = rng.nextDouble() < 0.15;
                swinging = (cursor.tickCounter % 4) == 0;
            }
            case EAT -> {
                forwardDelta = walkSpeed * 0.35f;
            }
            case IDLE, LOOK_AROUND, CHAT, SOCIALIZE -> {
                double lookTriggerProb = (state == StrategicState.LOOK_AROUND)
                        ? Math.max(0.2, idleLookFreq)
                        : idleLookFreq;
                if (rng.nextDouble() < lookTriggerProb) {
                    double u = rng.nextDouble() - 0.5;
                    double v = rng.nextDouble() - 0.5;
                    deltaYaw = (float) (u * 14.0);
                    deltaPitch = (float) (v * 8.0);
                }
            }
        }

        return new MotionClip.TickFrame(
                deltaYaw,
                deltaPitch,
                forwardDelta,
                strafeDelta,
                jumping,
                sprinting,
                sneaking,
                swinging
        );
    }

    private ServerBehaviorProfile currentProfile() {
        ServerBehaviorProfile profile = (profileProvider != null) ? profileProvider.getCurrentProfile() : null;
        return (profile != null) ? profile.validated() : ServerBehaviorProfile.coldStartDefault();
    }

    private Random random() {
        return (injectedRandom != null) ? injectedRandom : ThreadLocalRandom.current();
    }

    private double computeMicroJitter(long step, double amplitude, double maxAllowed) {
        if (maxAllowed <= 0.0 || amplitude <= 0.0) {
            return 0.0;
        }
        // Smooth multi-octave Perlin-like wave combined with a gentle Gaussian component
        double wave = 0.65 * Math.sin(step * 0.73) + 0.35 * Math.sin(step * 1.91 + 1.3);
        double gaussian = clamp(random().nextGaussian() * 0.35, -1.0, 1.0);
        double combined = (0.7 * wave + 0.3 * gaussian) * Math.min(amplitude, maxAllowed);
        return clamp(combined, -maxAllowed, maxAllowed);
    }

    /**
     * Wraps an angle in degrees into {@code [-180, 180)}.
     */
    public static float normalizeYaw(double yawDeg) {
        if (!Double.isFinite(yawDeg)) {
            return 0.0f;
        }
        double wrapped = ((yawDeg + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
        return (float) wrapped;
    }

    /**
     * Returns the signed shortest-angle delta from {@code fromDeg} to {@code toDeg} in {@code [-180, 180]}.
     */
    public static double shortestAngleDelta(double fromDeg, double toDeg) {
        if (!Double.isFinite(fromDeg) || !Double.isFinite(toDeg)) {
            return 0.0;
        }
        double diff = ((toDeg - fromDeg + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
        return diff;
    }

    public static float clampPitch(double pitchDeg) {
        if (!Double.isFinite(pitchDeg)) {
            return 0.0f;
        }
        return (float) clamp(pitchDeg, -90.0, 90.0);
    }

    private static double sanitizeStep(double value, double fallback) {
        if (!Double.isFinite(value)) {
            return fallback;
        }
        return Math.max(0.0, value);
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    /**
     * Per-bot mutable clip playback cursor stored in {@link ConcurrentHashMap}.
     */
    public static final class PlaybackCursor {
        final Deque<MotionClip> queuedClips = new ArrayDeque<>();
        MotionClip activeClip;
        int frameIndex = 0;
        StrategicState lastState = StrategicState.IDLE;
        int tickCounter = 0;
        int ticksSinceLastJump = JUMP_COOLDOWN_TICKS;
        double strafePhase = 0.0;

        public int getFrameIndex() {
            return frameIndex;
        }

        public StrategicState getLastState() {
            return lastState;
        }
    }
}
