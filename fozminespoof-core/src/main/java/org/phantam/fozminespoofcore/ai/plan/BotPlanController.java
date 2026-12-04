package org.phantam.fozminespoofcore.ai.plan;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionResponse;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

/**
 * Coordinates per-bot multi-step action sequences, active build {@link BotGoalPlan}s,
 * template-driven {@link BotTaskInstance} lifecycles, exception handling, suspend/resume safety gates,
 * watchdog stall recovery, episodic {@link BotActionMemory}, collaborative building detection,
 * and proactive autonomous plan generation.
 */
public class BotPlanController {

    public static final long MIN_SUSPEND_COOLDOWN_TICKS = 40L;
    public static final long SUSPEND_ESCAPE_HATCH_TICKS = 200L;
    public static final int WATCHDOG_IDLE_STALL_TICKS = 40;

    private final AiBehaviorConfig config;
    private final Logger logger;
    private final BotActionMemory memory;
    private final ConcurrentHashMap<UUID, Deque<BatchDecisionResponse.PlannedStep>> sequenceQueues =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Deque<BatchDecisionResponse.PlannedStep>> suspendedSequences =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, BotGoalPlan> activeGoals = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, BotGoalPlan> suspendedGoals = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, BotTaskInstance> activeTasks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, BotTaskInstance> suspendedTasks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> suspendedAtTickByBot = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> lastKnownTickByBot = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, AtomicInteger> planCycles = new ConcurrentHashMap<>();

    public BotPlanController() {
        this(null, null);
    }

    public BotPlanController(AiBehaviorConfig config) {
        this(config, null);
    }

    public BotPlanController(AiBehaviorConfig config, Logger logger) {
        this.config = config;
        this.logger = logger != null ? logger : Logger.getLogger(BotPlanController.class.getName());
        this.memory = new BotActionMemory(config);
    }

    /**
     * Enqueues a multi-step sequence for {@code botId}, optionally replacing any currently queued steps.
     */
    public void enqueueSequence(UUID botId, List<BatchDecisionResponse.PlannedStep> steps, boolean replaceExisting) {
        if (botId == null) {
            return;
        }
        Deque<BatchDecisionResponse.PlannedStep> queue =
                sequenceQueues.computeIfAbsent(botId, ignored -> new ArrayDeque<>());
        synchronized (queue) {
            if (replaceExisting) {
                queue.clear();
            }
            if (steps != null) {
                for (BatchDecisionResponse.PlannedStep step : steps) {
                    if (step != null) {
                        queue.addLast(step);
                    }
                }
            }
        }
    }

    /**
     * Polls and removes the next queued step for {@code botId}, or {@code null} when empty.
     */
    public BatchDecisionResponse.PlannedStep pollNextStep(UUID botId) {
        if (botId == null) {
            return null;
        }
        Deque<BatchDecisionResponse.PlannedStep> queue = sequenceQueues.get(botId);
        if (queue == null) {
            return null;
        }
        synchronized (queue) {
            return queue.pollFirst();
        }
    }

    public int getQueuedStepCount(UUID botId) {
        if (botId == null) {
            return 0;
        }
        Deque<BatchDecisionResponse.PlannedStep> queue = sequenceQueues.get(botId);
        if (queue == null) {
            return 0;
        }
        synchronized (queue) {
            return queue.size();
        }
    }

    /**
     * Returns {@code true} when {@code botId} still has queued steps, a non-terminal active build goal,
     * or a non-terminal active {@link BotTaskInstance}.
     */
    public boolean hasPendingWork(UUID botId) {
        if (botId == null) {
            return false;
        }
        if (getQueuedStepCount(botId) > 0) {
            return true;
        }
        BotGoalPlan goal = activeGoals.get(botId);
        if (goal != null) {
            BotGoalPlan.Phase phase = goal.getPhase();
            if (phase != BotGoalPlan.Phase.COMPLETED && phase != BotGoalPlan.Phase.FAILED) {
                return true;
            }
        }
        BotTaskInstance task = activeTasks.get(botId);
        return task != null && !task.isTerminal();
    }

    /**
     * Starts (or replaces) the active {@link BotGoalPlan} for build goals, or starts a template-driven
     * {@link BotTaskInstance} for non-build goals (returning {@code null} so non-build goals never
     * stall inside a {@code tiny_shelter} {@code PLANNING} build state).
     * Passing {@code null} or {@link GoalType#NONE} clears any active goal/task and returns {@code null}.
     */
    public BotGoalPlan startGoal(UUID botId, GoalType goalType, String blueprintId) {
        if (botId == null) {
            return null;
        }
        if (goalType == null || goalType == GoalType.NONE) {
            activeGoals.remove(botId);
            suspendedGoals.remove(botId);
            activeTasks.remove(botId);
            suspendedTasks.remove(botId);
            suspendedAtTickByBot.remove(botId);
            return null;
        }
        if (!goalType.isBuildGoal()) {
            activeGoals.remove(botId);
            suspendedGoals.remove(botId);
            startTask(botId, goalType, null, blueprintId, 0);
            return null;
        }
        activeTasks.remove(botId);
        suspendedTasks.remove(botId);
        StructureBlueprint blueprint = StructureBlueprint.forGoal(goalType, blueprintId);
        BotGoalPlan plan = new BotGoalPlan(botId, goalType, blueprint);
        activeGoals.put(botId, plan);
        suspendedGoals.remove(botId);
        AiDebugTracer.trace(AiDebugTracer.Category.PLAN, logger,
                "Started goal %s (%s) for bot %s", goalType, blueprint.getId(), botId);
        return plan;
    }

