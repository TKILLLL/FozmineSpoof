package org.phantam.fozminespoofcore.listener;

import org.bukkit.entity.Player;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.chat.BotSelector;
import org.phantam.fozminespoofcore.chat.ai.AiChatProcessor;
import org.phantam.fozminespoofcore.chat.ai.ServerContextTracker;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;

import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Pure-JVM tests for {@link AiChatListener} mention scoring, general broadcast detection,
 * and 4-tier chat routing (@helpBot > direct mention > active session > general open chat).
 */
class AiChatListenerTest {

    @Test
    @DisplayName("isBotMentioned: matches @tag and standalone bot name, rejects emails/URLs/substrings")
    void testIsBotMentionedBoundaries() {
        assertTrue(AiChatListener.isBotMentioned("@FozmineBot hello", "FozmineBot", "@"));
        assertTrue(AiChatListener.isBotMentioned("hey @fozminebot, how do i vote?", "FozmineBot", "@"));
        assertTrue(AiChatListener.isBotMentioned("FozmineBot help please", "FozmineBot", "@"));

        assertFalse(AiChatListener.isBotMentioned("contact foo@FozmineBot.com for help", "FozmineBot", "@"));
        assertFalse(AiChatListener.isBotMentioned("visit https://FozmineBot.net/store", "FozmineBot", "@"));
        assertFalse(AiChatListener.isBotMentioned("myFozmineBot is cool", "FozmineBot", "@"));
        assertFalse(AiChatListener.isBotMentioned("FozmineBot123 hello", "FozmineBot", "@"));
    }

    @Test
    @DisplayName("getMentionScore: exact match returns 1.0 and email/URL returns < 0.8")
    void testGetMentionScoreExactAndBoundaries() {
        assertEquals(1.0, AiChatListener.getMentionScore("hello CoOwner", "CoOwner"), 1e-6);
        assertEquals(1.0, AiChatListener.getMentionScore("@CoOwner wanna mine?", "CoOwner"), 1e-6);
        assertTrue(AiChatListener.getMentionScore("mail admin@CoOwner.com", "CoOwner") < 0.8);
    }

    @Test
    @DisplayName("getMentionScore: fuzzy matching works for bot names containing underscores")
    void testGetMentionScoreUnderscoreBotNames() {
        assertEquals(1.0, AiChatListener.getMentionScore("hey Titan_Plays!", "Titan_Plays"), 1e-6);
        assertTrue(AiChatListener.getMentionScore("hey Titan_Play wanna mine?", "Titan_Plays") >= 0.80,
                "Expected typo Titan_Play to fuzzy-match Titan_Plays");
        assertTrue(AiChatListener.getMentionScore("hey TitanPlays!", "Titan_Plays") >= 0.80,
                "Expected TitanPlays without underscore to match Titan_Plays");
        assertTrue(AiChatListener.getMentionScore("hey titan plays!", "Titan_Plays") >= 0.80,
                "Expected space-separated 'titan plays' to match Titan_Plays");
        assertTrue(AiChatListener.getMentionScore("yo i_Viper_1", "i_Viper_i") >= 0.80,
                "Expected typo i_Viper_1 to fuzzy-match i_Viper_i");
        assertTrue(AiChatListener.getMentionScore("anyone selling diamonds?", "Titan_Plays") < 0.5,
                "Unrelated chat should have low similarity score");
    }

    @Test
    @DisplayName("isGeneralBroadcastMessage: recognizes server-wide addresses while preserving 1-on-1 follow-ups")
    void testIsGeneralBroadcastMessage() {
        assertTrue(AiChatListener.isGeneralBroadcastMessage("hôm nay mọi người thế nào"));
        assertTrue(AiChatListener.isGeneralBroadcastMessage("hey everyone how's it going"));
        assertTrue(AiChatListener.isGeneralBroadcastMessage("ae đi mine chung k"));
        assertTrue(AiChatListener.isGeneralBroadcastMessage("ai biết cách mua rank k"));
        assertTrue(AiChatListener.isGeneralBroadcastMessage("có ai bán diamond không"));
        assertTrue(AiChatListener.isGeneralBroadcastMessage("co ai ban len k"));
        assertTrue(AiChatListener.isGeneralBroadcastMessage("ai co len k"));
        assertTrue(AiChatListener.isGeneralBroadcastMessage("anyone want to trade?"));

        assertFalse(AiChatListener.isGeneralBroadcastMessage("uh ok bro chờ xíu"));
        assertFalse(AiChatListener.isGeneralBroadcastMessage("sao bữa k thấy chơi v"));
        assertFalse(AiChatListener.isGeneralBroadcastMessage("small house near spawn"));
        assertFalse(AiChatListener.isGeneralBroadcastMessage("damn creeper blew up"));
        assertFalse(AiChatListener.isGeneralBroadcastMessage("haha nice"));
    }

