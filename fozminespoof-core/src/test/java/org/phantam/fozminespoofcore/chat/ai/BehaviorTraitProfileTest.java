package org.phantam.fozminespoofcore.chat.ai;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

import java.io.File;
import java.nio.file.Path;
import java.util.Map;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class BehaviorTraitProfileTest {

    @Test
    @DisplayName("fromArchetype: deterministically maps PvP, miner, explorer, casual, and trader archetypes")
    void testDeterministicArchetypeWeights() {
        BehaviorTraitProfile pvp = BehaviorTraitProfile.fromArchetype("pvp duel enthusiast", "writes brisk, punchy one-liners");
        BehaviorTraitProfile pvpRepeat = BehaviorTraitProfile.fromArchetype("pvp duel enthusiast", "writes brisk, punchy one-liners");
        assertEquals(pvp, pvpRepeat);
        assertTrue(pvp.combatWeight() > 1.4, "PvP archetype should boost combat weight");
        assertTrue(pvp.fleeWeight() >= 0.9, "PvP archetype should maintain moderate flee weight");
        assertTrue(pvp.chatFrequencyMultiplier() < 1.0, "Punchy one-liner style should lower chat frequency");

        BehaviorTraitProfile miner = BehaviorTraitProfile.fromArchetype("obsessive diamond hunter", "never uses any capital letters");
        assertTrue(miner.gatherWeight() > 1.4, "Miner archetype should boost gather weight");

        BehaviorTraitProfile explorer = BehaviorTraitProfile.fromArchetype("lost wanderer who forgets coords", "asks occasional casual rhetorical questions");
        assertTrue(explorer.wanderWeight() > 1.5, "Explorer archetype should boost wander weight");
        assertTrue(explorer.socializeWeight() > 1.1, "Explorer archetype should boost socialize weight");
        assertTrue(explorer.chatFrequencyMultiplier() > 1.0, "Rhetorical style should boost chat frequency");

        BehaviorTraitProfile casual = BehaviorTraitProfile.fromArchetype("creeper victim with base damage", "casual");
        assertTrue(casual.wanderWeight() > 1.2);
        assertTrue(casual.fleeWeight() > 1.3);
        assertTrue(casual.socializeWeight() > 1.2);

        BehaviorTraitProfile trader = BehaviorTraitProfile.fromArchetype("traveling merchant", "casual");
        assertTrue(trader.gatherWeight() > 1.1);
        assertTrue(trader.socializeWeight() > 1.4);
    }

    @Test
    @DisplayName("toBehaviorWeightsMap covers every StrategicState and mergedWith combines with AiBehaviorConfig")
    void testToBehaviorWeightsMapAndMergedWith(@TempDir Path tempDir) throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("behavior-weights.combat", 2.0);
        yaml.set("behavior-weights.gather", 1.5);
        yaml.set("behavior-weights.wander", 1.2);
        yaml.set("behavior-weights.socialize", 0.5);
        yaml.set("behavior-weights.flee", 1.0);
        yaml.set("behavior-weights.idle", 0.8);
        File configFile = tempDir.resolve("ai-config.yml").toFile();
        yaml.save(configFile);

        AiBehaviorConfig config = new AiBehaviorConfig(tempDir.toFile(), Logger.getLogger("BehaviorTraitProfileTest"));
        BehaviorTraitProfile base = BehaviorTraitProfile.fromArchetype("obsessive diamond hunter", "casual");
        BehaviorTraitProfile merged = base.mergedWith(config);

        assertEquals(base.combatWeight() * 2.0, merged.combatWeight(), 1e-6);
        assertEquals(base.gatherWeight() * 1.5, merged.gatherWeight(), 1e-6);
        assertEquals(base.wanderWeight() * 1.2, merged.wanderWeight(), 1e-6);
        assertEquals(base.socializeWeight() * 0.5, merged.socializeWeight(), 1e-6);
        assertEquals(base.idleWeight() * 0.8, merged.idleWeight(), 1e-6);
        assertEquals(base, base.mergedWith(null));

        Map<StrategicState, Double> map = merged.toBehaviorWeightsMap();
        assertEquals(StrategicState.values().length, map.size());
        assertEquals(merged.combatWeight(), map.get(StrategicState.ATTACK), 1e-6);
        assertEquals(merged.gatherWeight(), map.get(StrategicState.MINE), 1e-6);
        assertEquals(merged.wanderWeight(), map.get(StrategicState.WANDER), 1e-6);
        assertEquals(merged.socializeWeight(), map.get(StrategicState.CHAT), 1e-6);
        assertEquals(merged.fleeWeight(), map.get(StrategicState.FLEE), 1e-6);
        assertEquals(merged.idleWeight(), map.get(StrategicState.IDLE), 1e-6);
    }

    @Test
    @DisplayName("Sanitizes invalid NaN/negative weights to finite defaults")
    void testInvalidWeightsSanitized() {
        BehaviorTraitProfile profile = new BehaviorTraitProfile(null, null, -5.0, Double.NaN, 1.2, 1.0, 1.0, 1.0, Double.POSITIVE_INFINITY);
        assertEquals("", profile.personality());
        assertEquals("", profile.speakingStyle());
        assertEquals(1.0, profile.combatWeight(), 1e-6);
        assertEquals(1.0, profile.gatherWeight(), 1e-6);
        assertEquals(1.2, profile.wanderWeight(), 1e-6);
        assertEquals(1.0, profile.chatFrequencyMultiplier(), 1e-6);
    }
}
