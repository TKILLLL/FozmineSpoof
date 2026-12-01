package org.phantam.fozminespoofcore.ai.executor;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionResponse;
import org.phantam.fozminespoofcore.ai.model.ReflexState;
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

class BotActionExecutorTest {

    private AiBehaviorConfig config;
    private BotActionExecutor.BotWorldAdapter adapter;
    private BotMotionHumanizer humanizer;
    private BotActionExecutor executor;
    private World normalWorld;
    private World botWorld;
    private Player bot;
    private Location botLoc;

    @BeforeEach
    void setUp() {
        config = mock(AiBehaviorConfig.class);
        when(config.getMaxYawStepDegrees()).thenReturn(18.0);
        when(config.getMaxPitchStepDegrees()).thenReturn(12.0);
        when(config.getWalkSpeedBlocksPerTick()).thenReturn(0.215);
        when(config.getSprintSpeedBlocksPerTick()).thenReturn(0.28);
        when(config.isAllowBlockBreak()).thenReturn(false);
        when(config.isAllowCombatDamage()).thenReturn(true);
        when(config.isAllowChat()).thenReturn(true);
        when(config.isAllowCommands()).thenReturn(false);
        when(config.getAllowedCommands()).thenReturn(List.of("/spawn", "/is", "/home"));
        when(config.isAvoidBotworldGravity()).thenReturn(true);
        when(config.getActiveWorlds()).thenReturn(List.of());

        adapter = mock(BotActionExecutor.BotWorldAdapter.class);
        normalWorld = mock(World.class);
        when(normalWorld.getName()).thenReturn("world");
        botWorld = mock(World.class);
        when(botWorld.getName()).thenReturn("botworld");

        bot = mock(Player.class);
        UUID botId = UUID.randomUUID();
        when(bot.getUniqueId()).thenReturn(botId);
        when(bot.getName()).thenReturn("TestBot");

        botLoc = new Location(normalWorld, 0.0, 64.0, 0.0, 0.0f, 0.0f);
        when(adapter.isBotAliveAndOnline(bot)).thenReturn(true);
        when(adapter.getWorldName(bot)).thenReturn("world");
        when(adapter.getLocation(bot)).thenAnswer(inv -> botLoc.clone());
        when(adapter.getVelocity(bot)).thenReturn(new Vector(0.0, 0.0, 0.0));
        when(adapter.getHealthRatio(bot)).thenReturn(1.0);
        when(adapter.getFoodLevel(bot)).thenReturn(20);
        when(adapter.hasSolidGroundBelow(any(Location.class))).thenReturn(true);
        when(adapter.isPassableBlock(any(World.class), anyInt(), anyInt(), anyInt())).thenReturn(true);

        doAnswer(inv -> {
            Location dest = inv.getArgument(1);
            botLoc = dest.clone();
            return null;
        }).when(adapter).teleportAndRotate(eq(bot), any(Location.class));

        doAnswer(inv -> {
            botLoc.setYaw(inv.getArgument(1));
            botLoc.setPitch(inv.getArgument(2));
            return null;
        }).when(adapter).setRotation(eq(bot), anyFloat(), anyFloat());

        humanizer = new BotMotionHumanizer(config, null, null, new Random(1L));
        executor = new BotActionExecutor(config, "botworld", humanizer, adapter, new Random(1L));
    }

