package org.phantam.fozminespoofcore.ai.plan;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionResponse;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BotTaskEngineTest {

    @TempDir
    Path tempDir;

    private AiBehaviorConfig createConfig(boolean allowBuilding, boolean allowCombat) throws Exception {
        Files.writeString(tempDir.resolve("ai-config.yml"), """
                enabled: true
                executor:
                  allow-combat-damage: %s
                planning:
                  enabled: true
                  proactive-autonomy: true
                  sequence-min-steps: 3
                  sequence-max-steps: 6
                  memory-log-size: 12
                  allow-building: %s
                """.formatted(allowCombat, allowBuilding));
        Logger logger = Logger.getLogger("BotTaskEngineTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        return new AiBehaviorConfig(tempDir.toFile(), logger, null);
    }

    @Test
    @DisplayName("Non-build goals never construct StructureBlueprint/BotGoalPlan and complete cleanly")
    void testNonBuildGoalsAvoidDeadlockAndCompleteCleanly() throws Exception {
        BotPlanController controller = new BotPlanController(createConfig(true, true));
        UUID botId = UUID.randomUUID();

        for (GoalType goalType : GoalType.values()) {
            if (goalType == GoalType.NONE || goalType.isBuildGoal()) {
                continue;
            }
            BotGoalPlan returnedPlan = controller.startGoal(botId, goalType, "tiny_shelter");
            assertNull(returnedPlan, "Non-build goal must return null instead of tiny_shelter BotGoalPlan: " + goalType);
            assertNull(controller.getActiveGoal(botId));

            BotTaskInstance activeTask = controller.getActiveTask(botId);
            assertNotNull(activeTask, "Non-build goal must create BotTaskInstance: " + goalType);
            assertEquals(goalType, activeTask.getGoalType());
            assertTrue(controller.hasPendingWork(botId));
            assertTrue(controller.formatActiveGoalSummary(botId).contains(goalType.name()));

            controller.completeOrClearTask(botId);
            assertEquals(BotTaskInstance.Status.COMPLETED, activeTask.getStatus());
            assertNull(controller.getActiveTask(botId));
            assertFalse(controller.hasPendingWork(botId));
        }
    }

    @Test
    @DisplayName("Invulnerable attacker never triggers counter-attack and switches or disengages cleanly")
    void testInvulnerableAttackerExceptionHandling() throws Exception {
        BotPlanController controller = new BotPlanController(createConfig(true, true));
        UUID botId = UUID.randomUUID();

        // HUNT_PLAYER attacked by invulnerable target -> switches fallback goal to EXPLORE
        controller.startTask(botId, GoalType.HUNT_PLAYER, "CreativePlayer", null, 0);
        TaskExceptionDecision huntDecision = controller.handleException(
                botId,
                TaskExceptionTrigger.ATTACKED_BY_INVULNERABLE,
                new TaskSafetySnapshot(0.95, 0.30, 20, true, true, 100L)
        );
        assertEquals(TaskExceptionAction.SWITCH_FALLBACK_GOAL, huntDecision.action());
        assertEquals(GoalType.EXPLORE, huntDecision.fallbackGoal());
        assertFalse(huntDecision.suspendActiveTask());
        assertNotNull(controller.getActiveTask(botId));
        assertEquals(GoalType.EXPLORE, controller.getActiveTask(botId).getGoalType());

        // GATHER_RESOURCES attacked by invulnerable -> disengages & flees without counter-attacking
        controller.startTask(botId, GoalType.GATHER_RESOURCES, null, null, 4);
        TaskExceptionDecision gatherDecision = controller.handleException(
                botId,
                TaskExceptionTrigger.ATTACKED_BY_INVULNERABLE,
                new TaskSafetySnapshot(0.85, 0.30, 18, true, true, 200L)
        );
        assertEquals(TaskExceptionAction.DISENGAGE_FLEE_THEN_RESUME, gatherDecision.action());
        assertTrue(gatherDecision.suspendActiveTask());
        assertNull(controller.getActiveTask(botId));
        assertNotNull(controller.getSuspendedTask(botId));
        assertTrue(controller.formatMemoryForPrompt(botId).contains("ATTACKED_BY_INVULNERABLE"));
    }

    @Test
    @DisplayName("Low-HP no-thrash suspend/resume gate enforces 40-tick cooldown, threshold check, and 200-tick escape hatch")
    void testLowHpNoThrashSuspendResumeGate() throws Exception {
        BotPlanController controller = new BotPlanController(createConfig(true, true));
        UUID botId = UUID.randomUUID();

        BotTaskInstance task = controller.startTask(botId, GoalType.MINE_ORES, null, null, 6);
        controller.enqueueSequence(botId, List.of(
                new BatchDecisionResponse.PlannedStep(StrategicState.MINE, 4.0, 64.0, 4.0, null, null, 200, "mine ore")
        ), true);

        // Ambush while at 15% HP (below 30% retreatThreshold) overrides counter-attack -> FLEE_AND_EAT_THEN_RESUME
        TaskExceptionDecision decision = controller.handleException(
                botId,
                TaskExceptionTrigger.AMBUSHED_BY_MOB,
                new TaskSafetySnapshot(0.15, 0.30, 14, true, true, 1000L)
        );
        assertEquals(TaskExceptionAction.FLEE_AND_EAT_THEN_RESUME, decision.action());
        assertTrue(decision.suspendActiveTask());
        assertEquals(BotTaskInstance.Status.SUSPENDED, task.getStatus());

        // Before 40-tick cooldown: blocked even if HP recovered and safe
        assertFalse(controller.resumeSuspendedIfSafe(botId,
                new TaskSafetySnapshot(0.90, 0.30, 20, true, false, 1039L)));

        // After 40 ticks, still at 2% HP -> MUST NOT thrash resume!
        assertFalse(controller.resumeSuspendedIfSafe(botId,
                new TaskSafetySnapshot(0.02, 0.30, 12, true, false, 1045L)));

        // After 40 ticks, healthy HP (0.60 > 0.30) BUT immediate threat nearby -> blocked!
        assertFalse(controller.resumeSuspendedIfSafe(botId,
                new TaskSafetySnapshot(0.60, 0.30, 16, true, true, 1050L)));

        // At 200+ ticks, even at 2% HP, if threat still nearby -> still blocked!
        assertFalse(controller.resumeSuspendedIfSafe(botId,
                new TaskSafetySnapshot(0.02, 0.30, 10, false, true, 1200L)));

        // At 200+ ticks with NO immediate threat -> escape hatch restores suspended work!
        assertTrue(controller.resumeSuspendedIfSafe(botId,
                new TaskSafetySnapshot(0.02, 0.30, 10, false, false, 1200L)));
        assertSame(task, controller.getActiveTask(botId));
        assertEquals(BotTaskInstance.Status.RUNNING, task.getStatus());
        assertEquals(1, controller.getQueuedStepCount(botId));
    }

    @Test
    @DisplayName("No-resource and config-blocked exceptions switch cleanly to template fallback goals")
    void testNoResourceAndConfigBlockedFallback() throws Exception {
        BotPlanController controller = new BotPlanController(createConfig(true, true));
        UUID botId = UUID.randomUUID();

        controller.startTask(botId, GoalType.GATHER_WOOL, null, null, 3);
        TaskExceptionDecision woolFallback = controller.handleException(
                botId, TaskExceptionTrigger.NO_RESOURCE_FOUND, TaskSafetySnapshot.safe(50L));
        assertEquals(TaskExceptionAction.SWITCH_FALLBACK_GOAL, woolFallback.action());
        assertEquals(GoalType.EXPLORE, woolFallback.fallbackGoal());
        assertEquals(GoalType.EXPLORE, controller.getActiveTask(botId).getGoalType());

        controller.startTask(botId, GoalType.MINE_ORES, null, null, 6);
        TaskExceptionDecision mineFallback = controller.handleException(
                botId, TaskExceptionTrigger.NO_RESOURCE_FOUND, TaskSafetySnapshot.safe(60L));
        assertEquals(GoalType.GATHER_RESOURCES, mineFallback.fallbackGoal());
        assertEquals(GoalType.GATHER_RESOURCES, controller.getActiveTask(botId).getGoalType());

        controller.startTask(botId, GoalType.FORAGE_FOOD, null, null, 2);
        TaskExceptionDecision foodFallback = controller.handleException(
                botId, TaskExceptionTrigger.NO_RESOURCE_FOUND, TaskSafetySnapshot.safe(70L));
        assertEquals(GoalType.HARVEST_ANIMALS, foodFallback.fallbackGoal());
        assertEquals(GoalType.HARVEST_ANIMALS, controller.getActiveTask(botId).getGoalType());

        BotGoalPlan buildGoal = controller.startGoal(botId, GoalType.BUILD_SHELTER, "tiny_shelter");
        assertNotNull(buildGoal);
        TaskExceptionDecision buildBlocked = controller.handleException(
                botId, TaskExceptionTrigger.CONFIG_PERMISSION_BLOCKED, TaskSafetySnapshot.safe(80L));
        assertEquals(TaskExceptionAction.SWITCH_FALLBACK_GOAL, buildBlocked.action());
        assertEquals(GoalType.GATHER_RESOURCES, buildBlocked.fallbackGoal());
        assertEquals(BotGoalPlan.Phase.FAILED, buildGoal.getPhase());
        assertNull(controller.getActiveGoal(botId));
        assertEquals(GoalType.GATHER_RESOURCES, controller.getActiveTask(botId).getGoalType());
    }

    @Test
    @DisplayName("Watchdog escapes 40-tick IDLE stalls and maxTotalTicks budgets so hasPendingWork never wedges true")
    void testWatchdogStallEscapeAndTimeout() throws Exception {
        BotPlanController controller = new BotPlanController(createConfig(true, true));
        UUID botId = UUID.randomUUID();

        // 1. Per-tick IDLE + empty queue stall escape at 40 ticks
        controller.startGoal(botId, GoalType.PATROL_AREA, null);
        assertTrue(controller.hasPendingWork(botId));

        for (long t = 1; t <= 39; t++) {
            controller.tickWatchdog(botId, StrategicState.IDLE, t);
            assertTrue(controller.hasPendingWork(botId), "Should remain active before 40 idle ticks at t=" + t);
        }
        controller.tickWatchdog(botId, StrategicState.IDLE, 40L);
        assertFalse(controller.hasPendingWork(botId), "Watchdog must clear stalled task after 40 idle ticks");
        assertNull(controller.getActiveTask(botId));
        assertTrue(controller.formatMemoryForPrompt(botId).contains("WATCHDOG(PATROL_AREA)"));

        // 2. Active step timeout advances step, and maxTotalTicks aborts cleanly
        BotTaskInstance mineTask = controller.startTask(botId, GoalType.MINE_ORES, null, null, 4);
        assertNotNull(mineTask);
        controller.tickWatchdog(botId, StrategicState.MOVE_TO, 100L);
        controller.tickWatchdog(botId, StrategicState.MOVE_TO, 520L); // exceeds step 0 maxStepTicks=400
        assertEquals(1, mineTask.getCurrentStepIndex());
        assertTrue(controller.hasPendingWork(botId));

        controller.tickWatchdog(botId, StrategicState.MINE, 2000L); // exceeds maxTotalTicks=1400
        assertEquals(BotTaskInstance.Status.ABORTED, mineTask.getStatus());
        assertFalse(controller.hasPendingWork(botId));
    }

    @Test
    @DisplayName("onBotDeath clears active/suspended goals, tasks, and queues and logs DEATH")
    void testOnBotDeathClearsAllPendingWork() throws Exception {
        BotPlanController controller = new BotPlanController(createConfig(true, true));
        UUID buildBot = UUID.randomUUID();
        UUID taskBot = UUID.randomUUID();

        BotGoalPlan suspendedBuild = controller.startGoal(buildBot, GoalType.BUILD_SHELTER, "tiny_shelter");
        controller.enqueueSequence(buildBot, List.of(
                new BatchDecisionResponse.PlannedStep(StrategicState.BUILD, 0.0, 64.0, 0.0, null, null, 200, "build")
        ), true);
        controller.suspendForInterrupt(buildBot, "combat", 100L);

        controller.onBotDeath(buildBot);
        assertFalse(controller.hasPendingWork(buildBot));
        assertNull(controller.getActiveGoal(buildBot));
        assertNull(controller.getSuspendedGoal(buildBot));
        assertEquals(0, controller.getQueuedStepCount(buildBot));
        assertEquals(BotGoalPlan.Phase.FAILED, suspendedBuild.getPhase());
        assertFalse(controller.resumeSuspendedIfSafe(buildBot));
        assertTrue(controller.formatMemoryForPrompt(buildBot).contains("DEATH(reset)->cleared"));

        BotTaskInstance activeTask = controller.startTask(taskBot, GoalType.EXPLORE, null, null, 0);
        controller.enqueueSequence(taskBot, List.of(
                new BatchDecisionResponse.PlannedStep(StrategicState.WANDER, 10.0, 64.0, 10.0, null, null, 200, "roam")
        ), true);

        controller.onBotDeath(taskBot);
        assertFalse(controller.hasPendingWork(taskBot));
        assertNull(controller.getActiveTask(taskBot));
        assertNull(controller.getSuspendedTask(taskBot));
        assertEquals(0, controller.getQueuedStepCount(taskBot));
        assertEquals(BotTaskInstance.Status.ABORTED, activeTask.getStatus());
        assertFalse(controller.resumeSuspendedIfSafe(taskBot));
        assertTrue(controller.formatMemoryForPrompt(taskBot).contains("DEATH(reset)->cleared"));
    }

    @Test
    @DisplayName("Proactive task selection rotates across all 10 diverse templates and respects config permissions")
    void testProactiveTaskRotationAndPermissions() throws Exception {
        BotPlanController controller = new BotPlanController(createConfig(true, true));
        UUID botId = UUID.randomUUID();

        Set<GoalType> seen = EnumSet.noneOf(GoalType.class);
        for (int i = 0; i < 10; i++) {
            seen.add(controller.selectProactiveTask(botId, 1.0, 1.0, 1.0));
        }

        assertEquals(Set.of(
                GoalType.GATHER_WOOL,
                GoalType.GATHER_RESOURCES,
                GoalType.MINE_ORES,
                GoalType.HUNT_MOBS,
                GoalType.HARVEST_ANIMALS,
                GoalType.EXPLORE,
                GoalType.PATROL_AREA,
                GoalType.SOCIAL_FOLLOW,
                GoalType.BUILD_SHELTER,
                GoalType.HUNT_PLAYER
        ), seen);

        World world = mock(World.class);
        Player bot = mock(Player.class);
        when(bot.getLocation()).thenReturn(new Location(world, 0.0, 64.0, 0.0));
        for (int i = 0; i < 10; i++) {
            List<BatchDecisionResponse.PlannedStep> steps = controller.generateProactivePlan(botId, bot, 1.0, 1.0, 1.0);
            assertTrue(steps.size() >= 3 && steps.size() <= 6);
            int totalTicks = steps.stream().mapToInt(BatchDecisionResponse.PlannedStep::durationTicks).sum();
            assertTrue(totalTicks >= 700 && totalTicks <= 2400, "Unexpected total ticks: " + totalTicks);
        }

        // With building & combat disabled, BUILD_SHELTER and combat hunts must never be selected
        BotPlanController peacefulController = new BotPlanController(createConfig(false, false));
        UUID peacefulBot = UUID.randomUUID();
        for (int i = 0; i < 12; i++) {
            GoalType picked = peacefulController.selectProactiveTask(peacefulBot, 1.0, 1.0, 1.0);
            assertFalse(picked.isBuildGoal(), "Must not pick build goal when allow-building=false: " + picked);
            assertNotEquals(GoalType.HUNT_PLAYER, picked);
            assertNotEquals(GoalType.HUNT_MOBS, picked);
            assertNotEquals(GoalType.HARVEST_ANIMALS, picked);
        }
    }
}
