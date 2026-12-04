package org.phantam.fozminespoofcore.ai.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionRequest;
import org.phantam.fozminespoofcore.ai.model.BehaviorSummarySnapshot;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.ReflexState;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;
import org.phantam.fozminespoofcore.ai.model.StrategicState;
import org.phantam.fozminespoofcore.ai.plan.GoalType;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class AiBehaviorPromptBuilderTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Batch prompts include behavior-weights, anti-self-talk/anti-spam rules, and full bot persona/equipment/world/biome snapshots")
    void testBatchDecisionPromptIncludesPersonaWeightsAndAntiSelfTalk() throws Exception {
        Files.writeString(tempDir.resolve("ai-config.yml"), """
                enabled: true
                behavior-weights:
                  combat: 1.5
                  gather: 2.0
                  wander: 0.9
                  socialize: 0.4
                  flee: 1.2
                  idle: 0.8
                chat-integration:
                  allow-behavior-chat: true
                """);
        Logger logger = Logger.getLogger("PromptBuilderTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        AiBehaviorConfig config = new AiBehaviorConfig(tempDir.toFile(), logger, null);

        String sysPrompt = AiBehaviorPromptBuilder.buildBatchDecisionSystemPrompt(config);
        assertTrue(sysPrompt.contains("combat=1.50"));
        assertTrue(sysPrompt.contains("gather=2.00"));
        assertTrue(sysPrompt.contains("botName"));
        assertTrue(sysPrompt.contains("personality"));
        assertTrue(sysPrompt.contains("speakingStyle"));
        assertTrue(sysPrompt.contains("equipmentSummary"));
        assertTrue(sysPrompt.contains("ANTI-SELF-TALK"));
        assertTrue(sysPrompt.contains("NEVER reply to"));

        BatchDecisionRequest.BotSnapshot bot = new BatchDecisionRequest.BotSnapshot(
                "bot-1",
                "MinerAlex",
                "quiet dwarven miner",
                "short lowercase messages",
                "hand=IRON_PICKAXE, armor=IRON_CHESTPLATE",
                StrategicState.MINE,
                ReflexState.NONE,
                "PERIODIC_REFRESH",
                new ContextVector(0.95, 0.85, 0.5, 0.5, false, ContextVector.HeldItemCategory.TOOL),
                "world_nether",
                12.5, 48.0, -33.2,
                "NETHER_WASTES",
                "Piglin",
                "MinerAlex: found quartz | Steve: nice!"
        );
        BatchDecisionRequest request = new BatchDecisionRequest(
                ServerBehaviorProfile.coldStartDefault(), 420L, "NIGHT", List.of(bot)
        );
        String userPrompt = AiBehaviorPromptBuilder.buildBatchDecisionUserPrompt(request);

        assertTrue(userPrompt.contains("\"botName\":\"MinerAlex\""));
        assertTrue(userPrompt.contains("\"personality\":\"quiet dwarven miner\""));
        assertTrue(userPrompt.contains("\"speakingStyle\":\"short lowercase messages\""));
        assertTrue(userPrompt.contains("\"equipmentSummary\":\"hand=IRON_PICKAXE, armor=IRON_CHESTPLATE\""));
        assertTrue(userPrompt.contains("\"world\":\"world_nether\""));
        assertTrue(userPrompt.contains("\"biome\":\"NETHER_WASTES\""));
        BatchDecisionRequest roundTrip = BatchDecisionRequest.fromJson(userPrompt);
        assertEquals(1, roundTrip.bots().size());
        assertEquals("MinerAlex", roundTrip.bots().get(0).botName());
    }

    @Test
    @DisplayName("Batch system prompt explicitly forbids CHAT when allow-behavior-chat is false and profile prompt respects batch limits")
    void testChatDisabledPromptAndProfileSynthesisPrompt() throws Exception {
        Files.writeString(tempDir.resolve("ai-config.yml"), """
                enabled: true
                chat-integration:
                  allow-behavior-chat: false
                learning:
                  max-chat-samples-per-batch: 1
                  max-command-samples-per-batch: 1
                """);
        Logger logger = Logger.getLogger("PromptBuilderTest2-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        AiBehaviorConfig config = new AiBehaviorConfig(tempDir.toFile(), logger, null);

        String sysPrompt = AiBehaviorPromptBuilder.buildBatchDecisionSystemPrompt(config);
        assertTrue(sysPrompt.contains("CHAT DISABLED"));
        assertTrue(sysPrompt.contains("NEVER select state \"CHAT\""));

        BehaviorSummarySnapshot snap = new BehaviorSummarySnapshot(
                200, 150, 0.4, 0.5, 0.3, 15.0, 5, 0.25, 3,
                Map.of("WANDER", 100),
                Map.of("/spawn", 20, "/home", 10),
                List.of("msg1", "msg2", "msg3")
        );
        String userJson = AiBehaviorPromptBuilder.buildProfileSynthesisUserPrompt(
                ServerBehaviorProfile.coldStartDefault(), snap, config
        );
        JsonObject parsed = JsonParser.parseString(userJson).getAsJsonObject();
        JsonObject observed = parsed.getAsJsonObject("observed_summary");
        assertEquals(1, observed.getAsJsonObject("command_counts").size());
        assertEquals(1, observed.getAsJsonArray("recent_chat_samples").size());
    }

    @Test
    @DisplayName("Outbound batch user prompt uses compact botId, omits empty fields, and schemas cover all states/fields")
    void testCompactBotIdsAndResponseSchemas() {
        String sysPrompt = AiBehaviorPromptBuilder.buildBatchDecisionSystemPrompt(null);
        assertTrue(sysPrompt.contains("max 5 short words"));
        assertTrue(sysPrompt.contains("no newlines"));

        UUID uuid1 = UUID.randomUUID();
        UUID uuid2 = UUID.randomUUID();
        ContextVector ctx = new ContextVector(1.0, 1.0, 1.0, 0.0, false, ContextVector.HeldItemCategory.EMPTY);
        BatchDecisionRequest.BotSnapshot namedBot = new BatchDecisionRequest.BotSnapshot(
                uuid1.toString(), "OakBot", "", "", "",
                StrategicState.IDLE, ReflexState.NONE, "", ctx, "world", 1.234, 64.0, -2.567, "", "", ""
        );
        BatchDecisionRequest.BotSnapshot unnamedBot = new BatchDecisionRequest.BotSnapshot(
                uuid2.toString(), "", "", "", "",
                StrategicState.WANDER, ReflexState.NONE, "", ctx, "world", 0.0, 64.0, 0.0, "", "", ""
        );
        String userPrompt = AiBehaviorPromptBuilder.buildBatchDecisionUserPrompt(
                new BatchDecisionRequest(ServerBehaviorProfile.coldStartDefault(), 10L, "DAY", List.of(namedBot, unnamedBot))
        );

        assertFalse(userPrompt.contains(uuid1.toString()));
        assertFalse(userPrompt.contains(uuid2.toString()));
        assertTrue(userPrompt.contains("\"botId\":\"OakBot\""));
        assertTrue(userPrompt.contains("\"botId\":\"b2\""));
        assertFalse(userPrompt.contains("\"personality\""));
        assertFalse(userPrompt.contains("\"activeReflex\""));
        assertFalse(userPrompt.contains("\"recentChatSnippet\""));

        JsonObject batchSchema = AiBehaviorPromptBuilder.buildBatchDecisionResponseSchema();
        assertEquals("OBJECT", batchSchema.get("type").getAsString());
        JsonObject itemProps = batchSchema.getAsJsonObject("properties")
                .getAsJsonObject("decisions")
                .getAsJsonObject("items")
                .getAsJsonObject("properties");
        assertEquals(StrategicState.values().length, itemProps.getAsJsonObject("state").getAsJsonArray("enum").size());
        assertTrue(itemProps.has("sequence"));
        assertTrue(itemProps.has("goalType"));
        assertTrue(itemProps.has("blueprintId"));

        JsonObject profileSchema = AiBehaviorPromptBuilder.buildProfileSynthesisResponseSchema();
        assertEquals(9, profileSchema.getAsJsonObject("properties").size());
        assertEquals(9, profileSchema.getAsJsonArray("required").size());
    }

    @Test
    @DisplayName("Batch prompt serializes non-blank memory/goal fields, guides multi-step planning, and schema covers sequence/goalType/blueprintId/BUILD")
    void testSequenceGoalMemoryPromptAndResponseSchema() throws Exception {
        Files.writeString(tempDir.resolve("ai-config.yml"), """
                enabled: true
                planning:
                  enabled: true
                  sequence-min-steps: 3
                  sequence-max-steps: 6
                  sequence-duration-seconds: "45-150"
                  allow-building: true
                """);
        Logger logger = Logger.getLogger("PromptBuilderPlanning-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        AiBehaviorConfig planningConfig = new AiBehaviorConfig(tempDir.toFile(), logger, null);

        String sysPrompt = AiBehaviorPromptBuilder.buildBatchDecisionSystemPrompt(planningConfig);
        assertTrue(sysPrompt.contains("3-6 step sequences"));
        assertTrue(sysPrompt.contains("45-150s"));
        assertTrue(sysPrompt.contains("BUILD_SHELTER"));
        assertTrue(sysPrompt.contains("tiny_shelter|wooden_cabin|stone_outpost"));
        assertTrue(sysPrompt.contains("recentActionLog"));
        assertTrue(sysPrompt.contains("activeGoalSummary"));
        assertTrue(sysPrompt.contains("BUILD"));

        ContextVector ctx = new ContextVector(1.0, 0.9, 1.0, 0.0, false, ContextVector.HeldItemCategory.TOOL);
        BatchDecisionRequest.BotSnapshot withMemory = new BatchDecisionRequest.BotSnapshot(
                "bot-mem", "BuilderBob", "crafty builder", "relaxed", "hand=IRON_AXE",
                StrategicState.BUILD, ReflexState.NONE, "PERIODIC_REFRESH", ctx,
                "world", 10.0, 64.0, 20.0, "FOREST", "", "",
                "GATHER(oak_log)->ok; BUILD(floor)->ok",
                "BUILD_SHELTER:BUILDING 9/34 (26%) @(10,64,20)"
        );
        BatchDecisionRequest.BotSnapshot blankMemory = new BatchDecisionRequest.BotSnapshot(
                "bot-blank", "ScoutSue", "", "", "",
                StrategicState.IDLE, ReflexState.NONE, "", ctx,
                "world", 0.0, 64.0, 0.0, "PLAINS", "", "",
                "   ", ""
        );
        String userPrompt = AiBehaviorPromptBuilder.buildBatchDecisionUserPrompt(
                new BatchDecisionRequest(ServerBehaviorProfile.coldStartDefault(), 500L, "DAY",
                        List.of(withMemory, blankMemory))
        );
        JsonObject root = JsonParser.parseString(userPrompt).getAsJsonObject();
        JsonArray botsArr = root.getAsJsonArray("bots");
        assertEquals(2, botsArr.size());

        JsonObject bobJson = botsArr.get(0).getAsJsonObject();
        assertEquals("GATHER(oak_log)->ok; BUILD(floor)->ok", bobJson.get("recentActionLog").getAsString());
        assertEquals("BUILD_SHELTER:BUILDING 9/34 (26%) @(10,64,20)", bobJson.get("activeGoalSummary").getAsString());

        JsonObject sueJson = botsArr.get(1).getAsJsonObject();
        assertFalse(sueJson.has("recentActionLog"));
        assertFalse(sueJson.has("activeGoalSummary"));

        JsonObject batchSchema = AiBehaviorPromptBuilder.buildBatchDecisionResponseSchema();
        JsonObject itemProps = batchSchema.getAsJsonObject("properties")
                .getAsJsonObject("decisions")
                .getAsJsonObject("items")
                .getAsJsonObject("properties");

        Set<String> stateEnum = new HashSet<>();
        itemProps.getAsJsonObject("state").getAsJsonArray("enum").forEach(e -> stateEnum.add(e.getAsString()));
        assertTrue(stateEnum.contains("BUILD"));

        Set<String> goalEnum = new HashSet<>();
        itemProps.getAsJsonObject("goalType").getAsJsonArray("enum").forEach(e -> goalEnum.add(e.getAsString()));
        assertEquals(GoalType.values().length, goalEnum.size());
        assertTrue(goalEnum.contains("BUILD_SHELTER"));
        assertTrue(goalEnum.contains("BUILD_HOUSE"));

        Set<String> blueprintEnum = new HashSet<>();
        itemProps.getAsJsonObject("blueprintId").getAsJsonArray("enum").forEach(e -> blueprintEnum.add(e.getAsString()));
        assertTrue(blueprintEnum.containsAll(Set.of("tiny_shelter", "wooden_cabin", "stone_outpost")));

        JsonObject sequenceSchema = itemProps.getAsJsonObject("sequence");
        assertEquals("ARRAY", sequenceSchema.get("type").getAsString());
        JsonObject stepProps = sequenceSchema.getAsJsonObject("items").getAsJsonObject("properties");
        assertTrue(stepProps.has("state"));
        assertTrue(stepProps.has("durationTicks"));
        assertTrue(stepProps.has("reason"));
    }

    @Test
    @DisplayName("BatchDecisionResponseSchema eliminates all NUMBER types and uses integer coords, targetCount, and bounded urgency enum")
    void testBatchSchemaHasZeroNumberTypesAndPromptGuidesNewFields() {
        JsonObject batchSchema = AiBehaviorPromptBuilder.buildBatchDecisionResponseSchema();
        assertNoNumberTypesRecursively(batchSchema, "responseSchema");

        JsonObject itemProps = batchSchema.getAsJsonObject("properties")
                .getAsJsonObject("decisions")
                .getAsJsonObject("items")
                .getAsJsonObject("properties");

        for (String coord : List.of("targetX", "targetY", "targetZ")) {
            JsonObject coordSchema = itemProps.getAsJsonObject(coord);
            assertEquals("INTEGER", coordSchema.get("type").getAsString());
            assertTrue(coordSchema.get("nullable").getAsBoolean());
        }
        JsonObject targetCountSchema = itemProps.getAsJsonObject("targetCount");
        assertEquals("INTEGER", targetCountSchema.get("type").getAsString());
        assertTrue(targetCountSchema.get("nullable").getAsBoolean());

        JsonObject urgencySchema = itemProps.getAsJsonObject("urgency");
        assertEquals("STRING", urgencySchema.get("type").getAsString());
        Set<String> urgencyEnum = new HashSet<>();
        urgencySchema.getAsJsonArray("enum").forEach(el -> urgencyEnum.add(el.getAsString()));
        assertEquals(Set.of("LOW", "NORMAL", "HIGH", "CRITICAL"), urgencyEnum);

        JsonObject stepProps = itemProps.getAsJsonObject("sequence")
                .getAsJsonObject("items")
                .getAsJsonObject("properties");
        for (String coord : List.of("targetX", "targetY", "targetZ")) {
            JsonObject stepCoordSchema = stepProps.getAsJsonObject(coord);
            assertEquals("INTEGER", stepCoordSchema.get("type").getAsString());
            assertTrue(stepCoordSchema.get("nullable").getAsBoolean());
        }

        String sysPrompt = AiBehaviorPromptBuilder.buildBatchDecisionSystemPrompt(null);
        assertTrue(sysPrompt.contains("LOW|NORMAL|HIGH|CRITICAL"));
        assertTrue(sysPrompt.contains("targetEntity"));
        assertTrue(sysPrompt.contains("targetCount"));
        assertTrue(sysPrompt.contains("goalType"));
        assertTrue(sysPrompt.contains("integer"));
    }

    private static void assertNoNumberTypesRecursively(JsonElement element, String path) {
        if (element == null || element.isJsonNull()) {
            return;
        }
        if (element.isJsonObject()) {
            JsonObject obj = element.getAsJsonObject();
            if (obj.has("type") && obj.get("type").isJsonPrimitive()) {
                assertNotEquals("NUMBER", obj.get("type").getAsString(),
                        "Found forbidden NUMBER type at " + path);
            }
            for (String key : obj.keySet()) {
                assertNoNumberTypesRecursively(obj.get(key), path + "." + key);
            }
        } else if (element.isJsonArray()) {
            JsonArray arr = element.getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                assertNoNumberTypesRecursively(arr.get(i), path + "[" + i + "]");
            }
        }
    }
}
