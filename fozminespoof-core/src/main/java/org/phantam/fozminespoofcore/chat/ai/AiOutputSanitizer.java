package org.phantam.fozminespoofcore.chat.ai;

import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.utils.ColorUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cleans and validates LLM chat responses for safe, natural ("0% AI slop") Minecraft dispatch.
 */
public class AiOutputSanitizer {

    public static final int MAX_CHAT_LENGTH = 256;

    private static final Pattern LEGACY_SECTION_CODE_PATTERN = Pattern.compile("(?i)\\u00A7[0-9a-fk-orx]");
    private static final Pattern CONTROL_CHARS_PATTERN = Pattern.compile("[\\p{Cntrl}]+");
    private static final Pattern MULTI_SPACE_PATTERN = Pattern.compile("\\s+");
    private static final Pattern HORIZONTAL_SPACE_PATTERN = Pattern.compile("[ \\t]+");
    private static final Pattern TEMPLATE_PLACEHOLDER_PATTERN = Pattern.compile(
            "\\{bot}|\\{name}|%fakeplayer_name%|\\{message}|%fakeplayer_message%|\\{prefix}"
    );
    private static final Pattern LEAKED_PLACEHOLDER_PATTERN = Pattern.compile(
            "(?i)\\{(?:bot|name|message|prefix|listener|sender|personality|speaking_style|description|language_hint|default_language|server_context)}|%fakeplayer_(?:name|message)%"
    );
    private static final Pattern MARKDOWN_FENCE_STRIP_PATTERN = Pattern.compile("```[a-zA-Z0-9_-]*\\s*([\\s\\S]*?)```");
    private static final Pattern MARKDOWN_BOLD_ASTERISK_PATTERN = Pattern.compile("\\*\\*([^*]+?)\\*\\*");
    private static final Pattern MARKDOWN_BOLD_UNDERSCORE_PATTERN = Pattern.compile("(?<!\\w)__([^_]+?)__(?!\\w)");
    private static final Pattern MARKDOWN_ITALIC_ASTERISK_PATTERN = Pattern.compile("(?<!\\*)\\*([^*\\s][^*]*?)\\*(?!\\*)");
    private static final Pattern MARKDOWN_INLINE_CODE_PATTERN = Pattern.compile("`([^`]+?)`");
    private static final Pattern LEADING_LIST_MARKER_PATTERN = Pattern.compile("^\\s*(?:[-*•]+|\\d+[.)])\\s+");
    private static final Pattern EM_DASH_PATTERN = Pattern.compile("\\s*[\\u2014\\u2013]+\\s*");

    public record SanitizationResult(String text, String dropReason) {
        public boolean isAccepted() {
            return text != null && !text.isBlank();
        }
    }

