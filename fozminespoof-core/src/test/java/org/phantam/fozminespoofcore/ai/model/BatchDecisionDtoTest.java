package org.phantam.fozminespoofcore.ai.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BatchDecisionDtoTest {

    @Test
    @DisplayName("StrategicState.fromString handles case, hyphens, spaces, and defaults to IDLE")
    void testStrategicStateFromString() {
        assertEquals(StrategicState.MOVE_TO, StrategicState.fromString("move-to"));
        assertEquals(StrategicState.LOOK_AROUND, StrategicState.fromString("  look around "));
        assertEquals(StrategicState.ATTACK, StrategicState.fromString("ATTACK"));
        assertEquals(StrategicState.IDLE, StrategicState.fromString(null));
        assertEquals(StrategicState.IDLE, StrategicState.fromString(""));
        assertEquals(StrategicState.IDLE, StrategicState.fromString("NOT_A_REAL_STATE"));
    }

    @Test
    @DisplayName("BatchDecisionRequest round-trips via Gson with BotSnapshot and ServerBehaviorProfile")
    void testBatchDecisionRequestRoundTrip() {
        ContextVector ctx = new ContextVector(0.9, 0.8, 0.35, 0.5, 0.0, 0.66);
        BatchDecisionRequest.BotSnapshot snapshot = new BatchDecisionRequest.BotSnapshot(
                "bot-1",
                StrategicState.WANDER,
                ReflexState.NONE,
                "PERIODIC_REFRESH",
                ctx,
                "world",
                120.5,
                64.0,
                -42.25,
                "PLAINS",
                "Zombie",
                "anyone want to mine?"
        );
        BatchDecisionRequest request = new BatchDecisionRequest(
                ServerBehaviorProfile.coldStartDefault(),
                4200L,
                "DAY",
                List.of(snapshot)
        );

        String json = request.toJson();
        BatchDecisionRequest decoded = BatchDecisionRequest.fromJson(json);

        assertEquals(4200L, decoded.serverTick());
        assertEquals("DAY", decoded.worldTimePhase());
        assertEquals(1, decoded.bots().size());
        assertEquals("bot-1", decoded.bots().get(0).botId());
        assertEquals(StrategicState.WANDER, decoded.bots().get(0).currentState());
        assertEquals(ReflexState.NONE, decoded.bots().get(0).activeReflex());
        assertEquals(ctx, decoded.bots().get(0).context());
        assertEquals("", decoded.bots().get(0).botName());
    }

    @Test
    @DisplayName("BotSnapshot preserves botName, personality, speakingStyle, and equipmentSummary across Gson round-trip")
    void testBotSnapshotPersonaAndEquipmentRoundTrip() {
        ContextVector ctx = new ContextVector(0.85, 0.75, 0.5, 0.5, 0.0, 0.66);
        BatchDecisionRequest.BotSnapshot snapshot = new BatchDecisionRequest.BotSnapshot(
                "00000000-0000-0000-0000-000000000001",
                "SteveMiner",
                "chill diamond hunter",
                "lowercase casual gamer",
                "hand=IRON_SWORD, offhand=SHIELD, armor=IRON_CHESTPLATE",
                StrategicState.MINE,
                ReflexState.NONE,
                "PERIODIC_REFRESH",
                ctx,
                "survival",
                12.5,
                40.0,
                -18.0,
                "DEEPSLATE_CAVES",
                "Zombie",
                "Player1: any diamonds?"
        );

        BatchDecisionRequest decoded = BatchDecisionRequest.fromJson(
                new BatchDecisionRequest(ServerBehaviorProfile.coldStartDefault(), 100L, "NIGHT", List.of(snapshot)).toJson()
        );
        BatchDecisionRequest.BotSnapshot roundTripped = decoded.bots().get(0);
        assertEquals("SteveMiner", roundTripped.botName());
        assertEquals("chill diamond hunter", roundTripped.personality());
        assertEquals("lowercase casual gamer", roundTripped.speakingStyle());
        assertEquals("hand=IRON_SWORD, offhand=SHIELD, armor=IRON_CHESTPLATE", roundTripped.equipmentSummary());
        assertEquals("", roundTripped.recentActionLog());
        assertEquals("", roundTripped.activeGoalSummary());
    }

    @Test
    @DisplayName("BotSnapshot 18-arg canonical constructor preserves recentActionLog and activeGoalSummary")
    void testBotSnapshotMemoryAndGoalRoundTrip() {
        ContextVector ctx = new ContextVector(0.9, 0.9, 0.5, 0.0, false, ContextVector.HeldItemCategory.TOOL);
        BatchDecisionRequest.BotSnapshot snapshot = new BatchDecisionRequest.BotSnapshot(
                "bot-mem-1",
                "BuilderBob",
                "meticulous cabin builder",
                "short casual",
                "hand=OAK_PLANKS",
                StrategicState.BUILD,
                ReflexState.NONE,
                "SEQUENCE_COMPLETE",
                ctx,
                "world",
                10.0,
                64.0,
                -5.0,
                "FOREST",
                "",
                "",
                "  GATHER(oak_log)->4x; BUILD(shelter)->ok  ",
                "  BUILD_SHELTER:BUILDING 12/32 (38%)  "
        );

        BatchDecisionRequest decoded = BatchDecisionRequest.fromJson(
                new BatchDecisionRequest(ServerBehaviorProfile.coldStartDefault(), 200L, "DAY", List.of(snapshot)).toJson()
        );
        BatchDecisionRequest.BotSnapshot roundTripped = decoded.bots().get(0);
        assertEquals(StrategicState.BUILD, roundTripped.currentState());
        assertEquals("GATHER(oak_log)->4x; BUILD(shelter)->ok", roundTripped.recentActionLog());
        assertEquals("BUILD_SHELTER:BUILDING 12/32 (38%)", roundTripped.activeGoalSummary());
    }

    @Test
    @DisplayName("BatchDecisionResponse.parseLenient handles markdown fences, wrapped object, bare array, and garbage")
    void testParseLenientFormats() {
        String fencedWrapped = """
                Here are the bot decisions:
                ```json
                {
                  "decisions": [
                    {
                      "botId": "AlexBot",
                      "state": "move-to",
                      "targetX": 100.5,
                      "targetY": 64.0,
                      "targetZ": -20.0,
                      "durationTicks": 120,
                      "urgency": 0.85,
                      "reason": "head toward village"
                    },
                    {
                      "botId": "SteveBot",
                      "state": "CHAT",
                      "chatMessage": "brb mining iron",
                      "durationTicks": 40,
                      "urgency": 1.5,
                      "reason": "reply to player"
                    }
                  ]
                }
                ```
                """;

        BatchDecisionResponse wrappedResp = BatchDecisionResponse.parseLenient(fencedWrapped);
        assertEquals(2, wrappedResp.decisions().size());

        BatchDecisionResponse.BotCommand first = wrappedResp.decisions().get(0);
        assertEquals("AlexBot", first.botId());
        assertEquals(StrategicState.MOVE_TO, first.state());
        assertEquals(100.5, first.targetX());
        assertEquals(64.0, first.targetY());
        assertEquals(-20.0, first.targetZ());
        assertEquals(120, first.durationTicks());
        assertEquals(0.85, first.urgency(), 1e-6);

        BatchDecisionResponse.BotCommand second = wrappedResp.decisions().get(1);
        assertEquals("SteveBot", second.botId());
        assertEquals(StrategicState.CHAT, second.state());
        assertNull(second.targetX());
        assertEquals("brb mining iron", second.chatMessage());
        assertEquals(1.0, second.urgency(), 1e-6);

        String bareArray = """
                [
                  {
                    "botId": "MinerBot",
                    "state": "UNKNOWN_ACTION",
                    "durationTicks": -10,
                    "reason": "fallback check"
                  }
                ]
                """;
        BatchDecisionResponse arrayResp = BatchDecisionResponse.parseLenient(bareArray);
        assertEquals(1, arrayResp.decisions().size());
        assertEquals(StrategicState.IDLE, arrayResp.decisions().get(0).state());
        assertEquals(0, arrayResp.decisions().get(0).durationTicks());

        assertTrue(BatchDecisionResponse.parseLenient("not json at all").decisions().isEmpty());
        assertTrue(BatchDecisionResponse.parseLenient("").decisions().isEmpty());
        assertTrue(BatchDecisionResponse.parseLenient(null).decisions().isEmpty());
    }

    @Test
    @DisplayName("BatchDecisionResponse.parseLenient recovers complete decision objects from truncated JSON responses")
    void testParseLenientPartialJsonRecovery() {
        String truncatedWithUnclosedFence = """
                ```json
                {"decisions":[
                  {"botId":"AlexBot","state":"WANDER","durationTicks":80,"urgency":0.5,"reason":"roam plains"},
                  {"botId":"SteveBot","state":"CHAT","chatMessage":"hi } \\"friend\\"","durationTicks":40,"urgency":0.6,"reason":"greet"},
                  {"botId":"MinerBot","state":"MINE","durationTicks":120,"reason":"dig
                """;
        BatchDecisionResponse recovered = BatchDecisionResponse.parseLenient(truncatedWithUnclosedFence);
        assertEquals(2, recovered.decisions().size());
        assertEquals("AlexBot", recovered.decisions().get(0).botId());
        assertEquals(StrategicState.WANDER, recovered.decisions().get(0).state());
        assertEquals("SteveBot", recovered.decisions().get(1).botId());
        assertEquals(StrategicState.CHAT, recovered.decisions().get(1).state());
        assertEquals("hi } \"friend\"", recovered.decisions().get(1).chatMessage());

        String truncatedBareArray = "[{\"botId\":\"b1\",\"state\":\"FLEE\",\"durationTicks\":60},{\"botId\":\"b2\",\"state\":\"AT";
        BatchDecisionResponse bareRecovered = BatchDecisionResponse.parseLenient(truncatedBareArray);
        assertEquals(1, bareRecovered.decisions().size());
        assertEquals("b1", bareRecovered.decisions().get(0).botId());
        assertEquals(StrategicState.FLEE, bareRecovered.decisions().get(0).state());
    }
}
