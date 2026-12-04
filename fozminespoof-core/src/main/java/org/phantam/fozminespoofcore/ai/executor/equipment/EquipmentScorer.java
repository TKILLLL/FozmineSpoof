package org.phantam.fozminespoofcore.ai.executor.equipment;

import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Pure deterministic scoring utilities for bot weapons, block-specific tools, safe foods,
 * armor pieces, and offhand utility items. Never mutates inventories or creates items.
 */
public final class EquipmentScorer {

    public enum ArmorSlot {
        HELMET,
        CHESTPLATE,
        LEGGINGS,
        BOOTS
    }

    private enum ToolCategory {
        PICKAXE,
        AXE,
        SHOVEL,
        HOE,
        SHEARS,
        SWORD,
        NONE
    }

    private static final Set<Material> UNSAFE_FOODS = Collections.unmodifiableSet(EnumSet.of(
            Material.SPIDER_EYE,
            Material.PUFFERFISH,
            Material.ROTTEN_FLESH,
            Material.POISONOUS_POTATO,
            Material.CHORUS_FRUIT,
            Material.SUSPICIOUS_STEW
    ));

    private static final Map<Material, Double> FOOD_SCORES;
    private static final Map<Material, Double> WEAPON_SCORES;
    private static final Map<Material, Double> ARMOR_BASE_SCORES;

