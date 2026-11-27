package org.phantam.fozminespoofcore.manager;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class SkinManagerTest {

    @Test
    @DisplayName("Should successfully parse valid skin response with value and signature")
    void testParseValidSkinResponse() {
        String json = """
                {
                  "uuid": "069a79f4-44e9-4726-a5be-fca90e38aaf5",
                  "username": "Notch",
                  "textures": {
                    "raw": {
                      "value": "eyJ0ZXh0dXJlcyI6eyJTS0lOIjp7InVybCI6Imh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvMjc5YjM5In19fQ==",
                      "signature": "MCwCFAGa5r8W/..."
                    }
                  }
                }
                """;

        Optional<SkinManager.SkinProperty> result = SkinManager.parseSkinResponse(json, "Notch");
        assertTrue(result.isPresent());
        assertEquals("eyJ0ZXh0dXJlcyI6eyJTS0lOIjp7InVybCI6Imh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvMjc5YjM5In19fQ==", result.get().value());
        assertEquals("MCwCFAGa5r8W/...", result.get().signature());
    }

    @Test
    @DisplayName("Should parse skin response with null signature")
    void testParseSkinResponseWithoutSignature() {
        String json = """
                {
                  "username": "Alex",
                  "textures": {
                    "raw": {
                      "value": "sample_texture_value"
                    }
                  }
                }
                """;

        Optional<SkinManager.SkinProperty> result = SkinManager.parseSkinResponse(json, "Alex");
        assertTrue(result.isPresent());
        assertEquals("sample_texture_value", result.get().value());
        assertNull(result.get().signature());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "   ",
            "not-json",
            "[]",
            "{\"username\": \"Steve\"}",
            "{\"textures\": {}}",
            "{\"textures\": {\"raw\": {}}}",
            "{\"textures\": {\"raw\": {\"value\": \"\"}}}",
            "{\"textures\": {\"raw\": {\"value\": \"   \"}}}"
    })
    @DisplayName("Should return empty Optional for malformed, incomplete, or missing texture JSON")
    void testParseMalformedSkinResponses(String input) {
        Optional<SkinManager.SkinProperty> result = SkinManager.parseSkinResponse(input, "Steve");
        assertTrue(result.isEmpty());
    }

    @Test
    @DisplayName("Should return empty Optional when input is null")
    void testParseNullSkinResponse() {
        Optional<SkinManager.SkinProperty> result = SkinManager.parseSkinResponse(null, "Steve");
        assertTrue(result.isEmpty());
    }
}
