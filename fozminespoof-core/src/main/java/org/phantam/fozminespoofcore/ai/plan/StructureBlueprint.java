package org.phantam.fozminespoofcore.ai.plan;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Immutable relative 3D voxel blueprint used for survival structure building and collaborative progress tracking.
 * Blocks are strictly ordered bottom-up ({@code dy} ascending) so foundations and floors are placed before walls and roofs.
 */
public final class StructureBlueprint {

    /**
     * Semantic role of a blueprint block so bots can build flexibly using whatever survival materials they own.
     */
    public enum MaterialRole {
        FLOOR,
        WALL,
        CORNER,
        ROOF,
        ACCENT;

        private static final Set<Material> FLOOR_MATERIALS = EnumSet.of(
                Material.COBBLESTONE, Material.STONE, Material.STONE_BRICKS, Material.MOSSY_COBBLESTONE,
                Material.DIRT, Material.GRASS_BLOCK, Material.COARSE_DIRT, Material.PODZOL,
                Material.SANDSTONE, Material.RED_SANDSTONE, Material.SMOOTH_STONE,
                Material.ANDESITE, Material.DIORITE, Material.GRANITE,
                Material.POLISHED_ANDESITE, Material.POLISHED_DIORITE, Material.POLISHED_GRANITE,
                Material.DEEPSLATE, Material.COBBLED_DEEPSLATE, Material.BRICKS, Material.TERRACOTTA
        );

        private static final Set<Material> WALL_MATERIALS = EnumSet.of(
                Material.COBBLESTONE, Material.STONE, Material.STONE_BRICKS, Material.MOSSY_COBBLESTONE,
                Material.DIRT, Material.SANDSTONE, Material.RED_SANDSTONE,
                Material.ANDESITE, Material.DIORITE, Material.GRANITE,
                Material.POLISHED_ANDESITE, Material.POLISHED_DIORITE, Material.POLISHED_GRANITE,
                Material.COBBLED_DEEPSLATE, Material.BRICKS, Material.TERRACOTTA
        );

        private static final Set<Material> CORNER_MATERIALS = EnumSet.of(
                Material.COBBLESTONE, Material.STONE, Material.STONE_BRICKS, Material.MOSSY_COBBLESTONE,
                Material.COBBLED_DEEPSLATE, Material.DEEPSLATE_BRICKS, Material.BRICKS
        );

        private static final Set<Material> ROOF_MATERIALS = EnumSet.of(
                Material.COBBLESTONE, Material.STONE_BRICKS, Material.BRICKS,
                Material.SANDSTONE, Material.DIRT, Material.COBBLED_DEEPSLATE
        );

        private static final Set<Material> ACCENT_MATERIALS = EnumSet.of(
                Material.GLASS, Material.GLASS_PANE, Material.TORCH, Material.WALL_TORCH,
                Material.LANTERN, Material.SOUL_LANTERN, Material.COBBLESTONE_WALL,
                Material.COBBLESTONE, Material.STONE_BRICKS
        );

        private static final Set<Material> UNSAFE_BUILD_BLOCKS = EnumSet.of(
                Material.SAND, Material.RED_SAND, Material.GRAVEL, Material.TNT,
                Material.CACTUS, Material.MAGMA_BLOCK, Material.CAMPFIRE, Material.SOUL_CAMPFIRE,
                Material.BARRIER, Material.BEDROCK, Material.SPAWNER, Material.ANVIL,
                Material.CHIPPED_ANVIL, Material.DAMAGED_ANVIL
        );

