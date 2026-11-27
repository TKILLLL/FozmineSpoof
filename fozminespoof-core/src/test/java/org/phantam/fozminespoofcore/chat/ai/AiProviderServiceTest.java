package org.phantam.fozminespoofcore.chat.ai;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for static pure methods on AiProviderService that require no server.
 */
class AiProviderServiceTest {

    // ---- parseOpenAIResponse ----

    @Test
    @DisplayName("parseOpenAIResponse: returns content from normal OpenAI response")
    void testParseOpenAIResponseNormal() {
        String json = """
                {"choices":[{"message":{"role":"assistant","content":"Hello there!"}}]}
                """;
        assertEquals("Hello there!", AiProviderService.parseOpenAIResponse(json));
    }

    @Test
    @DisplayName("parseOpenAIResponse: returns null on null/blank input")
    void testParseOpenAIResponseNullBlank() {
        assertNull(AiProviderService.parseOpenAIResponse(null));
        assertNull(AiProviderService.parseOpenAIResponse("   "));
    }

    @Test
    @DisplayName("parseOpenAIResponse: returns null on empty choices array")
    void testParseOpenAIResponseEmptyChoices() {
        String json = "{\"choices\":[]}";
        assertNull(AiProviderService.parseOpenAIResponse(json));
    }

    @Test
    @DisplayName("parseOpenAIResponse: returns null when content is null JSON value")
    void testParseOpenAIResponseNullContent() {
        String json = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":null}}]}";
        assertNull(AiProviderService.parseOpenAIResponse(json));
    }

    @Test
    @DisplayName("parseOpenAIResponse: returns null on malformed JSON")
    void testParseOpenAIResponseMalformed() {
        assertNull(AiProviderService.parseOpenAIResponse("{not json at all}}}"));
    }

    // ---- parseGeminiResponse ----

    @Test
    @DisplayName("parseGeminiResponse: returns concatenated text parts")
    void testParseGeminiResponseNormal() {
        String json = """
                {"candidates":[{"content":{"parts":[{"text":"Hello"},{"text":" world"}]}}]}
                """;
        assertEquals("Hello world", AiProviderService.parseGeminiResponse(json));
    }

    @Test
    @DisplayName("parseGeminiResponse: skips thought blocks")
    void testParseGeminiResponseSkipsThought() {
        String json = """
                {"candidates":[{"content":{"parts":[
                  {"thought":true,"text":"internal thinking"},
                  {"text":"visible response"}
                ]}}]}
                """;
        assertEquals("visible response", AiProviderService.parseGeminiResponse(json));
    }

    @Test
    @DisplayName("parseGeminiResponse: returns null when only thought blocks present")
    void testParseGeminiResponseOnlyThoughts() {
        String json = """
                {"candidates":[{"content":{"parts":[
                  {"thought":true,"text":"only internal"}
                ]}}]}
                """;
        assertNull(AiProviderService.parseGeminiResponse(json));
    }

    @Test
    @DisplayName("parseGeminiResponse: returns null on null/blank input")
    void testParseGeminiResponseNullBlank() {
        assertNull(AiProviderService.parseGeminiResponse(null));
        assertNull(AiProviderService.parseGeminiResponse(""));
    }

    @Test
    @DisplayName("parseGeminiResponse: returns null on empty candidates")
    void testParseGeminiResponseEmptyCandidates() {
        assertNull(AiProviderService.parseGeminiResponse("{\"candidates\":[]}"));
    }

    @Test
    @DisplayName("parseGeminiResponse: returns null on empty parts")
    void testParseGeminiResponseEmptyParts() {
        String json = "{\"candidates\":[{\"content\":{\"parts\":[]}}]}";
        assertNull(AiProviderService.parseGeminiResponse(json));
    }

    // ---- resolveCustomChatCompletionsUrl ----

    @Test
    @DisplayName("resolveCustomChatCompletionsUrl: appends /chat/completions when missing")
    void testResolveCustomChatCompletionsUrlAppends() {
        assertEquals("http://localhost:11434/chat/completions",
                AiProviderService.resolveCustomChatCompletionsUrl("http://localhost:11434"));
    }

    @Test
    @DisplayName("resolveCustomChatCompletionsUrl: does not double-append /chat/completions")
    void testResolveCustomChatCompletionsUrlNoDouble() {
        assertEquals("http://localhost:11434/chat/completions",
                AiProviderService.resolveCustomChatCompletionsUrl("http://localhost:11434/chat/completions"));
    }

    @Test
    @DisplayName("resolveCustomChatCompletionsUrl: strips trailing slashes before appending")
    void testResolveCustomChatCompletionsUrlStripsTrailing() {
        assertEquals("http://localhost:11434/chat/completions",
                AiProviderService.resolveCustomChatCompletionsUrl("http://localhost:11434///"));
    }

    // ---- sanitizeApiKey ----

    @Test
    @DisplayName("sanitizeApiKey: returns null for placeholder sentinel")
    void testSanitizeApiKeyPlaceholder() {
        assertNull(AiProviderService.sanitizeApiKey("YOUR_API_KEY_HERE"));
    }

    @Test
    @DisplayName("sanitizeApiKey: returns null for null and blank")
    void testSanitizeApiKeyNullBlank() {
        assertNull(AiProviderService.sanitizeApiKey(null));
        assertNull(AiProviderService.sanitizeApiKey("   "));
    }

    @Test
    @DisplayName("sanitizeApiKey: trims and returns valid key")
    void testSanitizeApiKeyValid() {
        assertEquals("sk-abc123", AiProviderService.sanitizeApiKey("  sk-abc123  "));
    }

    // ---- redactSecret ----

    @Test
    @DisplayName("redactSecret: replaces secret with [REDACTED]")
    void testRedactSecret() {
        assertEquals("Error [REDACTED] occurred", AiProviderService.redactSecret("Error myKey123 occurred", "myKey123"));
    }

    @Test
    @DisplayName("redactSecret: returns empty string on null text")
    void testRedactSecretNullText() {
        assertEquals("", AiProviderService.redactSecret(null, "key"));
    }

    @Test
    @DisplayName("redactSecret: returns text unchanged when secret is null/empty")
    void testRedactSecretNullSecret() {
        assertEquals("hello", AiProviderService.redactSecret("hello", null));
        assertEquals("hello", AiProviderService.redactSecret("hello", ""));
    }
}
