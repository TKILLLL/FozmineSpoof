package org.phantam.fozminespoofcore.ai.executor;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Ghast;
import org.bukkit.entity.Hoglin;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Phantom;
import org.bukkit.entity.Player;
import org.bukkit.entity.Slime;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;
import org.phantam.fozminespoofcore.ai.executor.action.AttackAction;
import org.phantam.fozminespoofcore.ai.executor.action.BotAction;
import org.phantam.fozminespoofcore.ai.executor.action.BotActionRegistry;
import org.phantam.fozminespoofcore.ai.executor.action.BotExecutionContext;
import org.phantam.fozminespoofcore.ai.executor.action.EatAction;
import org.phantam.fozminespoofcore.ai.executor.action.FollowAction;
import org.phantam.fozminespoofcore.ai.executor.action.MineAction;
import org.phantam.fozminespoofcore.ai.executor.action.MoveToAction;
import org.phantam.fozminespoofcore.ai.executor.equipment.BotEquipmentManager;
import org.phantam.fozminespoofcore.ai.executor.reflex.ReflexContext;
import org.phantam.fozminespoofcore.ai.executor.world.BotPhysicsEngine;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionResponse;
import org.phantam.fozminespoofcore.ai.model.BehaviorBankView;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.DecisionApplier;
import org.phantam.fozminespoofcore.ai.model.MotionClip;
import org.phantam.fozminespoofcore.ai.model.ReflexState;
import org.phantam.fozminespoofcore.ai.model.StrategicState;
import org.phantam.fozminespoofcore.ai.plan.BotGoalPlan;
import org.phantam.fozminespoofcore.ai.plan.BotPlanController;
import org.phantam.fozminespoofcore.ai.plan.BotTaskInstance;
import org.phantam.fozminespoofcore.ai.plan.GoalType;
import org.phantam.fozminespoofcore.ai.plan.TaskExceptionAction;
import org.phantam.fozminespoofcore.ai.plan.TaskExceptionDecision;
import org.phantam.fozminespoofcore.ai.plan.TaskExceptionTrigger;
import org.phantam.fozminespoofcore.ai.plan.TaskSafetySnapshot;
import org.phantam.fozminespoofcore.ai.plan.TaskStepSpec;
import org.phantam.fozminespoofcore.config.ConfigManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.logging.Logger;

/**
 * Tick-level strategic and physical action executor facade for fake players.
 * Delegates equipment selection to {@link BotEquipmentManager}, movement/chunk safety to {@link BotPhysicsEngine},
 * and per-state action execution to {@link BotActionRegistry}.
 */
public class BotActionExecutor implements DecisionApplier {

    static final int EAT_CADENCE_TICKS = EatAction.EAT_CADENCE_TICKS;
    static final int DEFAULT_MINE_TICKS = MineAction.DEFAULT_MINE_TICKS;
    static final int ATTACK_COOLDOWN_TICKS = AttackAction.ATTACK_COOLDOWN_TICKS;
    static final double COMBAT_REACH_BLOCKS = AttackAction.COMBAT_REACH_BLOCKS;
    static final double MINE_REACH_BLOCKS = MineAction.MINE_REACH_BLOCKS;
    static final double MOVE_ARRIVAL_RADIUS = MoveToAction.ARRIVAL_RADIUS;
    static final double FOLLOW_DISTANCE = FollowAction.FOLLOW_DISTANCE;
    static final double FLEE_SAFE_DISTANCE = BotPhysicsEngine.FLEE_SAFE_DISTANCE;
    static final int MAX_CHAT_LENGTH = BotExecutionContext.MAX_CHAT_LENGTH;
    static final int DEFAULT_REFLEX_FLEE_DURATION_TICKS = 50;

    /**
     * Compatibility alias extending {@link org.phantam.fozminespoofcore.ai.executor.world.BotWorldAdapter}.
     */
    public interface BotWorldAdapter extends org.phantam.fozminespoofcore.ai.executor.world.BotWorldAdapter {
    }

    /**
     * Compatibility alias extending {@link org.phantam.fozminespoofcore.ai.executor.world.BukkitBotWorldAdapter}.
     */
    public static class BukkitBotWorldAdapter
            extends org.phantam.fozminespoofcore.ai.executor.world.BukkitBotWorldAdapter
            implements BotWorldAdapter {
    }

    private final AiBehaviorConfig config;
    private final BotMotionHumanizer motionHumanizer;
    private final BehaviorBankView behaviorBank;
    private final BotWorldAdapter worldAdapter;
    private final BotEquipmentManager equipmentManager;
    private final BotPhysicsEngine physicsEngine;
    private final BotActionRegistry actionRegistry;
    private final BotExecutionContext.ChatCooldownTracker chatCooldowns;
    private final Logger logger;
    private final ConcurrentHashMap<UUID, BotExecutionContext.BotState> botStates = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, AtomicLong> botTickCounters = new ConcurrentHashMap<>();
    private final java.util.Set<UUID> handlingPlanFailure = ConcurrentHashMap.newKeySet();

    private volatile BiConsumer<Player, String> behaviorChatHandler;
    private volatile BotPlanController planController;

    public BotActionExecutor(AiBehaviorConfig config,
                             ConfigManager coreConfig,
                             BotMotionHumanizer motionHumanizer) {
        this(config, coreConfig, motionHumanizer, (Logger) null);
    }

    public BotActionExecutor(AiBehaviorConfig config,
                             ConfigManager coreConfig,
                             BotMotionHumanizer motionHumanizer,
                             Logger logger) {
        this(config,
                coreConfig != null ? coreConfig.getBotWorldName() : "botworld",
                motionHumanizer,
                null,
                new BukkitBotWorldAdapter(),
                null,
                logger);
    }

    public BotActionExecutor(AiBehaviorConfig config,
                             ConfigManager coreConfig,
                             BotMotionHumanizer motionHumanizer,
                             BotWorldAdapter worldAdapter) {
        this(config, coreConfig, motionHumanizer, worldAdapter, null);
    }

    public BotActionExecutor(AiBehaviorConfig config,
                             ConfigManager coreConfig,
                             BotMotionHumanizer motionHumanizer,
                             BotWorldAdapter worldAdapter,
                             Logger logger) {
        this(config,
                coreConfig != null ? coreConfig.getBotWorldName() : "botworld",
                motionHumanizer,
                null,
                worldAdapter,
                null,
                logger);
    }

    public BotActionExecutor(AiBehaviorConfig config,
                             String botWorldName,
                             BotMotionHumanizer motionHumanizer,
                             BotWorldAdapter worldAdapter) {
        this(config, botWorldName, motionHumanizer, worldAdapter, null);
    }

    public BotActionExecutor(AiBehaviorConfig config,
                             String botWorldName,
                             BotMotionHumanizer motionHumanizer,
                             BotWorldAdapter worldAdapter,
                             Random random) {
        this(config, botWorldName, motionHumanizer, null, worldAdapter, random, null);
    }

    public BotActionExecutor(AiBehaviorConfig config,
                             String botWorldName,
                             BotMotionHumanizer motionHumanizer,
                             BotWorldAdapter worldAdapter,
                             Random random,
                             Logger logger) {
        this(config, botWorldName, motionHumanizer, null, worldAdapter, random, logger);
    }

    public BotActionExecutor(FozmineSpoofCore plugin,
                             AiBehaviorConfig config,
                             BotMotionHumanizer motionHumanizer,
                             BehaviorBankView behaviorBank) {
        this(config,
                (plugin != null && plugin.getConfigManager() != null)
                        ? plugin.getConfigManager().getBotWorldName() : "botworld",
                motionHumanizer,
                behaviorBank,
                new BukkitBotWorldAdapter(),
                null,
                plugin != null ? plugin.getLogger() : null);
    }