    /**
     * Sanitizes a raw LLM response according to {@link AiConfig}, optional bot name, speaking style, and mode.
     */
    public SanitizationResult sanitizeDetailed(String response, AiConfig aiConfig,
                                                 String botName, String speakingStyle, boolean isHelpMode) {
        if (response == null) {
            return new SanitizationResult(null, "null response");
        }

        boolean blockCodeBlocks = aiConfig == null || aiConfig.isBlockCodeBlocks();
        if (blockCodeBlocks && response.contains("```")) {
            return new SanitizationResult(null, "blocked markdown code fence (```)");
        }

        String working = MARKDOWN_FENCE_STRIP_PATTERN.matcher(response).replaceAll("$1");
        String result = sanitizeSingleLine(working, MAX_CHAT_LENGTH);
        if (result == null || result.isEmpty()) {
            return new SanitizationResult(null, "blank/control-only response");
        }

        String lower = result.toLowerCase(Locale.ROOT);
        List<String> sensitiveWords = (aiConfig != null) ? aiConfig.getBlockSensitiveWords() : List.of();
        if (sensitiveWords != null) {
            for (String sens : sensitiveWords) {
                if (sens == null || sens.isBlank()) continue;
                String trimmedSens = sens.trim().toLowerCase(Locale.ROOT);
                // Legacy ai-chat-bot.yml configs included bare "assistant" while ai-help's prompt
                // defines the helper as server support assistant; allow bare "assistant" in help mode.
                if (isHelpMode && "assistant".equals(trimmedSens)) {
                    continue;
                }
                String pattern = "\\b" + Pattern.quote(trimmedSens) + "\\b";
                if (Pattern.compile(pattern).matcher(lower).find()) {
                    return new SanitizationResult(null, "matched sensitive word '" + sens + "'");
                }
            }
        }

        result = stripBotNamePrefix(result, botName);
        result = stripWrappingQuotes(result);
        result = LEAKED_PLACEHOLDER_PATTERN.matcher(result).replaceAll("");
        result = sanitizeSingleLine(result, MAX_CHAT_LENGTH);
        if (result == null || result.isEmpty()) {
            return new SanitizationResult(null, "empty after stripping prefixes/placeholders");
        }

        if (isHelpMode && aiConfig != null && aiConfig.isDisableSanitizationForHelp()) {
            return new SanitizationResult(result, null);
        }

        result = LEADING_LIST_MARKER_PATTERN.matcher(result).replaceFirst("");
        result = stripInlineMarkdown(result);
        result = EM_DASH_PATTERN.matcher(result).replaceAll(", ");
        result = stripWrappingQuotes(result);

        if (aiConfig != null && "strip".equalsIgnoreCase(aiConfig.getNonAsciiHandling())) {
            result = result.replaceAll("[^\\x20-\\x7E]", "");
            result = MULTI_SPACE_PATTERN.matcher(result).replaceAll(" ").trim();
        }

        result = normalizeExcessiveCaps(result);

        if (aiConfig != null && !aiConfig.isOverrideBySpeakingStyle()) {
            if (aiConfig.isForceLowercase()) {
                result = result.toLowerCase(Locale.ROOT);
            }
            if (aiConfig.isForceNoPunctuation()) {
                result = result.replaceAll("[.!?,;:]", "");
            }
        } else if (speakingStyle != null && !speakingStyle.isBlank()) {
            String styleLower = speakingStyle.toLowerCase(Locale.ROOT);
            if (styleLower.contains("never uses any capital")
                    || styleLower.contains("without any capitals")
                    || styleLower.contains("types without any capitals")) {
                result = result.toLowerCase(Locale.ROOT);
            }
            if (styleLower.contains("never uses any punctuation")) {
                result = result.replaceAll("[.!?,;:]", "");
            }
        }

        result = sanitizeSingleLine(result, MAX_CHAT_LENGTH);
        if (result == null || result.isEmpty()) {
            return new SanitizationResult(null, "empty after formatting rules");
        }
        return new SanitizationResult(result, null);
    }

    public String sanitizeOutput(String response, AiConfig aiConfig,
                                 String botName, String speakingStyle, boolean isHelpMode) {
        return sanitizeDetailed(response, aiConfig, botName, speakingStyle, isHelpMode).text();
    }

    public String sanitizeScriptedMessage(String rawMessage, AiConfig aiConfig,
                                          String botName, String speakingStyle) {
        String sanitized = sanitizeOutput(rawMessage, aiConfig, botName, speakingStyle, false);
        if (sanitized == null || sanitized.isBlank()) {
            return null;
        }
        return sanitizeForPublicBotChat(sanitized);
    }

    private static String stripInlineMarkdown(String text) {
        String cleaned = MARKDOWN_BOLD_ASTERISK_PATTERN.matcher(text).replaceAll("$1");
        cleaned = MARKDOWN_BOLD_UNDERSCORE_PATTERN.matcher(cleaned).replaceAll("$1");
        cleaned = MARKDOWN_ITALIC_ASTERISK_PATTERN.matcher(cleaned).replaceAll("$1");
        cleaned = MARKDOWN_INLINE_CODE_PATTERN.matcher(cleaned).replaceAll("$1");
        return cleaned;
    }

    private static String stripBotNamePrefix(String text, String botName) {
        if (text == null || botName == null || botName.isBlank()) {
            return text;
        }
        String quoted = Pattern.quote(botName.trim());
        String stripped = text.replaceFirst("(?i)^(?:\\[|\\()?@?" + quoted + "(?:\\]|\\))?\\s*[:\\-]\\s+", "");
        return stripped.trim();
    }

    static String stripWrappingQuotes(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        if (trimmed.length() >= 2) {
            char first = trimmed.charAt(0);
            char last = trimmed.charAt(trimmed.length() - 1);
            if ((first == '"' && last == '"')
                    || (first == '\'' && last == '\'')
                    || (first == '\u201C' && last == '\u201D')) {
                return trimmed.substring(1, trimmed.length() - 1).trim();
            }
        }
        return trimmed;
    }