    /**
     * Starts (or replaces) a template-driven {@link BotTaskInstance} for {@code botId}.
     * Passing {@code null} or {@link GoalType#NONE} clears active/suspended tasks and returns {@code null}.
     */
    public BotTaskInstance startTask(UUID botId,
                                     GoalType goalType,
                                     String targetHint,
                                     String blueprintId,
                                     int targetCount) {
        if (botId == null) {
            return null;
        }
        if (goalType == null || goalType == GoalType.NONE) {
            activeTasks.remove(botId);
            suspendedTasks.remove(botId);
            activeGoals.remove(botId);
            suspendedGoals.remove(botId);
            suspendedAtTickByBot.remove(botId);
            return null;
        }
        TaskTemplate template = TaskTemplateRegistry.forGoal(goalType, blueprintId);
        if (template == null) {
            return null;
        }
        if (!goalType.isBuildGoal()) {
            activeGoals.remove(botId);
            suspendedGoals.remove(botId);
        }
        long currentTick = lastKnownTickByBot.getOrDefault(botId, 0L);
        BotTaskInstance task = new BotTaskInstance(botId, template, targetHint, targetCount, currentTick);
        activeTasks.put(botId, task);
        suspendedTasks.remove(botId);
        suspendedAtTickByBot.remove(botId);
        String summary = (targetHint != null && !targetHint.isBlank())
                ? goalType.name() + ":" + targetHint.trim()
                : goalType.name();
        memory.record(botId, "TASK_START", summary, "ok");
        AiDebugTracer.trace(AiDebugTracer.Category.PLAN, logger,
                "Started task %s (template=%s, target=%s, count=%d) for bot %s",
                goalType, template.templateId(), task.getTargetName(), task.getTargetItemCount(), botId);
        return task;
    }

    public BotGoalPlan getActiveGoal(UUID botId) {
        return botId != null ? activeGoals.get(botId) : null;
    }

    public BotGoalPlan getSuspendedGoal(UUID botId) {
        return botId != null ? suspendedGoals.get(botId) : null;
    }

    public BotTaskInstance getActiveTask(UUID botId) {
        return botId != null ? activeTasks.get(botId) : null;
    }

    public BotTaskInstance getSuspendedTask(UUID botId) {
        return botId != null ? suspendedTasks.get(botId) : null;
    }

    public void completeOrClearGoal(UUID botId) {
        if (botId == null) {
            return;
        }
        BotGoalPlan removed = activeGoals.remove(botId);
        if (removed != null && removed.getPhase() != BotGoalPlan.Phase.FAILED
                && removed.getPhase() != BotGoalPlan.Phase.COMPLETED) {
            removed.setPhase(BotGoalPlan.Phase.COMPLETED);
        }
        suspendedGoals.remove(botId);
        completeOrClearTask(botId);
    }

    public void completeOrClearTask(UUID botId) {
        if (botId == null) {
            return;
        }
        BotTaskInstance removed = activeTasks.remove(botId);
        if (removed != null && !removed.isTerminal()) {
            removed.markCompleted();
        }
        suspendedTasks.remove(botId);
        suspendedAtTickByBot.remove(botId);
    }