    public BotActionExecutor(AiBehaviorConfig config,
                             BotMotionHumanizer motionHumanizer,
                             BehaviorBankView behaviorBank,
                             org.phantam.fozminespoofcore.ai.executor.world.BotWorldAdapter worldAdapter,
                             Random random) {
        this(config, "botworld", motionHumanizer, behaviorBank, wrapWorldAdapter(worldAdapter), random, null);
    }

    public BotActionExecutor(AiBehaviorConfig config,
                             BotMotionHumanizer motionHumanizer,
                             BehaviorBankView behaviorBank,
                             org.phantam.fozminespoofcore.ai.executor.world.BotWorldAdapter worldAdapter,
                             Random random,
                             Logger logger) {
        this(config, "botworld", motionHumanizer, behaviorBank, wrapWorldAdapter(worldAdapter), random, logger);
    }

    private BotActionExecutor(AiBehaviorConfig config,
                              String botWorldName,
                              BotMotionHumanizer motionHumanizer,
                              BehaviorBankView behaviorBank,
                              BotWorldAdapter worldAdapter,
                              Random random,
                              Logger logger) {
        this.config = config;
        this.logger = logger != null ? logger : Logger.getLogger(BotActionExecutor.class.getName());
        this.motionHumanizer = (motionHumanizer != null)
                ? motionHumanizer
                : new BotMotionHumanizer(config, behaviorBank, null, random);
        this.behaviorBank = behaviorBank;
        this.worldAdapter = (worldAdapter != null) ? worldAdapter : new BukkitBotWorldAdapter();
        this.equipmentManager = new BotEquipmentManager(config, this.logger);
        this.physicsEngine = new BotPhysicsEngine(
                config, this.worldAdapter, this.motionHumanizer, botWorldName, random, this.logger);
        this.actionRegistry = new BotActionRegistry();
        this.chatCooldowns = new BotExecutionContext.ChatCooldownTracker();
    }

    public BotWorldAdapter getWorldAdapter() {
        return worldAdapter;
    }

    public BotMotionHumanizer getMotionHumanizer() {
        return motionHumanizer;
    }

    public BotEquipmentManager getEquipmentManager() {
        return equipmentManager;
    }

    public BotPhysicsEngine getPhysicsEngine() {
        return physicsEngine;
    }

    public BotActionRegistry getActionRegistry() {
        return actionRegistry;
    }

    public void setBehaviorChatHandler(BiConsumer<Player, String> behaviorChatHandler) {
        this.behaviorChatHandler = behaviorChatHandler;
    }

    public void setPlanController(BotPlanController planController) {
        this.planController = planController;
    }

    public BotPlanController getPlanController() {
        return planController;
    }

    public AiBehaviorConfig getConfig() {
        return config;
    }

    public boolean isBotAirborne(UUID botId) {
        if (botId == null) {
            return false;
        }
        BotExecutionContext.BotState state = botStates.get(botId);
        if (state == null) {
            return false;
        }
        synchronized (state) {
            return !state.onGround || state.verticalVelocity < -0.15;
        }
    }

    public boolean isBotOnGround(UUID botId) {
        if (botId == null) {
            return true;
        }
        BotExecutionContext.BotState state = botStates.get(botId);
        if (state == null) {
            return true;
        }
        synchronized (state) {
            return state.onGround;
        }
    }

    public double getBotVerticalVelocity(UUID botId) {
        if (botId == null) {
            return 0.0;
        }
        BotExecutionContext.BotState state = botStates.get(botId);
        if (state == null) {
            return 0.0;
        }
        synchronized (state) {
            return state.verticalVelocity;
        }
    }

    // --- Ready-made action primitives ---

    public void moveTo(Player bot, Location target) {
        moveTo(bot, target, 0);
    }

    public void moveTo(Player bot, Location target, int durationTicks) {
        if (bot == null || target == null) {
            return;
        }
        BotExecutionContext.BotState state = getOrCreateState(bot.getUniqueId());
        transitionAction(bot, state, StrategicState.MOVE_TO, durationTicks, s -> {
            s.targetLocation = target.clone();
            s.actionCompleted = false;
        });
    }

    public void attack(Player bot, Entity target) {
        attack(bot, target, 0);
    }

    public void attack(Player bot, Entity target, int durationTicks) {
        if (bot == null || target == null) {
            return;
        }
        BotExecutionContext.BotState state = getOrCreateState(bot.getUniqueId());
        transitionAction(bot, state, StrategicState.ATTACK, durationTicks, s -> {
            s.targetEntity = target;
            s.actionCompleted = false;
        });
    }

    public void eat(Player bot) {
        eat(bot, 0);
    }

    public void eat(Player bot, int durationTicks) {
        if (bot == null) {
            return;
        }
        BotExecutionContext.BotState state = getOrCreateState(bot.getUniqueId());
        transitionAction(bot, state, StrategicState.EAT, durationTicks, s -> {
            s.eatTicksRemaining = EAT_CADENCE_TICKS;
            s.actionCompleted = false;
        });
    }

    public void mine(Player bot, Block block) {
        mine(bot, block, 0);
    }

    public void mine(Player bot, Block block, int durationTicks) {
        if (bot == null || block == null) {
            return;
        }
        BotExecutionContext.BotState state = getOrCreateState(bot.getUniqueId());
        transitionAction(bot, state, StrategicState.MINE, durationTicks, s -> {
            s.targetBlock = block;
            Location blockLoc = block.getLocation();
            s.targetLocation = blockLoc != null ? blockLoc.clone().add(0.5, 0.5, 0.5) : null;
            s.mineTicksRemaining = durationTicks > 0 ? durationTicks : DEFAULT_MINE_TICKS;
            s.actionCompleted = false;
        });
    }

    public void flee(Player bot, Location threat) {
        flee(bot, threat, 0);
    }

    public void flee(Player bot, Location threat, int durationTicks) {
        if (bot == null) {
            return;
        }
        Location botLoc = worldAdapter.getLocation(bot);
        Location threatLoc = (threat != null) ? threat.clone() : botLoc;
        BotExecutionContext.BotState state = getOrCreateState(bot.getUniqueId());
        transitionAction(bot, state, StrategicState.FLEE, durationTicks, s -> {
            s.threatLocation = threatLoc;
            s.targetLocation = physicsEngine.computeFleeDestination(botLoc, threatLoc);
            s.actionCompleted = false;
        });
    }

    public void wander(Player bot) {
        wander(bot, 0);
    }

    public void wander(Player bot, int durationTicks) {
        if (bot == null) {
            return;
        }
        Location botLoc = worldAdapter.getLocation(bot);
        BotExecutionContext.BotState state = getOrCreateState(bot.getUniqueId());
        transitionAction(bot, state, StrategicState.WANDER, durationTicks, s -> {
            s.targetLocation = physicsEngine.pickWanderDestination(botLoc);
            s.actionCompleted = false;
        });
    }

    public void chat(Player bot, String message) {
        chat(bot, message, 0);
    }

    public void chat(Player bot, String message, int durationTicks) {
        if (bot == null) {
            return;
        }
        BotExecutionContext.BotState state = getOrCreateState(bot.getUniqueId());
        transitionAction(bot, state, StrategicState.CHAT, durationTicks, s -> {
            s.pendingChatMessage = message;
            s.actionCompleted = false;
        });
    }

    public void lookAt(Player bot, Location target) {
        lookAt(bot, target, 0);
    }

    public void lookAt(Player bot, Location target, int durationTicks) {
        if (bot == null || target == null) {
            return;
        }
        BotExecutionContext.BotState state = getOrCreateState(bot.getUniqueId());
        transitionAction(bot, state, StrategicState.LOOK_AROUND, durationTicks, s -> {
            s.targetLocation = target.clone();
            s.actionCompleted = false;
        });
    }

