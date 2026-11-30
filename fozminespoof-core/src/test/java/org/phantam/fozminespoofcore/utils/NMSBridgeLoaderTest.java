package org.phantam.fozminespoofcore.utils;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class NMSBridgeLoaderTest {

    @ParameterizedTest
    @CsvSource({
            "1.19.4, 1_19_4",
            "1.20, 1_20_1",
            "1.20.1, 1_20_1",
            "1.20.2, 1_20_2",
            "1.20.3, 1_20_4",
            "1.20.4, 1_20_4",
            "1.20.5, 1_20_6",
            "1.20.6, 1_20_6",
            "1.21, 1_21_1",
            "1.21.1, 1_21_1",
            "1.21.2, 1_21_3",
            "1.21.3, 1_21_3",
            "1.21.4, 1_21_4",
            "1.21.5, 1_21_5",
            "1.21.6, 1_21_8",
            "1.21.7, 1_21_8",
            "1.21.8, 1_21_8",
            "1.21.9, 1_21_10",
            "1.21.10, 1_21_10",
            "1.21.11, 1_21_11",
            "26.1, 26_1_1",
            "26.1.1, 26_1_1",
            "26.1.2, 26_1_1",
            "26.2, 26_2",
            "26.3, 26_3"
    })
    @DisplayName("Should resolve exact Minecraft version strings to correct bridge keys")
    void testExactVersionResolution(String inputVersion, String expectedKey) {
        assertEquals(expectedKey, NMSBridgeLoader.resolveVersionKey(inputVersion));
    }

    @ParameterizedTest
    @CsvSource({
            "1.21.1-R0.1-SNAPSHOT, 1_21_1",
            "1.20.4-git-Paper-497, 1_20_4",
            "1.19.4-482, 1_19_4",
            "1.21.8-R0.1-SNAPSHOT, 1_21_8",
            "1.21.10-git-Paper-100, 1_21_10",
            "26.1.1+build.42, 26_1_1",
            "26.3+build.1, 26_3",
            "'1.21.4 (MC: 1.21.4)', 1_21_4"
    })
    @DisplayName("Should parse complex version strings with suffixes and build metadata")
    void testVersionWithBuildSuffixes(String inputVersion, String expectedKey) {
        assertEquals(expectedKey, NMSBridgeLoader.resolveVersionKey(inputVersion));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "1.18.2",
            "1.16.5",
            "1.19.3",
            "1.21.12",
            "26.4",
            "unknown",
            "foo.bar"
    })
    @DisplayName("Should return null for unsupported Minecraft versions")
    void testUnsupportedVersions(String inputVersion) {
        assertNull(NMSBridgeLoader.resolveVersionKey(inputVersion));
    }

    @Test
    @DisplayName("Should return null for null, empty, or whitespace-only versions")
    void testNullOrBlankVersion() {
        assertNull(NMSBridgeLoader.resolveVersionKey(null));
        assertNull(NMSBridgeLoader.resolveVersionKey(""));
        assertNull(NMSBridgeLoader.resolveVersionKey("   "));
    }
}
