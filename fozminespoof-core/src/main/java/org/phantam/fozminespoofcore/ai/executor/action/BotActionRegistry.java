package org.phantam.fozminespoofcore.ai.executor.action;

import org.phantam.fozminespoofcore.ai.model.StrategicState;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * Registry mapping every {@link StrategicState} to its dedicated {@link BotAction} strategy.
 */
public class BotActionRegistry {

    private final Map<StrategicState, BotAction> actions;
    private final BotAction fallbackAction;

    public BotActionRegistry() {
        EnumMap<StrategicState, BotAction> map = new EnumMap<>(StrategicState.class);
        IdleAction idle = new IdleAction();
        register(map, idle);
        register(map, new WanderAction());
        register(map, new MoveToAction());
        register(map, new MineAction());
        register(map, new GatherAction());
        register(map, new AttackAction());
        register(map, new FleeAction());
        register(map, new EatAction());
        register(map, new ChatAction());
        register(map, new LookAroundAction());
        register(map, new FollowAction());
        register(map, new SocializeAction());
        register(map, new BuildAction());
        this.actions = Collections.unmodifiableMap(map);
        this.fallbackAction = idle;
    }

    private static void register(EnumMap<StrategicState, BotAction> map, BotAction action) {
        map.put(action.state(), action);
    }

    public BotAction get(StrategicState state) {
        if (state == null) {
            return fallbackAction;
        }
        return actions.getOrDefault(state, fallbackAction);
    }

    public Map<StrategicState, BotAction> getRegisteredActions() {
        return actions;
    }
}
