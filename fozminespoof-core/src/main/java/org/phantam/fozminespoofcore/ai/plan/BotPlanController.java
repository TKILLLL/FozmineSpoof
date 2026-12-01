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
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

/**
 * Coordinates per-bot multi-step action sequences, active long-term {@link BotGoalPlan}s,
 * combat/reflex suspend-and-resume state, episodic {@link BotActionMemory}, collaborative
 * player building detection, and proactive autonomous plan generation.
 */
public class BotPlanController {

    private final AiBehaviorConfig config;
    private final Logger logger;
    private final BotActionMemory memory;
    private final ConcurrentHashMap<UUID, Deque<BatchDecisionResponse.PlannedStep>> sequenceQueues =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Deque<BatchDecisionResponse.PlannedStep>> suspendedSequences =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, BotGoalPlan> activeGoals = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, BotGoalPlan> suspendedGoals = new ConcurrentHashMap<>();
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
     * Returns {@code true} when {@code botId} still has queued steps or a non-terminal active goal.
     */
    public boolean hasPendingWork(UUID botId) {
        if (botId == null) {
            return false;
        }
        if (getQueuedStepCount(botId) > 0) {
            return true;
        }
        BotGoalPlan goal = activeGoals.get(botId);
        if (goal == null) {
            return false;
        }
        BotGoalPlan.Phase phase = goal.getPhase();
        return phase != BotGoalPlan.Phase.COMPLETED && phase != BotGoalPlan.Phase.FAILED;
    }

    /**
     * Starts (or replaces) the active {@link BotGoalPlan} for {@code botId}.
     * Passing {@code null} or {@link GoalType#NONE} clears any active goal and returns {@code null}.
     */
    public BotGoalPlan startGoal(UUID botId, GoalType goalType, String blueprintId) {
        if (botId == null) {
            return null;
        }
        if (goalType == null || goalType == GoalType.NONE) {
            activeGoals.remove(botId);
            suspendedGoals.remove(botId);
            return null;
        }
        StructureBlueprint blueprint = StructureBlueprint.forGoal(goalType, blueprintId);
        BotGoalPlan plan = new BotGoalPlan(botId, goalType, blueprint);
        activeGoals.put(botId, plan);
        suspendedGoals.remove(botId);
        AiDebugTracer.trace(AiDebugTracer.Category.PLAN, logger,
                "Started goal %s (%s) for bot %s", goalType, blueprint.getId(), botId);
        return plan;
    }

    public BotGoalPlan getActiveGoal(UUID botId) {
        return botId != null ? activeGoals.get(botId) : null;
    }

    public BotGoalPlan getSuspendedGoal(UUID botId) {
        return botId != null ? suspendedGoals.get(botId) : null;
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
    }