    /**
     * Evaluates a runtime {@link TaskExceptionTrigger} against the bot's active task/goal template
     * and {@link TaskSafetySnapshot}, applying suspend/skip/fallback/abort mutations and logging to memory.
     */
    public TaskExceptionDecision handleException(UUID botId,
                                                 TaskExceptionTrigger trigger,
                                                 TaskSafetySnapshot safety) {
        TaskExceptionTrigger safeTrigger = (trigger != null) ? trigger : TaskExceptionTrigger.TARGET_LOST_OR_INVALID;
        if (botId == null) {
            return new TaskExceptionDecision(safeTrigger, TaskExceptionAction.CONTINUE_CURRENT_STEP,
                    GoalType.NONE, 0, false, "null bot");
        }

        long currentTick = (safety != null) ? safety.currentTick() : lastKnownTickByBot.getOrDefault(botId, 0L);
        lastKnownTickByBot.put(botId, Math.max(0L, currentTick));

        BotTaskInstance activeTask = activeTasks.get(botId);
        BotGoalPlan activeGoal = activeGoals.get(botId);
        TaskTemplate template = resolveActiveTemplate(activeTask, activeGoal);

        if (template == null) {
            return handleExceptionWithoutTemplate(botId, safeTrigger, safety, currentTick);
        }

        TaskExceptionRule rule = template.ruleFor(safeTrigger);
        TaskExceptionAction action = (rule != null) ? rule.action() : TaskExceptionAction.CONTINUE_CURRENT_STEP;
        GoalType fallbackGoal = (rule != null) ? rule.fallbackGoal() : GoalType.NONE;
        int recoveryTicks = (rule != null) ? rule.recoveryDurationTicks() : 100;
        String note = (rule != null && !rule.note().isEmpty()) ? rule.note() : safeTrigger.name();

        // Safety overrides on top of declarative template rules
        if (safeTrigger == TaskExceptionTrigger.ATTACKED_BY_INVULNERABLE
                && action == TaskExceptionAction.COUNTER_ATTACK_THEN_RESUME) {
            action = TaskExceptionAction.DISENGAGE_FLEE_THEN_RESUME;
            note = "never counter-attack invulnerable target";
        }
        if ((safeTrigger == TaskExceptionTrigger.AMBUSHED_BY_PLAYER || safeTrigger == TaskExceptionTrigger.AMBUSHED_BY_MOB)
                && action == TaskExceptionAction.COUNTER_ATTACK_THEN_RESUME
                && safety != null
                && safety.healthRatio() <= safety.retreatThreshold()) {
            action = safety.hasSafeFood()
                    ? TaskExceptionAction.FLEE_AND_EAT_THEN_RESUME
                    : TaskExceptionAction.DISENGAGE_FLEE_THEN_RESUME;
            note = "low health during ambush; retreat instead of counter-attack";
        }

        boolean suspendTask = false;
        switch (action) {
            case FLEE_AND_EAT_THEN_RESUME,
                 COUNTER_ATTACK_THEN_RESUME,
                 DISENGAGE_FLEE_THEN_RESUME,
                 EAT_IN_PLACE_THEN_RESUME -> {
                suspendTask = true;
                suspendForInterrupt(botId, safeTrigger.name().toLowerCase(Locale.ROOT), currentTick);
            }
            case SKIP_TO_NEXT_STEP -> {
                if (activeTask != null) {
                    boolean hasMore = activeTask.advanceStep();
                    if (!hasMore) {
                        activeTasks.remove(botId, activeTask);
                    }
                }
            }
            case SWITCH_FALLBACK_GOAL -> {
                fallbackGoal = sanitizeFallbackGoal(fallbackGoal);
                abortActiveWork(botId, "fallback:" + fallbackGoal.name());
                clearQueuedSequences(botId);
                if (fallbackGoal != GoalType.NONE) {
                    startGoal(botId, fallbackGoal, null);
                }
            }
            case ABORT_TASK_CLEANLY -> {
                abortActiveWork(botId, note);
                clearQueuedSequences(botId);
            }
            case CONTINUE_CURRENT_STEP -> {
                if (activeTask != null) {
                    activeTask.resetStall();
                }
            }
        }

        String outcome = suspendTask ? "suspended"
                : (action == TaskExceptionAction.SWITCH_FALLBACK_GOAL ? "fallback:" + fallbackGoal.name() : "handled");
        memory.record(botId, "TASK_EXC", safeTrigger.name() + ":" + action.name(), outcome);
        AiDebugTracer.trace(AiDebugTracer.Category.PLAN, logger,
                "Bot %s exception %s -> %s (fallback=%s, suspend=%s)",
                botId, safeTrigger, action, fallbackGoal, suspendTask);

        return new TaskExceptionDecision(safeTrigger, action, fallbackGoal, recoveryTicks, suspendTask, note);
    }

    private TaskExceptionDecision handleExceptionWithoutTemplate(UUID botId,
                                                                 TaskExceptionTrigger trigger,
                                                                 TaskSafetySnapshot safety,
                                                                 long currentTick) {
        TaskExceptionAction action = switch (trigger) {
            case LOW_HEALTH -> (safety == null || safety.hasSafeFood())
                    ? TaskExceptionAction.FLEE_AND_EAT_THEN_RESUME
                    : TaskExceptionAction.DISENGAGE_FLEE_THEN_RESUME;
            case HUNGRY_WITH_FOOD -> TaskExceptionAction.EAT_IN_PLACE_THEN_RESUME;
            case ATTACKED_BY_INVULNERABLE -> TaskExceptionAction.DISENGAGE_FLEE_THEN_RESUME;
            case AMBUSHED_BY_PLAYER, AMBUSHED_BY_MOB ->
                    (safety != null && safety.healthRatio() <= safety.retreatThreshold())
                            ? TaskExceptionAction.FLEE_AND_EAT_THEN_RESUME
                            : TaskExceptionAction.COUNTER_ATTACK_THEN_RESUME;
            default -> TaskExceptionAction.CONTINUE_CURRENT_STEP;
        };
        boolean hasQueue = getQueuedStepCount(botId) > 0;
        boolean suspend = hasQueue && (action == TaskExceptionAction.FLEE_AND_EAT_THEN_RESUME
                || action == TaskExceptionAction.DISENGAGE_FLEE_THEN_RESUME
                || action == TaskExceptionAction.EAT_IN_PLACE_THEN_RESUME
                || action == TaskExceptionAction.COUNTER_ATTACK_THEN_RESUME);
        if (suspend) {
            suspendForInterrupt(botId, trigger.name().toLowerCase(Locale.ROOT), currentTick);
        }
        memory.record(botId, "TASK_EXC", trigger.name() + ":" + action.name(), suspend ? "suspended" : "handled");
        return new TaskExceptionDecision(trigger, action, GoalType.NONE, 100, suspend, trigger.name());
    }

