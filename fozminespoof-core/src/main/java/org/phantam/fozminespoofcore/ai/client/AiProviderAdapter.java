package org.phantam.fozminespoofcore.ai.client;

import com.google.gson.JsonObject;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.logging.Logger;

/**
 * Strategy interface isolating LLM provider HTTP request construction and structured text extraction
 * (e.g., Gemini vs. OpenAI-compatible Chat Completions endpoints).
 */
public interface AiProviderAdapter {

    record PreparedRequest(
            HttpRequest request,
            String providerLabel,
            String modelTag,
            String targetHost,
            String modelName
    ) {}

    String providerId();

    boolean isReady(String apiKey, String endpoint, String model);

    PreparedRequest buildRequest(String apiKey,
                                 String endpoint,
                                 String model,
                                 String systemPrompt,
                                 String userPrompt,
                                 int maxTokens,
                                 double temperature,
                                 Duration timeout);

    default PreparedRequest buildRequest(String apiKey,
                                         String endpoint,
                                         String model,
                                         String systemPrompt,
                                         String userPrompt,
                                         int maxTokens,
                                         double temperature,
                                         Duration timeout,
                                         JsonObject responseSchema) {
        return buildRequest(apiKey, endpoint, model, systemPrompt, userPrompt, maxTokens, temperature, timeout);
    }

    String extractResponseText(String responseBody, Logger logger);

    default String extractFinishReason(String responseBody) {
        return null;
    }

    static boolean isValidHttpUri(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(rawUrl.trim());
            String scheme = uri.getScheme();
            return scheme != null
                    && ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    && uri.getHost() != null
                    && !uri.getHost().isBlank();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Extracts a redacted {@code host[:port]} label from a URL for safe debug tracing without query strings.
     */
    static String extractTargetHost(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return "<unknown>";
        }
        try {
            URI uri = URI.create(rawUrl.trim());
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                return AiDebugTracer.redactSecrets(rawUrl);
            }
            int port = uri.getPort();
            return port > 0 ? host + ":" + port : host;
        } catch (Exception e) {
            return "<invalid-uri>";
        }
    }

    static String redactSecret(String text, String secret) {
        if (text == null) {
            return "";
        }
        String result = text;
        if (secret != null && !secret.isEmpty()) {
            result = result.replace(secret, "[REDACTED]");
            String encoded = URLEncoder.encode(secret, StandardCharsets.UTF_8);
            if (!encoded.equals(secret)) {
                result = result.replace(encoded, "[REDACTED]");
            }
        }
        return AiDebugTracer.redactSecrets(result);
    }
}
