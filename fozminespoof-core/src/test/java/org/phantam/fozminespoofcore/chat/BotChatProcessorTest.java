package org.phantam.fozminespoofcore.chat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for static/package-private methods on BotChatProcessor.
 * No Bukkit server required.
 */
class BotChatProcessorTest {

    // ---- tokenizePlaceholders ----

    @Test
    @DisplayName("tokenizePlaceholders: replaces [bot] placeholder with token")
    void testTokenizeBotPlaceholder() {
        BotChatProcessor.TokenizedMessage result = BotChatProcessor.tokenizePlaceholders(
                "Hello [bot], how are you?", "BotAlpha", Map.of(), List.of()
        );
        // Result text should not contain "[bot]" any more; it should have a FOZPH token
        assertFalse(result.text().contains("[bot]"), "Should not contain [bot] placeholder");
        assertTrue(result.tokens().containsValue("BotAlpha"), "Token map should map to bot name");
    }

    @Test
    @DisplayName("tokenizePlaceholders: replaces %bot% placeholder with bot name token")
    void testTokenizeBotPercentPlaceholder() {
        BotChatProcessor.TokenizedMessage result = BotChatProcessor.tokenizePlaceholders(
                "Hi %bot%!", "BotBeta", Map.of(), List.of()
        );
        assertFalse(result.text().contains("%bot%"));
        assertTrue(result.tokens().containsValue("BotBeta"));
    }

    @Test
    @DisplayName("tokenizePlaceholders: [name] uses random online player name")
    void testTokenizeNamePlaceholder() {
        BotChatProcessor.TokenizedMessage result = BotChatProcessor.tokenizePlaceholders(
                "Hey [name], join me!", "BotGamma", Map.of(), List.of("PlayerX")
        );
        assertFalse(result.text().contains("[name]"), "Should not contain [name]");
        assertTrue(result.tokens().containsValue("PlayerX"), "Token should resolve to PlayerX");
    }

    @Test
    @DisplayName("tokenizePlaceholders: [name] resolves to empty string when no online players")
    void testTokenizeNamePlaceholderNoPlayers() {
        BotChatProcessor.TokenizedMessage result = BotChatProcessor.tokenizePlaceholders(
                "Hey [name]!", "BotGamma", Map.of(), List.of()
        );
        assertFalse(result.text().contains("[name]"));
        assertTrue(result.tokens().containsValue(""), "Token should be empty string when no players");
    }

    @Test
    @DisplayName("tokenizePlaceholders: explicit placeholder map overrides default")
    void testTokenizeExplicitOverride() {
        BotChatProcessor.TokenizedMessage result = BotChatProcessor.tokenizePlaceholders(
                "Hi [bot]!", "DefaultBot", Map.of("[bot]", "OverrideBot"), List.of()
        );
        assertTrue(result.tokens().containsValue("OverrideBot"), "Should use explicit override value");
    }

    @Test
    @DisplayName("tokenizePlaceholders: no placeholders returns unchanged text with empty token map")
    void testTokenizeNoPlaceholders() {
        String input = "No placeholders here.";
        BotChatProcessor.TokenizedMessage result = BotChatProcessor.tokenizePlaceholders(
                input, "Bot", Map.of(), List.of()
        );
        assertEquals(input, result.text());
        assertTrue(result.tokens().isEmpty());
    }

    // ---- restorePlaceholders ----

    @Test
    @DisplayName("restorePlaceholders: restores single token back")
    void testRestoreSingleToken() {
        Map<String, String> tokens = new LinkedHashMap<>();
        tokens.put("FOZPH0X", "PlayerOne");
        String result = BotChatProcessor.restorePlaceholders("Hello FOZPH0X!", tokens);
        assertEquals("Hello PlayerOne!", result);
    }

    @Test
    @DisplayName("restorePlaceholders: restores multiple tokens in order")
    void testRestoreMultipleTokens() {
        Map<String, String> tokens = new LinkedHashMap<>();
        tokens.put("FOZPH0X", "BotName");
        tokens.put("FOZPH1X", "PlayerName");
        String result = BotChatProcessor.restorePlaceholders("FOZPH0X says hi to FOZPH1X", tokens);
        assertEquals("BotName says hi to PlayerName", result);
    }

