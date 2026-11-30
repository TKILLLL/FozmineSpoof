package org.phantam.fozminespoofcore.ai.collector;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.MotionClip;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Tracks per-player movement deltas, wraps yaw/pitch, filters non-finite coordinates,
 * detects jumps/swings/idle windows, and emits fixed-length {@link MotionClip} windows.
 */
public class MotionFrameRecorder {

    static final double RETREAT_HEALTH_THRESHOLD = 0.35;
    static final long ACTION_SIGNAL_WINDOW_MS = 1500L;
    private static final float IDLE_MOVE_EPSILON = 0.01f;
    private static final float IDLE_ROTATION_EPSILON = 0.5f;

    public record SampleResult(MotionClip completedClip, BehaviorNoiseFilter.SkipReason skipReason) {
        public static SampleResult none() {
            return new SampleResult(null, BehaviorNoiseFilter.SkipReason.NONE);
        }

        public static SampleResult skipped(BehaviorNoiseFilter.SkipReason reason) {
            return new SampleResult(null, reason != null ? reason : BehaviorNoiseFilter.SkipReason.NONE);
        }

        public static SampleResult completed(MotionClip clip) {
            return new SampleResult(clip, BehaviorNoiseFilter.SkipReason.NONE);
        }
    }

    static final class PlayerMotionState {
        World world;
        double x;
        double y;
        double z;
        float yaw;
        float pitch;
        long lastActivityMs;
        long lastAttackMs;
        long lastDamagedMs;
        long lastMineMs;
        long lastGatherMs;
        long lastEatMs;
        boolean jumpedSinceLastSample;
        boolean swungSinceLastSample;
        ContextVector windowStartContext;
        final List<MotionClip.TickFrame> frames = new ArrayList<>(20);

        PlayerMotionState(Location loc, long nowMs) {
            resetPosition(loc, nowMs);
            this.lastActivityMs = nowMs;
        }

        void resetPosition(Location loc, long nowMs) {
            if (BehaviorNoiseFilter.isFiniteLocation(loc)) {
                this.world = loc.getWorld();
                this.x = loc.getX();
                this.y = loc.getY();
                this.z = loc.getZ();
                this.yaw = loc.getYaw();
                this.pitch = loc.getPitch();
            }
            this.frames.clear();
            this.windowStartContext = null;
            this.jumpedSinceLastSample = false;
            this.swungSinceLastSample = false;
            this.lastActivityMs = nowMs;
        }
    }

    private final Map<UUID, PlayerMotionState> states = new ConcurrentHashMap<>();

    public void recordMove(Player player, Location from, Location to, long nowMs) {
        if (player == null || player.getUniqueId() == null || !BehaviorNoiseFilter.isFiniteLocation(to)) {
            return;
        }
        PlayerMotionState state = getOrCreateState(player, to, nowMs);
        if (from != null && from.getWorld() != null && to.getWorld() != null && !from.getWorld().equals(to.getWorld())) {
            state.resetPosition(to, nowMs);
            return;
        }
        if (from == null || !BehaviorNoiseFilter.isFiniteLocation(from)) {
            return;
        }

        double dx = sanitizeDelta(to.getX() - from.getX());
        double dy = sanitizeDelta(to.getY() - from.getY());
        double dz = sanitizeDelta(to.getZ() - from.getZ());
        float dYaw = wrapDegrees(to.getYaw() - from.getYaw());

        if (dx != 0.0 || dz != 0.0 || dYaw != 0.0f) {
            state.lastActivityMs = nowMs;
        }
        if (dy > 0.08 && !player.isOnGround()) {
            state.jumpedSinceLastSample = true;
        }
    }

    public void recordLeftClick(Player player, long nowMs) {
        PlayerMotionState state = getOrCreateForEvent(player, nowMs);
        if (state != null) {
            state.lastActivityMs = nowMs;
            state.swungSinceLastSample = true;
        }
    }

