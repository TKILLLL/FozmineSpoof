package org.phantam.fozminespoofcore.ai.debug;

import org.phantam.fozminespoofapi.utils.DebugLogger;

import java.util.IllegalFormatException;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Structured AI trace logger backed by {@link DebugLogger} (controlled via {@code debug: true} in {@code config.yml}).
 * Short-circuits before string formatting when debug mode is disabled and unconditionally redacts secrets.
 */
public final class AiDebugTracer {

    public enum Category {
        CONFIG,
        TRAFFIC,
        LANG,
        CHAT_PLAYER,
        CHAT_GENERAL,
        CHAT_BOT2BOT,
        CHAT_HELP,
        CHAT_PM,
        BEHAVIOR,
        LEARN,
        COLLECT,
        WORLD,
        EQUIP,
        REFLEX,
        ACTION,
        PLAN
    }

    private static final Pattern BEARER_PATTERN = Pattern.compile("(?i)\\bBearer\\s+(?!\\[REDACTED\\])[^\\s,;\"'\\]\\)]+");
    private static final Pattern QUERY_KEY_PATTERN = Pattern.compile("(?i)([?&]key=|\\bkey=)(?!\\[REDACTED\\])[^&\\s,;\"'\\]\\)]+");
    private static final Pattern GENERIC_CREDENTIAL_PATTERN = Pattern.compile("(?i)\\b((?:api[-_]?key|apiKey|token|secret)\\s*[:=]\\s*)(?!\\[REDACTED\\])[^\\s,;\"'\\]\\)]+");
    private static final Pattern GOOGLE_API_KEY_PATTERN = Pattern.compile("AIza[A-Za-z0-9_\\-]+");
    private static final Pattern GOOGLE_AQ_KEY_PATTERN = Pattern.compile("AQ\\.[A-Za-z0-9_\\-.]+");
    private static final Pattern OPENAI_KEY_PATTERN = Pattern.compile("(?<![A-Za-z0-9])sk-[A-Za-z0-9_\\-]+");
    private static final Pattern GROQ_KEY_PATTERN = Pattern.compile("(?<![A-Za-z0-9])gsk_[A-Za-z0-9_\\-]+");

    private AiDebugTracer() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns {@code true} when global plugin debug tracing is active.
     */
    public static boolean isEnabled() {
        return DebugLogger.isDebugEnabled();
    }

    /**
     * Emits a redacted debug trace line prefixed with {@code [AI-<CATEGORY>]} when debug mode is enabled.
     */
    public static void trace(Category category, Logger logger, String format, Object... args) {
        if (!isEnabled() || category == null || logger == null) {
            return;
        }
        String formatted = safeFormat(format, args);
        String redacted = redactSecrets(formatted);
        DebugLogger.log(logger, "[AI-" + category.name() + "] " + redacted);
    }

    /**
     * Redacts API keys ({@code AIza...}, {@code AQ....}, {@code sk-...}, {@code gsk_...}), Bearer tokens,
     * generic credential pairs ({@code apiKey=...}, {@code token=...}, {@code secret=...}),
     * and {@code key=...} query/parameter values from arbitrary text.
     */
    public static String redactSecrets(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        String result = BEARER_PATTERN.matcher(input).replaceAll("Bearer [REDACTED]");
        result = GENERIC_CREDENTIAL_PATTERN.matcher(result).replaceAll("$1[REDACTED]");
        Matcher keyParamMatcher = QUERY_KEY_PATTERN.matcher(result);
        result = keyParamMatcher.replaceAll("$1[REDACTED]");
        result = GOOGLE_API_KEY_PATTERN.matcher(result).replaceAll("[REDACTED]");
        result = GOOGLE_AQ_KEY_PATTERN.matcher(result).replaceAll("[REDACTED]");
        result = OPENAI_KEY_PATTERN.matcher(result).replaceAll("[REDACTED]");
        result = GROQ_KEY_PATTERN.matcher(result).replaceAll("[REDACTED]");
        return result;
    }

    /**
     * Truncates text safely to {@code maxLength} characters, appending {@code "..."} when shortened.
     */
    public static String truncate(String text, int maxLength) {
        if (text == null || maxLength <= 0) {
            return "";
        }
        if (text.length() <= maxLength) {
            return text;
        }
        if (maxLength <= 3) {
            return text.substring(0, maxLength);
        }
        return text.substring(0, maxLength - 3) + "...";
    }

    private static String safeFormat(String format, Object... args) {
        if (format == null) {
            return "null";
        }
        if (args == null || args.length == 0) {
            return format;
        }
        try {
            return String.format(format, args);
        } catch (IllegalFormatException e) {
            return format;
        }
    }
}
