package org.phantam.fozminespoofcore.listener;

import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.chat.ai.AiChatProcessor;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;

import java.util.HashSet;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Pure-JVM tests for {@link PrivateMessageListener} parsing, formatting, and PM routing.
 */
class PrivateMessageListenerTest {

    @Test
    @DisplayName("parsePmCommand: parses standard, namespaced, and @-prefixed PM commands")
    void testParsePmCommand() {
        var basic = PrivateMessageListener.parsePmCommand("/msg FozmineBot hello there");
        assertNotNull(basic);
        assertEquals("FozmineBot", basic.targetName());
        assertEquals("hello there", basic.message());

        var atPrefixed = PrivateMessageListener.parsePmCommand("/essentials:msg @FozmineBot  how to vote? ");
        assertNotNull(atPrefixed);
        assertEquals("@FozmineBot", atPrefixed.targetName());
        assertEquals("how to vote?", atPrefixed.message());

        var tell = PrivateMessageListener.parsePmCommand("/tell CoOwner hi");
        assertNotNull(tell);
        assertEquals("CoOwner", tell.targetName());
        assertEquals("hi", tell.message());

        var epm = PrivateMessageListener.parsePmCommand("/epm Breezily ee og ranh k");
        assertNotNull(epm);
        assertEquals("Breezily", epm.targetName());
        assertEquals("ee og ranh k", epm.message());

        assertNull(PrivateMessageListener.parsePmCommand("/gamemode creative"));
        assertNull(PrivateMessageListener.parsePmCommand("/msg FozmineBot"));
        assertNull(PrivateMessageListener.parsePmCommand("msg FozmineBot hi"));
    }

    @Test
    @DisplayName("resolveTargetName: strips optional @ or custom prefix for help bot without touching selectors")
    void testResolveTargetName() {
        assertEquals("FozmineBot", PrivateMessageListener.resolveTargetName("@FozmineBot", "FozmineBot", "@"));
        assertEquals("FozmineBot", PrivateMessageListener.resolveTargetName("!FozmineBot", "FozmineBot", "!"));
        assertEquals("FozmineBot", PrivateMessageListener.resolveTargetName("FozmineBot", "FozmineBot", "@"));
        assertEquals("@a", PrivateMessageListener.resolveTargetName("@a", "FozmineBot", "@"));
        assertEquals("CoOwner", PrivateMessageListener.resolveTargetName("CoOwner", "FozmineBot", "@"));
    }

    @Test
    @DisplayName("rewriteCommandTarget: rewrites target after command token without corrupting command name")
    void testRewriteCommandTarget() {
        assertEquals("/msg FozmineBot hi there",
                PrivateMessageListener.rewriteCommandTarget("/msg @FozmineBot hi there", "@FozmineBot", "FozmineBot"));
        assertEquals("/essentials:msg FozmineBot hello",
                PrivateMessageListener.rewriteCommandTarget("/essentials:msg @FozmineBot hello", "@FozmineBot", "FozmineBot"));
        assertEquals("/tell Target hi",
                PrivateMessageListener.rewriteCommandTarget("/tell te hi", "te", "Target"));
    }

    @Test
    @DisplayName("formatOutgoingPm: colorizes template without expanding payload color codes or placeholders")
    void testFormatOutgoingPm() {
        String formatted = PrivateMessageListener.formatOutgoingPm("&7[me -> {bot}] &f{message}", "FozmineBot", "&chi {bot}");
        assertTrue(formatted.contains("FozmineBot"));
        assertTrue(formatted.contains("&chi {bot}"));
    }

    @Test
    @DisplayName("onPlayerCommand (normal mode): does NOT cancel event or send custom outgoing format, rewrites @helpBot, and routes to AiChatProcessor")
    void testOnPlayerCommandNormalModePassesThroughNatively() {
        FozmineSpoofCore plugin = mock(FozmineSpoofCore.class);
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("PrivateMessageListenerTest"));

        FakePlayerManager fpm = mock(FakePlayerManager.class);
        when(plugin.getFakePlayerManager()).thenReturn(fpm);

        AiConfig aiConfig = mock(AiConfig.class);
        when(aiConfig.isEnabled()).thenReturn(true);
        when(aiConfig.isAiHelpEnabled()).thenReturn(true);
        when(aiConfig.getAiHelpBotName()).thenReturn("FozmineBot");
        when(aiConfig.getAiHelpTagPrefix()).thenReturn("@");
        when(aiConfig.isPlayerToAiEnabled()).thenReturn(true);
        when(aiConfig.getChatFormatMethod()).thenReturn("normal");

        Player sender = mock(Player.class);
        when(sender.getUniqueId()).thenReturn(UUID.randomUUID());
        when(sender.getName()).thenReturn("T_KILL");
        when(sender.hasMetadata("NPC")).thenReturn(false);

        Player helpBot = mock(Player.class);
        when(helpBot.getName()).thenReturn("FozmineBot");
        when(helpBot.isOnline()).thenReturn(true);
        when(fpm.getOnlineBotEntity("FozmineBot")).thenReturn(helpBot);
        when(fpm.isBotOnline("FozmineBot")).thenReturn(true);