    private TaskTemplate resolveActiveTemplate(BotTaskInstance activeTask, BotGoalPlan activeGoal) {
        if (activeTask != null) {
            return activeTask.getTemplate();
        }
        if (activeGoal != null) {
            return TaskTemplateRegistry.forGoal(activeGoal.getGoalType());
        }
        return null;
    }

    private GoalType sanitizeFallbackGoal(GoalType candidate) {
        if (candidate == null || candidate == GoalType.NONE) {
            return GoalType.EXPLORE;
        }
        if (candidate.isBuildGoal() && config != null && !config.isAllowBuilding()) {
            return GoalType.GATHER_RESOURCES;
        }
        if ((candidate == GoalType.HUNT_PLAYER || candidate == GoalType.HUNT_MOBS || candidate == GoalType.HARVEST_ANIMALS)
                && config != null && !config.isAllowCombatDamage()) {
            return GoalType.PATROL_AREA;
        }
        return candidate;
    }

    /**
     * Suspends any active goal, active task, and queued steps during an emergency/combat interrupt so
     * they can be restored cleanly after danger passes and the suspend cooldown elapses.
     */
    public void suspendForInterrupt(UUID botId, String reason) {
        if (botId == null) {
            return;
        }
        suspendForInterrupt(botId, reason, lastKnownTickByBot.getOrDefault(botId, 0L));
    }

    /**
     * Suspends active work at {@code currentTick} so {@link #resumeSuspendedIfSafe(UUID, TaskSafetySnapshot)}
     * can enforce the minimum suspend cooldown and low-HP anti-thrash gate.
     */
    public void suspendForInterrupt(UUID botId, String reason, long currentTick) {
        if (botId == null) {
            return;
        }
        long safeTick = Math.max(0L, currentTick);
        lastKnownTickByBot.put(botId, safeTick);
        String safeReason = (reason != null && !reason.isBlank()) ? reason.trim() : "interrupt";
        boolean suspendedSomething = false;

        BotGoalPlan active = activeGoals.remove(botId);
        if (active != null) {
            BotGoalPlan.Phase phase = active.getPhase();
            if (phase != BotGoalPlan.Phase.COMPLETED && phase != BotGoalPlan.Phase.FAILED) {
                active.suspend(safeReason);
                suspendedGoals.put(botId, active);
                suspendedSomething = true;
            }
        }

        BotTaskInstance activeTask = activeTasks.remove(botId);
        if (activeTask != null && !activeTask.isTerminal()) {
            activeTask.suspend(safeReason, safeTick);
            suspendedTasks.put(botId, activeTask);
            suspendedSomething = true;
        }

        Deque<BatchDecisionResponse.PlannedStep> queue = sequenceQueues.get(botId);
        if (queue != null) {
            List<BatchDecisionResponse.PlannedStep> snapshot = new ArrayList<>();
            synchronized (queue) {
                while (!queue.isEmpty()) {
                    snapshot.add(queue.pollFirst());
                }
            }
            if (!snapshot.isEmpty()) {
                Deque<BatchDecisionResponse.PlannedStep> saved =
                        suspendedSequences.computeIfAbsent(botId, ignored -> new ArrayDeque<>());
                synchronized (saved) {
                    saved.clear();
                    saved.addAll(snapshot);
                }
                suspendedSomething = true;
            }
        }

        if (suspendedSomething) {
            suspendedAtTickByBot.put(botId, safeTick);
            memory.record(botId, "PLAN", safeReason, "suspended(" + safeReason + ")");
            AiDebugTracer.trace(AiDebugTracer.Category.PLAN, logger,
                    "Suspended plan/task/sequence for bot %s at tick %d due to %s", botId, safeTick, safeReason);
        } else if (hasSuspendedWork(botId)) {
            // Refresh suspend timestamp on repeated interrupts while already suspended
            suspendedAtTickByBot.put(botId, safeTick);
        }
    }

    /**
     * Backward-compatible 1-arg resume helper delegating to {@link #resumeSuspendedIfSafe(UUID, TaskSafetySnapshot)}
     * with a safe snapshot past the minimum suspend cooldown.
     */
    public boolean resumeSuspendedIfSafe(UUID botId) {
        if (botId == null) {
            return false;
        }
        long suspendedAt = suspendedAtTickByBot.getOrDefault(botId, 0L);
        return resumeSuspendedIfSafe(botId, TaskSafetySnapshot.safe(suspendedAt + MIN_SUSPEND_COOLDOWN_TICKS));
    }

