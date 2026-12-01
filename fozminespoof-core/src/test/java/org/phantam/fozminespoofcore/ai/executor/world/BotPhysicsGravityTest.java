package org.phantam.fozminespoofcore.ai.executor.world;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.executor.BotMotionHumanizer;
import org.phantam.fozminespoofcore.ai.executor.action.BotExecutionContext;
import org.phantam.fozminespoofcore.ai.model.MotionClip;
import org.phantam.fozminespoofcore.ai.model.ReflexState;

import java.util.Random;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BotPhysicsGravityTest {

    private AiBehaviorConfig config;
    private BotWorldAdapter adapter;
    private BotPhysicsEngine physics;
    private World world;
    private Player bot;
    private Location botLoc;
    private Vector botVel;

    @BeforeEach
    void setUp() {
        config = mock(AiBehaviorConfig.class);
        when(config.isStayInsideLoadedChunks()).thenReturn(true);
        when(config.isAvoidBotworldGravity()).thenReturn(true);
        when(config.isGodMode()).thenReturn(false);
        when(config.isEnableFallDamage()).thenReturn(true);
        when(config.getWalkSpeedBlocksPerTick()).thenReturn(0.215);
        when(config.getSprintSpeedBlocksPerTick()).thenReturn(0.28);
        when(config.getMaxYawStepDegrees()).thenReturn(15.0);
        when(config.getMaxPitchStepDegrees()).thenReturn(10.0);

        world = mock(World.class);
        when(world.getName()).thenReturn("world");
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);

        bot = mock(Player.class);
        when(bot.getUniqueId()).thenReturn(UUID.randomUUID());
        when(bot.getName()).thenReturn("GravityBot");
        when(bot.getWorld()).thenReturn(world);

        adapter = mock(BotWorldAdapter.class);
        botVel = new Vector(0.0, 0.0, 0.0);
        when(adapter.getWorldName(bot)).thenReturn("world");
        when(adapter.isChunkLoaded(eq(world), anyInt(), anyInt())).thenReturn(true);
        when(adapter.getLocation(bot)).thenAnswer(inv -> botLoc.clone());
        when(adapter.getVelocity(bot)).thenAnswer(inv -> botVel.clone());
        when(adapter.isPassableBlock(eq(world), anyInt(), anyInt(), anyInt())).thenReturn(true);
        when(adapter.isHazardBlock(eq(world), anyInt(), anyInt(), anyInt())).thenReturn(false);
        when(adapter.isWater(eq(world), anyInt(), anyInt(), anyInt())).thenReturn(false);
        when(adapter.isSolidBlock(eq(world), anyInt(), anyInt(), anyInt())).thenReturn(false);
        when(adapter.isSolidBlock(eq(world), anyInt(), eq(63), anyInt())).thenReturn(true);
        when(adapter.hasSolidGroundBelow(any(Location.class))).thenReturn(true);

        doAnswer(inv -> {
            botLoc = ((Location) inv.getArgument(1)).clone();
            return null;
        }).when(adapter).teleportAndRotate(eq(bot), any(Location.class));

        doAnswer(inv -> {
            botVel = ((Vector) inv.getArgument(1)).clone();
            return null;
        }).when(adapter).setVelocity(eq(bot), any(Vector.class));

        BotMotionHumanizer humanizer = new BotMotionHumanizer(config, null, null, new Random(1L));
        physics = new BotPhysicsEngine(config, adapter, humanizer, "botworld", new Random(1L),
                Logger.getLogger("BotPhysicsGravityTest"));
    }

    @Test
    @DisplayName("Airborne bot falls smoothly with Minecraft gravity, snaps to block top, and applies fall damage > 3 blocks")
    void testBotFallsSmoothlyAndAppliesFallDamage() {
        botLoc = new Location(world, 0.5, 74.0, 0.5);
        BotExecutionContext.BotState state = new BotExecutionContext.BotState();

        int ticks = 0;
        while (ticks < 60) {
            botLoc = physics.tickVerticalPhysics(bot, botLoc, state);
            ticks++;
            if (state.onGround) {
                break;
            }
        }

        assertTrue(state.onGround, "Bot should reach ground within 60 ticks");
        assertTrue(ticks > 5, "Fall from 10 blocks should take multiple ticks, took " + ticks);
        assertEquals(64.0, botLoc.getY(), 1e-6, "Bot must snap cleanly to block top y=64.0");
        assertEquals(0.0, state.verticalVelocity, 1e-6);
        assertEquals(0.0, state.fallDistance, 1e-6);
        assertEquals(0.0, botVel.getY(), 1e-6);
        verify(adapter, times(1)).applyFallDamage(eq(bot), doubleThat(dmg -> Math.abs(dmg - 7.0) < 1e-3));
    }

    @Test
    @DisplayName("Falls of 3 blocks or less inflict zero fall damage")
    void testThreeBlockFallDealsZeroDamage() {
        botLoc = new Location(world, 0.5, 67.0, 0.5);
        BotExecutionContext.BotState state = new BotExecutionContext.BotState();

        for (int i = 0; i < 30; i++) {
            botLoc = physics.tickVerticalPhysics(bot, botLoc, state);
            if (state.onGround) {
                break;
            }
        }

        assertTrue(state.onGround);
        assertEquals(64.0, botLoc.getY(), 1e-6);
        verify(adapter, never()).applyFallDamage(any(), anyDouble());
    }

    @Test
    @DisplayName("Water, hay, slime, cobweb, god-mode, and disabled fall damage suppress fall damage")
    void testSoftLandingsAndConfigFlagsSuppressFallDamage() {
        // 1. Water landing
        botLoc = new Location(world, 0.5, 72.0, 0.5);
        when(adapter.isWater(world, 0, 64, 0)).thenReturn(true);
        BotExecutionContext.BotState waterState = new BotExecutionContext.BotState();
        for (int i = 0; i < 60; i++) {
            botLoc = physics.tickVerticalPhysics(bot, botLoc, waterState);
            if (waterState.onGround) break;
        }
        assertTrue(waterState.onGround);
        verify(adapter, never()).applyFallDamage(any(), anyDouble());
        when(adapter.isWater(world, 0, 64, 0)).thenReturn(false);

        // 2. Hay block, Slime block, Cobweb
        for (Material mat : new Material[]{Material.HAY_BLOCK, Material.SLIME_BLOCK}) {
            botLoc = new Location(world, 0.5, 72.0, 0.5);
            botVel = new Vector();
            when(adapter.getBlockType(world, 0, 63, 0)).thenReturn(mat);
            BotExecutionContext.BotState softState = new BotExecutionContext.BotState();
            for (int i = 0; i < 40; i++) {
                botLoc = physics.tickVerticalPhysics(bot, botLoc, softState);
                if (softState.onGround) break;
            }
            assertTrue(softState.onGround);
            verify(adapter, never()).applyFallDamage(any(), anyDouble());
        }
        when(adapter.getBlockType(world, 0, 63, 0)).thenReturn(Material.STONE);
        when(adapter.getBlockType(world, 0, 64, 0)).thenReturn(Material.COBWEB);
        botLoc = new Location(world, 0.5, 72.0, 0.5);
        botVel = new Vector();
        BotExecutionContext.BotState webState = new BotExecutionContext.BotState();
        for (int i = 0; i < 40; i++) {
            botLoc = physics.tickVerticalPhysics(bot, botLoc, webState);
            if (webState.onGround) break;
        }
        assertTrue(webState.onGround);
        verify(adapter, never()).applyFallDamage(any(), anyDouble());
        when(adapter.getBlockType(world, 0, 64, 0)).thenReturn(Material.AIR);

        // 3. God-mode suppresses fall damage
        when(config.isGodMode()).thenReturn(true);
        botLoc = new Location(world, 0.5, 74.0, 0.5);
        botVel = new Vector();
        BotExecutionContext.BotState godState = new BotExecutionContext.BotState();
        for (int i = 0; i < 40; i++) {
            botLoc = physics.tickVerticalPhysics(bot, botLoc, godState);
            if (godState.onGround) break;
        }
        assertTrue(godState.onGround);
        verify(adapter, never()).applyFallDamage(any(), anyDouble());

        // 4. enableFallDamage=false suppresses fall damage
        when(config.isGodMode()).thenReturn(false);
        when(config.isEnableFallDamage()).thenReturn(false);
        botLoc = new Location(world, 0.5, 74.0, 0.5);
        botVel = new Vector();
        BotExecutionContext.BotState noDmgState = new BotExecutionContext.BotState();
        for (int i = 0; i < 40; i++) {
            botLoc = physics.tickVerticalPhysics(bot, botLoc, noDmgState);
            if (noDmgState.onGround) break;
        }
        assertTrue(noDmgState.onGround);
        verify(adapter, never()).applyFallDamage(any(), anyDouble());
    }

    @Test
    @DisplayName("Upward knockback syncs velocity, clamps on ceiling hit, and drops cleanly back to ground")
    void testUpwardKnockbackAndCeilingHit() {
        botLoc = new Location(world, 0.5, 64.0, 0.5);
        botVel = new Vector(0.0, 0.55, 0.0);
        when(adapter.isSolidBlock(world, 0, 66, 0)).thenReturn(true);

        BotExecutionContext.BotState state = new BotExecutionContext.BotState();
        botLoc = physics.tickVerticalPhysics(bot, botLoc, state);

        assertFalse(state.onGround);
        assertEquals(0.0, state.verticalVelocity, 1e-6, "Ceiling hit must zero upward velocity");
        assertTrue(botLoc.getY() <= 64.2 + 1e-6, "Ceiling at y=66 must clamp head below 66.0");

        for (int i = 0; i < 15 && !state.onGround; i++) {
            botLoc = physics.tickVerticalPhysics(bot, botLoc, state);
        }
        assertTrue(state.onGround);
        assertEquals(64.0, botLoc.getY(), 1e-6);
    }

    @Test
    @DisplayName("stepHorizontallyToward steps off safe 1-3 block ledges without hovering and blocks >4-block cliffs")
    void testSafeLedgeStepOffAndDeepCliffBlock() {
        // 1. Safe 2-block ledge at z=1 (floor at y=61 instead of y=63)
        when(adapter.isSolidBlock(world, 0, 63, 1)).thenReturn(false);
        when(adapter.isSolidBlock(world, 0, 62, 1)).thenReturn(false);
        when(adapter.isSolidBlock(world, 0, 61, 1)).thenReturn(true);

        botLoc = new Location(world, 0.5, 64.0, 0.85, 0.0f, 0.0f);
        Location target = new Location(world, 0.5, 62.0, 2.0);
        MotionClip.TickFrame frame = new MotionClip.TickFrame(0f, 0f, 0.215f, 0f, false, false, false, false);

        boolean stepped = physics.stepHorizontallyToward(bot, botLoc, target, frame, ReflexState.NONE, false);
        assertTrue(stepped, "Bot must step off safe 2-block ledge instead of refusing or hovering");
        // Advance past the 0.3 hitbox heel overhang onto z > 1.3
        assertTrue(physics.stepHorizontallyToward(bot, botLoc, target, frame, ReflexState.NONE, false));
        assertTrue(physics.stepHorizontallyToward(bot, botLoc, target, frame, ReflexState.NONE, false));
        assertTrue(botLoc.getZ() > 1.3);

        // Gravity then drops bot cleanly onto y=62.0
        BotExecutionContext.BotState state = new BotExecutionContext.BotState();
        for (int i = 0; i < 20; i++) {
            botLoc = physics.tickVerticalPhysics(bot, botLoc, state);
            if (state.onGround && Math.abs(botLoc.getY() - 62.0) < 1e-6) {
                break;
            }
        }
        assertTrue(state.onGround);
        assertEquals(62.0, botLoc.getY(), 1e-6);

        // 2. Deep 6-block cliff at z=2 (solid only at y=57, no water) -> must block step without hovering
        clearInvocations(adapter);
        when(adapter.isSolidBlock(world, 0, 63, 2)).thenReturn(false);
        when(adapter.isSolidBlock(world, 0, 62, 2)).thenReturn(false);
        when(adapter.isSolidBlock(world, 0, 61, 2)).thenReturn(false);
        when(adapter.isSolidBlock(world, 0, 60, 2)).thenReturn(false);
        when(adapter.isSolidBlock(world, 0, 59, 2)).thenReturn(false);
        when(adapter.isSolidBlock(world, 0, 58, 2)).thenReturn(false);
        when(adapter.isSolidBlock(world, 0, 57, 2)).thenReturn(true);

        botLoc = new Location(world, 0.5, 64.0, 1.85, 0.0f, 0.0f);
        when(adapter.isSolidBlock(world, 0, 63, 1)).thenReturn(true);
        Location cliffTarget = new Location(world, 0.5, 64.0, 4.0);
        boolean cliffStep = physics.stepHorizontallyToward(bot, botLoc, cliffTarget, frame, ReflexState.NONE, false);
        assertFalse(cliffStep, "Must block >4-block cliff drop without water landing");
        verify(adapter, never()).setVelocity(eq(bot), any());

        // 3. Same 6-block cliff WITH water landing at y=58 -> allowed!
        when(adapter.isWater(world, 0, 58, 2)).thenReturn(true);
        assertTrue(physics.stepHorizontallyToward(bot, botLoc, cliffTarget, frame, ReflexState.NONE, false));
    }
}
