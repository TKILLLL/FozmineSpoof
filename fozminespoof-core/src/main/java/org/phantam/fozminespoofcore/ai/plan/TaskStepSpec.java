package org.phantam.fozminespoofcore.ai.plan;

import org.phantam.fozminespoofcore.ai.model.StrategicState;

/**
 * Immutable step definition inside a {@link TaskTemplate}.
 */
public record TaskStepSpec(
        String stepId,
        StrategicState state,
        TaskTargetKind targetKind,
        int defaultDurationTicks,
        int maxStepTicks,
        int targetItemDelta,
        boolean optional,
        String description
) {
    public TaskStepSpec {
        stepId = (stepId != null && !stepId.isBlank()) ? stepId.trim() : "step";
        state = (state != null) ? state : StrategicState.IDLE;
        targetKind = (targetKind != null) ? targetKind : TaskTargetKind.NONE;
        defaultDurationTicks = Math.max(0, defaultDurationTicks);
        maxStepTicks = Math.max(defaultDurationTicks, maxStepTicks);
        targetItemDelta = Math.max(0, targetItemDelta);
        description = (description != null) ? description.trim() : "";
    }
}