    @Test
    @DisplayName("moveTo, flee, wander, lookAt, and cancelCurrentAction drive expected states and motion")
    void testMovementAndLookPrimitives() {
        Location target = new Location(normalWorld, 0.0, 64.0, 1.5);
        executor.moveTo(bot, target);
        assertEquals(StrategicState.MOVE_TO, executor.getCurrentStrategicState(bot.getUniqueId()));
        assertFalse(executor.isActionCompleted(bot.getUniqueId()));

        for (int i = 0; i < 10; i++) {
            executor.tickBot(bot);
        }
        assertTrue(botLoc.getZ() > 0.4, "Bot should advance toward moveTo target");
        assertTrue(executor.isActionCompleted(bot.getUniqueId()));
        assertEquals(StrategicState.IDLE, executor.getCurrentStrategicState(bot.getUniqueId()));

        // flee moves away from threat
        botLoc = new Location(normalWorld, 0.0, 64.0, 0.0);
        Location threat = new Location(normalWorld, 0.0, 64.0, 5.0);
        executor.flee(bot, threat);
        assertEquals(StrategicState.FLEE, executor.getCurrentStrategicState(bot.getUniqueId()));
        executor.tickBot(bot);
        assertTrue(botLoc.getZ() < 0.0, "Bot should flee in negative Z away from threat at +Z");

        // wander starts active WANDER and moves
        double prevX = botLoc.getX();
        double prevZ = botLoc.getZ();
        executor.wander(bot);
        assertEquals(StrategicState.WANDER, executor.getCurrentStrategicState(bot.getUniqueId()));
        executor.tickBot(bot);
        assertTrue(Math.hypot(botLoc.getX() - prevX, botLoc.getZ() - prevZ) > 0.05);

        // lookAt rotates toward target
        botLoc = new Location(normalWorld, 0.0, 64.0, 0.0, 0.0f, 0.0f);
        executor.lookAt(bot, new Location(normalWorld, -10.0, 64.0, 0.0));
        assertEquals(StrategicState.LOOK_AROUND, executor.getCurrentStrategicState(bot.getUniqueId()));
        executor.tickBot(bot);
        verify(adapter, atLeastOnce()).setRotation(eq(bot), anyFloat(), anyFloat());

        // cancelCurrentAction resets to IDLE and completed
        executor.cancelCurrentAction(bot);
        assertEquals(StrategicState.IDLE, executor.getCurrentStrategicState(bot.getUniqueId()));
        assertEquals(ReflexState.NONE, executor.getCurrentReflexState(bot.getUniqueId()));
        assertTrue(executor.isActionCompleted(bot.getUniqueId()));
    }

    @Test
    @DisplayName("eat executes 32-tick cadence before consuming held food")
    void testEat32TickCadence() {
        executor.eat(bot);
        assertEquals(StrategicState.EAT, executor.getCurrentStrategicState(bot.getUniqueId()));

        for (int i = 0; i < 31; i++) {
            executor.tickBot(bot);
            verify(adapter, never()).tryConsumeHeldFood(bot);
            assertFalse(executor.isActionCompleted(bot.getUniqueId()));
        }

        executor.tickBot(bot);
        verify(adapter, times(1)).tryConsumeHeldFood(bot);
        verify(adapter, atLeast(5)).playEatAnimationTick(bot);
        assertTrue(executor.isActionCompleted(bot.getUniqueId()));
        assertEquals(StrategicState.IDLE, executor.getCurrentStrategicState(bot.getUniqueId()));
    }

    @Test
    @DisplayName("mine respects allowBlockBreak=false and breaks when allowBlockBreak=true")
    void testMineRespectsAllowBlockBreak() {
        Block block = mock(Block.class);
        when(block.getLocation()).thenReturn(new Location(normalWorld, 1.0, 64.0, 1.0));

        // 1. allowBlockBreak = false -> hit effects only, never breaks block
        when(config.isAllowBlockBreak()).thenReturn(false);
        executor.mine(bot, block);
        for (int i = 0; i < BotActionExecutor.DEFAULT_MINE_TICKS; i++) {
            executor.tickBot(bot);
        }
        verify(adapter, never()).breakBlock(bot, block);
        verify(adapter, atLeast(BotActionExecutor.DEFAULT_MINE_TICKS)).playBlockHitEffect(bot, block);
        assertTrue(executor.isActionCompleted(bot.getUniqueId()));

        // 2. allowBlockBreak = true -> breaks block at completion
        when(config.isAllowBlockBreak()).thenReturn(true);
        executor.mine(bot, block);
        for (int i = 0; i < BotActionExecutor.DEFAULT_MINE_TICKS; i++) {
            executor.tickBot(bot);
        }
        verify(adapter, times(1)).breakBlock(bot, block);
        assertTrue(executor.isActionCompleted(bot.getUniqueId()));
    }

    @Test
    @DisplayName("attack swings and respects allowCombatDamage config")
    void testAttackRespectsCombatDamageFlag() {
        Entity target = mock(Entity.class);
        when(target.isValid()).thenReturn(true);
        when(target.isDead()).thenReturn(false);
        when(target.getLocation()).thenReturn(new Location(normalWorld, 0.0, 64.0, 2.0));

        when(config.isAllowCombatDamage()).thenReturn(true);
        executor.attack(bot, target);
        executor.tickBot(bot);
        verify(adapter, times(1)).attackEntity(bot, target, true);

        // Cooldown prevents spamming on immediate next tick
        executor.tickBot(bot);
        verify(adapter, times(1)).attackEntity(eq(bot), eq(target), anyBoolean());

        // When allowCombatDamage=false, swings without dealing damage
        when(config.isAllowCombatDamage()).thenReturn(false);
        executor.attack(bot, target);
        executor.tickBot(bot);
        verify(adapter, times(1)).attackEntity(bot, target, false);
    }

