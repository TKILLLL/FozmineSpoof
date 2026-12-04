package org.phantam.fozminespoofcore.ai.executor.action;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sheep;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.executor.reflex.ReflexContext;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

/**
 * Strategic {@link StrategicState#GATHER} action: shears nearby adult {@link Sheep} when shears are
 * available (or uses combat fallback), harvests nearest wood logs/crops via {@code findNearestBlock},
 * and collects nearby drops instead of exiting prematurely at the bot's own position.
 */
public class GatherAction implements BotAction {

    public static final double SHEAR_REACH_BLOCKS = 3.5;
    public static final int DEFAULT_GATHER_MINE_TICKS = 10;
    private static final int GATHER_SCAN_H_RADIUS = 10;
    private static final int GATHER_SCAN_V_RADIUS = 4;

    @Override
    public StrategicState state() {
        return StrategicState.GATHER;
    }

    @Override
    public void onStart(BotExecutionContext context) {
        ensureGatherTarget(context);
        selectGatherTool(context);
    }

    @Override
    public boolean onTick(BotExecutionContext context) {
        Player bot = context.getBot();
        Location currentLoc = context.getCurrentLocation();
        if (currentLoc == null) {
            return false;
        }

        Entity targetEntity = context.getTargetEntity();
        if (targetEntity != null) {
            return tickEntityGather(context, bot, currentLoc, targetEntity);
        }

        Block targetBlock = context.getTargetBlock();
        if (targetBlock == null && isAtOwnLocation(currentLoc, context.getTargetLocation())) {
            ensureGatherTarget(context);
            targetEntity = context.getTargetEntity();
            if (targetEntity != null) {
                return tickEntityGather(context, bot, currentLoc, targetEntity);
            }
            targetBlock = context.getTargetBlock();
        }

        if (targetBlock != null) {
            return tickBlockGather(context, bot, currentLoc, targetBlock);
        }

        selectGatherTool(context);
        if (!MoveToAction.stepTowardTarget(context, MoveToAction.ARRIVAL_RADIUS)) {
            context.getWorldAdapter().collectNearbyDrops(bot, 4.0);
            return false;
        }
        return true;
    }

    @Override
    public void onStop(BotExecutionContext context) {
        context.getWorldAdapter().setSprinting(context.getBot(), false);
    }

    private boolean tickEntityGather(BotExecutionContext context,
                                     Player bot,
                                     Location currentLoc,
                                     Entity targetEntity) {
        if (!targetEntity.isValid() || targetEntity.isDead()) {
            context.getWorldAdapter().collectNearbyDrops(bot, 4.0);
            context.setTargetEntity(null);
            context.getWorldAdapter().setSprinting(bot, false);
            return false;
        }
        Location entityLoc = targetEntity.getLocation();
        if (!BotExecutionContext.isSameWorld(currentLoc, entityLoc)) {
            context.getWorldAdapter().setSprinting(bot, false);
            return false;
        }

        if (targetEntity instanceof Sheep sheep
                && !sheep.isSheared()
                && sheep.isAdult()
                && context.getEquipmentManager().hasShears(bot)) {
            context.getEquipmentManager().selectShears(bot);
            context.getPhysicsEngine().smoothLookAt(bot, currentLoc, entityLoc.clone().add(0.0, 0.5, 0.0));
            if (currentLoc.distanceSquared(entityLoc) > SHEAR_REACH_BLOCKS * SHEAR_REACH_BLOCKS) {
                context.getPhysicsEngine().stepHorizontallyToward(
                        bot, currentLoc, entityLoc, context.getTickFrame(), context.getReflexState(), true);
                return true;
            }
            context.getWorldAdapter().setSprinting(bot, false);
            context.getWorldAdapter().shearEntity(bot, sheep);
            context.getWorldAdapter().collectNearbyDrops(bot, 4.0);
            context.setTargetEntity(null);
            return false;
        }

        if (ReflexContext.isInvulnerableAttacker(targetEntity)) {
            context.getWorldAdapter().setSprinting(bot, false);
            return false;
        }
        AiBehaviorConfig config = context.getConfig();
        if (config != null && !config.isAllowCombatDamage()) {
            context.getWorldAdapter().setSprinting(bot, false);
            return false;
        }

        context.getEquipmentManager().selectBestWeapon(bot);
        Location aimPoint = entityLoc.clone().add(0.0, 0.6, 0.0);
        Location rotated = context.getPhysicsEngine().smoothLookAt(bot, currentLoc, aimPoint);
        if (currentLoc.distanceSquared(entityLoc) > AttackAction.COMBAT_REACH_BLOCKS * AttackAction.COMBAT_REACH_BLOCKS) {
            context.getPhysicsEngine().stepHorizontallyToward(
                    bot, currentLoc, entityLoc, context.getTickFrame(), context.getReflexState(), true);
            return true;
        }

        context.getPhysicsEngine().applyCombatStrafe(
                bot, rotated != null ? rotated : currentLoc, context.getTickFrame());
        if (context.getAttackCooldownTicks() <= 0) {
            context.getWorldAdapter().attackEntity(bot, targetEntity, true);
            context.setAttackCooldownTicks(AttackAction.ATTACK_COOLDOWN_TICKS);
            if (!targetEntity.isValid() || targetEntity.isDead()) {
                context.getWorldAdapter().collectNearbyDrops(bot, 4.0);
                context.setTargetEntity(null);
                context.getWorldAdapter().setSprinting(bot, false);
                return false;
            }
        }
        return true;
    }

