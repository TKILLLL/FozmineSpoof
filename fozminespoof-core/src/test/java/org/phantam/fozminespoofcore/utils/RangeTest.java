package org.phantam.fozminespoofcore.utils;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class RangeTest {

    @Test
    @DisplayName("Should parse valid range string correctly")
    void testParseValidRange() {
        Range range = Range.parse("1.5-3.5", 1.0, 5.0);
        assertEquals(1.5, range.getMin());
        assertEquals(3.5, range.getMax());
    }

    @Test
    @DisplayName("Should parse single value as min == max")
    void testParseSingleValue() {
        Range range = Range.parse("2.5", 1.0, 5.0);
        assertEquals(2.5, range.getMin());
        assertEquals(2.5, range.getMax());
    }

    @Test
    @DisplayName("Should swap min and max if parsed or constructed in inverted order")
    void testInvertedOrder() {
        Range constructed = new Range(10.0, 2.0);
        assertEquals(2.0, constructed.getMin());
        assertEquals(10.0, constructed.getMax());

        Range parsed = Range.parse("9.0-3.0", 1.0, 5.0);
        assertEquals(3.0, parsed.getMin());
        assertEquals(9.0, parsed.getMax());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "-", "1-2-3", "abc", "NaN", "Infinity", "1.0-NaN", "foo-bar"})
    @DisplayName("Should fallback to defaults on invalid, NaN, infinite, or malformed strings")
    void testParseInvalidFallback(String input) {
        Range range = Range.parse(input, 2.0, 8.0);
        assertEquals(2.0, range.getMin());
        assertEquals(8.0, range.getMax());
    }

    @Test
    @DisplayName("Should fallback to defaults on null input")
    void testParseNullFallback() {
        Range rangeNull = Range.parse(null, 1.0, 5.0);
        assertEquals(1.0, rangeNull.getMin());
        assertEquals(5.0, rangeNull.getMax());
    }

    @Test
    @DisplayName("Should return exact min when min == max for getRandomValue")
    void testGetRandomValueSingle() {
        Range range = new Range(4.2, 4.2);
        assertEquals(4.2, range.getRandomValue(), 0.00001);
    }

    @Test
    @DisplayName("Should return value within [min, max] for getRandomValue")
    void testGetRandomValueRange() {
        Range range = new Range(1.0, 3.0);
        for (int i = 0; i < 50; i++) {
            double val = range.getRandomValue();
            assertTrue(val >= 1.0 && val <= 3.0, "Expected within [1.0, 3.0] but got " + val);
        }
    }

    @Test
    @DisplayName("Should return random integer inclusive of bounds")
    void testGetRandomIntInclusive() {
        Range single = new Range(5.0, 5.0);
        assertEquals(5, single.getRandomIntInclusive());

        Range range = new Range(1.0, 3.0);
        boolean saw1 = false;
        boolean saw2 = false;
        boolean saw3 = false;

        for (int i = 0; i < 200; i++) {
            int val = range.getRandomIntInclusive();
            assertTrue(val >= 1 && val <= 3, "Expected 1, 2, or 3 but got " + val);
            if (val == 1) saw1 = true;
            if (val == 2) saw2 = true;
            if (val == 3) saw3 = true;
        }

        assertTrue(saw1 && saw2 && saw3, "Expected all integer values {1, 2, 3} to be generated");
    }

    @Test
    @DisplayName("Should convert random seconds into correct ticks (1s = 20 ticks, minimum 1 tick)")
    void testRandomTicks() {
        Range range = Range.parse("2.0-2.0", 1.0, 1.0); // Exact 2.0s
        assertEquals(40L, range.getRandomTicks()); // 2.0 * 20 = 40 ticks

        Range zero = new Range(0.0, 0.0);
        assertEquals(1L, zero.getRandomTicks()); // Clamped to minimum 1 tick
    }
}