    @Test
    @DisplayName("Void-world gravity guard locks altitude in botworld and blocks stepping off into empty void")
    void testVoidWorldGravityGuard() {
        // 1. In botworld: never drops below spawn altitude even when moving
        botLoc = new Location(botWorld, 0.0, 64.0, 0.0);
        when(adapter.getWorldName(bot)).thenReturn("botworld");
        when(adapter.hasSolidGroundBelow(any(Location.class))).thenReturn(false);
        when(adapter.getVelocity(bot)).thenReturn(new Vector(0.0, -0.5, 0.0));

        executor.moveTo(bot, new Location(botWorld, 10.0, 50.0, 0.0));
        executor.tickBot(bot);

        assertEquals(64.0, botLoc.getY(), 1e-6, "Bot must never fall in void botworld");
        verify(adapter, atLeastOnce()).setVelocity(eq(bot), argThat(v -> v.getY() >= 0.0));

        // 2. In normal world over empty void: refuses to step onto column with no solid ground below
        botLoc = new Location(normalWorld, 0.0, 64.0, 0.0);
        when(adapter.getWorldName(bot)).thenReturn("world");
        when(adapter.hasSolidGroundBelow(argThat(loc -> loc.getX() > 0.05))).thenReturn(false);

        executor.moveTo(bot, new Location(normalWorld, 5.0, 64.0, 0.0));
        executor.tickBot(bot);

        assertEquals(0.0, botLoc.getX(), 1e-6, "Bot must not step onto empty void column when avoidBotworldGravity=true");
    }

    @Test
    @DisplayName("chat and command allowlist enforce allowChat, allowCommands, and allowedCommands")
    void testChatAndCommandAllowlistEnforcement() {
        // Normal sanitized chat works when allowChat=true
        executor.chat(bot, "hello \u0000  world!  ");
        executor.tickBot(bot);
        verify(adapter).sendChat(bot, "hello world!");
        verify(adapter, never()).performCommand(any(), any());

        // Commands blocked when allowCommands=false
        when(config.isAllowCommands()).thenReturn(false);
        executor.chat(bot, "/spawn");
        executor.tickBot(bot);
        verify(adapter, never()).performCommand(any(), any());
        verify(adapter, times(1)).sendChat(any(), any()); // unchanged

        // Commands enabled: allowlisted /spawn and /is work, non-allowlisted /op and /spawner are blocked
        when(config.isAllowCommands()).thenReturn(true);
        executor.chat(bot, "/spawn");
        executor.tickBot(bot);
        verify(adapter).performCommand(bot, "spawn");

        executor.chat(bot, "/is home");
        executor.tickBot(bot);
        verify(adapter).performCommand(bot, "is home");

        executor.chat(bot, "/op TestBot");
        executor.tickBot(bot);
        executor.chat(bot, "/spawner");
        executor.tickBot(bot);
        verify(adapter, never()).performCommand(eq(bot), contains("op"));
        verify(adapter, never()).performCommand(eq(bot), contains("spawner"));

        // allowChat=false suppresses public chat
        when(config.isAllowChat()).thenReturn(false);
        executor.chat(bot, "should be suppressed");
        executor.tickBot(bot);
        verify(adapter, times(1)).sendChat(any(), any());
    }

    @Test
    @DisplayName("DecisionApplier contract handles all StrategicState commands and removeBot cleanup")
    void testDecisionApplierContract() {
        String id = bot.getUniqueId().toString();
        BatchDecisionResponse.BotCommand moveCmd = new BatchDecisionResponse.BotCommand(
                id, StrategicState.MOVE_TO, 5.0, 64.0, 0.0, null, null, 2, 0.8, "explore");

        executor.applyStrategicDecision(bot, moveCmd);
        assertEquals(StrategicState.MOVE_TO, executor.getCurrentStrategicState(bot.getUniqueId()));
        assertFalse(executor.isActionCompleted(bot.getUniqueId()));

        executor.tickBot(bot);
        executor.tickBot(bot);
        // Duration of 2 ticks completes on 3rd tick
        executor.tickBot(bot);
        assertTrue(executor.isActionCompleted(bot.getUniqueId()));
        assertEquals(StrategicState.IDLE, executor.getCurrentStrategicState(bot.getUniqueId()));

        // removeBot resets query state cleanly
        executor.moveTo(bot, new Location(normalWorld, 10.0, 64.0, 10.0));
        assertFalse(executor.isActionCompleted(bot.getUniqueId()));
        executor.removeBot(bot.getUniqueId());
        assertTrue(executor.isActionCompleted(bot.getUniqueId()));
        assertEquals(StrategicState.IDLE, executor.getCurrentStrategicState(bot.getUniqueId()));
        assertEquals(ReflexState.NONE, executor.getCurrentReflexState(bot.getUniqueId()));
    }