    static {
        EnumMap<Material, Double> food = new EnumMap<>(Material.class);
        food.put(Material.GOLDEN_CARROT, 100.0);
        food.put(Material.COOKED_BEEF, 95.0);
        food.put(Material.COOKED_PORKCHOP, 94.0);
        food.put(Material.COOKED_MUTTON, 90.0);
        food.put(Material.COOKED_SALMON, 88.0);
        food.put(Material.GOLDEN_APPLE, 86.0);
        food.put(Material.ENCHANTED_GOLDEN_APPLE, 85.0);
        food.put(Material.BAKED_POTATO, 72.0);
        food.put(Material.BREAD, 70.0);
        food.put(Material.COOKED_CHICKEN, 68.0);
        food.put(Material.COOKED_RABBIT, 66.0);
        food.put(Material.COOKED_COD, 64.0);
        food.put(Material.PUMPKIN_PIE, 62.0);
        food.put(Material.MUSHROOM_STEW, 60.0);
        food.put(Material.RABBIT_STEW, 60.0);
        food.put(Material.BEETROOT_SOUP, 60.0);
        food.put(Material.APPLE, 45.0);
        food.put(Material.CARROT, 42.0);
        food.put(Material.SWEET_BERRIES, 35.0);
        food.put(Material.GLOW_BERRIES, 35.0);
        food.put(Material.MELON_SLICE, 30.0);
        food.put(Material.COOKIE, 25.0);
        food.put(Material.DRIED_KELP, 20.0);
        food.put(Material.POTATO, 18.0);
        food.put(Material.BEETROOT, 18.0);
        food.put(Material.BEEF, 15.0);
        food.put(Material.PORKCHOP, 15.0);
        food.put(Material.MUTTON, 14.0);
        food.put(Material.RABBIT, 14.0);
        food.put(Material.SALMON, 12.0);
        food.put(Material.COD, 12.0);
        food.put(Material.CHICKEN, 10.0);
        food.put(Material.TROPICAL_FISH, 8.0);
        FOOD_SCORES = Collections.unmodifiableMap(food);

        EnumMap<Material, Double> weapon = new EnumMap<>(Material.class);
        weapon.put(Material.NETHERITE_SWORD, 80.0);
        weapon.put(Material.DIAMOND_SWORD, 70.0);
        weapon.put(Material.IRON_SWORD, 60.0);
        weapon.put(Material.STONE_SWORD, 50.0);
        weapon.put(Material.GOLDEN_SWORD, 42.0);
        weapon.put(Material.WOODEN_SWORD, 40.0);

        weapon.put(Material.TRIDENT, 72.0);

        weapon.put(Material.NETHERITE_AXE, 74.0);
        weapon.put(Material.DIAMOND_AXE, 65.0);
        weapon.put(Material.IRON_AXE, 55.0);
        weapon.put(Material.STONE_AXE, 46.0);
        weapon.put(Material.GOLDEN_AXE, 36.0);
        weapon.put(Material.WOODEN_AXE, 35.0);

        // Fallback melee tools (strictly below primary swords/axes/trident)
        weapon.put(Material.NETHERITE_PICKAXE, 26.0);
        weapon.put(Material.DIAMOND_PICKAXE, 24.0);
        weapon.put(Material.IRON_PICKAXE, 22.0);
        weapon.put(Material.STONE_PICKAXE, 20.0);
        weapon.put(Material.GOLDEN_PICKAXE, 18.0);
        weapon.put(Material.WOODEN_PICKAXE, 16.0);

        weapon.put(Material.NETHERITE_SHOVEL, 18.0);
        weapon.put(Material.DIAMOND_SHOVEL, 16.0);
        weapon.put(Material.IRON_SHOVEL, 14.0);
        weapon.put(Material.STONE_SHOVEL, 12.0);
        weapon.put(Material.GOLDEN_SHOVEL, 10.0);
        weapon.put(Material.WOODEN_SHOVEL, 9.0);

        weapon.put(Material.NETHERITE_HOE, 10.0);
        weapon.put(Material.DIAMOND_HOE, 9.0);
        weapon.put(Material.IRON_HOE, 8.0);
        weapon.put(Material.STONE_HOE, 7.0);
        weapon.put(Material.GOLDEN_HOE, 6.0);
        weapon.put(Material.WOODEN_HOE, 5.0);
        WEAPON_SCORES = Collections.unmodifiableMap(weapon);

        EnumMap<Material, Double> armor = new EnumMap<>(Material.class);
        // Netherite > Diamond > Iron > Turtle > Chainmail > Gold > Leather
        armor.put(Material.NETHERITE_HELMET, 70.0);
        armor.put(Material.NETHERITE_CHESTPLATE, 70.0);
        armor.put(Material.NETHERITE_LEGGINGS, 70.0);
        armor.put(Material.NETHERITE_BOOTS, 70.0);

        armor.put(Material.DIAMOND_HELMET, 60.0);
        armor.put(Material.DIAMOND_CHESTPLATE, 60.0);
        armor.put(Material.DIAMOND_LEGGINGS, 60.0);
        armor.put(Material.DIAMOND_BOOTS, 60.0);

        armor.put(Material.IRON_HELMET, 50.0);
        armor.put(Material.IRON_CHESTPLATE, 50.0);
        armor.put(Material.IRON_LEGGINGS, 50.0);
        armor.put(Material.IRON_BOOTS, 50.0);

        armor.put(Material.TURTLE_HELMET, 45.0);

        armor.put(Material.CHAINMAIL_HELMET, 40.0);
        armor.put(Material.CHAINMAIL_CHESTPLATE, 40.0);
        armor.put(Material.CHAINMAIL_LEGGINGS, 40.0);
        armor.put(Material.CHAINMAIL_BOOTS, 40.0);

        armor.put(Material.GOLDEN_HELMET, 30.0);
        armor.put(Material.GOLDEN_CHESTPLATE, 30.0);
        armor.put(Material.GOLDEN_LEGGINGS, 30.0);
        armor.put(Material.GOLDEN_BOOTS, 30.0);

        armor.put(Material.LEATHER_HELMET, 20.0);
        armor.put(Material.LEATHER_CHESTPLATE, 20.0);
        armor.put(Material.LEATHER_LEGGINGS, 20.0);
        armor.put(Material.LEATHER_BOOTS, 20.0);
        ARMOR_BASE_SCORES = Collections.unmodifiableMap(armor);
    }

    private EquipmentScorer() {
        throw new UnsupportedOperationException("Utility class");
    }

    public static boolean isPresent(ItemStack item) {
        return item != null && item.getType() != null && !item.getType().isAir();
    }

    /**
     * Returns {@code true} if {@code item} is a non-empty {@link Material#SHEARS} stack.
     */
    public static boolean isShears(ItemStack item) {
        return isPresent(item) && item.getType() == Material.SHEARS;
    }

