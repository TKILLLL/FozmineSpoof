package org.phantam.fozminespoofcore.ai.executor;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionResponse;
import org.phantam.fozminespoofcore.ai.model.ReflexState;
import org.phantam.fozminespoofcore.ai.model.StrategicState;
import org.phantam.fozminespoofcore.ai.plan.BotGoalPlan;
import org.phantam.fozminespoofcore.ai.plan.BotPlanController;
import org.phantam.fozminespoofcore.ai.plan.GoalType;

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
        when(adapter.isSolidBlock(any(World.class), anyInt(), eq(63), anyInt())).thenReturn(true);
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

    @Test
    @DisplayName("Sequence chaining executes multi-step commands in order and periodically collects drops")
    void testSequenceChainingAndPeriodicDropCollection() {
        BotPlanController controller = new BotPlanController(config);
        executor.setPlanController(controller);

        String id = bot.getUniqueId().toString();
        BatchDecisionResponse.BotCommand seqCmd = new BatchDecisionResponse.BotCommand(
                id,
                StrategicState.LOOK_AROUND,
                null, null, null, null, null, 2, 0.8, "multi-step",
                List.of(
                        new BatchDecisionResponse.PlannedStep(
                                StrategicState.LOOK_AROUND, 5.0, 64.0, 5.0, null, null, 2, "look"),
                        new BatchDecisionResponse.PlannedStep(
                                StrategicState.GATHER, 20.0, 64.0, 0.0, null, null, 11, "gather"),
                        new BatchDecisionResponse.PlannedStep(
                                StrategicState.CHAT, null, null, null, null, "sequence complete", 2, "announce")
                ),
                null, null
        );

        executor.applyStrategicDecision(bot, seqCmd);
        assertEquals(StrategicState.LOOK_AROUND, executor.getCurrentStrategicState(bot.getUniqueId()));
        assertEquals(2, controller.getQueuedStepCount(bot.getUniqueId()));

        // Step 0 expires after 2 ticks -> chains automatically into Step 1 (GATHER)
        executor.tickBot(bot);
        executor.tickBot(bot);
        executor.tickBot(bot);
        assertEquals(StrategicState.GATHER, executor.getCurrentStrategicState(bot.getUniqueId()));
        assertEquals(1, controller.getQueuedStepCount(bot.getUniqueId()));

        // Run GATHER for 10+ ticks -> periodic drop collection fires at tick 10, then Step 2 (CHAT) starts
        for (int i = 0; i < 12; i++) {
            executor.tickBot(bot);
        }
        verify(adapter, atLeastOnce()).collectNearbyDrops(bot, 3.5);
        assertEquals(StrategicState.CHAT, executor.getCurrentStrategicState(bot.getUniqueId()));

        // CHAT finishes and leaves bot IDLE with empty queue
        executor.tickBot(bot);
        assertEquals(StrategicState.IDLE, executor.getCurrentStrategicState(bot.getUniqueId()));
        verify(adapter).sendChat(bot, "sequence complete");
    }

    @Test
    @DisplayName("External attack triggers smart Fight vs Flee, suspends BUILD goal, and auto-resumes when safe")
    void testCombatInterruptSuspendAndAutoResumeBuild() {
        when(config.isAllowBuilding()).thenReturn(true);
        when(config.isAllowBlockPlace()).thenReturn(true);
        when(config.isAllowSurvivalCrafting()).thenReturn(true);
        when(config.getBuildPlaceIntervalTicks()).thenReturn(1);
        when(config.getCombatWeight()).thenReturn(1.5);
        when(config.getFleeWeight()).thenReturn(1.0);
        when(normalWorld.getMinHeight()).thenReturn(-64);
        when(normalWorld.getMaxHeight()).thenReturn(320);

        // Give bot planks in inventory and mock world blocks for placement
        ItemStack[] slots = new ItemStack[36];
        slots[0] = new ItemStack(Material.OAK_PLANKS, 64);
        PlayerInventory inv = mock(PlayerInventory.class);
        when(inv.getSize()).thenReturn(36);
        when(inv.getItem(anyInt())).thenAnswer(i -> {
            int s = i.getArgument(0);
            return (s >= 0 && s < slots.length) ? slots[s] : null;
        });
        doAnswer(i -> {
            int s = i.getArgument(0);
            if (s >= 0 && s < slots.length) slots[s] = i.getArgument(1);
            return null;
        }).when(inv).setItem(anyInt(), any());
        when(inv.getStorageContents()).thenReturn(slots);
        when(bot.getInventory()).thenReturn(inv);
        when(adapter.getBlockType(eq(normalWorld), anyInt(), anyInt(), anyInt())).thenReturn(Material.AIR);
        when(adapter.placeBlock(eq(bot), anyInt(), anyInt(), anyInt(), any(Material.class))).thenReturn(true);

        BotPlanController controller = new BotPlanController(config);
        executor.setPlanController(controller);

        BotReflexMonitor monitor = new BotReflexMonitor(
                config,
                () -> new org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile(
                        "SURVIVAL", 0.35, 0.30, 14, 0.4, 0.3, List.of(), "casual", 10),
                null,
                executor,
                adapter,
                uuid -> uuid.equals(bot.getUniqueId())
        );

        // Start BUILD_SHELTER goal via decision
        String id = bot.getUniqueId().toString();
        executor.applyStrategicDecision(bot, new BatchDecisionResponse.BotCommand(
                id, StrategicState.BUILD, 0.0, 64.0, 0.0, null, null, 0, 0.9, "shelter",
                List.of(), "BUILD_SHELTER", "tiny_shelter"));

        // Run 5 ticks: PLANNING -> SURVEYING -> BUILDING (places initial blocks)
        for (int i = 0; i < 5; i++) {
            executor.tickBot(bot);
        }
        BotGoalPlan plan = controller.getActiveGoal(bot.getUniqueId());
        assertNotNull(plan);
        assertEquals(BotGoalPlan.Phase.BUILDING, plan.getPhase());
        int placedBeforeCombat = plan.totalBlockCount() - plan.remainingBlockCount();
        assertTrue(placedBeforeCombat > 0, "Bot should have placed initial blocks before interrupt");

        // Healthy bot attacked within 8 blocks -> counter-ATTACK & suspend BUILD_SHELTER!
        Player attacker = mock(Player.class);
        when(attacker.getUniqueId()).thenReturn(UUID.randomUUID());
        when(attacker.getLocation()).thenReturn(new Location(normalWorld, 2.0, 64.0, 0.0));
        when(attacker.isValid()).thenReturn(true);
        when(attacker.isDead()).thenReturn(false);

        when(adapter.getHealthRatio(bot)).thenReturn(0.95);
        monitor.triggerThreatReflex(bot, attacker, 0.90, "damaged_by_entity");

        assertEquals(StrategicState.ATTACK, executor.getCurrentStrategicState(bot.getUniqueId()),
                "Healthy bot within 8 blocks with combatWeight>=fleeWeight must counter-ATTACK");
        assertTrue(plan.isSuspended(), "Active build plan must be suspended during combat");
        assertNull(controller.getActiveGoal(bot.getUniqueId()));
        assertSame(plan, controller.getSuspendedGoal(bot.getUniqueId()));

        // Tick combat once, then attacker dies -> ATTACK ends; once 40-tick cooldown elapses safely, BUILD_SHELTER resumes!
        executor.tickBot(bot);
        verify(adapter, atLeastOnce()).attackEntity(bot, attacker, true);

        when(attacker.isValid()).thenReturn(false);
        when(attacker.isDead()).thenReturn(true);
        for (int i = 0; i < BotPlanController.MIN_SUSPEND_COOLDOWN_TICKS && plan.isSuspended(); i++) {
            executor.tickBot(bot);
        }

        assertFalse(plan.isSuspended(), "Suspended build plan must auto-resume once combat ends and safety cooldown elapses");
        assertSame(plan, controller.getActiveGoal(bot.getUniqueId()));
        assertEquals(StrategicState.BUILD, executor.getCurrentStrategicState(bot.getUniqueId()));
        assertEquals(placedBeforeCombat, plan.totalBlockCount() - plan.remainingBlockCount(),
                "Exact build progress must be preserved across combat suspend/resume");

        // Low health attack -> switches to FLEE instead of counter-attack
        when(adapter.getHealthRatio(bot)).thenReturn(0.25);
        Player attacker2 = mock(Player.class);
        when(attacker2.getUniqueId()).thenReturn(UUID.randomUUID());
        when(attacker2.getLocation()).thenReturn(new Location(normalWorld, 3.0, 64.0, 0.0));
        when(attacker2.isValid()).thenReturn(true);
        when(attacker2.isDead()).thenReturn(false);
        monitor.triggerThreatReflex(bot, attacker2, 0.25, "damaged_by_entity");
        assertEquals(StrategicState.FLEE, executor.getCurrentStrategicState(bot.getUniqueId()),
                "Low-health bot must FLEE rather than counter-attack");
    }

    @Test
    @DisplayName("Dead or offline bot rejects applyStrategicDecision and interruptForReflex")
    void testDeadBotGuard() {
        when(adapter.isBotAliveAndOnline(bot)).thenReturn(false);

        executor.applyStrategicDecision(bot, new BatchDecisionResponse.BotCommand(
                bot.getUniqueId().toString(), StrategicState.MOVE_TO,
                10.0, 64.0, 10.0, null, null, 20, 0.8, "dead"));
        assertEquals(StrategicState.IDLE, executor.getCurrentStrategicState(bot.getUniqueId()));

        executor.interruptForReflex(bot, ReflexState.AMBUSHED, new Location(normalWorld, 2.0, 64.0, 2.0));
        assertEquals(StrategicState.IDLE, executor.getCurrentStrategicState(bot.getUniqueId()));
        assertEquals(ReflexState.NONE, executor.getCurrentReflexState(bot.getUniqueId()));
    }

    @Test
    @DisplayName("LOW_HEALTH_RETREAT blocks resumeSuspendedIfSafe while HP <= retreatThreshold and resumes after healing")
    void testLowHealthRetreatResumeGuardAndSafetyHelpers() {
        BotPlanController controller = new BotPlanController(config);
        executor.setPlanController(controller);

        BotGoalPlan goal = controller.startGoal(bot.getUniqueId(), GoalType.BUILD_SHELTER, "tiny_shelter");
        assertNotNull(goal);
        goal.setPhase(BotGoalPlan.Phase.BUILDING);

        // Interrupt for LOW_HEALTH_RETREAT at 2% HP
        when(adapter.getHealthRatio(bot)).thenReturn(0.02);
        executor.interruptForReflex(bot, ReflexState.LOW_HEALTH_RETREAT, new Location(normalWorld, 2.0, 64.0, 0.0));
        assertTrue(goal.isSuspended());
        assertEquals(StrategicState.FLEE, executor.getCurrentStrategicState(bot.getUniqueId()));

        // Run through 50-tick FLEE duration while HP is still 2% -> expires to IDLE and must NOT resume suspended goal
        for (int i = 0; i <= BotActionExecutor.DEFAULT_REFLEX_FLEE_DURATION_TICKS; i++) {
            executor.tickBot(bot);
        }
        assertEquals(StrategicState.IDLE, executor.getCurrentStrategicState(bot.getUniqueId()));
        assertTrue(goal.isSuspended(), "Suspended goal must remain suspended while healthRatio <= retreatThreshold");
        assertSame(goal, controller.getSuspendedGoal(bot.getUniqueId()));

        // Safety snapshot helpers reflect low HP and nearby Monster threat
        Monster zombie = mock(Zombie.class);
        when(zombie.getUniqueId()).thenReturn(UUID.randomUUID());
        when(zombie.isValid()).thenReturn(true);
        when(zombie.isDead()).thenReturn(false);
        when(zombie.getLocation()).thenReturn(botLoc.clone().add(3.0, 0.0, 0.0));
        when(adapter.getNearbyEntities(eq(bot), anyDouble(), anyDouble(), anyDouble())).thenReturn(List.of(zombie));
        assertTrue(executor.hasImmediateThreatNearby(bot, 8.0));
        assertFalse(executor.buildSafetySnapshotData(bot).hasSafeFood());

        // Heal bot above retreat threshold -> next IDLE tick safely resumes suspended goal
        when(adapter.getHealthRatio(bot)).thenReturn(0.60);
        when(adapter.getNearbyEntities(eq(bot), anyDouble(), anyDouble(), anyDouble())).thenReturn(List.of());
        executor.tickBot(bot);
        assertFalse(goal.isSuspended(), "Suspended goal should resume once healthRatio > retreatThreshold");
        assertSame(goal, controller.getActiveGoal(bot.getUniqueId()));
    }
}
