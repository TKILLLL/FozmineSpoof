package org.phantam.fozminespoofcore.ai.collector;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.MotionClip;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MotionFrameRecorderTest {

    private MotionFrameRecorder recorder;
    private BehaviorNoiseFilter noiseFilter;
    private World world;

    @BeforeEach
    void setUp() {
        recorder = new MotionFrameRecorder();
        noiseFilter = new BehaviorNoiseFilter();
        world = mock(World.class);
    }

    @Test
    @DisplayName("Records 15-tick clip window with yaw/pitch wrapping, jumps, swings, and action tags")
    void testMotionClipWindowWithJumpAndSwing() {
        UUID id = UUID.randomUUID();
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.isOnGround()).thenReturn(false, true);
        when(player.isSprinting()).thenReturn(true);
        when(player.isSneaking()).thenReturn(false);

        ContextVector ctx = new ContextVector(1.0, 1.0, 1.0, 0.0, 0.0, 0.0);
        long now = 10_000L;

        // Baseline sample
        MotionFrameRecorder.SampleResult init = recorder.samplePlayer(
                player, new Location(world, 0.0, 64.0, 0.0, 355.0f, 0.0f),
                1, 15, 3000L, now, noiseFilter, () -> ctx
        );
        assertNull(init.completedClip());
        assertEquals(1, recorder.getTrackedPlayerCount());

        // Trigger jump & swing events
        recorder.recordMove(player,
                new Location(world, 0.0, 64.0, 0.0, 355.0f, 0.0f),
                new Location(world, 0.0, 64.25, 0.25, 0.0f, 5.0f),
                now + 20L);
        recorder.recordLeftClick(player, now + 30L);

        MotionClip completed = null;
        for (int tick = 1; tick <= 15; tick++) {
            now += 50L;
            float yaw = (tick == 1) ? 5.0f : 5.0f + tick;
            Location loc = new Location(world, 0.0, 64.0, tick * 0.25, yaw, tick * 0.5f);
            MotionFrameRecorder.SampleResult res = recorder.samplePlayer(
                    player, loc, 1, 15, 3000L, now, noiseFilter, () -> ctx
            );
            if (tick < 15) {
                assertNull(res.completedClip());
            } else {
                completed = res.completedClip();
            }
        }

        assertNotNull(completed);
        assertEquals(15, completed.getFrames().size());
        assertEquals("WANDER", completed.getActionTag());
        MotionClip.TickFrame first = completed.getFrames().get(0);
        assertEquals(10.0f, first.deltaYaw(), 1e-4f); // 355 -> 5 wrapped = +10
        assertTrue(first.jumping());
        assertTrue(first.swinging());
        assertTrue(first.sprinting());
        assertFalse(MotionFrameRecorder.isIdleWindow(completed.getFrames()));
    }

    @Test
    @DisplayName("Filters NaN/Infinity coordinates, resets on teleport spike, and detects idle windows")
    void testNonFiniteFilteringTeleportResetAndIdleDetection() {
        UUID id = UUID.randomUUID();
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.isOnGround()).thenReturn(true);

        ContextVector ctx = new ContextVector(1.0, 1.0, 1.0, 0.0, 0.0, 0.0);

        // Non-finite location rejected cleanly
        MotionFrameRecorder.SampleResult badLoc = recorder.samplePlayer(
                player, new Location(world, Double.NaN, 64.0, 0.0),
                2, 10, 3000L, 1_000L, noiseFilter, () -> ctx
        );
        assertEquals(BehaviorNoiseFilter.SkipReason.INVALID_LOCATION, badLoc.skipReason());

        // Initialize baseline then teleport spike resets window
        recorder.samplePlayer(player, new Location(world, 0.0, 64.0, 0.0),
                2, 10, 3000L, 1_100L, noiseFilter, () -> ctx);
        MotionFrameRecorder.SampleResult teleported = recorder.samplePlayer(
                player, new Location(world, 100.0, 64.0, 0.0),
                2, 10, 3000L, 1_200L, noiseFilter, () -> ctx
        );
        assertEquals(BehaviorNoiseFilter.SkipReason.TELEPORT_SPIKE, teleported.skipReason());

        // Projecting NaN/Infinity produces zeroed safe TickFrame
        MotionClip.TickFrame safe = MotionFrameRecorder.projectTickFrame(
                Double.NaN, Double.POSITIVE_INFINITY, 0.0,
                Float.NaN, 10.0f, Float.NEGATIVE_INFINITY, 5.0f,
                2, false, false, false, false
        );
        assertEquals(0.0f, safe.forwardDelta());
        assertEquals(0.0f, safe.strafeDelta());
        assertEquals(0.0f, safe.deltaYaw());
        assertEquals(0.0f, safe.deltaPitch());

        // Idle window helper
        List<MotionClip.TickFrame> idleFrames = List.of(
                new MotionClip.TickFrame(0.1f, 0.0f, 0.0f, 0.0f, false, false, false, false),
                new MotionClip.TickFrame(0.0f, 0.1f, 0.005f, 0.0f, false, false, false, false)
        );
        assertTrue(MotionFrameRecorder.isIdleWindow(idleFrames));
    }
}
