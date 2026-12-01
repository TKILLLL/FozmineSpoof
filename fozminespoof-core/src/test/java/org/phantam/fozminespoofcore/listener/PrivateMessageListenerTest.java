package org.phantam.fozminespoofcore.listener;

import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.chat.ai.AiChatProcessor;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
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

    @Test
    @DisplayName("reply commands (/r, /reply, /er, /ereply): route to tracked partner, rewrite in normal mode, format in custom mode, pass through without partner, and clear on quit")
    void testReplyCommandsAndQuitCleanup() {
        FozmineSpoofCore plugin = mock(FozmineSpoofCore.class);
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("PrivateMessageListenerTest-reply"));

        FakePlayerManager fpm = mock(FakePlayerManager.class);
        when(plugin.getFakePlayerManager()).thenReturn(fpm);

        AiConfig aiConfig = mock(AiConfig.class);
        when(aiConfig.isEnabled()).thenReturn(true);
        when(aiConfig.isAiHelpEnabled()).thenReturn(true);
        when(aiConfig.getAiHelpBotName()).thenReturn("FozmineBot");
        when(aiConfig.getAiHelpTagPrefix()).thenReturn("@");
        when(aiConfig.isPlayerToAiEnabled()).thenReturn(true);
        when(aiConfig.getChatFormatMethod()).thenReturn("normal");
        when(aiConfig.getPmOutgoingFormat()).thenReturn("&7[me -> {bot}] &f{message}");

        UUID senderUuid = UUID.randomUUID();
        Player sender = mock(Player.class);
        when(sender.getUniqueId()).thenReturn(senderUuid);
        when(sender.getName()).thenReturn("T_KILL");
        when(sender.hasMetadata("NPC")).thenReturn(false);

        Player scar = mock(Player.class);
        when(scar.getName()).thenReturn("Scar");
        when(scar.isOnline()).thenReturn(true);
        when(fpm.getOnlineBotEntity("Scar")).thenReturn(scar);
        when(fpm.isBotOnline("Scar")).thenReturn(true);

        AiChatProcessor processor = mock(AiChatProcessor.class);
        PrivateMessageListener listener = new PrivateMessageListener(plugin, aiConfig, processor);

        // 1. No partner yet -> /r passes through untouched for real-player-to-real-player whispers
        PlayerCommandPreprocessEvent noPartnerReply = new PlayerCommandPreprocessEvent(sender, "/r hey real player", new HashSet<>());
        listener.onPlayerCommand(noPartnerReply);
        assertFalse(noPartnerReply.isCancelled());
        assertEquals("/r hey real player", noPartnerReply.getMessage());
        verifyNoInteractions(processor);

        // 2. Direct PM to Scar records partner, then /r, /reply, /er, /ereply rewrite to /msg Scar ... in normal mode
        PlayerCommandPreprocessEvent initialPm = new PlayerCommandPreprocessEvent(sender, "/tell Scar hello", new HashSet<>());
        listener.onPlayerCommand(initialPm);
        verify(processor).processPlayerToAiChatAsync(sender, scar, "hello", false, true);

        for (String cmd : List.of("/r how are you", "/reply still mining?", "/essentials:er got diamonds", "/ereply nice")) {
            PlayerCommandPreprocessEvent replyEvent = new PlayerCommandPreprocessEvent(sender, cmd, new HashSet<>());
            listener.onPlayerCommand(replyEvent);
            assertFalse(replyEvent.isCancelled(), "Normal mode must not cancel " + cmd);
            String expectedPayload = cmd.substring(cmd.indexOf(' ') + 1);
            assertEquals("/msg Scar " + expectedPayload, replyEvent.getMessage());
            verify(processor).processPlayerToAiChatAsync(sender, scar, expectedPayload, false, true);
        }

        // 3. Custom mode cancels /r and sends pmOutgoingFormat
        when(aiConfig.getChatFormatMethod()).thenReturn("custom");
        PlayerCommandPreprocessEvent customReply = new PlayerCommandPreprocessEvent(sender, "/r custom reply", new HashSet<>());
        listener.onPlayerCommand(customReply);
        assertTrue(customReply.isCancelled());
        verify(sender).sendMessage(argThat((String msg) -> msg.contains("[me -> Scar]") && msg.contains("custom reply")));
        verify(processor).processPlayerToAiChatAsync(sender, scar, "custom reply", false, true);

        // 4. PlayerQuitEvent cleans up partner so subsequent /r passes through untouched
        listener.onPlayerQuit(new PlayerQuitEvent(sender, "left"));
        when(aiConfig.getChatFormatMethod()).thenReturn("normal");
        PlayerCommandPreprocessEvent afterQuitReply = new PlayerCommandPreprocessEvent(sender, "/r after quit", new HashSet<>());
        listener.onPlayerCommand(afterQuitReply);
        assertFalse(afterQuitReply.isCancelled());
        assertEquals("/r after quit", afterQuitReply.getMessage());
        verify(processor, never()).processPlayerToAiChatAsync(sender, scar, "after quit", false, true);

        // 5. External recordPmPartner (e.g. from AiChatProcessor callback) enables /r
        listener.recordPmPartner(senderUuid, "Scar");
        PlayerCommandPreprocessEvent callbackReply = new PlayerCommandPreprocessEvent(sender, "/r from callback", new HashSet<>());
        listener.onPlayerCommand(callbackReply);
        assertEquals("/msg Scar from callback", callbackReply.getMessage());
        verify(processor).processPlayerToAiChatAsync(sender, scar, "from callback", false, true);
    }

    @Test
    @DisplayName("@AnyBot stripping, unique >=2-char prefix resolution, selector protection, and wildcard /msg * tracing")
    void testAnyBotAtPrefixUniquePrefixAndWildcardSafety() {
        // 4-arg resolveTargetName strips @ for any known online bot, never strips vanilla selectors
        assertEquals("AnyBot", PrivateMessageListener.resolveTargetName("@AnyBot", "FozmineBot", "@", "AnyBot"::equalsIgnoreCase));
        assertEquals("AnyBot", PrivateMessageListener.resolveTargetName("!AnyBot", "FozmineBot", "!", "AnyBot"::equalsIgnoreCase));
        for (String selector : List.of("@a", "@p", "@e", "@r", "@s")) {
            assertEquals(selector, PrivateMessageListener.resolveTargetName(selector, "FozmineBot", "@", name -> true));
        }

        Logger logger = Logger.getLogger("PrivateMessageListenerTest-prefix-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        List<String> logs = new ArrayList<>();
        Handler handler = new Handler() {
            @Override public void publish(LogRecord record) {
                if (record != null && record.getMessage() != null) logs.add(record.getMessage());
            }
            @Override public void flush() {}
            @Override public void close() {}
        };
        logger.addHandler(handler);
        boolean prevDebug = DebugLogger.isDebugEnabled();
        DebugLogger.setDebugEnabled(true);

        try {
            FozmineSpoofCore plugin = mock(FozmineSpoofCore.class);
            when(plugin.isEnabled()).thenReturn(true);
            when(plugin.getLogger()).thenReturn(logger);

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

            Player airSteve = mock(Player.class);
            when(airSteve.getName()).thenReturn("AirSteve");
            when(airSteve.isOnline()).thenReturn(true);
            when(fpm.getOnlineBotEntity("AirSteve")).thenReturn(airSteve);
            when(fpm.isBotOnline("AirSteve")).thenReturn(true);

            Player scarlet = mock(Player.class);
            when(scarlet.getName()).thenReturn("Scarlet");
            when(scarlet.isOnline()).thenReturn(true);
            when(fpm.getOnlineBotEntity("Scarlet")).thenReturn(scarlet);
            when(fpm.isBotOnline("Scarlet")).thenReturn(true);

            FakePlayerData airData = FakePlayerData.builder().name("AirSteve").uuid(UUID.randomUUID()).world("world").build();
            FakePlayerData scarletData = FakePlayerData.builder().name("Scarlet").uuid(UUID.randomUUID()).world("world").build();
            when(fpm.getOnlineBotsData()).thenReturn(List.of(airData, scarletData));

            AiChatProcessor processor = mock(AiChatProcessor.class);
            PrivateMessageListener listener = new PrivateMessageListener(plugin, aiConfig, processor);

            // 1. /msg @AirSteve works for any online bot (not just help bot) and rewrites target
            PlayerCommandPreprocessEvent atAnyBot = new PlayerCommandPreprocessEvent(sender, "/msg @AirSteve yo steve", new HashSet<>());
            listener.onPlayerCommand(atAnyBot);
            assertFalse(atAnyBot.isCancelled());
            assertEquals("/msg AirSteve yo steve", atAnyBot.getMessage());
            verify(processor).processPlayerToAiChatAsync(sender, airSteve, "yo steve", false, true);

            // 2. Unique >= 2-char prefix /msg sc yo resolves to Scarlet and rewrites target
            PlayerCommandPreprocessEvent prefixPm = new PlayerCommandPreprocessEvent(sender, "/msg sc yo scarlet", new HashSet<>());
            listener.onPlayerCommand(prefixPm);
            assertFalse(prefixPm.isCancelled());
            assertEquals("/msg Scarlet yo scarlet", prefixPm.getMessage());
            verify(processor).processPlayerToAiChatAsync(sender, scarlet, "yo scarlet", false, true);

            // 3. Single-char prefix does NOT match
            PlayerCommandPreprocessEvent shortPrefix = new PlayerCommandPreprocessEvent(sender, "/msg s hello", new HashSet<>());
            listener.onPlayerCommand(shortPrefix);
            assertEquals("/msg s hello", shortPrefix.getMessage());

            // 4. Wildcard /msg * hello does not crash, leaves native command untouched, and emits CHAT_PM trace
            PlayerCommandPreprocessEvent wildcardPm = new PlayerCommandPreprocessEvent(sender, "/msg * hello", new HashSet<>());
            listener.onPlayerCommand(wildcardPm);
            assertFalse(wildcardPm.isCancelled());
            assertEquals("/msg * hello", wildcardPm.getMessage());
            assertTrue(logs.stream().anyMatch(m -> m.contains("[AI-CHAT_PM]") && m.contains("wildcard")));

            // 5. Ambiguous prefix (Scar + Scarlet both online) does NOT match either bot
            FakePlayerData scarData = FakePlayerData.builder().name("Scar").uuid(UUID.randomUUID()).world("world").build();
            when(fpm.getOnlineBotsData()).thenReturn(List.of(airData, scarletData, scarData));
            PlayerCommandPreprocessEvent ambiguousPrefix = new PlayerCommandPreprocessEvent(sender, "/msg sc hello", new HashSet<>());
            listener.onPlayerCommand(ambiguousPrefix);
            assertFalse(ambiguousPrefix.isCancelled());
            assertEquals("/msg sc hello", ambiguousPrefix.getMessage());
            verifyNoMoreInteractions(processor);
        } finally {
            DebugLogger.setDebugEnabled(prevDebug);
            logger.removeHandler(handler);
        }
    }
}
