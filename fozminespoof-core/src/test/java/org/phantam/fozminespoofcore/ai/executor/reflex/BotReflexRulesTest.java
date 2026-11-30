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
        verify(executor).interruptForReflex(eq(bot), eq(ReflexState.LOW_HEALTH_RETREAT), any());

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
}
