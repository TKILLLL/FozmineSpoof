package org.phantam.fozminespoofcore.utils;

import net.md_5.bungee.api.ChatColor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class ColorUtilsTest {

    @Test
    @DisplayName("Should return empty string for null or empty input")
    void testNullOrEmpty() {
        assertEquals("", ColorUtils.colorize(null));
        assertEquals("", ColorUtils.colorize(""));
    }

    @Test
    @DisplayName("Should translate standard legacy color codes")
    void testLegacyColorCodes() {
        String input = "&aHello &cWorld &lBold &rReset";
        String expected = ChatColor.COLOR_CHAR + "aHello " +
                ChatColor.COLOR_CHAR + "cWorld " +
                ChatColor.COLOR_CHAR + "lBold " +
                ChatColor.COLOR_CHAR + "rReset";

        assertEquals(expected, ColorUtils.colorize(input));
    }

    @Test
    @DisplayName("Should translate standard hex codes with &#RRGGBB and #RRGGBB")
    void testStandardHex() {
        String input1 = "&#3B82F6Bot";
        String expected1 = ChatColor.of("#3B82F6").toString() + "Bot";
        assertEquals(expected1, ColorUtils.colorize(input1));

        String input2 = "#00F2FEText";
        String expected2 = ChatColor.of("#00F2FE").toString() + "Text";
        assertEquals(expected2, ColorUtils.colorize(input2));
    }

    @Test
    @DisplayName("Should translate Spigot hex format case-insensitively")
    void testSpigotHex() {
        String lowercase = "&x&3&b&8&2&f&6Player";
        String uppercase = "&X&3&B&8&2&F&6Player";
        String expected = ChatColor.of("#3b82f6").toString() + "Player";

        assertEquals(expected, ColorUtils.colorize(lowercase));
        assertEquals(expected, ColorUtils.colorize(uppercase));
    }

    @ParameterizedTest
    @ValueSource(strings = {"&a100000", "&fAdded", "&eCoffee", "&b123456", "&7<uuid>"})
    @DisplayName("Should not corrupt legacy color codes that are followed by hex-like text")
    void testLegacyNotSwallowedAsHex(String input) {
        String result = ColorUtils.colorize(input);
        // Ensure the legacy color character is preserved at index 0 and 1
        assertTrue(result.startsWith(String.valueOf(ChatColor.COLOR_CHAR)));
        // Ensure the remainder of the string matches input without the '&'
        String contentWithoutColor = result.substring(2);
        assertEquals(input.substring(2), contentWithoutColor);
    }
}
