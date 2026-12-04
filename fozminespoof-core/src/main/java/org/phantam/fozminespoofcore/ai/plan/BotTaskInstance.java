package org.phantam.fozminespoofcore.ai.plan;

import org.phantam.fozminespoofcore.ai.model.BatchDecisionResponse;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Thread-safe stateful runtime instance of a {@link TaskTemplate} being executed by a single bot.
 */
public class BotTaskInstance {

    /**
     * Execution status of a {@link BotTaskInstance}.
     */
    public enum Status {
        RUNNING,
        SUSPENDED,
        COMPLETED,
        FAILED,
        ABORTED
    }

    private final UUID botId;
    private final TaskTemplate template;
    private final String targetName;
    private final int targetItemCount;

    private int currentStepIndex = 0;
    private int stepElapsedTicks = 0;
    private int totalElapsedTicks = 0;
    private int idleStallTicks = 0;
    private String suspendedReason = "";
    private long suspendedAtTick = 0L;
    private Status status = Status.RUNNING;
    private long lastRecordedTick = -1L;
    private String terminalReason = "";

    public BotTaskInstance(UUID botId,
                           TaskTemplate template,
                           String targetName,
                           int targetItemCount) {
        this(botId, template, targetName, targetItemCount, 0L);
    }

    public BotTaskInstance(UUID botId,
                           TaskTemplate template,
                           String targetName,
                           int targetItemCount,
                           long startTick) {
        this.botId = Objects.requireNonNull(botId, "botId");
        this.template = Objects.requireNonNull(template, "template");
        this.targetName = (targetName != null && !targetName.isBlank()) ? targetName.trim() : null;
        this.targetItemCount = Math.max(0, targetItemCount);
        if (template.steps().isEmpty()) {
            this.status = Status.COMPLETED;
        }
        if (startTick > 0L) {
            this.lastRecordedTick = startTick;
        }
    }

    /**
     * Returns the current {@link TaskStepSpec}, or {@code null} when no step remains.
     */
    public synchronized TaskStepSpec currentStep() {
        if (currentStepIndex < 0 || currentStepIndex >= template.steps().size()) {
            return null;
        }
        return template.steps().get(currentStepIndex);
    }

    /**
     * Advances to the next step in the template. Returns {@code true} if a next step exists,
     * or {@code false} if all steps are complete (marking this task {@link Status#COMPLETED}).
     */
    public synchronized boolean advanceStep() {
        if (isTerminal()) {
            return false;
        }
        currentStepIndex++;
        stepElapsedTicks = 0;
        idleStallTicks = 0;
        if (currentStepIndex >= template.steps().size()) {
            status = Status.COMPLETED;
            return false;
        }
        return true;
    }

    /**
     * Suspends this task for an emergency/interrupt at {@code currentTick}.
     */
    public synchronized void suspend(String reason, long currentTick) {
        if (isTerminal()) {
            return;
        }
        this.status = Status.SUSPENDED;
        this.suspendedReason = (reason != null && !reason.isBlank()) ? reason.trim() : "interrupt";
        this.suspendedAtTick = Math.max(0L, currentTick);
        this.idleStallTicks = 0;
        this.lastRecordedTick = Math.max(this.lastRecordedTick, this.suspendedAtTick);
    }

    /**
     * Resumes a suspended task back to {@link Status#RUNNING}.
     */
    public synchronized void resume(long currentTick) {
        if (status != Status.SUSPENDED) {
            return;
        }
        this.status = Status.RUNNING;
        this.suspendedReason = "";
        this.idleStallTicks = 0;
        this.lastRecordedTick = Math.max(this.lastRecordedTick, Math.max(0L, currentTick));
    }

    public synchronized void markCompleted() {
        if (!isTerminal()) {
            this.status = Status.COMPLETED;
            this.suspendedReason = "";
            this.idleStallTicks = 0;
        }
    }

    public synchronized void markFailed(String reason) {
        if (!isTerminal()) {
            this.status = Status.FAILED;
            this.terminalReason = (reason != null) ? reason.trim() : "";
            this.suspendedReason = "";
            this.idleStallTicks = 0;
        }
    }

    public synchronized void markAborted(String reason) {
        if (!isTerminal()) {
            this.status = Status.ABORTED;
            this.terminalReason = (reason != null) ? reason.trim() : "";
            this.suspendedReason = "";
            this.idleStallTicks = 0;
        }
    }

    public synchronized boolean isTerminal() {
        return status == Status.COMPLETED || status == Status.FAILED || status == Status.ABORTED;
    }

    public synchronized void resetStall() {
        this.idleStallTicks = 0;
    }

    /**
     * Advances runtime elapsed/stall counters for one watchdog observation at {@code currentTick}.
     */
    public synchronized void recordWatchdogTick(boolean executorIdleWithEmptyQueue, long currentTick) {
        if (status != Status.RUNNING) {
            return;
        }
        long safeTick = Math.max(0L, currentTick);
        int delta;
        if (lastRecordedTick < 0L) {
            delta = 1;
        } else if (safeTick > lastRecordedTick) {
            long diff = safeTick - lastRecordedTick;
            delta = (int) Math.min(Integer.MAX_VALUE / 2, diff);
        } else {
            delta = 1;
        }
        lastRecordedTick = safeTick;

        totalElapsedTicks = safeAdd(totalElapsedTicks, delta);
        stepElapsedTicks = safeAdd(stepElapsedTicks, delta);
        if (executorIdleWithEmptyQueue) {
            idleStallTicks = safeAdd(idleStallTicks, delta);
        } else {
            idleStallTicks = 0;
        }
    }

