package org.phantam.fozminespoofcore.utils;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class TimeWindowUtilsTest {

    @Test
    @DisplayName("Parses System, Vietnam/VN, IANA, and GMT offsets with safe fallback on invalid zones")
    void testParseZoneId() {
        Logger logger = Logger.getLogger("TimeWindowUtilsTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);

        assertEquals(ZoneId.systemDefault(), TimeWindowUtils.parseZoneId("System", logger));
        assertEquals(ZoneId.of("Asia/Ho_Chi_Minh"), TimeWindowUtils.parseZoneId("Vietnam", logger));
        assertEquals(ZoneId.of("Asia/Ho_Chi_Minh"), TimeWindowUtils.parseZoneId("VN", logger));
        assertEquals(ZoneId.of("+07:00"), TimeWindowUtils.parseZoneId("+7", logger));
        assertEquals(ZoneId.of("-05:00"), TimeWindowUtils.parseZoneId("-05:00", logger));
        assertEquals(ZoneId.of("GMT+7"), TimeWindowUtils.parseZoneId("7", logger));

        assertNull(TimeWindowUtils.parseZoneIdOrNull("Invalid/ZoneName"));
        assertEquals(ZoneId.systemDefault(), TimeWindowUtils.parseZoneId("Invalid/ZoneName", logger));
        assertEquals(ZoneId.of("Asia/Ho_Chi_Minh"),
                TimeWindowUtils.parseZoneId("", ZoneId.of("Asia/Ho_Chi_Minh"), logger));
    }

    @Test
    @DisplayName("Evaluates multi-range active hours and single active windows including overnight wrap-around")
    void testActiveWindowsAndRanges() {
        ZoneId utc = ZoneId.of("UTC");
        List<String> ranges = List.of("12:00-14:00", "22:00-02:00");

        assertFalse(TimeWindowUtils.isWithinActiveHours(List.of(), utc, LocalTime.of(13, 0)));
        assertTrue(TimeWindowUtils.isWithinActiveHours(ranges, utc, LocalTime.of(12, 30)));
        assertFalse(TimeWindowUtils.isWithinActiveHours(ranges, utc, LocalTime.of(14, 0)));
        assertTrue(TimeWindowUtils.isWithinActiveHours(ranges, utc, LocalTime.of(23, 30)));
        assertTrue(TimeWindowUtils.isWithinActiveHours(ranges, utc, LocalTime.of(1, 59)));
        assertFalse(TimeWindowUtils.isWithinActiveHours(ranges, utc, LocalTime.of(2, 0)));

        assertTrue(TimeWindowUtils.isWithinActiveWindow("00:00-24:00", LocalTime.of(23, 59, 59)));
        assertTrue(TimeWindowUtils.isWithinActiveWindow("6:00-2:00", LocalTime.of(1, 0)));
        assertFalse(TimeWindowUtils.isWithinActiveWindow("6:00-2:00", LocalTime.of(3, 0)));
        assertTrue(TimeWindowUtils.isWithinActiveWindow("malformed", LocalTime.of(3, 0)));
        assertFalse(TimeWindowUtils.isValidActiveHoursWindow("not-a-range"));
        assertTrue(TimeWindowUtils.isValidActiveHoursWindow("00:00-24:00"));
    }
}
