package org.phantam.fozminespoofcore.ai.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Flow;
import java.util.concurrent.SubmissionPublisher;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class AiProviderAdapterTest {

    @Test
    @DisplayName("GeminiProviderAdapter builds header-authed generateContent requests with 2.5 thinking headroom and extracts non-thought text")
    void testGeminiAdapterRequestAndResponseParsing() throws Exception {
        GeminiProviderAdapter adapter = new GeminiProviderAdapter("https://generativelanguage.googleapis.com/v1beta/models/");
        assertTrue(adapter.isReady("AIzaSecret123", "", "gemini-2.5-pro"));
        assertFalse(adapter.isReady("", "", "gemini-2.5-pro"));

        AiProviderAdapter.PreparedRequest prepared = adapter.buildRequest(
                "AIzaSecret123",
                "",
                "models/gemini-2.5-pro",
                "sys prompt",
                "user prompt",
                300,
                0.4,
                Duration.ofSeconds(10)
        );

        assertEquals("generativelanguage.googleapis.com", prepared.targetHost());
        assertEquals("gemini-2.5-pro", prepared.modelName());
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-pro:generateContent",
                prepared.request().uri().toString());
        assertEquals("AIzaSecret123", prepared.request().headers().firstValue("x-goog-api-key").orElse(null));

        String bodyStr = readBody(prepared.request());
        JsonObject body = JsonParser.parseString(bodyStr).getAsJsonObject();
        JsonObject genConfig = body.getAsJsonObject("generationConfig");
        assertEquals("application/json", genConfig.get("responseMimeType").getAsString());
        assertEquals(300 + 256, genConfig.get("maxOutputTokens").getAsInt());
        assertEquals(128, genConfig.getAsJsonObject("thinkingConfig").get("thinkingBudget").getAsInt());

        String respJson = """
                {
                  "candidates": [{
                    "finishReason": "STOP",
                    "content": {
                      "parts": [
                        {"thought": true, "text": "internal thinking"},
                        {"text": "{\\"decisions\\":[]}"}
                      ]
                    }
                  }]
                }
                """;
        assertEquals("{\"decisions\":[]}", adapter.extractResponseText(respJson, Logger.getAnonymousLogger()));
        assertEquals("STOP", adapter.extractFinishReason(respJson));
        assertEquals("MAX_TOKENS", adapter.extractFinishReason("{\"candidates\":[{\"finishReason\":\"MAX_TOKENS\"}]}"));
        assertEquals("PROMPT_BLOCKED:SAFETY", adapter.extractFinishReason("{\"promptFeedback\":{\"blockReason\":\"SAFETY\"}}"));

        JsonObject schema = AiBehaviorPromptBuilder.buildBatchDecisionResponseSchema();
        AiProviderAdapter.PreparedRequest schemaReq = adapter.buildRequest(
                "AIzaSecret123", "", "gemini-2.5-flash", "sys", "usr", 512, 0.2, Duration.ofSeconds(10), schema
        );
        JsonObject schemaBody = JsonParser.parseString(readBody(schemaReq.request())).getAsJsonObject();
        JsonObject schemaGenConfig = schemaBody.getAsJsonObject("generationConfig");
        assertTrue(schemaGenConfig.has("responseSchema"));
        JsonObject responseSchema = schemaGenConfig.getAsJsonObject("responseSchema");
        assertEquals("OBJECT", responseSchema.get("type").getAsString());
        JsonObject decisionItemProps = responseSchema.getAsJsonObject("properties")
                .getAsJsonObject("decisions")
                .getAsJsonObject("items")
                .getAsJsonObject("properties");
        assertTrue(decisionItemProps.has("sequence"));
        assertTrue(decisionItemProps.has("goalType"));
        assertTrue(decisionItemProps.has("blueprintId"));
        assertTrue(decisionItemProps.getAsJsonObject("state").getAsJsonArray("enum").toString().contains("BUILD"));
    }

    @Test
    @DisplayName("OpenAiCompatibleProviderAdapter supports OpenAI reasoning models, Groq, and Custom endpoints with secret redaction")
    void testOpenAiCompatibleAdaptersAndRedaction() throws Exception {
        OpenAiCompatibleProviderAdapter openAi = OpenAiCompatibleProviderAdapter.openAi(null);
        AiProviderAdapter.PreparedRequest reasoningReq = openAi.buildRequest(
                "sk-secret-openai", "", "o3-mini", "sys", "usr", 128, 0.5, Duration.ofSeconds(8)
        );
        JsonObject reasoningBody = JsonParser.parseString(readBody(reasoningReq.request())).getAsJsonObject();
        assertEquals(512, reasoningBody.get("max_completion_tokens").getAsInt());
        assertFalse(reasoningBody.has("temperature"));
        assertEquals("json_object", reasoningBody.getAsJsonObject("response_format").get("type").getAsString());

        OpenAiCompatibleProviderAdapter custom = OpenAiCompatibleProviderAdapter.custom();
        assertFalse(custom.isReady("", "", "llama3"));
        assertTrue(custom.isReady("", "http://localhost:11434/v1", "llama3"));
        AiProviderAdapter.PreparedRequest customReq = custom.buildRequest(
                null, "http://localhost:11434/v1/", "llama3", "sys", "usr", 256, 0.3, Duration.ofSeconds(8)
        );
        assertEquals("http://localhost:11434/v1/chat/completions", customReq.request().uri().toString());
        assertEquals("localhost:11434", customReq.targetHost());
        assertTrue(customReq.request().headers().firstValue("Authorization").isEmpty());

        String openAiResp = """
                {"choices":[{"message":{"role":"assistant","content":"{\\"ok\\":true}"}}]}
                """;
        assertEquals("{\"ok\":true}", custom.extractResponseText(openAiResp, Logger.getAnonymousLogger()));

        String leaky = "POST https://host/v1?key=AIzaLeakyKey123 Authorization: Bearer sk-proj-999 gsk_abc123";
        String redacted = AiProviderAdapter.redactSecret(leaky, "custom+secret");
        assertFalse(redacted.contains("AIzaLeakyKey123"));
        assertFalse(redacted.contains("sk-proj-999"));
        assertFalse(redacted.contains("gsk_abc123"));
        assertTrue(redacted.contains("[REDACTED]"));
    }

    private static String readBody(java.net.http.HttpRequest request) throws Exception {
        var publisher = request.bodyPublisher().orElseThrow();
        StringBuilder sb = new StringBuilder();
        var done = new java.util.concurrent.CompletableFuture<Void>();
        publisher.subscribe(new Flow.Subscriber<>() {
            @Override
            public void onSubscribe(Flow.Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(ByteBuffer item) {
                sb.append(StandardCharsets.UTF_8.decode(item));
            }

            @Override
            public void onError(Throwable throwable) {
                done.completeExceptionally(throwable);
            }

            @Override
            public void onComplete() {
                done.complete(null);
            }
        });
        done.get();
        return sb.toString();
    }
}
