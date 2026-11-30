package org.phantam.fozminespoofcore.ai.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionRequest;
import org.phantam.fozminespoofcore.ai.model.BehaviorSummarySnapshot;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;

import java.util.Locale;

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

        return String.format(Locale.ROOT, """
                You are a Minecraft multiplayer bot strategic coordinator.
                Given the learned ServerBehaviorProfile and a batch of bot snapshots (each with botName, personality, speakingStyle, equipmentSummary, world, biome, context, nearestEntityName, recentChatSnippet), assign each bot a realistic, human-like next strategic action.
                Behavior-weights guidance (higher means prefer more often; 0.0 means avoid): combat=%.2f, gather=%.2f, wander=%.2f, socialize=%.2f, flee=%.2f, idle=%.2f.
                Match each bot's action choice to its personality, equipmentSummary, biome, world, and context.
                %sRespond strictly with valid JSON matching:
                {"decisions":[{"botId":"...","state":"IDLE|WANDER|MOVE_TO|MINE|GATHER|ATTACK|FLEE|EAT|CHAT|LOOK_AROUND|FOLLOW|SOCIALIZE","targetX":0.0,"targetY":64.0,"targetZ":0.0,"targetEntity":null,"chatMessage":null,"durationTicks":80,"urgency":0.5,"reason":"..."}]}
                Keep targetX/Y/Z null unless state is MOVE_TO, MINE, GATHER, or FLEE.
                """.trim(),
                combat, gather, wander, socialize, flee, idle, chatGuidance);
    }

    /**
     * Serializes the {@link BatchDecisionRequest} (preserving schema compatibility with
     * {@link BatchDecisionRequest#fromJson(String)}) for the LLM user message.
     */
    public static String buildBatchDecisionUserPrompt(BatchDecisionRequest request) {
        if (request == null) {
            return "{}";
        }
        return request.toJson();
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