    public void cancelCurrentAction(Player bot) {
        if (bot == null) {
            return;
        }
        BotExecutionContext.BotState state = getOrCreateState(bot.getUniqueId());
        StrategicState prevState;
        synchronized (state) {
            prevState = state.strategicState;
        }
        if (prevState != StrategicState.IDLE) {
            actionRegistry.get(prevState).onStop(createContext(bot, state));
        }
        synchronized (state) {
            state.resetForAction(StrategicState.IDLE, 0);
            state.reflexState = ReflexState.NONE;
            state.actionCompleted = true;
        }
        worldAdapter.setSprinting(bot, false);
        worldAdapter.setSneaking(bot, false);
    }

    public void interruptForReflex(Player bot, ReflexState reflexState, Location threatLoc) {
        interruptForReflex(bot, reflexState, null, threatLoc, false);
    }

    public void interruptForReflex(Player bot,
                                   ReflexState reflexState,
                                   Entity threatEntity,
                                   Location threatLoc,
                                   boolean counterAttack) {
        if (bot == null || !worldAdapter.isBotAliveAndOnline(bot)) {
            return;
        }
        UUID botId = bot.getUniqueId();
        ReflexState next = (reflexState != null) ? reflexState : ReflexState.NONE;
        if (next == ReflexState.AMBUSHED || next == ReflexState.LOW_HEALTH_RETREAT) {
            BotExecutionContext.BotState state = getOrCreateState(botId);
            synchronized (state) {
                state.lastSuspendReason = next.name();
            }
            long currentTick = currentBotTick(botId);
            TaskSafetySnapshot safetySnapshot = buildControllerSafetySnapshot(bot, currentTick);
            BotPlanController controller = this.planController;
            TaskExceptionDecision decision = null;
            if (controller != null) {
                TaskExceptionTrigger trigger = resolveReflexTrigger(next, threatEntity);
                decision = controller.handleException(botId, trigger, safetySnapshot);
            }

            boolean mobBlocked = config != null && !config.isEnableMobTargeting()
                    && threatEntity != null && !(threatEntity instanceof Player);
            boolean invulnerableAttacker = ReflexContext.isInvulnerableAttacker(threatEntity);
            boolean decisionAllowsCounter = (decision == null)
                    ? counterAttack
                    : (decision.action() == TaskExceptionAction.COUNTER_ATTACK_THEN_RESUME && counterAttack);

            boolean safeCounterAttack = decisionAllowsCounter
                    && threatEntity != null
                    && !invulnerableAttacker
                    && !mobBlocked
                    && (config == null || config.isAllowCombatDamage())
                    && next == ReflexState.AMBUSHED;

            Location botLoc = worldAdapter.getLocation(bot);
            Location effectiveThreatLoc = threatLoc != null ? threatLoc : botLoc;
            if (safeCounterAttack) {
                if (getCurrentStrategicState(botId) != StrategicState.ATTACK) {
                    attack(bot, threatEntity, 80);
                }
            } else if (next == ReflexState.LOW_HEALTH_RETREAT
                    && safetySnapshot.hasSafeFood()
                    && !isThreatWithinRange(botLoc, effectiveThreatLoc, 5.0)
                    && !hasImmediateThreatNearby(bot, 5.0)) {
                if (getCurrentStrategicState(botId) != StrategicState.EAT) {
                    eat(bot, EatAction.EAT_CADENCE_TICKS);
                }
            } else if (!isInDefensiveState(botId)
                    || getCurrentStrategicState(botId) == StrategicState.ATTACK) {
                int fleeTicks = (decision != null && decision.recoveryDurationTicks() > 0)
                        ? Math.min(decision.recoveryDurationTicks(), DEFAULT_REFLEX_FLEE_DURATION_TICKS)
                        : DEFAULT_REFLEX_FLEE_DURATION_TICKS;
                flee(bot, effectiveThreatLoc, fleeTicks);
            }
        }
        setReflexState(botId, next);
    }

