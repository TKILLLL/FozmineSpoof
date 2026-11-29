package org.phantam.fozminespoofcore.chat;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.phantam.fozminespoofapi.utils.DebugLogger;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Multilingual translation service for bot chat messages.
 * <p>
 * Supports multiple translation providers:
 * <ul>
 *   <li><b>google</b> – Unofficial Google Translate API (free, no key required)</li>
 *   <li><b>gcloud</b> – Official Google Cloud Translation API v2 (requires API key, paid)</li>
 *   <li><b>deepl</b> – DeepL API (requires API key, paid or free tier ending in {@code :fx})</li>
 *   <li><b>none</b> – Disables translation (returns original text)</li>
 * </ul>
 * If the chosen provider requires a key and none is provided, or the API call fails,
 * the original text is returned.
 * </p>
 */
public final class TranslatorService {

    private static final Logger LOGGER = Logger.getLogger(TranslatorService.class.getName());

    // Unofficial Google Translate endpoint (free)
    private static final String GOOGLE_TRANSLATE_URL =
            "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=%s&dt=t&q=%s";

    // Google Cloud Translation API v2 (paid, format=text avoids HTML entity encoding like &#39;)
    private static final String GCLOUD_TRANSLATE_URL =
            "https://translation.googleapis.com/language/translate/v2?key=%s&target=%s&format=text&q=%s";

    // DeepL API endpoints (free keys end with ":fx")
    static final String DEEPL_PRO_URL = "https://api.deepl.com/v2/translate";
    static final String DEEPL_FREE_URL = "https://api-free.deepl.com/v2/translate";

    private static final int CONNECTION_TIMEOUT_MS = 4000;
    private static final int READ_TIMEOUT_MS = 4000;

    /**
     * Translates the given text into the target language using the specified provider.
     *
     * @param text       the text to translate (may be null or empty)
     * @param targetLang the target language code (e.g., "en", "vi", "es")
     * @param provider   the translation provider ("google", "gcloud", "deepl", or "none")
     * @param apiKey     the API key (required for "gcloud" and "deepl")
     * @return the translated text, or the original if translation is disabled or fails
     */
    public String translate(String text, String targetLang, String provider, String apiKey) {
        if (text == null || text.trim().isEmpty()) {
            return "";
        }

        if (targetLang == null || targetLang.trim().isEmpty()
                || "none".equalsIgnoreCase(targetLang.trim())
                || "auto".equalsIgnoreCase(targetLang.trim())) {
            DebugLogger.logFine(LOGGER, "TranslatorService: translation disabled/auto (%s)", targetLang);
            return text;
        }

        if (provider == null || "none".equalsIgnoreCase(provider.trim())) {
            DebugLogger.logFine(LOGGER, "TranslatorService: provider is 'none', returning original text");
            return text;
        }

        String normalizedProvider = provider.trim().toLowerCase(Locale.ROOT);
        String normalizedLang = targetLang.trim();
        DebugLogger.logFine(LOGGER, "TranslatorService: translating using provider '%s' to %s", normalizedProvider, normalizedLang);

        String result = switch (normalizedProvider) {
            case "google" -> translateWithGoogle(text, normalizedLang);
            case "gcloud" -> translateWithGCloud(text, normalizedLang, apiKey);
            case "deepl" -> translateWithDeepL(text, normalizedLang, apiKey);
            default -> {
                LOGGER.warning("[TranslatorService] Unknown provider: " + provider + ". Falling back to original text.");
                yield null;
            }
        };

        if (result != null && !result.isEmpty()) {
            return result;
        }

        DebugLogger.log(LOGGER, "TranslatorService: translation failed, using original text");
        return text;
    }

    // --------------------- Provider Implementations ---------------------

