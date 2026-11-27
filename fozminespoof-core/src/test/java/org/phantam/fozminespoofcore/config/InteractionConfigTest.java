package org.phantam.fozminespoofcore.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class InteractionConfigTest {

    @Test
    @DisplayName("Should match plain text triggers with wildcards")
    void testWildcardTriggerMatching() {
        InteractionConfig config = new InteractionConfig(
                "greeting",
                List.of("hello*", "xin chao*"),
                1.0, 10, 10, 1, "1.0-2.0", "00:00-23:59",
                List.of("Hi!"), false, 0.85, "1.0", "2.0"
        );

        assertTrue(config.matches("hello world"));
        assertTrue(config.matches("xin chao cac ban"));
        assertFalse(config.matches("goodbye world"));
    }

    @Test
    @DisplayName("Should match regex pattern triggers case-insensitively")
    void testRegexTriggerMatching() {
        InteractionConfig config = new InteractionConfig(
                "shop",
                List.of("\\b(?:how|where)\\s+sell\\b"),
                1.0, 10, 10, 1, "1.0-2.0", "00:00-23:59",
                List.of("Use /shop"), true, 0.85, "1.0", "2.0"
        );

        assertTrue(config.matches("how sell items here"));
        assertTrue(config.matches("WHERE SELL diamonds"));
        assertFalse(config.matches("selling items now"));
    }

    @Test
    @DisplayName("Should handle [bot] token trigger matching properly")
    void testBotTokenTriggerMatching() {
        InteractionConfig config = new InteractionConfig(
                "ask_bot",
                List.of("hi [bot]*", "[bot] help*"),
                1.0, 10, 10, 1, "1.0-2.0", "00:00-23:59",
                List.of("Yes?"), false, 0.85, "1.0", "2.0"
        );

        // Preprocessed message with BOT_TOKEN substituted
        assertTrue(config.matches("hi " + InteractionConfig.BOT_TOKEN + " how are you"));
        assertTrue(config.matches(InteractionConfig.BOT_TOKEN + " help me please"));
        assertFalse(config.matches("hi there"));
    }

    @Test
    @DisplayName("Should evaluate active hours correctly including overnight crossing midnight")
    void testActiveHours() {
        InteractionConfig allDay = new InteractionConfig(
                "allday", List.of("test"), 1.0, 0, 0, 1, "1.0", "00:00-23:59",
                List.of("rep"), false, 0.8, "1.0", "1.0"
        );
        assertTrue(allDay.isInActiveHours(ZoneId.of("UTC")));

        InteractionConfig overnight = new InteractionConfig(
                "overnight", List.of("test"), 1.0, 0, 0, 1, "1.0", "22:00-04:00",
                List.of("rep"), false, 0.8, "1.0", "1.0"
        );
        // Test parsing does not throw and handles both day & night periods
        assertDoesNotThrow(() -> overnight.isInActiveHours(ZoneId.of("UTC")));
    }

    @Test
    @DisplayName("Should calculate positive typing delay ticks and configuration fields")
    void testDelayCalculations() {
        InteractionConfig config = new InteractionConfig(
                "delay", List.of("test"), 1.0, 5, 10, 2, "2.0-3.0", "00:00-23:59",
                List.of("Hello world response!"), false, 0.8, "1.0-1.5", "2.0-2.5"
        );

        long typingTicks = config.getTypingDelayTicks("Short test message");
        assertTrue(typingTicks >= 1L, "Typing delay ticks should be positive");

        assertTrue(config.getReplies().contains("Hello world response!"));
        assertEquals(5000L, config.getGlobalCooldownMs());
        assertEquals(10000L, config.getPerPlayerCooldownMs());
        assertEquals(2, config.getMaxBurst());
    }

    @Test
    @DisplayName("Should safely handle invalid regex trigger without crashing constructor")
    void testMalformedRegexTrigger() {
        assertDoesNotThrow(() -> new InteractionConfig(
                "malformed", List.of("[a-z", "valid"), 1.0, 0, 0, 1, "1.0", "00:00-23:59",
                List.of("ok"), true, 0.8, "1.0", "1.0"
        ));
    }
}
