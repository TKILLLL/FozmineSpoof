package org.phantam.fozminespoofcore.ai.plan;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.executor.world.BotWorldAdapter;
import org.phantam.fozminespoofcore.ai.executor.world.BukkitBotWorldAdapter;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionResponse;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

class BotPlanControllerTest {

    @TempDir
    Path tempDir;

    private AiBehaviorConfig createConfig() throws Exception {
        Files.writeString(tempDir.resolve("ai-config.yml"), """
                enabled: true
                planning:
                  enabled: true
                  proactive-autonomy: true
                  sequence-min-steps: 3
                  sequence-max-steps: 6
                  memory-log-size: 8
                  allow-building: true
                """);
        Logger logger = Logger.getLogger("BotPlanControllerTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        return new AiBehaviorConfig(tempDir.toFile(), logger, null);
    }

    @Test
    @DisplayName("Manages sequence queue, active goal, interrupt suspend/resume, and episodic memory")
    void testSequenceGoalSuspendResumeAndMemory() throws Exception {
        BotPlanController controller = new BotPlanController(createConfig());
        UUID botId = UUID.randomUUID();

        assertFalse(controller.hasPendingWork(botId));
        assertFalse(controller.resumeSuspendedIfSafe(botId));

        BatchDecisionResponse.PlannedStep step1 = new BatchDecisionResponse.PlannedStep(
                StrategicState.GATHER, 10.0, 64.0, 10.0, null, null, 200, "chop wood");
        BatchDecisionResponse.PlannedStep step2 = new BatchDecisionResponse.PlannedStep(
                StrategicState.BUILD, 0.0, 64.0, 0.0, null, null, 300, "place floor");

        controller.enqueueSequence(botId, List.of(step1, step2), true);
        assertEquals(2, controller.getQueuedStepCount(botId));
        assertTrue(controller.hasPendingWork(botId));

        BotGoalPlan plan = controller.startGoal(botId, GoalType.BUILD_SHELTER, "tiny_shelter");
        assertNotNull(plan);
        plan.setAnchor("world", 0, 64, 0);
        plan.setPhase(BotGoalPlan.Phase.BUILDING);
        assertTrue(controller.formatActiveGoalSummary(botId).contains("BUILD_SHELTER:BUILDING"));

        controller.suspendForInterrupt(botId, "combat");
        assertTrue(plan.isSuspended());
        assertNull(controller.getActiveGoal(botId));
        assertEquals(0, controller.getQueuedStepCount(botId));
        assertFalse(controller.hasPendingWork(botId));
        assertTrue(controller.formatMemoryForPrompt(botId).contains("suspended(combat)"));

        assertTrue(controller.resumeSuspendedIfSafe(botId));
        assertFalse(plan.isSuspended());
        assertSame(plan, controller.getActiveGoal(botId));
        assertEquals(2, controller.getQueuedStepCount(botId));
        assertTrue(controller.hasPendingWork(botId));

        assertEquals(step1, controller.pollNextStep(botId));
        assertEquals(1, controller.getQueuedStepCount(botId));
        assertEquals(step2, controller.pollNextStep(botId));
        assertNull(controller.pollNextStep(botId));

        controller.completeOrClearGoal(botId);
        assertEquals(BotGoalPlan.Phase.COMPLETED, plan.getPhase());
        assertFalse(controller.hasPendingWork(botId));

        controller.removeBot(botId);
        assertEquals("", controller.formatMemoryForPrompt(botId));
    }

    @Test
    @DisplayName("Credits collaborator block placements inside active or suspended build bounds")
    void testCollaboratorBlockPlacedDetection() throws Exception {
        BotPlanController controller = new BotPlanController(createConfig());
        UUID botId = UUID.randomUUID();

        BotGoalPlan plan = controller.startGoal(botId, GoalType.BUILD_SHELTER, "tiny_shelter");
        plan.setAnchor("survival", 50, 70, 50);
        plan.setPhase(BotGoalPlan.Phase.BUILDING);

        StructureBlueprint.BlockRequirement first = plan.nextPendingBlock();
        assertNotNull(first);
        int wx = 50 + first.dx();
        int wy = 70 + first.dy();
        int wz = 50 + first.dz();

        // Wrong world ignored
        assertFalse(controller.onCollaboratorBlockPlaced("other_world", wx, wy, wz, Material.OAK_PLANKS, "Helper"));
        // Unsafe material ignored
        assertFalse(controller.onCollaboratorBlockPlaced("survival", wx, wy, wz, Material.TNT, "Helper"));
        // Valid placement credited
        assertTrue(controller.onCollaboratorBlockPlaced("survival", wx, wy, wz, Material.OAK_PLANKS, "Helper"));
        assertTrue(plan.isIndexCompleted(0));
        assertEquals(1, plan.getCollaboratorBlocksDetected());
        assertTrue(controller.formatMemoryForPrompt(botId).contains("COLLAB_BUILD(Helper:OAK_PLANKS)->ok"));
        // Duplicate placement on already-completed block returns false
        assertFalse(controller.onCollaboratorBlockPlaced("survival", wx, wy, wz, Material.OAK_PLANKS, "Helper"));
    }

    @Test
    @DisplayName("Generates proactive multi-step autonomous plans within configured step bounds")
    void testGenerateProactivePlan() throws Exception {
        BotPlanController controller = new BotPlanController(createConfig());
        UUID botId = UUID.randomUUID();
        World world = mock(World.class);
        Player bot = mock(Player.class);
        when(bot.getLocation()).thenReturn(new Location(world, 100.0, 64.0, -40.0));

        for (int i = 0; i < 6; i++) {
            List<BatchDecisionResponse.PlannedStep> steps = controller.generateProactivePlan(botId, bot, 0.8, 1.5, 1.0);
            assertTrue(steps.size() >= 3 && steps.size() <= 6, "Step count out of bounds: " + steps.size());
            int totalTicks = steps.stream().mapToInt(BatchDecisionResponse.PlannedStep::durationTicks).sum();
            assertTrue(totalTicks >= 700 && totalTicks <= 2400, "Total duration ticks unexpected: " + totalTicks);
            for (BatchDecisionResponse.PlannedStep step : steps) {
                assertNotNull(step.state());
                assertFalse(step.reason().isBlank());
            }
        }
    }

    @Test
    @DisplayName("BotWorldAdapter survival helpers never spawn free items and convert logs 1:4")
    void testWorldAdapterSurvivalHelpersAndNoFreeItems() {
        BotWorldAdapter adapter = new BukkitBotWorldAdapter();

        World world = mock(World.class);
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);
        when(world.isChunkLoaded(0, 0)).thenReturn(true);
        when(world.isChunkLoaded(5, 5)).thenReturn(false);

        Block airBlock = mock(Block.class);
        when(airBlock.getType()).thenReturn(Material.AIR);
        when(world.getBlockAt(1, 64, 1)).thenReturn(airBlock);
        assertEquals(Material.AIR, adapter.getBlockType(world, 1, 64, 1));
        assertNull(adapter.getBlockType(world, 80, 64, 80)); // unloaded chunk returns null

        ItemStack[] slots = new ItemStack[36];
        PlayerInventory inv = mock(PlayerInventory.class);
        when(inv.getItem(anyInt())).thenAnswer(i -> {
            int idx = i.getArgument(0);
            return (idx >= 0 && idx < slots.length) ? slots[idx] : null;
        });
        doAnswer(i -> {
            int idx = i.getArgument(0);
            ItemStack item = i.getArgument(1);
            if (idx >= 0 && idx < slots.length) {
                slots[idx] = item;
            }
            return null;
        }).when(inv).setItem(anyInt(), any());
        when(inv.addItem(any(ItemStack[].class))).thenAnswer(i -> {
            Object raw = i.getArguments()[0];
            ItemStack[] items = (raw instanceof ItemStack[] arr) ? arr : new ItemStack[]{(ItemStack) raw};
            java.util.HashMap<Integer, ItemStack> overflow = new java.util.HashMap<>();
            for (int idx = 0; idx < items.length; idx++) {
                ItemStack added = items[idx];
                if (added == null) {
                    continue;
                }
                boolean stored = false;
                for (int s = 0; s < slots.length; s++) {
                    if (slots[s] == null) {
                        slots[s] = added;
                        stored = true;
                        break;
                    }
                }
                if (!stored) {
                    overflow.put(idx, added);
                }
            }
            return overflow;
        });

        Player bot = mock(Player.class);
        when(bot.getLocation()).thenReturn(new Location(world, 0.5, 64.0, 0.5));
        when(bot.getWorld()).thenReturn(world);
        when(bot.getInventory()).thenReturn(inv);

        // Empty inventory: cannot place or craft planks (ZERO free items!)
        assertFalse(adapter.placeBlock(bot, 1, 64, 1, Material.OAK_PLANKS));
        verify(airBlock, never()).setType(any(), anyBoolean());
        assertFalse(adapter.craftPlanksFromLogs(bot, 4));

        // Put 2 OAK_LOG in inventory -> craftPlanksFromLogs(bot, 4) consumes 1 log -> adds 4 OAK_PLANKS
        slots[0] = new ItemStack(Material.OAK_LOG, 2);
        assertTrue(adapter.craftPlanksFromLogs(bot, 4));
        assertEquals(1, slots[0].getAmount());
        assertNotNull(slots[1]);
        assertEquals(Material.OAK_PLANKS, slots[1].getType());
        assertEquals(4, slots[1].getAmount());

        // Place block consumes 1 OAK_PLANKS from slots[1] -> 3 left
        assertTrue(adapter.placeBlock(bot, 1, 64, 1, Material.OAK_PLANKS));
        verify(airBlock, times(1)).setType(Material.OAK_PLANKS, true);
        assertEquals(3, slots[1].getAmount());

        // Collect nearby drop
        Item dropEntity = mock(Item.class);
        when(dropEntity.isValid()).thenReturn(true);
        when(dropEntity.getItemStack()).thenReturn(new ItemStack(Material.COBBLESTONE, 5));
        when(bot.getNearbyEntities(4.0, 4.0, 4.0)).thenReturn(List.of(dropEntity));
        int picked = adapter.collectNearbyDrops(bot, 4.0);
        assertEquals(5, picked);
        verify(dropEntity, times(1)).remove();

        // Fall damage forwarding
        adapter.applyFallDamage(bot, 3.5);
        verify(bot, times(1)).damage(3.5);
    }
}