    private String translateWithGoogle(String text, String targetLang) {
        HttpURLConnection conn = null;
        try {
            String encodedLang = urlEncode(targetLang);
            String encodedText = urlEncode(text);
            String urlStr = String.format(GOOGLE_TRANSLATE_URL, encodedLang, encodedText);

            conn = openGetConnection("google", urlStr);
            if (conn == null) return null;

            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String response = readResponse(reader);
                return parseGoogleResponse(response);
            }
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "[TranslatorService] Google Translate failed: " + e.getMessage());
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        return null;
    }

    private String translateWithGCloud(String text, String targetLang, String apiKey) {
        if (apiKey == null || apiKey.trim().isEmpty()) {
            LOGGER.warning("[TranslatorService] Google Cloud API key missing. Please set translation-api-key in config.");
            return null;
        }
        String trimmedKey = apiKey.trim();
        HttpURLConnection conn = null;
        try {
            String urlStr = String.format(
                    GCLOUD_TRANSLATE_URL,
                    urlEncode(trimmedKey),
                    urlEncode(targetLang),
                    urlEncode(text)
            );

            conn = openGetConnection("gcloud", urlStr);
            if (conn == null) return null;

            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String response = readResponse(reader);
                return parseGCloudResponse(response);
            }
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "[TranslatorService] Google Cloud Translation failed: "
                    + redactSecret(e.getMessage(), trimmedKey));
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        return null;
    }

    private String translateWithDeepL(String text, String targetLang, String apiKey) {
        if (apiKey == null || apiKey.trim().isEmpty()) {
            LOGGER.warning("[TranslatorService] DeepL API key missing. Please set translation-api-key in config.");
            return null;
        }
        String trimmedKey = apiKey.trim();
        HttpURLConnection conn = null;
        try {
            String endpoint = resolveDeepLEndpoint(trimmedKey);
            String formBody = "text=" + urlEncode(text)
                    + "&target_lang=" + urlEncode(targetLang.toUpperCase(Locale.ROOT));

            conn = openDeepLPostConnection(endpoint, trimmedKey, formBody);
            if (conn == null) return null;

            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String response = readResponse(reader);
                return parseDeepLResponse(response);
            }
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "[TranslatorService] DeepL translation failed: "
                    + redactSecret(e.getMessage(), trimmedKey));
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        return null;
    }

    // --------------------- JSON Parsers & Endpoint Helpers ---------------------

    static String resolveDeepLEndpoint(String apiKey) {
        if (apiKey != null && apiKey.trim().endsWith(":fx")) {
            return DEEPL_FREE_URL;
        }
        return DEEPL_PRO_URL;
    }

    static String parseGoogleResponse(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            JsonElement rootEl = JsonParser.parseString(json);
            if (!rootEl.isJsonArray()) return null;
            JsonArray root = rootEl.getAsJsonArray();
            if (root.isEmpty() || !root.get(0).isJsonArray()) return null;

            JsonArray segments = root.get(0).getAsJsonArray();
            StringBuilder translated = new StringBuilder();
            for (JsonElement segEl : segments) {
                if (segEl == null || !segEl.isJsonArray()) continue;
                JsonArray seg = segEl.getAsJsonArray();
                if (seg.isEmpty()) continue;
                JsonElement part = seg.get(0);
                if (part != null && !part.isJsonNull() && part.isJsonPrimitive()) {
                    translated.append(part.getAsString());
                }
            }
            return translated.isEmpty() ? null : translated.toString();
        } catch (Exception e) {
            return null;
        }
    }

    static String parseGCloudResponse(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            JsonElement rootEl = JsonParser.parseString(json);
            if (!rootEl.isJsonObject()) return null;
            JsonObject root = rootEl.getAsJsonObject();

            JsonElement dataEl = root.get("data");
            if (dataEl == null || !dataEl.isJsonObject()) return null;

            JsonElement translationsEl = dataEl.getAsJsonObject().get("translations");
            if (translationsEl == null || !translationsEl.isJsonArray()) return null;
            JsonArray translations = translationsEl.getAsJsonArray();
            if (translations.isEmpty() || !translations.get(0).isJsonObject()) return null;

            JsonElement textEl = translations.get(0).getAsJsonObject().get("translatedText");
            if (textEl == null || textEl.isJsonNull() || !textEl.isJsonPrimitive()) return null;
            return textEl.getAsString();
        } catch (Exception e) {
            return null;
        }
    }

    static String parseDeepLResponse(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            JsonElement rootEl = JsonParser.parseString(json);
            if (!rootEl.isJsonObject()) return null;
            JsonObject root = rootEl.getAsJsonObject();

            JsonElement translationsEl = root.get("translations");
            if (translationsEl == null || !translationsEl.isJsonArray()) return null;
            JsonArray translations = translationsEl.getAsJsonArray();
            if (translations.isEmpty() || !translations.get(0).isJsonObject()) return null;

            JsonElement textEl = translations.get(0).getAsJsonObject().get("text");
            if (textEl == null || textEl.isJsonNull() || !textEl.isJsonPrimitive()) return null;
            return textEl.getAsString();
        } catch (Exception e) {
            return null;
        }
    }

    // --------------------- HTTP Helpers ---------------------

    private HttpURLConnection openGetConnection(String providerName, String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) URI.create(urlStr).toURL().openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
            conn.setConnectTimeout(CONNECTION_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);

            int status = conn.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                LOGGER.warning("[TranslatorService] HTTP error " + status + " from provider '" + providerName + "'");
                conn.disconnect();
                return null;
            }
            return conn;
        } catch (Exception e) {
            if (conn != null) {
                conn.disconnect();
            }
            LOGGER.log(Level.WARNING, "[TranslatorService] Failed to connect to provider '" + providerName + "': " + e.getMessage());
            return null;
        }
    }

    private HttpURLConnection openDeepLPostConnection(String endpoint, String apiKey, String formBody) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) URI.create(endpoint).toURL().openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Authorization", "DeepL-Auth-Key " + apiKey);
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            conn.setRequestProperty("User-Agent", "FozmineSpoof/2.0");
            conn.setConnectTimeout(CONNECTION_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);

            byte[] payload = formBody.getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(payload);
            }

            int status = conn.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                LOGGER.warning("[TranslatorService] HTTP error " + status + " from provider 'deepl'");
                conn.disconnect();
                return null;
            }
            return conn;
        } catch (Exception e) {
            if (conn != null) {
                conn.disconnect();
            }
            LOGGER.log(Level.WARNING, "[TranslatorService] Failed to connect to provider 'deepl': "
                    + redactSecret(e.getMessage(), apiKey));
            return null;
        }
    }

    private String readResponse(BufferedReader reader) throws IOException {
        StringBuilder response = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            response.append(line);
        }
        return response.toString();
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String redactSecret(String message, String secret) {
        if (message == null) return "";
        if (secret == null || secret.isEmpty()) return message;
        return message.replace(secret, "[REDACTED]");
    }
}
