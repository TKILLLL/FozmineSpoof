package org.phantam.fozminespoofcore.ai.perception;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.util.Vector;
import org.phantam.fozminespoofcore.ai.model.ContextVector;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Single source of truth for bot and player environmental perception:
 * building {@link ContextVector}, classifying nearby entities ({@code LIVING}/{@code HOSTILE}/{@code PLAYER}),
 * loaded-chunk-only front block checks, equipment summarization, and dynamic environment descriptions.
 */
public final class BotPerceptionService {

    public static final double DEFAULT_ENTITY_SCAN_RADIUS = 16.0;
    public static final double DEFAULT_ENTITY_SCAN_VERTICAL = 8.0;

    public enum EntityCategory {
        NONE(0.0),
        LIVING(0.5),
        HOSTILE(0.5),
        PLAYER(1.0);

        private final double weight;

        EntityCategory(double weight) {
            this.weight = weight;
        }

        public double getWeight() {
            return weight;
        }
    }

    public record NearestEntityInfo(
            double distanceBlocks,
            double normalizedDistance,
            double entityTypeWeight,
            EntityCategory category,
            String entityName
    ) {
        public static NearestEntityInfo none(double maxRangeBlocks) {
            double safeRange = (Double.isFinite(maxRangeBlocks) && maxRangeBlocks > 0.0)
                    ? maxRangeBlocks : DEFAULT_ENTITY_SCAN_RADIUS;
            return new NearestEntityInfo(safeRange, 1.0, 0.0, EntityCategory.NONE, "");
        }
    }

    private BotPerceptionService() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Classifies an entity into {@link EntityCategory} ({@code PLAYER}, {@code HOSTILE}, {@code LIVING}, or {@code NONE}).
     */
    public static EntityCategory classifyEntity(Entity entity) {
        if (entity == null) {
            return EntityCategory.NONE;
        }
        if (entity instanceof Player) {
            return EntityCategory.PLAYER;
        }
        if (entity instanceof Enemy || entity instanceof Monster) {
            return EntityCategory.HOSTILE;
        }
        if (entity instanceof LivingEntity) {
            return EntityCategory.LIVING;
        }
        return EntityCategory.NONE;
    }

    /**
     * Encodes nearby entity type into {@link ContextVector} scale:
     * {@code 1.0}=Player, {@code 0.5}=Living/Hostile mob, {@code 0.0}=None.
     */
    public static double classifyEntityType(Entity entity) {
        return classifyEntity(entity).getWeight();
    }

    public static double classifyEntityType(boolean isPlayer, boolean isLivingMob) {
        if (isPlayer) {
            return EntityCategory.PLAYER.getWeight();
        }
        if (isLivingMob) {
            return EntityCategory.LIVING.getWeight();
        }
        return EntityCategory.NONE.getWeight();
    }

    /**
     * Maps a Bukkit {@link Material} to its {@link ContextVector.HeldItemCategory}.
     */
    public static ContextVector.HeldItemCategory classifyHeldItem(Material material) {
        if (material == null || material.isAir()) {
            return ContextVector.HeldItemCategory.EMPTY;
        }
        if (material.isEdible()) {
            return ContextVector.HeldItemCategory.FOOD;
        }
        String name = material.name();
        if (name.endsWith("_SWORD")
                || "BOW".equals(name)
                || "CROSSBOW".equals(name)
                || "TRIDENT".equals(name)) {
            return ContextVector.HeldItemCategory.WEAPON;
        }
        if (name.endsWith("_PICKAXE")
                || name.endsWith("_AXE")
                || name.endsWith("_SHOVEL")
                || name.endsWith("_HOE")
                || "SHEARS".equals(name)
                || "FISHING_ROD".equals(name)
                || "FLINT_AND_STEEL".equals(name)) {
            return ContextVector.HeldItemCategory.TOOL;
        }
        return ContextVector.HeldItemCategory.EMPTY;
    }