        Player airSteve = mock(Player.class);
        when(airSteve.getName()).thenReturn("AirSteve");
        when(airSteve.isOnline()).thenReturn(true);
        when(fpm.getOnlineBotEntity("AirSteve")).thenReturn(airSteve);
        when(fpm.isBotOnline("AirSteve")).thenReturn(true);

        AiChatProcessor processor = mock(AiChatProcessor.class);
        PrivateMessageListener listener = new PrivateMessageListener(plugin, aiConfig, processor);

        PlayerCommandPreprocessEvent helpPm = new PlayerCommandPreprocessEvent(sender, "/msg @FozmineBot sao mua rank", new HashSet<>());
        listener.onPlayerCommand(helpPm);
        assertFalse(helpPm.isCancelled(), "Normal mode must NOT cancel PlayerCommandPreprocessEvent");
        assertEquals("/msg FozmineBot sao mua rank", helpPm.getMessage());
        verify(sender, never()).sendMessage(anyString());
        verify(processor).processPlayerToAiChatAsync(sender, helpBot, "sao mua rank", true, true);

        PlayerCommandPreprocessEvent botPm = new PlayerCommandPreprocessEvent(sender, "/tell AirSteve đi mine chung k", new HashSet<>());
        listener.onPlayerCommand(botPm);
        assertFalse(botPm.isCancelled(), "Normal mode must NOT cancel PlayerCommandPreprocessEvent");
        assertEquals("/tell AirSteve đi mine chung k", botPm.getMessage());
        verify(sender, never()).sendMessage(anyString());
        verify(processor).processPlayerToAiChatAsync(sender, airSteve, "đi mine chung k", false, true);
    }

    @Test
    @DisplayName("onPlayerCommand (custom mode): cancels event, sends pmOutgoingFormat, and routes to AiChatProcessor")
    void testOnPlayerCommandCustomModeCancelsAndFormatsOutgoingPm() {
        FozmineSpoofCore plugin = mock(FozmineSpoofCore.class);
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("PrivateMessageListenerTest"));

        FakePlayerManager fpm = mock(FakePlayerManager.class);
        when(plugin.getFakePlayerManager()).thenReturn(fpm);

        AiConfig aiConfig = mock(AiConfig.class);
        when(aiConfig.isEnabled()).thenReturn(true);
        when(aiConfig.isAiHelpEnabled()).thenReturn(true);
        when(aiConfig.getAiHelpBotName()).thenReturn("FozmineBot");
        when(aiConfig.getAiHelpTagPrefix()).thenReturn("@");
        when(aiConfig.isPlayerToAiEnabled()).thenReturn(true);
        when(aiConfig.getChatFormatMethod()).thenReturn("custom");
        when(aiConfig.getPmOutgoingFormat()).thenReturn("&7[me -> {bot}] &f{message}");

        Player sender = mock(Player.class);
        when(sender.getUniqueId()).thenReturn(UUID.randomUUID());
        when(sender.getName()).thenReturn("T_KILL");
        when(sender.hasMetadata("NPC")).thenReturn(false);

        Player helpBot = mock(Player.class);
        when(helpBot.getName()).thenReturn("FozmineBot");
        when(helpBot.isOnline()).thenReturn(true);
        when(fpm.getOnlineBotEntity("FozmineBot")).thenReturn(helpBot);
        when(fpm.isBotOnline("FozmineBot")).thenReturn(true);

        Player airSteve = mock(Player.class);
        when(airSteve.getName()).thenReturn("AirSteve");
        when(airSteve.isOnline()).thenReturn(true);
        when(fpm.getOnlineBotEntity("AirSteve")).thenReturn(airSteve);
        when(fpm.isBotOnline("AirSteve")).thenReturn(true);

        AiChatProcessor processor = mock(AiChatProcessor.class);
        PrivateMessageListener listener = new PrivateMessageListener(plugin, aiConfig, processor);

        PlayerCommandPreprocessEvent botPm = new PlayerCommandPreprocessEvent(sender, "/msg AirSteve hello bot", new HashSet<>());
        listener.onPlayerCommand(botPm);
        assertTrue(botPm.isCancelled(), "Custom mode must cancel PlayerCommandPreprocessEvent");
        verify(sender).sendMessage(argThat((String msg) -> msg.contains("[me -> AirSteve]") && msg.contains("hello bot")));
        verify(processor).processPlayerToAiChatAsync(sender, airSteve, "hello bot", false, true);

        PlayerCommandPreprocessEvent helpPm = new PlayerCommandPreprocessEvent(sender, "/msg @FozmineBot need help", new HashSet<>());
        listener.onPlayerCommand(helpPm);
        assertTrue(helpPm.isCancelled(), "Custom mode must cancel PlayerCommandPreprocessEvent for help bot");
        verify(sender).sendMessage(argThat((String msg) -> msg.contains("[me -> FozmineBot]") && msg.contains("need help")));
        verify(processor).processPlayerToAiChatAsync(sender, helpBot, "need help", true, true);
    }
}
