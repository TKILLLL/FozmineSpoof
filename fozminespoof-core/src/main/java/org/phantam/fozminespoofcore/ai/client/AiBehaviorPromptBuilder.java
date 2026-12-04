package org.phantam.fozminespoofcore.ai.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionRequest;
import org.phantam.fozminespoofcore.ai.model.BehaviorSummarySnapshot;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.ReflexState;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;
import org.phantam.fozminespoofcore.ai.model.StrategicState;
import org.phantam.fozminespoofcore.ai.plan.GoalType;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Constructs structured system and user prompts for batch bot strategic decisions and
 * server behavior profile synthesis, incorporating bot persona/equipment/world/biome context,
 * configured behavior weights, and strict anti-self-talk / anti-spam chat rules.
 */
public final class AiBehaviorPromptBuilder {

    private static final String PROFILE_SYNTHESIS_SYSTEM_PROMPT = """
            You are a Minecraft server player behavior analyst.
            Given the current ServerBehaviorProfile and newly observed human player statistics, synthesize an updated profile.
            Respond strictly with valid JSON containing ONLY these exact snake_case fields:
            {"detected_gamemode_style":"SURVIVAL","sprint_jump_probability":0.35,"retreat_health_threshold":0.25,"eat_food_threshold":14,"avg_combat_strafe_intensity":0.40,"idle_look_frequency":0.30,"common_commands":["/spawn"],"chat_tone_summary":"casual survival gamer","sample_count":150}
            """.trim();

