package org.phantam.fozminespoofcore.ai.executor.action;

import org.phantam.fozminespoofcore.ai.model.StrategicState;

/**
 * Strategic {@link StrategicState#BUILD} action placeholder registered in {@link BotActionRegistry}.
 */
public class BuildAction implements BotAction {

    @Override
    public StrategicState state() {
        return StrategicState.BUILD;
    }

    @Override
    public boolean onTick(BotExecutionContext context) {
        if (context == null || context.getConfig() == null || !context.getConfig().isAllowBlockPlace()) {
            return false;
        }
        return MoveToAction.stepTowardTarget(context, MoveToAction.ARRIVAL_RADIUS);
    }

    @Override
    public void onStop(BotExecutionContext context) {
        if (context != null && context.getWorldAdapter() != null) {
            context.getWorldAdapter().setSprinting(context.getBot(), false);
        }
    }
}
