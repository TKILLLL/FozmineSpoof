package org.phantam.fozminespoofcore.ai.debug;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.phantam.fozminespoofapi.utils.DebugLogger;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class AiDebugTracerTest {

    private Logger logger;
    private List<LogRecord> records;

    @BeforeEach
    void setUp() {
        DebugLogger.setDebugEnabled(false);
        records = new ArrayList<>();
        logger = Logger.getLogger("AiDebugTracerTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });
    }

    @AfterEach
    void tearDown() {
        DebugLogger.setDebugEnabled(false);
    }

    @Test
    @DisplayName("Short-circuits when DebugLogger is disabled and emits [AI-<TAG>] when enabled")
    void testShortCircuitAndTraceFormatting() {
        assertFalse(AiDebugTracer.isEnabled());
        AiDebugTracer.trace(AiDebugTracer.Category.TRAFFIC, logger, "hello %s", "world");
        assertTrue(records.isEmpty(), "Must not log anything when debug mode is disabled");

        DebugLogger.setDebugEnabled(true);
        assertTrue(AiDebugTracer.isEnabled());
        AiDebugTracer.trace(AiDebugTracer.Category.CONFIG, logger, "loaded %s rpm=%d", "ai-config.yml", 12);
        assertEquals(1, records.size());
        assertEquals("[DEBUG] [AI-CONFIG] loaded ai-config.yml rpm=12", records.get(0).getMessage());
    }

    @Test
    @DisplayName("Redacts AIza, AQ., sk-, gsk_, Bearer tokens, generic credentials, and ?key= URLs in trace and redactSecrets")
    void testSecretRedaction() {
        String raw = "url=https://generativelanguage.googleapis.com/v1beta/models/gemini:generateContent?key=AIzaSyDummySecret123456 "
                + "aq=AQ.Ab8RN6DummyGoogleKey_XYZ.999 "
                + "apiKey=myInlineSecret api-key: hyphenSecret token=tokSecret123 secret=rawSecret456 "
                + "auth=Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig "
                + "openai=sk-proj-abc123XYZ groq=gsk_testGroqSecret999 key=rawQuerySecret";

        String redacted = AiDebugTracer.redactSecrets(raw);
        assertFalse(redacted.contains("AIzaSyDummySecret123456"));
        assertFalse(redacted.contains("AQ.Ab8RN6DummyGoogleKey_XYZ.999"));
        assertFalse(redacted.contains("myInlineSecret"));
        assertFalse(redacted.contains("hyphenSecret"));
        assertFalse(redacted.contains("tokSecret123"));
        assertFalse(redacted.contains("rawSecret456"));
        assertFalse(redacted.contains("eyJhbGciOiJIUzI1NiJ9"));
        assertFalse(redacted.contains("sk-proj-abc123XYZ"));
        assertFalse(redacted.contains("gsk_testGroqSecret999"));
        assertFalse(redacted.contains("rawQuerySecret"));
        assertTrue(redacted.contains("?key=[REDACTED]"));
        assertTrue(redacted.contains("aq=[REDACTED]"));
        assertTrue(redacted.contains("apiKey=[REDACTED]"));
        assertTrue(redacted.contains("api-key: [REDACTED]"));
        assertTrue(redacted.contains("token=[REDACTED]"));
        assertTrue(redacted.contains("secret=[REDACTED]"));
        assertTrue(redacted.contains("Bearer [REDACTED]"));
        assertEquals(redacted, AiDebugTracer.redactSecrets(redacted), "Redaction must be idempotent");

        DebugLogger.setDebugEnabled(true);
        AiDebugTracer.trace(AiDebugTracer.Category.BEHAVIOR, logger, "Request failed: %s", raw);
        assertEquals(1, records.size());
        String logged = records.get(0).getMessage();
        assertTrue(logged.contains("[AI-BEHAVIOR]"));
        assertFalse(logged.contains("AIzaSyDummySecret123456"));
        assertFalse(logged.contains("AQ.Ab8RN6DummyGoogleKey_XYZ.999"));
        assertFalse(logged.contains("myInlineSecret"));
        assertFalse(logged.contains("sk-proj-abc123XYZ"));
        assertFalse(logged.contains("gsk_testGroqSecret999"));
        assertFalse(logged.contains("eyJhbGciOiJIUzI1NiJ9"));
    }

    @Test
    @DisplayName("All 15 Category enum constants exist and truncate handles boundary lengths safely")
    void testCategoriesAndTruncate() {
        assertEquals(15, AiDebugTracer.Category.values().length);
        assertEquals("", AiDebugTracer.truncate(null, 10));
        assertEquals("", AiDebugTracer.truncate("hello", 0));
        assertEquals("he", AiDebugTracer.truncate("hello", 2));
        assertEquals("hel", AiDebugTracer.truncate("hello", 3));
        assertEquals("hello", AiDebugTracer.truncate("hello", 5));
        assertEquals("hello...", AiDebugTracer.truncate("hello world", 8));
        assertEquals("", AiDebugTracer.redactSecrets(null));
    }
}
