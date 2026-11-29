package org.phantam.fozminespoofcore.utils;

import org.phantam.fozminespoofapi.utils.DebugLogger;

import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.logging.Logger;

/**
 * Shared timezone resolution and active-hours window evaluation utilities.
 */
public final class TimeWindowUtils {

    private static final DateTimeFormatter FLEXIBLE_TIME_FORMAT = DateTimeFormatter.ofPattern("H:mm[:ss]");

    private TimeWindowUtils() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Parses a timezone string into a {@link ZoneId}, supporting {@code "System"}, {@code "Vietnam"}/{@code "VN"},
     * standard IANA IDs, and numeric GMT offsets (e.g. {@code "+7"}, {@code "-05:00"}, {@code "7"}).
     * Returns {@code null} only when {@code zoneStr} is non-blank and invalid.
     */
    public static ZoneId parseZoneIdOrNull(String zoneStr) {
        if (zoneStr == null || zoneStr.isBlank()) {
            return ZoneId.systemDefault();
        }
        String normalized = zoneStr.trim();
        if ("System".equalsIgnoreCase(normalized)) {
            return ZoneId.systemDefault();
        }
        if ("Vietnam".equalsIgnoreCase(normalized) || "VN".equalsIgnoreCase(normalized)) {
            return ZoneId.of("Asia/Ho_Chi_Minh");
        }
        try {
            return ZoneId.of(normalized);
        } catch (Exception e) {
            try {
                String offset = (normalized.startsWith("+") || normalized.startsWith("-"))
                        ? normalized
                        : "+" + normalized;
                return ZoneId.of("GMT" + offset);
            } catch (Exception ex) {
                return null;
            }
        }
    }

    /**
     * Parses a timezone string into a {@link ZoneId}, falling back to {@link ZoneId#systemDefault()}
     * (and logging a warning when {@code logger} is non-null) if invalid.
     */
    public static ZoneId parseZoneId(String zoneStr, Logger logger) {
        return parseZoneId(zoneStr, ZoneId.systemDefault(), logger);
    }

    /**
     * Parses a timezone string into a {@link ZoneId}, returning {@code blankFallback} when blank
     * and {@link ZoneId#systemDefault()} when invalid.
     */
    public static ZoneId parseZoneId(String zoneStr, ZoneId blankFallback, Logger logger) {
        if (zoneStr == null || zoneStr.isBlank()) {
            return blankFallback != null ? blankFallback : ZoneId.systemDefault();
        }
        ZoneId parsed = parseZoneIdOrNull(zoneStr);
        if (parsed != null) {
            return parsed;
        }
        if (logger != null) {
            logger.warning("[FozmineSpoof] Invalid timezone '" + zoneStr + "'. Falling back to system default timezone.");
        }
        return ZoneId.systemDefault();
    }

    /**
     * Checks whether {@code now} (or current time in {@code zone} when {@code now == null}) falls inside
     * any configured {@code HH:mm-HH:mm} window in {@code ranges}. Returns {@code false} when {@code ranges}
     * is null or empty.
     */
    public static boolean isWithinActiveHours(List<String> ranges, ZoneId zone, LocalTime now) {
        if (ranges == null || ranges.isEmpty()) {
            return false;
        }
        ZoneId effectiveZone = (zone != null) ? zone : ZoneId.systemDefault();
        LocalTime effectiveNow = (now != null) ? now : LocalTime.now(effectiveZone);

        for (String rangeStr : ranges) {
            if (rangeStr == null || rangeStr.isBlank()) {
                continue;
            }
            if (isWithinActiveWindowStrict(rangeStr, effectiveNow)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks whether {@code now} falls inside a single {@code HH:mm-HH:mm} active window.
     * Supports {@code 24:00} end-of-day and overnight wrap-around windows (e.g. {@code 06:00-02:00}).
     * Blank or malformed windows default to {@code true} (24/7) so misconfigured strings never silently mute bots.
     */
    public static boolean isWithinActiveWindow(String window, LocalTime now) {
        if (window == null || window.isBlank() || now == null) {
            return true;
        }
        if (!isValidActiveHoursWindow(window)) {
            return true;
        }
        return isWithinActiveWindowStrict(window, now);
    }

    /**
     * Validates a single {@code HH:mm-HH:mm} active-hours window string.
     */
    public static boolean isValidActiveHoursWindow(String window) {
        if (window == null || window.isBlank()) {
            return true;
        }
        String[] parts = window.split("-", -1);
        if (parts.length != 2) {
            return false;
        }
        String startRaw = parts[0].trim();
        String endRaw = parts[1].trim();
        if (startRaw.isEmpty() || endRaw.isEmpty()) {
            return false;
        }
        try {
            if (!isEndOfDayToken(startRaw)) {
                LocalTime.parse(startRaw, FLEXIBLE_TIME_FORMAT);
            }
            if (!isEndOfDayToken(endRaw)) {
                LocalTime.parse(endRaw, FLEXIBLE_TIME_FORMAT);
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isWithinActiveWindowStrict(String window, LocalTime now) {
        try {
            String[] parts = window.split("-", -1);
            if (parts.length != 2) {
                return false;
            }
            String startRaw = parts[0].trim();
            String endRaw = parts[1].trim();
            if (startRaw.isEmpty() || endRaw.isEmpty()) {
                return false;
            }
            boolean startIsEndOfDay = isEndOfDayToken(startRaw);
            boolean endIsEndOfDay = isEndOfDayToken(endRaw);

            LocalTime start = startIsEndOfDay ? LocalTime.MIDNIGHT : LocalTime.parse(startRaw, FLEXIBLE_TIME_FORMAT);
            if (endIsEndOfDay) {
                return !now.isBefore(start);
            }
            LocalTime end = LocalTime.parse(endRaw, FLEXIBLE_TIME_FORMAT);

            if (start.equals(end)) {
                return true;
            }
            if (start.isBefore(end)) {
                return !now.isBefore(start) && now.isBefore(end);
            }
            return !now.isBefore(start) || now.isBefore(end);
        } catch (Exception e) {
            DebugLogger.log(Logger.getLogger(TimeWindowUtils.class.getName()),
                    "TimeWindowUtils: failed to parse window '%s': %s", window, e.getMessage());
            return false;
        }
    }

    private static boolean isEndOfDayToken(String raw) {
        return "24:00".equals(raw) || "24:00:00".equals(raw);
    }
}
