package org.phantam.fozminespoofcore.ai.executor;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.DirtyBotNotifier;
import org.phantam.fozminespoofcore.ai.model.ProfileProvider;
import org.phantam.fozminespoofcore.ai.model.ReflexState;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BotReflexMonitorTest {

    private AiBehaviorConfig config;
    private BotActionExecutor.BotWorldAdapter adapter;
    private BotActionExecutor executor;
    private DirtyBotNotifier dirtyNotifier;
    private ServerBehaviorProfile activeProfile;
    private BotReflexMonitor monitor;
    private World world;
    private Player bot;
    private Location botLoc;

    @BeforeEach
    void setUp() {
        config = mock(AiBehaviorConfig.class);
        when(config.getMaxYawStepDegrees()).thenReturn(18.0);
        when(config.getMaxPitchStepDegrees()).thenReturn(12.0);
        when(config.getWalkSpeedBlocksPerTick()).thenReturn(0.215);
        when(config.getSprintSpeedBlocksPerTick()).thenReturn(0.28);
        when(config.isAvoidBotworldGravity()).thenReturn(true);
        when(config.getActiveWorlds()).thenReturn(List.of());

        adapter = mock(BotActionExecutor.BotWorldAdapter.class);
        world = mock(World.class);
        when(world.getName()).thenReturn("world");

        bot = mock(Player.class);
        UUID botId = UUID.randomUUID();
        when(bot.getUniqueId()).thenReturn(botId);
        when(bot.getName()).thenReturn("ReflexBot");

        botLoc = new Location(world, 0.0, 64.0, 0.0, 0.0f, 0.0f);
        when(adapter.isBotAliveAndOnline(bot)).thenReturn(true);
        when(adapter.getWorldName(bot)).thenReturn("world");
        when(adapter.getLocation(bot)).thenAnswer(inv -> botLoc.clone());
        when(adapter.getVelocity(bot)).thenReturn(new Vector());
        when(adapter.getHealthRatio(bot)).thenReturn(1.0);
        when(adapter.getFoodLevel(bot)).thenReturn(20);
        when(adapter.hasSolidGroundBelow(any(Location.class))).thenReturn(true);
        when(adapter.isSolidBlock(any(World.class), anyInt(), anyInt(), anyInt())).thenReturn(false);
        when(adapter.isSolidBlock(any(World.class), anyInt(), eq(63), anyInt())).thenReturn(true);
        when(adapter.isPassableBlock(any(World.class), anyInt(), anyInt(), anyInt())).thenReturn(true);
        when(adapter.isWater(any(World.class), anyInt(), anyInt(), anyInt())).thenReturn(false);
        when(adapter.isHazardBlock(any(World.class), anyInt(), anyInt(), anyInt())).thenReturn(false);
        when(adapter.getNearbyEntities(eq(bot), anyDouble(), anyDouble(), anyDouble())).thenReturn(List.of());

        doAnswer(inv -> {
            botLoc = ((Location) inv.getArgument(1)).clone();
            return null;
        }).when(adapter).teleportAndRotate(eq(bot), any(Location.class));

        activeProfile = new ServerBehaviorProfile(
                "SURVIVAL", 0.35, 0.30, 14, 0.4, 0.3, List.of(), "casual", 10);
        ProfileProvider profileProvider = () -> activeProfile;
        dirtyNotifier = mock(DirtyBotNotifier.class);

        BotMotionHumanizer humanizer = new BotMotionHumanizer(config, null, profileProvider, new Random(1L));
        executor = new BotActionExecutor(config, "botworld", humanizer, adapter, new Random(1L));
        monitor = new BotReflexMonitor(config, profileProvider, dirtyNotifier, executor, adapter,
                uuid -> uuid.equals(bot.getUniqueId()));
    }

    @Test
    @DisplayName("EntityDamageByEntityEvent triggers AMBUSHED / LOW_HEALTH_RETREAT, interrupts action, and notifies DirtyBotNotifier")
    void testDamageTriggersAmbushAndLowHealthRetreat() {
        // Bot is currently mining (non-defensive)
        executor.moveTo(bot, new Location(world, 20.0, 64.0, 20.0));
        assertEquals(StrategicState.MOVE_TO, executor.getCurrentStrategicState(bot.getUniqueId()));

        Player attacker = mock(Player.class);
        when(attacker.getUniqueId()).thenReturn(UUID.randomUUID());
        when(attacker.getLocation()).thenReturn(new Location(world, 2.0, 64.0, 2.0));
        when(attacker.isValid()).thenReturn(true);

        // 1. Healthy bot (18/20 after damage -> 0.90 > threshold 0.30) -> AMBUSHED
        when(adapter.getHealthRatio(bot)).thenReturn(0.95);
        EntityDamageByEntityEvent highHpDamage = new EntityDamageByEntityEvent(
                attacker, bot, EntityDamageEvent.DamageCause.ENTITY_ATTACK, 1.0);
        monitor.onEntityDamageByEntity(highHpDamage);

        assertEquals(ReflexState.AMBUSHED, executor.getCurrentReflexState(bot.getUniqueId()));
        assertEquals(StrategicState.FLEE, executor.getCurrentStrategicState(bot.getUniqueId()));
        verify(dirtyNotifier, times(1)).markDirty(eq(bot), contains("AMBUSHED"));

        // 2. Low-health bot (4/20 after damage -> 0.20 <= threshold 0.30) -> LOW_HEALTH_RETREAT
        when(adapter.getHealthRatio(bot)).thenReturn(0.25);
        EntityDamageByEntityEvent lowHpDamage = new EntityDamageByEntityEvent(
                attacker, bot, EntityDamageEvent.DamageCause.ENTITY_ATTACK, 2.0);
        monitor.onEntityDamageByEntity(lowHpDamage);

        assertEquals(ReflexState.LOW_HEALTH_RETREAT, executor.getCurrentReflexState(bot.getUniqueId()));
        assertEquals(StrategicState.FLEE, executor.getCurrentStrategicState(bot.getUniqueId()));
        verify(dirtyNotifier, times(1)).markDirty(eq(bot), contains("LOW_HEALTH_RETREAT"));
    }

    @Test
    @DisplayName("Nearby hostile Monster triggers AMBUSHED or LOW_HEALTH_RETREAT on per-tick scan")
    void testNearbyHostileScan() {
        Monster zombie = mock(Zombie.class);
        when(zombie.getUniqueId()).thenReturn(UUID.randomUUID());
        when(zombie.getLocation()).thenReturn(new Location(world, 0.0, 64.0, 3.0));
        when(zombie.isValid()).thenReturn(true);
        when(zombie.isDead()).thenReturn(false);
        when(adapter.getNearbyEntities(eq(bot), anyDouble(), anyDouble(), anyDouble())).thenReturn(List.of(zombie));

        when(adapter.getHealthRatio(bot)).thenReturn(0.8);
        ReflexState result = monitor.evaluateBot(bot);

        assertEquals(ReflexState.AMBUSHED, result);
        assertEquals(ReflexState.AMBUSHED, executor.getCurrentReflexState(bot.getUniqueId()));
        assertEquals(StrategicState.FLEE, executor.getCurrentStrategicState(bot.getUniqueId()));
        verify(dirtyNotifier).markDirty(eq(bot), contains("AMBUSHED"));
    }

    @Test
    @DisplayName("1-block solid obstacle ahead with 2-block passable headroom triggers STEP_JUMP")
    void testStepJumpDetection() {
        // Yaw=0 faces +Z -> ahead block is (0, 64, 1)
        when(adapter.isSolidBlock(world, 0, 64, 1)).thenReturn(true);
        when(adapter.isPassableBlock(world, 0, 65, 1)).thenReturn(true);
        when(adapter.isPassableBlock(world, 0, 66, 1)).thenReturn(true);
        when(adapter.isPassableBlock(world, 0, 66, 0)).thenReturn(true);

        ReflexState state = monitor.evaluateBot(bot);
        assertEquals(ReflexState.STEP_JUMP, state);
        assertEquals(ReflexState.STEP_JUMP, executor.getCurrentReflexState(bot.getUniqueId()));

        // If 2-block headroom is blocked, STEP_JUMP must NOT trigger
        when(adapter.isPassableBlock(world, 0, 65, 1)).thenReturn(false);
        assertEquals(ReflexState.NONE, monitor.evaluateBot(bot));
    }

    @Test
    @DisplayName("Water immersion triggers SWIMMING and upward buoyancy during tickBot")
    void testSwimmingBuoyancy() {
        when(adapter.isWater(world, 0, 64, 0)).thenReturn(true);

        ReflexState state = monitor.evaluateBot(bot);
        assertEquals(ReflexState.SWIMMING, state);

        executor.moveTo(bot, new Location(world, 0.0, 64.0, 5.0));
        executor.tickBot(bot);

        verify(adapter, atLeastOnce()).setVelocity(eq(bot), argThat(v -> v.getY() > 0.0));
        assertTrue(botLoc.getY() > 64.0, "Swimming buoyancy should lift bot upward");
    }

    @Test
    @DisplayName("Lava, fire, and steep drops trigger AVOID_HAZARD with 15-tick cooldown and airborne drop suppression")
    void testHazardAvoidance() {
        // 1. Lava/fire block ahead at (0, 64, 1)
        when(adapter.isHazardBlock(world, 0, 64, 1)).thenReturn(true);
        assertEquals(ReflexState.AVOID_HAZARD, monitor.evaluateBot(bot));

        // Cooldown prevents immediate AVOID_HAZARD spam on subsequent ticks
        assertEquals(ReflexState.NONE, monitor.evaluateBot(bot));

        // 2. Steep drop ahead (passable at y=64, and no solid/water floor within 3 blocks down at z=1)
        when(adapter.isHazardBlock(world, 0, 64, 1)).thenReturn(false);
        when(adapter.isSolidBlock(world, 0, 63, 1)).thenReturn(false);
        when(adapter.isSolidBlock(world, 0, 62, 1)).thenReturn(false);
        when(adapter.isSolidBlock(world, 0, 61, 1)).thenReturn(false);

        // Advance remaining 13 cooldown ticks -> still suppressed until cooldown reaches 0
        for (int i = 0; i < 13; i++) {
            assertEquals(ReflexState.NONE, monitor.evaluateBot(bot));
        }
        assertEquals(ReflexState.AVOID_HAZARD, monitor.evaluateBot(bot));

        // 3. While airborne (falling with velocity Y < -0.15), steep-drop check is suppressed so bot falls cleanly
        monitor.removeBot(bot.getUniqueId());
        when(adapter.getVelocity(bot)).thenReturn(new Vector(0.0, -0.35, 0.0));
        assertEquals(ReflexState.NONE, monitor.evaluateBot(bot));
    }

    @Test
    @DisplayName("Rolling displacement < 0.25 over 25 moving ticks triggers UNSTUCK recovery")
    void test25TickUnstuckRecovery() {
        // Make bot try to move
        executor.moveTo(bot, new Location(world, 0.0, 64.0, 10.0));

        // 24 ticks with < 0.25 displacement should NOT trigger UNSTUCK yet
        for (int i = 0; i < 24; i++) {
            botLoc = new Location(world, 0.01 * (i % 3), 64.0, 0.0);
            assertEquals(ReflexState.NONE, monitor.evaluateBot(bot));
        }

        // 25th tick still trapped within < 0.25 blocks -> triggers UNSTUCK
        botLoc = new Location(world, 0.02, 64.0, 0.0);
        assertEquals(ReflexState.UNSTUCK, monitor.evaluateBot(bot));
        assertEquals(ReflexState.UNSTUCK, executor.getCurrentReflexState(bot.getUniqueId()));

        // Executing tickBot performs sidestep + upward jump + heading reset
        executor.tickBot(bot);
        verify(adapter, atLeastOnce()).setVelocity(eq(bot), argThat(v -> v.getY() > 0.3));
        assertEquals(ReflexState.NONE, executor.getCurrentReflexState(bot.getUniqueId()));

        // Stationary IDLE bot must NEVER trigger UNSTUCK
        executor.cancelCurrentAction(bot);
        for (int i = 0; i < 30; i++) {
            assertEquals(ReflexState.NONE, monitor.evaluateBot(bot));
        }
    }

    @Test
    @DisplayName("BotReflexMonitor throttles repeated AMBUSHED/LOW_HEALTH_RETREAT logs and interrupts during cooldown")
    void testReflexMonitorCooldownThrottlesLogSpam() {
        List<String> logs = new ArrayList<>();
        Logger testLogger = Logger.getLogger("BotReflexMonitorTest-" + UUID.randomUUID());
        testLogger.setUseParentHandlers(false);
        testLogger.setLevel(Level.ALL);
        testLogger.addHandler(new Handler() {
            @Override public void publish(LogRecord record) { logs.add(record.getMessage()); }
            @Override public void flush() {}
            @Override public void close() {}
        });

        ProfileProvider profileProvider = () -> activeProfile;
        BotReflexMonitor loggedMonitor = new BotReflexMonitor(
                config, profileProvider, dirtyNotifier, executor, adapter,
                uuid -> uuid.equals(bot.getUniqueId()), testLogger);

        Monster zombie = mock(Zombie.class);
        when(zombie.getUniqueId()).thenReturn(UUID.randomUUID());
        when(zombie.getLocation()).thenReturn(new Location(world, 0.0, 64.0, 2.5));
        when(zombie.isValid()).thenReturn(true);
        when(zombie.isDead()).thenReturn(false);
        when(adapter.getNearbyEntities(eq(bot), anyDouble(), anyDouble(), anyDouble())).thenReturn(List.of(zombie));
        when(adapter.getHealthRatio(bot)).thenReturn(0.85);

        DebugLogger.setDebugEnabled(true);
        try {
            // Simulate 15 ticks of evaluateBot + repeated damage hits at same health
            for (int tick = 0; tick < 15; tick++) {
                loggedMonitor.evaluateBot(bot);
                loggedMonitor.triggerThreatReflex(bot, zombie, 0.85, "damaged_by_entity");
            }

            long reflexTraceCount = logs.stream().filter(m -> m.contains("[AI-REFLEX]")).count();
            assertEquals(1L, reflexTraceCount,
                    "Cooldown must throttle per-tick AMBUSHED/threat log spam to a single initial trace, logs=" + logs);
            verify(dirtyNotifier, times(1)).markDirty(eq(bot), anyString());
        } finally {
            DebugLogger.setDebugEnabled(false);
        }
    }

    @Test
    @DisplayName("Creative/Spectator/invulnerable attackers trigger FLEE disengage and NEVER counter-attack")
    void testCreativeAttackerNeverCounterAttacked() {
        when(config.isAllowCombatDamage()).thenReturn(true);
        when(config.getCombatWeight()).thenReturn(2.0);
        when(config.getFleeWeight()).thenReturn(1.0);
        when(adapter.getHealthRatio(bot)).thenReturn(0.95);

        Player creativeAttacker = mock(Player.class);
        when(creativeAttacker.getUniqueId()).thenReturn(UUID.randomUUID());
        when(creativeAttacker.getLocation()).thenReturn(new Location(world, 2.0, 64.0, 0.0));
        when(creativeAttacker.isValid()).thenReturn(true);
        when(creativeAttacker.isDead()).thenReturn(false);
        when(creativeAttacker.getGameMode()).thenReturn(GameMode.CREATIVE);

        EntityDamageByEntityEvent event = new EntityDamageByEntityEvent(
                creativeAttacker, bot, EntityDamageEvent.DamageCause.ENTITY_ATTACK, 1.0);
        monitor.onEntityDamageByEntity(event);

        assertEquals(ReflexState.AMBUSHED, executor.getCurrentReflexState(bot.getUniqueId()));
        assertEquals(StrategicState.FLEE, executor.getCurrentStrategicState(bot.getUniqueId()),
                "Bot must FLEE/disengage from Creative attacker instead of counter-attacking");

        // Dead bot ignores threat triggers
        when(adapter.isBotAliveAndOnline(bot)).thenReturn(false);
        assertEquals(ReflexState.NONE, monitor.triggerThreatReflex(bot, creativeAttacker, 0.90, "damaged_by_entity"));
    }
}