    /**
     * Restores previously suspended {@link BotGoalPlan}, {@link BotTaskInstance}, and/or queued sequence
     * steps only after {@value #MIN_SUSPEND_COOLDOWN_TICKS} ticks have elapsed AND either
     * {@code healthRatio > retreatThreshold && !immediateThreatNearby} OR
     * {@code suspendedDuration >= 200 && !immediateThreatNearby}.
     */
    public boolean resumeSuspendedIfSafe(UUID botId, TaskSafetySnapshot safety) {
        if (botId == null || !hasSuspendedWork(botId)) {
            return false;
        }
        long suspendedAt = suspendedAtTickByBot.getOrDefault(botId, 0L);
        TaskSafetySnapshot effectiveSafety = (safety != null)
                ? safety
                : TaskSafetySnapshot.safe(suspendedAt + MIN_SUSPEND_COOLDOWN_TICKS);
        lastKnownTickByBot.put(botId, effectiveSafety.currentTick());

        long suspendedDuration = Math.max(0L, effectiveSafety.currentTick() - suspendedAt);
        if (suspendedDuration < MIN_SUSPEND_COOLDOWN_TICKS) {
            return false;
        }
        if (!effectiveSafety.isSafeToResume(suspendedDuration)) {
            return false;
        }

        boolean restored = false;

        BotGoalPlan suspendedGoal = suspendedGoals.remove(botId);
        if (suspendedGoal != null) {
            BotGoalPlan.Phase phase = suspendedGoal.getPhase();
            if (phase != BotGoalPlan.Phase.COMPLETED && phase != BotGoalPlan.Phase.FAILED) {
                suspendedGoal.resume();
                activeGoals.putIfAbsent(botId, suspendedGoal);
                restored = true;
            }
        }

        BotTaskInstance suspendedTask = suspendedTasks.remove(botId);
        if (suspendedTask != null && !suspendedTask.isTerminal()) {
            suspendedTask.resume(effectiveSafety.currentTick());
            activeTasks.putIfAbsent(botId, suspendedTask);
            restored = true;
        }

        Deque<BatchDecisionResponse.PlannedStep> savedSeq = suspendedSequences.remove(botId);
        if (savedSeq != null) {
            List<BatchDecisionResponse.PlannedStep> stepsToRestore;
            synchronized (savedSeq) {
                stepsToRestore = new ArrayList<>(savedSeq);
                savedSeq.clear();
            }
            if (!stepsToRestore.isEmpty()) {
                Deque<BatchDecisionResponse.PlannedStep> queue =
                        sequenceQueues.computeIfAbsent(botId, ignored -> new ArrayDeque<>());
                synchronized (queue) {
                    for (int i = stepsToRestore.size() - 1; i >= 0; i--) {
                        queue.addFirst(stepsToRestore.get(i));
                    }
                }
                restored = true;
            }
        }

        suspendedAtTickByBot.remove(botId);
        if (restored) {
            memory.record(botId, "PLAN", "resume", "ok");
            AiDebugTracer.trace(AiDebugTracer.Category.PLAN, logger,
                    "Resumed suspended plan/task/sequence for bot %s at tick %d", botId, effectiveSafety.currentTick());
        }
        return restored;
    }

    private boolean hasSuspendedWork(UUID botId) {
        if (suspendedGoals.containsKey(botId) || suspendedTasks.containsKey(botId)) {
            return true;
        }
        Deque<BatchDecisionResponse.PlannedStep> savedSeq = suspendedSequences.get(botId);
        if (savedSeq == null) {
            return false;
        }
        synchronized (savedSeq) {
            return !savedSeq.isEmpty();
        }
    }

    /**
     * Watchdog tick for active {@link BotTaskInstance}s: prevents orphaned tasks from wedging
     * {@link #hasPendingWork(UUID)} true when the executor sits {@link StrategicState#IDLE} with
     * an empty queue for {@value #WATCHDOG_IDLE_STALL_TICKS}+ ticks, or when step/total budgets expire.
     */
    public void tickWatchdog(UUID botId, StrategicState currentExecutorState, long currentTick) {
        if (botId == null) {
            return;
        }
        long safeTick = Math.max(0L, currentTick);
        lastKnownTickByBot.put(botId, safeTick);

        BotTaskInstance task = activeTasks.get(botId);
        if (task == null) {
            return;
        }
        if (task.isTerminal()) {
            activeTasks.remove(botId, task);
            return;
        }
        if (task.getStatus() != BotTaskInstance.Status.RUNNING) {
            return;
        }

        boolean idleWithEmptyQueue = (currentExecutorState == null || currentExecutorState == StrategicState.IDLE)
                && getQueuedStepCount(botId) == 0;
        task.recordWatchdogTick(idleWithEmptyQueue, safeTick);

        if (task.isTotalTimedOut()) {
            task.markAborted("watchdog_max_total_ticks");
            activeTasks.remove(botId, task);
            memory.record(botId, "WATCHDOG", task.getGoalType().name(), "aborted(max_ticks)");
            AiDebugTracer.trace(AiDebugTracer.Category.PLAN, logger,
                    "Watchdog aborted task %s for bot %s after maxTotalTicks=%d",
                    task.getGoalType(), botId, task.getTemplate().maxTotalTicks());
            return;
        }

        if (idleWithEmptyQueue && task.isIdleStalled(WATCHDOG_IDLE_STALL_TICKS)) {
            if (task.isOnLastStep() || task.hasOnlyOptionalStepsRemaining()) {
                task.markCompleted();
            } else {
                task.markAborted("watchdog_idle_stall");
            }
            activeTasks.remove(botId, task);
            memory.record(botId, "WATCHDOG", task.getGoalType().name(),
                    "terminated(" + task.getStatus().name() + ")");
            AiDebugTracer.trace(AiDebugTracer.Category.PLAN, logger,
                    "Watchdog terminated stalled task %s (%s) for bot %s after %d idle ticks",
                    task.getGoalType(), task.getStatus(), botId, task.getIdleStallTicks());
            return;
        }

        if (!idleWithEmptyQueue && task.isStepTimedOut()) {
            TaskStepSpec timedOutStep = task.currentStep();
            boolean hasMore = task.advanceStep();
            if (!hasMore) {
                activeTasks.remove(botId, task);
                memory.record(botId, "TASK_DONE", task.getGoalType().name(), "ok");
            } else if (timedOutStep != null) {
                memory.record(botId, "TASK_STEP", task.getGoalType().name() + ":" + timedOutStep.stepId(),
                        "step_timeout_advance");
            }
        }
    }

