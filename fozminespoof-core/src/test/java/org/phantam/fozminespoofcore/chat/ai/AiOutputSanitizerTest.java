package org.phantam.fozminespoofcore.chat.ai;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.phantam.fozminespoofcore.config.AiConfig;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AiOutputSanitizerTest {

    private AiConfig defaultConfig() {
        AiConfig config = mock(AiConfig.class);
        when(config.isBlockCodeBlocks()).thenReturn(true);
        when(config.getBlockSensitiveWords()).thenReturn(List.of("as an ai", "openai", "gemini", "assistant"));
        when(config.isDisableSanitizationForHelp()).thenReturn(true);
        when(config.getNonAsciiHandling()).thenReturn("auto-detect");
        when(config.isOverrideBySpeakingStyle()).thenReturn(true);
        when(config.isForceLowercase()).thenReturn(true);
        when(config.isForceNoPunctuation()).thenReturn(true);
        return config;
    }

    @Test
    @DisplayName("Strips inline markdown, list markers, bot name prefixes, quotes, em-dashes, placeholders, and excessive caps")
    void testStripsAiSlopFormatting() {
        AiOutputSanitizer sanitizer = new AiOutputSanitizer();
        AiConfig config = defaultConfig();

        assertEquals("di mine thoi bro",
                sanitizer.sanitizeOutput("SteveBot: \"**di mine** thoi bro\"", config, "SteveBot", "", false));
        assertEquals("found 3 diamonds, heading back",
                sanitizer.sanitizeOutput("- found 3 diamonds — heading back", config, "SteveBot", "", false));
        assertEquals("hey everyone how is mining going",
                sanitizer.sanitizeOutput("HEY EVERYONE HOW IS MINING GOING", config, "SteveBot", "", false));
        // Short gaming acronyms stay intact
        assertEquals("GG bro",
                sanitizer.sanitizeOutput("GG bro", config, "SteveBot", "", false));
        // Leaked template placeholders stripped, while {player} in help commands preserved
        assertEquals("hello there",
                sanitizer.sanitizeOutput("{bot} hello there {prefix}", config, "SteveBot", "", false));
        assertEquals("Use /tp {player}",
                sanitizer.sanitizeOutput("FozmineBot: \"Use /tp {player}\"", config, "FozmineBot", "", true));
    }

    @Test
    @DisplayName("Applies speaking style lowercase/no-punctuation overrides and enforces MAX_CHAT_LENGTH")
    void testSpeakingStyleAndMaxLength() {
        AiOutputSanitizer sanitizer = new AiOutputSanitizer();
        AiConfig config = defaultConfig();

        assertEquals("hello bro how are you",
                sanitizer.sanitizeOutput("Hello Bro! How are you?", config, "SteveBot",
                        "never uses any capital letters and never uses any punctuation", false));

        String longInput = "word ".repeat(80);
        String out = sanitizer.sanitizeOutput(longInput, config, "SteveBot", "", false);
        assertNotNull(out);
        assertTrue(out.length() <= AiOutputSanitizer.MAX_CHAT_LENGTH);
    }
}
