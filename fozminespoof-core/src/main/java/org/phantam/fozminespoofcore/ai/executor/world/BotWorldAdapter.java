package org.phantam.fozminespoofcore.ai.executor.world;

import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sheep;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.util.Vector;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;

/**
 * Version-independent world/entity adapter isolating Bukkit API side-effects
 * for cross-version safety and deterministic unit testing.
 */
public interface BotWorldAdapter {

    Location getLocation(Player bot);

    void teleportAndRotate(Player bot, Location destination);

    void setRotation(Player bot, float yaw, float pitch);

    void setVelocity(Player bot, Vector velocity);

    Vector getVelocity(Player bot);

    void setSprinting(Player bot, boolean sprinting);

    void setSneaking(Player bot, boolean sneaking);

    void swingMainHand(Player bot);

    default boolean isChunkLoaded(World world, int chunkX, int chunkZ) {
        return world != null && world.isChunkLoaded(chunkX, chunkZ);
    }

    boolean isSolidBlock(World world, int x, int y, int z);

    boolean isPassableBlock(World world, int x, int y, int z);

    boolean isWater(World world, int x, int y, int z);

    boolean isHazardBlock(World world, int x, int y, int z);

    boolean hasSolidGroundBelow(Location loc);

    boolean breakBlock(Player bot, Block block);

    void playBlockHitEffect(Player bot, Block block);

    List<Entity> getNearbyEntities(Player bot, double radiusX, double radiusY, double radiusZ);

    Entity findEntity(Player bot, String targetIdentifier, double radius);

    void attackEntity(Player bot, Entity target, boolean applyDamage);

    boolean tryConsumeHeldFood(Player bot);

    void playEatAnimationTick(Player bot);

    void sendChat(Player bot, String message);

    boolean performCommand(Player bot, String commandWithoutLeadingSlash);

    boolean isBotAliveAndOnline(Player bot);

    String getWorldName(Player bot);

    double getHealthRatio(Player bot);

    int getFoodLevel(Player bot);

    /**
     * Returns the {@link Material} at {@code (x, y, z)} if the chunk is loaded and within world height,
     * or {@code null} when unloaded or out of bounds.
     */
    default Material getBlockType(World world, int x, int y, int z) {
        if (world == null || y < world.getMinHeight() || y >= world.getMaxHeight()) {
            return null;
        }
        if (!isChunkLoaded(world, x >> 4, z >> 4)) {
            return null;
        }
        return world.getBlockAt(x, y, z).getType();
    }

    /**
     * Places {@code material} at {@code (x, y, z)} strictly consuming 1 matching item from the bot's
     * own inventory (never spawning free items), firing {@link BlockPlaceEvent} when a server is active.
     */
    default boolean placeBlock(Player bot, int x, int y, int z, Material material) {
        if (bot == null || material == null || !material.isBlock() || material.isAir()) {
            return false;
        }
        Location loc = getLocation(bot);
        World world = (loc != null && loc.getWorld() != null) ? loc.getWorld() : bot.getWorld();
        if (world == null || y < world.getMinHeight() || y >= world.getMaxHeight()) {
            return false;
        }
        if (!isChunkLoaded(world, x >> 4, z >> 4)) {
            return false;
        }
        Block target = world.getBlockAt(x, y, z);
        if (target == null) {
            return false;
        }
        Material existing = target.getType();
        if (existing != null && !existing.isAir() && !target.isPassable()
                && existing != Material.WATER && existing != Material.LAVA) {
            return false;
        }
        PlayerInventory inv = bot.getInventory();
        if (inv == null) {
            return false;
        }
        int foundSlot = -1;
        ItemStack foundStack = null;
        int limit = inv.getSize() > 0 ? Math.min(36, inv.getSize()) : 36;
        for (int slot = 0; slot < limit; slot++) {
            ItemStack stack = inv.getItem(slot);
            if (stack != null && stack.getType() == material && stack.getAmount() > 0) {
                foundSlot = slot;
                foundStack = stack;
                break;
            }
        }
        if (foundSlot < 0 || foundStack == null) {
            return false;
        }

        if (Bukkit.getServer() != null && Bukkit.getPluginManager() != null) {
            BlockState previousState = target.getState();
            Block against = (y > world.getMinHeight()) ? world.getBlockAt(x, y - 1, z) : target;
            BlockPlaceEvent event = new BlockPlaceEvent(
                    target, previousState, against, foundStack, bot, true, EquipmentSlot.HAND);
            Bukkit.getPluginManager().callEvent(event);
            if (event.isCancelled()) {
                return false;
            }
        }

        int currentAmount = foundStack.getAmount();
        if (currentAmount <= 1) {
            inv.setItem(foundSlot, null);
        } else {
            foundStack.setAmount(currentAmount - 1);
        }

        target.setType(material, true);
        swingMainHand(bot);
        try {
            Sound placeSound = target.getBlockData() != null && target.getBlockData().getSoundGroup() != null
                    ? target.getBlockData().getSoundGroup().getPlaceSound()
                    : Sound.BLOCK_STONE_PLACE;
            world.playSound(target.getLocation(), placeSound, 0.8f, 1.0f);
        } catch (Throwable ignored) {
            // Safe no-op in mocked environments without full Registry/BlockData
        }
        return true;
    }