    /**
     * Clears active and suspended goals, tasks, and queued steps on bot death and logs {@code DEATH}.
     */
    public void onBotDeath(UUID botId) {
        if (botId == null) {
            return;
        }
        clearQueuedSequences(botId);
        suspendedSequences.remove(botId);
        abortActiveWork(botId, "death");

        BotGoalPlan suspendedGoal = suspendedGoals.remove(botId);
        if (suspendedGoal != null && suspendedGoal.getPhase() != BotGoalPlan.Phase.COMPLETED) {
            suspendedGoal.setPhase(BotGoalPlan.Phase.FAILED);
        }
        BotTaskInstance suspendedTask = suspendedTasks.remove(botId);
        if (suspendedTask != null && !suspendedTask.isTerminal()) {
            suspendedTask.markAborted("death");
        }
        suspendedAtTickByBot.remove(botId);
        memory.record(botId, "DEATH", "reset", "cleared");
        AiDebugTracer.trace(AiDebugTracer.Category.PLAN, logger,
                "Cleared goals, tasks, and queues on death for bot %s", botId);
    }

    private void abortActiveWork(UUID botId, String reason) {
        BotGoalPlan activeGoal = activeGoals.remove(botId);
        if (activeGoal != null && activeGoal.getPhase() != BotGoalPlan.Phase.COMPLETED
                && activeGoal.getPhase() != BotGoalPlan.Phase.FAILED) {
            activeGoal.setPhase(BotGoalPlan.Phase.FAILED);
        }
        BotTaskInstance activeTask = activeTasks.remove(botId);
        if (activeTask != null && !activeTask.isTerminal()) {
            activeTask.markAborted(reason);
        }
    }

    private void clearQueuedSequences(UUID botId) {
        Deque<BatchDecisionResponse.PlannedStep> queue = sequenceQueues.get(botId);
        if (queue != null) {
            synchronized (queue) {
                queue.clear();
            }
        }
    }

    /**
     * Detects when a real player (or teammate) places a block inside any bot's active or suspended
     * {@link BotGoalPlan} bounding box, advancing that voxel automatically when compatible.
     */
    public boolean onCollaboratorBlockPlaced(String worldName,
                                             int wx,
                                             int wy,
                                             int wz,
                                             Material placedType,
                                             String playerName) {
        if (worldName == null || worldName.isBlank() || placedType == null) {
            return false;
        }
        String collaborator = (playerName != null && !playerName.isBlank()) ? playerName.trim() : "player";
        boolean matchedAny = false;

        for (BotGoalPlan goal : activeGoals.values()) {
            if (tryCreditCollaboratorBlock(goal, worldName, wx, wy, wz, placedType, collaborator)) {
                matchedAny = true;
            }
        }
        for (BotGoalPlan goal : suspendedGoals.values()) {
            if (tryCreditCollaboratorBlock(goal, worldName, wx, wy, wz, placedType, collaborator)) {
                matchedAny = true;
            }
        }
        return matchedAny;
    }

    private boolean tryCreditCollaboratorBlock(BotGoalPlan goal,
                                               String worldName,
                                               int wx,
                                               int wy,
                                               int wz,
                                               Material placedType,
                                               String collaborator) {
        if (goal == null || !goal.getGoalType().isBuildGoal()) {
            return false;
        }
        if (!goal.containsWorldBlock(worldName, wx, wy, wz)) {
            return false;
        }
        int idx = goal.findBlockIndex(wx, wy, wz);
        if (idx < 0 || goal.isIndexCompleted(idx)) {
            return false;
        }
        StructureBlueprint.BlockRequirement req = goal.getBlueprint().blocks().get(idx);
        if (!req.role().isAcceptableForBuild(placedType)) {
            return false;
        }
        if (goal.markBlockCompleted(idx, true)) {
            recordActionOutcome(goal.getBotId(), "COLLAB_BUILD", collaborator + ":" + placedType.name(), "ok");
            AiDebugTracer.trace(AiDebugTracer.Category.PLAN, logger,
                    "Collaborator %s placed %s at (%d,%d,%d) matching bot %s blueprint idx=%d (%d/%d)",
                    collaborator, placedType.name(), wx, wy, wz, goal.getBotId(), idx,
                    goal.totalBlockCount() - goal.remainingBlockCount(), goal.totalBlockCount());
            return true;
        }
        return false;
    }

    public void recordActionOutcome(UUID botId, String action, String summary, String outcome) {
        memory.record(botId, action, summary, outcome);
    }

