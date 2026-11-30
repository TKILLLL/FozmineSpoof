package org.phantam.fozminespoofcore.chat.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.phantam.fozminespoofcore.utils.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses structured multi-bot dialogue output from an LLM (JSON array, wrapper object,
 * truncated JSON recovery, or {@code BotName: message} fallback), filtering empty lines,
 * self-replies, consecutive duplicate bot turns, and duplicate message lines.
 */
public final class AiDialogueParser {

    private static final Pattern MARKDOWN_FENCE_PATTERN = Pattern.compile("```[a-zA-Z0-9_-]*\\s*([\\s\\S]*?)```");
    private static final Pattern LEADING_LIST_MARKER_PATTERN = Pattern.compile("^\\s*(?:[-*•]|\\d+[.)])\\s*");

    public record DialogueLine(String botName, String message, int delaySeconds) {}

    private AiDialogueParser() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Parses raw LLM dialogue output into ordered, validated {@link DialogueLine} entries.
     */
    public static List<DialogueLine> parse(String raw, List<String> allowedBots, int minDelaySec, int maxDelaySec) {
        if (raw == null || raw.isBlank() || allowedBots == null || allowedBots.isEmpty()) {
            return Collections.emptyList();
        }

        int minDelay = Math.max(0, Math.min(minDelaySec, maxDelaySec));
        int maxDelay = Math.max(minDelay, Math.max(minDelaySec, maxDelaySec));

        Map<String, String> canonicalBots = new LinkedHashMap<>();
        for (String bot : allowedBots) {
            if (bot != null && !bot.isBlank()) {
                String trimmed = bot.trim();
                canonicalBots.put(trimmed.toLowerCase(Locale.ROOT), trimmed);
            }
        }
        if (canonicalBots.isEmpty()) {
            return Collections.emptyList();
        }

        String candidate = stripMarkdownFence(raw).trim();

        List<DialogueLine> parsed = tryParseJsonDialogue(candidate, canonicalBots, minDelay, maxDelay);
        if (parsed.isEmpty()) {
            parsed = tryRecoverJsonObjects(candidate, canonicalBots, minDelay, maxDelay);
        }
        if (parsed.isEmpty()) {
            parsed = parseColonSeparatedLines(candidate, canonicalBots, minDelay, maxDelay);
        }

        return filterValidDialogueTurns(parsed);
    }

    private static List<DialogueLine> filterValidDialogueTurns(List<DialogueLine> rawLines) {
        if (rawLines == null || rawLines.isEmpty()) {
            return Collections.emptyList();
        }
        List<DialogueLine> filtered = new ArrayList<>(rawLines.size());
        Set<String> seenNormalizedMessages = new HashSet<>();
        String lastSpeakerLower = null;

        for (DialogueLine line : rawLines) {
            if (line == null || line.botName() == null || line.message() == null || line.message().isBlank()) {
                continue;
            }
            String speakerLower = line.botName().toLowerCase(Locale.ROOT);
            String msg = line.message().trim();

            // Reject self-replies where the speaker addresses its own name or talks twice consecutively
            if (speakerLower.equals(lastSpeakerLower)) {
                continue;
            }
            if (isAddressingSelf(line.botName(), msg)) {
                continue;
            }

            String normalizedMsg = StringUtils.cleanMessage(msg);
            if (!normalizedMsg.isEmpty() && !seenNormalizedMessages.add(normalizedMsg)) {
                continue;
            }

            filtered.add(new DialogueLine(line.botName(), msg, line.delaySeconds()));
            lastSpeakerLower = speakerLower;
        }

        return Collections.unmodifiableList(filtered);
    }

    private static boolean isAddressingSelf(String botName, String message) {
        String quoted = Pattern.quote(botName.trim());
        return message.matches("(?i)^@?" + quoted + "(?:[,:!?.\\s].*)?$")
                && Pattern.compile("(?i)^@?" + quoted + "(?:[,:!]|\\s+(?:oi|ơi|bro|hey|yo|hi))")
                .matcher(message).find();
    }

    private static String stripMarkdownFence(String raw) {
        Matcher matcher = MARKDOWN_FENCE_PATTERN.matcher(raw);
        if (matcher.find()) {
            return matcher.group(1);
        }
        return raw;
    }

    private static List<DialogueLine> tryParseJsonDialogue(String text, Map<String, String> canonicalBots,
                                                           int minDelay, int maxDelay) {
        JsonArray array = extractJsonArray(text);
        if (array == null || array.isEmpty()) {
            return Collections.emptyList();
        }

        List<DialogueLine> lines = new ArrayList<>(array.size());
        for (JsonElement element : array) {
            DialogueLine line = parseJsonDialogueObject(element, canonicalBots, minDelay, maxDelay);
            if (line != null) {
                lines.add(line);
            }
        }
        return lines;
    }

    private static JsonArray extractJsonArray(String text) {
        try {
            JsonElement root = JsonParser.parseString(text);
            if (root.isJsonArray()) {
                return root.getAsJsonArray();
            }
            if (root.isJsonObject()) {
                JsonObject obj = root.getAsJsonObject();
                for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                    if (entry.getValue() != null && entry.getValue().isJsonArray()) {
                        return entry.getValue().getAsJsonArray();
                    }
                }
            }
        } catch (Exception ignored) {
            // Fall through to bracket slicing
        }

