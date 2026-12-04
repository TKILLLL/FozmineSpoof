package org.phantam.fozminespoofcore.ai.executor.action;

import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.executor.reflex.ReflexContext;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

import java.util.Objects;

/**
 * Strategic {@link StrategicState#ATTACK} action: equips the best melee weapon, closes distance,
 * applies humanized combat strafe, and attacks within reach respecting {@code allow-combat-damage}.
 */
public class AttackAction implements BotAction {

    public static final int ATTACK_COOLDOWN_TICKS = 12;
    public static final double COMBAT_REACH_BLOCKS = 3.2;

    @Override
    public StrategicState state() {
        return StrategicState.ATTACK;
    }

    @Override
    public void onStart(BotExecutionContext context) {
        context.getEquipmentManager().selectBestWeapon(context.getBot());
    }

    @Override
    public boolean onTick(BotExecutionContext context) {
        Player bot = context.getBot();
        Entity target = context.getTargetEntity();
        if (target == null) {
            context.getWorldAdapter().setSprinting(bot, false);
            return false;
        }
        if (!target.isValid() || target.isDead()) {
            context.getWorldAdapter().collectNearbyDrops(bot, 4.0);
            context.getWorldAdapter().setSprinting(bot, false);
            return false;
        }
        if (ReflexContext.isInvulnerableAttacker(target)) {
            context.getWorldAdapter().setSprinting(bot, false);
            return false;
        }

        Location currentLoc = context.getCurrentLocation();
        Location targetLoc = target.getLocation();
        if (currentLoc == null || targetLoc == null
                || !Objects.equals(currentLoc.getWorld(), targetLoc.getWorld())) {
            context.getWorldAdapter().setSprinting(bot, false);
            return false;
        }

        context.getEquipmentManager().selectBestWeapon(bot);

        Location aimPoint = targetLoc.clone().add(0.0, 1.0, 0.0);
        Location rotated = context.getPhysicsEngine().smoothLookAt(bot, currentLoc, aimPoint);

        double distSq = currentLoc.distanceSquared(targetLoc);
        if (distSq > COMBAT_REACH_BLOCKS * COMBAT_REACH_BLOCKS) {
            context.getPhysicsEngine().stepHorizontallyToward(
                    bot, currentLoc, targetLoc, context.getTickFrame(), context.getReflexState(), true);
        } else {
            context.getPhysicsEngine().applyCombatStrafe(
                    bot, rotated != null ? rotated : currentLoc, context.getTickFrame());
            if (context.getAttackCooldownTicks() <= 0) {
                AiBehaviorConfig config = context.getConfig();
                boolean allowDamage = config == null || config.isAllowCombatDamage();
                context.getWorldAdapter().attackEntity(bot, target, allowDamage);
                context.setAttackCooldownTicks(ATTACK_COOLDOWN_TICKS);
                if (!target.isValid() || target.isDead()) {
                    context.getWorldAdapter().collectNearbyDrops(bot, 4.0);
                    context.getWorldAdapter().setSprinting(bot, false);
                    return false;
                }
            }
        }
        return true;
    }

    @Override
    public void onStop(BotExecutionContext context) {
        context.getWorldAdapter().setSprinting(context.getBot(), false);
    }
}
