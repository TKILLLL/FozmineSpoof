package org.phantam.fozminespoofcore.ai.model;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.Objects;

/**
 * Immutable 6-dimensional normalized observation vector in {@code [0.0, 1.0]} for nearest-neighbor motion lookup.
 */
public final class ContextVector {

    public enum HeldItemCategory {
        EMPTY(0.0),
        TOOL(0.33),
        WEAPON(0.66),
        FOOD(1.0);

        private final double value;

        HeldItemCategory(double value) {
            this.value = value;
        }

        public double getValue() {
            return value;
        }
    }

    private final double healthRatio;
    private final double foodRatio;
    private final double nearestEntityDist;
    private final double nearestEntityType;
    private final double frontBlocked;
    private final double heldItemCategory;

    public ContextVector(double healthRatio,
                         double foodRatio,
                         double nearestEntityDist,
                         double nearestEntityType,
                         double frontBlocked,
                         double heldItemCategory) {
        this.healthRatio = clampUnit(healthRatio);
        this.foodRatio = clampUnit(foodRatio);
        this.nearestEntityDist = clampUnit(nearestEntityDist);
        this.nearestEntityType = clampUnit(nearestEntityType);
        this.frontBlocked = clampUnit(frontBlocked);
        this.heldItemCategory = clampUnit(heldItemCategory);
    }

    public ContextVector(double healthRatio,
                         double foodRatio,
                         double nearestEntityDist,
                         double nearestEntityType,
                         boolean frontBlocked,
                         HeldItemCategory heldItemCategory) {
        this(healthRatio,
                foodRatio,
                nearestEntityDist,
                nearestEntityType,
                frontBlocked ? 1.0 : 0.0,
                heldItemCategory != null ? heldItemCategory.getValue() : HeldItemCategory.EMPTY.getValue());
    }

    private static double clampUnit(double value) {
        if (Double.isNaN(value)) {
            return 0.0;
        }
        if (Double.isInfinite(value)) {
            return value > 0.0 ? 1.0 : 0.0;
        }
        return Math.max(0.0, Math.min(1.0, value));
    }

    public double getHealthRatio() { return healthRatio; }
    public double getFoodRatio() { return foodRatio; }
    public double getNearestEntityDist() { return nearestEntityDist; }
    public double getNearestEntityType() { return nearestEntityType; }
    public double getFrontBlocked() { return frontBlocked; }
    public double getHeldItemCategory() { return heldItemCategory; }

    public double distanceSquaredTo(ContextVector other) {
        Objects.requireNonNull(other, "other");
        double d0 = this.healthRatio - other.healthRatio;
        double d1 = this.foodRatio - other.foodRatio;
        double d2 = this.nearestEntityDist - other.nearestEntityDist;
        double d3 = this.nearestEntityType - other.nearestEntityType;
        double d4 = this.frontBlocked - other.frontBlocked;
        double d5 = this.heldItemCategory - other.heldItemCategory;
        return d0 * d0 + d1 * d1 + d2 * d2 + d3 * d3 + d4 * d4 + d5 * d5;
    }

    public double distanceTo(ContextVector other) {
        return Math.sqrt(distanceSquaredTo(other));
    }

    public void writeTo(DataOutput out) throws IOException {
        Objects.requireNonNull(out, "out");
        out.writeDouble(healthRatio);
        out.writeDouble(foodRatio);
        out.writeDouble(nearestEntityDist);
        out.writeDouble(nearestEntityType);
        out.writeDouble(frontBlocked);
        out.writeDouble(heldItemCategory);
    }

    public static ContextVector readFrom(DataInput in) throws IOException {
        Objects.requireNonNull(in, "in");
        return new ContextVector(
                in.readDouble(),
                in.readDouble(),
                in.readDouble(),
                in.readDouble(),
                in.readDouble(),
                in.readDouble()
        );
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof ContextVector other)) return false;
        return Double.compare(healthRatio, other.healthRatio) == 0
                && Double.compare(foodRatio, other.foodRatio) == 0
                && Double.compare(nearestEntityDist, other.nearestEntityDist) == 0
                && Double.compare(nearestEntityType, other.nearestEntityType) == 0
                && Double.compare(frontBlocked, other.frontBlocked) == 0
                && Double.compare(heldItemCategory, other.heldItemCategory) == 0;
    }

    @Override
    public int hashCode() {
        return Objects.hash(healthRatio, foodRatio, nearestEntityDist, nearestEntityType, frontBlocked, heldItemCategory);
    }

    @Override
    public String toString() {
        return "ContextVector{" +
                "healthRatio=" + healthRatio +
                ", foodRatio=" + foodRatio +
                ", nearestEntityDist=" + nearestEntityDist +
                ", nearestEntityType=" + nearestEntityType +
                ", frontBlocked=" + frontBlocked +
                ", heldItemCategory=" + heldItemCategory +
                '}';
    }
}
