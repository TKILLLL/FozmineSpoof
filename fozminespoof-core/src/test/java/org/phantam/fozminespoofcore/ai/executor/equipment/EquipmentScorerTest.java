package org.phantam.fozminespoofcore.ai.executor.equipment;

import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EquipmentScorerTest {

    private static ItemStack mockItem(Material mat, Map<Enchantment, Integer> enchants) {
        ItemStack stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(mat);
        when(stack.getAmount()).thenReturn(1);
        if (enchants != null) {
            when(stack.getEnchantments()).thenReturn(enchants);
            for (Map.Entry<Enchantment, Integer> entry : enchants.entrySet()) {
                when(stack.getEnchantmentLevel(entry.getKey())).thenReturn(entry.getValue());
            }
        }
        return stack;
    }

    @Test
    @DisplayName("scoreWeapon ranks sword tiers, tridents, axes, fallback tools, and enchantments deterministically")
    void testScoreWeapon() {
        ItemStack netheriteSword = mockItem(Material.NETHERITE_SWORD, null);
        ItemStack diamondSword = mockItem(Material.DIAMOND_SWORD, null);
        ItemStack sharpDiamondSword = mockItem(Material.DIAMOND_SWORD,
                Map.of(Enchantment.DAMAGE_ALL, 5, Enchantment.FIRE_ASPECT, 2));
        ItemStack ironSword = mockItem(Material.IRON_SWORD, null);
        ItemStack ironAxe = mockItem(Material.IRON_AXE, null);
        ItemStack trident = mockItem(Material.TRIDENT, null);
        ItemStack diamondPick = mockItem(Material.DIAMOND_PICKAXE, null);
        ItemStack apple = mockItem(Material.APPLE, null);

        assertTrue(EquipmentScorer.scoreWeapon(netheriteSword) > EquipmentScorer.scoreWeapon(diamondSword));
        assertTrue(EquipmentScorer.scoreWeapon(diamondSword) > EquipmentScorer.scoreWeapon(ironSword));
        assertTrue(EquipmentScorer.scoreWeapon(sharpDiamondSword) > EquipmentScorer.scoreWeapon(netheriteSword));
        assertTrue(EquipmentScorer.scoreWeapon(ironSword) > EquipmentScorer.scoreWeapon(ironAxe));
        assertTrue(EquipmentScorer.scoreWeapon(trident) > EquipmentScorer.scoreWeapon(ironSword));
        assertTrue(EquipmentScorer.scoreWeapon(ironAxe) > EquipmentScorer.scoreWeapon(diamondPick));
        assertTrue(EquipmentScorer.scoreWeapon(diamondPick) > 0.0);
        assertEquals(0.0, EquipmentScorer.scoreWeapon(apple));
        assertEquals(0.0, EquipmentScorer.scoreWeapon(null));
        assertEquals(0.0, EquipmentScorer.scoreWeapon(new ItemStack(Material.AIR)));
    }

    @Test
    @DisplayName("scoreToolForBlock matches tool categories, applies enchantments, and penalizes wrong tools")
    void testScoreToolForBlock() {
        ItemStack diamondPick = mockItem(Material.DIAMOND_PICKAXE,
                Map.of(Enchantment.DIG_SPEED, 4, Enchantment.LOOT_BONUS_BLOCKS, 3));
        ItemStack ironPick = mockItem(Material.IRON_PICKAXE, null);
        ItemStack ironAxe = mockItem(Material.IRON_AXE, null);
        ItemStack ironShovel = mockItem(Material.IRON_SHOVEL, null);
        ItemStack ironHoe = mockItem(Material.IRON_HOE, null);
        ItemStack shears = mockItem(Material.SHEARS, null);

        assertTrue(EquipmentScorer.scoreToolForBlock(diamondPick, Material.STONE)
                > EquipmentScorer.scoreToolForBlock(ironPick, Material.STONE));
        assertTrue(EquipmentScorer.scoreToolForBlock(diamondPick, Material.OBSIDIAN)
                > EquipmentScorer.scoreToolForBlock(ironPick, Material.OBSIDIAN));
        assertTrue(EquipmentScorer.scoreToolForBlock(ironPick, Material.DEEPSLATE) > 0.0);
        assertTrue(EquipmentScorer.scoreToolForBlock(ironPick, Material.IRON_ORE) > 0.0);

        // Wrong tool categories strictly penalized to 0.0
        assertEquals(0.0, EquipmentScorer.scoreToolForBlock(ironShovel, Material.STONE));
        assertEquals(0.0, EquipmentScorer.scoreToolForBlock(ironPick, Material.OAK_LOG));
        assertEquals(0.0, EquipmentScorer.scoreToolForBlock(ironAxe, Material.SAND));

        assertTrue(EquipmentScorer.scoreToolForBlock(ironAxe, Material.OAK_LOG) > 0.0);
        assertTrue(EquipmentScorer.scoreToolForBlock(ironAxe, Material.OAK_PLANKS) > 0.0);
        assertTrue(EquipmentScorer.scoreToolForBlock(ironShovel, Material.DIRT) > 0.0);
        assertTrue(EquipmentScorer.scoreToolForBlock(ironShovel, Material.GRAVEL) > 0.0);
        assertTrue(EquipmentScorer.scoreToolForBlock(ironShovel, Material.SNOW_BLOCK) > 0.0);
        assertTrue(EquipmentScorer.scoreToolForBlock(ironHoe, Material.HAY_BLOCK) > 0.0);
        assertTrue(EquipmentScorer.scoreToolForBlock(ironHoe, Material.SCULK) > 0.0);
        assertTrue(EquipmentScorer.scoreToolForBlock(shears, Material.WHITE_WOOL) > 0.0);
        assertTrue(EquipmentScorer.scoreToolForBlock(shears, Material.OAK_LEAVES) > 0.0);
        assertTrue(EquipmentScorer.scoreToolForBlock(shears, Material.VINE) > 0.0);
    }

    @Test
    @DisplayName("isSafeEdible and scoreFood rank nutrition tiers and strictly exclude unsafe foods")
    void testSafeFoodScoring() {
        assertFalse(EquipmentScorer.isSafeEdible(Material.SPIDER_EYE));
        assertFalse(EquipmentScorer.isSafeEdible(Material.PUFFERFISH));
        assertFalse(EquipmentScorer.isSafeEdible(Material.ROTTEN_FLESH));
        assertFalse(EquipmentScorer.isSafeEdible(Material.POISONOUS_POTATO));
        assertFalse(EquipmentScorer.isSafeEdible(Material.CHORUS_FRUIT));
        assertFalse(EquipmentScorer.isSafeEdible(Material.SUSPICIOUS_STEW));
        assertFalse(EquipmentScorer.isSafeEdible(Material.STONE));

        assertEquals(0.0, EquipmentScorer.scoreFood(mockItem(Material.ROTTEN_FLESH, null)));
        assertEquals(0.0, EquipmentScorer.scoreFood(mockItem(Material.SPIDER_EYE, null)));
        assertEquals(0.0, EquipmentScorer.scoreFood(mockItem(Material.PUFFERFISH, null)));

        double goldenCarrot = EquipmentScorer.scoreFood(mockItem(Material.GOLDEN_CARROT, null));
        double steak = EquipmentScorer.scoreFood(mockItem(Material.COOKED_BEEF, null));
        double bakedPotato = EquipmentScorer.scoreFood(mockItem(Material.BAKED_POTATO, null));
        double bread = EquipmentScorer.scoreFood(mockItem(Material.BREAD, null));
        double apple = EquipmentScorer.scoreFood(mockItem(Material.APPLE, null));
        double berries = EquipmentScorer.scoreFood(mockItem(Material.SWEET_BERRIES, null));

        assertTrue(goldenCarrot > steak);
        assertTrue(steak > bakedPotato);
        assertTrue(bakedPotato >= bread);
        assertTrue(bread > apple);
        assertTrue(apple > berries);
        assertTrue(berries > 0.0);
    }

    @Test
    @DisplayName("ArmorSlot resolution, material tier ordering, enchantments, and offhand scoring")
    void testArmorAndOffhandScoring() {
        assertEquals(EquipmentScorer.ArmorSlot.HELMET, EquipmentScorer.resolveArmorSlot(Material.NETHERITE_HELMET));
        assertEquals(EquipmentScorer.ArmorSlot.HELMET, EquipmentScorer.resolveArmorSlot(Material.TURTLE_HELMET));
        assertEquals(EquipmentScorer.ArmorSlot.CHESTPLATE, EquipmentScorer.resolveArmorSlot(Material.DIAMOND_CHESTPLATE));
        assertEquals(EquipmentScorer.ArmorSlot.LEGGINGS, EquipmentScorer.resolveArmorSlot(Material.IRON_LEGGINGS));
        assertEquals(EquipmentScorer.ArmorSlot.BOOTS, EquipmentScorer.resolveArmorSlot(Material.LEATHER_BOOTS));
        assertNull(EquipmentScorer.resolveArmorSlot(Material.DIAMOND_SWORD));

        double netherite = EquipmentScorer.scoreArmorPiece(mockItem(Material.NETHERITE_HELMET, null), EquipmentScorer.ArmorSlot.HELMET);
        double diamond = EquipmentScorer.scoreArmorPiece(mockItem(Material.DIAMOND_HELMET, null), EquipmentScorer.ArmorSlot.HELMET);
        double iron = EquipmentScorer.scoreArmorPiece(mockItem(Material.IRON_HELMET, null), EquipmentScorer.ArmorSlot.HELMET);
        double turtle = EquipmentScorer.scoreArmorPiece(mockItem(Material.TURTLE_HELMET, null), EquipmentScorer.ArmorSlot.HELMET);
        double chain = EquipmentScorer.scoreArmorPiece(mockItem(Material.CHAINMAIL_HELMET, null), EquipmentScorer.ArmorSlot.HELMET);
        double gold = EquipmentScorer.scoreArmorPiece(mockItem(Material.GOLDEN_HELMET, null), EquipmentScorer.ArmorSlot.HELMET);
        double leather = EquipmentScorer.scoreArmorPiece(mockItem(Material.LEATHER_HELMET, null), EquipmentScorer.ArmorSlot.HELMET);

        assertTrue(netherite > diamond);
        assertTrue(diamond > iron);
        assertTrue(iron > turtle);
        assertTrue(turtle > chain);
        assertTrue(chain > gold);
        assertTrue(gold > leather);
        assertTrue(leather > 0.0);

        // Slot mismatch returns 0.0
        assertEquals(0.0, EquipmentScorer.scoreArmorPiece(mockItem(Material.DIAMOND_HELMET, null), EquipmentScorer.ArmorSlot.BOOTS));

        // Enchantment boosts armor score
        double protDiamond = EquipmentScorer.scoreArmorPiece(
                mockItem(Material.DIAMOND_HELMET, Map.of(Enchantment.PROTECTION_ENVIRONMENTAL, 4, Enchantment.THORNS, 2)),
                EquipmentScorer.ArmorSlot.HELMET);
        assertTrue(protDiamond > netherite);

        // Offhand: TOTEM_OF_UNDYING > SHIELD > non-offhand
        double totem = EquipmentScorer.scoreOffhandItem(mockItem(Material.TOTEM_OF_UNDYING, null));
        double shield = EquipmentScorer.scoreOffhandItem(mockItem(Material.SHIELD, null));
        assertTrue(totem > shield);
        assertTrue(shield > 0.0);
        assertEquals(0.0, EquipmentScorer.scoreOffhandItem(mockItem(Material.IRON_SWORD, null)));
    }
}
