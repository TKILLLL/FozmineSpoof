package org.phantam.fozminespoofcore.utils;

import java.util.concurrent.ThreadLocalRandom;

public final class Range {

    private final double min;
    private final double max;

    public Range(double min, double max) {
        double safeMin = Double.isFinite(min) ? min : 0.0;
        double safeMax = Double.isFinite(max) ? max : safeMin;
        this.min = Math.min(safeMin, safeMax);
        this.max = Math.max(safeMin, safeMax);
    }

    public static Range parse(String value, double defaultMin, double defaultMax) {
        if (value == null || value.isBlank()) {
            return new Range(defaultMin, defaultMax);
        }
        String trimmed = value.trim();
        try {
            String[] parts = trimmed.split("-", -1);
            if (parts.length == 1) {
                double v = Double.parseDouble(parts[0].trim());
                if (!Double.isFinite(v)) {
                    return new Range(defaultMin, defaultMax);
                }
                return new Range(v, v);
            }
            if (parts.length == 2 && !parts[0].isBlank() && !parts[1].isBlank()) {
                double min = Double.parseDouble(parts[0].trim());
                double max = Double.parseDouble(parts[1].trim());
                if (!Double.isFinite(min) || !Double.isFinite(max)) {
                    return new Range(defaultMin, defaultMax);
                }
                return new Range(min, max);
            }
            return new Range(defaultMin, defaultMax);
        } catch (NumberFormatException e) {
            return new Range(defaultMin, defaultMax);
        }
    }

    /**
     * Returns a random double value in [min, max), or min when min >= max.
     */
    public double getRandomValue() {
        if (min >= max) {
            return min;
        }
        return ThreadLocalRandom.current().nextDouble(min, max);
    }

    /**
     * Returns a random integer in [floor(min), floor(max)] inclusive.
     */
    public int getRandomIntInclusive() {
        int lo = (int) Math.floor(min);
        int hi = (int) Math.floor(max);
        if (lo >= hi) {
            return lo;
        }
        return ThreadLocalRandom.current().nextInt(lo, hi + 1);
    }

    /**
     * Lấy ngẫu nhiên thời gian tính bằng Milliseconds (ms)
     */
    public long getRandomMillis() {
        double randomSeconds = Math.max(0.0, getRandomValue());
        return (long) (randomSeconds * 1000.0);
    }

    /**
     * Quy đổi ngẫu nhiên sang Ticks Minecraft (1 sec = 20 ticks)
     */
    public long getRandomTicks() {
        long ms = getRandomMillis();
        return Math.max(1L, ms / 50L);
    }

    public double getMin() {
        return min;
    }

    public double getMax() {
        return max;
    }
}