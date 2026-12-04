package org.phantam.fozminespoofcore.ai.model;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Inbound batch decision response DTO parsed leniently from LLM output.
 */
public record BatchDecisionResponse(List<BotCommand> decisions) {

    private static final Gson GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .create();

    private static final Pattern CODE_FENCE_PATTERN = Pattern.compile(
            "```(?:[a-zA-Z0-9_-]+)?\\s*([\\s\\S]*?)```",
            Pattern.MULTILINE
    );
    private static final Pattern UNCLOSED_CODE_FENCE_PREFIX = Pattern.compile(
            "^```(?:[a-zA-Z0-9_-]+)?\\s*"
    );
    private static final Pattern DECISIONS_ARRAY_START_PATTERN = Pattern.compile(
            "\"decisions\"\\s*:\\s*\\["
    );

    public BatchDecisionResponse {
        decisions = (decisions != null) ? List.copyOf(decisions) : List.of();
    }

    public String toJson() {
        return GSON.toJson(this);
    }

    /**
     * Parses raw LLM text into a {@link BatchDecisionResponse}, stripping markdown code fences and
     * supporting both {@code {"decisions":[...]}} objects and bare {@code [...]} JSON arrays.
     */
    public static BatchDecisionResponse parseLenient(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return new BatchDecisionResponse(List.of());
        }

        String candidate = stripCodeFences(rawJson.trim());
        JsonElement root = tryParseJson(candidate);
        if (root == null) {
            String extracted = extractJsonSlice(candidate);
            if (extracted != null) {
                root = tryParseJson(extracted);
            }
        }
        if (root == null) {
            List<BotCommand> recovered = recoverPartialDecisions(candidate);
            return new BatchDecisionResponse(recovered);
        }

        JsonArray array = null;
        if (root.isJsonArray()) {
            array = root.getAsJsonArray();
        } else if (root.isJsonObject()) {
            JsonObject obj = root.getAsJsonObject();
            JsonElement decisionsEl = obj.get("decisions");
            if (decisionsEl != null && decisionsEl.isJsonArray()) {
                array = decisionsEl.getAsJsonArray();
            }
        }

        if (array == null) {
            return new BatchDecisionResponse(List.of());
        }