    /**
     * Scores melee weapon desirability (swords, tridents, axes, and fallback melee tools)
     * plus combat enchantments. Returns {@code 0.0} for non-weapons.
     */
    public static double scoreWeapon(ItemStack item) {
        if (!isPresent(item)) {
            return 0.0;
        }
        Double base = WEAPON_SCORES.get(item.getType());
        if (base == null || base <= 0.0) {
            return 0.0;
        }
        double bonus = 0.0;
        bonus += 6.0 * getEnchantLevel(item, Enchantment.DAMAGE_ALL);
        bonus += 3.5 * getEnchantLevel(item, Enchantment.DAMAGE_UNDEAD);
        bonus += 2.5 * getEnchantLevel(item, Enchantment.DAMAGE_ARTHROPODS);
        bonus += 5.0 * getEnchantLevel(item, Enchantment.FIRE_ASPECT);
        bonus += 3.0 * getEnchantLevel(item, Enchantment.KNOCKBACK);
        bonus += 1.0 * getEnchantLevel(item, Enchantment.DURABILITY);
        bonus += 2.0 * getEnchantLevel(item, Enchantment.MENDING);
        return base + bonus;
    }

    /**
     * Scores how suitable {@code item} is for breaking {@code targetBlock}.
     * Wrong tool categories are strictly penalized ({@code 0.0}) so bots never waste durability
     * or equip mismatched tools; when {@code targetBlock} is {@code null}, returns a general tool score.
     */
    public static double scoreToolForBlock(ItemStack item, Material targetBlock) {
        if (!isPresent(item)) {
            return 0.0;
        }
        Material itemMat = item.getType();
        ToolCategory itemCategory = resolveItemToolCategory(itemMat);
        if (itemCategory == ToolCategory.NONE) {
            return 0.0;
        }

        double tierScore = resolveToolTierScore(itemMat);
        double enchantBonus = 8.0 * getEnchantLevel(item, Enchantment.DIG_SPEED)
                + 2.0 * getEnchantLevel(item, Enchantment.DURABILITY)
                + 4.0 * getEnchantLevel(item, Enchantment.LOOT_BONUS_BLOCKS)
                + 3.0 * getEnchantLevel(item, Enchantment.SILK_TOUCH)
                + 2.0 * getEnchantLevel(item, Enchantment.MENDING);

        if (targetBlock == null || targetBlock.isAir()) {
            if (itemCategory == ToolCategory.SWORD) {
                return 0.0;
            }
            return tierScore + enchantBonus;
        }

        ToolCategory preferred = resolvePreferredToolForBlock(targetBlock);
        if (preferred == ToolCategory.NONE) {
            // Instant-break or generic block: prefer general tools slightly, exclude weapons
            if (itemCategory == ToolCategory.SWORD) {
                return 0.0;
            }
            return 10.0 + tierScore * 0.5 + enchantBonus * 0.5;
        }

        if (!isToolEffectiveForBlock(itemCategory, targetBlock, preferred)) {
            return 0.0;
        }

        double categoryMatchBonus = (itemCategory == preferred) ? 100.0 : 85.0;
        if (requiresHigherPickaxeTier(targetBlock)) {
            int harvestTier = resolvePickaxeHarvestTier(itemMat);
            if (targetBlock == Material.OBSIDIAN || targetBlock == Material.CRYING_OBSIDIAN
                    || targetBlock == Material.ANCIENT_DEBRIS) {
                categoryMatchBonus += (harvestTier >= 3) ? 40.0 : -60.0;
            } else {
                categoryMatchBonus += (harvestTier >= 2) ? 25.0 : -40.0;
            }
        }
        return Math.max(0.0, categoryMatchBonus + tierScore + enchantBonus);
    }

    /**
     * Returns {@code true} strictly for safe edible items, excluding harmful/chaotic foods.
     */
    public static boolean isSafeEdible(Material material) {
        return material != null && material.isEdible() && !UNSAFE_FOODS.contains(material);
    }

    /**
     * Scores safe edible items by nutrition/saturation tier; returns {@code 0.0} for unsafe or inedible items.
     */
    public static double scoreFood(ItemStack item) {
        if (!isPresent(item)) {
            return 0.0;
        }
        Material mat = item.getType();
        if (!isSafeEdible(mat)) {
            return 0.0;
        }
        return FOOD_SCORES.getOrDefault(mat, 20.0);
    }