    @Test
    @DisplayName("classifyRoute: enforces priority HELP_BOT > DIRECT_MENTION > ACTIVE_SESSION > GENERAL_CHAT")
    void testClassifyRoutePriority() {
        assertEquals(AiChatListener.ChatRoute.HELP_BOT,
                AiChatListener.classifyRoute("@FozmineBot how to claim?", true, "FozmineBot", "@", true, true, true));
        assertEquals(AiChatListener.ChatRoute.DIRECT_MENTION,
                AiChatListener.classifyRoute("này AirSteve sao bữa k thấy chơi v", true, "FozmineBot", "@", true, true, true));
        assertEquals(AiChatListener.ChatRoute.ACTIVE_SESSION,
                AiChatListener.classifyRoute("uh chờ xíu lấy cúp", true, "FozmineBot", "@", false, true, true));
        assertEquals(AiChatListener.ChatRoute.GENERAL_CHAT,
                AiChatListener.classifyRoute("hôm nay mọi người thế nào", true, "FozmineBot", "@", false, true, true));
        assertEquals(AiChatListener.ChatRoute.GENERAL_CHAT,
                AiChatListener.classifyRoute("sao để mua rank", true, "FozmineBot", "@", false, false, true));
        assertEquals(AiChatListener.ChatRoute.NONE,
                AiChatListener.classifyRoute("sao để mua rank", true, "FozmineBot", "@", false, false, false));
    }

    @Test
    @DisplayName("onPlayerChat: records real chat in ServerContextTracker and routes @helpBot, direct mention, active session, and general chat")
    void testOnPlayerChatEndToEndRouting() {
        FozmineSpoofCore plugin = mock(FozmineSpoofCore.class);
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("AiChatListenerTest"));

        AiConfig aiConfig = mock(AiConfig.class);
        when(aiConfig.isEnabled()).thenReturn(true);
        when(aiConfig.isAiHelpEnabled()).thenReturn(true);
        when(aiConfig.getAiHelpBotName()).thenReturn("FozmineBot");
        when(aiConfig.getAiHelpTagPrefix()).thenReturn("@");
        when(aiConfig.isPlayerToAiEnabled()).thenReturn(true);
        when(aiConfig.getNameSimilarityThreshold()).thenReturn(0.80);

        ServerContextTracker tracker = mock(ServerContextTracker.class);
        when(plugin.getServerContextTracker()).thenReturn(tracker);

        FakePlayerManager fpm = mock(FakePlayerManager.class);
        when(plugin.getFakePlayerManager()).thenReturn(fpm);

        Player sender = mock(Player.class);
        UUID senderUuid = UUID.randomUUID();
        when(sender.getUniqueId()).thenReturn(senderUuid);
        when(sender.getName()).thenReturn("T_KILL");
        when(sender.hasMetadata("NPC")).thenReturn(false);
        when(fpm.isBotOnline("T_KILL")).thenReturn(false);

        Player helpBot = mock(Player.class);
        when(helpBot.getName()).thenReturn("FozmineBot");
        when(helpBot.isOnline()).thenReturn(true);
        when(fpm.getOnlineBotEntity("FozmineBot")).thenReturn(helpBot);

        Player airSteve = mock(Player.class);
        when(airSteve.getName()).thenReturn("AirSteve");
        when(airSteve.isOnline()).thenReturn(true);
        when(fpm.getOnlineBotEntity("AirSteve")).thenReturn(airSteve);

        FakePlayerData helpData = mock(FakePlayerData.class);
        when(helpData.getName()).thenReturn("FozmineBot");
        FakePlayerData airSteveData = mock(FakePlayerData.class);
        when(airSteveData.getName()).thenReturn("AirSteve");
        when(fpm.getOnlineBotsData()).thenReturn(List.of(helpData, airSteveData));

        AiChatProcessor processor = mock(AiChatProcessor.class);
        BotSelector selector = mock(BotSelector.class);
        AiChatListener listener = new AiChatListener(plugin, aiConfig, processor, selector);

        // 1. @helpBot query
        listener.onPlayerChat(new AsyncPlayerChatEvent(true, sender, "@FozmineBot làm sao mua rank?", new HashSet<>()));
        verify(tracker).recordChat("T_KILL", false, "@FozmineBot làm sao mua rank?");
        verify(processor).processPlayerToAiChatAsync(sender, helpBot, "@FozmineBot làm sao mua rank?", true, false);

        // 2. Direct mention
        listener.onPlayerChat(new AsyncPlayerChatEvent(true, sender, "này AirSteve sao bữa k thấy chơi v", new HashSet<>()));
        verify(tracker).recordChat("T_KILL", false, "này AirSteve sao bữa k thấy chơi v");
        verify(processor).processPlayerToAiChatAsync(sender, airSteve, "này AirSteve sao bữa k thấy chơi v", false, false);

        // 3. Active session follow-up (non-broadcast)
        when(processor.findActiveSessionBotForPlayer(senderUuid)).thenReturn("AirSteve");
        listener.onPlayerChat(new AsyncPlayerChatEvent(true, sender, "ok chờ xíu lấy cúp", new HashSet<>()));
        verify(processor).processPlayerToAiChatAsync(sender, airSteve, "ok chờ xíu lấy cúp", false, false);

        // 4. Broadcast message bypasses active session -> routes to general open chat
        listener.onPlayerChat(new AsyncPlayerChatEvent(true, sender, "hôm nay mọi người thế nào", new HashSet<>()));
        verify(processor).processGeneralPlayerChatAsync(sender, "hôm nay mọi người thế nào");

        // 5. Open question without active session -> routes to general open chat
        when(processor.findActiveSessionBotForPlayer(senderUuid)).thenReturn(null);
        listener.onPlayerChat(new AsyncPlayerChatEvent(true, sender, "sao để mua rank", new HashSet<>()));
        verify(processor).processGeneralPlayerChatAsync(sender, "sao để mua rank");
    }
}
