package org.phantam.fozminespoofcore.ai.executor.world;

import org.bukkit.Effect;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.entity.Chicken;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Ghast;
import org.bukkit.entity.Hoglin;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Phantom;
import org.bukkit.entity.Pig;
import org.bukkit.entity.Player;
import org.bukkit.entity.Rabbit;
import org.bukkit.entity.Sheep;
import org.bukkit.entity.Slime;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.util.Vector;
import org.phantam.fozminespoofcore.ai.executor.equipment.EquipmentScorer;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Default Paper/Bukkit 1.19.4+ implementation of {@link BotWorldAdapter}.
 * All block lookups verify {@link #isChunkLoaded(World, int, int)} first to guarantee
 * zero synchronous chunk loading.
 */
public class BukkitBotWorldAdapter implements BotWorldAdapter {

    @Override
    public Location getLocation(Player bot) {
        return bot != null ? bot.getLocation() : null;
    }

    @Override
    public void teleportAndRotate(Player bot, Location destination) {
        if (bot != null && destination != null) {
            bot.teleport(destination);
        }
    }

    @Override
    public void setRotation(Player bot, float yaw, float pitch) {
        if (bot != null) {
            bot.setRotation(yaw, pitch);
        }
    }

    @Override
    public void setVelocity(Player bot, Vector velocity) {
        if (bot != null && velocity != null) {
            bot.setVelocity(velocity);
        }
    }

    @Override
    public Vector getVelocity(Player bot) {
        return bot != null ? bot.getVelocity() : new Vector();
    }

    @Override
    public void setSprinting(Player bot, boolean sprinting) {
        if (bot != null) {
            bot.setSprinting(sprinting);
        }
    }

    @Override
    public void setSneaking(Player bot, boolean sneaking) {
        if (bot != null) {
            bot.setSneaking(sneaking);
        }
    }

    @Override
    public void swingMainHand(Player bot) {
        if (bot != null) {
            bot.swingMainHand();
        }
    }

    @Override
    public boolean isChunkLoaded(World world, int chunkX, int chunkZ) {
        if (world == null) {
            return false;
        }
        try {
            return world.isChunkLoaded(chunkX, chunkZ);
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public boolean isSolidBlock(World world, int x, int y, int z) {
        if (world == null || y < world.getMinHeight() || y >= world.getMaxHeight()) {
            return false;
        }
        if (!isChunkLoaded(world, x >> 4, z >> 4)) {
            return false;
        }
        Material type = world.getBlockAt(x, y, z).getType();
        return type.isSolid();
    }

    @Override
    public boolean isPassableBlock(World world, int x, int y, int z) {
        if (world == null || y < world.getMinHeight() || y >= world.getMaxHeight()) {
            return true;
        }
        if (!isChunkLoaded(world, x >> 4, z >> 4)) {
            return false;
        }
        Block block = world.getBlockAt(x, y, z);
        return block.isPassable() && !isHazardBlock(world, x, y, z);
    }

    @Override
    public boolean isWater(World world, int x, int y, int z) {
        if (world == null || y < world.getMinHeight() || y >= world.getMaxHeight()) {
            return false;
        }
        if (!isChunkLoaded(world, x >> 4, z >> 4)) {
            return false;
        }
        Material type = world.getBlockAt(x, y, z).getType();
        return type == Material.WATER;
    }

    @Override
    public boolean isHazardBlock(World world, int x, int y, int z) {
        if (world == null || y < world.getMinHeight() || y >= world.getMaxHeight()) {
            return false;
        }
        if (!isChunkLoaded(world, x >> 4, z >> 4)) {
            return false;
        }
        Material type = world.getBlockAt(x, y, z).getType();
        return type == Material.LAVA
                || type == Material.FIRE
                || type == Material.SOUL_FIRE
                || type == Material.MAGMA_BLOCK
                || type == Material.CAMPFIRE
                || type == Material.SOUL_CAMPFIRE
                || type == Material.CACTUS
                || type == Material.SWEET_BERRY_BUSH
                || type == Material.WITHER_ROSE;
    }

    @Override
    public boolean hasSolidGroundBelow(Location loc) {
        if (loc == null || loc.getWorld() == null) {
            return false;
        }
        World world = loc.getWorld();
        int bx = loc.getBlockX();
        int bz = loc.getBlockZ();
        if (!isChunkLoaded(world, bx >> 4, bz >> 4)) {
            return false;
        }
        int startY = Math.min(world.getMaxHeight() - 1, loc.getBlockY());
        int minY = world.getMinHeight();
        for (int y = startY; y >= minY; y--) {
            Material type = world.getBlockAt(bx, y, bz).getType();
            if (type.isSolid()) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean breakBlock(Player bot, Block block) {
        if (bot == null || block == null) {
            return false;
        }
        bot.swingMainHand();
        return bot.breakBlock(block);
    }

    @Override
    public void playBlockHitEffect(Player bot, Block block) {
        if (bot == null || block == null) {
            return;
        }
        bot.swingMainHand();
        World world = block.getWorld();
        if (world != null) {
            world.playEffect(block.getLocation(), Effect.STEP_SOUND, block.getType());
        }
    }

    @Override
    public List<Entity> getNearbyEntities(Player bot, double radiusX, double radiusY, double radiusZ) {
        if (bot == null) {
            return List.of();
        }
        return bot.getNearbyEntities(radiusX, radiusY, radiusZ);
    }

    @Override
    public Entity findEntity(Player bot, String targetIdentifier, double radius) {
        if (bot == null || targetIdentifier == null || targetIdentifier.isBlank()
                || !Double.isFinite(radius) || radius <= 0.0) {
            return null;
        }
        Location origin = bot.getLocation();
        if (origin == null || origin.getWorld() == null) {
            return null;
        }

        String trimmed = targetIdentifier.trim();
        String selector = trimmed.toLowerCase(Locale.ROOT);
        UUID parsedUuid = null;
        try {
            parsedUuid = UUID.fromString(trimmed);
        } catch (IllegalArgumentException ignored) {
        }

        List<Entity> nearby = bot.getNearbyEntities(radius, radius, radius);
        if (nearby == null || nearby.isEmpty()) {
            return null;
        }

        Entity best = null;
        double bestScore = Double.MAX_VALUE;
        for (Entity entity : nearby) {
            if (entity == null || entity.getUniqueId().equals(bot.getUniqueId())) {
                continue;
            }
            if (!entity.isValid() || entity.isDead()) {
                continue;
            }
            Location entityLoc = entity.getLocation();
            if (entityLoc == null || entityLoc.getWorld() == null
                    || !entityLoc.getWorld().equals(origin.getWorld())) {
                continue;
            }

            if (parsedUuid != null && parsedUuid.equals(entity.getUniqueId())) {
                return entity;
            }

            double distSq = origin.distanceSquared(entityLoc);
            double matchPenalty = -1.0;

            switch (selector) {
                case "@player", "@mortal_player" -> {
                    if (entity instanceof Player player && isMortalOnlinePlayer(player)) {
                        matchPenalty = 0.0;
                    }
                }
                case "@sheep", "sheep" -> {
                    if (entity instanceof Sheep sheep) {
                        if (!sheep.isSheared() && sheep.isAdult()) {
                            matchPenalty = 0.0;
                        } else if (!sheep.isSheared()) {
                            matchPenalty = 10_000.0;
                        } else {
                            matchPenalty = 1_000_000.0;
                        }
                    }
                }
                case "@animal" -> {
                    if (entity instanceof Sheep || entity instanceof Cow || entity instanceof Pig
                            || entity instanceof Chicken || entity instanceof Rabbit) {
                        matchPenalty = 0.0;
                    }
                }
                case "@hostile" -> {
                    if (entity instanceof Monster || entity instanceof Slime || entity instanceof Phantom
                            || entity instanceof Ghast || entity instanceof Hoglin) {
                        matchPenalty = 0.0;
                    }
                }
                default -> {
                    String entityName = entity.getName();
                    String typeName = entity.getType() != null ? entity.getType().name() : null;
                    boolean exactNameMatch = entityName != null && trimmed.equalsIgnoreCase(entityName);
                    boolean typeMatch = typeName != null && trimmed.equalsIgnoreCase(typeName)
                            && (!(entity instanceof Player player) || isMortalOnlinePlayer(player));
                    if (exactNameMatch || typeMatch) {
                        matchPenalty = 0.0;
                    }
                }
            }

            if (matchPenalty >= 0.0) {
                double score = matchPenalty + distSq;
                if (score < bestScore) {
                    bestScore = score;
                    best = entity;
                }
            }
        }
        return best;
    }

    private static boolean isMortalOnlinePlayer(Player player) {
        if (player == null || !player.isOnline() || player.isInvulnerable()) {
            return false;
        }
        GameMode mode = player.getGameMode();
        return mode != GameMode.CREATIVE && mode != GameMode.SPECTATOR;
    }

    @Override
    public void attackEntity(Player bot, Entity target, boolean applyDamage) {
        if (bot == null || target == null) {
            return;
        }
        bot.swingMainHand();
        if (applyDamage && target.isValid()) {
            bot.attack(target);
        }
    }

    @Override
    public boolean tryConsumeHeldFood(Player bot) {
        if (bot == null) {
            return false;
        }
        PlayerInventory inv = bot.getInventory();
        ItemStack foodItem = null;
        boolean fromOffhand = false;
        if (inv != null) {
            ItemStack main = inv.getItemInMainHand();
            if (EquipmentScorer.isPresent(main) && EquipmentScorer.isSafeEdible(main.getType()) && main.getAmount() > 0) {
                foodItem = main;
            } else {
                ItemStack offhand = inv.getItemInOffHand();
                if (EquipmentScorer.isPresent(offhand) && EquipmentScorer.isSafeEdible(offhand.getType())
                        && offhand.getAmount() > 0) {
                    foodItem = offhand;
                    fromOffhand = true;
                }
            }
        }
        if (foodItem == null) {
            return false;
        }

        int nextAmount = foodItem.getAmount() - 1;
        foodItem.setAmount(Math.max(0, nextAmount));
        if (nextAmount <= 0 && inv != null) {
            if (fromOffhand) {
                inv.setItemInOffHand(null);
            } else {
                inv.setItemInMainHand(null);
                inv.setItem(inv.getHeldItemSlot(), null);
            }
        }

        int nextFood = Math.min(20, bot.getFoodLevel() + 6);
        bot.setFoodLevel(nextFood);
        bot.setSaturation(Math.min(20.0f, bot.getSaturation() + 4.0f));

        AttributeInstance attr = bot.getAttribute(Attribute.GENERIC_MAX_HEALTH);
        double maxHealth = (attr != null && attr.getValue() > 0.0) ? attr.getValue() : 20.0;
        double currentHealth = bot.getHealth();
        if (currentHealth > 0.0 && currentHealth < maxHealth) {
            bot.setHealth(Math.min(maxHealth, currentHealth + 2.0));
        }

        if (bot.getWorld() != null) {
            bot.getWorld().playSound(bot.getLocation(), Sound.ENTITY_PLAYER_BURP, 0.7f, 1.0f);
        }
        return true;
    }

    @Override
    public void playEatAnimationTick(Player bot) {
        if (bot != null && bot.getWorld() != null) {
            bot.getWorld().playSound(bot.getLocation(), Sound.ENTITY_GENERIC_EAT, 0.5f, 1.0f);
        }
    }

    @Override
    public void sendChat(Player bot, String message) {
        if (bot != null && message != null && !message.isEmpty()) {
            bot.chat(message);
        }
    }

    @Override
    public boolean performCommand(Player bot, String commandWithoutLeadingSlash) {
        if (bot == null || commandWithoutLeadingSlash == null || commandWithoutLeadingSlash.isBlank()) {
            return false;
        }
        return bot.performCommand(commandWithoutLeadingSlash);
    }

    @Override
    public boolean isBotAliveAndOnline(Player bot) {
        return bot != null && bot.isOnline() && !bot.isDead();
    }

    @Override
    public String getWorldName(Player bot) {
        return (bot != null && bot.getWorld() != null) ? bot.getWorld().getName() : "";
    }

    @Override
    public double getHealthRatio(Player bot) {
        if (bot == null) {
            return 1.0;
        }
        AttributeInstance attr = bot.getAttribute(Attribute.GENERIC_MAX_HEALTH);
        double max = (attr != null && attr.getValue() > 0.0) ? attr.getValue() : 20.0;
        return Math.max(0.0, Math.min(1.0, bot.getHealth() / max));
    }

    @Override
    public int getFoodLevel(Player bot) {
        return bot != null ? bot.getFoodLevel() : 20;
    }

    @Override
    public Material getBlockType(World world, int x, int y, int z) {
        return BotWorldAdapter.super.getBlockType(world, x, y, z);
    }

    @Override
    public boolean placeBlock(Player bot, int x, int y, int z, Material material) {
        return BotWorldAdapter.super.placeBlock(bot, x, y, z, material);
    }

    @Override
    public int collectNearbyDrops(Player bot, double radius) {
        return BotWorldAdapter.super.collectNearbyDrops(bot, radius);
    }

    @Override
    public void applyFallDamage(Player bot, double damage) {
        BotWorldAdapter.super.applyFallDamage(bot, damage);
    }

    @Override
    public boolean craftPlanksFromLogs(Player bot, int targetPlanks) {
        return BotWorldAdapter.super.craftPlanksFromLogs(bot, targetPlanks);
    }

    @Override
    public boolean shearEntity(Player bot, Entity target) {
        return BotWorldAdapter.super.shearEntity(bot, target);
    }

    @Override
    public Block findNearestBlock(Player bot, int hRadius, int vRadius, Predicate<Material> matcher) {
        return BotWorldAdapter.super.findNearestBlock(bot, hRadius, vRadius, matcher);
    }
}
