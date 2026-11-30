package org.phantam.fozminespoofcore.ai.executor.action;

import org.bukkit.entity.Player;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

/**
 * Strategic {@link StrategicState#EAT} action: selects safe food via
 * {@link org.phantam.fozminespoofcore.ai.executor.equipment.BotEquipmentManager},
 * cancels cleanly if no safe food exists in inventory, and otherwise executes a 32-tick eating cadence.
 */
public class EatAction implements BotAction {

    public static final int EAT_CADENCE_TICKS = 32;

    @Override
    public StrategicState state() {
        return StrategicState.EAT;
    }

    @Override
    public void onStart(BotExecutionContext context) {
        Player bot = context.getBot();
        if (shouldEnforceInventoryFood(context)) {
            boolean selected = context.getEquipmentManager().selectBestSafeFood(bot);
            if (!selected && !context.getEquipmentManager().hasSafeFood(bot)) {
                AiDebugTracer.trace(AiDebugTracer.Category.ACTION, context.getLogger(),
                        "Cancelling EAT for %s: no safe food in inventory", bot.getName());
                context.markCancelled();
                return;
            }
        }
        if (context.getEatTicksRemaining() <= 0) {
            context.setEatTicksRemaining(EAT_CADENCE_TICKS);
        }
    }

    @Override
    public boolean onTick(BotExecutionContext context) {
        Player bot = context.getBot();
        if (shouldEnforceInventoryFood(context)) {
            if (!context.getEquipmentManager().hasSafeFood(bot)) {
                context.getWorldAdapter().setSprinting(bot, false);
                return false;
            }
            context.getEquipmentManager().selectBestSafeFood(bot);
        }

        context.getWorldAdapter().setSprinting(bot, false);
        int nextEat = context.getEatTicksRemaining() - 1;
        if (nextEat > 0) {
            if (nextEat % 4 == 0) {
                context.getWorldAdapter().playEatAnimationTick(bot);
            }
            context.setEatTicksRemaining(nextEat);
            return true;
        }

        context.getWorldAdapter().tryConsumeHeldFood(bot);
        context.setEatTicksRemaining(0);
        return false;
    }

    @Override
    public void onStop(BotExecutionContext context) {
        context.getWorldAdapter().setSprinting(context.getBot(), false);
    }

    private static boolean shouldEnforceInventoryFood(BotExecutionContext context) {
        Player bot = context.getBot();
        AiBehaviorConfig config = context.getConfig();
        boolean autoSelect = (config == null || config.isAutoSelectFood());
        return autoSelect && hasReadableInventory(bot);
    }

    private static boolean hasReadableInventory(Player bot) {
        try {
            return bot != null && bot.getInventory() != null;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