    /**
     * Resolves which {@link ArmorSlot} a {@link Material} belongs to, or {@code null} if not armor.
     */
    public static ArmorSlot resolveArmorSlot(Material material) {
        if (material == null) {
            return null;
        }
        String name = material.name();
        if (name.endsWith("_HELMET")) {
            return ArmorSlot.HELMET;
        }
        if (name.endsWith("_CHESTPLATE")) {
            return ArmorSlot.CHESTPLATE;
        }
        if (name.endsWith("_LEGGINGS")) {
            return ArmorSlot.LEGGINGS;
        }
        if (name.endsWith("_BOOTS")) {
            return ArmorSlot.BOOTS;
        }
        return null;
    }

    /**
     * Scores an armor piece for {@code expectedSlot}; returns {@code 0.0} if slot mismatches or item is not armor.
     */
    public static double scoreArmorPiece(ItemStack item, ArmorSlot expectedSlot) {
        if (!isPresent(item) || expectedSlot == null) {
            return 0.0;
        }
        if (resolveArmorSlot(item.getType()) != expectedSlot) {
            return 0.0;
        }
        Double base = ARMOR_BASE_SCORES.get(item.getType());
        if (base == null || base <= 0.0) {
            return 0.0;
        }
        double bonus = 0.0;
        bonus += 5.0 * getEnchantLevel(item, Enchantment.PROTECTION_ENVIRONMENTAL);
        bonus += 3.0 * getEnchantLevel(item, Enchantment.PROTECTION_PROJECTILE);
        bonus += 3.0 * getEnchantLevel(item, Enchantment.PROTECTION_EXPLOSIONS);
        bonus += 2.5 * getEnchantLevel(item, Enchantment.PROTECTION_FALL);
        bonus += 1.5 * getEnchantLevel(item, Enchantment.DURABILITY);
        bonus += 2.0 * getEnchantLevel(item, Enchantment.THORNS);
        bonus += 2.0 * getEnchantLevel(item, Enchantment.MENDING);
        return base + bonus;
    }

    /**
     * Scores offhand utility items ({@code TOTEM_OF_UNDYING} &gt; {@code SHIELD}); returns {@code 0.0} otherwise.
     */
    public static double scoreOffhandItem(ItemStack item) {
        if (!isPresent(item)) {
            return 0.0;
        }
        Material mat = item.getType();
        if (mat == Material.TOTEM_OF_UNDYING) {
            return 100.0;
        }
        if (mat == Material.SHIELD) {
            return 80.0
                    + 1.5 * getEnchantLevel(item, Enchantment.DURABILITY)
                    + 2.0 * getEnchantLevel(item, Enchantment.MENDING);
        }
        return 0.0;
    }

