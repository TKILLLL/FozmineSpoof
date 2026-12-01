package org.phantam.fozminespoofcore.ai.plan;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

class StructureBlueprintTest {

    @Test
    @DisplayName("GoalType parses case-insensitively and identifies build goals")
    void testGoalTypeParsing() {
        assertEquals(GoalType.BUILD_SHELTER, GoalType.fromString("build-shelter"));
        assertEquals(GoalType.BUILD_HOUSE, GoalType.fromString(" build house "));
        assertEquals(GoalType.GATHER_RESOURCES, GoalType.fromString("GATHER_RESOURCES"));
        assertEquals(GoalType.NONE, GoalType.fromString(null));
        assertEquals(GoalType.NONE, GoalType.fromString("unknown_goal"));

        assertTrue(GoalType.BUILD_SHELTER.isBuildGoal());
        assertTrue(GoalType.BUILD_HOUSE.isBuildGoal());
        assertFalse(GoalType.GATHER_RESOURCES.isBuildGoal());
        assertFalse(GoalType.NONE.isBuildGoal());
    }

    @Test
    @DisplayName("Blueprints sort bottom-up (dy ascending), expose material counts, and resolve bounds")
    void testBlueprintOrderingBoundsAndFactories() {
        StructureBlueprint shelter = StructureBlueprint.tinyShelter();
        assertFalse(shelter.blocks().isEmpty());

        int prevDy = Integer.MIN_VALUE;
        for (StructureBlueprint.BlockRequirement req : shelter.blocks()) {
            assertTrue(req.dy() >= prevDy, "Blueprint blocks must be sorted bottom-up by dy");
            prevDy = req.dy();
        }

        Map<StructureBlueprint.MaterialRole, Integer> counts = shelter.requiredMaterialCounts();
        assertEquals(9, counts.get(StructureBlueprint.MaterialRole.FLOOR));
        assertEquals(9, counts.get(StructureBlueprint.MaterialRole.ROOF));
        assertTrue(counts.getOrDefault(StructureBlueprint.MaterialRole.CORNER, 0) > 0);
        assertTrue(counts.getOrDefault(StructureBlueprint.MaterialRole.WALL, 0) > 0);
        assertTrue(counts.getOrDefault(StructureBlueprint.MaterialRole.ACCENT, 0) > 0);

        assertTrue(shelter.containsRelative(0, 0, 0));
        assertTrue(shelter.containsRelative(-1, 3, 1));
        assertFalse(shelter.containsRelative(2, 0, 0));
        assertFalse(shelter.containsRelative(0, 4, 0));

        assertEquals("tiny_shelter", StructureBlueprint.forGoal(GoalType.BUILD_SHELTER, null).getId());
        assertEquals("wooden_cabin", StructureBlueprint.forGoal(GoalType.BUILD_HOUSE, null).getId());
        assertEquals("stone_outpost", StructureBlueprint.forGoal(GoalType.BUILD_SHELTER, "stone_outpost").getId());
        assertEquals("wooden_cabin", StructureBlueprint.forGoal(GoalType.NONE, "cabin").getId());
    }

    @Test
    @DisplayName("MaterialRole matches survival blocks, excludes unsafe blocks, and detects inventory/logs")
    void testMaterialRoleMatchingAndInventorySatisfaction() {
        assertTrue(StructureBlueprint.MaterialRole.WALL.matches(Material.OAK_PLANKS));
        assertTrue(StructureBlueprint.MaterialRole.WALL.matches(Material.COBBLESTONE));
        assertTrue(StructureBlueprint.MaterialRole.CORNER.matches(Material.SPRUCE_LOG));
        assertTrue(StructureBlueprint.MaterialRole.ROOF.matches(Material.BIRCH_PLANKS));
        assertTrue(StructureBlueprint.MaterialRole.ACCENT.matches(Material.GLASS));
        assertFalse(StructureBlueprint.MaterialRole.WALL.matches(Material.AIR));
        assertFalse(StructureBlueprint.MaterialRole.WALL.matches(Material.SAND));
        assertFalse(StructureBlueprint.MaterialRole.WALL.isAcceptableForBuild(Material.TNT));
        assertFalse(StructureBlueprint.MaterialRole.WALL.isAcceptableForBuild(Material.GRAVEL));

        assertNotNull(StructureBlueprint.MaterialRole.FLOOR.defaultFallbackMaterial());
        assertNotNull(StructureBlueprint.MaterialRole.ACCENT.defaultFallbackMaterial());

        ItemStack[] slots = new ItemStack[36];
        PlayerInventory inv = mock(PlayerInventory.class);
        when(inv.getItem(anyInt())).thenAnswer(i -> {
            int idx = i.getArgument(0);
            return (idx >= 0 && idx < slots.length) ? slots[idx] : null;
        });

        assertEquals(-1, StructureBlueprint.MaterialRole.WALL.findMatchingInventorySlot(inv));
        assertFalse(StructureBlueprint.MaterialRole.WALL.canSatisfyWithInventoryOrLogs(inv));

        slots[4] = new ItemStack(Material.OAK_LOG, 2);
        assertTrue(StructureBlueprint.MaterialRole.WALL.canSatisfyWithInventoryOrLogs(inv));
        assertEquals(4, StructureBlueprint.MaterialRole.CORNER.findMatchingInventorySlot(inv));

        slots[7] = new ItemStack(Material.COBBLESTONE, 16);
        assertEquals(4, StructureBlueprint.MaterialRole.WALL.findMatchingInventorySlot(inv));

        StructureBlueprint empty = new StructureBlueprint("empty", "Empty", List.of());
        assertFalse(empty.containsRelative(0, 0, 0));
    }
}
