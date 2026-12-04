package org.phantam.fozminespoofcore.ai.plan;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionResponse;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class TaskTemplateRegistryTest {

    @Test
    @DisplayName("Registry provides complete templates and exception rules for every active GoalType")
    void testAllActiveGoalTypesHaveCompleteTemplates() {
        assertNull(TaskTemplateRegistry.forGoal(null));
        assertNull(TaskTemplateRegistry.forGoal(GoalType.NONE));
        assertFalse(TaskTemplateRegistry.hasTemplate(GoalType.NONE));

        Map<GoalType, TaskTemplate> all = TaskTemplateRegistry.allTemplates();
        assertEquals(GoalType.values().length - 1, all.size());

        for (GoalType goalType : GoalType.values()) {
            if (goalType == GoalType.NONE) {
                continue;
            }
            assertTrue(TaskTemplateRegistry.hasTemplate(goalType), "Missing template for " + goalType);
            TaskTemplate template = TaskTemplateRegistry.forGoal(goalType);
            assertNotNull(template);
            assertEquals(goalType, template.goalType());
            assertFalse(template.templateId().isBlank());
            assertFalse(template.steps().isEmpty(), "Template must define steps for " + goalType);
            assertTrue(template.maxTotalTicks() >= 1000, "Unexpected maxTotalTicks for " + goalType);

            for (TaskStepSpec step : template.steps()) {
                assertFalse(step.stepId().isBlank());
                assertNotNull(step.state());
                assertNotNull(step.targetKind());
                assertTrue(step.defaultDurationTicks() > 0);
                assertTrue(step.maxStepTicks() >= step.defaultDurationTicks());
            }

            for (TaskExceptionTrigger trigger : TaskExceptionTrigger.values()) {
                TaskExceptionRule rule = template.ruleFor(trigger);
                assertNotNull(rule, "Missing rule for " + trigger + " on " + goalType);
                assertNotNull(rule.action());
                assertNotNull(rule.fallbackGoal());
            }
        }
    }

    @Test
    @DisplayName("BotTaskInstance tracks step progression, PlannedStep mapping, suspend/resume, and terminal states")
    void testBotTaskInstanceLifecycle() {
        UUID botId = UUID.randomUUID();
        TaskTemplate template = TaskTemplateRegistry.forGoal(GoalType.GATHER_WOOL);
        assertNotNull(template);

        BotTaskInstance instance = new BotTaskInstance(botId, template, "FluffySheep", 4, 100L);
        assertEquals(BotTaskInstance.Status.RUNNING, instance.getStatus());
        assertFalse(instance.isTerminal());
        assertEquals(0, instance.getCurrentStepIndex());
        assertEquals("FluffySheep", instance.getTargetName());
        assertEquals(4, instance.getTargetItemCount());

        TaskStepSpec first = instance.currentStep();
        assertNotNull(first);
        assertEquals("scout_sheep", first.stepId());

        BatchDecisionResponse.PlannedStep planned = instance.toPlannedStep(12.0, 65.0, -8.0);
        assertNotNull(planned);
        assertEquals(first.state(), planned.state());
        assertEquals(12.0, planned.targetX());
        assertEquals(65.0, planned.targetY());
        assertEquals(-8.0, planned.targetZ());
        assertEquals("FluffySheep", planned.targetEntity());
        assertEquals(first.defaultDurationTicks(), planned.durationTicks());

        instance.suspend("ambushed", 150L);
        assertEquals(BotTaskInstance.Status.SUSPENDED, instance.getStatus());
        assertEquals("ambushed", instance.getSuspendedReason());
        assertEquals(150L, instance.getSuspendedAtTick());
        assertTrue(instance.toCompactSummary().contains("GATHER_WOOL:SUSPENDED"));
        assertTrue(instance.toCompactSummary().contains("suspended(ambushed)"));

        instance.resume(200L);
        assertEquals(BotTaskInstance.Status.RUNNING, instance.getStatus());
        assertEquals("", instance.getSuspendedReason());

        assertTrue(instance.advanceStep());
        assertEquals(1, instance.getCurrentStepIndex());
        assertTrue(instance.advanceStep());
        assertEquals(2, instance.getCurrentStepIndex());
        assertTrue(instance.isOnLastStep());
        assertFalse(instance.advanceStep());
        assertEquals(BotTaskInstance.Status.COMPLETED, instance.getStatus());
        assertTrue(instance.isTerminal());
        assertNull(instance.currentStep());
        assertNull(instance.toPlannedStep());
    }

    @Test
    @DisplayName("TaskSafetySnapshot clamps bounds and enforces retreat threshold + 200-tick escape hatch")
    void testTaskSafetySnapshotGates() {
        TaskSafetySnapshot clamped = new TaskSafetySnapshot(Double.NaN, 1.5, 42, true, false, -5L);
        assertEquals(1.0, clamped.healthRatio(), 1e-6);
        assertEquals(1.0, clamped.retreatThreshold(), 1e-6);
        assertEquals(20, clamped.foodLevel());
        assertEquals(0L, clamped.currentTick());

        TaskSafetySnapshot lowHp = new TaskSafetySnapshot(0.05, 0.30, 10, true, false, 100L);
        assertFalse(lowHp.isSafeToResume(40L));
        assertFalse(lowHp.isSafeToResume(199L));
        assertTrue(lowHp.isSafeToResume(200L));

        TaskSafetySnapshot lowHpWithThreat = new TaskSafetySnapshot(0.05, 0.30, 10, true, true, 300L);
        assertFalse(lowHpWithThreat.isSafeToResume(500L));

        TaskSafetySnapshot healthySafe = new TaskSafetySnapshot(0.65, 0.30, 16, true, false, 100L);
        assertTrue(healthySafe.isSafeToResume(40L));
    }
}