    @Test
    @DisplayName("applyStrategicDecision logs real non-zero duration and expiry logs real maxDurationTicks")
    void testDurationAndExpiryTraceLogging() {
        List<String> logs = new ArrayList<>();
        Logger testLogger = Logger.getLogger("BotActionExecutorTest-" + UUID.randomUUID());
        testLogger.setUseParentHandlers(false);
        testLogger.setLevel(Level.ALL);
        testLogger.addHandler(new Handler() {
            @Override public void publish(LogRecord record) { logs.add(record.getMessage()); }
            @Override public void flush() {}
            @Override public void close() {}
        });

        BotActionExecutor loggedExecutor = new BotActionExecutor(
                config, "botworld", humanizer, adapter, new Random(1L), testLogger);

        DebugLogger.setDebugEnabled(true);
        try {
            String id = bot.getUniqueId().toString();
            loggedExecutor.applyStrategicDecision(bot, new BatchDecisionResponse.BotCommand(
                    id, StrategicState.MOVE_TO, 50.0, 64.0, 0.0, null, null, 3, 0.8, "walk"));

            assertTrue(logs.stream().anyMatch(m -> m.contains("IDLE -> MOVE_TO (duration=3)")),
                    "Transition log must report non-zero duration=3, logs=" + logs);
            assertFalse(logs.stream().anyMatch(m -> m.contains("(duration=0)")),
                    "Transition log must never report duration=0, logs=" + logs);

            loggedExecutor.tickBot(bot);
            loggedExecutor.tickBot(bot);
            loggedExecutor.tickBot(bot);
            loggedExecutor.tickBot(bot);

            assertTrue(logs.stream().anyMatch(m -> m.contains("expired after 3 ticks")),
                    "Expiry log must report real maxDurationTicks=3 (never 0), logs=" + logs);
            assertFalse(logs.stream().anyMatch(m -> m.contains("expired after 0 ticks")),
                    "Expiry log must never report 0 ticks, logs=" + logs);
        } finally {
            DebugLogger.setDebugEnabled(false);
        }
    }

    @Test
    @DisplayName("FleeAction holds FLEE for at least 20 ticks or while threat is close without IDLE <-> FLEE ping-pong")
    void testFleeActionSustainsEscapeWithoutPingPong() {
        botLoc = new Location(normalWorld, 0.0, 64.0, 0.0);
        // Even if threat starts far (>= 16 blocks), minimum 20-tick flee hold avoids 1-tick exit to IDLE
        Location farThreat = new Location(normalWorld, 0.0, 64.0, 20.0);
        executor.interruptForReflex(bot, ReflexState.AMBUSHED, farThreat);
        assertEquals(StrategicState.FLEE, executor.getCurrentStrategicState(bot.getUniqueId()));

        for (int tick = 0; tick < 19; tick++) {
            executor.tickBot(bot);
            assertEquals(StrategicState.FLEE, executor.getCurrentStrategicState(bot.getUniqueId()),
                    "Must sustain FLEE during 20-tick hold on tick " + tick);
        }

        // Tick 20 reaches minHoldActive=false with threat far away -> exits cleanly to IDLE
        executor.tickBot(bot);
        assertEquals(StrategicState.IDLE, executor.getCurrentStrategicState(bot.getUniqueId()));
    }

    @Test
    @DisplayName("tickBot rescues a bot suffocating inside a solid block")
    void testTickBotEscapesSuffocation() {
        botLoc = new Location(normalWorld, 4.5, 64.0, 4.5);
        when(adapter.isPassableBlock(eq(normalWorld), anyInt(), anyInt(), anyInt())).thenReturn(true);
        // Trap bot's head at (4, 65, 4) inside a solid block, while (4, 66, 4) and (5, 64..65, 4) are clear
        when(adapter.isPassableBlock(normalWorld, 4, 65, 4)).thenReturn(false);

        executor.wander(bot);
        executor.tickBot(bot);

        assertTrue(executor.getPhysicsEngine().canStandAt(
                        normalWorld, botLoc.getX(), botLoc.getY(), botLoc.getZ()),
                "Bot must be extracted out of suffocating block to a valid standing position");
    }
}
