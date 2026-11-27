package org.phantam.fozminespoofcore.chat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for static pure methods on TranslatorService that require no network or Bukkit server.
 */
class TranslatorServiceTest {

    // ---- resolveDeepLEndpoint ----

    @Test
    @DisplayName("resolveDeepLEndpoint: free key (ending :fx) uses free URL")
    void testResolveDeepLEndpointFree() {
        assertEquals(TranslatorService.DEEPL_FREE_URL, TranslatorService.resolveDeepLEndpoint("secret_key:fx"));
    }

    @Test
    @DisplayName("resolveDeepLEndpoint: pro key uses pro URL")
    void testResolveDeepLEndpointPro() {
        assertEquals(TranslatorService.DEEPL_PRO_URL, TranslatorService.resolveDeepLEndpoint("my-pro-key-abc123"));
    }

    @Test
    @DisplayName("resolveDeepLEndpoint: null key uses pro URL")
    void testResolveDeepLEndpointNull() {
        assertEquals(TranslatorService.DEEPL_PRO_URL, TranslatorService.resolveDeepLEndpoint(null));
    }

    // ---- parseGoogleResponse ----

    @Test
    @DisplayName("parseGoogleResponse: returns concatenated translation segments")
    void testParseGoogleResponse() {
        // Real Google Translate free API format:
        // root[0] = array of segment arrays; each segment array's element [0] is the translated text.
        // Structure: [ [ ["Hello world", "Hola mundo", null, null, 1] ], null, "es" ]
        String json = "[[[ \"Hello world\",\"Hola mundo\",null,null,1]],null,\"es\"]";
        assertEquals("Hello world", TranslatorService.parseGoogleResponse(json));
    }

    @Test
    @DisplayName("parseGoogleResponse: returns null on null/blank input")
    void testParseGoogleResponseNullBlank() {
        assertNull(TranslatorService.parseGoogleResponse(null));
        assertNull(TranslatorService.parseGoogleResponse(""));
    }

    @Test
    @DisplayName("parseGoogleResponse: returns null on wrong JSON structure")
    void testParseGoogleResponseWrongStructure() {
        assertNull(TranslatorService.parseGoogleResponse("{\"wrong\":\"structure\"}"));
    }

    @Test
    @DisplayName("parseGoogleResponse: returns null on malformed JSON")
    void testParseGoogleResponseMalformed() {
        assertNull(TranslatorService.parseGoogleResponse("{not json at all}}}"));
    }

    // ---- parseGCloudResponse ----

    @Test
    @DisplayName("parseGCloudResponse: returns translatedText from normal response")
    void testParseGCloudResponse() {
        String json = """
                {"data":{"translations":[{"translatedText":"Hola mundo","detectedSourceLanguage":"en"}]}}
                """;
        assertEquals("Hola mundo", TranslatorService.parseGCloudResponse(json));
    }

    @Test
    @DisplayName("parseGCloudResponse: returns null on null/blank input")
    void testParseGCloudResponseNullBlank() {
        assertNull(TranslatorService.parseGCloudResponse(null));
        assertNull(TranslatorService.parseGCloudResponse("   "));
    }

    @Test
    @DisplayName("parseGCloudResponse: returns null when translations array is empty")
    void testParseGCloudResponseEmpty() {
        String json = "{\"data\":{\"translations\":[]}}";
        assertNull(TranslatorService.parseGCloudResponse(json));
    }

    @Test
    @DisplayName("parseGCloudResponse: returns null on missing data key")
    void testParseGCloudResponseMissingData() {
        assertNull(TranslatorService.parseGCloudResponse("{\"other\":\"field\"}"));
    }

    // ---- parseDeepLResponse ----

    @Test
    @DisplayName("parseDeepLResponse: returns text from normal response")
    void testParseDeepLResponse() {
        String json = """
                {"translations":[{"detected_source_language":"EN","text":"Hola mundo"}]}
                """;
        assertEquals("Hola mundo", TranslatorService.parseDeepLResponse(json));
    }

    @Test
    @DisplayName("parseDeepLResponse: returns null on null/blank input")
    void testParseDeepLResponseNullBlank() {
        assertNull(TranslatorService.parseDeepLResponse(null));
        assertNull(TranslatorService.parseDeepLResponse(""));
    }

    @Test
    @DisplayName("parseDeepLResponse: returns null when translations array is empty")
    void testParseDeepLResponseEmpty() {
        assertNull(TranslatorService.parseDeepLResponse("{\"translations\":[]}"));
    }

    @Test
    @DisplayName("parseDeepLResponse: returns null on malformed JSON")
    void testParseDeepLResponseMalformed() {
        assertNull(TranslatorService.parseDeepLResponse("{bad json"));
    }
}
