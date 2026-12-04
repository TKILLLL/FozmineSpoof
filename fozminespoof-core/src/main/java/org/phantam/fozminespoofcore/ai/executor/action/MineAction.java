package org.phantam.fozminespoofcore.ai.executor.action;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

/**
 * Strategic {@link StrategicState#MINE} action: equips the best matching tool for the target block,
 * approaches within reach, plays hit animations, and breaks the block when {@code allow-block-break} is enabled.
 */
public class MineAction implements BotAction {

    public static final int DEFAULT_MINE_TICKS = 20;
    public static final double MINE_REACH_BLOCKS = 4.5;
    private static final int AUTO_SCAN_H_RADIUS = 10;
    private static final int AUTO_SCAN_V_RADIUS = 4;

    @Override
    public StrategicState state() {
        return StrategicState.MINE;
    }

    @Override
    public void onStart(BotExecutionContext context) {
        Block targetBlock = resolveOrScanTarget(context);
        if (targetBlock != null) {
            context.getEquipmentManager().selectBestToolForBlock(context.getBot(), targetBlock.getType());
        }
        if (context.getMineTicksRemaining() <= 0) {
            context.setMineTicksRemaining(DEFAULT_MINE_TICKS);
        }
    }

    @Override
    public boolean onTick(BotExecutionContext context) {
        Block targetBlock = resolveOrScanTarget(context);
        if (targetBlock == null) {
            return false;
        }
        Player bot = context.getBot();
        Location currentLoc = context.getCurrentLocation();
        if (currentLoc == null) {
            return false;
        }

        context.getEquipmentManager().selectBestToolForBlock(bot, targetBlock.getType());

        Location targetLoc = context.getTargetLocation();
        Location blockCenter = targetLoc != null
                ? targetLoc
                : (targetBlock.getLocation() != null ? targetBlock.getLocation().clone().add(0.5, 0.5, 0.5) : null);
        if (blockCenter == null || !BotExecutionContext.isSameWorld(currentLoc, blockCenter)) {
            context.getWorldAdapter().setSprinting(bot, false);
            return false;
        }

        context.getPhysicsEngine().smoothLookAt(bot, currentLoc, blockCenter);

        double distSq = BotExecutionContext.distSq3d(currentLoc, blockCenter);
        if (distSq > MINE_REACH_BLOCKS * MINE_REACH_BLOCKS) {
            context.getPhysicsEngine().stepHorizontallyToward(
                    bot, currentLoc, blockCenter, context.getTickFrame(), context.getReflexState(), false);
            return true;
        }

        context.getWorldAdapter().setSprinting(bot, false);
        int nextMine = context.getMineTicksRemaining() - 1;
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
        return false;
    }

    @Override
    public void onStop(BotExecutionContext context) {
        context.getWorldAdapter().setSprinting(context.getBot(), false);
    }

    private static Block resolveOrScanTarget(BotExecutionContext context) {
        Block targetBlock = context.getTargetBlock();
        if (targetBlock != null && !isUnmineableBlock(targetBlock)) {
            return targetBlock;
        }
        Block scanned = context.getWorldAdapter().findNearestBlock(
                context.getBot(), AUTO_SCAN_H_RADIUS, AUTO_SCAN_V_RADIUS, MineAction::isAutoMineableMaterial);
        if (scanned != null && !isUnmineableBlock(scanned)) {
            context.setTargetBlock(scanned);
            Location blockLoc = scanned.getLocation();
            context.setTargetLocation(blockLoc != null ? blockLoc.clone().add(0.5, 0.5, 0.5) : null);
            return scanned;
        }
        return null;
    }

    static boolean isUnmineableBlock(Block block) {
        if (block == null) {
            return true;
        }
        Material type = block.getType();
        if (type == null) {
            // Preserve compatibility with unstubbed Mockito Block mocks in unit tests
            return false;
        }
        return type.isAir()
                || type == Material.WATER
                || type == Material.LAVA
                || type == Material.BUBBLE_COLUMN
                || type == Material.BEDROCK
                || type == Material.BARRIER
                || type == Material.COMMAND_BLOCK
                || type == Material.CHAIN_COMMAND_BLOCK
                || type == Material.REPEATING_COMMAND_BLOCK
                || type == Material.STRUCTURE_BLOCK
                || type == Material.END_PORTAL
                || type == Material.END_PORTAL_FRAME
                || type == Material.NETHER_PORTAL;
    }

    static boolean isAutoMineableMaterial(Material mat) {
        if (mat == null || !mat.isBlock() || mat.isAir()) {
            return false;
        }
        String name = mat.name();
        if (name.endsWith("_LOG")
                || name.endsWith("_WOOD")
                || name.endsWith("_STEM")
                || name.endsWith("_HYPHAE")
                || name.endsWith("_ORE")) {
            return true;
        }
        return mat == Material.STONE
                || mat == Material.COBBLESTONE
                || mat == Material.MOSSY_COBBLESTONE
                || mat == Material.DEEPSLATE
                || mat == Material.COBBLED_DEEPSLATE
                || mat == Material.ANDESITE
                || mat == Material.DIORITE
                || mat == Material.GRANITE
                || mat == Material.TUFF
                || mat == Material.BLACKSTONE
                || mat == Material.BASALT
                || mat == Material.ANCIENT_DEBRIS
                || mat == Material.SANDSTONE
                || mat == Material.NETHERRACK
                || mat == Material.CLAY;
    }
}