        /**
         * Returns {@code true} when {@code material} naturally fits this semantic role.
         */
        public boolean matches(Material material) {
            if (material == null || !material.isBlock() || material.isAir()) {
                return false;
            }
            String name = material.name();
            boolean isPlanks = name.endsWith("_PLANKS");
            boolean isLog = name.endsWith("_LOG") || name.endsWith("_WOOD")
                    || name.endsWith("_STEM") || name.endsWith("_HYPHAE");
            return switch (this) {
                case FLOOR -> isPlanks || isLog || FLOOR_MATERIALS.contains(material);
                case WALL -> isPlanks || isLog || WALL_MATERIALS.contains(material);
                case CORNER -> isLog || isPlanks || CORNER_MATERIALS.contains(material);
                case ROOF -> isPlanks || isLog || name.endsWith("_SLAB") || name.endsWith("_STAIRS")
                        || ROOF_MATERIALS.contains(material);
                case ACCENT -> isPlanks || name.endsWith("_GLASS") || name.endsWith("_GLASS_PANE")
                        || name.endsWith("_FENCE") || name.endsWith("_SLAB")
                        || ACCENT_MATERIALS.contains(material);
            };
        }

        /**
         * Returns {@code true} when {@code material} is safe and solid enough to use as a fallback survival block.
         */
        public boolean isAcceptableForBuild(Material material) {
            if (material == null || !material.isBlock() || material.isAir()) {
                return false;
            }
            if (matches(material)) {
                return true;
            }
            return material.isSolid() && !UNSAFE_BUILD_BLOCKS.contains(material);
        }

        /**
         * Returns the canonical default survival material for this role.
         */
        public Material defaultFallbackMaterial() {
            return switch (this) {
                case FLOOR -> Material.COBBLESTONE;
                case WALL -> Material.OAK_PLANKS;
                case CORNER -> Material.OAK_LOG;
                case ROOF -> Material.OAK_PLANKS;
                case ACCENT -> Material.GLASS;
            };
        }

        /**
         * Finds the first inventory slot containing a block suitable for this role (preferring exact role matches).
         * Returns {@code -1} when no suitable block exists in {@code inventory}.
         */
        public int findMatchingInventorySlot(PlayerInventory inventory) {
            if (inventory == null) {
                return -1;
            }
            int size = inventory.getSize();
            int limit = size > 0 ? Math.min(36, size) : 36;
            int fallbackSlot = -1;

            for (int slot = 0; slot < limit; slot++) {
                ItemStack stack = inventory.getItem(slot);
                if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
                    continue;
                }
                Material mat = stack.getType();
                if (matches(mat)) {
                    return slot;
                }
                if (fallbackSlot < 0 && isAcceptableForBuild(mat)) {
                    fallbackSlot = slot;
                }
            }
            if (fallbackSlot >= 0) {
                return fallbackSlot;
            }

