package org.phantam.fozminespoofcore.ai.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BatchDecisionResponseTest {

    @Test
    @DisplayName("Parses sequence steps, goalType, and blueprintId in camelCase and snake_case")
    void testParseSequenceGoalAndBlueprint() {
        String json = """
                ```json
                {
                  "decisions": [
                    {
                      "botId": "BuilderAlex",
                      "state": "BUILD",
                      "targetX": 12.5,
                      "targetY": 64.0,
                      "targetZ": -8.5,
                      "durationTicks": 200,
                      "urgency": 0.75,
                      "reason": "start tiny shelter",
                      "goalType": "BUILD_SHELTER",
                      "blueprintId": "tiny_shelter",
                      "sequence": [
                        {
                          "state": "GATHER",
                          "targetX": 20.0,
                          "targetY": 64.0,
                          "targetZ": -4.0,
                          "durationTicks": 160,
                          "reason": "gather wood"
                        },
                        {
                          "state": "build",
                          "target_x": 12.5,
                          "target_y": 64.0,
                          "target_z": -8.5,
                          "duration_ticks": 300,
                          "reason": "place shelter blocks"
                        },
                        {
                          "state": "CHAT",
                          "chat_message": "shelter done!",
                          "duration_ticks": 40,
                          "reason": "announce completion"
                        }
                      ]
                    },
                    {
                      "bot_id": "ScoutSteve",
                      "state": "WANDER",
                      "goal_type": "PATROL_AREA",
                      "blueprint_id": "stone_outpost",
                      "duration_ticks": 120,
                      "reason": "patrol perimeter"
                    }
                  ]
                }
                ```
                """;

        BatchDecisionResponse response = BatchDecisionResponse.parseLenient(json);
        assertEquals(2, response.decisions().size());

        BatchDecisionResponse.BotCommand alex = response.decisions().get(0);
        assertEquals("BuilderAlex", alex.botId());
        assertEquals(StrategicState.BUILD, alex.state());
        assertEquals("BUILD_SHELTER", alex.goalType());
        assertEquals("tiny_shelter", alex.blueprintId());
        assertEquals(3, alex.sequence().size());

        BatchDecisionResponse.PlannedStep step0 = alex.sequence().get(0);
        assertEquals(StrategicState.GATHER, step0.state());
        assertEquals(20.0, step0.targetX());
        assertEquals(160, step0.durationTicks());
        assertEquals("gather wood", step0.reason());

        BatchDecisionResponse.PlannedStep step1 = alex.sequence().get(1);
        assertEquals(StrategicState.BUILD, step1.state());
        assertEquals(12.5, step1.targetX());
        assertEquals(64.0, step1.targetY());
        assertEquals(-8.5, step1.targetZ());
        assertEquals(300, step1.durationTicks());

        BatchDecisionResponse.PlannedStep step2 = alex.sequence().get(2);
        assertEquals(StrategicState.CHAT, step2.state());
        assertEquals("shelter done!", step2.chatMessage());

        BatchDecisionResponse.BotCommand steve = response.decisions().get(1);
        assertEquals("ScoutSteve", steve.botId());
        assertEquals("PATROL_AREA", steve.goalType());
        assertEquals("stone_outpost", steve.blueprintId());
        assertTrue(steve.sequence().isEmpty());
    }

    @Test
    @DisplayName("Partial JSON recovery handles truncated responses containing nested sequence objects")
    void testPartialJsonRecoveryWithSequences() {
        String truncated = """
                ```json
                {
                  "decisions": [
                    {
                      "botId": "BotA",
                      "state": "GATHER",
                      "goalType": "BUILD_HOUSE",
                      "blueprintId": "wooden_cabin",
                      "durationTicks": 100,
                      "urgency": 0.6,
                      "reason": "gather logs",
                      "sequence": [
                        {"state": "GATHER", "durationTicks": 120, "reason": "chop oak"},
                        {"state": "BUILD", "durationTicks": 240, "reason": "raise walls"}
                      ]
                    },
                    {
                      "botId": "BotB",
                      "state": "MINE",
                      "sequence": [
                        {"state": "MINE", "durationTicks": 80, "reason": "dig
                """;

        BatchDecisionResponse recovered = BatchDecisionResponse.parseLenient(truncated);
        assertEquals(1, recovered.decisions().size());
        BatchDecisionResponse.BotCommand cmd = recovered.decisions().get(0);
        assertEquals("BotA", cmd.botId());
        assertEquals("BUILD_HOUSE", cmd.goalType());
        assertEquals("wooden_cabin", cmd.blueprintId());
        assertEquals(2, cmd.sequence().size());
        assertEquals(StrategicState.GATHER, cmd.sequence().get(0).state());
        assertEquals(StrategicState.BUILD, cmd.sequence().get(1).state());
    }

    @Test
    @DisplayName("Backwards-compatible 10-arg BotCommand constructors default sequence, goalType, and blueprintId cleanly")
    void testBackwardsCompatibleConstructorsAndPlannedStepValidation() {
        BatchDecisionResponse.BotCommand enumCmd = new BatchDecisionResponse.BotCommand(
                "bot-1",
                StrategicState.WANDER,
                1.0, 64.0, 2.0,
                null,
                null,
                80,
                0.4,
                "roam"
        );
        assertTrue(enumCmd.sequence().isEmpty());
        assertNull(enumCmd.goalType());
        assertNull(enumCmd.blueprintId());

        BatchDecisionResponse.BotCommand strCmd = new BatchDecisionResponse.BotCommand(
                "bot-2",
                "build",
                null, null, null,
                " ",
                " ",
                -5,
                2.0,
                null
        );
        assertEquals(StrategicState.BUILD, strCmd.state());
        assertEquals(0, strCmd.durationTicks());
        assertEquals(1.0, strCmd.urgency(), 1e-6);
        assertNull(strCmd.targetEntity());
        assertNull(strCmd.chatMessage());
        assertEquals("", strCmd.reason());
        assertTrue(strCmd.sequence().isEmpty());
        assertNull(strCmd.goalType());
        assertNull(strCmd.blueprintId());

        BatchDecisionResponse.PlannedStep invalidStep = new BatchDecisionResponse.PlannedStep(
                (StrategicState) null,
                Double.NaN,
                Double.POSITIVE_INFINITY,
                10.0,
                "  ",
                "  ",
                -10,
                null
        );
        assertEquals(StrategicState.IDLE, invalidStep.state());
        assertNull(invalidStep.targetX());
        assertNull(invalidStep.targetY());
        assertEquals(10.0, invalidStep.targetZ());
        assertNull(invalidStep.targetEntity());
        assertNull(invalidStep.chatMessage());
        assertEquals(0, invalidStep.durationTicks());
        assertEquals("", invalidStep.reason());

        BatchDecisionResponse.BotCommand fullCmd = new BatchDecisionResponse.BotCommand(
                "bot-3",
                StrategicState.BUILD,
                null, null, null, null, null,
                100, 0.8, "build",
                List.of(invalidStep),
                "  BUILD_SHELTER ",
                "  "
        );
        assertEquals("BUILD_SHELTER", fullCmd.goalType());
        assertNull(fullCmd.blueprintId());
        assertEquals(1, fullCmd.sequence().size());
    }
}