    public String formatMemoryForPrompt(UUID botId) {
        int limit = config != null ? config.getMemoryLogSize() : BotActionMemory.DEFAULT_MAX_ENTRIES;
        return memory.formatRecentLog(botId, limit);
    }

    public String formatActiveGoalSummary(UUID botId) {
        if (botId == null) {
            return "";
        }
        BotGoalPlan active = activeGoals.get(botId);
        if (active != null) {
            return active.toCompactSummary();
        }
        BotTaskInstance activeTask = activeTasks.get(botId);
        if (activeTask != null) {
            return activeTask.toCompactSummary();
        }
        BotGoalPlan suspended = suspendedGoals.get(botId);
        if (suspended != null) {
            return suspended.toCompactSummary();
        }
        BotTaskInstance suspendedTask = suspendedTasks.get(botId);
        return suspendedTask != null ? suspendedTask.toCompactSummary() : "";
    }

    /**
     * Selects the next diverse proactive {@link GoalType} across survival, resource, combat,
     * social, exploration, and shelter templates, respecting config permissions and weights.
     */
    public GoalType selectProactiveTask(UUID botId,
                                        double combatWeight,
                                        double gatherWeight,
                                        double wanderWeight) {
        boolean allowCombatDamage = config == null || config.isAllowCombatDamage();
        return selectProactiveTask(botId, null, combatWeight, gatherWeight, wanderWeight, allowCombatDamage);
    }

    /**
     * Selects the next diverse proactive {@link GoalType} across survival, resource, combat,
     * social, exploration, and shelter templates, respecting explicit combat permission and config flags.
     */
    public GoalType selectProactiveTask(UUID botId,
                                        Player bot,
                                        double combatWeight,
                                        double gatherWeight,
                                        double wanderWeight,
                                        boolean allowCombatDamage) {
        boolean allowBuild = config == null || config.isAllowBuilding();
        boolean allowCombat = allowCombatDamage && (config == null || config.isAllowCombatDamage());
        boolean allowMobTargeting = config == null || config.isEnableMobTargeting();

        double safeCombat = Math.max(0.0, Double.isFinite(combatWeight) ? combatWeight : 1.0);
        double safeGather = Math.max(0.0, Double.isFinite(gatherWeight) ? gatherWeight : 1.0);
        double safeWander = Math.max(0.0, Double.isFinite(wanderWeight) ? wanderWeight : 1.0);

        List<GoalType> candidates = new ArrayList<>(10);
        if (safeGather > 0.0 || safeWander > 0.0) {
            candidates.add(GoalType.GATHER_WOOL);
            candidates.add(GoalType.GATHER_RESOURCES);
        }
        if (safeWander > 0.0 || safeCombat > 0.0) {
            candidates.add(GoalType.EXPLORE);
            candidates.add(GoalType.PATROL_AREA);
        }
        if (safeGather > 0.0) {
            candidates.add(GoalType.MINE_ORES);
        }
        if (allowCombat && allowMobTargeting && safeCombat > 0.0) {
            candidates.add(GoalType.HUNT_MOBS);
            candidates.add(GoalType.HARVEST_ANIMALS);
        }
        if (safeWander > 0.0) {
            candidates.add(GoalType.SOCIAL_FOLLOW);
        }
        if (allowBuild && (safeGather > 0.0 || safeWander > 0.0)) {
            candidates.add(GoalType.BUILD_SHELTER);
        }
        if (allowCombat && safeCombat > 0.0) {
            candidates.add(GoalType.HUNT_PLAYER);
        }
        if (candidates.isEmpty()) {
            candidates.add(GoalType.EXPLORE);
            candidates.add(GoalType.PATROL_AREA);
        }

        int cycle = botId != null
                ? planCycles.computeIfAbsent(botId, ignored -> new AtomicInteger()).getAndIncrement()
                : 0;
        int seed = Math.abs((botId != null ? botId.hashCode() : 17) * 31 + cycle);
        if (allowBuild && safeGather > safeWander && (seed % 3 == 0)) {
            return GoalType.BUILD_SHELTER;
        }
        int offset = botId != null ? Math.abs(botId.hashCode() % candidates.size()) : 0;
        int index = Math.floorMod(offset + cycle, candidates.size());
        return candidates.get(index);
    }

    /**
     * Generates a varied multi-step autonomous plan (within configured min/max steps and ~35-120s total)
     * rotating across diverse {@link TaskTemplate}s weighted by combat, gather, and wander affinities.
     */
    public List<BatchDecisionResponse.PlannedStep> generateProactivePlan(UUID botId,
                                                                         Player bot,
                                                                         double combatWeight,
                                                                         double gatherWeight,
                                                                         double wanderWeight) {
        GoalType selectedGoal = selectProactiveTask(botId, bot, combatWeight, gatherWeight, wanderWeight,
                config == null || config.isAllowCombatDamage());
        return generateProactivePlanForGoal(botId, bot, selectedGoal);
    }