    /**
     * Collects nearby ground {@link Item} drops within {@code radius} into the bot's own inventory.
     * Returns the total item count picked up.
     */
    default int collectNearbyDrops(Player bot, double radius) {
        if (bot == null || !Double.isFinite(radius) || radius <= 0.0) {
            return 0;
        }
        if (Bukkit.getServer() != null && !Bukkit.isPrimaryThread()) {
            return 0;
        }
        PlayerInventory inv = bot.getInventory();
        if (inv == null) {
            return 0;
        }
        int collected = 0;
        List<Entity> nearby = getNearbyEntities(bot, radius, radius, radius);
        if (nearby == null || nearby.isEmpty()) {
            return 0;
        }
        for (Entity entity : nearby) {
            if (!(entity instanceof Item itemEntity) || !itemEntity.isValid()) {
                continue;
            }
            ItemStack stack = itemEntity.getItemStack();
            if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
                continue;
            }
            Map<Integer, ItemStack> leftover = inv.addItem(stack.clone());
            int remaining = (leftover == null || leftover.isEmpty())
                    ? 0
                    : leftover.values().stream()
                            .filter(Objects::nonNull)
                            .mapToInt(ItemStack::getAmount)
                            .sum();
            int picked = Math.max(0, stack.getAmount() - remaining);
            if (picked > 0) {
                collected += picked;
                if (remaining <= 0) {
                    itemEntity.remove();
                } else {
                    ItemStack updated = stack.clone();
                    updated.setAmount(remaining);
                    itemEntity.setItemStack(updated);
                }
            }
        }
        return collected;
    }

    /**
     * Applies fall damage cleanly to {@code bot} when {@code damage > 0}.
     */
    default void applyFallDamage(Player bot, double damage) {
        if (bot != null && Double.isFinite(damage) && damage > 0.0) {
            bot.damage(damage);
        }
    }

    /**
     * Converts {@code *_LOG} (or {@code *_WOOD}/{@code *_STEM}) items already in {@code bot}'s
     * inventory at a strict 1:4 ratio into matching {@code *_PLANKS}. Never spawns free items.
     */
    default boolean craftPlanksFromLogs(Player bot, int targetPlanks) {
        if (bot == null || targetPlanks <= 0) {
            return false;
        }
        PlayerInventory inv = bot.getInventory();
        if (inv == null) {
            return false;
        }
        int logsRemainingToConvert = (targetPlanks + 3) / 4;
        int craftedPlanks = 0;
        int limit = inv.getSize() > 0 ? Math.min(36, inv.getSize()) : 36;

        for (int slot = 0; slot < limit && logsRemainingToConvert > 0; slot++) {
            ItemStack stack = inv.getItem(slot);
            if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
                continue;
            }
            Material planksMat = resolveMatchingPlanks(stack.getType());
            if (planksMat == null) {
                continue;
            }
            int available = stack.getAmount();
            int consume = Math.min(available, logsRemainingToConvert);
            if (consume <= 0) {
                continue;
            }
            if (consume >= available) {
                inv.setItem(slot, null);
            } else {
                stack.setAmount(available - consume);
            }
            inv.addItem(new ItemStack(planksMat, consume * 4));
            logsRemainingToConvert -= consume;
            craftedPlanks += consume * 4;
        }
        return craftedPlanks > 0;
    }

    /**
     * Shears an adult unsheared {@link Sheep} strictly using {@link Material#SHEARS} already present in
     * {@code bot}'s inventory. Drops 1..3 matching {@code <COLOR>_WOOL}, increments shears damage by 1
     * (removing if broken), swings hand, and plays {@link Sound#ENTITY_SHEEP_SHEAR}.
     */
    default boolean shearEntity(Player bot, Entity target) {
        if (bot == null || !(target instanceof Sheep sheep)
                || !sheep.isValid() || sheep.isDead() || sheep.isSheared() || !sheep.isAdult()) {
            return false;
        }
        Location botLoc = getLocation(bot);
        Location sheepLoc = sheep.getLocation();
        World botWorld = (botLoc != null && botLoc.getWorld() != null) ? botLoc.getWorld() : bot.getWorld();
        World sheepWorld = (sheepLoc != null && sheepLoc.getWorld() != null) ? sheepLoc.getWorld() : sheep.getWorld();
        if (botWorld != null && sheepWorld != null && !botWorld.equals(sheepWorld)) {
            return false;
        }

        PlayerInventory inv = bot.getInventory();
        if (inv == null) {
            return false;
        }
        int limit = inv.getSize() > 0 ? Math.min(36, inv.getSize()) : 36;
        int heldSlot = (inv.getHeldItemSlot() >= 0 && inv.getHeldItemSlot() < 9) ? inv.getHeldItemSlot() : 0;

        int shearsSlot = -1;
        ItemStack heldCandidate = inv.getItem(heldSlot);
        if (heldCandidate != null && heldCandidate.getType() == Material.SHEARS && heldCandidate.getAmount() > 0) {
            shearsSlot = heldSlot;
        } else {
            for (int slot = 0; slot < limit; slot++) {
                ItemStack stack = inv.getItem(slot);
                if (stack != null && stack.getType() == Material.SHEARS && stack.getAmount() > 0) {
                    shearsSlot = slot;
                    break;
                }
            }
        }
        if (shearsSlot < 0) {
            return false;
        }

        ItemStack shears = inv.getItem(shearsSlot);
        if (shears == null || shears.getType() != Material.SHEARS || shears.getAmount() <= 0) {
            return false;
        }

        int activeSlot = shearsSlot;
        if (shearsSlot >= 9) {
            ItemStack displaced = inv.getItem(heldSlot);
            inv.setItem(heldSlot, shears);
            inv.setItem(shearsSlot, displaced);
            activeSlot = heldSlot;
        }
        if (activeSlot != heldSlot) {
            inv.setHeldItemSlot(activeSlot);
        }

        sheep.setSheared(true);
        DyeColor color = sheep.getColor();
        Material woolMat = (color != null) ? Material.matchMaterial(color.name() + "_WOOL") : null;
        if (woolMat == null) {
            woolMat = Material.WHITE_WOOL;
        }
        int dropCount = 1 + ThreadLocalRandom.current().nextInt(3);
        World dropWorld = (sheepLoc != null && sheepLoc.getWorld() != null) ? sheepLoc.getWorld() : sheepWorld;
        if (dropWorld != null && sheepLoc != null) {
            dropWorld.dropItemNaturally(sheepLoc, new ItemStack(woolMat, dropCount));
        }

        try {
            ItemMeta meta = shears.getItemMeta();
            if (meta instanceof Damageable damageable) {
                int nextDamage = damageable.getDamage() + 1;
                int maxDurability = Material.SHEARS.getMaxDurability();
                if (maxDurability > 0 && nextDamage >= maxDurability) {
                    inv.setItem(activeSlot, null);
                    if (dropWorld != null) {
                        Location soundLoc = (botLoc != null && dropWorld.equals(botLoc.getWorld())) ? botLoc : sheepLoc;
                        if (soundLoc != null) {
                            dropWorld.playSound(soundLoc, Sound.ENTITY_ITEM_BREAK, 0.8f, 1.0f);
                        }
                    }
                } else {
                    damageable.setDamage(nextDamage);
                    shears.setItemMeta(meta);
                }
            }
        } catch (Throwable ignored) {
            // Safe no-op in mocked environments without full ItemFactory
        }

        swingMainHand(bot);
        try {
            if (dropWorld != null && sheepLoc != null) {
                dropWorld.playSound(sheepLoc, Sound.ENTITY_SHEEP_SHEAR, 1.0f, 1.0f);
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    /**
     * Scans loaded chunks outward from {@code bot}'s location within {@code hRadius} and {@code vRadius}
     * for the nearest block whose {@link Material} satisfies {@code matcher}. Never loads unloaded chunks.
     */
    default Block findNearestBlock(Player bot, int hRadius, int vRadius, Predicate<Material> matcher) {
        if (bot == null || matcher == null || hRadius < 0 || vRadius < 0) {
            return null;
        }
        Location origin = getLocation(bot);
        World world = (origin != null && origin.getWorld() != null) ? origin.getWorld() : bot.getWorld();
        if (origin == null || world == null) {
            return null;
        }
        int minY = world.getMinHeight();
        int maxY = world.getMaxHeight() - 1;
        if (maxY < minY) {
            return null;
        }

        int baseX = origin.getBlockX();
        int baseY = origin.getBlockY();
        int baseZ = origin.getBlockZ();

        Block bestBlock = null;
        double bestDistSq = Double.MAX_VALUE;

        for (int r = 0; r <= hRadius; r++) {
            if (bestBlock != null && (r * r) >= bestDistSq) {
                break;
            }
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.abs(dx) != r && Math.abs(dz) != r) {
                        continue;
                    }
                    int wx = baseX + dx;
                    int wz = baseZ + dz;
                    if (!isChunkLoaded(world, wx >> 4, wz >> 4)) {
                        continue;
                    }
                    for (int dyStep = 0; dyStep <= vRadius; dyStep++) {
                        for (int sign = 0; sign < (dyStep == 0 ? 1 : 2); sign++) {
                            int dy = (sign == 0) ? dyStep : -dyStep;
                            int wy = baseY + dy;
                            if (wy < minY || wy > maxY) {
                                continue;
                            }
                            double distSq = (dx * dx) + (dy * dy) + (dz * dz);
                            if (distSq >= bestDistSq) {
                                continue;
                            }
                            Material mat = getBlockType(world, wx, wy, wz);
                            if (mat != null && matcher.test(mat)) {
                                Block candidate = world.getBlockAt(wx, wy, wz);
                                if (candidate != null) {
                                    bestDistSq = distSq;
                                    bestBlock = candidate;
                                }
                            }
                        }
                    }
                }
            }
        }
        return bestBlock;
    }

    private static Material resolveMatchingPlanks(Material logMaterial) {
        if (logMaterial == null) {
            return null;
        }
        String name = logMaterial.name();
        if (name.startsWith("STRIPPED_")) {
            name = name.substring("STRIPPED_".length());
        }
        String prefix = null;
        if (name.endsWith("_LOG")) {
            prefix = name.substring(0, name.length() - "_LOG".length());
        } else if (name.endsWith("_WOOD")) {
            prefix = name.substring(0, name.length() - "_WOOD".length());
        } else if (name.endsWith("_STEM")) {
            prefix = name.substring(0, name.length() - "_STEM".length());
        } else if (name.endsWith("_HYPHAE")) {
            prefix = name.substring(0, name.length() - "_HYPHAE".length());
        }
        if (prefix == null || prefix.isEmpty()) {
            return null;
        }
        return Material.matchMaterial(prefix + "_PLANKS");
    }
}