    public void applyDecisions(Map<Player, BatchDecisionResponse.BotCommand> decisions) {
        if (decisions == null || decisions.isEmpty()) {
            return;
        }
        for (Map.Entry<Player, BatchDecisionResponse.BotCommand> entry : decisions.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                applyStrategicDecision(entry.getKey(), entry.getValue());
            }
        }
    }

    // --- DecisionApplier contract ---

    @Override
    public void applyStrategicDecision(Player bot, BatchDecisionResponse.BotCommand command) {
        if (bot == null || command == null || !worldAdapter.isBotAliveAndOnline(bot)) {
            return;
        }
        Location botLoc = worldAdapter.getLocation(bot);
        UUID botId = bot.getUniqueId();
        BotPlanController controller = this.planController;

        GoalType goalType = GoalType.fromString(command.goalType());
        if (goalType != GoalType.NONE && controller != null) {
            if (goalType.isBuildGoal()) {
                if (config == null || config.isAllowBuilding()) {
                    BotGoalPlan existing = controller.getActiveGoal(botId);
                    if (existing == null || existing.getGoalType() != goalType
                            || existing.getPhase() == BotGoalPlan.Phase.COMPLETED
                            || existing.getPhase() == BotGoalPlan.Phase.FAILED) {
                        controller.startGoal(botId, goalType, command.blueprintId());
                    }
                    if (command.sequence() != null && !command.sequence().isEmpty()) {
                        List<BatchDecisionResponse.PlannedStep> seq = command.sequence();
                        enqueueRemainingSteps(controller, botId, seq);
                        applyPlannedStep(bot, seq.get(0));
                    } else {
                        Location dest = resolveTargetLocation(botLoc, command.targetX(), command.targetY(), command.targetZ());
                        executeBuildState(bot, botLoc, dest, command.durationTicks());
                    }
                } else {
                    controller.startTask(botId, goalType, command.targetEntity(), command.blueprintId(), command.targetCount());
                    TaskExceptionDecision decision = controller.handleException(
                            botId,
                            TaskExceptionTrigger.CONFIG_PERMISSION_BLOCKED,
                            buildControllerSafetySnapshot(bot, currentBotTick(botId))
                    );
                    applyFallbackOrActiveTaskStep(bot, botLoc, controller, decision);
                }
                return;
            }

            BotTaskInstance task = controller.startTask(
                    botId, goalType, command.targetEntity(), command.blueprintId(), command.targetCount());
            List<BatchDecisionResponse.PlannedStep> seq = command.sequence();
            if (seq != null && !seq.isEmpty()) {
                enqueueRemainingSteps(controller, botId, seq);
                applyPlannedStep(bot, seq.get(0));
                return;
            }
            if (task != null) {
                List<BatchDecisionResponse.PlannedStep> templateSteps = buildStepsFromTask(botLoc, task);
                if (!templateSteps.isEmpty()) {
                    enqueueRemainingSteps(controller, botId, templateSteps);
                    applyPlannedStep(bot, templateSteps.get(0));
                    return;
                }
            }
        }

        if (command.sequence() != null && !command.sequence().isEmpty() && controller != null) {
            List<BatchDecisionResponse.PlannedStep> seq = command.sequence();
            enqueueRemainingSteps(controller, botId, seq);
            applyPlannedStep(bot, seq.get(0));
            return;
        }

        executeCommandState(
                bot,
                botLoc,
                command.state() != null ? command.state() : StrategicState.IDLE,
                command.targetX(),
                command.targetY(),
                command.targetZ(),
                command.targetEntity(),
                command.chatMessage(),
                command.durationTicks()
        );
    }

    private void enqueueRemainingSteps(BotPlanController controller,
                                       UUID botId,
                                       List<BatchDecisionResponse.PlannedStep> seq) {
        if (seq.size() > 1) {
            controller.enqueueSequence(botId, seq.subList(1, seq.size()), true);
        } else {
            controller.enqueueSequence(botId, List.of(), true);
        }
    }

    private void applyPlannedStep(Player bot, BatchDecisionResponse.PlannedStep step) {
        if (bot == null || step == null) {
            return;
        }
        Location botLoc = worldAdapter.getLocation(bot);
        StrategicState stepState = step.state() != null ? step.state() : StrategicState.IDLE;
        if (stepState == StrategicState.IDLE && step.durationTicks() > 0) {
            BotExecutionContext.BotState state = getOrCreateState(bot.getUniqueId());
            transitionAction(bot, state, StrategicState.IDLE, step.durationTicks(), s -> {
                s.actionCompleted = false;
            });
            return;
        }
        String effectiveTargetEntity = resolveEffectiveTargetEntity(bot.getUniqueId(), stepState, step.targetEntity());
        executeCommandState(
                bot,
                botLoc,
                stepState,
                step.targetX(),
                step.targetY(),
                step.targetZ(),
                effectiveTargetEntity,
                step.chatMessage(),
                step.durationTicks()
        );
    }

    private void executeBuildState(Player bot, Location botLoc, Location dest, int durationTicks) {
        BotExecutionContext.BotState state = getOrCreateState(bot.getUniqueId());
        transitionAction(bot, state, StrategicState.BUILD, durationTicks, s -> {
            s.targetLocation = dest != null ? dest : botLoc;
            s.actionCompleted = false;
        });
    }

    private void executeCommandState(Player bot,
                                     Location botLoc,
                                     StrategicState targetState,
                                     Double targetX,
                                     Double targetY,
                                     Double targetZ,
                                     String targetEntity,
                                     String chatMessage,
                                     int durationTicks) {
        switch (targetState) {
            case IDLE -> cancelCurrentAction(bot);
            case MOVE_TO -> {
                Location dest = resolveTargetLocation(botLoc, targetX, targetY, targetZ);
                moveTo(bot, dest, durationTicks);
            }
            case WANDER -> {
                if (targetX != null || targetZ != null) {
                    Location dest = resolveTargetLocation(botLoc, targetX, targetY, targetZ);
                    BotExecutionContext.BotState state = getOrCreateState(bot.getUniqueId());
                    transitionAction(bot, state, StrategicState.WANDER, durationTicks, s -> {
                        s.targetLocation = dest;
                        s.actionCompleted = false;
                    });
                } else {
                    wander(bot, durationTicks);
                }
            }
            case MINE -> {
                boolean hasCoords = targetX != null || targetY != null || targetZ != null;
                Location targetLoc = hasCoords ? resolveTargetLocation(botLoc, targetX, targetY, targetZ) : null;
                Block block = null;
                if (targetLoc != null && targetLoc.getWorld() != null
                        && physicsEngine.isBlockChunkLoaded(targetLoc.getWorld(), targetLoc.getBlockX(), targetLoc.getBlockZ())) {
                    block = targetLoc.getWorld().getBlockAt(targetLoc);
                }
                if (block != null) {
                    mine(bot, block, durationTicks);
                } else {
                    BotExecutionContext.BotState state = getOrCreateState(bot.getUniqueId());
                    transitionAction(bot, state, StrategicState.MINE, durationTicks, s -> {
                        s.targetLocation = targetLoc;
                        s.mineTicksRemaining = durationTicks > 0 ? durationTicks : DEFAULT_MINE_TICKS;
                        s.actionCompleted = false;
                    });
                }
            }
            case GATHER -> {
                String effectiveTarget = resolveEffectiveTargetEntity(bot.getUniqueId(), StrategicState.GATHER, targetEntity);
                Entity target = resolveTargetEntity(bot, effectiveTarget);
                boolean hasCoords = targetX != null || targetY != null || targetZ != null;
                if (target == null && !hasCoords && isSheepGatherTask(bot.getUniqueId(), effectiveTarget)) {
                    cancelCurrentAction(bot);
                    advancePlanAfterActionFinish(bot, StrategicState.GATHER, "no_resource_found");
                    return;
                }
                Location dest = hasCoords
                        ? resolveTargetLocation(botLoc, targetX, targetY, targetZ)
                        : (target != null ? target.getLocation() : null);
                BotExecutionContext.BotState state = getOrCreateState(bot.getUniqueId());
                transitionAction(bot, state, StrategicState.GATHER, durationTicks, s -> {
                    s.targetEntity = target;
                    s.targetLocation = dest;
                    s.actionCompleted = false;
                });
            }
            case ATTACK -> {
                String effectiveTarget = resolveEffectiveTargetEntity(bot.getUniqueId(), StrategicState.ATTACK, targetEntity);
                Entity target = resolveTargetEntity(bot, effectiveTarget);
                boolean mobBlocked = config != null && !config.isEnableMobTargeting()
                        && target != null && !(target instanceof Player);
                if (target != null && !ReflexContext.isInvulnerableAttacker(target) && !mobBlocked) {
                    attack(bot, target, durationTicks);
                } else {
                    cancelCurrentAction(bot);
                    String outcome = (target != null && ReflexContext.isInvulnerableAttacker(target))
                            ? "invulnerable_target"
                            : (mobBlocked ? "config_blocked" : "no_resource_found");
                    advancePlanAfterActionFinish(bot, StrategicState.ATTACK, outcome);
                }
            }
            case FLEE -> {
                Entity threatEntity = resolveTargetEntity(bot, targetEntity);
                Location threat = (threatEntity != null)
                        ? threatEntity.getLocation()
                        : resolveTargetLocation(botLoc, targetX, targetY, targetZ);
                flee(bot, threat, durationTicks);
            }
            case EAT -> eat(bot, durationTicks);
            case CHAT -> chat(bot, chatMessage, durationTicks);
            case LOOK_AROUND -> {
                Location lookTarget = (targetX != null || targetY != null || targetZ != null)
                        ? resolveTargetLocation(botLoc, targetX, targetY, targetZ)
                        : physicsEngine.pickRandomLookLocation(botLoc);
                lookAt(bot, lookTarget, durationTicks);
            }
            case FOLLOW -> {
                Entity target = resolveTargetEntity(bot, targetEntity);
                BotExecutionContext.BotState state = getOrCreateState(bot.getUniqueId());
                transitionAction(bot, state, StrategicState.FOLLOW, durationTicks, s -> {
                    s.targetEntity = target;
                    s.targetLocation = (target != null) ? target.getLocation()
                            : resolveTargetLocation(botLoc, targetX, targetY, targetZ);
                    s.actionCompleted = (target == null && s.targetLocation == null);
                });
            }
            case SOCIALIZE -> {
                Entity target = resolveTargetEntity(bot, targetEntity);
                BotExecutionContext.BotState state = getOrCreateState(bot.getUniqueId());
                transitionAction(bot, state, StrategicState.SOCIALIZE, durationTicks > 0 ? durationTicks : 40, s -> {
                    s.targetEntity = target;
                    s.targetLocation = (target != null) ? target.getLocation()
                            : physicsEngine.pickRandomLookLocation(botLoc);
                    s.pendingChatMessage = chatMessage;
                    s.actionCompleted = false;
                });
            }
            case BUILD -> {
                Location dest = resolveTargetLocation(botLoc, targetX, targetY, targetZ);
                executeBuildState(bot, botLoc, dest, durationTicks);
            }
        }
    }

    @Override
    public StrategicState getCurrentStrategicState(UUID botId) {
        if (botId == null) {
            return StrategicState.IDLE;
        }
        BotExecutionContext.BotState state = botStates.get(botId);
        if (state == null) {
            return StrategicState.IDLE;
        }
        synchronized (state) {
            return state.strategicState;
        }
    }

    @Override
    public ReflexState getCurrentReflexState(UUID botId) {
        if (botId == null) {
            return ReflexState.NONE;
        }
        BotExecutionContext.BotState state = botStates.get(botId);
        if (state == null) {
            return ReflexState.NONE;
        }
        synchronized (state) {
            return state.reflexState;
        }
    }

    @Override
    public boolean isActionCompleted(UUID botId) {
        if (botId == null) {
            return true;
        }
        BotExecutionContext.BotState state = botStates.get(botId);
        if (state == null) {
            return true;
        }
        synchronized (state) {
            return state.actionCompleted;
        }
    }

    public boolean isInDefensiveState(UUID botId) {
        if (botId == null) {
            return false;
        }
        BotExecutionContext.BotState state = botStates.get(botId);
        if (state == null) {
            return false;
        }
        synchronized (state) {
            return state.strategicState == StrategicState.FLEE
                    || state.strategicState == StrategicState.EAT
                    || state.reflexState == ReflexState.AMBUSHED
                    || state.reflexState == ReflexState.LOW_HEALTH_RETREAT;
        }
    }

    public void removeBot(UUID botId) {
        if (botId != null) {
            botStates.remove(botId);
            botTickCounters.remove(botId);
            handlingPlanFailure.remove(botId);
            motionHumanizer.removeBot(botId);
            equipmentManager.removeBot(botId);
            chatCooldowns.removeBot(botId);
            BotPlanController controller = this.planController;
            if (controller != null) {
                controller.removeBot(botId);
            }
        }
    }

    public void clearAll() {
        botStates.clear();
        botTickCounters.clear();
        handlingPlanFailure.clear();
        motionHumanizer.clear();
        equipmentManager.clearAll();
        chatCooldowns.clear();
    }

    public void tickAll(Collection<? extends Player> bots) {
        if (bots == null || bots.isEmpty()) {
            return;
        }
        for (Player bot : bots) {
            if (bot != null) {
                tickBot(bot);
            }
        }
    }

    /**
     * Executes one server tick of vertical physics, periodic equipment checks, reflex overrides,
     * motion playback, active action strategy, and sequence/goal advancement.
     */
    public void tickBot(Player bot) {
        if (bot == null || !worldAdapter.isBotAliveAndOnline(bot)) {
            return;
        }
        if (!isWorldActive(bot)) {
            return;
        }

        UUID botId = bot.getUniqueId();
        long currentTick = nextBotTick(botId);
        if (config != null && !config.isEnableHunger() && worldAdapter.getFoodLevel(bot) < 20) {
            try {
                bot.setFoodLevel(20);
                bot.setSaturation(5.0f);
            } catch (Throwable ignored) {
            }
        }
        equipmentManager.onTick(botId);
        equipmentManager.equipBestArmorAndOffhand(bot);

        Location currentLoc = worldAdapter.getLocation(bot);
        if (currentLoc == null) {
            return;
        }

        BotExecutionContext.BotState state = getOrCreateState(botId);
        currentLoc = physicsEngine.tickVerticalPhysics(bot, currentLoc, state);

        if (currentLoc.getWorld() != null
                && !physicsEngine.canStandAt(currentLoc.getWorld(), currentLoc.getX(), currentLoc.getY(), currentLoc.getZ())) {
            Location escape = physicsEngine.findSuffocationEscape(currentLoc.getWorld(), currentLoc);
            if (escape != null) {
                worldAdapter.teleportAndRotate(bot, escape);
                currentLoc = escape;
                AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                        "Escaped suffocation for %s to (%.1f, %.1f, %.1f)",
                        bot.getName(), escape.getX(), escape.getY(), escape.getZ());
            }
        }

        StrategicState strategicSnapshot = StrategicState.IDLE;
        ReflexState reflexSnapshot = ReflexState.NONE;
        StrategicState expiredState = null;
        int expiredDuration = 0;
        int elapsedSnapshot = 0;

        synchronized (state) {
            if (state.maxDurationTicks > 0 && state.elapsedTicks >= state.maxDurationTicks) {
                expiredState = state.strategicState;
                expiredDuration = state.maxDurationTicks;
            } else {
                state.elapsedTicks++;
                if (state.attackCooldownTicks > 0) {
                    state.attackCooldownTicks--;
                }
                strategicSnapshot = state.strategicState;
                reflexSnapshot = state.reflexState;
                elapsedSnapshot = state.elapsedTicks;
            }
        }

        if (expiredState != null) {
            if (expiredState != StrategicState.IDLE) {
                actionRegistry.get(expiredState).onStop(createContext(bot, state));
            }
            synchronized (state) {
                state.resetForAction(StrategicState.IDLE, 0);
                if (expiredState == StrategicState.ATTACK || expiredState == StrategicState.FLEE) {
                    state.reflexState = ReflexState.NONE;
                }
                state.actionCompleted = true;
            }
            worldAdapter.setSprinting(bot, false);
            AiDebugTracer.trace(AiDebugTracer.Category.ACTION, logger,
                    "Bot %s action %s expired after %d ticks",
                    bot.getName(), expiredState.name(), expiredDuration);
            advancePlanAfterActionFinish(bot, expiredState, "expired");
            return;
        }

        if ((strategicSnapshot == StrategicState.MINE
                || strategicSnapshot == StrategicState.GATHER
                || strategicSnapshot == StrategicState.BUILD)
                && (elapsedSnapshot % 10 == 0)) {
            worldAdapter.collectNearbyDrops(bot, 3.5);
        }

        ContextVector contextVector = buildLightweightContext(bot, currentLoc);
        MotionClip.TickFrame frame = motionHumanizer.nextFrame(botId, contextVector, strategicSnapshot);

        if (reflexSnapshot == ReflexState.UNSTUCK) {
            physicsEngine.performUnstuckStep(bot, currentLoc);
            resetMoveHeading(bot);
            synchronized (state) {
                state.reflexState = ReflexState.NONE;
            }
            return;
        }
        if (reflexSnapshot == ReflexState.AVOID_HAZARD) {
            physicsEngine.performHazardAvoidStep(bot, currentLoc);
            synchronized (state) {
                state.reflexState = ReflexState.NONE;
            }
            return;
        }
        if (reflexSnapshot == ReflexState.SWIMMING) {
            physicsEngine.performSwimBuoyancy(bot, currentLoc);
            if (currentLoc.getWorld() != null) {
                currentLoc = currentLoc.clone().add(0.0, 0.12, 0.0);
            }
        }

        BotPlanController controller = this.planController;
        if (controller != null) {
            controller.tickWatchdog(botId, strategicSnapshot, currentTick);
        }

        BotAction action = actionRegistry.get(strategicSnapshot);
        BotExecutionContext execContext = createContext(bot, state);
        execContext.setCurrentLocation(currentLoc);
        execContext.setTickFrame(frame);

        boolean keepRunning = action.onTick(execContext);
        if (!keepRunning) {
            action.onStop(execContext);
            synchronized (state) {
                if (state.strategicState == strategicSnapshot) {
                    state.resetForAction(StrategicState.IDLE, 0);
                    if (strategicSnapshot == StrategicState.ATTACK || strategicSnapshot == StrategicState.FLEE) {
                        state.reflexState = ReflexState.NONE;
                    }
                    state.actionCompleted = true;
                }
            }
            AiDebugTracer.trace(AiDebugTracer.Category.ACTION, logger,
                    "Bot %s finished action %s -> IDLE", bot.getName(), strategicSnapshot.name());
            advancePlanAfterActionFinish(bot, strategicSnapshot, "completed");
        } else if (strategicSnapshot == StrategicState.IDLE) {
            advancePlanAfterActionFinish(bot, null, null);
        }
    }

    /**
     * Lightweight snapshot of bot safety state used before resuming suspended plans/tasks.
     */
    public record SafetySnapshotData(double healthRatio, int foodLevel, boolean hasSafeFood, boolean hasImmediateThreat) {
    }

    /**
     * Captures current health, hunger, food availability, and nearby threat status for {@code bot}.
     */
    public SafetySnapshotData buildSafetySnapshotData(Player bot) {
        if (bot == null) {
            return new SafetySnapshotData(1.0, 20, false, false);
        }
        return new SafetySnapshotData(
                worldAdapter.getHealthRatio(bot),
                worldAdapter.getFoodLevel(bot),
                hasSafeFood(bot),
                hasImmediateThreatNearby(bot, ReflexContext.THREAT_SCAN_RADIUS)
        );
    }

    /**
     * Returns {@code true} when {@code bot} carries at least one safe edible item in its inventory.
     */
    public boolean hasSafeFood(Player bot) {
        return bot != null && equipmentManager.hasSafeFood(bot);
    }

    /**
     * Returns {@code true} when an active hostile entity or mortal hostile player is within {@code radius}.
     */
    public boolean hasImmediateThreatNearby(Player bot, double radius) {
        if (bot == null || !Double.isFinite(radius) || radius <= 0.0) {
            return false;
        }
        Location botLoc = worldAdapter.getLocation(bot);
        if (botLoc == null || botLoc.getWorld() == null) {
            return false;
        }
        List<Entity> nearby = worldAdapter.getNearbyEntities(bot, radius, radius, radius);
        if (nearby == null || nearby.isEmpty()) {
            return false;
        }
        double maxDistSq = radius * radius;
        UUID botId = bot.getUniqueId();
        for (Entity entity : nearby) {
            if (entity == null || Objects.equals(botId, entity.getUniqueId())
                    || !entity.isValid() || entity.isDead()) {
                continue;
            }
            if (ReflexContext.isInvulnerableAttacker(entity)) {
                continue;
            }
            Location entityLoc = entity.getLocation();
            if (entityLoc == null || !Objects.equals(botLoc.getWorld(), entityLoc.getWorld())) {
                continue;
            }
            if (botLoc.distanceSquared(entityLoc) > maxDistSq) {
                continue;
            }
            if (entity instanceof Monster || entity instanceof Slime || entity instanceof Phantom
                    || entity instanceof Ghast || entity instanceof Hoglin) {
                return true;
            }
        }
        return false;
    }

    private void advancePlanAfterActionFinish(Player bot, StrategicState finishedState, String outcome) {
        BotPlanController controller = this.planController;
        if (controller == null || bot == null) {
            return;
        }
        UUID botId = bot.getUniqueId();
        if (finishedState != null && finishedState != StrategicState.IDLE) {
            controller.recordActionOutcome(botId, finishedState.name(), "", outcome != null ? outcome : "ok");
        }

        long currentTick = currentBotTick(botId);
        TaskSafetySnapshot safetySnapshot = buildControllerSafetySnapshot(bot, currentTick);

        if (isFailureOutcome(outcome)) {
            if (!handlingPlanFailure.add(botId)) {
                return;
            }
            try {
                TaskExceptionTrigger trigger = mapFailureOutcomeToTrigger(outcome);
                TaskExceptionDecision decision = controller.handleException(botId, trigger, safetySnapshot);
                applyFallbackOrActiveTaskStep(bot, worldAdapter.getLocation(bot), controller, decision);
                return;
            } finally {
                handlingPlanFailure.remove(botId);
            }
        }

        if (finishedState == StrategicState.FLEE
                && safetySnapshot.healthRatio() <= safetySnapshot.retreatThreshold()
                && safetySnapshot.hasSafeFood()
                && !safetySnapshot.immediateThreatNearby()) {
            eat(bot, EatAction.EAT_CADENCE_TICKS);
            return;
        }
        if (finishedState == StrategicState.EAT
                && safetySnapshot.healthRatio() <= safetySnapshot.retreatThreshold()
                && safetySnapshot.hasSafeFood()
                && !safetySnapshot.immediateThreatNearby()) {
            eat(bot, EatAction.EAT_CADENCE_TICKS);
            return;
        }

        if (isInDefensiveState(botId)) {
            return;
        }

        BatchDecisionResponse.PlannedStep nextStep = controller.pollNextStep(botId);
        if (nextStep != null) {
            if (finishedState != null && finishedState != StrategicState.IDLE) {
                BotTaskInstance activeTask = controller.getActiveTask(botId);
                if (activeTask != null) {
                    activeTask.advanceStep();
                }
            }
            applyPlannedStep(bot, nextStep);
            return;
        }

        if (finishedState != null && finishedState != StrategicState.IDLE) {
            BotTaskInstance activeTask = controller.getActiveTask(botId);
            if (activeTask != null) {
                if (activeTask.advanceStep() && activeTask.currentStep() != null) {
                    BatchDecisionResponse.PlannedStep nextTaskStep = toPlannedStepForBot(worldAdapter.getLocation(bot), activeTask);
                    if (nextTaskStep != null) {
                        applyPlannedStep(bot, nextTaskStep);
                        return;
                    }
                } else {
                    controller.completeOrClearTask(botId);
                }
            }
        }

        if (controller.resumeSuspendedIfSafe(botId, safetySnapshot)) {
            BotExecutionContext.BotState state = botStates.get(botId);
            if (state != null) {
                synchronized (state) {
                    state.lastSuspendReason = "";
                }
            }
            BatchDecisionResponse.PlannedStep resumedStep = controller.pollNextStep(botId);
            if (resumedStep != null) {
                applyPlannedStep(bot, resumedStep);
                return;
            }
            BotTaskInstance resumedTask = controller.getActiveTask(botId);
            if (resumedTask != null && resumedTask.currentStep() != null) {
                BatchDecisionResponse.PlannedStep taskStep = toPlannedStepForBot(worldAdapter.getLocation(bot), resumedTask);
                if (taskStep != null) {
                    applyPlannedStep(bot, taskStep);
                    return;
                }
            }
            BotGoalPlan resumedGoal = controller.getActiveGoal(botId);
            if (resumedGoal != null && resumedGoal.getGoalType().isBuildGoal()
                    && resumedGoal.getPhase() != BotGoalPlan.Phase.COMPLETED
                    && resumedGoal.getPhase() != BotGoalPlan.Phase.FAILED) {
                executeBuildState(bot, worldAdapter.getLocation(bot), null, 0);
            }
        }
    }

    private long nextBotTick(UUID botId) {
        return botTickCounters.computeIfAbsent(botId, ignored -> new AtomicLong(0L)).incrementAndGet();
    }

    private long currentBotTick(UUID botId) {
        AtomicLong counter = botTickCounters.get(botId);
        return counter != null ? counter.get() : 0L;
    }

    private TaskSafetySnapshot buildControllerSafetySnapshot(Player bot, long currentTick) {
        SafetySnapshotData data = buildSafetySnapshotData(bot);
        double retreatThreshold = motionHumanizer.currentProfile().getRetreatHealthThreshold();
        return new TaskSafetySnapshot(
                data.healthRatio(),
                retreatThreshold,
                data.foodLevel(),
                data.hasSafeFood(),
                data.hasImmediateThreat(),
                currentTick
        );
    }

    private static TaskExceptionTrigger resolveReflexTrigger(ReflexState reflexState, Entity threatEntity) {
        if (reflexState == ReflexState.LOW_HEALTH_RETREAT) {
            return TaskExceptionTrigger.LOW_HEALTH;
        }
        if (ReflexContext.isInvulnerableAttacker(threatEntity)) {
            return TaskExceptionTrigger.ATTACKED_BY_INVULNERABLE;
        }
        if (threatEntity instanceof Player) {
            return TaskExceptionTrigger.AMBUSHED_BY_PLAYER;
        }
        return TaskExceptionTrigger.AMBUSHED_BY_MOB;
    }

    private static boolean isThreatWithinRange(Location botLoc, Location threatLoc, double maxBlocks) {
        if (botLoc == null || threatLoc == null || !Objects.equals(botLoc.getWorld(), threatLoc.getWorld())) {
            return false;
        }
        return botLoc.distanceSquared(threatLoc) <= maxBlocks * maxBlocks;
    }

    private static boolean isFailureOutcome(String outcome) {
        return "no_resource_found".equals(outcome)
                || "target_invalid".equals(outcome)
                || "invulnerable_target".equals(outcome)
                || "config_blocked".equals(outcome);
    }

    private static TaskExceptionTrigger mapFailureOutcomeToTrigger(String outcome) {
        if ("no_resource_found".equals(outcome)) {
            return TaskExceptionTrigger.NO_RESOURCE_FOUND;
        }
        if ("invulnerable_target".equals(outcome)) {
            return TaskExceptionTrigger.ATTACKED_BY_INVULNERABLE;
        }
        if ("config_blocked".equals(outcome)) {
            return TaskExceptionTrigger.CONFIG_PERMISSION_BLOCKED;
        }
        return TaskExceptionTrigger.TARGET_LOST_OR_INVALID;
    }

    private void applyFallbackOrActiveTaskStep(Player bot,
                                               Location botLoc,
                                               BotPlanController controller,
                                               TaskExceptionDecision decision) {
        if (bot == null || controller == null || decision == null) {
            return;
        }
        UUID botId = bot.getUniqueId();
        if (decision.action() == TaskExceptionAction.SWITCH_FALLBACK_GOAL) {
            BotTaskInstance fallbackTask = controller.getActiveTask(botId);
            if (fallbackTask != null) {
                List<BatchDecisionResponse.PlannedStep> steps = buildStepsFromTask(botLoc, fallbackTask);
                if (!steps.isEmpty()) {
                    enqueueRemainingSteps(controller, botId, steps);
                    applyPlannedStep(bot, steps.get(0));
                }
            }
        } else if (decision.action() == TaskExceptionAction.SKIP_TO_NEXT_STEP) {
            BatchDecisionResponse.PlannedStep nextQueued = controller.pollNextStep(botId);
            if (nextQueued != null) {
                applyPlannedStep(bot, nextQueued);
                return;
            }
            BotTaskInstance activeTask = controller.getActiveTask(botId);
            if (activeTask != null && activeTask.currentStep() != null) {
                BatchDecisionResponse.PlannedStep step = toPlannedStepForBot(botLoc, activeTask);
                if (step != null) {
                    applyPlannedStep(bot, step);
                }
            }
        }
    }

    private List<BatchDecisionResponse.PlannedStep> buildStepsFromTask(Location botLoc, BotTaskInstance task) {
        if (task == null || task.getTemplate() == null || task.getTemplate().steps().isEmpty()) {
            return List.of();
        }
        List<TaskStepSpec> specs = task.getTemplate().steps();
        List<BatchDecisionResponse.PlannedStep> steps = new ArrayList<>(specs.size());
        for (int i = Math.max(0, task.getCurrentStepIndex()); i < specs.size(); i++) {
            steps.add(toPlannedStepForBot(botLoc, task, specs.get(i)));
        }
        return steps;
    }

    private BatchDecisionResponse.PlannedStep toPlannedStepForBot(Location botLoc, BotTaskInstance task) {
        return toPlannedStepForBot(botLoc, task, task.currentStep());
    }

    private BatchDecisionResponse.PlannedStep toPlannedStepForBot(Location botLoc,
                                                                  BotTaskInstance task,
                                                                  TaskStepSpec spec) {
        if (task == null || spec == null) {
            return null;
        }
        Double tx = null;
        Double ty = null;
        Double tz = null;
        if (botLoc != null && (spec.state() == StrategicState.MOVE_TO || spec.state() == StrategicState.WANDER)) {
            Location dest = physicsEngine.pickWanderDestination(botLoc);
            if (dest != null) {
                tx = dest.getX();
                ty = dest.getY();
                tz = dest.getZ();
            }
        }
        return task.toPlannedStep(spec, tx, ty, tz);
    }

    private String resolveEffectiveTargetEntity(UUID botId, StrategicState state, String explicitTarget) {
        if (explicitTarget != null && !explicitTarget.isBlank()) {
            return explicitTarget;
        }
        BotPlanController controller = this.planController;
        if (controller == null || botId == null) {
            return explicitTarget;
        }
        BotTaskInstance activeTask = controller.getActiveTask(botId);
        if (activeTask == null) {
            return explicitTarget;
        }
        if (state == StrategicState.GATHER) {
            if (activeTask.getGoalType() == GoalType.GATHER_WOOL) {
                return (activeTask.getTargetName() != null && !activeTask.getTargetName().isBlank())
                        ? activeTask.getTargetName()
                        : "@sheep";
            }
            return activeTask.resolveCurrentEntityHint();
        }
        if (state == StrategicState.ATTACK) {
            String hint = activeTask.resolveCurrentEntityHint();
            if (hint != null && !hint.isBlank()) {
                return hint;
            }
            return switch (activeTask.getGoalType()) {
                case HUNT_PLAYER -> "@mortal_player";
                case HARVEST_ANIMALS -> "@animal";
                case HUNT_MOBS -> "@hostile";
                default -> explicitTarget;
            };
        }
        if (state == StrategicState.FOLLOW || state == StrategicState.SOCIALIZE) {
            return activeTask.resolveCurrentEntityHint();
        }
        return explicitTarget;
    }

    private boolean isSheepGatherTask(UUID botId, String targetEntity) {
        if (targetEntity != null && ("@sheep".equalsIgnoreCase(targetEntity.trim())
                || "sheep".equalsIgnoreCase(targetEntity.trim()))) {
            return true;
        }
        BotPlanController controller = this.planController;
        if (controller == null || botId == null) {
            return false;
        }
        BotTaskInstance activeTask = controller.getActiveTask(botId);
        return activeTask != null && activeTask.getGoalType() == GoalType.GATHER_WOOL;
    }

    // --- Package-private hooks for BotReflexMonitor ---

    void setReflexState(UUID botId, ReflexState reflexState) {
        if (botId == null) {
            return;
        }
        BotExecutionContext.BotState state = getOrCreateState(botId);
        synchronized (state) {
            state.reflexState = (reflexState != null) ? reflexState : ReflexState.NONE;
        }
    }

    boolean isTryingToMove(UUID botId) {
        if (botId == null) {
            return false;
        }
        BotExecutionContext.BotState state = botStates.get(botId);
        if (state == null) {
            return false;
        }
        synchronized (state) {
            if (state.actionCompleted) {
                return false;
            }
            return switch (state.strategicState) {
                case MOVE_TO, WANDER, FLEE, GATHER, FOLLOW, ATTACK -> true;
                default -> false;
            };
        }
    }

    void resetMoveHeading(Player bot) {
        if (bot == null) {
            return;
        }
        Location loc = worldAdapter.getLocation(bot);
        BotExecutionContext.BotState state = botStates.get(bot.getUniqueId());
        if (state == null || loc == null) {
            return;
        }
        synchronized (state) {
            if (state.strategicState == StrategicState.WANDER) {
                state.targetLocation = physicsEngine.pickWanderDestination(loc);
            }
        }
    }

    boolean isInBotWorld(Player bot) {
        return physicsEngine.isInBotWorld(bot);
    }

    boolean isAvoidBotworldGravity() {
        return physicsEngine.isAvoidBotworldGravity();
    }

    static boolean isCommandAllowed(String command, List<String> allowedCommands) {
        return BotExecutionContext.isCommandAllowed(command, allowedCommands);
    }

    static String sanitizeText(String raw) {
        return BotExecutionContext.sanitizeText(raw);
    }

    private void transitionAction(Player bot,
                                  BotExecutionContext.BotState state,
                                  StrategicState nextState,
                                  int durationTicks,
                                  java.util.function.Consumer<BotExecutionContext.BotState> configurator) {
        StrategicState prevState;
        synchronized (state) {
            prevState = state.strategicState;
        }
        if (prevState != StrategicState.IDLE && prevState != nextState) {
            actionRegistry.get(prevState).onStop(createContext(bot, state));
        }
        synchronized (state) {
            state.resetForAction(nextState, durationTicks);
            configurator.accept(state);
        }
        AiDebugTracer.trace(AiDebugTracer.Category.ACTION, logger,
                "Bot %s action transition %s -> %s (duration=%d)",
                bot.getName(), prevState.name(), nextState.name(), durationTicks);
        actionRegistry.get(nextState).onStart(createContext(bot, state));
    }

    private BotExecutionContext createContext(Player bot, BotExecutionContext.BotState state) {
        return new BotExecutionContext(
                bot,
                state,
                worldAdapter,
                physicsEngine,
                equipmentManager,
                motionHumanizer,
                config,
                behaviorBank,
                chatCooldowns,
                behaviorChatHandler,
                logger,
                planController
        );
    }

    private boolean isWorldActive(Player bot) {
        if (config == null) {
            return true;
        }
        List<String> activeWorlds = config.getActiveWorlds();
        if (activeWorlds == null || activeWorlds.isEmpty()) {
            return true;
        }
        String worldName = worldAdapter.getWorldName(bot);
        for (String allowed : activeWorlds) {
            if (allowed != null && allowed.equalsIgnoreCase(worldName)) {
                return true;
            }
        }
        return false;
    }

    private Location resolveTargetLocation(Location origin, Double targetX, Double targetY, Double targetZ) {
        if (origin == null) {
            return null;
        }
        double x = targetX != null ? targetX : origin.getX();
        double y = targetY != null ? targetY : origin.getY();
        double z = targetZ != null ? targetZ : origin.getZ();
        return new Location(origin.getWorld(), x, y, z, origin.getYaw(), origin.getPitch());
    }

    private Entity resolveTargetEntity(Player bot, String targetEntity) {
        if (targetEntity != null) {
            return worldAdapter.findEntity(bot, targetEntity, 24.0);
        }
        return null;
    }

    private ContextVector buildLightweightContext(Player bot, Location loc) {
        double healthRatio = worldAdapter.getHealthRatio(bot);
        double foodRatio = Math.max(0.0, Math.min(1.0, worldAdapter.getFoodLevel(bot) / 20.0));
        double frontBlocked = 0.0;
        World world = loc.getWorld();
        if (world != null) {
            double rad = Math.toRadians(loc.getYaw());
            int ax = (int) Math.floor(loc.getX() - Math.sin(rad));
            int ay = (int) Math.floor(loc.getY());
            int az = (int) Math.floor(loc.getZ() + Math.cos(rad));
            if (physicsEngine.isBlockChunkLoaded(world, ax, az)
                    && worldAdapter.isSolidBlock(world, ax, ay, az)) {
                frontBlocked = 1.0;
            }
        }
        return new ContextVector(healthRatio, foodRatio, 1.0, 0.0, frontBlocked, 0.0);
    }

    private BotExecutionContext.BotState getOrCreateState(UUID botId) {
        return botStates.computeIfAbsent(Objects.requireNonNull(botId, "botId"),
                ignored -> new BotExecutionContext.BotState());
    }

    private static BotWorldAdapter wrapWorldAdapter(org.phantam.fozminespoofcore.ai.executor.world.BotWorldAdapter adapter) {
        if (adapter == null) {
            return new BukkitBotWorldAdapter();
        }
        if (adapter instanceof BotWorldAdapter compat) {
            return compat;
        }
        return new BotWorldAdapter() {
            @Override public Location getLocation(Player bot) { return adapter.getLocation(bot); }
            @Override public void teleportAndRotate(Player bot, Location destination) { adapter.teleportAndRotate(bot, destination); }
            @Override public void setRotation(Player bot, float yaw, float pitch) { adapter.setRotation(bot, yaw, pitch); }
            @Override public void setVelocity(Player bot, org.bukkit.util.Vector velocity) { adapter.setVelocity(bot, velocity); }
            @Override public org.bukkit.util.Vector getVelocity(Player bot) { return adapter.getVelocity(bot); }
            @Override public void setSprinting(Player bot, boolean sprinting) { adapter.setSprinting(bot, sprinting); }
            @Override public void setSneaking(Player bot, boolean sneaking) { adapter.setSneaking(bot, sneaking); }
            @Override public void swingMainHand(Player bot) { adapter.swingMainHand(bot); }
            @Override public boolean isChunkLoaded(World world, int chunkX, int chunkZ) { return adapter.isChunkLoaded(world, chunkX, chunkZ); }
            @Override public boolean isSolidBlock(World world, int x, int y, int z) { return adapter.isSolidBlock(world, x, y, z); }
            @Override public boolean isPassableBlock(World world, int x, int y, int z) { return adapter.isPassableBlock(world, x, y, z); }
            @Override public boolean isWater(World world, int x, int y, int z) { return adapter.isWater(world, x, y, z); }
            @Override public boolean isHazardBlock(World world, int x, int y, int z) { return adapter.isHazardBlock(world, x, y, z); }
            @Override public boolean hasSolidGroundBelow(Location loc) { return adapter.hasSolidGroundBelow(loc); }
            @Override public boolean breakBlock(Player bot, Block block) { return adapter.breakBlock(bot, block); }
            @Override public void playBlockHitEffect(Player bot, Block block) { adapter.playBlockHitEffect(bot, block); }
            @Override public List<Entity> getNearbyEntities(Player bot, double rx, double ry, double rz) { return adapter.getNearbyEntities(bot, rx, ry, rz); }
            @Override public Entity findEntity(Player bot, String targetIdentifier, double radius) { return adapter.findEntity(bot, targetIdentifier, radius); }
            @Override public void attackEntity(Player bot, Entity target, boolean applyDamage) { adapter.attackEntity(bot, target, applyDamage); }
            @Override public boolean tryConsumeHeldFood(Player bot) { return adapter.tryConsumeHeldFood(bot); }
            @Override public void playEatAnimationTick(Player bot) { adapter.playEatAnimationTick(bot); }
            @Override public void sendChat(Player bot, String message) { adapter.sendChat(bot, message); }
            @Override public boolean performCommand(Player bot, String cmd) { return adapter.performCommand(bot, cmd); }
            @Override public boolean isBotAliveAndOnline(Player bot) { return adapter.isBotAliveAndOnline(bot); }
            @Override public String getWorldName(Player bot) { return adapter.getWorldName(bot); }
            @Override public double getHealthRatio(Player bot) { return adapter.getHealthRatio(bot); }
            @Override public int getFoodLevel(Player bot) { return adapter.getFoodLevel(bot); }
            @Override public Material getBlockType(World world, int x, int y, int z) { return adapter.getBlockType(world, x, y, z); }
            @Override public boolean placeBlock(Player bot, int x, int y, int z, Material material) { return adapter.placeBlock(bot, x, y, z, material); }
            @Override public int collectNearbyDrops(Player bot, double radius) { return adapter.collectNearbyDrops(bot, radius); }
            @Override public void applyFallDamage(Player bot, double damage) { adapter.applyFallDamage(bot, damage); }
            @Override public boolean craftPlanksFromLogs(Player bot, int targetPlanks) { return adapter.craftPlanksFromLogs(bot, targetPlanks); }
            @Override public boolean shearEntity(Player bot, Entity target) { return adapter.shearEntity(bot, target); }
            @Override public Block findNearestBlock(Player bot, int hRadius, int vRadius, java.util.function.Predicate<Material> matcher) { return adapter.findNearestBlock(bot, hRadius, vRadius, matcher); }
        };
    }
}