    static int getEnchantLevel(ItemStack item, Enchantment enchantment) {
        if (item == null || enchantment == null) {
            return 0;
        }
        try {
            int direct = item.getEnchantmentLevel(enchantment);
            if (direct > 0) {
                return direct;
            }
        } catch (Throwable ignored) {
        }
        try {
            Map<Enchantment, Integer> map = item.getEnchantments();
            if (map != null) {
                Integer val = map.get(enchantment);
                if (val != null && val > 0) {
                    return val;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            if (item.hasItemMeta()) {
                ItemMeta meta = item.getItemMeta();
                if (meta != null) {
                    return Math.max(0, meta.getEnchantLevel(enchantment));
                }
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static ToolCategory resolveItemToolCategory(Material mat) {
        if (mat == Material.SHEARS) {
            return ToolCategory.SHEARS;
        }
        String name = mat.name();
        if (name.endsWith("_PICKAXE")) {
            return ToolCategory.PICKAXE;
        }
        if (name.endsWith("_AXE")) {
            return ToolCategory.AXE;
        }
        if (name.endsWith("_SHOVEL")) {
            return ToolCategory.SHOVEL;
        }
        if (name.endsWith("_HOE")) {
            return ToolCategory.HOE;
        }
        if (name.endsWith("_SWORD")) {
            return ToolCategory.SWORD;
        }
        return ToolCategory.NONE;
    }

    private static double resolveToolTierScore(Material mat) {
        if (mat == Material.SHEARS) {
            return 45.0;
        }
        String name = mat.name();
        if (name.startsWith("NETHERITE_")) return 60.0;
        if (name.startsWith("DIAMOND_")) return 50.0;
        if (name.startsWith("IRON_")) return 40.0;
        if (name.startsWith("GOLDEN_")) return 35.0;
        if (name.startsWith("STONE_")) return 30.0;
        if (name.startsWith("WOODEN_")) return 20.0;
        return 0.0;
    }

    private static int resolvePickaxeHarvestTier(Material mat) {
        String name = mat.name();
        if (!name.endsWith("_PICKAXE")) return 0;
        if (name.startsWith("NETHERITE_")) return 4;
        if (name.startsWith("DIAMOND_")) return 3;
        if (name.startsWith("IRON_")) return 2;
        if (name.startsWith("STONE_")) return 1;
        return 0;
    }

    private static boolean requiresHigherPickaxeTier(Material block) {
        return block == Material.OBSIDIAN
                || block == Material.CRYING_OBSIDIAN
                || block == Material.ANCIENT_DEBRIS
                || block == Material.DIAMOND_ORE
                || block == Material.DEEPSLATE_DIAMOND_ORE
                || block == Material.EMERALD_ORE
                || block == Material.DEEPSLATE_EMERALD_ORE
                || block == Material.GOLD_ORE
                || block == Material.DEEPSLATE_GOLD_ORE
                || block == Material.REDSTONE_ORE
                || block == Material.DEEPSLATE_REDSTONE_ORE;
    }

    private static boolean isToolEffectiveForBlock(ToolCategory itemCat, Material block, ToolCategory preferred) {
        if (itemCat == preferred) {
            return true;
        }
        String name = block.name();
        if (name.endsWith("_LEAVES")) {
            return itemCat == ToolCategory.SHEARS || itemCat == ToolCategory.HOE;
        }
        if (block == Material.COBWEB) {
            return itemCat == ToolCategory.SHEARS || itemCat == ToolCategory.SWORD;
        }
        return false;
    }

    private static ToolCategory resolvePreferredToolForBlock(Material block) {
        String name = block.name();
        if (name.endsWith("_WOOL")
                || name.endsWith("_LEAVES")
                || block == Material.VINE
                || block == Material.GLOW_LICHEN
                || block == Material.COBWEB
                || block == Material.GRASS
                || block == Material.TALL_GRASS
                || block == Material.FERN
                || block == Material.LARGE_FERN
                || block == Material.SEAGRASS
                || block == Material.TALL_SEAGRASS
                || block == Material.HANGING_ROOTS) {
            return ToolCategory.SHEARS;
        }
        if (block == Material.HAY_BLOCK
                || block == Material.TARGET
                || block == Material.DRIED_KELP_BLOCK
                || block == Material.SPONGE
                || block == Material.WET_SPONGE
                || block == Material.SHROOMLIGHT
                || block == Material.NETHER_WART_BLOCK
                || block == Material.WARPED_WART_BLOCK
                || block == Material.MOSS_BLOCK
                || block == Material.MOSS_CARPET
                || block == Material.WHEAT
                || block == Material.CARROTS
                || block == Material.POTATOES
                || block == Material.BEETROOTS
                || block == Material.NETHER_WART
                || block == Material.COCOA
                || block == Material.SWEET_BERRY_BUSH
                || name.startsWith("SCULK")) {
            return ToolCategory.HOE;
        }
        if (block == Material.DIRT
                || block == Material.GRASS_BLOCK
                || block == Material.PODZOL
                || block == Material.MYCELIUM
                || block == Material.COARSE_DIRT
                || block == Material.ROOTED_DIRT
                || block == Material.MUD
                || block == Material.MUDDY_MANGROVE_ROOTS
                || block == Material.SAND
                || block == Material.RED_SAND
                || block == Material.GRAVEL
                || block == Material.CLAY
                || block == Material.SOUL_SAND
                || block == Material.SOUL_SOIL
                || block == Material.SNOW
                || block == Material.SNOW_BLOCK
                || block == Material.POWDER_SNOW
                || block == Material.FARMLAND
                || block == Material.DIRT_PATH
                || name.endsWith("_CONCRETE_POWDER")) {
            return ToolCategory.SHOVEL;
        }
        if (name.endsWith("_LOG")
                || name.endsWith("_WOOD")
                || name.endsWith("_PLANKS")
                || name.endsWith("_STEM")
                || name.endsWith("_HYPHAE")
                || name.endsWith("_FENCE")
                || name.endsWith("_FENCE_GATE")
                || (name.endsWith("_DOOR") && block != Material.IRON_DOOR)
                || (name.endsWith("_TRAPDOOR") && block != Material.IRON_TRAPDOOR)
                || name.endsWith("_SIGN")
                || name.endsWith("_WALL_SIGN")
                || name.endsWith("_HANGING_SIGN")
                || block == Material.CHEST
                || block == Material.TRAPPED_CHEST
                || block == Material.BARREL
                || block == Material.CRAFTING_TABLE
                || block == Material.BOOKSHELF
                || block == Material.LECTERN
                || block == Material.LOOM
                || block == Material.CARTOGRAPHY_TABLE
                || block == Material.FLETCHING_TABLE
                || block == Material.SMITHING_TABLE
                || block == Material.COMPOSTER
                || block == Material.NOTE_BLOCK
                || block == Material.JUKEBOX
                || block == Material.MELON
                || block == Material.PUMPKIN
                || block == Material.CARVED_PUMPKIN
                || block == Material.JACK_O_LANTERN
                || block == Material.LADDER
                || block == Material.BAMBOO
                || block == Material.BEEHIVE
                || block == Material.BEE_NEST
                || block == Material.CAMPFIRE
                || block == Material.SOUL_CAMPFIRE
                || block == Material.MUSHROOM_STEM
                || block == Material.BROWN_MUSHROOM_BLOCK
                || block == Material.RED_MUSHROOM_BLOCK) {
            return ToolCategory.AXE;
        }
        if (block == Material.STONE
                || block == Material.COBBLESTONE
                || block == Material.MOSSY_COBBLESTONE
                || block == Material.GRANITE
                || block == Material.DIORITE
                || block == Material.ANDESITE
                || block == Material.DEEPSLATE
                || block == Material.COBBLED_DEEPSLATE
                || block == Material.TUFF
                || block == Material.CALCITE
                || block == Material.BASALT
                || block == Material.SMOOTH_BASALT
                || block == Material.BLACKSTONE
                || block == Material.OBSIDIAN
                || block == Material.CRYING_OBSIDIAN
                || block == Material.ANCIENT_DEBRIS
                || block == Material.NETHERRACK
                || block == Material.END_STONE
                || block == Material.PRISMARINE
                || block == Material.PRISMARINE_BRICKS
                || block == Material.DARK_PRISMARINE
                || block == Material.ICE
                || block == Material.PACKED_ICE
                || block == Material.BLUE_ICE
                || block == Material.ANVIL
                || block == Material.CHIPPED_ANVIL
                || block == Material.DAMAGED_ANVIL
                || block == Material.FURNACE
                || block == Material.BLAST_FURNACE
                || block == Material.SMOKER
                || block == Material.SPAWNER
                || block == Material.AMETHYST_BLOCK
                || block == Material.BUDDING_AMETHYST
                || block == Material.DRIPSTONE_BLOCK
                || block == Material.POINTED_DRIPSTONE
                || block == Material.MAGMA_BLOCK
                || block == Material.SANDSTONE
                || block == Material.RED_SANDSTONE
                || block == Material.TERRACOTTA
                || block == Material.IRON_DOOR
                || block == Material.IRON_TRAPDOOR
                || block == Material.IRON_BARS
                || block == Material.CHAIN
                || block == Material.HOPPER
                || block == Material.CAULDRON
                || block == Material.LANTERN
                || block == Material.SOUL_LANTERN
                || block == Material.BELL
                || name.endsWith("_ORE")
                || name.endsWith("_BRICKS")
                || name.endsWith("_STONE")
                || name.endsWith("_CONCRETE")
                || name.endsWith("_TERRACOTTA")
                || name.endsWith("SHULKER_BOX")
                || name.endsWith("_RAIL")
                || block == Material.RAIL
                || name.startsWith("RAW_")
                || block == Material.IRON_BLOCK
                || block == Material.GOLD_BLOCK
                || block == Material.DIAMOND_BLOCK
                || block == Material.EMERALD_BLOCK
                || block == Material.NETHERITE_BLOCK
                || block == Material.COAL_BLOCK
                || block == Material.REDSTONE_BLOCK
                || block == Material.LAPIS_BLOCK
                || block == Material.COPPER_BLOCK
                || block == Material.QUARTZ_BLOCK) {
            return ToolCategory.PICKAXE;
        }
        return ToolCategory.NONE;
    }
}