    public static Material getMainHandMaterial(Player player) {
        if (player == null) {
            return Material.AIR;
        }
        try {
            PlayerInventory inv = player.getInventory();
            if (inv != null) {
                ItemStack main = inv.getItemInMainHand();
                if (main != null && main.getType() != null) {
                    return main.getType();
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            EntityEquipment eq = player.getEquipment();
            if (eq != null) {
                ItemStack main = eq.getItemInMainHand();
                if (main != null && main.getType() != null) {
                    return main.getType();
                }
            }
        } catch (Throwable ignored) {
        }
        return Material.AIR;
    }

    public static double resolveMaxHealth(Player player) {
        if (player == null) {
            return 20.0;
        }
        try {
            AttributeInstance attr = player.getAttribute(Attribute.GENERIC_MAX_HEALTH);
            return (attr != null && attr.getValue() > 0.0) ? attr.getValue() : 20.0;
        } catch (Throwable ignored) {
            return 20.0;
        }
    }

    /**
     * Checks whether the block immediately in front of {@code loc} (waist or eye height) is solid.
     * Strictly checks {@link World#isChunkLoaded(int, int)} before accessing blocks so unloaded chunks
     * never trigger synchronous chunk generation/loading.
     */
    public static boolean isFrontBlocked(Location loc) {
        return isFrontBlocked(loc, 0.9);
    }

    public static boolean isFrontBlocked(Location loc, double distanceAhead) {
        if (loc == null) {
            return false;
        }
        try {
            World world = loc.getWorld();
            if (world == null) {
                return false;
            }
            Vector dir = loc.getDirection();
            if (dir == null) {
                return false;
            }
            Vector horiz = dir.clone().setY(0);
            if (horiz.lengthSquared() < 1e-6) {
                return false;
            }
            horiz.normalize();
            double step = (Double.isFinite(distanceAhead) && distanceAhead > 0.0) ? distanceAhead : 0.9;
            Location waistFront = loc.clone().add(horiz.getX() * step, 0.5, horiz.getZ() * step);
            Location eyeFront = loc.clone().add(horiz.getX() * step, 1.5, horiz.getZ() * step);

            int chunkX = waistFront.getBlockX() >> 4;
            int chunkZ = waistFront.getBlockZ() >> 4;
            if (!world.isChunkLoaded(chunkX, chunkZ)) {
                return false;
            }
            Block waistBlock = world.getBlockAt(waistFront);
            Block eyeBlock = world.getBlockAt(eyeFront);
            return (waistBlock != null && waistBlock.getType().isSolid())
                    || (eyeBlock != null && eyeBlock.getType().isSolid());
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Resolves the biome name at {@code loc} only when its chunk is already loaded; defaults to {@code "PLAINS"}.
     */
    public static String resolveBiomeName(World world, Location loc) {
        if (world == null || loc == null) {
            return "PLAINS";
        }
        try {
            if (!world.isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4)) {
                return "PLAINS";
            }
            var biome = world.getBiome(loc);
            return biome != null ? biome.name() : "PLAINS";
        } catch (Throwable ignored) {
            return "PLAINS";
        }
    }

    /**
     * Scans nearby living entities around {@code bot} and returns the closest living/hostile/player entity.
     */
    public static NearestEntityInfo scanNearestEntity(Player bot, double horizontalRadius, double verticalRadius) {
        double maxRange = (Double.isFinite(horizontalRadius) && horizontalRadius > 0.0)
                ? horizontalRadius : DEFAULT_ENTITY_SCAN_RADIUS;
        double vertRange = (Double.isFinite(verticalRadius) && verticalRadius > 0.0)
                ? verticalRadius : DEFAULT_ENTITY_SCAN_VERTICAL;
        if (bot == null) {
            return NearestEntityInfo.none(maxRange);
        }
        try {
            Location loc = bot.getLocation();
            if (loc == null) {
                return NearestEntityInfo.none(maxRange);
            }
            List<Entity> nearby = bot.getNearbyEntities(maxRange, vertRange, maxRange);
            if (nearby == null || nearby.isEmpty()) {
                return NearestEntityInfo.none(maxRange);
            }

            Entity closest = null;
            double bestDistSq = maxRange * maxRange;
            for (Entity entity : nearby) {
                if (entity == null || entity.equals(bot) || !(entity instanceof LivingEntity living) || living.isDead()) {
                    continue;
                }
                if (entity instanceof Player other && other.getGameMode() == GameMode.SPECTATOR) {
                    continue;
                }
                Location entityLoc = entity.getLocation();
                if (entityLoc == null) {
                    continue;
                }
                if (loc.getWorld() != null && entityLoc.getWorld() != null && !loc.getWorld().equals(entityLoc.getWorld())) {
                    continue;
                }
                double dSq = loc.distanceSquared(entityLoc);
                if (dSq < bestDistSq) {
                    bestDistSq = dSq;
                    closest = entity;
                }
            }

            if (closest == null) {
                return NearestEntityInfo.none(maxRange);
            }
            double dist = Math.sqrt(bestDistSq);
            double normalizedDist = Math.max(0.0, Math.min(1.0, dist / maxRange));
            EntityCategory category = classifyEntity(closest);
            String name = (closest.getName() != null && !closest.getName().isBlank())
                    ? closest.getName()
                    : (closest.getType() != null ? closest.getType().name() : category.name());
            return new NearestEntityInfo(dist, normalizedDist, category.getWeight(), category, name);
        } catch (Throwable ignored) {
            return NearestEntityInfo.none(maxRange);
        }
    }

    /**
     * Builds a normalized 6D {@link ContextVector} from raw metrics.
     */
    public static ContextVector buildContextVector(double health,
                                                     double maxHealth,
                                                     int foodLevel,
                                                     double nearestEntityDistanceBlocks,
                                                     double maxEntityRangeBlocks,
                                                     double nearestEntityType,
                                                     boolean frontBlocked,
                                                     Material heldMaterial) {
        double healthRatio = (Double.isFinite(health) && Double.isFinite(maxHealth) && maxHealth > 0.0)
                ? health / maxHealth
                : 0.0;
        double foodRatio = foodLevel / 20.0;
        double range = (Double.isFinite(maxEntityRangeBlocks) && maxEntityRangeBlocks > 0.0)
                ? maxEntityRangeBlocks
                : DEFAULT_ENTITY_SCAN_RADIUS;
        double distNorm = (Double.isFinite(nearestEntityDistanceBlocks) && nearestEntityDistanceBlocks >= 0.0)
                ? Math.min(1.0, nearestEntityDistanceBlocks / range)
                : 1.0;

        return new ContextVector(
                healthRatio,
                foodRatio,
                distNorm,
                nearestEntityType,
                frontBlocked,
                classifyHeldItem(heldMaterial)
        );
    }

    /**
     * Builds a {@link ContextVector} directly from a live Bukkit {@link Player}.
     */
    public static ContextVector buildContextVector(Player player) {
        return buildContextVector(player, DEFAULT_ENTITY_SCAN_RADIUS, DEFAULT_ENTITY_SCAN_RADIUS);
    }

    public static ContextVector buildContextVector(Player player, double horizontalRadius, double verticalRadius) {
        if (player == null) {
            return new ContextVector(1.0, 1.0, 1.0, 0.0, 0.0, 0.0);
        }
        double health = 20.0;
        double maxHealth = 20.0;
        int food = 20;
        try {
            health = player.getHealth();
            maxHealth = resolveMaxHealth(player);
            food = player.getFoodLevel();
        } catch (Throwable ignored) {
        }

        Location loc = safeLocation(player);
        NearestEntityInfo nearest = scanNearestEntity(player, horizontalRadius, verticalRadius);
        boolean frontBlocked = isFrontBlocked(loc);
        Material heldMat = getMainHandMaterial(player);

        return buildContextVector(
                health,
                maxHealth,
                food,
                nearest.distanceBlocks(),
                horizontalRadius,
                nearest.entityTypeWeight(),
                frontBlocked,
                heldMat
        );
    }

    /**
     * Summarizes equipped main hand, offhand, and worn armor concisely for LLM prompts.
     */
    public static String summarizeEquipment(Player bot) {
        if (bot == null) {
            return "empty";
        }
        try {
            List<String> parts = new ArrayList<>();
            Material main = getMainHandMaterial(bot);
            if (main != null && !main.isAir()) {
                parts.add("hand=" + main.name());
            }
            EntityEquipment eq = bot.getEquipment();
            if (eq != null) {
                ItemStack offhand = eq.getItemInOffHand();
                if (offhand != null && offhand.getType() != null && !offhand.getType().isAir()) {
                    parts.add("offhand=" + offhand.getType().name());
                }
                ItemStack[] armor = eq.getArmorContents();
                if (armor != null) {
                    List<String> armorNames = new ArrayList<>(4);
                    for (ItemStack piece : armor) {
                        if (piece != null && piece.getType() != null && !piece.getType().isAir()) {
                            armorNames.add(piece.getType().name());
                        }
                    }
                    if (!armorNames.isEmpty()) {
                        parts.add("armor=" + String.join("/", armorNames));
                    }
                }
            }
            return parts.isEmpty() ? "empty" : String.join(", ", parts);
        } catch (Throwable ignored) {
            return "empty";
        }
    }

    /**
     * Generates a dynamic, concise natural-language environment description for prompts.
     */
    public static String describeEnvironment(Player bot) {
        if (bot == null) {
            return "World: world | Biome: PLAINS | Time: Day | HP: 20/20 | Food: 20/20 | Holding: EMPTY | Nearby: none";
        }
        Location loc = safeLocation(bot);
        World world = safeWorld(bot, loc);
        String worldName = (world != null && world.getName() != null) ? world.getName() : "world";
        String biome = resolveBiomeName(world, loc);
        String timePhase = (world != null) ? classifyWorldTimePhase(world.getTime()) : "Day";

        double health = 20.0;
        double maxHealth = 20.0;
        int food = 20;
        try {
            health = bot.getHealth();
            maxHealth = resolveMaxHealth(bot);
            food = bot.getFoodLevel();
        } catch (Throwable ignored) {
        }
        Material held = getMainHandMaterial(bot);
        NearestEntityInfo nearest = scanNearestEntity(bot, DEFAULT_ENTITY_SCAN_RADIUS, DEFAULT_ENTITY_SCAN_VERTICAL);
        return describeEnvironment(worldName, biome, timePhase, health, maxHealth, food, held, nearest);
    }

    public static String describeEnvironment(String worldName,
                                             String biome,
                                             String timePhase,
                                             double health,
                                             double maxHealth,
                                             int food,
                                             Material heldMaterial,
                                             NearestEntityInfo nearest) {
        String safeWorld = (worldName != null && !worldName.isBlank()) ? worldName : "world";
        String safeBiome = (biome != null && !biome.isBlank()) ? biome : "PLAINS";
        String safeTime = (timePhase != null && !timePhase.isBlank()) ? timePhase : "Day";
        int hpInt = (int) Math.round(Math.max(0.0, health));
        int maxHpInt = (int) Math.round(Math.max(1.0, maxHealth));
        int foodInt = Math.max(0, Math.min(20, food));
        String heldLabel = (heldMaterial != null && !heldMaterial.isAir()) ? heldMaterial.name() : "EMPTY";

        String nearbyLabel;
        if (nearest == null || nearest.category() == EntityCategory.NONE || nearest.entityName().isBlank()) {
            nearbyLabel = "none";
        } else {
            nearbyLabel = String.format(Locale.ROOT, "%s (%.1fm, %s)",
                    nearest.entityName(), nearest.distanceBlocks(), nearest.category().name());
        }

        return String.format(Locale.ROOT,
                "World: %s | Biome: %s | Time: %s | HP: %d/%d | Food: %d/20 | Holding: %s | Nearby: %s",
                safeWorld, safeBiome, safeTime, hpInt, maxHpInt, foodInt, heldLabel, nearbyLabel);
    }

    static String classifyWorldTimePhase(long worldTime) {
        long t = Math.floorMod(worldTime, 24_000L);
        if (t < 4_000L || t >= 23_000L) {
            return "Morning";
        }
        if (t < 12_000L) {
            return "Day";
        }
        if (t < 13_500L) {
            return "Sunset";
        }
        return "Night";
    }

    private static Location safeLocation(Player bot) {
        try {
            return bot.getLocation();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static World safeWorld(Player bot, Location loc) {
        if (loc != null) {
            try {
                World w = loc.getWorld();
                if (w != null) {
                    return w;
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            return bot.getWorld();
        } catch (Throwable ignored) {
            return null;
        }
    }
}