    /**
     * Generates a varied multi-step autonomous plan for an explicitly selected {@link GoalType}.
     */
    public List<BatchDecisionResponse.PlannedStep> generateProactivePlanForGoal(UUID botId,
                                                                                Player bot,
                                                                                GoalType selectedGoal) {
        GoalType effectiveGoal = (selectedGoal != null && selectedGoal != GoalType.NONE)
                ? selectedGoal
                : GoalType.EXPLORE;
        int minSteps = config != null ? Math.max(1, config.getSequenceMinSteps()) : 3;
        int maxSteps = config != null ? Math.max(minSteps, config.getSequenceMaxSteps()) : 6;

        TaskTemplate template = TaskTemplateRegistry.forGoal(effectiveGoal);

        int cycle = botId != null
                ? Math.max(0, planCycles.computeIfAbsent(botId, ignored -> new AtomicInteger()).get() - 1)
                : 0;
        int seed = Math.abs((botId != null ? botId.hashCode() : 17) * 31 + cycle);

        Location origin = null;
        if (bot != null) {
            try {
                origin = bot.getLocation();
            } catch (Throwable ignored) {
                origin = null;
            }
        }
        double ox = origin != null ? origin.getX() : 0.0;
        double oy = origin != null ? origin.getY() : 64.0;
        double oz = origin != null ? origin.getZ() : 0.0;

        int stepSpan = Math.max(1, maxSteps - minSteps + 1);
        int desiredSteps = Math.max(minSteps, Math.min(maxSteps, minSteps + (seed % stepSpan)));

        double angle = (seed % 360) * Math.PI / 180.0;
        double dx1 = Math.round(Math.cos(angle) * 14.0);
        double dz1 = Math.round(Math.sin(angle) * 14.0);
        double dx2 = Math.round(Math.cos(angle + 1.4) * 18.0);
        double dz2 = Math.round(Math.sin(angle + 1.4) * 18.0);

        List<BatchDecisionResponse.PlannedStep> steps = new ArrayList<>(desiredSteps);
        if (template != null && !template.steps().isEmpty()) {
            List<TaskStepSpec> templateSteps = template.steps();
            int baseCount = Math.min(desiredSteps, templateSteps.size());
            for (int i = 0; i < baseCount; i++) {
                TaskStepSpec spec = templateSteps.get(i);
                Double tx = null;
                Double ty = null;
                Double tz = null;
                if (spec.state() == StrategicState.MOVE_TO
                        || spec.state() == StrategicState.WANDER
                        || spec.state() == StrategicState.GATHER
                        || spec.state() == StrategicState.MINE
                        || spec.state() == StrategicState.BUILD) {
                    double offsetX = (i == 0) ? dx1 : (spec.state() == StrategicState.BUILD ? 0.0 : dx2);
                    double offsetZ = (i == 0) ? dz1 : (spec.state() == StrategicState.BUILD ? 0.0 : dz2);
                    tx = ox + offsetX;
                    ty = oy;
                    tz = oz + offsetZ;
                }
                String entityHint = switch (spec.targetKind()) {
                    case HOSTILE_PLAYER -> "@mortal_player";
                    case NAMED_OR_NEAREST_PLAYER -> "@player";
                    case SHEEP -> "@sheep";
                    case PASSIVE_ANIMAL -> "@animal";
                    case HOSTILE_MOB -> "@hostile";
                    default -> null;
                };
                String reason = spec.description().isEmpty()
                        ? template.templateId() + ":" + spec.stepId()
                        : spec.description();
                steps.add(new BatchDecisionResponse.PlannedStep(
                        spec.state(), tx, ty, tz, entityHint, null, spec.defaultDurationTicks(), reason));
            }
        }

        // Pad up to desiredSteps with natural complementary survival steps when desiredSteps exceeds template steps
        int extraIdx = 0;
        while (steps.size() < desiredSteps) {
            BatchDecisionResponse.PlannedStep extra = switch (extraIdx % 3) {
                case 0 -> new BatchDecisionResponse.PlannedStep(
                        StrategicState.LOOK_AROUND, null, null, null, null, null, 150,
                        "survey surroundings after " + effectiveGoal.name().toLowerCase(Locale.ROOT));
                case 1 -> new BatchDecisionResponse.PlannedStep(
                        StrategicState.WANDER, ox + dx2, oy, oz + dz2, null, null, 200,
                        "reposition for " + effectiveGoal.name().toLowerCase(Locale.ROOT));
                default -> new BatchDecisionResponse.PlannedStep(
                        StrategicState.SOCIALIZE, null, null, null, null, null, 160,
                        "check on nearby players");
            };
            steps.add(extra);
            extraIdx++;
        }

        return List.copyOf(steps);
    }

    public BotActionMemory getMemory() {
        return memory;
    }

    public void removeBot(UUID botId) {
        if (botId == null) {
            return;
        }
        sequenceQueues.remove(botId);
        suspendedSequences.remove(botId);
        activeGoals.remove(botId);
        suspendedGoals.remove(botId);
        activeTasks.remove(botId);
        suspendedTasks.remove(botId);
        suspendedAtTickByBot.remove(botId);
        lastKnownTickByBot.remove(botId);
        planCycles.remove(botId);
        memory.removeBot(botId);
    }

    public void clear() {
        sequenceQueues.clear();
        suspendedSequences.clear();
        activeGoals.clear();
        suspendedGoals.clear();
        activeTasks.clear();
        suspendedTasks.clear();
        suspendedAtTickByBot.clear();
        lastKnownTickByBot.clear();
        planCycles.clear();
        memory.clear();
    }
}