    private AiBehaviorPromptBuilder() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Builds the system prompt for batch strategic decisions, including behavior-weight preferences
     * and anti-self-talk / anti-spam chat mandates.
     */
    public static String buildBatchDecisionSystemPrompt(AiBehaviorConfig config) {
        double combat = config != null ? config.getCombatWeight() : 1.0;
        double gather = config != null ? config.getGatherWeight() : 1.0;
        double wander = config != null ? config.getWanderWeight() : 1.2;
        double socialize = config != null ? config.getSocializeWeight() : 0.8;
        double flee = config != null ? config.getFleeWeight() : 1.0;
        double idle = config != null ? config.getIdleWeight() : 1.0;
        boolean allowChat = config == null || config.isAllowBehaviorChat();
        boolean planningEnabled = config == null || config.isPlanningEnabled();
        boolean allowBuilding = config == null || config.isAllowBuilding();
        int minSteps = config != null ? Math.max(1, config.getSequenceMinSteps()) : 3;
        int maxSteps = config != null ? Math.max(minSteps, config.getSequenceMaxSteps()) : 6;
        String durationSeconds = (config != null
                && config.getSequenceDurationSeconds() != null
                && !config.getSequenceDurationSeconds().isBlank())
                ? config.getSequenceDurationSeconds().trim()
                : "45-150";

        String chatGuidance = allowChat
                ? """
                  ANTI-SELF-TALK & ANTI-SPAM CHAT RULES:
                  - Each bot snapshot includes "botName" (its OWN Minecraft username), "personality", "speakingStyle", "equipmentSummary", "world", "biome", and "context".
                  - NEVER reply to, address, or react to messages in "recentChatSnippet" whose sender equals that bot's own "botName" (no self-talk).
                  - Set "chatMessage": null for all states EXCEPT "CHAT" or "SOCIALIZE", and even for "CHAT"/"SOCIALIZE" return "chatMessage": null unless a short, natural remark genuinely fits the bot's personality, speakingStyle, and immediate situation (no echoing recent chat or spamming).
                  """
                : """
                  CHAT DISABLED:
                  - Behavior chat is currently disabled: NEVER select state "CHAT" and ALWAYS set "chatMessage": null.
                  """;

        String goalTypeOptions = Arrays.stream(GoalType.values())
                .map(GoalType::name)
                .collect(Collectors.joining("|"));

        String planningGuidance = planningEnabled
                ? String.format(Locale.ROOT, """
                  MULTI-STEP SEQUENCE & GOAL PLANNING:
                  - Plan realistic %d-%d step sequences totaling %ss via "sequence": [{"state":..., "durationTicks":..., "reason":...}, ...] AND/OR initiate a high-level goal via "goalType": "%s" and "blueprintId": "tiny_shelter|wooden_cabin|stone_outpost" (nullable).
                  - Always keep top-level "state" as the immediate step 1 action for compatibility.
                  - Continue naturally from each bot's "recentActionLog" and "activeGoalSummary" without repeating identical idle loops.
                  %s""",
                  minSteps,
                  maxSteps,
                  durationSeconds,
                  goalTypeOptions,
                  allowBuilding
                          ? "- Use BUILD / BUILD_SHELTER / BUILD_HOUSE with a matching blueprintId when building shelter or camps.\n"
                          : "- Building is currently disabled: avoid BUILD, BUILD_SHELTER, and BUILD_HOUSE (use goalType \"NONE\" or non-build goals).\n")
                : "";

        String responseSchemaHint = planningEnabled
                ? """
                  {"decisions":[{"botId":"...","state":"IDLE|WANDER|MOVE_TO|MINE|GATHER|ATTACK|FLEE|EAT|CHAT|LOOK_AROUND|FOLLOW|SOCIALIZE|BUILD","targetX":0,"targetY":64,"targetZ":0,"targetEntity":null,"targetCount":null,"chatMessage":null,"durationTicks":80,"urgency":"NORMAL","reason":"max 5 short words","goalType":"NONE","blueprintId":null,"sequence":[{"state":"GATHER","durationTicks":240,"reason":"max 5 short words"}]}]}"""
                : """
                  {"decisions":[{"botId":"...","state":"IDLE|WANDER|MOVE_TO|MINE|GATHER|ATTACK|FLEE|EAT|CHAT|LOOK_AROUND|FOLLOW|SOCIALIZE|BUILD","targetX":0,"targetY":64,"targetZ":0,"targetEntity":null,"targetCount":null,"chatMessage":null,"durationTicks":80,"urgency":"NORMAL","reason":"max 5 short words"}]}""";

        return String.format(Locale.ROOT, """
                You are a Minecraft multiplayer bot strategic coordinator.
                Given the learned ServerBehaviorProfile and a batch of bot snapshots (each with botName, personality, speakingStyle, equipmentSummary, world, biome, context, nearestEntityName, recentChatSnippet, recentActionLog, activeGoalSummary), assign each bot a realistic, human-like next strategic action.
                Behavior-weights guidance (higher means prefer more often; 0.0 means avoid): combat=%.2f, gather=%.2f, wander=%.2f, socialize=%.2f, flee=%.2f, idle=%.2f.
                Match each bot's action choice to its personality, equipmentSummary, biome, world, and context.
                %s%sRespond strictly with valid JSON matching:
                %s
                Echo each bot's "botId" exactly. Use integer coordinates for targetX/Y/Z (keep null unless state is MOVE_TO, MINE, GATHER, BUILD, or FLEE). Set "urgency" to LOW|NORMAL|HIGH|CRITICAL. Set "targetEntity" to a player name or entity/mob type ("SHEEP", "COW", "ZOMBIE", etc.) and "targetCount" (integer or null) when targeting a quantity. Keep "reason" <= 5 short words, single-line JSON with no newlines or verbose prose.
                """.trim(),
                combat, gather, wander, socialize, flee, idle, chatGuidance, planningGuidance, responseSchemaHint);
    }

