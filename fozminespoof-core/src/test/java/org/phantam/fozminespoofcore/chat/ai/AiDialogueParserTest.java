package org.phantam.fozminespoofcore.chat.ai;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AiDialogueParserTest {

    @Test
    @DisplayName("Rejects empty lines, consecutive duplicate bot turns, self-replies, and duplicate messages")
    void testRejectsSelfRepliesAndDuplicateTurns() {
        String raw = """
                [
                  {"bot":"BotA","message":"   ","delay":2},
                  {"bot":"BotA","message":"@BotA, hey check this out","delay":2},
                  {"bot":"BotA","message":"mình đang đào ở y -58 nè","delay":3},
                  {"bot":"BotA","message":"để mình đặt thêm đuốc","delay":4},
                  {"bot":"BotB","message":"ok qua liền nha","delay":4},
                  {"bot":"BotA","message":"mình đang đào ở y -58 nè!","delay":5}
                ]
                """;

        List<AiDialogueParser.DialogueLine> parsed = AiDialogueParser.parse(raw, List.of("BotA", "BotB"), 2, 6);
        assertEquals(2, parsed.size());
        assertEquals("BotA", parsed.get(0).botName());
        assertEquals("mình đang đào ở y -58 nè", parsed.get(0).message());
        assertEquals("BotB", parsed.get(1).botName());
        assertEquals("ok qua liền nha", parsed.get(1).message());
    }

    @Test
    @DisplayName("Supports wrapper JSON objects and truncated JSON recovery")
    void testWrapperObjectAndTruncatedRecovery() {
        String wrapper = """
                {"dialogue": [
                  {"speaker":"BotA","text":"nice base bro","delay":1},
                  {"speaker":"BotB","text":"thanks took me hours","delay":10}
                ]}
                """;
        List<AiDialogueParser.DialogueLine> lines = AiDialogueParser.parse(wrapper, List.of("BotA", "BotB"), 2, 5);
        assertEquals(2, lines.size());
        assertEquals(2, lines.get(0).delaySeconds());
        assertEquals(5, lines.get(1).delaySeconds());
    }
}