            ItemStack[] storage = inventory.getStorageContents();
            if (storage != null) {
                for (int slot = 0; slot < storage.length; slot++) {
                    ItemStack stack = storage[slot];
                    if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
                        continue;
                    }
                    Material mat = stack.getType();
                    if (matches(mat)) {
                        return slot;
                    }
                    if (fallbackSlot < 0 && isAcceptableForBuild(mat)) {
                        fallbackSlot = slot;
                    }
                }
            }
            return fallbackSlot;
        }

        /**
         * Returns {@code true} if the bot already owns a matching block OR owns logs that can be crafted into planks.
         */
        public boolean canSatisfyWithInventoryOrLogs(PlayerInventory inventory) {
            if (inventory == null) {
                return false;
            }
            if (findMatchingInventorySlot(inventory) >= 0) {
                return true;
            }
            int size = inventory.getSize();
            int limit = size > 0 ? Math.min(36, size) : 36;
            for (int slot = 0; slot < limit; slot++) {
                if (isCraftableLog(inventory.getItem(slot))) {
                    return true;
                }
            }
            ItemStack[] storage = inventory.getStorageContents();
            if (storage != null) {
                for (ItemStack stack : storage) {
                    if (isCraftableLog(stack)) {
                        return true;
                    }
                }
            }
            return false;
        }

        private static boolean isCraftableLog(ItemStack stack) {
            if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
                return false;
            }
            String name = stack.getType().name();
            return name.endsWith("_LOG") || name.endsWith("_WOOD")
                    || name.endsWith("_STEM") || name.endsWith("_HYPHAE");
        }
    }

    /**
     * Single voxel requirement relative to a structure's anchor block.
     */
    public record BlockRequirement(int dx, int dy, int dz, MaterialRole role) {
        public BlockRequirement {
            role = (role != null) ? role : MaterialRole.WALL;
        }
    }

    private final String id;
    private final String displayName;
    private final List<BlockRequirement> blocks;
    private final Map<MaterialRole, Integer> requiredCounts;
    private final int minDx;
    private final int maxDx;
    private final int minDy;
    private final int maxDy;
    private final int minDz;
    private final int maxDz;

    public StructureBlueprint(String id, String displayName, List<BlockRequirement> blocks) {
        this.id = (id != null && !id.isBlank()) ? id.trim() : "custom";
        this.displayName = (displayName != null && !displayName.isBlank()) ? displayName.trim() : this.id;

        List<BlockRequirement> sorted = new ArrayList<>(blocks != null ? blocks.size() : 0);
        if (blocks != null) {
            for (BlockRequirement req : blocks) {
                if (req != null) {
                    sorted.add(req);
                }
            }
        }
        sorted.sort(Comparator.comparingInt(BlockRequirement::dy)
                .thenComparingInt(BlockRequirement::dz)
                .thenComparingInt(BlockRequirement::dx));
        this.blocks = Collections.unmodifiableList(sorted);

        EnumMap<MaterialRole, Integer> counts = new EnumMap<>(MaterialRole.class);
        int loX = Integer.MAX_VALUE;
        int hiX = Integer.MIN_VALUE;
        int loY = Integer.MAX_VALUE;
        int hiY = Integer.MIN_VALUE;
        int loZ = Integer.MAX_VALUE;
        int hiZ = Integer.MIN_VALUE;

        for (BlockRequirement req : this.blocks) {
            counts.merge(req.role(), 1, Integer::sum);
            loX = Math.min(loX, req.dx());
            hiX = Math.max(hiX, req.dx());
            loY = Math.min(loY, req.dy());
            hiY = Math.max(hiY, req.dy());
            loZ = Math.min(loZ, req.dz());
            hiZ = Math.max(hiZ, req.dz());
        }
        this.requiredCounts = Collections.unmodifiableMap(counts);

        if (this.blocks.isEmpty()) {
            this.minDx = 0;
            this.maxDx = -1;
            this.minDy = 0;
            this.maxDy = -1;
            this.minDz = 0;
            this.maxDz = -1;
        } else {
            this.minDx = loX;
            this.maxDx = hiX;
            this.minDy = loY;
            this.maxDy = hiY;
            this.minDz = loZ;
            this.maxDz = hiZ;
        }
    }

    public String getId() {
        return id;
    }

    public String getDisplayName() {
        return displayName;
    }

    public List<BlockRequirement> blocks() {
        return blocks;
    }

    public Map<MaterialRole, Integer> requiredMaterialCounts() {
        return requiredCounts;
    }

    public boolean containsRelative(int dx, int dy, int dz) {
        if (blocks.isEmpty()) {
            return false;
        }
        return dx >= minDx && dx <= maxDx
                && dy >= minDy && dy <= maxDy
                && dz >= minDz && dz <= maxDz;
    }

    public int getMinDx() { return minDx; }
    public int getMaxDx() { return maxDx; }
    public int getMinDy() { return minDy; }
    public int getMaxDy() { return maxDy; }
    public int getMinDz() { return minDz; }
    public int getMaxDz() { return maxDz; }

    /**
     * Compact 3x3 survival shelter with floor, corner pillars, 1x2 front entrance, window accent, and roof.
     */
    public static StructureBlueprint tinyShelter() {
        List<BlockRequirement> list = new ArrayList<>();
        // Floor (dy = 0)
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                list.add(new BlockRequirement(dx, 0, dz, MaterialRole.FLOOR));
            }
        }
        // Walls & Corners (dy = 1..2), leaving front entrance at (0, 1..2, 1) open
        for (int dy = 1; dy <= 2; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (Math.abs(dx) < 1 && Math.abs(dz) < 1) {
                        continue; // interior air
                    }
                    if (dx == 0 && dz == 1) {
                        continue; // doorway
                    }
                    MaterialRole role;
                    if (Math.abs(dx) == 1 && Math.abs(dz) == 1) {
                        role = MaterialRole.CORNER;
                    } else if (dy == 2 && dx == 0 && dz == -1) {
                        role = MaterialRole.ACCENT;
                    } else {
                        role = MaterialRole.WALL;
                    }
                    list.add(new BlockRequirement(dx, dy, dz, role));
                }
            }
        }
        // Roof (dy = 3)
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                list.add(new BlockRequirement(dx, 3, dz, MaterialRole.ROOF));
            }
        }
        return new StructureBlueprint("tiny_shelter", "Tiny Shelter", list);
    }

    /**
     * 5x5 wooden survival cabin with floor, log corners, walls, windows, doorway, and roof.
     */
    public static StructureBlueprint woodenCabin() {
        return buildBoxBlueprint("wooden_cabin", "Wooden Cabin", 2, 3);
    }

    /**
     * 5x5 fortified stone outpost with floor, corner pillars, arrow-slit windows, doorway, and roof.
     */
    public static StructureBlueprint stoneOutpost() {
        return buildBoxBlueprint("stone_outpost", "Stone Outpost", 2, 3);
    }

    /**
     * Resolves a blueprint by explicit {@code blueprintId} or falls back to an appropriate blueprint for {@code goalType}.
     */
    public static StructureBlueprint forGoal(GoalType goalType, String blueprintId) {
        if (blueprintId != null && !blueprintId.isBlank()) {
            String normalized = blueprintId.trim()
                    .toLowerCase(Locale.ROOT)
                    .replace('-', '_')
                    .replace(' ', '_');
            switch (normalized) {
                case "tiny_shelter", "shelter", "hut" -> {
                    return tinyShelter();
                }
                case "wooden_cabin", "cabin", "house" -> {
                    return woodenCabin();
                }
                case "stone_outpost", "outpost", "tower" -> {
                    return stoneOutpost();
                }
                default -> {
                    // fall through to GoalType resolution
                }
            }
        }
        if (goalType == GoalType.BUILD_HOUSE) {
            return woodenCabin();
        }
        return tinyShelter();
    }

    private static StructureBlueprint buildBoxBlueprint(String id, String name, int halfSize, int wallTopDy) {
        List<BlockRequirement> list = new ArrayList<>();
        for (int dx = -halfSize; dx <= halfSize; dx++) {
            for (int dz = -halfSize; dz <= halfSize; dz++) {
                list.add(new BlockRequirement(dx, 0, dz, MaterialRole.FLOOR));
            }
        }
        for (int dy = 1; dy <= wallTopDy; dy++) {
            for (int dx = -halfSize; dx <= halfSize; dx++) {
                for (int dz = -halfSize; dz <= halfSize; dz++) {
                    boolean onPerimeter = Math.abs(dx) == halfSize || Math.abs(dz) == halfSize;
                    if (!onPerimeter) {
                        continue;
                    }
                    if (dx == 0 && dz == halfSize && dy <= 2) {
                        continue; // 1x2 front doorway
                    }
                    boolean isCorner = Math.abs(dx) == halfSize && Math.abs(dz) == halfSize;
                    boolean isWindow = dy == 2 && ((dx == 0 && dz == -halfSize) || (dz == 0 && Math.abs(dx) == halfSize));
                    MaterialRole role = isCorner ? MaterialRole.CORNER : (isWindow ? MaterialRole.ACCENT : MaterialRole.WALL);
                    list.add(new BlockRequirement(dx, dy, dz, role));
                }
            }
        }
        int roofDy = wallTopDy + 1;
        for (int dx = -halfSize; dx <= halfSize; dx++) {
            for (int dz = -halfSize; dz <= halfSize; dz++) {
                list.add(new BlockRequirement(dx, roofDy, dz, MaterialRole.ROOF));
            }
        }
        return new StructureBlueprint(id, name, list);
    }
}
