package org.phantam.fozminespoofcore.ai.plan;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BotGoalPlanTest {

    @Test
    @DisplayName("Tracks 4-phase progress, world block bounds, collaborator credit, and completion")
    void testProgressBoundsAndCompletion() {
        UUID botId = UUID.randomUUID();
        StructureBlueprint bp = StructureBlueprint.tinyShelter();
        BotGoalPlan plan = new BotGoalPlan(botId, GoalType.BUILD_SHELTER, bp);

        assertEquals(BotGoalPlan.Phase.PLANNING, plan.getPhase());
        assertFalse(plan.isAnchorSet());
        assertEquals(-1, plan.findBlockIndex(10, 64, 20));
        assertFalse(plan.containsWorldBlock("world", 10, 64, 20));

        plan.setAnchor("world", 100, 64, -50);
        assertTrue(plan.isAnchorSet());
        assertTrue(plan.containsWorldBlock("world", 100, 64, -50));
        assertTrue(plan.containsWorldBlock("WORLD", 101, 67, -49));
        assertFalse(plan.containsWorldBlock("world_nether", 100, 64, -50));
        assertFalse(plan.containsWorldBlock("world", 103, 64, -50));

        plan.setPhase(BotGoalPlan.Phase.SURVEYING);
        plan.setDeficitCounts(Map.of(StructureBlueprint.MaterialRole.WALL, 4));
        assertEquals(4, plan.getDeficitCounts().get(StructureBlueprint.MaterialRole.WALL));

        plan.setPhase(BotGoalPlan.Phase.BUILDING);
        int total = plan.totalBlockCount();
        assertEquals(total, plan.remainingBlockCount());
        assertEquals(0.0, plan.progressPercent(), 1e-6);

        StructureBlueprint.BlockRequirement first = plan.nextPendingBlock();
        assertNotNull(first);
        int firstIdx = plan.findBlockIndex(100 + first.dx(), 64 + first.dy(), -50 + first.dz());
        assertEquals(0, firstIdx);

        assertTrue(plan.markBlockCompleted(0, false));
        assertFalse(plan.markBlockCompleted(0, true)); // duplicate index ignored
        assertEquals(1, plan.nextPendingIndex());
        assertTrue(plan.markBlockCompleted(1, true));
        assertEquals(1, plan.getCollaboratorBlocksDetected());
        assertEquals(total - 2, plan.remainingBlockCount());

        String summary = plan.toCompactSummary();
        assertTrue(summary.contains("BUILD_SHELTER:BUILDING"));
        assertTrue(summary.contains("@(100,64,-50)"));
        assertTrue(summary.contains("collab=1"));

        plan.suspend("combat");
        assertTrue(plan.isSuspended());
        assertEquals("combat", plan.getSuspendReason());
        assertTrue(plan.toCompactSummary().contains("suspended(combat)"));

        plan.resume();
        assertFalse(plan.isSuspended());
        assertEquals("", plan.getSuspendReason());

        for (int i = 2; i < total; i++) {
            assertTrue(plan.markBlockCompleted(i, false));
        }
        assertEquals(0, plan.remainingBlockCount());
        assertEquals(100.0, plan.progressPercent(), 1e-6);
        assertEquals(-1, plan.nextPendingIndex());
        assertNull(plan.nextPendingBlock());
        assertEquals(BotGoalPlan.Phase.COMPLETED, plan.getPhase());
    }
}
