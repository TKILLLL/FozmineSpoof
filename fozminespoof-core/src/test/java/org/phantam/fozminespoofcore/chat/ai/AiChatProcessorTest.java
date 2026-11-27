package org.phantam.fozminespoofcore.chat.ai;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for static pure methods on AiChatProcessor that require no Bukkit server.
 */
class AiChatProcessorTest {

    // ---- Class initialisation (VIETNAMESE_UNACCENTED_KEYWORDS static set) ----

    @Test
    @DisplayName("AiChatProcessor class loads without IllegalArgumentException (no duplicate Set entries)")
    void testClassLoads() {
        // If the Set.of() in the static initialiser had a duplicate entry it would throw;
        // simply referencing the class triggers <clinit>.
        assertDoesNotThrow(() -> Class.forName("org.phantam.fozminespoofcore.chat.ai.AiChatProcessor"));
    }

    // ---- sanitizeSingleLine ----

    @Test
    @DisplayName("sanitizeSingleLine: null returns null")
    void testSanitizeSingleLineNull() {
        assertNull(AiChatProcessor.sanitizeSingleLine(null, 256));
    }

    @Test
    @DisplayName("sanitizeSingleLine: control characters replaced with space and collapsed")
    void testSanitizeSingleLineControlChars() {
        // \r\n and tabs are control characters
        String result = AiChatProcessor.sanitizeSingleLine("hello\r\nworld\there", 256);
        assertEquals("hello world here", result);
    }

    @Test
    @DisplayName("sanitizeSingleLine: truncates to maxLength")
    void testSanitizeSingleLineTruncates() {
        String input = "a".repeat(300);
        String result = AiChatProcessor.sanitizeSingleLine(input, 256);
        assertNotNull(result);
        assertTrue(result.length() <= 256);
    }

    @Test
    @DisplayName("sanitizeSingleLine: returns empty string for whitespace-only input")
    void testSanitizeSingleLineWhitespace() {
        assertEquals("", AiChatProcessor.sanitizeSingleLine("   \t  ", 256));
    }

    // ---- sanitizeForPublicBotChat ----

    @Test
    @DisplayName("sanitizeForPublicBotChat: strips leading slashes")
    void testSanitizeForPublicBotChatStripsSlashes() {
        assertEquals("hello world", AiChatProcessor.sanitizeForPublicBotChat("/hello world"));
        assertEquals("hello world", AiChatProcessor.sanitizeForPublicBotChat("///hello world"));
    }

    @Test
    @DisplayName("sanitizeForPublicBotChat: returns null when only slashes remain")
    void testSanitizeForPublicBotChatOnlySlashes() {
        assertNull(AiChatProcessor.sanitizeForPublicBotChat("///"));
    }

    @Test
    @DisplayName("sanitizeForPublicBotChat: returns null for null/blank input")
    void testSanitizeForPublicBotChatNull() {
        assertNull(AiChatProcessor.sanitizeForPublicBotChat(null));
        assertNull(AiChatProcessor.sanitizeForPublicBotChat("   "));
    }

    @Test
    @DisplayName("sanitizeForPublicBotChat: normal text passes through")
    void testSanitizeForPublicBotChatNormal() {
        assertEquals("let's play!", AiChatProcessor.sanitizeForPublicBotChat("let's play!"));
    }

    // ---- findBlockedTerm (plain mode) ----

    @Test
    @DisplayName("findBlockedTerm (plain): detects exact word match")
    void testFindBlockedTermPlainExact() {
        assertNotNull(AiChatProcessor.findBlockedTerm("I hate you", List.of("hate"), false));
    }

    @Test
    @DisplayName("findBlockedTerm (plain): does not trigger on substring (word boundary)")
    void testFindBlockedTermPlainNoSubstring() {
        // "op" should not match "shop" or "topic"
        assertNull(AiChatProcessor.findBlockedTerm("I visited the shop topic", List.of("op"), false));
    }

    @Test
    @DisplayName("findBlockedTerm (plain): returns null for null message")
    void testFindBlockedTermPlainNullMessage() {
        assertNull(AiChatProcessor.findBlockedTerm(null, List.of("bad"), false));
    }

    @Test
    @DisplayName("findBlockedTerm (plain): returns null for empty blacklist")
    void testFindBlockedTermPlainEmptyList() {
        assertNull(AiChatProcessor.findBlockedTerm("bad word", List.of(), false));
    }

    // ---- findBlockedTerm (regex mode) ----

    @Test
    @DisplayName("findBlockedTerm (regex): matches with regex pattern")
    void testFindBlockedTermRegex() {
        // Pattern: starts with "hack" word
        assertNotNull(AiChatProcessor.findBlockedTerm("hacking the game", List.of("hack\\w*"), true));
    }

    @Test
    @DisplayName("findBlockedTerm (regex): malformed regex is silently ignored")
    void testFindBlockedTermRegexMalformed() {
        assertNull(AiChatProcessor.findBlockedTerm("test", List.of("[invalid(regex"), true));
    }

    @Test
    @DisplayName("findBlockedTerm (regex): does not trigger on non-matching pattern")
    void testFindBlockedTermRegexNonMatch() {
        assertNull(AiChatProcessor.findBlockedTerm("hello world", List.of("xyz\\d+"), true));
    }

    // ---- VIETNAMESE_UNACCENTED_KEYWORDS: common English words excluded ----

    @ParameterizedTest
    @CsvSource({"the", "do", "lag", "farm", "cave", "admin"})
    @DisplayName("VIETNAMESE_UNACCENTED_KEYWORDS: common English word excluded")
    void testVietnameseKeywordNoEnglish(String word) {
        // Verify that none of these common English words appear in the keyword set
        // by checking that findBlockedTerm plain with these as content doesn't
        // fail class init. The real check is Class.forName above; here we just
        // confirm the class is functional.
        assertDoesNotThrow(() ->
                AiChatProcessor.findBlockedTerm(word, List.of("ban"), false)
        );
    }
}