    /**
     * Suspends any active goal and queued steps during an emergency/combat interrupt so they
     * can be restored cleanly after danger passes.
     */
    public void suspendForInterrupt(UUID botId, String reason) {
        if (botId == null) {
            return;
        }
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
            memory.record(botId, "PLAN", safeReason, "suspended(" + safeReason + ")");
            AiDebugTracer.trace(AiDebugTracer.Category.PLAN, logger,
                    "Suspended plan/sequence for bot %s due to %s", botId, safeReason);
        }
    }

    /**
     * Restores previously suspended {@link BotGoalPlan} and/or queued sequence steps when safe.
     * Returns {@code true} when at least a goal or sequence was restored.
     */
    public boolean resumeSuspendedIfSafe(UUID botId) {
        if (botId == null) {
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
                    // Prepend restored steps ahead of any newly added steps
                    for (int i = stepsToRestore.size() - 1; i >= 0; i--) {
                        queue.addFirst(stepsToRestore.get(i));
                    }
                }
                restored = true;
            }
        }

        if (restored) {
            memory.record(botId, "PLAN", "resume", "ok");
            AiDebugTracer.trace(AiDebugTracer.Category.PLAN, logger,
                    "Resumed suspended plan/sequence for bot %s", botId);
        }
        return restored;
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
        BotGoalPlan suspended = suspendedGoals.get(botId);
        return suspended != null ? suspended.toCompactSummary() : "";
    }

    /**
     * Generates a varied multi-step autonomous plan (within configured min/max steps and ~45-120s total)
     * weighted by combat, gather, and wander affinities so idle bots behave like active survival players.
     */
    public List<BatchDecisionResponse.PlannedStep> generateProactivePlan(UUID botId,
                                                                         Player bot,
                                                                         double combatWeight,
                                                                         double gatherWeight,
                                                                         double wanderWeight) {
        int minSteps = config != null ? Math.max(1, config.getSequenceMinSteps()) : 3;
        int maxSteps = config != null ? Math.max(minSteps, config.getSequenceMaxSteps()) : 6;
        boolean allowBuild = config == null || config.isAllowBuilding();

        int cycle = botId != null
                ? planCycles.computeIfAbsent(botId, ignored -> new AtomicInteger()).getAndIncrement()
                : 0;
        int seed = Math.abs((botId != null ? botId.hashCode() : 17) * 31 + cycle);

        double safeCombat = Math.max(0.0, Double.isFinite(combatWeight) ? combatWeight : 1.0);
        double safeGather = Math.max(0.0, Double.isFinite(gatherWeight) ? gatherWeight : 1.0);
        double safeWander = Math.max(0.0, Double.isFinite(wanderWeight) ? wanderWeight : 1.0);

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
        int desiredSteps = minSteps + (seed % stepSpan);
        desiredSteps = Math.max(minSteps, Math.min(maxSteps, desiredSteps));

        // Choose theme deterministically from weights + cycle
        int theme;
        if (allowBuild && safeGather >= safeWander && (seed % 3 == 0)) {
            theme = 0; // gather + build shelter sequence
        } else if (safeGather > safeCombat && safeGather >= safeWander * 0.9) {
            theme = 1; // resource gather & mine trip
        } else if (safeCombat > safeWander && safeCombat > safeGather) {
            theme = 2; // patrol & scout
        } else {
            theme = 3; // roam & socialize
        }

        List<BatchDecisionResponse.PlannedStep> steps = new ArrayList<>(desiredSteps);
        double angle = (seed % 360) * Math.PI / 180.0;
        double dx1 = Math.round(Math.cos(angle) * 14.0);
        double dz1 = Math.round(Math.sin(angle) * 14.0);
        double dx2 = Math.round(Math.cos(angle + 1.4) * 18.0);
        double dz2 = Math.round(Math.sin(angle + 1.4) * 18.0);

        switch (theme) {
            case 0 -> {
                steps.add(new BatchDecisionResponse.PlannedStep(
                        StrategicState.GATHER, ox + dx1, oy, oz + dz1, null, null, 320, "gather shelter wood"));
                steps.add(new BatchDecisionResponse.PlannedStep(
                        StrategicState.MINE, ox + dx1 + 2.0, oy, oz + dz1 - 2.0, null, null, 280, "mine shelter stone"));
                steps.add(new BatchDecisionResponse.PlannedStep(
                        StrategicState.BUILD, ox, oy, oz, null, null, 460, "build starter shelter"));
                if (desiredSteps >= 4) {
                    steps.add(new BatchDecisionResponse.PlannedStep(
                            StrategicState.LOOK_AROUND, null, null, null, null, null, 140, "inspect finished camp"));
                }
                if (desiredSteps >= 5) {
                    steps.add(new BatchDecisionResponse.PlannedStep(
                            StrategicState.WANDER, ox + dx2, oy, oz + dz2, null, null, 220, "patrol camp perimeter"));
                }
                if (desiredSteps >= 6) {
                    steps.add(new BatchDecisionResponse.PlannedStep(
                            StrategicState.SOCIALIZE, null, null, null, null, null, 160, "check nearby players"));
                }
            }
            case 1 -> {
                steps.add(new BatchDecisionResponse.PlannedStep(
                        StrategicState.WANDER, ox + dx1, oy, oz + dz1, null, null, 240, "scout resource patch"));
                steps.add(new BatchDecisionResponse.PlannedStep(
                        StrategicState.GATHER, ox + dx1, oy, oz + dz1, null, null, 340, "chop nearby trees"));
                steps.add(new BatchDecisionResponse.PlannedStep(
                        StrategicState.MINE, ox + dx2, oy, oz + dz2, null, null, 340, "dig surface stone"));
                if (desiredSteps >= 4) {
                    steps.add(new BatchDecisionResponse.PlannedStep(
                            StrategicState.LOOK_AROUND, null, null, null, null, null, 140, "scan for drops"));
                }
                if (desiredSteps >= 5) {
                    steps.add(new BatchDecisionResponse.PlannedStep(
                            StrategicState.MOVE_TO, ox, oy, oz, null, null, 240, "return with loot"));
                }
                if (desiredSteps >= 6) {
                    steps.add(new BatchDecisionResponse.PlannedStep(
                            StrategicState.IDLE, null, null, null, null, null, 140, "organize hotbar"));
                }
            }
            case 2 -> {
                steps.add(new BatchDecisionResponse.PlannedStep(
                        StrategicState.WANDER, ox + dx1, oy, oz + dz1, null, null, 260, "patrol outer ridge"));
                steps.add(new BatchDecisionResponse.PlannedStep(
                        StrategicState.LOOK_AROUND, null, null, null, null, null, 160, "watch for hostiles"));
                steps.add(new BatchDecisionResponse.PlannedStep(
                        StrategicState.MOVE_TO, ox + dx2, oy, oz + dz2, null, null, 280, "sweep flank route"));
                if (desiredSteps >= 4) {
                    steps.add(new BatchDecisionResponse.PlannedStep(
                            StrategicState.GATHER, ox + dx2, oy, oz + dz2, null, null, 220, "collect quick supplies"));
                }
                if (desiredSteps >= 5) {
                    steps.add(new BatchDecisionResponse.PlannedStep(
                            StrategicState.SOCIALIZE, null, null, null, null, null, 160, "check on allies"));
                }
                if (desiredSteps >= 6) {
                    steps.add(new BatchDecisionResponse.PlannedStep(
                            StrategicState.WANDER, ox, oy, oz, null, null, 220, "circle back home"));
                }
            }
            default -> {
                steps.add(new BatchDecisionResponse.PlannedStep(
                        StrategicState.WANDER, ox + dx1, oy, oz + dz1, null, null, 280, "explore nearby terrain"));
                steps.add(new BatchDecisionResponse.PlannedStep(
                        StrategicState.LOOK_AROUND, null, null, null, null, null, 160, "take in scenery"));
                steps.add(new BatchDecisionResponse.PlannedStep(
                        StrategicState.WANDER, ox + dx2, oy, oz + dz2, null, null, 300, "roam further out"));
                if (desiredSteps >= 4) {
                    steps.add(new BatchDecisionResponse.PlannedStep(
                            StrategicState.GATHER, ox + dx2, oy, oz + dz2, null, null, 220, "pick up materials"));
                }
                if (desiredSteps >= 5) {
                    steps.add(new BatchDecisionResponse.PlannedStep(
                            StrategicState.SOCIALIZE, null, null, null, null, null, 180, "hang out nearby"));
                }
                if (desiredSteps >= 6) {
                    steps.add(new BatchDecisionResponse.PlannedStep(
                            StrategicState.IDLE, null, null, null, null, null, 140, "catch breath"));
                }
            }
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
        planCycles.remove(botId);
        memory.removeBot(botId);
    }

    public void clear() {
        sequenceQueues.clear();
        suspendedSequences.clear();
        activeGoals.clear();
        suspendedGoals.clear();
        planCycles.clear();
        memory.clear();
    }
}