    public void recordRightClick(Player player, long nowMs) {
        PlayerMotionState state = getOrCreateForEvent(player, nowMs);
        if (state != null) {
            state.lastActivityMs = nowMs;
            state.lastGatherMs = nowMs;
        }
    }

    public void recordAttack(Player attacker, long nowMs) {
        PlayerMotionState state = getOrCreateForEvent(attacker, nowMs);
        if (state != null) {
            state.lastActivityMs = nowMs;
            state.lastAttackMs = nowMs;
            state.swungSinceLastSample = true;
        }
    }

    public void recordDamaged(Player victim, long nowMs) {
        PlayerMotionState state = getOrCreateForEvent(victim, nowMs);
        if (state != null) {
            state.lastActivityMs = nowMs;
            state.lastDamagedMs = nowMs;
        }
    }

    public void recordEat(Player player, long nowMs) {
        PlayerMotionState state = getOrCreateForEvent(player, nowMs);
        if (state != null) {
            state.lastActivityMs = nowMs;
            state.lastEatMs = nowMs;
        }
    }

    public void recordMine(Player player, long nowMs) {
        PlayerMotionState state = getOrCreateForEvent(player, nowMs);
        if (state != null) {
            state.lastActivityMs = nowMs;
            state.lastMineMs = nowMs;
            state.swungSinceLastSample = true;
        }
    }

    public void recordCommandActivity(Player player, long nowMs) {
        PlayerMotionState state = getOrCreateForEvent(player, nowMs);
        if (state != null) {
            state.lastActivityMs = nowMs;
        }
    }

    public void removePlayer(UUID playerId) {
        if (playerId != null) {
            states.remove(playerId);
        }
    }

    public void clear() {
        states.clear();
    }

    public int getTrackedPlayerCount() {
        return states.size();
    }

    /**
     * Records a single sampling tick for {@code player}, returning a completed {@link MotionClip}
     * once the configured window fills or a {@link BehaviorNoiseFilter.SkipReason} if discarded.
     */
    public SampleResult samplePlayer(Player player,
                                     Location loc,
                                     int sampleIntervalTicks,
                                     int motionClipTicks,
                                     long afkThresholdMs,
                                     long nowMs,
                                     BehaviorNoiseFilter noiseFilter,
                                     Supplier<ContextVector> contextSampler) {
        Objects.requireNonNull(noiseFilter, "noiseFilter");
        Objects.requireNonNull(contextSampler, "contextSampler");

        if (player == null || player.getUniqueId() == null || !BehaviorNoiseFilter.isFiniteLocation(loc)) {
            return SampleResult.skipped(BehaviorNoiseFilter.SkipReason.INVALID_LOCATION);
        }

        UUID uuid = player.getUniqueId();
        PlayerMotionState state = states.get(uuid);
        if (state == null) {
            states.put(uuid, new PlayerMotionState(loc, nowMs));
            return SampleResult.none();
        }

        if (BehaviorNoiseFilter.isWorldMismatch(state.world, loc)) {
            state.resetPosition(loc, nowMs);
            return SampleResult.skipped(BehaviorNoiseFilter.SkipReason.WORLD_MISMATCH);
        }

        double deltaX = loc.getX() - state.x;
        double deltaY = loc.getY() - state.y;
        double deltaZ = loc.getZ() - state.z;
        if (noiseFilter.isTeleportSpike(deltaX, deltaY, deltaZ)) {
            state.resetPosition(loc, nowMs);
            return SampleResult.skipped(BehaviorNoiseFilter.SkipReason.TELEPORT_SPIKE);
        }

        float deltaYaw = wrapDegrees(loc.getYaw() - state.yaw);
        if (deltaX != 0.0 || deltaZ != 0.0 || deltaYaw != 0.0f) {
            state.lastActivityMs = nowMs;
        }

        long inactiveMs = Math.max(0L, nowMs - state.lastActivityMs);
        if (BehaviorNoiseFilter.isAfk(deltaX, deltaZ, deltaYaw, inactiveMs, afkThresholdMs)) {
            // Discard incomplete window while AFK so motionless ticks are not learned.
            state.frames.clear();
            state.jumpedSinceLastSample = false;
            state.swungSinceLastSample = false;
            state.windowStartContext = null;
            state.x = loc.getX();
            state.y = loc.getY();
            state.z = loc.getZ();
            state.yaw = loc.getYaw();
            state.pitch = loc.getPitch();
            return SampleResult.skipped(BehaviorNoiseFilter.SkipReason.AFK);
        }

        int safeSampleInterval = Math.max(1, sampleIntervalTicks);
        int targetFrames = Math.max(1, motionClipTicks / safeSampleInterval);
        boolean jumping = state.jumpedSinceLastSample || (!player.isOnGround() && deltaY > 0.05);

        MotionClip.TickFrame frame = projectTickFrame(
                deltaX,
                deltaZ,
                deltaY,
                state.yaw,
                loc.getYaw(),
                state.pitch,
                loc.getPitch(),
                safeSampleInterval,
                jumping,
                player.isSprinting(),
                player.isSneaking(),
                state.swungSinceLastSample
        );

        state.x = loc.getX();
        state.y = loc.getY();
        state.z = loc.getZ();
        state.yaw = loc.getYaw();
        state.pitch = loc.getPitch();
        state.jumpedSinceLastSample = false;
        state.swungSinceLastSample = false;

        if (state.frames.isEmpty()) {
            state.windowStartContext = contextSampler.get();
        }
        state.frames.add(frame);

        if (state.frames.size() >= targetFrames) {
            ContextVector ctx = (state.windowStartContext != null)
                    ? state.windowStartContext
                    : contextSampler.get();
            String actionTag = resolveActionTag(state, ctx, nowMs);
            MotionClip clip = new MotionClip(ctx, actionTag, nowMs, state.frames);
            state.frames.clear();
            state.windowStartContext = null;
            return SampleResult.completed(clip);
        }

        return SampleResult.none();
    }

