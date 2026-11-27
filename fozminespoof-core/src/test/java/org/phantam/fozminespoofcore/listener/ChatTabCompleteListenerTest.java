package org.phantam.fozminespoofcore.listener;

import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.server.TabCompleteEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;

/**
 * Pure-JVM tests for {@link ChatTabCompleteListener}.
 */
class ChatTabCompleteListenerTest {

    @Test
    @DisplayName("findTrailingEmptyPrefixMentionStart: locates standalone bot mention when tagPrefix is empty")
    void testFindTrailingEmptyPrefixMentionStart() {
        assertEquals(0, ChatTabCompleteListener.findTrailingEmptyPrefixMentionStart("FozmineBot ", "FozmineBot"));
        assertEquals(4, ChatTabCompleteListener.findTrailingEmptyPrefixMentionStart("hey FozmineBot sto", "FozmineBot"));
        assertEquals(-1, ChatTabCompleteListener.findTrailingEmptyPrefixMentionStart("myFozmineBot ", "FozmineBot"));
    }

    @Test
    @DisplayName("handlePublicChatTab: suggests knowledge base questions when tagPrefix is empty")
    void testHandlePublicChatTabEmptyPrefix() {
        FozmineSpoofCore plugin = mock(FozmineSpoofCore.class);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("ChatTabCompleteListenerTest"));
        AiConfig aiConfig = mock(AiConfig.class);
        when(aiConfig.getAiHelpServerKnowledgeBase()).thenReturn(Map.of(
                "store", "https://store.example.com",
                "discord", "https://discord.gg/example"
        ));

        ChatTabCompleteListener listener = new ChatTabCompleteListener(plugin);
        TabCompleteEvent event = mock(TabCompleteEvent.class);
        when(event.getCompletions()).thenReturn(List.of());

        listener.handlePublicChatTab(event, "FozmineBot st", "", "FozmineBot", aiConfig);
        verify(event).setCompletions(argThat(list -> list.contains("store") && !list.contains("discord")));
    }

    @Test
    @DisplayName("onPlayerJoin: pushes @FozmineBot via Paper addCustomChatCompletions when AI help is active")
    void testOnPlayerJoinSyncsCustomChatCompletions() {
        FozmineSpoofCore plugin = mock(FozmineSpoofCore.class);
        AiConfig aiConfig = mock(AiConfig.class);
        FakePlayerManager fpm = mock(FakePlayerManager.class);
        when(plugin.getAiConfig()).thenReturn(aiConfig);
        when(plugin.getFakePlayerManager()).thenReturn(fpm);
        when(aiConfig.isEnabled()).thenReturn(true);
        when(aiConfig.isAiHelpEnabled()).thenReturn(true);
        when(aiConfig.getAiHelpBotName()).thenReturn("FozmineBot");
        when(aiConfig.getAiHelpTagPrefix()).thenReturn("@");
        when(fpm.isBotOnline("FozmineBot")).thenReturn(true);

        Player realPlayer = mock(Player.class);
        when(realPlayer.getUniqueId()).thenReturn(UUID.randomUUID());
        when(realPlayer.getName()).thenReturn("T_KILL");
        when(fpm.isBotOnline("T_KILL")).thenReturn(false);

        ChatTabCompleteListener listener = new ChatTabCompleteListener(plugin);
        PlayerJoinEvent joinEvent = mock(PlayerJoinEvent.class);
        when(joinEvent.getPlayer()).thenReturn(realPlayer);

        listener.onPlayerJoin(joinEvent);
        verify(realPlayer).addCustomChatCompletions(argThat((Collection<String> c) -> c.contains("@FozmineBot")));
    }

    @Test
    @DisplayName("normalizeCommandName & mergeCompletions behave deterministically")
    void testCommandNormalizationAndMerge() {
        assertEquals("msg", ChatTabCompleteListener.normalizeCommandName("/essentials:MSG"));
        assertEquals("tell", ChatTabCompleteListener.normalizeCommandName("//tell"));
        assertEquals(List.of("Alpha", "Beta"),
                ChatTabCompleteListener.mergeCompletions(List.of("Alpha"), List.of("alpha", "Beta")));
    }
}