    private boolean tickBlockGather(BotExecutionContext context,
                                    Player bot,
                                    Location currentLoc,
                                    Block targetBlock) {
        if (MineAction.isUnmineableBlock(targetBlock)) {
            context.getWorldAdapter().collectNearbyDrops(bot, 4.0);
            context.setTargetBlock(null);
            context.getWorldAdapter().setSprinting(bot, false);
            return false;
        }

        Location targetLoc = context.getTargetLocation();
        Location blockCenter = targetBlock.getLocation() != null
                ? targetBlock.getLocation().clone().add(0.5, 0.5, 0.5)
                : targetLoc;
        if (blockCenter == null || !BotExecutionContext.isSameWorld(currentLoc, blockCenter)) {
            context.getWorldAdapter().setSprinting(bot, false);
            return false;
        }

        context.getEquipmentManager().selectBestToolForBlock(bot, targetBlock.getType());
        context.getPhysicsEngine().smoothLookAt(bot, currentLoc, blockCenter);

        if (BotExecutionContext.distSq3d(currentLoc, blockCenter) > MineAction.MINE_REACH_BLOCKS * MineAction.MINE_REACH_BLOCKS) {
            context.getPhysicsEngine().stepHorizontallyToward(
                    bot, currentLoc, blockCenter, context.getTickFrame(), context.getReflexState(), false);
            return true;
        }

        context.getWorldAdapter().setSprinting(bot, false);
        int remaining = context.getMineTicksRemaining() > 0
                ? context.getMineTicksRemaining()
                : DEFAULT_GATHER_MINE_TICKS;
        int nextMine = remaining - 1;
        if (nextMine > 0) {
            context.getWorldAdapter().playBlockHitEffect(bot, targetBlock);
            context.setMineTicksRemaining(nextMine);
            return true;
        }

        AiBehaviorConfig config = context.getConfig();
        if (config != null && config.isAllowBlockBreak()) {
            context.getWorldAdapter().breakBlock(bot, targetBlock);
            context.getWorldAdapter().collectNearbyDrops(bot, 4.0);
        } else {
            context.getWorldAdapter().playBlockHitEffect(bot, targetBlock);
        }
        context.setMineTicksRemaining(0);
        context.setTargetBlock(null);
        return false;
    }

    private static void ensureGatherTarget(BotExecutionContext context) {
        if (context.getTargetEntity() != null || context.getTargetBlock() != null) {
            return;
        }
        Location currentLoc = context.getCurrentLocation();
        if (currentLoc == null) {
            return;
        }
        Location existingTarget = context.getTargetLocation();
        boolean needsDiscovery = isAtOwnLocation(currentLoc, existingTarget);

        if (needsDiscovery) {
            Player bot = context.getBot();
            Block foundBlock = context.getWorldAdapter().findNearestBlock(
                    bot, GATHER_SCAN_H_RADIUS, GATHER_SCAN_V_RADIUS, GatherAction::isGatherableBlock);
            if (foundBlock != null && !MineAction.isUnmineableBlock(foundBlock)) {
                context.setTargetBlock(foundBlock);
                Location blockLoc = foundBlock.getLocation();
                context.setTargetLocation(blockLoc != null ? blockLoc.clone().add(0.5, 0.5, 0.5) : null);
                if (context.getMineTicksRemaining() <= 0) {
                    context.setMineTicksRemaining(DEFAULT_GATHER_MINE_TICKS);
                }
                return;
            }
            if (context.getEquipmentManager().hasShears(bot)) {
                Entity foundSheep = context.getWorldAdapter().findEntity(bot, "@sheep", 12.0);
                if (foundSheep instanceof Sheep sheep && !sheep.isSheared() && sheep.isAdult()) {
                    context.setTargetEntity(sheep);
                    context.setTargetLocation(sheep.getLocation());
                    return;
                }
            }
            Location wander = context.getPhysicsEngine().pickWanderDestination(currentLoc);
            if (wander != null) {
                context.setTargetLocation(wander);
            }
        }
    }

    private static boolean isAtOwnLocation(Location currentLoc, Location targetLoc) {
        if (targetLoc == null || currentLoc == null) {
            return true;
        }
        if (!BotExecutionContext.isSameWorld(currentLoc, targetLoc)) {
            return false;
        }
        return BotExecutionContext.horizontalDistSq(currentLoc, targetLoc) <= MoveToAction.ARRIVAL_RADIUS * MoveToAction.ARRIVAL_RADIUS;
    }

    private static void selectGatherTool(BotExecutionContext context) {
        Entity targetEntity = context.getTargetEntity();
        if (targetEntity instanceof Sheep sheep && !sheep.isSheared() && sheep.isAdult()
                && context.getEquipmentManager().hasShears(context.getBot())) {
            context.getEquipmentManager().selectShears(context.getBot());
            return;
        }
        Block targetBlock = context.getTargetBlock();
        Material blockType = (targetBlock != null) ? targetBlock.getType() : null;
        context.getEquipmentManager().selectBestToolForBlock(context.getBot(), blockType);
    }

    static boolean isGatherableBlock(Material mat) {
        if (mat == null || !mat.isBlock() || mat.isAir()) {
            return false;
        }
        String name = mat.name();
        if (name.endsWith("_LOG")
                || name.endsWith("_WOOD")
                || name.endsWith("_STEM")
                || name.endsWith("_HYPHAE")) {
            return true;
        }
        return mat == Material.WHEAT
                || mat == Material.CARROTS
                || mat == Material.POTATOES
                || mat == Material.BEETROOTS
                || mat == Material.MELON
                || mat == Material.PUMPKIN
                || mat == Material.SWEET_BERRY_BUSH
                || mat == Material.SUGAR_CANE
                || mat == Material.BAMBOO
                || mat == Material.HAY_BLOCK
                || mat == Material.COCOA;
    }
}
