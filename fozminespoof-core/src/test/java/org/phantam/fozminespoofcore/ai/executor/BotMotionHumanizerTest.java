package org.phantam.fozminespoofcore.ai.executor;

import org.bukkit.Location;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.BehaviorBankView;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.MotionClip;
import org.phantam.fozminespoofcore.ai.model.ProfileProvider;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BotMotionHumanizerTest {

    @Test
    @DisplayName("smoothLookAt wraps shortest angle across +/-180 deg boundary in both directions")
    void testYawWraparoundShortestPath() {
        BotMotionHumanizer humanizer = new BotMotionHumanizer(null, null, null, new Random(42L));

        // Facing +175 deg, target at -175 deg (10 deg clockwise across +/-180)
        // Target yaw -175 deg -> vector (-sin(-175), cos(-175)) = (-sin(175), -cos(175)) ~ (-0.087, -0.996)
        double targetYawRadPos = Math.toRadians(-175.0);
        Location cur1 = new Location(null, 0.0, 64.0, 0.0, 175.0f, 0.0f);
        Location target1 = new Location(null, -Math.sin(targetYawRadPos) * 10.0, 64.0, Math.cos(targetYawRadPos) * 10.0);

        Location res1 = humanizer.smoothLookAt(cur1, target1, 18.0, 12.0);
        double delta1 = BotMotionHumanizer.shortestAngleDelta(175.0, res1.getYaw());
        assertTrue(delta1 > 0.0 && delta1 <= 18.0 + 1e-3,
                "Expected small positive shortest turn across +180 -> -180, got delta=" + delta1 + ", yaw=" + res1.getYaw());
        assertTrue(res1.getYaw() < 0.0f || res1.getYaw() >= 175.0f,
                "Yaw should wrap into negative side near -175, got " + res1.getYaw());

        // Facing -175 deg, target at +175 deg (-10 deg counter-clockwise across -180 -> +180)
        double targetYawRadNeg = Math.toRadians(175.0);
        Location cur2 = new Location(null, 0.0, 64.0, 0.0, -175.0f, 0.0f);
        Location target2 = new Location(null, -Math.sin(targetYawRadNeg) * 10.0, 64.0, Math.cos(targetYawRadNeg) * 10.0);

        Location res2 = humanizer.smoothLookAt(cur2, target2, 18.0, 12.0);
        double delta2 = BotMotionHumanizer.shortestAngleDelta(-175.0, res2.getYaw());
        assertTrue(delta2 < 0.0 && delta2 >= -18.0 - 1e-3,
                "Expected small negative shortest turn across -180 -> +180, got delta=" + delta2 + ", yaw=" + res2.getYaw());
    }

    @Test
    @DisplayName("smoothLookAt enforces max yaw/pitch step bounds and clamps pitch to [-90, 90]")
    void testMaxStepAndPitchClamping() {
        BotMotionHumanizer humanizer = new BotMotionHumanizer(null, null, null, new Random(7L));

        Location current = new Location(null, 0.0, 64.0, 0.0, 0.0f, 82.0f);
        // Target straight behind and straight down -> 180 deg yaw turn, pitch +90
        Location target = new Location(null, 0.0, 10.0, -10.0);

        Location stepped = humanizer.smoothLookAt(current, target, 15.0, 10.0);
        double yawStep = Math.abs(BotMotionHumanizer.shortestAngleDelta(current.getYaw(), stepped.getYaw()));
        double pitchStep = Math.abs(stepped.getPitch() - current.getPitch());

        assertTrue(yawStep <= 15.0 + 1e-3, "Yaw step exceeded limit: " + yawStep);
        assertTrue(pitchStep <= 10.0 + 1e-3, "Pitch step exceeded limit: " + pitchStep);
        assertTrue(stepped.getPitch() >= -90.0f && stepped.getPitch() <= 90.0f,
                "Pitch must remain clamped in [-90, 90], got " + stepped.getPitch());

        // Extreme starting pitch outside [-90, 90] is clamped safely
        Location extreme = new Location(null, 0.0, 64.0, 0.0, 10.0f, -120.0f);
        Location upTarget = new Location(null, 0.0, 120.0, 1.0);
        Location clamped = humanizer.smoothLookAt(extreme, upTarget, 5.0, 5.0);
        assertTrue(clamped.getPitch() >= -90.0f && clamped.getPitch() <= 90.0f);
    }

    @Test
    @DisplayName("nextFrame samples MotionClip from BehaviorBankView and plays frames sequentially per bot")
    void testMotionClipSamplingAndPlaybackCursor() {
        BehaviorBankView bank = mock(BehaviorBankView.class);
        ContextVector ctx = new ContextVector(1.0, 1.0, 0.5, 0.0, 0.0, 0.0);
        MotionClip.TickFrame f1 = new MotionClip.TickFrame(2.0f, -0.5f, 0.28f, 0.0f, false, true, false, false);
        MotionClip.TickFrame f2 = new MotionClip.TickFrame(-1.5f, 0.25f, 0.28f, 0.05f, true, true, false, false);
        MotionClip clip = new MotionClip(ctx, "MOVE_TO", 1000L, List.of(f1, f2));

        when(bank.size()).thenReturn(10);
        when(bank.sampleNearestWeighted(eq(ctx), anyInt(), eq("MOVE_TO"), any(Random.class)))
                .thenReturn(Optional.of(clip));

        BotMotionHumanizer humanizer = new BotMotionHumanizer(null, bank, null, new Random(123L));
        UUID botId = UUID.randomUUID();

        MotionClip.TickFrame played1 = humanizer.nextFrame(botId, ctx, StrategicState.MOVE_TO);
        assertEquals(f1, played1);
        assertTrue(humanizer.hasActiveClip(botId));

        MotionClip.TickFrame played2 = humanizer.nextFrame(botId, ctx, StrategicState.MOVE_TO);
        assertEquals(f2, played2);
        assertFalse(humanizer.hasActiveClip(botId));

        // Bank was only sampled once for the 2-frame clip
        verify(bank, times(1)).sampleNearestWeighted(eq(ctx), anyInt(), eq("MOVE_TO"), any(Random.class));

        humanizer.removeBot(botId);
        assertNull(humanizer.getCursor(botId));
    }

    @Test
    @DisplayName("Cold-start fallback shapes procedural motion using ServerBehaviorProfile parameters")
    void testColdStartProceduralFallback() {
        AiBehaviorConfig config = mock(AiBehaviorConfig.class);
        when(config.getWalkSpeedBlocksPerTick()).thenReturn(0.215);
        when(config.getSprintSpeedBlocksPerTick()).thenReturn(0.28);

        ServerBehaviorProfile highActivityProfile = new ServerBehaviorProfile(
                "SURVIVAL",
                1.0,  // sprint_jump_probability
                0.25,
                14,
                0.95, // avg_combat_strafe_intensity
                1.0,  // idle_look_frequency
                List.of(),
                "casual",
                0
        );
        ProfileProvider provider = () -> highActivityProfile;
        BehaviorBankView emptyBank = mock(BehaviorBankView.class);
        when(emptyBank.size()).thenReturn(0);

        BotMotionHumanizer humanizer = new BotMotionHumanizer(config, emptyBank, provider, new Random(99L));
        UUID botId = UUID.randomUUID();
        ContextVector ctx = new ContextVector(1.0, 1.0, 0.5, 0.5, 0.0, 0.66);

        // Sprint-jump on MOVE_TO when sprint_jump_probability = 1.0
        MotionClip.TickFrame moveFrame = humanizer.nextFrame(botId, ctx, StrategicState.MOVE_TO);
        assertTrue(moveFrame.sprinting());
        assertTrue(moveFrame.jumping(), "Expected sprint jump on cold start when sprint_jump_probability=1.0");
        assertTrue(moveFrame.forwardDelta() > 0.2f);

        // Combat strafe on ATTACK when avg_combat_strafe_intensity = 0.95
        MotionClip.TickFrame attackFrame = humanizer.nextFrame(botId, ctx, StrategicState.ATTACK);
        assertTrue(Math.abs(attackFrame.strafeDelta()) > 0.1f,
                "Expected non-zero combat strafe shaped by avg_combat_strafe_intensity");

        // Idle look on IDLE when idle_look_frequency = 1.0
        MotionClip.TickFrame idleFrame = humanizer.nextFrame(botId, ctx, StrategicState.IDLE);
        assertTrue(Math.abs(idleFrame.deltaYaw()) > 0.0f || Math.abs(idleFrame.deltaPitch()) > 0.0f,
                "Expected idle look delta when idle_look_frequency=1.0");

        // Zeroed profile suppresses sprint-jumps, strafe, and idle looks
        ServerBehaviorProfile zeroProfile = new ServerBehaviorProfile(
                "SURVIVAL", 0.0, 0.1, 14, 0.0, 0.0, List.of(), "quiet", 0);
        BotMotionHumanizer quietHumanizer = new BotMotionHumanizer(config, emptyBank, () -> zeroProfile, new Random(99L));
        UUID quietId = UUID.randomUUID();
        assertFalse(quietHumanizer.nextFrame(quietId, ctx, StrategicState.MOVE_TO).jumping());
        assertEquals(0.0f, quietHumanizer.nextFrame(quietId, ctx, StrategicState.ATTACK).strafeDelta());
        MotionClip.TickFrame quietIdle = quietHumanizer.nextFrame(quietId, ctx, StrategicState.IDLE);
        assertEquals(0.0f, quietIdle.deltaYaw());
        assertEquals(0.0f, quietIdle.deltaPitch());
    }
}
