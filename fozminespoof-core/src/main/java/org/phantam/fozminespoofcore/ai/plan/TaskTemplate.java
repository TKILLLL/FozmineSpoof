package org.phantam.fozminespoofcore.ai.plan;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Immutable template describing a multi-step {@link GoalType} workflow and its declarative exception rules.
 */
public final class TaskTemplate {

    private final String templateId;
    private final GoalType goalType;
    private final List<TaskStepSpec> steps;
    private final List<TaskExceptionRule> exceptionRules;
    private final int maxTotalTicks;
    private final Map<TaskExceptionTrigger, TaskExceptionRule> rulesByTrigger;

    public TaskTemplate(String templateId,
                        GoalType goalType,
                        List<TaskStepSpec> steps,
                        List<TaskExceptionRule> exceptionRules,
                        int maxTotalTicks) {
        this.goalType = (goalType != null) ? goalType : GoalType.NONE;
        this.templateId = (templateId != null && !templateId.isBlank())
                ? templateId.trim()
                : this.goalType.name().toLowerCase(Locale.ROOT);
        this.steps = (steps != null)
                ? steps.stream().filter(s -> s != null).toList()
                : List.of();

        List<TaskExceptionRule> sanitizedRules = (exceptionRules != null)
                ? exceptionRules.stream().filter(r -> r != null).toList()
                : List.of();
        this.exceptionRules = sanitizedRules;
        this.maxTotalTicks = Math.max(1, maxTotalTicks);

        EnumMap<TaskExceptionTrigger, TaskExceptionRule> map = new EnumMap<>(TaskExceptionTrigger.class);
        for (TaskExceptionRule rule : sanitizedRules) {
            map.putIfAbsent(rule.trigger(), rule);
        }
        this.rulesByTrigger = Collections.unmodifiableMap(map);
    }

    /**
     * Returns the declarative rule matching {@code trigger}, or {@code null} if none is defined.
     */
    public TaskExceptionRule ruleFor(TaskExceptionTrigger trigger) {
        if (trigger == null) {
            return null;
        }
        return rulesByTrigger.get(trigger);
    }

    public String templateId() {
        return templateId;
    }

    public String getTemplateId() {
        return templateId;
    }

    public GoalType goalType() {
        return goalType;
    }

    public GoalType getGoalType() {
        return goalType;
    }

    public List<TaskStepSpec> steps() {
        return steps;
    }

    public List<TaskStepSpec> getSteps() {
        return steps;
    }

    public List<TaskExceptionRule> exceptionRules() {
        return exceptionRules;
    }

    public List<TaskExceptionRule> getExceptionRules() {
        return exceptionRules;
    }

    public int maxTotalTicks() {
        return maxTotalTicks;
    }

    public int getMaxTotalTicks() {
        return maxTotalTicks;
    }
}
