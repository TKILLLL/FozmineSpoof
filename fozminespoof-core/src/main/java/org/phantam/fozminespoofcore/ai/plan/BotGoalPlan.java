package org.phantam.fozminespoofcore.ai.plan;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Thread-safe mutable 4-phase goal execution state for a single bot pursuing a multi-step
 * structure build or long-running goal, with interrupt suspend/resume and collaborator tracking.
 */
public class BotGoalPlan {

    /**
     * Lifecycle phases for an active multi-step bot goal.
     */
    public enum Phase {
        PLANNING,
        SURVEYING,
        GATHERING,
        BUILDING,
        COMPLETED,
        FAILED
    }

    private final UUID botId;
    private final GoalType goalType;
    private final StructureBlueprint blueprint;
    private final Set<Integer> completedIndices = new LinkedHashSet<>();
    private final EnumMap<StructureBlueprint.MaterialRole, Integer> deficitCounts =
            new EnumMap<>(StructureBlueprint.MaterialRole.class);
    private final long startedAtMs;

    private String worldName = "";
    private int anchorX;
    private int anchorY;
    private int anchorZ;
    private boolean anchorSet;
    private Phase phase = Phase.PLANNING;
    private int collaboratorBlocksDetected;
    private boolean suspended;
    private String suspendReason = "";
    private long lastProgressMs;

    public BotGoalPlan(UUID botId, GoalType goalType, StructureBlueprint blueprint) {
        this.botId = Objects.requireNonNull(botId, "botId");
        this.goalType = (goalType != null) ? goalType : GoalType.NONE;
        this.blueprint = (blueprint != null) ? blueprint : StructureBlueprint.tinyShelter();
        long now = System.currentTimeMillis();
        this.startedAtMs = now;
        this.lastProgressMs = now;
    }

    public synchronized void setAnchor(String worldName, int x, int y, int z) {
        this.worldName = (worldName != null) ? worldName.trim() : "";
        this.anchorX = x;
        this.anchorY = y;
        this.anchorZ = z;
        this.anchorSet = true;
        this.lastProgressMs = System.currentTimeMillis();
    }

    public synchronized void setPhase(Phase phase) {
        if (phase != null) {
            this.phase = phase;
            this.lastProgressMs = System.currentTimeMillis();
        }
    }

    public synchronized void setDeficitCounts(Map<StructureBlueprint.MaterialRole, Integer> deficits) {
        this.deficitCounts.clear();
        if (deficits != null) {
            for (Map.Entry<StructureBlueprint.MaterialRole, Integer> entry : deficits.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0) {
                    this.deficitCounts.put(entry.getKey(), entry.getValue());
                }
            }
        }
    }

    /**
     * Marks blueprint block {@code index} as completed, optionally crediting a collaborating player.
     */
    public synchronized boolean markBlockCompleted(int index, boolean byCollaborator) {
        int total = totalBlockCount();
        if (index < 0 || index >= total) {
            return false;
        }
        boolean added = completedIndices.add(index);
        if (added) {
            if (byCollaborator) {
                collaboratorBlocksDetected++;
            }
            lastProgressMs = System.currentTimeMillis();
            if (completedIndices.size() >= total) {
                phase = Phase.COMPLETED;
            }
        }
        return added;
    }

    public synchronized boolean isIndexCompleted(int index) {
        return completedIndices.contains(index);
    }

    public synchronized int nextPendingIndex() {
        int total = totalBlockCount();
        for (int i = 0; i < total; i++) {
            if (!completedIndices.contains(i)) {
                return i;
            }
        }
        return -1;
    }

    public synchronized StructureBlueprint.BlockRequirement nextPendingBlock() {
        int idx = nextPendingIndex();
        if (idx < 0) {
            return null;
        }
        return blueprint.blocks().get(idx);
    }

    public synchronized int remainingBlockCount() {
        return Math.max(0, totalBlockCount() - completedIndices.size());
    }

    public int totalBlockCount() {
        return blueprint.blocks().size();
    }

    public synchronized double progressPercent() {
        int total = totalBlockCount();
        if (total <= 0) {
            return 100.0;
        }
        return (completedIndices.size() * 100.0) / total;
    }

    public synchronized void suspend(String reason) {
        this.suspended = true;
        this.suspendReason = (reason != null) ? reason.trim() : "";
    }

    public synchronized void resume() {
        this.suspended = false;
        this.suspendReason = "";
        this.lastProgressMs = System.currentTimeMillis();
    }

    public synchronized boolean containsWorldBlock(String worldName, int wx, int wy, int wz) {
        if (!anchorSet || worldName == null || !this.worldName.equalsIgnoreCase(worldName.trim())) {
            return false;
        }
        return blueprint.containsRelative(wx - anchorX, wy - anchorY, wz - anchorZ);
    }

    public synchronized int findBlockIndex(int wx, int wy, int wz) {
        if (!anchorSet) {
            return -1;
        }
        int dx = wx - anchorX;
        int dy = wy - anchorY;
        int dz = wz - anchorZ;
        if (!blueprint.containsRelative(dx, dy, dz)) {
            return -1;
        }
        List<StructureBlueprint.BlockRequirement> blocks = blueprint.blocks();
        for (int i = 0; i < blocks.size(); i++) {
            StructureBlueprint.BlockRequirement req = blocks.get(i);
            if (req.dx() == dx && req.dy() == dy && req.dz() == dz) {
                return i;
            }
        }
        return -1;
    }

    public synchronized String toCompactSummary() {
        StringBuilder sb = new StringBuilder();
        sb.append(goalType.name())
                .append(':')
                .append(phase.name());
        if (goalType.isBuildGoal()) {
            sb.append(' ')
                    .append(completedIndices.size())
                    .append('/')
                    .append(totalBlockCount())
                    .append(" (")
                    .append(Math.round(progressPercent()))
                    .append("%)");
        }
        if (anchorSet) {
            sb.append(" @(")
                    .append(anchorX).append(',')
                    .append(anchorY).append(',')
                    .append(anchorZ).append(')');
        }
        if (collaboratorBlocksDetected > 0) {
            sb.append(" collab=").append(collaboratorBlocksDetected);
        }
        if (suspended) {
            sb.append(" suspended");
            if (!suspendReason.isEmpty()) {
                sb.append('(').append(suspendReason).append(')');
            }
        }
        return sb.toString();
    }

    public UUID getBotId() { return botId; }
    public GoalType getGoalType() { return goalType; }
    public StructureBlueprint getBlueprint() { return blueprint; }
    public synchronized String getWorldName() { return worldName; }
    public synchronized int getAnchorX() { return anchorX; }
    public synchronized int getAnchorY() { return anchorY; }
    public synchronized int getAnchorZ() { return anchorZ; }
    public synchronized boolean isAnchorSet() { return anchorSet; }
    public synchronized Phase getPhase() { return phase; }

    public synchronized Set<Integer> getCompletedIndices() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(completedIndices));
    }

    public synchronized int getCollaboratorBlocksDetected() {
        return collaboratorBlocksDetected;
    }

    public synchronized Map<StructureBlueprint.MaterialRole, Integer> getDeficitCounts() {
        return Collections.unmodifiableMap(new EnumMap<>(deficitCounts));
    }

    public synchronized boolean isSuspended() { return suspended; }
    public synchronized String getSuspendReason() { return suspendReason; }
    public long getStartedAtMs() { return startedAtMs; }
    public synchronized long getLastProgressMs() { return lastProgressMs; }
}
