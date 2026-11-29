package org.phantam.fozminespoofcore.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChatConfigTest {

    @Test
    @DisplayName("Parses translation-target auto/fixed/none, fallback-language, and human-paced defaults")
    void testTranslationModesAndDefaults() {
        ChatConfig defaults = new ChatConfig(new YamlConfiguration());
        assertFalse(defaults.isEnabled());
        assertEquals("normal", defaults.getMode());
        assertTrue(defaults.isRecognizedMode());
        assertEquals("auto", defaults.getTranslationTarget());
        assertTrue(defaults.isTranslationAutoMode());
        assertFalse(defaults.isTranslationDisabled());
        assertEquals("en", defaults.getFallbackLanguage());
        assertFalse(defaults.hasExplicitTranslationTarget());

        YamlConfiguration fixed = new YamlConfiguration();
        fixed.set("chat-system.enable", true);
        fixed.set("chat-system.mode", "ai");
        fixed.set("chat-system.translation-target", "vi");
        fixed.set("chat-system.fallback-language", "EN");
        fixed.set("chat-system.interval-minutes", "6-14");
        fixed.set("chat-system.bots-per-interval", "1-2");
        fixed.set("chat-system.delay-between-bots-seconds", "4-9");

        ChatConfig fixedCfg = new ChatConfig(fixed);
        assertTrue(fixedCfg.isEnabled());
        assertTrue(fixedCfg.isAiMode());
        assertEquals("vi", fixedCfg.getTranslationTarget());
        assertEquals("en", fixedCfg.getFallbackLanguage());
        assertFalse(fixedCfg.isTranslationAutoMode());
        assertFalse(fixedCfg.isTranslationDisabled());
        assertTrue(fixedCfg.hasExplicitTranslationTarget());
        assertTrue(fixedCfg.getRandomIntervalTicks() >= 6 * 60 * 20L);
        assertTrue(fixedCfg.getRandomDelayTicks() >= 4 * 20L);

        YamlConfiguration disabled = new YamlConfiguration();
        disabled.set("chat-system.translation-target", "none");
        ChatConfig disabledCfg = new ChatConfig(disabled);
        assertTrue(disabledCfg.isTranslationDisabled());
        assertFalse(disabledCfg.isTranslationAutoMode());
    }
}
