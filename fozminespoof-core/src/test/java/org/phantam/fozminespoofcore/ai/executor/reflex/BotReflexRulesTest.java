package org.phantam.fozminespoofcore.ai.executor.reflex;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.phantam.fozminespoofcore.ai.executor.BotActionExecutor;
import org.phantam.fozminespoofcore.ai.executor.world.BotWorldAdapter;
import org.phantam.fozminespoofcore.ai.model.DirtyBotNotifier;
import org.phantam.fozminespoofcore.ai.model.ReflexState;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BotReflexRulesTest {

    private World world;
    private Player bot;
    private BotWorldAdapter worldAdapter;
    private BotActionExecutor executor;
    private DirtyBotNotifier dirtyNotifier;
    private Location botLoc;

    @BeforeEach
    void setUp() {
        world = mock(World.class);
        bot = mock(Player.class);
        when(bot.getUniqueId()).thenReturn(UUID.randomUUID());
        when(bot.getName()).thenReturn("RuleBot");

        botLoc = new Location(world, 0.0, 64.0, 0.0, 0.0f, 0.0f);
        worldAdapter = mock(BotWorldAdapter.class);
        when(worldAdapter.getLocation(bot)).thenReturn(botLoc);
        when(worldAdapter.isChunkLoaded(eq(world), anyInt(), anyInt())).thenReturn(true);
        when(worldAdapter.isSolidBlock(any(), anyInt(), anyInt(), anyInt())).thenReturn(false);
        when(worldAdapter.isSolidBlock(any(), anyInt(), eq(63), anyInt())).thenReturn(true);
        when(worldAdapter.isPassableBlock(any(), anyInt(), anyInt(), anyInt())).thenReturn(true);
        when(worldAdapter.isWater(any(), anyInt(), anyInt(), anyInt())).thenReturn(false);
        when(worldAdapter.isHazardBlock(any(), anyInt(), anyInt(), anyInt())).thenReturn(false);
        when(worldAdapter.getNearbyEntities(eq(bot), anyDouble(), anyDouble(), anyDouble())).thenReturn(List.of());

        executor = mock(BotActionExecutor.class);
        dirtyNotifier = mock(DirtyBotNotifier.class);
    }

    @Test
    @DisplayName("Rule priorities order LowHealthRetreat < Ambushed < Swimming < HazardAvoidance < StepJumpAndUnstuck")
    void testRulePriorities() {
        LowHealthRetreatReflexRule lowHp = new LowHealthRetreatReflexRule();
        AmbushedReflexRule ambush = new AmbushedReflexRule();
        SwimmingReflexRule swim = new SwimmingReflexRule();
        HazardAvoidanceReflexRule hazard = new HazardAvoidanceReflexRule();
        StepJumpAndUnstuckReflexRule stepJump = new StepJumpAndUnstuckReflexRule();

        assertTrue(lowHp.priority() < ambush.priority());
        assertTrue(ambush.priority() < swim.priority());
        assertTrue(swim.priority() < hazard.priority());
        assertTrue(hazard.priority() < stepJump.priority());
    }

    @Test
    @DisplayName("LowHealthRetreatReflexRule and AmbushedReflexRule trigger expected reflexes")
    void testThreatRules() {
        Monster zombie = mock(Zombie.class);
        when(zombie.getUniqueId()).thenReturn(UUID.randomUUID());
        when(zombie.isValid()).thenReturn(true);
        when(zombie.isDead()).thenReturn(false);
        when(zombie.getLocation()).thenReturn(new Location(world, 0.0, 64.0, 3.0));
        when(worldAdapter.getNearbyEntities(eq(bot), anyDouble(), anyDouble(), anyDouble())).thenReturn(List.of(zombie));

        ReflexContext.ReflexTracker tracker = new ReflexContext.ReflexTracker();

        // Low health takes precedence
        ReflexContext lowHpCtx = new ReflexContext(
                bot, botLoc, 0.20, 0.30, false, true, true,
                worldAdapter, executor, dirtyNotifier, uuid -> true, tracker);
        assertEquals(ReflexState.LOW_HEALTH_RETREAT, new LowHealthRetreatReflexRule().evaluate(lowHpCtx));
        verify(executor).interruptForReflex(eq(bot), eq(ReflexState.LOW_HEALTH_RETREAT), eq(zombie), any(), eq(false));

        // High health triggers AmbushedReflexRule instead
        ReflexContext healthyCtx = new ReflexContext(
                bot, botLoc, 0.90, 0.30, false, true, true,
                worldAdapter, executor, dirtyNotifier, uuid -> true, new ReflexContext.ReflexTracker());
        assertEquals(ReflexState.NONE, new LowHealthRetreatReflexRule().evaluate(healthyCtx));
        assertEquals(ReflexState.AMBUSHED, new AmbushedReflexRule().evaluate(healthyCtx));
    }

    @Test
    @DisplayName("Swimming, HazardAvoidance, and StepJump rules respect loaded-chunk guard")
    void testEnvironmentalRulesRespectLoadedChunks() {
        when(worldAdapter.isChunkLoaded(world, 0, 0)).thenReturn(false);
        when(worldAdapter.isWater(world, 0, 64, 0)).thenReturn(true);
        when(worldAdapter.isHazardBlock(world, 0, 64, 1)).thenReturn(true);
        when(worldAdapter.isSolidBlock(world, 0, 64, 1)).thenReturn(true);

        ReflexContext unloadedCtx = new ReflexContext(
                bot, botLoc, 1.0, 0.30, false, false, true,
                worldAdapter, executor, dirtyNotifier, uuid -> true, new ReflexContext.ReflexTracker());

        assertEquals(ReflexState.NONE, new SwimmingReflexRule().evaluate(unloadedCtx));
        assertEquals(ReflexState.NONE, new HazardAvoidanceReflexRule().evaluate(unloadedCtx));
        assertEquals(ReflexState.NONE, new StepJumpAndUnstuckReflexRule().evaluate(unloadedCtx));

        // Block queries must never run on unloaded chunks
        verify(worldAdapter, never()).isWater(any(), anyInt(), anyInt(), anyInt());
        verify(worldAdapter, never()).isHazardBlock(any(), anyInt(), anyInt(), anyInt());
        verify(worldAdapter, never()).isSolidBlock(any(), anyInt(), anyInt(), anyInt());
        verify(worldAdapter, never()).isPassableBlock(any(), anyInt(), anyInt(), anyInt());
    }

    @Test
    @DisplayName("Threat reflex cooldown suppresses repeated triggers while defensive unless health drops further")
    void testThreatReflexCooldownAndHealthDropOverride() {
        Monster zombie = mock(Zombie.class);
        when(zombie.getUniqueId()).thenReturn(UUID.randomUUID());
        when(zombie.isValid()).thenReturn(true);
        when(zombie.isDead()).thenReturn(false);
        when(zombie.getLocation()).thenReturn(new Location(world, 0.0, 64.0, 2.5));
        when(worldAdapter.getNearbyEntities(eq(bot), anyDouble(), anyDouble(), anyDouble())).thenReturn(List.of(zombie));

        ReflexContext.ReflexTracker tracker = new ReflexContext.ReflexTracker();
        AmbushedReflexRule ambushRule = new AmbushedReflexRule();
        long[] fakeClockMs = {1_000L};

        // First trigger when not yet defensive
        when(executor.isInDefensiveState(bot.getUniqueId())).thenReturn(false);
        ReflexContext ctx1 = new ReflexContext(
                bot, botLoc, 0.80, 0.30, false, true, true,
                worldAdapter, executor, dirtyNotifier, uuid -> true, tracker, () -> fakeClockMs[0]);
        assertEquals(ReflexState.AMBUSHED, ambushRule.evaluate(ctx1));
        assertFalse(ctx1.wasThreatTriggerSuppressed());
        verify(executor, times(1)).interruptForReflex(eq(bot), eq(ReflexState.AMBUSHED), eq(zombie), any(), eq(false));

        // Subsequent ticks while defensive and same health within cooldown -> suppressed
        when(executor.isInDefensiveState(bot.getUniqueId())).thenReturn(true);
        for (int t = 0; t < 5; t++) {
            tracker.tickCooldown();
            fakeClockMs[0] += 50L;
            ReflexContext ctxSuppressed = new ReflexContext(
                    bot, botLoc, 0.80, 0.30, false, true, true,
                    worldAdapter, executor, dirtyNotifier, uuid -> true, tracker, () -> fakeClockMs[0]);
            assertEquals(ReflexState.AMBUSHED, ambushRule.evaluate(ctxSuppressed));
            assertTrue(ctxSuppressed.wasThreatTriggerSuppressed());
        }
        verify(executor, times(1)).interruptForReflex(any(), any(), any(), any(), anyBoolean());

        // Further health drop overrides cooldown immediately
        ReflexContext ctxHealthDrop = new ReflexContext(
                bot, botLoc, 0.50, 0.30, false, true, true,
                worldAdapter, executor, dirtyNotifier, uuid -> true, tracker, () -> fakeClockMs[0]);
        assertEquals(ReflexState.AMBUSHED, ambushRule.evaluate(ctxHealthDrop));
        assertFalse(ctxHealthDrop.wasThreatTriggerSuppressed());
        verify(executor, times(2)).interruptForReflex(eq(bot), eq(ReflexState.AMBUSHED), eq(zombie), any(), eq(false));
    }

    @Test
    @DisplayName("HazardAvoidanceReflexRule skips steep-drop check while airborne and enforces 15-tick cooldown")
    void testHazardAirborneSuppressionAndCooldown() {
        // Steep drop ahead at (0, 63..61, 1)
        when(worldAdapter.isSolidBlock(world, 0, 63, 1)).thenReturn(false);
        when(worldAdapter.isSolidBlock(world, 0, 62, 1)).thenReturn(false);
        when(worldAdapter.isSolidBlock(world, 0, 61, 1)).thenReturn(false);

        HazardAvoidanceReflexRule hazardRule = new HazardAvoidanceReflexRule();
        ReflexContext.ReflexTracker tracker = new ReflexContext.ReflexTracker();

        // While airborne=true, steep drop is ignored so falling bot does not spin mid-air
        ReflexContext airborneCtx = new ReflexContext(
                bot, botLoc, 1.0, 0.30, false, true, true, true,
                worldAdapter, executor, dirtyNotifier, uuid -> true, tracker, System::currentTimeMillis, null);
        assertEquals(ReflexState.NONE, hazardRule.evaluate(airborneCtx));
        assertEquals(0, tracker.hazardCooldownTicks);

        // When grounded (airborne=false), steep drop triggers AVOID_HAZARD and sets 15-tick cooldown
        ReflexContext groundCtx = new ReflexContext(
                bot, botLoc, 1.0, 0.30, false, true, true, false,
                worldAdapter, executor, dirtyNotifier, uuid -> true, tracker, System::currentTimeMillis, null);
        assertEquals(ReflexState.AVOID_HAZARD, hazardRule.evaluate(groundCtx));
        assertEquals(ReflexContext.HAZARD_COOLDOWN_TICKS, tracker.hazardCooldownTicks);

        // Next 14 ticks are suppressed by cooldown, then 15th tick fires again
        for (int i = 0; i < ReflexContext.HAZARD_COOLDOWN_TICKS - 1; i++) {
            tracker.tickCooldown();
            assertEquals(ReflexState.NONE, hazardRule.evaluate(groundCtx));
        }
        tracker.tickCooldown();
        assertEquals(0, tracker.hazardCooldownTicks);
        assertEquals(ReflexState.AVOID_HAZARD, hazardRule.evaluate(groundCtx));
    }
}
