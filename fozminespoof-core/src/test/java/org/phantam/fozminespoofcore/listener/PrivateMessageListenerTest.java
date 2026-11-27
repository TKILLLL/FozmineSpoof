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
    @DisplayName("rewriteCommandTarget: rewrites /msg @FozmineBot hi to /msg FozmineBot hi")
    void testRewriteCommandTarget() {
        assertEquals("/msg FozmineBot hi there",
                PrivateMessageListener.rewriteCommandTarget("/msg @FozmineBot hi there", "@FozmineBot", "FozmineBot"));
    }

    @Test
    @DisplayName("formatOutgoingPm: colorizes template without expanding payload color codes or placeholders")
    void testFormatOutgoingPm() {
        String formatted = PrivateMessageListener.formatOutgoingPm("&7[me -> {bot}] &f{message}", "FozmineBot", "&chi {bot}");
        assertTrue(formatted.contains("FozmineBot"));
        assertTrue(formatted.contains("&chi {bot}"));
    }

    @Test
    @DisplayName("onPlayerCommand: routes help-bot and player-bot PMs to AiChatProcessor with accurate flags")
    void testOnPlayerCommandRoutesToProcessor() {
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
        assertEquals("/msg FozmineBot sao mua rank", helpPm.getMessage());
        verify(processor).processPlayerToAiChatAsync(sender, helpBot, "sao mua rank", true, true);

        PlayerCommandPreprocessEvent botPm = new PlayerCommandPreprocessEvent(sender, "/tell AirSteve đi mine chung k", new HashSet<>());
        listener.onPlayerCommand(botPm);
        verify(processor).processPlayerToAiChatAsync(sender, airSteve, "đi mine chung k", false, true);
    }
}
