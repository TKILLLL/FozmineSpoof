package org.phantam.fozminespoofcore.chat.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.phantam.fozminespoofcore.config.AiConfig;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Pure-JVM unit & local wire tests for {@link AiProviderService}.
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

    @Test
    @DisplayName("parseOpenAIResponse: logs WARNING on finish_reason=length or refusal with empty content")
    void testParseOpenAIResponseLogsDiagnostics() {
        List<String> warnings = new ArrayList<>();
        Logger logger = capturingLogger("openai-diag", warnings);

        String lengthJson = "{\"choices\":[{\"finish_reason\":\"length\",\"message\":{\"role\":\"assistant\",\"content\":\"\"}}]}";
        assertNull(AiProviderService.parseOpenAIResponse(lengthJson, "OpenAI", logger));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("finish_reason=length")), "Expected finish_reason=length warning");

        warnings.clear();
        String refusalJson = "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":null,\"refusal\":\"cannot comply\"}}]}";
        assertNull(AiProviderService.parseOpenAIResponse(refusalJson, "OpenAI", logger));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("refusal=cannot comply")), "Expected refusal warning");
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
    @DisplayName("parseGeminiResponse: returns null and logs WARNING when only thought blocks present")
    void testParseGeminiResponseOnlyThoughts() {
        List<String> warnings = new ArrayList<>();
        Logger logger = capturingLogger("gemini-thought", warnings);
        String json = """
                {"candidates":[{"finishReason":"MAX_TOKENS","content":{"parts":[
                  {"thought":true,"text":"only internal"}
                ]}}]}
                """;
        assertNull(AiProviderService.parseGeminiResponse(json, logger));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("MAX_TOKENS") && w.contains("thoughtPartsOnly=true")),
                "Expected MAX_TOKENS thought-only diagnostic warning");
    }

    @Test
    @DisplayName("parseGeminiResponse: logs promptFeedback.blockReason on safety-blocked response")
    void testParseGeminiResponseSafetyBlocked() {
        List<String> warnings = new ArrayList<>();
        Logger logger = capturingLogger("gemini-safety", warnings);
        String json = "{\"promptFeedback\":{\"blockReason\":\"SAFETY\"},\"candidates\":[]}";
        assertNull(AiProviderService.parseGeminiResponse(json, logger));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("SAFETY")), "Expected SAFETY blockReason warning");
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

    // ---- Gemini request body & thinkingConfig & contents normalization & minOutputTokens ----

    @Test
    @DisplayName("Gemini generationConfig: sets model-aware thinkingConfig across 2.5, 3.x, 4.x, and legacy models")
    void testGeminiThinkingConfigByModelFamily() {
        JsonObject flash25 = new JsonObject();
        AiProviderService.applyGeminiGenerationConfig(flash25, "gemini-2.5-flash", 128, 0.45);
        assertEquals(0, flash25.getAsJsonObject("thinkingConfig").get("thinkingBudget").getAsInt());
        assertEquals(128, flash25.get("maxOutputTokens").getAsInt());

        JsonObject pro25 = new JsonObject();
        AiProviderService.applyGeminiGenerationConfig(pro25, "gemini-2.5-pro", 128, 0.45);
        assertEquals(128, pro25.getAsJsonObject("thinkingConfig").get("thinkingBudget").getAsInt());
        assertTrue(pro25.get("maxOutputTokens").getAsInt() >= 384);

        JsonObject flash31 = new JsonObject();
        AiProviderService.applyGeminiGenerationConfig(flash31, "gemini-3.1-flash-lite", 128, 0.45);
        assertEquals("minimal", flash31.getAsJsonObject("thinkingConfig").get("thinkingLevel").getAsString());
        assertFalse(flash31.getAsJsonObject("thinkingConfig").has("thinkingBudget"));
        assertEquals(128, flash31.get("maxOutputTokens").getAsInt());

        JsonObject pro3 = new JsonObject();
        AiProviderService.applyGeminiGenerationConfig(pro3, "gemini-3-pro", 128, 0.45);
        assertEquals("low", pro3.getAsJsonObject("thinkingConfig").get("thinkingLevel").getAsString());
        assertTrue(pro3.get("maxOutputTokens").getAsInt() >= 512);

        JsonObject legacy20 = new JsonObject();
        AiProviderService.applyGeminiGenerationConfig(legacy20, "gemini-2.0-flash", 128, 0.45);
        assertFalse(legacy20.has("thinkingConfig"));
        assertEquals(128, legacy20.get("maxOutputTokens").getAsInt());
    }

    @Test
    @DisplayName("minOutputTokens headroom: raises maxOutputTokens / max_completion_tokens / max_tokens for structured multi-bot JSON scripts")
    void testMinOutputTokensHeadroom() {
        AiConfig.ProviderConfig geminiCfg = new AiConfig.ProviderConfig("gemini-2.5-flash", 128, 0.45, 0.0, 0.0);
        JsonObject geminiBody = AiProviderService.buildGeminiRequestBody("gemini-2.5-flash", geminiCfg, "sys", List.of(), "hi", 450);
        assertEquals(450, geminiBody.getAsJsonObject("generationConfig").get("maxOutputTokens").getAsInt());

        AiConfig.ProviderConfig geminiProCfg = new AiConfig.ProviderConfig("gemini-2.5-pro", 128, 0.45, 0.0, 0.0);
        JsonObject geminiProBody = AiProviderService.buildGeminiRequestBody("gemini-2.5-pro", geminiProCfg, "sys", List.of(), "hi", 450);
        assertEquals(450 + 256, geminiProBody.getAsJsonObject("generationConfig").get("maxOutputTokens").getAsInt());

        AiConfig.ProviderConfig gptStd = new AiConfig.ProviderConfig("gpt-4o-mini", 128, 0.45, 1.2, 1.5);
        JsonObject gptBody = AiProviderService.buildOpenAiRequestBody(gptStd, "sys", List.of(), "hi", 320);
        assertEquals(320, gptBody.get("max_completion_tokens").getAsInt());

        AiConfig.ProviderConfig gptReasoning = new AiConfig.ProviderConfig("o3-mini", 128, 0.45, 1.2, 1.5);
        JsonObject o3Body = AiProviderService.buildOpenAiRequestBody(gptReasoning, "sys", List.of(), "hi", 700);
        assertEquals(700, o3Body.get("max_completion_tokens").getAsInt());

        AiConfig.CustomProviderConfig custom = new AiConfig.CustomProviderConfig("http://localhost:11434/v1", "llama3", 96, 0.4);
        JsonObject customBody = AiProviderService.buildCustomRequestBody(custom, "sys", List.of(), "hi", 450);
        assertEquals(450, customBody.get("max_tokens").getAsInt());
    }

    @Test
    @DisplayName("Gemini contents normalization: prepends user turn for leading model turn (AI-to-AI Turn 3) and merges consecutive same-role turns")
    void testGeminiContentsNormalization() {
        List<AiProviderService.ChatMessage> turn3History = List.of(
                new AiProviderService.ChatMessage("assistant", "yo wanna mine?", 1L)
        );
        JsonArray contents = AiProviderService.buildNormalizedGeminiContents(turn3History, "sure bro");
        assertEquals(3, contents.size());
        assertEquals("user", contents.get(0).getAsJsonObject().get("role").getAsString());
        assertEquals("model", contents.get(1).getAsJsonObject().get("role").getAsString());
        assertEquals("user", contents.get(2).getAsJsonObject().get("role").getAsString());

        List<AiProviderService.ChatMessage> consecutiveUsers = List.of(
                new AiProviderService.ChatMessage("user", "hi", 1L),
                new AiProviderService.ChatMessage("assistant", "   ", 2L)
        );
        JsonArray merged = AiProviderService.buildNormalizedGeminiContents(consecutiveUsers, "still there?");
        assertEquals(1, merged.size());
        assertEquals("user", merged.get(0).getAsJsonObject().get("role").getAsString());
        assertEquals(2, merged.get(0).getAsJsonObject().getAsJsonArray("parts").size());
    }

    @Test
    @DisplayName("normalizeGeminiModelName: strips optional models/ prefix")
    void testNormalizeGeminiModelName() {
        assertEquals("gemini-2.5-flash", AiProviderService.normalizeGeminiModelName("models/gemini-2.5-flash"));
        assertEquals("gemini-3.1-flash-lite", AiProviderService.normalizeGeminiModelName("  MODELS/gemini-3.1-flash-lite  "));
        assertNull(AiProviderService.normalizeGeminiModelName("models/"));
    }

    // ---- OpenAI request body ----

    @Test
    @DisplayName("OpenAI request body: uses max_completion_tokens and omits sampling/penalties for o3/gpt-5 reasoning models")
    void testOpenAiRequestBodyReasoningVsStandard() {
        AiConfig.ProviderConfig standard = new AiConfig.ProviderConfig("gpt-4o-mini", 128, 0.45, 1.2, 1.5);
        JsonObject stdBody = AiProviderService.buildOpenAiRequestBody(standard, "sys", List.of(), "hi");
        assertEquals(128, stdBody.get("max_completion_tokens").getAsInt());
        assertFalse(stdBody.has("max_tokens"));
        assertEquals(0.45, stdBody.get("temperature").getAsDouble(), 1e-6);
        assertEquals(1.2, stdBody.get("presence_penalty").getAsDouble(), 1e-6);
        assertEquals(1.5, stdBody.get("frequency_penalty").getAsDouble(), 1e-6);

        AiConfig.ProviderConfig o3 = new AiConfig.ProviderConfig("o3-mini", 128, 0.45, 1.2, 1.5);
        JsonObject o3Body = AiProviderService.buildOpenAiRequestBody(o3, "sys", List.of(), "hi");
        assertTrue(o3Body.get("max_completion_tokens").getAsInt() >= 512);
        assertFalse(o3Body.has("max_tokens"));
        assertFalse(o3Body.has("temperature"));
        assertFalse(o3Body.has("presence_penalty"));
        assertFalse(o3Body.has("frequency_penalty"));

        AiConfig.ProviderConfig gpt5 = new AiConfig.ProviderConfig("gpt-5-mini", 64, 0.45, 1.2, 1.5);
        JsonObject gpt5Body = AiProviderService.buildOpenAiRequestBody(gpt5, "sys", List.of(), "hi");
        assertTrue(gpt5Body.get("max_completion_tokens").getAsInt() >= 512);
        assertFalse(gpt5Body.has("temperature"));
    }

    // ---- parseRetryAfterHeader ----

    @Test
    @DisplayName("parseRetryAfterHeader: parses integer seconds and returns 0 on missing/negative/invalid values")
    void testParseRetryAfterHeader() {
        assertEquals(15, AiProviderService.parseRetryAfterHeader("15"));
        assertEquals(42, AiProviderService.parseRetryAfterHeader("  42  "));
        assertEquals(0, AiProviderService.parseRetryAfterHeader("0"));
        assertEquals(0, AiProviderService.parseRetryAfterHeader("-10"));
        assertEquals(0, AiProviderService.parseRetryAfterHeader("not-a-number"));
        assertEquals(0, AiProviderService.parseRetryAfterHeader(null));
        assertEquals(0, AiProviderService.parseRetryAfterHeader("   "));
    }

    // ---- Wire tests with local HttpServer ----

    @Test
    @DisplayName("Wire test: Gemini request sends thinkingConfig, normalized contents, minOutputTokens, and notifies AiTrafficController on 429 & 200")
    void testGeminiWireRequestAndTrafficControllerNotifications() throws Exception {
        AtomicReference<String> capturedPath = new AtomicReference<>();
        AtomicReference<String> capturedKey = new AtomicReference<>();
        AtomicReference<String> capturedBody = new AtomicReference<>();
        AtomicReference<Integer> statusToReturn = new AtomicReference<>(200);
        AtomicReference<String> retryAfterHeader = new AtomicReference<>(null);
        AtomicReference<String> responseBody = new AtomicReference<>(
                "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"text\":\"hey bro!\"}]}}]}"
        );

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models/", exchange -> {
            capturedPath.set(exchange.getRequestURI().getPath());
            capturedKey.set(exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String retryHdr = retryAfterHeader.get();
            if (retryHdr != null) {
                exchange.getResponseHeaders().add("Retry-After", retryHdr);
            }
            byte[] resp = responseBody.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(statusToReturn.get(), resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        server.start();
        int port = server.getAddress().getPort();

        AiTrafficController trafficController = mock(AiTrafficController.class);
        AiProviderService service = new AiProviderService(
                Logger.getLogger("test-gemini-wire"),
                "http://127.0.0.1:" + port + "/openai",
                "http://127.0.0.1:" + port + "/models/",
                trafficController
        );
        try {
            AiConfig config = mock(AiConfig.class);
            when(config.getModelProvider()).thenReturn("  GEMINI  ");
            when(config.getApiKey()).thenReturn("AIzaTestSecret123");
            when(config.getGeminiConfig()).thenReturn(new AiConfig.ProviderConfig("models/gemini-2.5-flash", 128, 0.5, 0.0, 0.0));

            // 1. Successful HTTP 200 with minOutputTokens=450 -> notifies recordUpstreamSuccess()
            List<AiProviderService.ChatMessage> turn3History = List.of(
                    new AiProviderService.ChatMessage("assistant", "yo found diamonds?", 1L)
            );
            String reply = service.fetchAiResponseAsync(config, "Be friendly", turn3History, "yeah 5!", 450)
                    .get(5, TimeUnit.SECONDS);

            assertEquals("hey bro!", reply);
            assertEquals("/models/gemini-2.5-flash:generateContent", capturedPath.get());
            assertEquals("AIzaTestSecret123", capturedKey.get());

            JsonObject sent = JsonParser.parseString(capturedBody.get()).getAsJsonObject();
            assertEquals(0, sent.getAsJsonObject("generationConfig").getAsJsonObject("thinkingConfig").get("thinkingBudget").getAsInt());
            assertEquals(450, sent.getAsJsonObject("generationConfig").get("maxOutputTokens").getAsInt());
            JsonArray contents = sent.getAsJsonArray("contents");
            assertEquals(3, contents.size());
            assertEquals("user", contents.get(0).getAsJsonObject().get("role").getAsString());
            assertEquals("model", contents.get(1).getAsJsonObject().get("role").getAsString());
            assertEquals("user", contents.get(2).getAsJsonObject().get("role").getAsString());
            verify(trafficController, times(1)).recordUpstreamSuccess();

            // 2. HTTP 429 with Retry-After: 12 -> notifies recordUpstreamRateLimit(12)
            statusToReturn.set(429);
            retryAfterHeader.set("12");
            responseBody.set("{\"error\":{\"status\":\"RESOURCE_EXHAUSTED\",\"message\":\"Quota exceeded\"}}");
            assertNull(service.fetchAiResponseAsync(config, "Be friendly", List.of(), "hi").get(5, TimeUnit.SECONDS));
            verify(trafficController, times(1)).recordUpstreamRateLimit(12);

            // 3. HTTP 429 without Retry-After header -> notifies recordUpstreamRateLimit(0)
            retryAfterHeader.set(null);
            assertNull(service.fetchAiResponseAsync(config, "Be friendly", List.of(), "hi").get(5, TimeUnit.SECONDS));
            verify(trafficController, times(1)).recordUpstreamRateLimit(0);
        } finally {
            service.shutdown();
            server.stop(0);
        }
    }

    @Test
    @DisplayName("Wire test: OpenAI & Custom local requests, HTTP 429 notification, & HTTP 4xx error redaction")
    void testOpenAiAndCustomWireAndErrorRedaction() throws Exception {
        AtomicReference<String> lastAuth = new AtomicReference<>();
        AtomicReference<String> lastBody = new AtomicReference<>();
        AtomicReference<Integer> statusToReturn = new AtomicReference<>(200);
        AtomicReference<String> retryAfterHeader = new AtomicReference<>(null);
        AtomicReference<String> bodyToReturn = new AtomicReference<>(
                "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":\"mining rn\"}}]}"
        );

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            lastAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String retryHdr = retryAfterHeader.get();
            if (retryHdr != null) {
                exchange.getResponseHeaders().add("Retry-After", retryHdr);
            }
            byte[] resp = bodyToReturn.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(statusToReturn.get(), resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        server.start();
        int port = server.getAddress().getPort();

        List<String> warnings = new ArrayList<>();
        Logger logger = capturingLogger("wire-errors", warnings);
        AiTrafficController trafficController = mock(AiTrafficController.class);
        AiProviderService service = new AiProviderService(
                logger,
                "http://127.0.0.1:" + port + "/v1/chat/completions",
                "http://127.0.0.1:" + port + "/models/",
                trafficController
        );
        try {
            // 1. Custom local without API key uses max_tokens with minOutputTokens=320 and notifies success
            AiConfig customCfg = mock(AiConfig.class);
            when(customCfg.getModelProvider()).thenReturn("custom-local");
            when(customCfg.getApiKey()).thenReturn("");
            when(customCfg.getCustomConfig()).thenReturn(
                    new AiConfig.CustomProviderConfig("http://127.0.0.1:" + port + "/v1/", "llama3", 96, 0.4));

            String customReply = service.fetchAiResponseAsync(customCfg, "sys", List.of(), "hi", 320)
                    .get(5, TimeUnit.SECONDS);
            assertEquals("mining rn", customReply);
            assertNull(lastAuth.get());
            JsonObject customSent = JsonParser.parseString(lastBody.get()).getAsJsonObject();
            assertEquals(320, customSent.get("max_tokens").getAsInt());
            verify(trafficController, times(1)).recordUpstreamSuccess();

            // 2. OpenAI HTTP 429 with Retry-After: 9 -> notifies recordUpstreamRateLimit(9)
            statusToReturn.set(429);
            retryAfterHeader.set("9");
            bodyToReturn.set("{\"error\":{\"type\":\"rate_limit_error\",\"message\":\"Too many requests\"}}");
            AiConfig gptCfg = mock(AiConfig.class);
            when(gptCfg.getModelProvider()).thenReturn("OPENAI");
            when(gptCfg.getApiKey()).thenReturn("sk-secret+key=99");
            when(gptCfg.getGptConfig()).thenReturn(new AiConfig.ProviderConfig("o3-mini", 64, 0.5, 1.0, 1.0));

            assertNull(service.fetchAiResponseAsync(gptCfg, "sys", List.of(), "hi").get(5, TimeUnit.SECONDS));
            verify(trafficController, times(1)).recordUpstreamRateLimit(9);

            // 3. OpenAI HTTP 400 error redacts API key and does NOT trigger 429 backoff
            statusToReturn.set(400);
            retryAfterHeader.set(null);
            bodyToReturn.set("{\"error\":{\"type\":\"invalid_request_error\",\"message\":\"Bad key sk-secret+key=99\"}}");

            String failed = service.fetchAiResponseAsync(gptCfg, "sys", List.of(), "hi")
                    .get(5, TimeUnit.SECONDS);
            assertNull(failed);
            assertEquals("Bearer sk-secret+key=99", lastAuth.get());
            assertTrue(warnings.stream().anyMatch(w -> w.contains("HTTP 400") && w.contains("[REDACTED]") && !w.contains("sk-secret+key=99")),
                    "Expected redacted HTTP 400 diagnostic warning, got: " + warnings);
            verify(trafficController, never()).recordUpstreamRateLimit(0);

            // 4. Unknown provider warns instead of falling through to OpenAI
            warnings.clear();
            AiConfig unknownCfg = mock(AiConfig.class);
            when(unknownCfg.getModelProvider()).thenReturn("GEMNI");
            assertNull(service.fetchAiResponseAsync(unknownCfg, "sys", List.of(), "hi").get(5, TimeUnit.SECONDS));
            assertTrue(warnings.stream().anyMatch(w -> w.contains("Unknown AI provider")),
                    "Expected unknown provider warning");
        } finally {
            service.shutdown();
            server.stop(0);
        }
    }

    // ---- Transient HTTP 502/503/504 & Timeout Retry Wire Tests ----

    @Test
    @DisplayName("Wire test: HTTP 503 retries automatically and succeeds on 3rd attempt with zero WARNING logs")
    void testTransient503RetriesAndSucceeds() throws Exception {
        AtomicInteger callCount = new AtomicInteger(0);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models/", exchange -> {
            int attempt = callCount.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            if (attempt <= 2) {
                byte[] err = "{\"error\":{\"status\":\"UNAVAILABLE\",\"message\":\"high demand\"}}"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(503, err.length);
                exchange.getResponseBody().write(err);
            } else {
                byte[] ok = "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"text\":\"recovered ok\"}]}}]}"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, ok.length);
                exchange.getResponseBody().write(ok);
            }
            exchange.close();
        });
        server.start();
        int port = server.getAddress().getPort();

        List<String> warnings = new ArrayList<>();
        Logger logger = capturingLogger("retry-503-ok", warnings);
        AiTrafficController trafficController = mock(AiTrafficController.class);
        AiProviderService service = new AiProviderService(
                logger,
                "http://127.0.0.1:" + port + "/openai",
                "http://127.0.0.1:" + port + "/models/",
                trafficController,
                Duration.ofSeconds(5),
                20L
        );
        try {
            AiConfig config = mock(AiConfig.class);
            when(config.getModelProvider()).thenReturn("GEMINI");
            when(config.getApiKey()).thenReturn("AIzaRetryTestKey");
            when(config.getGeminiConfig()).thenReturn(new AiConfig.ProviderConfig("gemini-2.5-flash", 128, 0.45, 0.0, 0.0));

            String reply = service.fetchAiResponseAsync(config, "sys", List.of(), "hi")
                    .get(5, TimeUnit.SECONDS);

            assertEquals("recovered ok", reply);
            assertEquals(3, callCount.get(), "Expected initial attempt + 2 retries");
            assertTrue(warnings.isEmpty(), "Intermediate 503 retries must not log WARNING, got: " + warnings);
            verify(trafficController, times(1)).recordUpstreamSuccess();
        } finally {
            service.shutdown();
            server.stop(0);
        }
    }

    @Test
    @DisplayName("Wire test: HTTP 503 exhausted returns null with single WARNING; HTTP 404 does NOT retry")
    void testTransient503ExhaustedAnd404NoRetry() throws Exception {
        AtomicInteger callCount = new AtomicInteger(0);
        AtomicInteger statusToReturn = new AtomicInteger(503);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models/", exchange -> {
            callCount.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            int code = statusToReturn.get();
            byte[] err = ("{\"error\":{\"status\":\"ERR_" + code + "\",\"message\":\"upstream error\"}}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(code, err.length);
            exchange.getResponseBody().write(err);
            exchange.close();
        });
        server.start();
        int port = server.getAddress().getPort();

        List<String> warnings = new ArrayList<>();
        Logger logger = capturingLogger("retry-exhausted", warnings);
        AiTrafficController trafficController = mock(AiTrafficController.class);
        AiProviderService service = new AiProviderService(
                logger,
                "http://127.0.0.1:" + port + "/openai",
                "http://127.0.0.1:" + port + "/models/",
                trafficController,
                Duration.ofSeconds(5),
                20L
        );
        try {
            AiConfig config = mock(AiConfig.class);
            when(config.getModelProvider()).thenReturn("GEMINI");
            when(config.getApiKey()).thenReturn("AIzaRetryTestKey");
            when(config.getGeminiConfig()).thenReturn(new AiConfig.ProviderConfig("gemini-2.5-flash", 128, 0.45, 0.0, 0.0));

            // 1. Exhausted 503 -> 3 attempts total, returns null, logs exactly 1 WARNING
            String reply503 = service.fetchAiResponseAsync(config, "sys", List.of(), "hi")
                    .get(5, TimeUnit.SECONDS);
            assertNull(reply503);
            assertEquals(3, callCount.get(), "Expected 1 initial + 2 retries for 503");
            assertEquals(1, warnings.size(), "Expected exactly 1 WARNING after retries exhausted, got: " + warnings);
            assertTrue(warnings.get(0).contains("HTTP 503") && warnings.get(0).contains("3 attempts"));
            verify(trafficController, never()).recordUpstreamSuccess();

            // 2. Non-retryable 404 -> strictly 1 attempt, NO retry
            callCount.set(0);
            warnings.clear();
            statusToReturn.set(404);
            String reply404 = service.fetchAiResponseAsync(config, "sys", List.of(), "hi")
                    .get(5, TimeUnit.SECONDS);
            assertNull(reply404);
            assertEquals(1, callCount.get(), "HTTP 404 must NOT retry");
            assertEquals(1, warnings.size());
            assertTrue(warnings.get(0).contains("HTTP 404"));
        } finally {
            service.shutdown();
            server.stop(0);
        }
    }

    @Test
    @DisplayName("Wire test: HttpTimeoutException retries once asynchronously and succeeds on 2nd attempt")
    void testHttpTimeoutRetriesOnceAndSucceeds() throws Exception {
        AtomicInteger callCount = new AtomicInteger(0);
        ExecutorService serverExec = Executors.newCachedThreadPool();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(serverExec);
        server.createContext("/models/", exchange -> {
            int attempt = callCount.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            if (attempt == 1) {
                try {
                    Thread.sleep(500L);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] ok = "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"text\":\"after timeout\"}]}}]}"
                    .getBytes(StandardCharsets.UTF_8);
            try {
                exchange.sendResponseHeaders(200, ok.length);
                exchange.getResponseBody().write(ok);
            } catch (Exception ignored) {
                // Client may have already closed timed-out connection on attempt 1
            } finally {
                exchange.close();
            }
        });
        server.start();
        int port = server.getAddress().getPort();

        List<String> warnings = new ArrayList<>();
        Logger logger = capturingLogger("retry-timeout", warnings);
        AiProviderService service = new AiProviderService(
                logger,
                "http://127.0.0.1:" + port + "/openai",
                "http://127.0.0.1:" + port + "/models/",
                null,
                Duration.ofMillis(150),
                20L
        );
        try {
            AiConfig config = mock(AiConfig.class);
            when(config.getModelProvider()).thenReturn("GEMINI");
            when(config.getApiKey()).thenReturn("AIzaTimeoutKey");
            when(config.getGeminiConfig()).thenReturn(new AiConfig.ProviderConfig("gemini-2.5-flash", 128, 0.45, 0.0, 0.0));

            String reply = service.fetchAiResponseAsync(config, "sys", List.of(), "hi")
                    .get(5, TimeUnit.SECONDS);

            assertEquals("after timeout", reply);
            assertEquals(2, callCount.get());
            assertTrue(warnings.isEmpty(), "Recovered timeout retry should not log WARNING, got: " + warnings);
        } finally {
            service.shutdown();
            server.stop(0);
            serverExec.shutdownNow();
        }
    }

    @Test
    @DisplayName("isRetryableTransientStatus & computeRetryDelayMs: retries only 502/503/504 with jittered ~1.2s/2.4s backoff")
    void testRetryStatusClassificationAndJitterBounds() {
        assertTrue(AiProviderService.isRetryableTransientStatus(502));
        assertTrue(AiProviderService.isRetryableTransientStatus(503));
        assertTrue(AiProviderService.isRetryableTransientStatus(504));
        assertFalse(AiProviderService.isRetryableTransientStatus(200));
        assertFalse(AiProviderService.isRetryableTransientStatus(400));
        assertFalse(AiProviderService.isRetryableTransientStatus(401));
        assertFalse(AiProviderService.isRetryableTransientStatus(403));
        assertFalse(AiProviderService.isRetryableTransientStatus(404));
        assertFalse(AiProviderService.isRetryableTransientStatus(429));
        assertFalse(AiProviderService.isRetryableTransientStatus(500));

        AiProviderService service = new AiProviderService(Logger.getLogger("jitter-test"));
        try {
            for (int i = 0; i < 20; i++) {
                long d1 = service.computeRetryDelayMs(1);
                long d2 = service.computeRetryDelayMs(2);
                assertTrue(d1 >= 1020L && d1 <= 1380L, "Attempt 1 delay out of ~1.2s jitter range: " + d1);
                assertTrue(d2 >= 2040L && d2 <= 2760L, "Attempt 2 delay out of ~2.4s jitter range: " + d2);
            }
        } finally {
            service.shutdown();
        }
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
    @DisplayName("redactSecret: replaces raw and URL-encoded secret with [REDACTED]")
    void testRedactSecret() {
        assertEquals("Error [REDACTED] occurred", AiProviderService.redactSecret("Error myKey123 occurred", "myKey123"));
        assertEquals("url=[REDACTED]", AiProviderService.redactSecret("url=key%2B1%3D2", "key+1=2"));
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

    private static Logger capturingLogger(String name, List<String> warnings) {
        Logger logger = Logger.getLogger("AiProviderServiceTest-" + name);
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        for (Handler h : logger.getHandlers()) {
            logger.removeHandler(h);
        }
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record.getLevel().intValue() >= Level.WARNING.intValue()) {
                    warnings.add(record.getMessage());
                }
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });
        return logger;
    }
}