    /**
     * Projects world displacement and look deltas into a player-centric {@link MotionClip.TickFrame},
     * wrapping yaw/pitch deltas and filtering non-finite inputs.
     */
    public static MotionClip.TickFrame projectTickFrame(double deltaX,
                                                        double deltaZ,
                                                        double deltaY,
                                                        float prevYaw,
                                                        float currYaw,
                                                        float prevPitch,
                                                        float currPitch,
                                                        int ticksElapsed,
                                                        boolean jumping,
                                                        boolean sprinting,
                                                        boolean sneaking,
                                                        boolean swinging) {
        int safeTicks = Math.max(1, ticksElapsed);
        double safeDx = sanitizeDelta(deltaX);
        double safeDz = sanitizeDelta(deltaZ);
        float safeCurrYaw = Float.isFinite(currYaw) ? currYaw : 0.0f;

        double yawRad = Math.toRadians(safeCurrYaw);
        double forwardX = -Math.sin(yawRad);
        double forwardZ = Math.cos(yawRad);
        double strafeX = Math.cos(yawRad);
        double strafeZ = Math.sin(yawRad);

        float forwardDelta = (float) ((safeDx * forwardX + safeDz * forwardZ) / safeTicks);
        float strafeDelta = (float) ((safeDx * strafeX + safeDz * strafeZ) / safeTicks);
        float dYaw = wrapDegrees(currYaw - prevYaw);
        float dPitch = wrapPitchDelta(currPitch, prevPitch);

        return new MotionClip.TickFrame(
                dYaw,
                dPitch,
                forwardDelta,
                strafeDelta,
                jumping,
                sprinting,
                sneaking,
                swinging
        );
    }

