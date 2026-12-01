package org.phantam.fozminespoofcore.ai.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionRequest;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionResponse;
import org.phantam.fozminespoofcore.ai.model.BehaviorSummarySnapshot;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.ReflexState;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;
import org.phantam.fozminespoofcore.ai.model.StrategicState;
import org.phantam.fozminespoofcore.chat.ai.AiTrafficController;
import org.phantam.fozminespoofcore.config.AiConfig;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Pure-JVM wire and unit tests for {@link AiApiClient}.
 */
class AiApiClientTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Wire test: Gemini request sets x-goog-api-key, responseMimeType=application/json, and parses BatchDecisionResponse")
    void testGeminiBatchDecisionWireRequest() throws Exception {
        AtomicReference<String> capturedPath = new AtomicReference<>();
        AtomicReference<String> capturedKey = new AtomicReference<>();
        AtomicReference<String> capturedBody = new AtomicReference<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models/", exchange -> {
            capturedPath.set(exchange.getRequestURI().getPath());
            capturedKey.set(exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String respJson = """
                    {
                      "candidates": [{
                        "finishReason": "STOP",
                        "content": {
                          "parts": [{
                            "text": "{\\"decisions\\":[{\\"botId\\":\\"bot-1\\",\\"state\\":\\"MINE\\",\\"targetX\\":12.0,\\"targetY\\":60.0,\\"targetZ\\":-8.0,\\"durationTicks\\":100,\\"urgency\\":0.7,\\"reason\\":\\"iron ore\\"}]}"
                          }]
                        }
                      }]
                    }
                    """;
            byte[] respBytes = respJson.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, respBytes.length);
            exchange.getResponseBody().write(respBytes);
            exchange.close();
        });
        server.start();
        int port = server.getAddress().getPort();

        AiBehaviorConfig config = writeConfig("""
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: "AIzaGeminiTestKey"
                  model: "models/gemini-2.5-flash"
                  max-tokens: 512
                  temperature: 0.25
                  max-requests-per-minute: 15
                """);

        AiApiClient client = new AiApiClient(
                config,
                silentLogger("gemini-wire"),
                "http://127.0.0.1:" + port + "/openai",
                "http://127.0.0.1:" + port + "/groq",
                "http://127.0.0.1:" + port + "/models/"
        );
        try {
            BatchDecisionResponse response = client.requestBatchDecisions(sampleRequest())
                    .get(5, TimeUnit.SECONDS);

            assertNotNull(response);
            assertEquals(1, response.decisions().size());
            assertEquals("bot-1", response.decisions().get(0).botId());
            assertEquals(StrategicState.MINE, response.decisions().get(0).state());
            assertEquals(12.0, response.decisions().get(0).targetX());

            assertEquals("/models/gemini-2.5-flash:generateContent", capturedPath.get());
            assertEquals("AIzaGeminiTestKey", capturedKey.get());

            JsonObject sent = JsonParser.parseString(capturedBody.get()).getAsJsonObject();
            JsonObject genConfig = sent.getAsJsonObject("generationConfig");
            assertEquals("application/json", genConfig.get("responseMimeType").getAsString());
            assertTrue(genConfig.has("responseSchema"));
            assertEquals("OBJECT", genConfig.getAsJsonObject("responseSchema").get("type").getAsString());
            assertEquals(680, genConfig.get("maxOutputTokens").getAsInt());
            assertEquals(0, genConfig.getAsJsonObject("thinkingConfig").get("thinkingBudget").getAsInt());
        } finally {
            client.shutdown();
            server.stop(0);
        }
    }

    @Test
    @DisplayName("Wire test: Gemini batch scales maxOutputTokens with bot count and logs finishReason + redacted preview on failed domain parse")
    void testGeminiTokenScalingAndFinishReasonTraceOnParseFailure() throws Exception {
        List<Integer> capturedMaxTokens = new ArrayList<>();
        AtomicReference<String> serverReplyText = new AtomicReference<>("{\"decisions\":[{\"botId\":\"b1\",\"state\":\"IDLE\"}]}");
        AtomicReference<String> serverFinishReason = new AtomicReference<>("STOP");

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models/", exchange -> {
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonObject sent = JsonParser.parseString(reqBody).getAsJsonObject();
            capturedMaxTokens.add(sent.getAsJsonObject("generationConfig").get("maxOutputTokens").getAsInt());

            JsonObject textPart = new JsonObject();
            textPart.addProperty("text", serverReplyText.get());
            JsonObject content = new JsonObject();
            content.add("parts", JsonParser.parseString("[]").getAsJsonArray());
            content.getAsJsonArray("parts").add(textPart);
            JsonObject cand = new JsonObject();
            cand.addProperty("finishReason", serverFinishReason.get());
            cand.add("content", content);
            JsonObject resp = new JsonObject();
            resp.add("candidates", JsonParser.parseString("[]").getAsJsonArray());
            resp.getAsJsonArray("candidates").add(cand);

            byte[] respBytes = resp.toString().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, respBytes.length);
            exchange.getResponseBody().write(respBytes);
            exchange.close();
        });
        server.start();
        int port = server.getAddress().getPort();

        List<String> logs = new ArrayList<>();
        DebugLogger.setDebugEnabled(true);
        AiBehaviorConfig config = writeConfig("""
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: "AIzaSecretScalingKey"
                  model: "gemini-2.5-flash"
                  max-tokens: 512
                  max-requests-per-minute: 30
                """);
        AiApiClient client = new AiApiClient(
                config,
                capturingAllLogger("scaling-trace", logs),
                "http://127.0.0.1:" + port + "/openai",
                "http://127.0.0.1:" + port + "/groq",
                "http://127.0.0.1:" + port + "/models/"
        );
        try {
            // 10 bots -> 420 + 10 * 260 = 3020
            List<BatchDecisionRequest.BotSnapshot> tenBots = new ArrayList<>();
            ContextVector ctx = new ContextVector(1.0, 1.0, 1.0, 0.0, 0.0, 0.0);
            for (int i = 0; i < 10; i++) {
                tenBots.add(new BatchDecisionRequest.BotSnapshot(
                        UUID.randomUUID().toString(), "Bot" + i, "", "", "",
                        StrategicState.IDLE, ReflexState.NONE, "", ctx, "world", 0, 64, 0, "PLAINS", "", ""
                ));
            }
            assertNotNull(client.requestBatchDecisions(
                    new BatchDecisionRequest(ServerBehaviorProfile.coldStartDefault(), 1L, "DAY", tenBots)
            ).get(5, TimeUnit.SECONDS));

            // 25 bots -> capped at 4096, and simulate MAX_TOKENS parse failure with secret in preview
            serverFinishReason.set("MAX_TOKENS");
            serverReplyText.set("{\"decisions\":[{\"botId\":\"Bot0\",\"state\":\"MINE\",\"reason\":\"AIzaSecretScalingKey truncated");
            List<BatchDecisionRequest.BotSnapshot> twentyFiveBots = new ArrayList<>(tenBots);
            for (int i = 10; i < 25; i++) {
                twentyFiveBots.add(new BatchDecisionRequest.BotSnapshot(
                        UUID.randomUUID().toString(), "Bot" + i, "", "", "",
                        StrategicState.IDLE, ReflexState.NONE, "", ctx, "world", 0, 64, 0, "PLAINS", "", ""
                ));
            }
            assertNull(client.requestBatchDecisions(
                    new BatchDecisionRequest(ServerBehaviorProfile.coldStartDefault(), 2L, "DAY", twentyFiveBots)
            ).get(5, TimeUnit.SECONDS));

            assertEquals(List.of(3020, 4096), capturedMaxTokens);
            assertEquals(3020, client.resolveBatchDecisionMaxTokens(
                    new BatchDecisionRequest(ServerBehaviorProfile.coldStartDefault(), 3L, "DAY", tenBots)));
            assertEquals(4096, client.resolveBatchDecisionMaxTokens(
                    new BatchDecisionRequest(ServerBehaviorProfile.coldStartDefault(), 4L, "DAY", twentyFiveBots)));
            assertTrue(logs.stream().anyMatch(m -> m.contains("[AI-BEHAVIOR]")
                            && m.contains("failed domain parse")
                            && m.contains("finishReason=MAX_TOKENS")
                            && m.contains("[REDACTED]")
                            && !m.contains("AIzaSecretScalingKey")),
                    "Expected finishReason=MAX_TOKENS and redacted preview in logs: " + logs);
        } finally {
            client.shutdown();
            server.stop(0);
        }
    }

    @Test
    @DisplayName("Wire test: OpenAI & Groq send Authorization Bearer and response_format json_object")
    void testOpenAiAndGroqResponseFormatWireRequests() throws Exception {
        AtomicReference<String> capturedAuth = new AtomicReference<>();
        AtomicReference<String> capturedBody = new AtomicReference<>();
        AtomicReference<String> responseText = new AtomicReference<>(
                "{\"decisions\":[{\"botId\":\"bot-1\",\"state\":\"WANDER\",\"durationTicks\":80,\"urgency\":0.4,\"reason\":\"roam\"}]}"
        );

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            capturedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            JsonObject wrapper = new JsonObject();
            JsonObject choice = new JsonObject();
            JsonObject msg = new JsonObject();
            msg.addProperty("role", "assistant");
            msg.addProperty("content", responseText.get());
            choice.add("message", msg);
            wrapper.add("choices", JsonParser.parseString("[]").getAsJsonArray());
            wrapper.getAsJsonArray("choices").add(choice);
            byte[] respBytes = wrapper.toString().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, respBytes.length);
            exchange.getResponseBody().write(respBytes);
            exchange.close();
        });
        server.start();
        int port = server.getAddress().getPort();
        String chatEndpoint = "http://127.0.0.1:" + port + "/v1/chat/completions";

        // 1. OpenAI batch decision
        AiBehaviorConfig openAiConfig = writeConfig("""
                enabled: true
                api:
                  provider: "OPENAI"
                  api-key: "sk-openai-wire-123"
                  model: "gpt-4o-mini"
                  max-tokens: 600
                  temperature: 0.3
                """);
        AiApiClient openAiClient = new AiApiClient(
                openAiConfig, silentLogger("openai-wire"),
                chatEndpoint, chatEndpoint, "http://127.0.0.1:" + port + "/models/"
        );
        try {
            BatchDecisionResponse resp = openAiClient.requestBatchDecisions(sampleRequest())
                    .get(5, TimeUnit.SECONDS);
            assertNotNull(resp);
            assertEquals(StrategicState.WANDER, resp.decisions().get(0).state());
            assertEquals("Bearer sk-openai-wire-123", capturedAuth.get());

            JsonObject sent = JsonParser.parseString(capturedBody.get()).getAsJsonObject();
            assertEquals("gpt-4o-mini", sent.get("model").getAsString());
            assertEquals("json_object", sent.getAsJsonObject("response_format").get("type").getAsString());
            assertEquals(680, sent.get("max_completion_tokens").getAsInt());
        } finally {
            openAiClient.shutdown();
        }

        // 2. Groq profile synthesis
        responseText.set("""
                {
                  "detected_gamemode_style": "SKYBLOCK",
                  "sprint_jump_probability": 0.58,
                  "retreat_health_threshold": 0.28,
                  "eat_food_threshold": 15,
                  "avg_combat_strafe_intensity": 0.65,
                  "idle_look_frequency": 0.32,
                  "common_commands": ["/is", "/spawn"],
                  "chat_tone_summary": "friendly skyblock grinders",
                  "sample_count": 200
                }
                """);
        AiBehaviorConfig groqConfig = writeConfig("""
                enabled: true
                api:
                  provider: "GROQ"
                  api-key: "gsk-groq-wire-456"
                  model: "llama-3.3-70b-versatile"
                  max-tokens: 400
                """);
        AiApiClient groqClient = new AiApiClient(
                groqConfig, silentLogger("groq-wire"),
                chatEndpoint, chatEndpoint, "http://127.0.0.1:" + port + "/models/"
        );
        try {
            BehaviorSummarySnapshot snapshot = new BehaviorSummarySnapshot(
                    200, 150, 0.58, 0.65, 0.32, 15.0, 10, 0.28, 5,
                    Map.of("WANDER", 120), Map.of("/is", 40), List.of("anyone selling cobble?")
            );
            ServerBehaviorProfile profile = groqClient.requestProfileSynthesis(
                    ServerBehaviorProfile.coldStartDefault(), snapshot
            ).get(5, TimeUnit.SECONDS);

            assertNotNull(profile);
            assertEquals("SKYBLOCK", profile.getDetectedGamemodeStyle());
            assertEquals(0.58, profile.getSprintJumpProbability(), 1e-6);
            assertEquals(15, profile.getEatFoodThreshold());
            assertEquals(List.of("/is", "/spawn"), profile.getCommonCommands());

            assertEquals("Bearer gsk-groq-wire-456", capturedAuth.get());
            JsonObject sent = JsonParser.parseString(capturedBody.get()).getAsJsonObject();
            assertEquals("json_object", sent.getAsJsonObject("response_format").get("type").getAsString());
            assertEquals(400, sent.get("max_tokens").getAsInt());
        } finally {
            groqClient.shutdown();
            server.stop(0);
        }
    }

    @Test
    @DisplayName("Wire test: HTTP 503 retries automatically and succeeds on 3rd attempt with zero WARNING logs")
    void testHttp503RetriesAndSucceeds() throws Exception {
        AtomicInteger attempts = new AtomicInteger(0);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models/", exchange -> {
            int attempt = attempts.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            if (attempt <= 2) {
                byte[] err = "{\"error\":{\"status\":\"UNAVAILABLE\",\"message\":\"overloaded\"}}"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(503, err.length);
                exchange.getResponseBody().write(err);
            } else {
                byte[] ok = """
                        {"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"{\\"decisions\\":[{\\"botId\\":\\"bot-1\\",\\"state\\":\\"IDLE\\",\\"durationTicks\\":40}]}"}]}}]}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, ok.length);
                exchange.getResponseBody().write(ok);
            }
            exchange.close();
        });
        server.start();
        int port = server.getAddress().getPort();

        List<String> warnings = new ArrayList<>();
        AiBehaviorConfig config = writeConfig("""
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: "AIzaRetry503Key"
                """);
        AiApiClient client = new AiApiClient(
                config,
                capturingLogger("503-ok", warnings),
                "http://127.0.0.1:" + port + "/openai",
                "http://127.0.0.1:" + port + "/groq",
                "http://127.0.0.1:" + port + "/models/",
                Duration.ofSeconds(5),
                15L,
                System::currentTimeMillis
        );
        try {
            BatchDecisionResponse response = client.requestBatchDecisions(sampleRequest())
                    .get(5, TimeUnit.SECONDS);
            assertNotNull(response);
            assertEquals(1, response.decisions().size());
            assertEquals(3, attempts.get());
            assertTrue(warnings.isEmpty(), "Expected no WARNING logs on recovered 503, got: " + warnings);
        } finally {
            client.shutdown();
            server.stop(0);
        }
    }

    @Test
    @DisplayName("Wire test: HTTP 429 enforces Retry-After cooldown and redacts API key from warning logs")
    void testHttp429CooldownAndSecretRedaction() throws Exception {
        AtomicInteger serverHits = new AtomicInteger(0);
        String secretKey = "sk-super+secret=429key";

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            serverHits.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("Retry-After", "8");
            byte[] err = ("{\"error\":{\"type\":\"rate_limit_error\",\"message\":\"Invalid quota for " + secretKey + "\"}}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(429, err.length);
            exchange.getResponseBody().write(err);
            exchange.close();
        });
        server.start();
        int port = server.getAddress().getPort();

        List<String> warnings = new ArrayList<>();
        AtomicLong fakeClock = new AtomicLong(1_000_000L);
        AiBehaviorConfig config = writeConfig("""
                enabled: true
                api:
                  provider: "OPENAI"
                  api-key: "%s"
                  max-requests-per-minute: 20
                """.formatted(secretKey));
        AiApiClient client = new AiApiClient(
                config,
                capturingLogger("429-redact", warnings),
                "http://127.0.0.1:" + port + "/v1/chat/completions",
                "http://127.0.0.1:" + port + "/v1/chat/completions",
                "http://127.0.0.1:" + port + "/models/",
                Duration.ofSeconds(5),
                10L,
                fakeClock::get
        );
        try {
            // 1. Triggers HTTP 429 -> sets 8s cooldown and redacts secret in warning
            assertNull(client.requestBatchDecisions(sampleRequest()).get(5, TimeUnit.SECONDS));
            assertEquals(1, serverHits.get());
            assertTrue(client.isRateLimited());
            assertEquals(1_008_000L, client.getRateLimitedUntilMs());
            assertTrue(warnings.stream().anyMatch(w -> w.contains("HTTP 429")
                            && w.contains("[REDACTED]")
                            && !w.contains(secretKey)),
                    "Expected redacted HTTP 429 warning, got: " + warnings);

            // 2. Subsequent call during cooldown is blocked locally (does not hit server)
            fakeClock.addAndGet(3_000L);
            assertTrue(client.isRateLimited());
            assertNull(client.requestBatchDecisions(sampleRequest()).get(5, TimeUnit.SECONDS));
            assertEquals(1, serverHits.get(), "Cooldown must block outbound HTTP calls");

            // 3. After Retry-After expires, outbound calls resume
            fakeClock.addAndGet(6_000L);
            assertFalse(client.isRateLimited());
            assertNull(client.requestBatchDecisions(sampleRequest()).get(5, TimeUnit.SECONDS));
            assertEquals(2, serverHits.get());
        } finally {
            client.shutdown();
            server.stop(0);
        }
    }

    @Test
    @DisplayName("Sliding-window RPM rate limiter blocks excess calls until 60s window advances")
    void testSlidingWindowRateLimiter() throws Exception {
        AtomicInteger serverHits = new AtomicInteger(0);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models/", exchange -> {
            serverHits.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            byte[] ok = """
                    {"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"{\\"decisions\\":[{\\"botId\\":\\"bot-1\\",\\"state\\":\\"WANDER\\",\\"durationTicks\\":40}]}"}]}}]}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, ok.length);
            exchange.getResponseBody().write(ok);
            exchange.close();
        });
        server.start();
        int port = server.getAddress().getPort();

        AtomicLong fakeClock = new AtomicLong(500_000L);
        AiBehaviorConfig config = writeConfig("""
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: "AIzaRateLimitKey"
                  max-requests-per-minute: 2
                """);
        AiApiClient client = new AiApiClient(
                config,
                silentLogger("rpm-limit"),
                "http://127.0.0.1:" + port + "/openai",
                "http://127.0.0.1:" + port + "/groq",
                "http://127.0.0.1:" + port + "/models/",
                Duration.ofSeconds(5),
                10L,
                fakeClock::get
        );
        try {
            assertNotNull(client.requestBatchDecisions(sampleRequest()).get(5, TimeUnit.SECONDS));
            fakeClock.addAndGet(1_000L);
            assertNotNull(client.requestBatchDecisions(sampleRequest()).get(5, TimeUnit.SECONDS));
            assertEquals(2, serverHits.get());
            assertTrue(client.isRateLimited());

            // 3rd call within same 60s window is rejected locally
            assertNull(client.requestBatchDecisions(sampleRequest()).get(5, TimeUnit.SECONDS));
            assertEquals(2, serverHits.get());

            // Advance past 60s window -> 1st slot expires and request succeeds
            fakeClock.addAndGet(60_000L);
            assertFalse(client.isRateLimited());
            assertNotNull(client.requestBatchDecisions(sampleRequest()).get(5, TimeUnit.SECONDS));
            assertEquals(3, serverHits.get());
        } finally {
            client.shutdown();
            server.stop(0);
        }
    }

    @AfterEach
    void tearDown() {
        DebugLogger.setDebugEnabled(false);
    }

    @Test
    @DisplayName("Shared AiTrafficController routes BEHAVIOR_BATCH & PROFILE_LEARN priorities and shares HTTP 429 backoff")
    void testSharedTrafficControllerIntegrationAndBackoff() throws Exception {
        AtomicInteger serverHits = new AtomicInteger(0);
        AtomicInteger statusCode = new AtomicInteger(200);
        String secretKey = "sk-shared-traffic-secret";

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            int hit = serverHits.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            if (statusCode.get() == 429) {
                exchange.getResponseHeaders().add("Retry-After", "6");
                byte[] err = ("{\"error\":{\"type\":\"rate_limit\",\"message\":\"429 for " + secretKey + "\"}}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(429, err.length);
                exchange.getResponseBody().write(err);
            } else {
                String content = (hit == 1)
                        ? "{\"decisions\":[{\"botId\":\"bot-1\",\"state\":\"WANDER\",\"durationTicks\":60}]}"
                        : "{\"detected_gamemode_style\":\"SURVIVAL\",\"sprint_jump_probability\":0.4,\"retreat_health_threshold\":0.25,\"eat_food_threshold\":14,\"avg_combat_strafe_intensity\":0.4,\"idle_look_frequency\":0.3,\"common_commands\":[\"/spawn\"],\"chat_tone_summary\":\"chill\",\"sample_count\":100}";
                JsonObject wrapper = new JsonObject();
                JsonObject choice = new JsonObject();
                JsonObject msg = new JsonObject();
                msg.addProperty("role", "assistant");
                msg.addProperty("content", content);
                choice.add("message", msg);
                wrapper.add("choices", JsonParser.parseString("[]").getAsJsonArray());
                wrapper.getAsJsonArray("choices").add(choice);
                byte[] ok = wrapper.toString().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, ok.length);
                exchange.getResponseBody().write(ok);
            }
            exchange.close();
        });
        server.start();
        int port = server.getAddress().getPort();
        String endpoint = "http://127.0.0.1:" + port + "/v1/chat/completions";

        AiConfig chatAiConfig = mock(AiConfig.class);
        when(chatAiConfig.getPlayerBurstCapacity()).thenReturn(3);
        when(chatAiConfig.getPlayerRefillPerMinute()).thenReturn(4);
        when(chatAiConfig.getGlobalMaxRequestsPerMinute()).thenReturn(20);
        when(chatAiConfig.getMaxConcurrentRequests()).thenReturn(2);
        when(chatAiConfig.getMaxQueuedRequests()).thenReturn(12);
        when(chatAiConfig.getHelpCacheTtlSeconds()).thenReturn(300);

        List<String> allLogs = new ArrayList<>();
        Logger log = capturingAllLogger("traffic-shared", allLogs);
        AiTrafficController trafficController = spy(new AiTrafficController(chatAiConfig, log));
        DebugLogger.setDebugEnabled(true);

        AiBehaviorConfig config = writeConfig("""
                enabled: true
                api:
                  provider: "OPENAI"
                  api-key: "%s"
                  model: "gpt-4o-mini"
                """.formatted(secretKey));

        AiApiClient client = new AiApiClient(
                config,
                log,
                endpoint,
                endpoint,
                "http://127.0.0.1:" + port + "/models/",
                Duration.ofSeconds(5),
                10L,
                System::currentTimeMillis,
                trafficController
        );

        try {
            // 1. Batch decision routes through BEHAVIOR_BATCH
            BatchDecisionResponse batchResp = client.requestBatchDecisions(sampleRequest())
                    .get(5, TimeUnit.SECONDS);
            assertNotNull(batchResp);
            assertEquals(StrategicState.WANDER, batchResp.decisions().get(0).state());
            verify(trafficController).submit(isNull(), eq(AiTrafficController.Priority.BEHAVIOR_BATCH), any());
            verify(trafficController, atLeastOnce()).recordUpstreamSuccess();

            // 2. Profile synthesis routes through PROFILE_LEARN and triggers HTTP 429 backoff sharing
            statusCode.set(429);
            BehaviorSummarySnapshot snapshot = new BehaviorSummarySnapshot(
                    50, 50, 0.3, 0.4, 0.2, 14.0, 2, 0.25, 1,
                    Map.of("WANDER", 50), Map.of("/spawn", 5), List.of("hi")
            );
            assertNull(client.requestProfileSynthesis(ServerBehaviorProfile.coldStartDefault(), snapshot)
                    .get(5, TimeUnit.SECONDS));
            verify(trafficController).submit(isNull(), eq(AiTrafficController.Priority.PROFILE_LEARN), any());
            verify(trafficController).recordUpstreamRateLimit(6);
            assertTrue(trafficController.isInGlobalBackoff());
            assertTrue(client.isRateLimited());

            // 3. Subsequent batch decision during shared backoff is rejected before hitting HTTP server
            int hitsBeforeBackoffCheck = serverHits.get();
            assertNull(client.requestBatchDecisions(sampleRequest()).get(5, TimeUnit.SECONDS));
            assertEquals(hitsBeforeBackoffCheck, serverHits.get());

            assertTrue(allLogs.stream().anyMatch(m -> m.contains("[AI-TRAFFIC]")));
            assertTrue(allLogs.stream().anyMatch(m -> m.contains("[AI-BEHAVIOR]")));
            assertTrue(allLogs.stream().anyMatch(m -> m.contains("[AI-LEARN]")));
            assertTrue(allLogs.stream().noneMatch(m -> m.contains(secretKey)),
                    "API key must never leak into logs: " + allLogs);
        } finally {
            client.shutdown();
            trafficController.shutdown();
            server.stop(0);
        }
    }

    @Test
    @DisplayName("redactSecret handles raw and URL-encoded secrets safely")
    void testRedactSecret() {
        assertEquals("msg [REDACTED] end", AiApiClient.redactSecret("msg my+key=1 end", "my+key=1"));
        assertEquals("url=[REDACTED]", AiApiClient.redactSecret("url=my%2Bkey%3D1", "my+key=1"));
        assertEquals("", AiApiClient.redactSecret(null, "secret"));
    }

    private AiBehaviorConfig writeConfig(String yaml) throws Exception {
        Files.writeString(tempDir.resolve("ai-behavior.yml"), yaml);
        return new AiBehaviorConfig(tempDir.toFile(), silentLogger("cfg"), null);
    }

    private static BatchDecisionRequest sampleRequest() {
        ContextVector ctx = new ContextVector(0.9, 0.85, 0.5, 0.5, 0.0, 0.33);
        BatchDecisionRequest.BotSnapshot bot = new BatchDecisionRequest.BotSnapshot(
                "bot-1", StrategicState.IDLE, ReflexState.NONE, "PERIODIC_REFRESH",
                ctx, "world", 10.0, 64.0, 20.0, "PLAINS", "Cow", ""
        );
        return new BatchDecisionRequest(ServerBehaviorProfile.coldStartDefault(), 100L, "DAY", List.of(bot));
    }

    private static Logger silentLogger(String name) {
        Logger logger = Logger.getLogger("AiApiClientTest-" + name + "-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        return logger;
    }

    private static Logger capturingLogger(String name, List<String> warnings) {
        Logger logger = silentLogger(name);
        logger.setLevel(Level.ALL);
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

    private static Logger capturingAllLogger(String name, List<String> logs) {
        Logger logger = silentLogger(name);
        logger.setLevel(Level.ALL);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                logs.add(record.getMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });
        return logger;
    }
}
