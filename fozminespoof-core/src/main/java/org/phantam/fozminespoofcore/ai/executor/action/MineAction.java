package org.phantam.fozminespoofcore.ai.executor.action;

import org.bukkit.Location;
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

    @Override
    public StrategicState state() {
        return StrategicState.MINE;
    }

    @Override
    public void onStart(BotExecutionContext context) {
        Block targetBlock = context.getTargetBlock();
        if (targetBlock != null) {
            context.getEquipmentManager().selectBestToolForBlock(context.getBot(), targetBlock.getType());
        }
        if (context.getMineTicksRemaining() <= 0) {
            context.setMineTicksRemaining(DEFAULT_MINE_TICKS);
        }
    }

    @Override
    public boolean onTick(BotExecutionContext context) {
        Block targetBlock = context.getTargetBlock();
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
        if (blockCenter == null) {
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
}