    /**
     * Returns {@code true} if all frames in the window show negligible horizontal motion, head rotation,
     * jumps, and arm swings.
     */
    public static boolean isIdleWindow(List<MotionClip.TickFrame> frames) {
        if (frames == null || frames.isEmpty()) {
            return true;
        }
        for (MotionClip.TickFrame frame : frames) {
            if (frame == null) {
                continue;
            }
            if (Math.abs(frame.forwardDelta()) > IDLE_MOVE_EPSILON
                    || Math.abs(frame.strafeDelta()) > IDLE_MOVE_EPSILON
                    || frame.sprinting()
                    || frame.jumping()
                    || frame.swinging()
                    || Math.abs(frame.deltaYaw()) > IDLE_ROTATION_EPSILON
                    || Math.abs(frame.deltaPitch()) > IDLE_ROTATION_EPSILON) {
                return false;
            }
        }
        return true;
    }

    public static float wrapDegrees(float degrees) {
        if (!Float.isFinite(degrees)) {
            return 0.0f;
        }
        float wrapped = degrees % 360.0f;
        if (wrapped >= 180.0f) {
            wrapped -= 360.0f;
        }
        if (wrapped < -180.0f) {
            wrapped += 360.0f;
        }
        return wrapped;
    }

    static float wrapPitchDelta(float currPitch, float prevPitch) {
        if (!Float.isFinite(currPitch) || !Float.isFinite(prevPitch)) {
            return 0.0f;
        }
        float delta = currPitch - prevPitch;
        if (!Float.isFinite(delta)) {
            return 0.0f;
        }
        if (delta > 180.0f || delta < -180.0f) {
            return wrapDegrees(delta);
        }
        return delta;
    }

    private static double sanitizeDelta(double value) {
        return Double.isFinite(value) ? value : 0.0;
    }

    private PlayerMotionState getOrCreateForEvent(Player player, long nowMs) {
        if (player == null || player.getUniqueId() == null) {
            return null;
        }
        return getOrCreateState(player, safeLocation(player), nowMs);
    }

    private PlayerMotionState getOrCreateState(Player player, Location loc, long nowMs) {
        return states.computeIfAbsent(player.getUniqueId(), id -> new PlayerMotionState(loc, nowMs));
    }

    private static Location safeLocation(Player player) {
        try {
            return player.getLocation();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String resolveActionTag(PlayerMotionState state, ContextVector ctx, long nowMs) {
        if ((nowMs - state.lastEatMs) <= ACTION_SIGNAL_WINDOW_MS) {
            return "EAT";
        }
        if ((nowMs - state.lastAttackMs) <= ACTION_SIGNAL_WINDOW_MS) {
            return "ATTACK";
        }
        if ((nowMs - state.lastDamagedMs) <= ACTION_SIGNAL_WINDOW_MS
                && ctx != null
                && ctx.getHealthRatio() <= RETREAT_HEALTH_THRESHOLD) {
            return "FLEE";
        }
        if ((nowMs - state.lastMineMs) <= ACTION_SIGNAL_WINDOW_MS) {
            return "MINE";
        }
        if ((nowMs - state.lastGatherMs) <= ACTION_SIGNAL_WINDOW_MS) {
            return "GATHER";
        }

        boolean movedHorizontally = false;
        boolean rotatedHead = false;
        for (MotionClip.TickFrame frame : state.frames) {
            if (Math.abs(frame.forwardDelta()) > IDLE_MOVE_EPSILON
                    || Math.abs(frame.strafeDelta()) > IDLE_MOVE_EPSILON
                    || frame.sprinting()) {
                movedHorizontally = true;
            }
            if (Math.abs(frame.deltaYaw()) > IDLE_ROTATION_EPSILON
                    || Math.abs(frame.deltaPitch()) > IDLE_ROTATION_EPSILON) {
                rotatedHead = true;
            }
        }
        if (movedHorizontally) {
            return "WANDER";
        }
        if (rotatedHead) {
            return "LOOK_AROUND";
        }
        return "IDLE";
    }
}
