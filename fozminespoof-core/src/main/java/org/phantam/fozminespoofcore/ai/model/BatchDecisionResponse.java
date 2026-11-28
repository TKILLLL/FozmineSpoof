package org.phantam.fozminespoofcore.ai.model;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;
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
            return new BatchDecisionResponse(List.of());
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
        return text;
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
        double urgency = getDouble(obj, 0.5, "urgency");
        String reason = getString(obj, "reason");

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
                reason
        );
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

    private static double getDouble(JsonObject obj, double fallback, String... keys) {
        for (String key : keys) {
            JsonElement el = obj.get(key);
            if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) {
                double val = el.getAsDouble();
                if (Double.isFinite(val)) {
                    return val;
                }
            }
        }
        return fallback;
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
            String reason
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
                    reason);
        }
    }
}
