package org.phantam.fozminespoofcore.database;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class DatabaseCredentialFactoryTest {

    @Test
    @DisplayName("Valid table names are preserved")
    void testValidTableNames() {
        assertEquals("fozminespoof_players", DatabaseCredentialFactory.getSafeTableName("fozminespoof_players"));
        assertEquals("_custom_bots_2", DatabaseCredentialFactory.getSafeTableName("_custom_bots_2"));
        assertEquals("Players", DatabaseCredentialFactory.getSafeTableName("Players"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "---", "!@#$%^&*()", "123bots", "0_players", "999", "select", "TABLE", "Order", "group", "drop"})
    @DisplayName("Invalid, empty, digit-leading, or reserved SQL keyword table names fall back to default")
    void testInvalidTableNameFallbacks(String rawName) {
        assertEquals("fozminespoof", DatabaseCredentialFactory.getSafeTableName(rawName));
    }

    @Test
    @DisplayName("Null table name falls back to default")
    void testNullTableName() {
        assertEquals("fozminespoof", DatabaseCredentialFactory.getSafeTableName(null));
    }

    @Test
    @DisplayName("Special characters are stripped and overlong table names are truncated to 64 chars")
    void testSanitizationAndLengthLimit() {
        assertEquals("botsDROPTABLEusers", DatabaseCredentialFactory.getSafeTableName("bots; DROP TABLE users;--"));

        String longName = "a".repeat(100);
        String result = DatabaseCredentialFactory.getSafeTableName(longName);
        assertEquals(64, result.length());
        assertEquals("a".repeat(64), result);
    }

    @Test
    @DisplayName("Proxy sync table name preserves hyphens and strips SQL injection payloads")
    void testProxySyncTableNameSanitization() {
        assertEquals("survival-server-01", DatabaseCredentialFactory.sanitizeBungeeName("survival-server-01"));
        assertEquals("proxy_sync_survival-server-01", DatabaseCredentialFactory.getSafeProxySyncTableName("survival-server-01"));

        assertEquals("proxy_sync_default", DatabaseCredentialFactory.getSafeProxySyncTableName(null));
        assertEquals("proxy_sync_default", DatabaseCredentialFactory.getSafeProxySyncTableName(""));
        assertEquals("proxy_sync_default", DatabaseCredentialFactory.getSafeProxySyncTableName("```;!$ "));

        String malicious = DatabaseCredentialFactory.getSafeProxySyncTableName("srv`; DROP TABLE fozminespoof; --");
        assertTrue(malicious.startsWith("proxy_sync_"));
        assertTrue(malicious.matches("^[a-zA-Z0-9_-]+$"));
        assertFalse(malicious.contains("`"));
        assertFalse(malicious.contains(";"));

        String veryLong = DatabaseCredentialFactory.getSafeProxySyncTableName("node-" + "x".repeat(100));
        assertTrue(veryLong.length() <= 64);
    }
}