    /**
     * Serializes the {@link BatchDecisionRequest} compactly for the LLM user message, using short
     * {@code botId} identifiers ({@code botName} or {@code b1..bN} when blank) and omitting empty fields
     * while preserving schema compatibility with {@link BatchDecisionRequest#fromJson(String)}.
     */
    public static String buildBatchDecisionUserPrompt(BatchDecisionRequest request) {
        if (request == null) {
            return "{}";
        }
        JsonObject root = new JsonObject();
        root.add("serverProfile", JsonParser.parseString(request.serverProfile().toJson()));
        root.addProperty("serverTick", request.serverTick());
        root.addProperty("worldTimePhase", request.worldTimePhase());

        JsonArray botsArr = new JsonArray();
        List<BatchDecisionRequest.BotSnapshot> bots = request.bots();
        Set<String> usedIds = new HashSet<>(bots.size() * 2);
        for (int i = 0; i < bots.size(); i++) {
            BatchDecisionRequest.BotSnapshot bot = bots.get(i);
            JsonObject botObj = new JsonObject();
            String compactId = resolveCompactBotId(bot, i, usedIds);
            usedIds.add(compactId.toLowerCase(Locale.ROOT));

            botObj.addProperty("botId", compactId);
            addIfNonBlank(botObj, "botName", bot.botName());
            addIfNonBlank(botObj, "personality", bot.personality());
            addIfNonBlank(botObj, "speakingStyle", bot.speakingStyle());
            addIfNonBlank(botObj, "equipmentSummary", bot.equipmentSummary());
            botObj.addProperty("currentState", bot.currentState().name());
            if (bot.activeReflex() != null && bot.activeReflex() != ReflexState.NONE) {
                botObj.addProperty("activeReflex", bot.activeReflex().name());
            }
            addIfNonBlank(botObj, "triggerReason", bot.triggerReason());
            if (bot.context() != null) {
                ContextVector ctx = bot.context();
                JsonObject ctxObj = new JsonObject();
                ctxObj.addProperty("healthRatio", round2(ctx.getHealthRatio()));
                ctxObj.addProperty("foodRatio", round2(ctx.getFoodRatio()));
                ctxObj.addProperty("nearestEntityDist", round2(ctx.getNearestEntityDist()));
                ctxObj.addProperty("nearestEntityType", round2(ctx.getNearestEntityType()));
                ctxObj.addProperty("frontBlocked", round2(ctx.getFrontBlocked()));
                ctxObj.addProperty("heldItemCategory", round2(ctx.getHeldItemCategory()));
                botObj.add("context", ctxObj);
            }
            addIfNonBlank(botObj, "world", bot.world());
            botObj.addProperty("x", round2(bot.x()));
            botObj.addProperty("y", round2(bot.y()));
            botObj.addProperty("z", round2(bot.z()));
            addIfNonBlank(botObj, "biome", bot.biome());
            addIfNonBlank(botObj, "nearestEntityName", bot.nearestEntityName());
            addIfNonBlank(botObj, "recentChatSnippet", bot.recentChatSnippet());
            addIfNonBlank(botObj, "recentActionLog", bot.recentActionLog());
            addIfNonBlank(botObj, "activeGoalSummary", bot.activeGoalSummary());
            botsArr.add(botObj);
        }
        root.add("bots", botsArr);
        return root.toString();
    }

