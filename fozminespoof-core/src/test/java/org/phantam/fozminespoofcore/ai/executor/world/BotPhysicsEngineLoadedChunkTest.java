package org.phantam.fozminespoofcore.ai.executor.world;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.executor.BotMotionHumanizer;
import org.phantam.fozminespoofcore.ai.model.MotionClip;
import org.phantam.fozminespoofcore.ai.model.ReflexState;

import java.util.Random;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BotPhysicsEngineLoadedChunkTest {

    private AiBehaviorConfig config;
    private World world;
    private Player bot;

    @BeforeEach
    void setUp() {
        config = mock(AiBehaviorConfig.class);
        when(config.isStayInsideLoadedChunks()).thenReturn(true);
        when(config.isAvoidBotworldGravity()).thenReturn(true);
        when(config.getWalkSpeedBlocksPerTick()).thenReturn(0.215);
        when(config.getSprintSpeedBlocksPerTick()).thenReturn(0.28);
        when(config.getMaxYawStepDegrees()).thenReturn(15.0);
        when(config.getMaxPitchStepDegrees()).thenReturn(10.0);

        world = mock(World.class);
        when(world.getName()).thenReturn("world");
        when(world.getMinHeight()).thenReturn(0);
        when(world.getMaxHeight()).thenReturn(256);

        bot = mock(Player.class);
        when(bot.getWorld()).thenReturn(world);
        when(bot.getVelocity()).thenReturn(new Vector());
    }

    @Test
    @DisplayName("stepHorizontallyToward never inspects blocks or steps into an unloaded destination chunk")
    void testNeverStepsIntoUnloadedChunk() {
        BotWorldAdapter adapter = mock(BotWorldAdapter.class);
        when(adapter.getWorldName(bot)).thenReturn("world");
        // Chunk (0, 0) loaded, chunk (1, 0) unloaded
        when(adapter.isChunkLoaded(world, 0, 0)).thenReturn(true);
        when(adapter.isChunkLoaded(world, 1, 0)).thenReturn(false);

        BotMotionHumanizer humanizer = new BotMotionHumanizer(config, null, null, new Random(1L));
        BotPhysicsEngine physics = new BotPhysicsEngine(
                config, adapter, humanizer, "botworld", new Random(1L), Logger.getLogger("PhysicsTest"));

        // Bot is at x=15.9 (chunk 0,0 edge) trying to walk East into x=16.1 (chunk 1,0)
        Location current = new Location(world, 15.9, 64.0, 8.0, -90.0f, 0.0f);
        Location target = new Location(world, 25.0, 64.0, 8.0);
        MotionClip.TickFrame frame = new MotionClip.TickFrame(0f, 0f, 0.215f, 0f, false, false, false, false);

        boolean moved = physics.stepHorizontallyToward(bot, current, target, frame, ReflexState.NONE, false);

        assertFalse(moved, "Must refuse step into unloaded chunk (1,0)");
        verify(adapter).isChunkLoaded(world, 1, 0);
        verify(adapter, never()).hasSolidGroundBelow(any());
        verify(adapter, never()).isSolidBlock(any(), anyInt(), anyInt(), anyInt());
        verify(adapter, never()).isHazardBlock(any(), anyInt(), anyInt(), anyInt());
        verify(adapter, never()).teleportAndRotate(any(), any());
    }

    @Test
    @DisplayName("BukkitBotWorldAdapter checks world.isChunkLoaded before calling world.getBlockAt")
    void testBukkitAdapterNeverCallsGetBlockAtOnUnloadedChunk() {
        when(world.isChunkLoaded(2, 3)).thenReturn(false);
        when(world.isChunkLoaded(0, 0)).thenReturn(true);

        Block stoneBlock = mock(Block.class);
        when(stoneBlock.getType()).thenReturn(Material.STONE);
        when(stoneBlock.isPassable()).thenReturn(false);
        when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenReturn(stoneBlock);

        BukkitBotWorldAdapter bukkitAdapter = new BukkitBotWorldAdapter();

        assertFalse(bukkitAdapter.isSolidBlock(world, 35, 64, 50));
        assertFalse(bukkitAdapter.isPassableBlock(world, 35, 64, 50));
        assertFalse(bukkitAdapter.isWater(world, 35, 64, 50));
        assertFalse(bukkitAdapter.isHazardBlock(world, 35, 64, 50));
        assertFalse(bukkitAdapter.hasSolidGroundBelow(new Location(world, 35.5, 64.0, 50.5)));

        // world.getBlockAt MUST never be touched for unloaded chunk (2, 3)
        verify(world, never()).getBlockAt(anyInt(), anyInt(), anyInt());

        // Loaded chunk (0, 0) queries block normally
        assertTrue(bukkitAdapter.isSolidBlock(world, 5, 64, 5));
        verify(world, atLeastOnce()).getBlockAt(5, 64, 5);
    }

    @Test
    @DisplayName("Combat strafe, hazard avoid, unstuck, and wander respect loaded chunk boundaries")
    void testStrafeAvoidUnstuckAndWanderRespectLoadedChunks() {
        BotWorldAdapter adapter = mock(BotWorldAdapter.class);
        when(adapter.getWorldName(bot)).thenReturn("world");
        when(adapter.isChunkLoaded(world, 0, 0)).thenReturn(true);
        when(adapter.isChunkLoaded(world, 1, 0)).thenReturn(false);
        when(adapter.isChunkLoaded(world, -1, 0)).thenReturn(false);
        when(adapter.isChunkLoaded(world, 0, 1)).thenReturn(false);
        when(adapter.isChunkLoaded(world, 0, -1)).thenReturn(false);

        BotMotionHumanizer humanizer = new BotMotionHumanizer(config, null, null, new Random(42L));
        BotPhysicsEngine physics = new BotPhysicsEngine(
                config, adapter, humanizer, "botworld", new Random(42L), Logger.getLogger("PhysicsTest"));

        // Combat strafe toward unloaded chunk (1,0) does not teleport or check blocks
        Location edge = new Location(world, 15.95, 64.0, 8.0, 0.0f, 0.0f); // cos(0)=+1 -> strafe +X into x>16
        MotionClip.TickFrame strafeFrame = new MotionClip.TickFrame(0f, 0f, 0f, 0.25f, false, false, false, false);
        physics.applyCombatStrafe(bot, edge, strafeFrame);
        verify(adapter, never()).teleportAndRotate(any(), any());
        verify(adapter, never()).hasSolidGroundBelow(any());

        // pickWanderDestination starting near center of loaded chunk (0,0) prefers loaded chunk (0,0)
        Location center = new Location(world, 8.0, 64.0, 8.0);
        Location wanderDest = physics.pickWanderDestination(center);
        assertNotNull(wanderDest);
        assertEquals(0, wanderDest.getBlockX() >> 4);
        assertEquals(0, wanderDest.getBlockZ() >> 4);
    }

    @Test
    @DisplayName("4-corner hitbox and head-clearance guard blocks stepping, strafing, and unstuck into solid walls")
    void testHitboxAndHeadClearanceBlocksWalls() {
        BotWorldAdapter adapter = mock(BotWorldAdapter.class);
        when(adapter.getWorldName(bot)).thenReturn("world");
        when(adapter.isChunkLoaded(eq(world), anyInt(), anyInt())).thenReturn(true);
        when(adapter.hasSolidGroundBelow(any())).thenReturn(true);
        when(adapter.isPassableBlock(eq(world), anyInt(), anyInt(), anyInt())).thenReturn(true);
        when(adapter.isSolidBlock(eq(world), anyInt(), anyInt(), anyInt())).thenReturn(false);
        when(adapter.isHazardBlock(eq(world), anyInt(), anyInt(), anyInt())).thenReturn(false);

        // Wall at x=6 (y=64 and y=65)
        when(adapter.isSolidBlock(world, 6, 64, 5)).thenReturn(true);
        when(adapter.isSolidBlock(world, 6, 65, 5)).thenReturn(true);
        when(adapter.isPassableBlock(world, 6, 64, 5)).thenReturn(false);
        when(adapter.isPassableBlock(world, 6, 65, 5)).thenReturn(false);

        BotMotionHumanizer humanizer = new BotMotionHumanizer(config, null, null, new Random(1L));
        BotPhysicsEngine physics = new BotPhysicsEngine(
                config, adapter, humanizer, "botworld", new Random(1L), Logger.getLogger("PhysicsTest"));

        // Center at x=5.5 -> [5.2, 5.8] is clear; x=5.8 -> [5.5, 6.1] clips block x=6 -> blocked!
        assertTrue(physics.canStandAt(world, 5.5, 64.0, 5.5));
        assertFalse(physics.canStandAt(world, 5.8, 64.0, 5.5), "Hitbox corner x+0.3 must detect solid wall at x=6");

        // Stepping from x=5.65 toward x=8.0 puts nextX=5.865 (corner 6.165 in wall x=6) -> must block
        Location current = new Location(world, 5.65, 64.0, 5.5, -90.0f, 0.0f);
        Location target = new Location(world, 8.0, 64.0, 5.5);
        MotionClip.TickFrame frame = new MotionClip.TickFrame(0f, 0f, 0.215f, 0f, false, false, false, false);
        assertFalse(physics.stepHorizontallyToward(bot, current, target, frame, ReflexState.NONE, false));
        verify(adapter, never()).teleportAndRotate(any(), any());

        // Low 1-block tunnel ahead (x=6, y=64 passable, y=65 solid) -> head clearance blocks step
        when(adapter.isSolidBlock(world, 6, 64, 5)).thenReturn(false);
        when(adapter.isPassableBlock(world, 6, 64, 5)).thenReturn(true);
        assertFalse(physics.stepHorizontallyToward(bot, current, target, frame, ReflexState.NONE, false));
        verify(adapter, never()).teleportAndRotate(any(), any());

        // Combat strafe into wall at x=6 (yaw=0 -> right is +X) must not teleport
        Location strafeStart = new Location(world, 5.65, 64.0, 5.5, 0.0f, 0.0f);
        MotionClip.TickFrame strafeRight = new MotionClip.TickFrame(0f, 0f, 0f, 0.25f, false, false, false, false);
        physics.applyCombatStrafe(bot, strafeStart, strafeRight);
        verify(adapter, never()).teleportAndRotate(any(), any());

        // 1-block step-up succeeds only when both y+1 and y+2 headroom are passable
        when(adapter.isSolidBlock(world, 6, 64, 5)).thenReturn(true);
        when(adapter.isPassableBlock(world, 6, 64, 5)).thenReturn(false);
        when(adapter.isSolidBlock(world, 6, 65, 5)).thenReturn(false);
        when(adapter.isPassableBlock(world, 6, 65, 5)).thenReturn(true);
        when(adapter.isPassableBlock(world, 6, 66, 5)).thenReturn(false); // blocked at y+2
        assertFalse(physics.stepHorizontallyToward(bot, current, target, frame, ReflexState.NONE, false));

        when(adapter.isPassableBlock(world, 6, 66, 5)).thenReturn(true); // now y+1 and y+2 passable
        assertTrue(physics.stepHorizontallyToward(bot, current, target, frame, ReflexState.NONE, false));
        verify(adapter).teleportAndRotate(eq(bot), argThat(loc -> Math.abs(loc.getY() - 65.0) < 1e-6));
    }

    @Test
    @DisplayName("findSuffocationEscape extracts bot trapped in wall via y+1 or surrounding clear offset")
    void testFindSuffocationEscape() {
        BotWorldAdapter adapter = mock(BotWorldAdapter.class);
        when(adapter.getWorldName(bot)).thenReturn("world");
        when(adapter.isChunkLoaded(eq(world), anyInt(), anyInt())).thenReturn(true);
        when(adapter.hasSolidGroundBelow(any())).thenReturn(true);
        when(adapter.isPassableBlock(eq(world), anyInt(), anyInt(), anyInt())).thenReturn(false);
        when(adapter.isHazardBlock(eq(world), anyInt(), anyInt(), anyInt())).thenReturn(false);

        // Open escape column at (x=9, z=8), while bot is suffocating inside solid wall at (8.5, 64, 8.5)
        when(adapter.isPassableBlock(world, 9, 64, 8)).thenReturn(true);
        when(adapter.isPassableBlock(world, 9, 65, 8)).thenReturn(true);

        BotMotionHumanizer humanizer = new BotMotionHumanizer(config, null, null, new Random(1L));
        BotPhysicsEngine physics = new BotPhysicsEngine(
                config, adapter, humanizer, "botworld", new Random(1L), Logger.getLogger("PhysicsTest"));

        Location trapped = new Location(world, 8.5, 64.0, 8.5, 45.0f, 0.0f);
        Location escape = physics.findSuffocationEscape(world, trapped);
        assertNotNull(escape, "Must find adjacent clear escape out of wall");
        assertTrue(physics.canStandAt(world, escape.getX(), escape.getY(), escape.getZ()));

        // performUnstuckStep while trapped in wall must teleport to escape instead of into another wall
        physics.performUnstuckStep(bot, trapped);
        verify(adapter).teleportAndRotate(eq(bot), argThat(loc ->
                physics.canStandAt(world, loc.getX(), loc.getY(), loc.getZ())));
    }
}