    /**
     * Converts overly loud ALL-CAPS sentences (>= 8 alphabetic characters, all uppercase)
     * into lowercase while preserving short uppercase gaming acronyms (e.g. "GG", "TNT", "OK").
     */
    static String normalizeExcessiveCaps(String text) {
        if (text == null || text.isBlank()) {
            return text;
        }
        int letterCount = 0;
        int upperCount = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isLetter(c)) {
                letterCount++;
                if (Character.isUpperCase(c)) {
                    upperCount++;
                }
            }
        }
        if (letterCount >= 8 && upperCount == letterCount) {
            return text.toLowerCase(Locale.ROOT);
        }
        return text;
    }

    public static String sanitizeSingleLine(String text, int maxLength) {
        if (text == null) return null;
        String cleaned = CONTROL_CHARS_PATTERN.matcher(text).replaceAll(" ");
        cleaned = MULTI_SPACE_PATTERN.matcher(cleaned).replaceAll(" ").trim();
        if (cleaned.isEmpty()) {
            return "";
        }
        if (cleaned.length() > maxLength) {
            cleaned = cleaned.substring(0, maxLength).trim();
        }
        return cleaned;
    }

    public static String stripSectionSigns(String text) {
        if (text == null) return null;
        String stripped = LEGACY_SECTION_CODE_PATTERN.matcher(text).replaceAll("");
        return stripped.replace("\u00A7", "");
    }

    public static String sanitizeForPublicBotChat(String text) {
        String singleLine = sanitizeSingleLine(stripSectionSigns(text), MAX_CHAT_LENGTH);
        if (singleLine == null || singleLine.isEmpty()) {
            return null;
        }
        String stripped = singleLine.replaceFirst("^/+", "").trim();
        return stripped.isEmpty() ? null : stripped;
    }

    public static String sanitizeForPrivateBotCommand(String text, int maxLength) {
        String singleLine = sanitizeSingleLine(stripSectionSigns(text), maxLength);
        return (singleLine == null || singleLine.isEmpty()) ? null : singleLine;
    }

    /**
     * Colorizes the format template FIRST, then performs single-pass placeholder replacement so
     * message payloads cannot inject Minecraft color codes or trigger double placeholder expansion.
     */
    public static String formatColoredTemplate(String rawTemplate, String botName, String message) {
        String coloredTemplate = ColorUtils.colorize(rawTemplate != null ? rawTemplate : "{bot}: {message}");
        String safeBot = (botName != null) ? botName : "";
        String safeMsg = (message != null) ? message : "";

        Matcher matcher = TEMPLATE_PLACEHOLDER_PATTERN.matcher(coloredTemplate);
        StringBuilder sb = new StringBuilder(coloredTemplate.length() + safeMsg.length());
        while (matcher.find()) {
            String token = matcher.group();
            String replacement = switch (token) {
                case "{bot}", "{name}", "%fakeplayer_name%" -> safeBot;
                case "{prefix}" -> "";
                default -> safeMsg;
            };
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    /**
     * Cleans bot tag mentions from the input query without corrupting unrelated words or coalesced newlines.
     */
    public static String cleanBotMention(String message, String botName, String tagPrefix) {
        if (message == null) return "";
        if (botName == null || botName.isBlank()) return message.trim();

        if (message.indexOf('\n') >= 0) {
            String[] lines = message.split("\\r?\\n");
            List<String> cleanedLines = new ArrayList<>(lines.length);
            for (String line : lines) {
                String stripped = stripBotMentionFromSingleLine(line, botName, tagPrefix);
                if (!stripped.isEmpty()) {
                    cleanedLines.add(stripped);
                }
            }
            return cleanedLines.isEmpty() ? message.trim() : String.join("\n", cleanedLines);
        }

        String cleaned = stripBotMentionFromSingleLine(message, botName, tagPrefix);
        return cleaned.isEmpty() ? message.trim() : cleaned;
    }

    private static String stripBotMentionFromSingleLine(String line, String botName, String tagPrefix) {
        if (line == null) return "";
        String cleaned = line;
        if (tagPrefix != null && !tagPrefix.isEmpty()) {
            cleaned = cleaned.replaceAll(
                    "(?i)(?:^|(?<=\\s))" + Pattern.quote(tagPrefix + botName) + "(?![a-zA-Z0-9_])",
                    ""
            );
        }
        cleaned = cleaned.replaceAll("(?i)\\b" + Pattern.quote(botName) + "\\b", "");
        cleaned = HORIZONTAL_SPACE_PATTERN.matcher(cleaned).replaceAll(" ").trim();
        cleaned = cleaned.replaceFirst("^[,:;\\-]+\\s*", "").trim();
        return cleaned;
    }
}