    /**
     * Builds the Gemini-compatible OpenAPI JSON schema for {@link org.phantam.fozminespoofcore.ai.model.BatchDecisionResponse}.
     */
    public static JsonObject buildBatchDecisionResponseSchema() {
        JsonObject itemProps = new JsonObject();
        itemProps.add("botId", schemaType("STRING"));

        itemProps.add("state", buildStrategicStateSchema());

        itemProps.add("targetX", schemaNullable("INTEGER"));
        itemProps.add("targetY", schemaNullable("INTEGER"));
        itemProps.add("targetZ", schemaNullable("INTEGER"));
        itemProps.add("targetEntity", schemaNullable("STRING"));
        itemProps.add("targetCount", schemaNullable("INTEGER"));
        itemProps.add("chatMessage", schemaNullable("STRING"));
        itemProps.add("durationTicks", schemaType("INTEGER"));

        JsonObject urgencySchema = schemaType("STRING");
        JsonArray urgencyEnum = new JsonArray();
        urgencyEnum.add("LOW");
        urgencyEnum.add("NORMAL");
        urgencyEnum.add("HIGH");
        urgencyEnum.add("CRITICAL");
        urgencySchema.add("enum", urgencyEnum);
        itemProps.add("urgency", urgencySchema);

        itemProps.add("reason", schemaType("STRING"));

        JsonObject goalTypeSchema = schemaNullable("STRING");
        JsonArray goalTypeEnum = new JsonArray();
        for (GoalType g : GoalType.values()) {
            goalTypeEnum.add(g.name());
        }
        goalTypeSchema.add("enum", goalTypeEnum);
        itemProps.add("goalType", goalTypeSchema);

        JsonObject blueprintSchema = schemaNullable("STRING");
        JsonArray blueprintEnum = new JsonArray();
        blueprintEnum.add("tiny_shelter");
        blueprintEnum.add("wooden_cabin");
        blueprintEnum.add("stone_outpost");
        blueprintSchema.add("enum", blueprintEnum);
        itemProps.add("blueprintId", blueprintSchema);

        JsonObject stepProps = new JsonObject();
        stepProps.add("state", buildStrategicStateSchema());
        stepProps.add("targetX", schemaNullable("INTEGER"));
        stepProps.add("targetY", schemaNullable("INTEGER"));
        stepProps.add("targetZ", schemaNullable("INTEGER"));
        stepProps.add("targetEntity", schemaNullable("STRING"));
        stepProps.add("chatMessage", schemaNullable("STRING"));
        stepProps.add("durationTicks", schemaType("INTEGER"));
        stepProps.add("reason", schemaType("STRING"));
        JsonObject stepSchema = schemaObject(stepProps, "state", "durationTicks", "reason");

        JsonObject sequenceArray = new JsonObject();
        sequenceArray.addProperty("type", "ARRAY");
        sequenceArray.addProperty("nullable", true);
        sequenceArray.add("items", stepSchema);
        itemProps.add("sequence", sequenceArray);

        JsonObject itemSchema = schemaObject(itemProps, "botId", "state", "durationTicks", "urgency", "reason");

        JsonObject decisionsArray = new JsonObject();
        decisionsArray.addProperty("type", "ARRAY");
        decisionsArray.add("items", itemSchema);

        JsonObject rootProps = new JsonObject();
        rootProps.add("decisions", decisionsArray);
        return schemaObject(rootProps, "decisions");
    }

    private static JsonObject buildStrategicStateSchema() {
        JsonObject stateSchema = schemaType("STRING");
        JsonArray stateEnum = new JsonArray();
        for (StrategicState s : StrategicState.values()) {
            stateEnum.add(s.name());
        }
        stateSchema.add("enum", stateEnum);
        return stateSchema;
    }

    /**
     * Builds the Gemini-compatible OpenAPI JSON schema for {@link ServerBehaviorProfile}.
     */
    public static JsonObject buildProfileSynthesisResponseSchema() {
        JsonObject props = new JsonObject();
        props.add("detected_gamemode_style", schemaType("STRING"));
        props.add("sprint_jump_probability", schemaType("NUMBER"));
        props.add("retreat_health_threshold", schemaType("NUMBER"));
        props.add("eat_food_threshold", schemaType("INTEGER"));
        props.add("avg_combat_strafe_intensity", schemaType("NUMBER"));
        props.add("idle_look_frequency", schemaType("NUMBER"));

        JsonObject commandsArray = new JsonObject();
        commandsArray.addProperty("type", "ARRAY");
        commandsArray.add("items", schemaType("STRING"));
        props.add("common_commands", commandsArray);

        props.add("chat_tone_summary", schemaType("STRING"));
        props.add("sample_count", schemaType("INTEGER"));

        return schemaObject(
                props,
                "detected_gamemode_style",
                "sprint_jump_probability",
                "retreat_health_threshold",
                "eat_food_threshold",
                "avg_combat_strafe_intensity",
                "idle_look_frequency",
                "common_commands",
                "chat_tone_summary",
                "sample_count"
        );
    }

    private static String resolveCompactBotId(BatchDecisionRequest.BotSnapshot bot, int index, Set<String> usedIds) {
        if (bot != null && bot.botName() != null && !bot.botName().isBlank()) {
            String candidate = bot.botName().trim();
            if (!usedIds.contains(candidate.toLowerCase(Locale.ROOT))) {
                return candidate;
            }
        }
        return "b" + (index + 1);
    }