    public synchronized boolean isStepTimedOut() {
        TaskStepSpec step = currentStep();
        return step != null && step.maxStepTicks() > 0 && stepElapsedTicks >= step.maxStepTicks();
    }

    public synchronized boolean isTotalTimedOut() {
        return totalElapsedTicks >= template.maxTotalTicks();
    }

    public synchronized boolean isIdleStalled(int thresholdTicks) {
        return idleStallTicks >= Math.max(1, thresholdTicks);
    }

    public synchronized boolean isOnLastStep() {
        return !template.steps().isEmpty() && currentStepIndex >= template.steps().size() - 1;
    }

    public synchronized boolean hasOnlyOptionalStepsRemaining() {
        List<TaskStepSpec> steps = template.steps();
        for (int i = Math.max(0, currentStepIndex); i < steps.size(); i++) {
            if (!steps.get(i).optional()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Converts the current step into a {@link BatchDecisionResponse.PlannedStep}.
     */
    public synchronized BatchDecisionResponse.PlannedStep toPlannedStep() {
        return toPlannedStep(null, null, null);
    }

    /**
     * Converts the current step into a {@link BatchDecisionResponse.PlannedStep} aimed at {@code (targetX, targetY, targetZ)}.
     */
    public synchronized BatchDecisionResponse.PlannedStep toPlannedStep(Double targetX, Double targetY, Double targetZ) {
        TaskStepSpec step = currentStep();
        if (step == null) {
            return null;
        }
        return toPlannedStep(step, targetX, targetY, targetZ);
    }

    public synchronized BatchDecisionResponse.PlannedStep toPlannedStep(TaskStepSpec step,
                                                                       Double targetX,
                                                                       Double targetY,
                                                                       Double targetZ) {
        if (step == null) {
            return null;
        }
        String entityHint = resolveEntityHint(step.targetKind());
        String reason = step.description().isEmpty()
                ? template.templateId() + ":" + step.stepId()
                : step.description();
        return new BatchDecisionResponse.PlannedStep(
                step.state(),
                targetX,
                targetY,
                targetZ,
                entityHint,
                null,
                step.defaultDurationTicks(),
                reason
        );
    }

    /**
     * Resolves the entity selector/name hint for the active step (or {@code null} when none applies).
     */
    public synchronized String resolveCurrentEntityHint() {
        TaskStepSpec step = currentStep();
        return step != null ? resolveEntityHint(step.targetKind()) : null;
    }

    private String resolveEntityHint(TaskTargetKind kind) {
        if (targetName != null && !targetName.isBlank()) {
            return targetName;
        }
        if (kind == null) {
            return null;
        }
        return switch (kind) {
            case HOSTILE_PLAYER -> "@mortal_player";
            case NAMED_OR_NEAREST_PLAYER -> "@player";
            case SHEEP -> "@sheep";
            case PASSIVE_ANIMAL -> "@animal";
            case HOSTILE_MOB -> "@hostile";
            default -> null;
        };
    }

    /**
     * Compact single-line summary for LLM decision prompts and debug commands.
     */
    public synchronized String toCompactSummary() {
        int totalSteps = template.steps().size();
        TaskStepSpec step = currentStep();
        StringBuilder sb = new StringBuilder();
        sb.append(template.goalType().name()).append(':').append(status.name());
        if (totalSteps > 0) {
            int displayStep = Math.min(totalSteps, Math.max(1, currentStepIndex + 1));
            sb.append(" step=").append(displayStep).append('/').append(totalSteps);
            if (step != null) {
                sb.append('(').append(step.stepId()).append(')');
            }
        }
        sb.append(" elapsed=").append(totalElapsedTicks).append('/').append(template.maxTotalTicks());
        if (targetName != null) {
            sb.append(" target=").append(targetName);
        }
        if (targetItemCount > 0) {
            sb.append(" count=").append(targetItemCount);
        }
        if (status == Status.SUSPENDED && !suspendedReason.isEmpty()) {
            sb.append(" suspended(").append(suspendedReason).append(')');
        } else if (!terminalReason.isEmpty() && (status == Status.ABORTED || status == Status.FAILED)) {
            sb.append(" reason=").append(terminalReason);
        }
        return sb.toString();
    }

    private static int safeAdd(int a, int b) {
        long sum = (long) a + b;
        return sum > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) sum;
    }

    public UUID getBotId() { return botId; }
    public TaskTemplate getTemplate() { return template; }
    public GoalType getGoalType() { return template.goalType(); }
    public synchronized int getCurrentStepIndex() { return currentStepIndex; }
    public synchronized int getStepElapsedTicks() { return stepElapsedTicks; }
    public synchronized int getTotalElapsedTicks() { return totalElapsedTicks; }
    public synchronized int getIdleStallTicks() { return idleStallTicks; }
    public String getTargetName() { return targetName; }
    public int getTargetItemCount() { return targetItemCount; }
    public synchronized String getSuspendedReason() { return suspendedReason; }
    public synchronized long getSuspendedAtTick() { return suspendedAtTick; }
    public synchronized Status getStatus() { return status; }
    public synchronized String getTerminalReason() { return terminalReason; }
}
