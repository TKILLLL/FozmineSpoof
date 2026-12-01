package org.phantam.fozminespoofcore.chat.ai;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.config.ConfigManager;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class ServerContextTrackerTest {

    private MockedStatic<Bukkit> bukkitMock;
    private FozmineSpoofCore plugin;
    private ConfigManager configManager;
    private FakePlayerManager fakePlayerManager;
    private AtomicLong clock;
    private ServerContextTracker tracker;

    @BeforeEach
    void setUp() {
        clock = new AtomicLong(5_000L);
        plugin = mock(FozmineSpoofCore.class);
        configManager = mock(ConfigManager.class);
        fakePlayerManager = mock(FakePlayerManager.class);

        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getConfigManager()).thenReturn(configManager);
        when(plugin.getFakePlayerManager()).thenReturn(fakePlayerManager);
        when(configManager.getBotWorldName()).thenReturn("botworld");

        tracker = new ServerContextTracker(plugin, clock::get);
    }

    @AfterEach
    void tearDown() {
        if (bukkitMock != null) {
            bukkitMock.close();
            bukkitMock = null;
        }
    }

    @Test
    @DisplayName("World time ticks map accurately to Morning, Noon, Afternoon, Sunset, Night, and Midnight")
    void testWorldTimeLabels() {
        assertEquals("Morning", ServerContextTracker.classifyTimeOfDay(0L));
        assertEquals("Morning", ServerContextTracker.classifyTimeOfDay(1_000L));
        assertEquals("Morning", ServerContextTracker.classifyTimeOfDay(23_500L));
        assertEquals("Noon", ServerContextTracker.classifyTimeOfDay(6_000L));
        assertEquals("Afternoon", ServerContextTracker.classifyTimeOfDay(9_500L));
        assertEquals("Sunset", ServerContextTracker.classifyTimeOfDay(12_500L));
        assertEquals("Night", ServerContextTracker.classifyTimeOfDay(14_500L));
        assertEquals("Midnight", ServerContextTracker.classifyTimeOfDay(18_000L));
        assertEquals("Night", ServerContextTracker.classifyTimeOfDay(21_000L));
        assertEquals("Noon", ServerContextTracker.classifyTimeOfDay(30_000L)); // 30000 mod 24000 = 6000

        assertEquals("Clear", ServerContextTracker.classifyWeather(false, false));
        assertEquals("Rain", ServerContextTracker.classifyWeather(true, false));
        assertEquals("Thunder", ServerContextTracker.classifyWeather(true, true));
    }

    @Test
    @DisplayName("refreshServerState samples primary non-bot world, weather, real/bot counts, and start/stop manages 40-tick task")
    void testRefreshServerStateAndTaskLifecycle() {
        World botWorld = mock(World.class);
        when(botWorld.getName()).thenReturn("botworld");
        when(botWorld.getEnvironment()).thenReturn(World.Environment.NORMAL);

        World survivalWorld = mock(World.class);
        when(survivalWorld.getName()).thenReturn("survival");
        when(survivalWorld.getEnvironment()).thenReturn(World.Environment.NORMAL);
        when(survivalWorld.getTime()).thenReturn(12_600L);
        when(survivalWorld.hasStorm()).thenReturn(true);
        when(survivalWorld.isThundering()).thenReturn(false);

        Player realPlayer = mock(Player.class);
        when(realPlayer.getName()).thenReturn("T_KILL");
        when(realPlayer.getUniqueId()).thenReturn(UUID.randomUUID());
        when(realPlayer.getWorld()).thenReturn(survivalWorld);

        Player botPlayer = mock(Player.class);
        when(botPlayer.getName()).thenReturn("Renpet_");
        when(botPlayer.getUniqueId()).thenReturn(UUID.randomUUID());
        when(botPlayer.getWorld()).thenReturn(botWorld);

        FakePlayerData botData = new FakePlayerData.Builder()
                .name("Renpet_")
                .uuid(botPlayer.getUniqueId())
                .world("botworld")
                .active(true)
                .build();

        when(fakePlayerManager.isBotOnline("T_KILL")).thenReturn(false);
        when(fakePlayerManager.isBotOnline("Renpet_")).thenReturn(true);
        when(fakePlayerManager.getOnlineBotsData()).thenReturn(List.of(botData));

        BukkitScheduler bukkitScheduler = mock(BukkitScheduler.class);
        BukkitTask bukkitTask = mock(BukkitTask.class);
        when(bukkitScheduler.runTaskTimer(eq(plugin), any(Runnable.class), eq(1L), eq(40L))).thenReturn(bukkitTask);

        bukkitMock = Mockito.mockStatic(Bukkit.class);
        bukkitMock.when(Bukkit::getScheduler).thenReturn(bukkitScheduler);
        bukkitMock.when(Bukkit::getOnlinePlayers).thenAnswer(inv -> List.of(realPlayer, botPlayer));
        bukkitMock.when(Bukkit::getWorlds).thenReturn(List.of(botWorld, survivalWorld));

        tracker.start();
        verify(bukkitScheduler).runTaskTimer(eq(plugin), any(Runnable.class), eq(1L), eq(40L));

        tracker.refreshServerState();
        ServerContextTracker.ServerContextSnapshot snap = tracker.getSnapshot();
        assertNotNull(snap);
        assertEquals("survival", snap.worldName());
        assertEquals("Sunset", snap.timeOfDayLabel());
        assertEquals("Rain", snap.weatherLabel());
        assertEquals(2, snap.totalOnline());
        assertEquals(1, snap.realPlayerCount());
        assertEquals(List.of("Renpet_"), snap.onlineBotNames());

        tracker.stop();
        verify(bukkitTask).cancel();
    }

    @Test
    @DisplayName("Ring buffers cap recentChat at 12 and recentEvents at 10 with color stripping and 140-char truncation")
    void testRingBufferBoundsColorStrippingAndTruncation() {
        // Record 15 chat messages -> retains strictly last 12
        for (int i = 1; i <= 15; i++) {
            clock.addAndGet(100L);
            tracker.recordChat("Player" + i, false, "Message #" + i);
        }
        ServerContextTracker.ServerContextSnapshot snap = tracker.getSnapshot();
        assertEquals(12, snap.recentChat().size());
        assertEquals("Message #4", snap.recentChat().get(0).message());
        assertEquals("Message #15", snap.recentChat().get(11).message());
        assertThrows(UnsupportedOperationException.class, () -> snap.recentChat().clear());

        // Color stripping (legacy §, Spigot hex §x, stray §, &a, &#RRGGBB) + truncation at 140 chars
        String rawColored = "§aHello §x§f§f§0§0§0§0world § &bfrom &#123456Q&A " + "x".repeat(200);
        tracker.recordChat("§eAdmin", false, rawColored);
        ServerContextTracker.ChatEntry latest = tracker.getSnapshot().recentChat().get(11);
        assertEquals("Admin", latest.sender());
        assertTrue(latest.message().startsWith("Hello world from Q&A "));
        assertFalse(latest.message().contains("§"));
        assertFalse(latest.message().contains("&b"));
        assertFalse(latest.message().contains("&#123456"));
        assertTrue(latest.message().length() <= 140);

        // Record 14 events -> retains strictly last 10
        for (int i = 1; i <= 14; i++) {
            tracker.recordEvent("§aEvent " + i);
        }
        List<String> events = tracker.getSnapshot().recentEvents();
        assertEquals(10, events.size());
        assertEquals("Event 5", events.get(0));
        assertEquals("Event 14", events.get(9));
    }

    @Test
    @DisplayName("Language inference detects vi, zh, es, de, en on real player chat and ignores bot messages")
    void testLanguageInference() {
        assertEquals("", tracker.getSnapshot().inferredLanguage());

        // Bot message must NOT alter inferred language
        tracker.recordChat("Bot1", true, "hôm nay mọi người thế nào");
        assertEquals("", tracker.getSnapshot().inferredLanguage());

        tracker.recordChat("Player1", false, "hôm nay mọi người thế nào");
        assertEquals("vi", tracker.getSnapshot().inferredLanguage());

        // Unaccented Vietnamese
        tracker.recordChat("Player1", false, "sao de mua rank vay");
        assertEquals("vi", tracker.getSnapshot().inferredLanguage());

        // Chinese
        tracker.recordChat("Player2", false, "有人一起挖矿吗");
        assertEquals("zh", tracker.getSnapshot().inferredLanguage());

        // Spanish
        tracker.recordChat("Player3", false, "¡Hola amigo! ¿cómo entro a la tienda?");
        assertEquals("es", tracker.getSnapshot().inferredLanguage());

        // German
        tracker.recordChat("Player4", false, "Hallo digga, wie geht's?");
        assertEquals("de", tracker.getSnapshot().inferredLanguage());

        // English
        tracker.recordChat("Player5", false, "hey everyone how are you doing today");
        assertEquals("en", tracker.getSnapshot().inferredLanguage());

        // Bot chat after real player must NOT overwrite inferred language
        tracker.recordChat("Bot2", true, "xin chào mọi người");
        assertEquals("en", tracker.getSnapshot().inferredLanguage());
    }

    @Test
    @DisplayName("inferLanguage: recognizes unaccented Vietnamese gaming phrases & trailing k/z/v without false-positiving on English")
    void testExpandedUnaccentedVietnameseInference() {
        assertEquals("vi", ServerContextTracker.inferLanguage("co ai ban len k"));
        assertEquals("vi", ServerContextTracker.inferLanguage("ai co len k"));
        assertEquals("vi", ServerContextTracker.inferLanguage("ai mua len k"));
        assertEquals("vi", ServerContextTracker.inferLanguage("owner la ai z"));
        assertEquals("vi", ServerContextTracker.inferLanguage("ee og ranh k"));
        assertEquals("vi", ServerContextTracker.inferLanguage("tui hack dc k"));
        assertEquals("vi", ServerContextTracker.inferLanguage("toi co ban len ne"));
        assertEquals("vi", ServerContextTracker.inferLanguage("khum biet nua"));
        assertEquals("vi", ServerContextTracker.inferLanguage("vcl"));
        assertEquals("vi", ServerContextTracker.inferLanguage("bro oi cho toi hoi"));
        assertEquals("vi", ServerContextTracker.inferLanguage("ong oi shop o dau v"));
        assertEquals("vi", ServerContextTracker.inferLanguage("cai nay la gi"));
        assertEquals("vi", ServerContextTracker.inferLanguage("the nao roi ae"));
        assertEquals("vi", ServerContextTracker.inferLanguage("ban len k"));
        assertEquals("vi", ServerContextTracker.inferLanguage("chao mn nha"));
        assertEquals("vi", ServerContextTracker.inferLanguage("may h reset vay mn"));
        assertEquals("vi", ServerContextTracker.inferLanguage("bi mob tan cong roi"));
        assertEquals("vi", ServerContextTracker.inferLanguage("di dao khoang ko ae"));
        assertEquals("vi", ServerContextTracker.inferLanguage("lag qua di mat"));
        assertEquals("vi", ServerContextTracker.inferLanguage("bro o dau v"));
        assertEquals("vi", ServerContextTracker.inferLanguage("lam gi nua thi lam"));
        assertEquals("vi", ServerContextTracker.inferLanguage("m bi ngu a"));
        assertEquals("vi", ServerContextTracker.inferLanguage("noi tieng viett di"));
        assertEquals("vi", ServerContextTracker.inferLanguage("co ai ko"));
        assertEquals("vi", ServerContextTracker.inferLanguage("lam gi v"));
        assertEquals("vi", ServerContextTracker.inferLanguage("di dau v"));
        assertEquals("vi", ServerContextTracker.inferLanguage("sao vay"));
        assertEquals("vi", ServerContextTracker.inferLanguage("o dau v"));
        assertEquals("vi", ServerContextTracker.inferLanguage("cho hoi"));
        assertEquals("vi", ServerContextTracker.inferLanguage("chao mn"));
        assertEquals("vi", ServerContextTracker.inferLanguage("xin chao"));
        assertEquals("vi", ServerContextTracker.inferLanguage("cam on"));
        assertEquals("vi", ServerContextTracker.inferLanguage("vui qua"));

        // English sentences (including words like "ban", "dang", "dc") must NOT trigger Vietnamese
        assertEquals("en", ServerContextTracker.inferLanguage("hello"));
        assertEquals("en", ServerContextTracker.inferLanguage("nah that good"));
        assertEquals("en", ServerContextTracker.inferLanguage("haha that fun"));
        assertEquals("en", ServerContextTracker.inferLanguage("how to get diamonds"));
        assertNotEquals("vi", ServerContextTracker.inferLanguage("im fine"));
        assertEquals("en", ServerContextTracker.inferLanguage("please ban this hacker"));
        assertEquals("en", ServerContextTracker.inferLanguage("he got a ban from the admin"));
        assertEquals("en", ServerContextTracker.inferLanguage("can anyone help me find diamonds"));
        assertEquals("en", ServerContextTracker.inferLanguage("going to the farm now"));
        assertEquals("en", ServerContextTracker.inferLanguage("dang bro that creeper blew up my house"));
        assertEquals("en", ServerContextTracker.inferLanguage("may I ask where the shop is"));

        // Language-neutral tokens return "" and preserve existing inferred language
        assertEquals("", ServerContextTracker.inferLanguage("haha"));
        assertEquals("", ServerContextTracker.inferLanguage("gg"));
        assertEquals("", ServerContextTracker.inferLanguage("k"));

        tracker.recordChat("T_KILL", false, "co ai ban len k");
        assertEquals("vi", tracker.getSnapshot().inferredLanguage());
        tracker.recordChat("T_KILL", false, "haha");
        assertEquals("vi", tracker.getSnapshot().inferredLanguage());
    }

    @Test
    @DisplayName("detectExplicitLanguageSwitch detects explicit language requests without false positives")
    void testDetectExplicitLanguageSwitch() {
        assertEquals("vi", ServerContextTracker.detectExplicitLanguageSwitch("noi tieng viet"));
        assertEquals("vi", ServerContextTracker.detectExplicitLanguageSwitch("noi tieng viett di"));
        assertEquals("vi", ServerContextTracker.detectExplicitLanguageSwitch("tieng viett"));
        assertEquals("vi", ServerContextTracker.detectExplicitLanguageSwitch("vietnamese"));
        assertEquals("vi", ServerContextTracker.detectExplicitLanguageSwitch("noi tv di"));

        assertEquals("en", ServerContextTracker.detectExplicitLanguageSwitch("speak english"));
        assertEquals("en", ServerContextTracker.detectExplicitLanguageSwitch("tieng anh"));
        assertEquals("en", ServerContextTracker.detectExplicitLanguageSwitch("english please"));

        assertEquals("es", ServerContextTracker.detectExplicitLanguageSwitch("habla espanol"));
        assertEquals("zh", ServerContextTracker.detectExplicitLanguageSwitch("说中文"));
        assertEquals("de", ServerContextTracker.detectExplicitLanguageSwitch("auf deutsch"));

        assertEquals("", ServerContextTracker.detectExplicitLanguageSwitch("m bi ngu a"));
        assertEquals("", ServerContextTracker.detectExplicitLanguageSwitch("hello how are you"));
        assertEquals("", ServerContextTracker.detectExplicitLanguageSwitch("watch tv tonight"));

        tracker.recordChat("T_KILL", false, "hello everyone");
        assertEquals("en", tracker.getSnapshot().inferredLanguage());
        tracker.recordChat("T_KILL", false, "noi tieng viett di");
        assertEquals("vi", tracker.getSnapshot().inferredLanguage());
        tracker.recordChat("T_KILL", false, "speak english");
        assertEquals("en", tracker.getSnapshot().inferredLanguage());
    }

    @Test
    @DisplayName("formatForPrompt produces a compact summary <= 500 chars with world, time, weather, online count, events, and recent chat")
    void testCompactPromptFormatting() {
        for (int i = 1; i <= 10; i++) {
            tracker.recordEvent("Player" + i + " joined the survival server");
        }
        for (int i = 1; i <= 12; i++) {
            tracker.recordChat("Miner" + i, i % 2 == 0, "Exploring deep caves for diamonds and ancient debris #" + i + " " + "abc ".repeat(15));
        }

        ServerContextTracker.ServerContextSnapshot snap = new ServerContextTracker.ServerContextSnapshot(
                clock.get(),
                "survival",
                "Night",
                "Thunder",
                14,
                3,
                List.of("Bot1", "Bot2"),
                tracker.getSnapshot().recentChat(),
                tracker.getSnapshot().recentEvents(),
                "en"
        );

        String formatted = tracker.formatForPrompt(snap);
        assertNotNull(formatted);
        assertTrue(formatted.length() <= 500, "Formatted prompt exceeded 500 chars: " + formatted.length());
        assertTrue(formatted.contains("survival"));
        assertTrue(formatted.contains("Night"));
        assertTrue(formatted.contains("Thunder"));
        assertTrue(formatted.contains("14"));
        assertTrue(formatted.contains("3 real"));
        assertTrue(formatted.contains("Events:"));
        assertTrue(formatted.contains("Recent chat:"));
    }
}
