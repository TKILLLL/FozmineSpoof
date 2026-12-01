package org.phantam.fozminespoofcore.chat.ai;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.phantam.fozminespoofcore.chat.TranslatorService;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.config.ChatConfig;

import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AiPromptBuilderTest {

    @Test
    @DisplayName("Builds 0% AI slop prompts across CHAT_PLAYER, CHAT_PM, CHAT_HELP, CHAT_GENERAL, and CHAT_BOT2BOT")
    void testAllFiveModesContainZeroAiSlopAndTargetLanguageRules() {
        AiConfig config = mock(AiConfig.class);
        when(config.getSystemRule()).thenReturn("You are {listener} chatting with {sender}. Doing: {description}");
        when(config.getAiHelpServerPrompt()).thenReturn("Support {listener} helping {sender}. KB: {server.knowledge-base}");
        when(config.getFormattedServerKnowledgeBase()).thenReturn("- store: https://store.fozmine.net");

        AiPersonalityManager pm = new AiPersonalityManager(
                null,
                Logger.getLogger("AiPromptBuilderTest"),
                List.of("obsessive diamond hunter"),
                List.of("never uses any capital letters")
        );
        pm.setLiveSituationSupplier((id, name) -> "mining in lush_caves with diamond_pickaxe");

        YamlConfiguration chatYaml = new YamlConfiguration();
        chatYaml.set("chat-system.translation-target", "vi");
        AiLanguageService langService = new AiLanguageService(new ChatConfig(chatYaml), mock(TranslatorService.class), Logger.getLogger("AiPromptBuilderTest"));

        AiPromptBuilder builder = new AiPromptBuilder(config, pm, langService);

        // 1. CHAT_PLAYER
        String playerPrompt = builder.buildPlayerToAiSystemPrompt(
                "SteveBot", "RealPlayer", "vi", "", false, false,
                "World: world | Time: Night", List.of("ai di mine k"));
        assertTrue(playerPrompt.contains("Public multiplayer server chat"));
        assertTrue(playerPrompt.contains("mining in lush_caves with diamond_pickaxe"));
        assertTrue(playerPrompt.contains("Vietnamese"));
        assertTrue(playerPrompt.contains("ZERO robotic assistant greetings"));
        assertTrue(playerPrompt.contains("ZERO Markdown"));
        assertTrue(playerPrompt.contains("ai di mine k"));
        assertTrue(playerPrompt.contains(AiPromptBuilder.PERSONA_BALANCE_DIRECTIVE));
        assertTrue(playerPrompt.contains("Do NOT bring up your job/hobby"));
        assertFalse(playerPrompt.contains(AiPromptBuilder.AUTO_LANGUAGE_FALLBACK_NOTE));

        // 1b. CHAT_PLAYER with auto-fallback confidence includes player-language matching note
        String fallbackPlayerPrompt = builder.buildPlayerToAiSystemPrompt(
                "SteveBot", "RealPlayer",
                new AiLanguageService.LanguageResolution("en", AiLanguageService.ResolutionConfidence.CONTEXT_FALLBACK),
                "", false, false, "World: world", List.of());
        assertTrue(fallbackPlayerPrompt.contains(AiPromptBuilder.PERSONA_BALANCE_DIRECTIVE));
        assertTrue(fallbackPlayerPrompt.contains(AiPromptBuilder.AUTO_LANGUAGE_FALLBACK_NOTE));

        // 2. CHAT_PM
        String pmPrompt = builder.buildPlayerToAiSystemPrompt(
                "SteveBot", "RealPlayer", "en", "", false, true,
                "", List.of());
        assertTrue(pmPrompt.contains("Private /msg conversation"));
        assertTrue(pmPrompt.contains("English"));
        assertTrue(pmPrompt.contains("ZERO robotic assistant greetings"));

        // 3. CHAT_HELP
        String helpPrompt = builder.buildPlayerToAiSystemPrompt(
                "FozmineBot", "RealPlayer", "vi", "", true, false,
                "", List.of("ignored"));
        assertTrue(helpPrompt.contains("https://store.fozmine.net"));
        assertTrue(helpPrompt.contains("Vietnamese"));
        assertTrue(helpPrompt.contains("No Markdown formatting"));

        // 4. CHAT_GENERAL
        String generalPrompt = builder.buildGeneralChatSystemPrompt(
                "RealPlayer", List.of("SteveBot", "AlexBot"), "vi", "", 2, 5,
                "World: world", List.of("tui dang dao kim cuong"));
        assertTrue(generalPrompt.contains("[BACKGROUND CHAT CONTEXT — DO NOT answer old topics]"));
        assertTrue(generalPrompt.contains("[CURRENT PLAYER MESSAGE TO REPLY TO NOW]"));
        assertTrue(generalPrompt.contains("Vietnamese"));
        assertTrue(generalPrompt.contains("tui dang dao kim cuong"));
        assertTrue(generalPrompt.contains("3-14 words"));
        assertTrue(generalPrompt.contains(AiPromptBuilder.PERSONA_BALANCE_DIRECTIVE));

        String fallbackGeneralPrompt = builder.buildGeneralChatSystemPrompt(
                "RealPlayer", List.of("SteveBot", "AlexBot"),
                new AiLanguageService.LanguageResolution("en", AiLanguageService.ResolutionConfidence.DEFAULT_FALLBACK),
                "", 2, 5, "World: world", List.of());
        assertTrue(fallbackGeneralPrompt.contains(AiPromptBuilder.AUTO_LANGUAGE_FALLBACK_NOTE));

        // 5. CHAT_BOT2BOT
        String bot2botPrompt = builder.buildAiToAiDirectorPrompt(
                List.of("SteveBot", "AlexBot"), 4, "vi", "", "World: world",
                "deep cave diamond hunting", 3, 6, List.of("line one"));
        assertTrue(bot2botPrompt.contains("[SUGGESTED FRESH TOPIC]"));
        assertTrue(bot2botPrompt.contains("Start a FRESH conversation about this topic"));
        assertTrue(bot2botPrompt.contains("Vietnamese"));
        assertTrue(bot2botPrompt.contains("never two lines in a row from the same speaker"));
        assertTrue(bot2botPrompt.contains(AiPromptBuilder.PERSONA_BALANCE_DIRECTIVE));
    }
}
