package org.phantam.fozminespoofcore.utils;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StringUtilsTest {

    @Test
    @DisplayName("Should strip Vietnamese diacritics correctly including đ/Đ")
    void testStripDiacritics() {
        assertEquals("Xin chao cac ban!", StringUtils.stripDiacritics("Xin chào các bạn!"));
        assertEquals("Thanh pho Ho Chi Minh", StringUtils.stripDiacritics("Thành phố Hồ Chí Minh"));
        assertEquals("Anh va Em", StringUtils.stripDiacritics("Anh và Em"));
        assertEquals("Duong doi nga re", StringUtils.stripDiacritics("Đường đời ngã rẽ"));
        assertEquals("", StringUtils.stripDiacritics(null));
        assertEquals("", StringUtils.stripDiacritics(""));
    }

    @Test
    @DisplayName("Should clean raw message into normalized form and collapse whitespace")
    void testCleanMessage() {
        assertEquals("xin chao cac ban", StringUtils.cleanMessage("  Xin chào các bạn!!!  "));
        assertEquals("hello world", StringUtils.cleanMessage("Hello, World@#$!"));
        assertEquals("multiple spaces between words", StringUtils.cleanMessage("Multiple    spaces     between   words"));
        assertEquals("", StringUtils.cleanMessage(null));
        assertEquals("", StringUtils.cleanMessage("   "));
        assertEquals("", StringUtils.cleanMessage("!@#$%^&*()_+"));
    }

    @Test
    @DisplayName("Should preserve non-Latin Unicode scripts (Chinese, Japanese, Cyrillic) when cleaning messages")
    void testCleanMessageUnicodePreservation() {
        assertEquals("你好 世界", StringUtils.cleanMessage("你好，世界！"));
        assertEquals("こんにちは 世界", StringUtils.cleanMessage("こんにちは、世界！"));
        assertEquals("привет мир", StringUtils.cleanMessage("Привет, мир!"));
    }

    @ParameterizedTest
    @CsvSource({
            "kitten, sitting, 3",
            "hello, hello, 0",
            "abc, def, 3",
            "bot, bot123, 3",
            "'', hello, 5",
            "hello, '', 5",
            "'', '', 0"
    })
    @DisplayName("Should calculate correct Levenshtein distance")
    void testLevenshteinDistance(String s1, String s2, int expectedDistance) {
        assertEquals(expectedDistance, StringUtils.levenshteinDistance(s1, s2));
    }

    @Test
    @DisplayName("Should return Integer.MAX_VALUE when calculating distance with null strings")
    void testLevenshteinNull() {
        assertEquals(Integer.MAX_VALUE, StringUtils.levenshteinDistance(null, "hello"));
        assertEquals(Integer.MAX_VALUE, StringUtils.levenshteinDistance("hello", null));
        assertEquals(Integer.MAX_VALUE, StringUtils.levenshteinDistance(null, null));
    }
}