    @Test
    @DisplayName("restorePlaceholders: null text returns null")
    void testRestoreNullText() {
        assertNull(BotChatProcessor.restorePlaceholders(null, Map.of("FOZPH0X", "v")));
    }

    @Test
    @DisplayName("restorePlaceholders: null/empty token map returns text unchanged")
    void testRestoreNullOrEmptyTokens() {
        String text = "FOZPH0X still here";
        assertEquals(text, BotChatProcessor.restorePlaceholders(text, null));
        assertEquals(text, BotChatProcessor.restorePlaceholders(text, Map.of()));
    }

    // ---- Round-trip: tokenize → translate (identity) → restore ----

    @Test
    @DisplayName("Round-trip: tokenize then restore preserves placeholder values")
    void testRoundTrip() {
        String raw = "Hello [bot], greet [name]!";
        BotChatProcessor.TokenizedMessage tokenized = BotChatProcessor.tokenizePlaceholders(
                raw, "CoolBot", Map.of(), List.of("Alice")
        );
        // "translate" is identity here (no network call)
        String restored = BotChatProcessor.restorePlaceholders(tokenized.text(), tokenized.tokens());
        assertEquals("Hello CoolBot, greet Alice!", restored);
    }

    // ---- sanitizeChatText ----

    @Test
    @DisplayName("sanitizeChatText: strips control characters and collapses spaces")
    void testSanitizeChatText() {
        // Control chars (\r, \n, \t) are each replaced by " ", then all runs of whitespace collapsed to one space.
        // "hello\r\n  world\t!" -> "hello   world !" after ctrl->space, then -> "hello world !" after collapse.
        String result = BotChatProcessor.sanitizeChatText("hello\r\n  world\t!");
        assertEquals("hello world !", result);
    }

    @Test
    @DisplayName("sanitizeChatText: null returns null")
    void testSanitizeChatTextNull() {
        assertNull(BotChatProcessor.sanitizeChatText(null));
    }

    @Test
    @DisplayName("sanitizeChatText: truncates to 256 characters")
    void testSanitizeChatTextTruncates() {
        String result = BotChatProcessor.sanitizeChatText("x".repeat(300));
        assertNotNull(result);
        assertTrue(result.length() <= 256);
    }

    // ---- stripLeadingSlashes ----

    @Test
    @DisplayName("stripLeadingSlashes: removes leading slashes")
    void testStripLeadingSlashes() {
        assertEquals("hello", BotChatProcessor.stripLeadingSlashes("/hello"));
        assertEquals("hello", BotChatProcessor.stripLeadingSlashes("///hello"));
    }

    @Test
    @DisplayName("stripLeadingSlashes: no slashes returns unchanged")
    void testStripLeadingSlashesNoSlash() {
        assertEquals("hello world", BotChatProcessor.stripLeadingSlashes("hello world"));
    }

    @Test
    @DisplayName("stripLeadingSlashes: null returns empty string")
    void testStripLeadingSlashesNull() {
        assertEquals("", BotChatProcessor.stripLeadingSlashes(null));
    }

    // ---- formatCustomTemplate ----

    @Test
    @DisplayName("formatCustomTemplate: substitutes name and message placeholders")
    void testFormatCustomTemplate() {
        String result = BotChatProcessor.formatCustomTemplate(
                "<{name}> {message}", "TestBot", "Hello everyone"
        );
        assertEquals("<TestBot> Hello everyone", result);
    }

    @Test
    @DisplayName("formatCustomTemplate: null template uses default pattern")
    void testFormatCustomTemplateNullFormat() {
        // Default: "<{fakeplayer_name}> {fakeplayer_message}" after colorize (no color codes in that string)
        String result = BotChatProcessor.formatCustomTemplate(null, "Bot", "hi");
        assertTrue(result.contains("Bot"));
        assertTrue(result.contains("hi"));
    }
}
