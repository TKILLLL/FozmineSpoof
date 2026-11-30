package org.phantam.fozminespoofcore.ai.executor.action;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

/**
 * Strategic {@link StrategicState#GATHER} action: selects the best tool via
 * {@link org.phantam.fozminespoofcore.ai.executor.equipment.BotEquipmentManager}
 * and moves toward the gather destination.
 */
public class GatherAction implements BotAction {

    @Override
    public StrategicState state() {
        return StrategicState.GATHER;
    }

    @Override
    public void onStart(BotExecutionContext context) {
        selectGatherTool(context);
        if (context.getTargetLocation() == null) {
            Location dest = context.getPhysicsEngine().pickWanderDestination(context.getCurrentLocation());
            context.setTargetLocation(dest);
        }
    }

    @Override
    public boolean onTick(BotExecutionContext context) {
        selectGatherTool(context);
        return MoveToAction.stepTowardTarget(context, MoveToAction.ARRIVAL_RADIUS);
    }

    @Override
    public void onStop(BotExecutionContext context) {
        context.getWorldAdapter().setSprinting(context.getBot(), false);
    }

    private static void selectGatherTool(BotExecutionContext context) {
        Block targetBlock = context.getTargetBlock();
        Material blockType = (targetBlock != null) ? targetBlock.getType() : null;
        context.getEquipmentManager().selectBestToolForBlock(context.getBot(), blockType);
    }
}