        int firstBracket = text.indexOf('[');
        int lastBracket = text.lastIndexOf(']');
        if (firstBracket >= 0 && lastBracket > firstBracket) {
            String slice = text.substring(firstBracket, lastBracket + 1);
            try {
                JsonElement sliced = JsonParser.parseString(slice);
                if (sliced.isJsonArray()) {
                    return sliced.getAsJsonArray();
                }
            } catch (Exception ignored) {
                // Fall through to object recovery
            }
        }
        return null;
    }

    private static List<DialogueLine> tryRecoverJsonObjects(String text, Map<String, String> canonicalBots,
                                                            int minDelay, int maxDelay) {
        List<DialogueLine> lines = new ArrayList<>();
        boolean inString = false;
        boolean escaped = false;
        int depth = 0;
        int objStart = -1;

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (c == '\\' && inString) {
                escaped = true;
                continue;
            }
            if (c == '"') {
                inString = !inString;
                continue;
            }
            if (inString) {
                continue;
            }
            if (c == '{') {
                if (depth == 0) {
                    objStart = i;
                }
                depth++;
            } else if (c == '}') {
                if (depth > 0) {
                    depth--;
                    if (depth == 0 && objStart >= 0) {
                        String objSlice = text.substring(objStart, i + 1);
                        try {
                            JsonElement el = JsonParser.parseString(objSlice);
                            DialogueLine line = parseJsonDialogueObject(el, canonicalBots, minDelay, maxDelay);
                            if (line != null) {
                                lines.add(line);
                            }
                        } catch (Exception ignored) {
                            // Skip malformed chunk
                        }
                        objStart = -1;
                    }
                }
            }
        }
        return lines;
    }

    private static DialogueLine parseJsonDialogueObject(JsonElement element, Map<String, String> canonicalBots,
                                                        int minDelay, int maxDelay) {
        if (element == null || !element.isJsonObject()) {
            return null;
        }
        JsonObject obj = element.getAsJsonObject();

        String rawBot = getFirstString(obj, "bot", "speaker", "name", "player");
        String canonicalBot = matchCanonicalBot(rawBot, canonicalBots);
        if (canonicalBot == null) {
            return null;
        }

        String rawMessage = getFirstString(obj, "message", "text", "content", "msg");
        if (rawMessage == null || rawMessage.isBlank()) {
            return null;
        }
        String cleanMsg = rawMessage.trim();

        int delay = extractClampedDelay(obj, minDelay, maxDelay);
        return new DialogueLine(canonicalBot, cleanMsg, delay);
    }

    private static List<DialogueLine> parseColonSeparatedLines(String text, Map<String, String> canonicalBots,
                                                               int minDelay, int maxDelay) {
        List<DialogueLine> lines = new ArrayList<>();
        String[] rawLines = text.split("\\r?\\n");
        for (String rawLine : rawLines) {
            if (rawLine == null || rawLine.isBlank()) continue;
            String cleaned = LEADING_LIST_MARKER_PATTERN.matcher(rawLine.trim()).replaceFirst("");
            int colonIdx = cleaned.indexOf(':');
            if (colonIdx <= 0 || colonIdx >= cleaned.length() - 1) continue;

            String rawSpeaker = cleaned.substring(0, colonIdx);
            String canonicalBot = matchCanonicalBot(rawSpeaker, canonicalBots);
            if (canonicalBot == null) continue;

            String msg = AiOutputSanitizer.stripWrappingQuotes(cleaned.substring(colonIdx + 1).trim());
            if (msg == null || msg.isBlank()) continue;

            lines.add(new DialogueLine(canonicalBot, msg, minDelay));
        }
        return lines;
    }

    private static String matchCanonicalBot(String rawSpeaker, Map<String, String> canonicalBots) {
        if (rawSpeaker == null || rawSpeaker.isBlank()) {
            return null;
        }
        String normalized = rawSpeaker.trim()
                .replaceAll("^[\\s*`\"'\\[\\(<@]+", "")
                .replaceAll("[\\s*`\"'\\]\\)>]+$", "")
                .trim();
        if (normalized.isEmpty()) {
            return null;
        }
        return canonicalBots.get(normalized.toLowerCase(Locale.ROOT));
    }

    private static String getFirstString(JsonObject obj, String... keys) {
        for (String key : keys) {
            JsonElement el = obj.get(key);
            if (el != null && !el.isJsonNull() && el.isJsonPrimitive()) {
                String val = el.getAsString();
                if (val != null && !val.isBlank()) {
                    return val;
                }
            }
        }
        return null;
    }

    private static int extractClampedDelay(JsonObject obj, int minDelay, int maxDelay) {
        for (String key : new String[]{"delay", "delay_seconds", "delaySeconds"}) {
            JsonElement el = obj.get(key);
            if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) continue;
            try {
                int parsed;
                if (el.getAsJsonPrimitive().isNumber()) {
                    parsed = (int) Math.round(el.getAsDouble());
                } else {
                    String s = el.getAsString().trim().replaceAll("(?i)s$", "").trim();
                    parsed = (int) Math.round(Double.parseDouble(s));
                }
                return Math.max(minDelay, Math.min(maxDelay, parsed));
            } catch (Exception ignored) {
                // Try next key or fallback
            }
        }
        return minDelay;
    }
}