    private static void addIfNonBlank(JsonObject obj, String key, String value) {
        if (value != null && !value.isBlank()) {
            obj.addProperty(key, value);
        }
    }

    private static double round2(double value) {
        return Double.isFinite(value) ? (Math.round(value * 100.0) / 100.0) : 0.0;
    }

    private static JsonObject schemaType(String type) {
        JsonObject obj = new JsonObject();
        obj.addProperty("type", type);
        return obj;
    }

    private static JsonObject schemaNullable(String type) {
        JsonObject obj = schemaType(type);
        obj.addProperty("nullable", true);
        return obj;
    }

    private static JsonObject schemaObject(JsonObject properties, String... requiredFields) {
        JsonObject obj = new JsonObject();
        obj.addProperty("type", "OBJECT");
        obj.add("properties", properties);
        if (requiredFields != null && requiredFields.length > 0) {
            JsonArray req = new JsonArray();
            for (String field : requiredFields) {
                req.add(field);
            }
            obj.add("required", req);
        }
        return obj;
    }

    public static String buildProfileSynthesisSystemPrompt() {
        return PROFILE_SYNTHESIS_SYSTEM_PROMPT;
    }

    public static String buildProfileSynthesisUserPrompt(ServerBehaviorProfile currentProfile,
                                                         BehaviorSummarySnapshot snapshot,
                                                         AiBehaviorConfig config) {
        ServerBehaviorProfile safeCurrent = (currentProfile != null)
                ? currentProfile.validated()
                : ServerBehaviorProfile.coldStartDefault();

        JsonObject userObj = new JsonObject();
        userObj.add("current_profile", JsonParser.parseString(safeCurrent.toJson()));
        userObj.add("observed_summary", buildSummaryJson(snapshot, config));
        return userObj.toString();
    }

    static JsonObject buildSummaryJson(BehaviorSummarySnapshot snapshot, AiBehaviorConfig config) {
        JsonObject obj = new JsonObject();
        if (snapshot == null) {
            return obj;
        }
        obj.addProperty("total_clips", snapshot.totalClips());
        obj.addProperty("new_samples_since_last_learn", snapshot.newSamplesSinceLastLearn());
        obj.addProperty("observed_sprint_jump_rate", snapshot.observedSprintJumpRate());
        obj.addProperty("observed_combat_strafe_intensity", snapshot.observedCombatStrafeIntensity());
        obj.addProperty("observed_idle_look_frequency", snapshot.observedIdleLookFrequency());
        obj.addProperty("avg_eat_food_level", snapshot.avgEatFoodLevel());
        obj.addProperty("eat_observation_count", snapshot.eatObservationCount());
        obj.addProperty("avg_retreat_health_ratio", snapshot.avgRetreatHealthRatio());
        obj.addProperty("retreat_observation_count", snapshot.retreatObservationCount());

        JsonObject actionTags = new JsonObject();
        snapshot.actionTagCounts().forEach(actionTags::addProperty);
        obj.add("action_tag_counts", actionTags);

        JsonObject commands = new JsonObject();
        int maxCmds = config != null ? Math.max(0, config.getMaxCommandSamplesPerBatch()) : 30;
        snapshot.commandCounts().entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .limit(maxCmds)
                .forEach(entry -> commands.addProperty(entry.getKey(), entry.getValue()));
        obj.add("command_counts", commands);

        JsonArray chats = new JsonArray();
        int maxChats = config != null ? Math.max(0, config.getMaxChatSamplesPerBatch()) : 40;
        int chatCount = 0;
        for (String sample : snapshot.recentChatSamples()) {
            if (chatCount >= maxChats) {
                break;
            }
            if (sample != null && !sample.isBlank()) {
                chats.add(sample);
                chatCount++;
            }
        }
        obj.add("recent_chat_samples", chats);
        return obj;
    }
}