        List<BotCommand> commands = new ArrayList<>(array.size());
        for (JsonElement element : array) {
            if (element != null && element.isJsonObject()) {
                BotCommand cmd = parseBotCommand(element.getAsJsonObject());
                if (cmd != null && !cmd.botId().isEmpty()) {
                    commands.add(cmd);
                }
            }
        }
        return new BatchDecisionResponse(commands);
    }

    private static String stripCodeFences(String text) {
        Matcher matcher = CODE_FENCE_PATTERN.matcher(text);
        if (matcher.find()) {
            String inside = matcher.group(1);
            if (inside != null && !inside.isBlank()) {
                return inside.trim();
            }
        }
        Matcher unclosed = UNCLOSED_CODE_FENCE_PREFIX.matcher(text);
        if (unclosed.find()) {
            return text.substring(unclosed.end()).trim();
        }
        return text;
    }

    /**
     * Recovers complete {@code {...}} decision objects from a truncated JSON response before the
     * truncation point inside {@code "decisions":[...]} or a bare JSON array.
     */
    private static List<BotCommand> recoverPartialDecisions(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        int arrContentStart = -1;
        Matcher decisionsMatcher = DECISIONS_ARRAY_START_PATTERN.matcher(text);
        if (decisionsMatcher.find()) {
            arrContentStart = decisionsMatcher.end();
        } else {
            int firstObj = text.indexOf('{');
            int firstArr = text.indexOf('[');
            if (firstArr >= 0 && (firstObj < 0 || firstArr < firstObj)) {
                arrContentStart = firstArr + 1;
            }
        }
        if (arrContentStart < 0 || arrContentStart >= text.length()) {
            return List.of();
        }

        List<BotCommand> recovered = new ArrayList<>();
        boolean inString = false;
        boolean escaped = false;
        int braceDepth = 0;
        int objStart = -1;
        Deque<Character> openDelimiters = new ArrayDeque<>();

        for (int i = arrContentStart; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (ch == '\\') {
                    escaped = true;
                } else if (ch == '"') {
                    inString = false;
                }
                continue;
            }
            if (ch == '"') {
                inString = true;
            } else if (ch == '{') {
                if (braceDepth == 0) {
                    objStart = i;
                    openDelimiters.clear();
                }
                openDelimiters.push('{');
                braceDepth++;
            } else if (ch == '}') {
                if (braceDepth > 0) {
                    if (!openDelimiters.isEmpty() && openDelimiters.peek() == '{') {
                        openDelimiters.pop();
                    }
                    braceDepth--;
                    if (braceDepth == 0 && objStart >= 0) {
                        JsonElement el = tryParseJson(text.substring(objStart, i + 1));
                        if (el != null && el.isJsonObject()) {
                            BotCommand cmd = parseBotCommand(el.getAsJsonObject());
                            if (cmd != null && !cmd.botId().isEmpty()) {
                                recovered.add(cmd);
                            }
                        }
                        objStart = -1;
                        openDelimiters.clear();
                    }
                }
            } else if (ch == '[' && braceDepth > 0) {
                openDelimiters.push('[');
            } else if (ch == ']') {
                if (braceDepth == 0) {
                    break;
                }
                if (!openDelimiters.isEmpty() && openDelimiters.peek() == '[') {
                    openDelimiters.pop();
                }
            }
        }

        if (objStart >= 0 && braceDepth > 0 && !inString && !openDelimiters.isEmpty()) {
            try {
                String tail = text.substring(objStart).trim();
                if (tail.endsWith(",")) {
                    tail = tail.substring(0, tail.length() - 1).trim();
                }
                if (!tail.isEmpty()) {
                    StringBuilder closed = new StringBuilder(tail.length() + openDelimiters.size());
                    closed.append(tail);
                    for (Character open : openDelimiters) {
                        closed.append(open == '{' ? '}' : ']');
                    }
                    JsonElement el = tryParseJson(closed.toString());
                    if (el != null && el.isJsonObject()) {
                        BotCommand cmd = parseBotCommand(el.getAsJsonObject());
                        if (cmd != null && !cmd.botId().isEmpty()) {
                            recovered.add(cmd);
                        }
                    }
                }
            } catch (Throwable ignored) {
                // Best-effort trailing object recovery must never throw
            }
        }
        return recovered;
    }

    private static String extractJsonSlice(String text) {
        int firstObj = text.indexOf('{');
        int firstArr = text.indexOf('[');
        int start;
        char closeChar;
        if (firstArr >= 0 && (firstObj < 0 || firstArr < firstObj)) {
            start = firstArr;
            closeChar = ']';
        } else if (firstObj >= 0) {
            start = firstObj;
            closeChar = '}';
        } else {
            return null;
        }
        int end = text.lastIndexOf(closeChar);
        if (end <= start) {
            return null;
        }
        return text.substring(start, end + 1);
    }

    private static JsonElement tryParseJson(String json) {
        try {
            return JsonParser.parseString(json);
        } catch (JsonParseException | IllegalStateException e) {
            return null;
        }
    }

    private static BotCommand parseBotCommand(JsonObject obj) {
        String botId = getString(obj, "botId", "bot_id");
        if (botId == null || botId.isBlank()) {
            return null;
        }
        StrategicState state = StrategicState.fromString(getString(obj, "state"));
        Double targetX = getFiniteDouble(obj, "targetX", "target_x");
        Double targetY = getFiniteDouble(obj, "targetY", "target_y");
        Double targetZ = getFiniteDouble(obj, "targetZ", "target_z");
        String targetEntity = getString(obj, "targetEntity", "target_entity");
        String chatMessage = getString(obj, "chatMessage", "chat_message");
        int durationTicks = getInt(obj, 0, "durationTicks", "duration_ticks");
        double urgency = parseUrgency(obj, 0.5);
        String reason = getString(obj, "reason");
        List<PlannedStep> sequence = parseSequence(obj.get("sequence"));
        String goalType = getString(obj, "goalType", "goal_type");
        String blueprintId = getString(obj, "blueprintId", "blueprint_id");
        int targetCount = Math.max(0, getInt(obj, 0, "targetCount", "target_count"));

        return new BotCommand(
                botId,
                state,
                targetX,
                targetY,
                targetZ,
                targetEntity,
                chatMessage,
                durationTicks,
                urgency,
                reason,
                sequence,
                goalType,
                blueprintId,
                targetCount
        );
    }

    private static List<PlannedStep> parseSequence(JsonElement sequenceEl) {
        if (sequenceEl == null || !sequenceEl.isJsonArray()) {
            return List.of();
        }
        JsonArray arr = sequenceEl.getAsJsonArray();
        if (arr.isEmpty()) {
            return List.of();
        }
        List<PlannedStep> steps = new ArrayList<>(arr.size());
        for (JsonElement el : arr) {
            if (el == null || !el.isJsonObject()) {
                continue;
            }
            JsonObject stepObj = el.getAsJsonObject();
            StrategicState stepState = StrategicState.fromString(getString(stepObj, "state"));
            Double stepX = getFiniteDouble(stepObj, "targetX", "target_x");
            Double stepY = getFiniteDouble(stepObj, "targetY", "target_y");
            Double stepZ = getFiniteDouble(stepObj, "targetZ", "target_z");
            String stepEntity = getString(stepObj, "targetEntity", "target_entity");
            String stepChat = getString(stepObj, "chatMessage", "chat_message");
            int stepDuration = getInt(stepObj, 0, "durationTicks", "duration_ticks");
            String stepReason = getString(stepObj, "reason");
            steps.add(new PlannedStep(
                    stepState,
                    stepX,
                    stepY,
                    stepZ,
                    stepEntity,
                    stepChat,
                    stepDuration,
                    stepReason
            ));
        }
        return steps.isEmpty() ? List.of() : List.copyOf(steps);
    }

    private static String getString(JsonObject obj, String... keys) {
        for (String key : keys) {
            JsonElement el = obj.get(key);
            if (el != null && el.isJsonPrimitive()) {
                return el.getAsString();
            }
        }
        return null;
    }

    private static Double getFiniteDouble(JsonObject obj, String... keys) {
        for (String key : keys) {
            JsonElement el = obj.get(key);
            if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) {
                double val = el.getAsDouble();
                if (Double.isFinite(val)) {
                    return val;
                }
            }
        }
        return null;
    }

    private static int getInt(JsonObject obj, int fallback, String... keys) {
        for (String key : keys) {
            JsonElement el = obj.get(key);
            if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) {
                return el.getAsInt();
            }
        }
        return fallback;
    }

    private static double parseUrgency(JsonObject obj, double fallback) {
        JsonElement el = obj.get("urgency");
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) {
            return fallback;
        }
        var prim = el.getAsJsonPrimitive();
        if (prim.isNumber()) {
            return normalizeNumericUrgency(prim.getAsDouble(), fallback);
        }
        if (prim.isString()) {
            String raw = prim.getAsString().trim().toUpperCase(Locale.ROOT);
            return switch (raw) {
                case "LOW" -> 0.25;
                case "NORMAL", "MEDIUM" -> 0.5;
                case "HIGH" -> 0.8;
                case "CRITICAL" -> 1.0;
                default -> {
                    try {
                        yield normalizeNumericUrgency(Double.parseDouble(raw), fallback);
                    } catch (NumberFormatException ignored) {
                        yield fallback;
                    }
                }
            };
        }
        return fallback;
    }

    private static double normalizeNumericUrgency(double val, double fallback) {
        if (!Double.isFinite(val)) {
            return fallback;
        }
        if (val < 0.0) {
            return 0.0;
        }
        // Values > 2.0 are treated as 0..100 percentages; 1.0..2.0 clamps cleanly to 1.0.
        double normalized = (val > 2.0) ? (val / 100.0) : val;
        return Math.max(0.0, Math.min(1.0, normalized));
    }

    /**
     * Individual step inside a multi-step strategic action sequence.
     */
    public record PlannedStep(
            StrategicState state,
            Double targetX,
            Double targetY,
            Double targetZ,
            String targetEntity,
            String chatMessage,
            int durationTicks,
            String reason
    ) {
        public PlannedStep {
            state = (state != null) ? state : StrategicState.IDLE;
            targetX = (targetX != null && Double.isFinite(targetX)) ? targetX : null;
            targetY = (targetY != null && Double.isFinite(targetY)) ? targetY : null;
            targetZ = (targetZ != null && Double.isFinite(targetZ)) ? targetZ : null;
            targetEntity = (targetEntity != null && !targetEntity.isBlank()) ? targetEntity.trim() : null;
            chatMessage = (chatMessage != null && !chatMessage.isBlank()) ? chatMessage.trim() : null;
            durationTicks = Math.max(0, durationTicks);
            reason = (reason != null && !reason.isBlank()) ? reason.trim() : "";
        }

        public PlannedStep(
                String state,
                Double targetX,
                Double targetY,
                Double targetZ,
                String targetEntity,
                String chatMessage,
                int durationTicks,
                String reason
        ) {
            this(StrategicState.fromString(state),
                    targetX,
                    targetY,
                    targetZ,
                    targetEntity,
                    chatMessage,
                    durationTicks,
                    reason);
        }
    }

    /**
     * Individual strategic directive assigned to one bot.
     */
    public record BotCommand(
            String botId,
            StrategicState state,
            Double targetX,
            Double targetY,
            Double targetZ,
            String targetEntity,
            String chatMessage,
            int durationTicks,
            double urgency,
            String reason,
            List<PlannedStep> sequence,
            String goalType,
            String blueprintId,
            int targetCount
    ) {
        public BotCommand {
            botId = (botId != null) ? botId.trim() : "";
            state = (state != null) ? state : StrategicState.IDLE;
            targetX = (targetX != null && Double.isFinite(targetX)) ? targetX : null;
            targetY = (targetY != null && Double.isFinite(targetY)) ? targetY : null;
            targetZ = (targetZ != null && Double.isFinite(targetZ)) ? targetZ : null;
            targetEntity = (targetEntity != null && !targetEntity.isBlank()) ? targetEntity.trim() : null;
            chatMessage = (chatMessage != null && !chatMessage.isBlank()) ? chatMessage.trim() : null;
            durationTicks = Math.max(0, durationTicks);
            urgency = Double.isFinite(urgency) ? Math.max(0.0, Math.min(1.0, urgency)) : 0.5;
            reason = (reason != null && !reason.isBlank()) ? reason.trim() : "";
            sequence = (sequence != null) ? List.copyOf(sequence) : List.of();
            goalType = (goalType != null && !goalType.isBlank()) ? goalType.trim() : null;
            blueprintId = (blueprintId != null && !blueprintId.isBlank()) ? blueprintId.trim() : null;
            targetCount = Math.max(0, targetCount);
        }

        public BotCommand(
                String botId,
                StrategicState state,
                Double targetX,
                Double targetY,
                Double targetZ,
                String targetEntity,
                String chatMessage,
                int durationTicks,
                double urgency,
                String reason,
                List<PlannedStep> sequence,
                String goalType,
                String blueprintId
        ) {
            this(botId,
                    state,
                    targetX,
                    targetY,
                    targetZ,
                    targetEntity,
                    chatMessage,
                    durationTicks,
                    urgency,
                    reason,
                    sequence,
                    goalType,
                    blueprintId,
                    0);
        }

        public BotCommand(
                String botId,
                StrategicState state,
                Double targetX,
                Double targetY,
                Double targetZ,
                String targetEntity,
                String chatMessage,
                int durationTicks,
                double urgency,
                String reason
        ) {
            this(botId,
                    state,
                    targetX,
                    targetY,
                    targetZ,
                    targetEntity,
                    chatMessage,
                    durationTicks,
                    urgency,
                    reason,
                    List.of(),
                    null,
                    null,
                    0);
        }

        public BotCommand(
                String botId,
                String state,
                Double targetX,
                Double targetY,
                Double targetZ,
                String targetEntity,
                String chatMessage,
                int durationTicks,
                double urgency,
                String reason
        ) {
            this(botId,
                    StrategicState.fromString(state),
                    targetX,
                    targetY,
                    targetZ,
                    targetEntity,
                    chatMessage,
                    durationTicks,
                    urgency,
                    reason,
                    List.of(),
                    null,
                    null,
                    0);
        }
    }
}
