package org.phantam.fozminespoofcore.ai.model;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ServerBehaviorProfileTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Serializes exact snake_case JSON schema and round-trips via fromJson")
    void testExactJsonSchema() {
        ServerBehaviorProfile profile = new ServerBehaviorProfile(
                "SKYBLOCK",
                0.62,
                0.30,
                16,
                0.75,
                0.42,
                List.of("/is", "/spawn", "/ah"),
                "short casual Vietnamese/English gamer slang",
                450
        );

        String json = profile.toJson();
        JsonObject obj = JsonParser.parseString(json).getAsJsonObject();

        assertTrue(obj.has("detected_gamemode_style"));
        assertTrue(obj.has("sprint_jump_probability"));
        assertTrue(obj.has("retreat_health_threshold"));
        assertTrue(obj.has("eat_food_threshold"));
        assertTrue(obj.has("avg_combat_strafe_intensity"));
        assertTrue(obj.has("idle_look_frequency"));
        assertTrue(obj.has("common_commands"));
        assertTrue(obj.has("chat_tone_summary"));
        assertTrue(obj.has("sample_count"));
        assertEquals(9, obj.size());

        ServerBehaviorProfile parsed = ServerBehaviorProfile.fromJson(json);
        assertEquals(profile, parsed);
    }

    @Test
    @DisplayName("validated() clamps probabilities and eat_food_threshold and sanitizes blanks")
    void testValidationAndClamping() {
        ServerBehaviorProfile dirty = new ServerBehaviorProfile(
                "  ",
                1.8,
                -0.2,
                99,
                Double.NaN,
                Double.POSITIVE_INFINITY,
                List.of("/spawn", "  ", "/spawn", "/home"),
                "",
                -10
        );

        ServerBehaviorProfile clean = dirty.validated();
        assertEquals("SURVIVAL", clean.getDetectedGamemodeStyle());
        assertEquals(1.0, clean.getSprintJumpProbability(), 1e-9);
        assertEquals(0.0, clean.getRetreatHealthThreshold(), 1e-9);
        assertEquals(20, clean.getEatFoodThreshold());
        assertEquals(0.40, clean.getAvgCombatStrafeIntensity(), 1e-9);
        assertEquals(0.30, clean.getIdleLookFrequency(), 1e-9);
        assertEquals(List.of("/spawn", "/home"), clean.getCommonCommands());
        assertFalse(clean.getChatToneSummary().isBlank());
        assertEquals(0, clean.getSampleCount());
    }

    @Test
    @DisplayName("mergeWith smoothly blends metrics and deduplicates commands")
    void testMergeWith() {
        ServerBehaviorProfile base = new ServerBehaviorProfile(
                "SURVIVAL", 0.20, 0.20, 10, 0.30, 0.20,
                List.of("/spawn", "/home"), "chill", 200
        );
        ServerBehaviorProfile incoming = new ServerBehaviorProfile(
                "FACTIONS", 0.80, 0.40, 18, 0.90, 0.60,
                List.of("/f home", "/spawn"), "competitive", 150
        );

        ServerBehaviorProfile merged = base.mergeWith(incoming, 350);

        assertEquals("FACTIONS", merged.getDetectedGamemodeStyle());
        assertEquals(350, merged.getSampleCount());
        assertTrue(merged.getSprintJumpProbability() > 0.20 && merged.getSprintJumpProbability() < 0.80);
        assertTrue(merged.getRetreatHealthThreshold() > 0.20 && merged.getRetreatHealthThreshold() < 0.40);
        assertTrue(merged.getEatFoodThreshold() >= 10 && merged.getEatFoodThreshold() <= 18);
        assertEquals(List.of("/f home", "/spawn", "/home"), merged.getCommonCommands());
    }

    @Test
    @DisplayName("saveAtomically and loadFromFile persist profile cleanly and fall back to coldStartDefault")
    void testAtomicSaveAndLoad() throws Exception {
        Path missing = tempDir.resolve("missing/profile.json");
        assertEquals(ServerBehaviorProfile.coldStartDefault(), ServerBehaviorProfile.loadFromFile(missing));

        Path target = tempDir.resolve("behavior/server-profile.json");
        ServerBehaviorProfile original = new ServerBehaviorProfile(
                "SMP", 0.45, 0.28, 15, 0.55, 0.35,
                List.of("/tpa", "/home"), "friendly survival", 320
        );
        original.saveAtomically(target);

        assertTrue(Files.exists(target));
        assertEquals(original, ServerBehaviorProfile.loadFromFile(target));

        // Corrupt JSON falls back safely
        Files.writeString(target, "{not valid json");
        assertEquals(ServerBehaviorProfile.coldStartDefault(), ServerBehaviorProfile.loadFromFile(target));
    }
}
