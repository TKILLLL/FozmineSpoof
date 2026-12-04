package org.phantam.fozminespoofcore.ai.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionRequest;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionResponse;
import org.phantam.fozminespoofcore.ai.model.DecisionApplier;
import org.phantam.fozminespoofcore.ai.model.ProfileProvider;
import org.phantam.fozminespoofcore.ai.model.ReflexState;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;
import org.phantam.fozminespoofcore.ai.model.StrategicState;
import org.phantam.fozminespoofcore.ai.plan.BotGoalPlan;
import org.phantam.fozminespoofcore.ai.plan.BotPlanController;
import org.phantam.fozminespoofcore.ai.plan.GoalType;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit and wire tests for {@link MultiBotAiDispatcher}.
 */
class MultiBotAiDispatcherTest {

    @TempDir
    Path tempDir;

    private final List<World> strongWorldRefs = new ArrayList<>();

    @Test
    @DisplayName("Dirty-flag batching groups multiple bots into ONE HTTP BatchDecisionRequest and delivers to DecisionApplier")
    void testMultiBotBatchingIntoSingleRequest() throws Exception {
        AtomicInteger httpCalls = new AtomicInteger(0);
        AtomicReference<String> capturedUserPayload = new AtomicReference<>();

        UUID bot1Id = UUID.randomUUID();
        UUID bot2Id = UUID.randomUUID();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models/", exchange -> {
            httpCalls.incrementAndGet();
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonObject reqJson = JsonParser.parseString(reqBody).getAsJsonObject();
            String userText = reqJson.getAsJsonArray("contents").get(0).getAsJsonObject()
                    .getAsJsonArray("parts").get(0).getAsJsonObject()
                    .get("text").getAsString();
            capturedUserPayload.set(userText);

            JsonObject respPayload = new JsonObject();
            JsonArray decisions = new JsonArray();

            JsonObject cmd1 = new JsonObject();
            cmd1.addProperty("botId", bot1Id.toString());
            cmd1.addProperty("state", "MINE");
            cmd1.addProperty("durationTicks", 100);
            decisions.add(cmd1);

            JsonObject cmd2 = new JsonObject();
            cmd2.addProperty("botId", bot2Id.toString());
            cmd2.addProperty("state", "CHAT");
            cmd2.addProperty("chatMessage", "hey guys");
            cmd2.addProperty("durationTicks", 40);
            decisions.add(cmd2);

            respPayload.add("decisions", decisions);

            JsonObject geminiResp = new JsonObject();
            JsonArray candidates = new JsonArray();
            JsonObject cand = new JsonObject();
            JsonObject content = new JsonObject();
            JsonArray parts = new JsonArray();
            JsonObject textPart = new JsonObject();
            textPart.addProperty("text", respPayload.toString());
            parts.add(textPart);
            content.add("parts", parts);
            cand.add("content", content);
            candidates.add(cand);
            geminiResp.add("candidates", candidates);

            byte[] out = geminiResp.toString().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();
        int port = server.getAddress().getPort();

        AiBehaviorConfig config = writeConfig("""
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: "AIzaBatchTestKey"
                chat-integration:
                  behavior-chat-chance: 1.0
                dispatcher:
                  enabled: true
                  max-bots-per-batch: 16
                  min-decision-cooldown-ticks: 40
                  periodic-refresh-ticks: 200
                """);
        AiApiClient apiClient = new AiApiClient(
                config, silentLogger(),
                "http://127.0.0.1:" + port + "/openai",
                "http://127.0.0.1:" + port + "/models/"
        );

        Player bot1 = mockBot(bot1Id, "MinerBot", 20.0, 20, Material.IRON_PICKAXE);
        Player bot2 = mockBot(bot2Id, "ChatBot", 18.0, 19, Material.AIR);

        DecisionApplier applier = mock(DecisionApplier.class);
        when(applier.getCurrentStrategicState(any())).thenReturn(StrategicState.IDLE);
        when(applier.getCurrentReflexState(any())).thenReturn(ReflexState.NONE);

        ProfileProvider profileProvider = ServerBehaviorProfile::coldStartDefault;
        AtomicLong tickClock = new AtomicLong(100L);

        MultiBotAiDispatcher dispatcher = new MultiBotAiDispatcher(
                config,
                apiClient,
                profileProvider,
                applier,
                () -> List.of(bot1, bot2),
                () -> "DAY",
                () -> "Steve: anyone mining?",
                Runnable::run,
                tickClock::get,
                silentLogger()
        );

        try {
            dispatcher.markDirty(bot1, "ACTION_COMPLETED");
            dispatcher.markDirty(bot2, "RECENT_CHAT");
            assertEquals(2, dispatcher.getPendingDirtyCount());

            BatchDecisionResponse response = dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS);

            assertEquals(1, httpCalls.get(), "Multiple dirty bots must batch into ONE HTTP request");
            assertEquals(0, dispatcher.getPendingDirtyCount());
            assertEquals(2, response.decisions().size());

            BatchDecisionRequest sentReq = BatchDecisionRequest.fromJson(capturedUserPayload.get());
            assertEquals(2, sentReq.bots().size());

            verify(applier, times(1)).applyStrategicDecision(eq(bot1), argThat(c -> c.state() == StrategicState.MINE));
            verify(applier, times(1)).applyStrategicDecision(eq(bot2), argThat(c -> c.state() == StrategicState.CHAT
                    && "hey guys".equals(c.chatMessage())));
        } finally {
            dispatcher.stop();
            apiClient.shutdown();
            server.stop(0);
        }
    }

    @Test
    @DisplayName("Cooldown enforcement blocks re-dispatch until minDecisionCooldownTicks elapses; dispatchNowAsync bypasses cooldown")
    void testCooldownEnforcementAndBatchCap() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: ""
                dispatcher:
                  enabled: true
                  max-bots-per-batch: 1
                  min-decision-cooldown-ticks: 40
                  periodic-refresh-ticks: 200
                  cold-start-fallback-enabled: true
                """);

        UUID bot1Id = UUID.randomUUID();
        UUID bot2Id = UUID.randomUUID();
        Player bot1 = mockBot(bot1Id, "AlphaBot", 20.0, 20, Material.AIR);
        Player bot2 = mockBot(bot2Id, "BetaBot", 20.0, 20, Material.AIR);

        DecisionApplier applier = mock(DecisionApplier.class);
        when(applier.getCurrentStrategicState(any())).thenReturn(StrategicState.IDLE);
        when(applier.getCurrentReflexState(any())).thenReturn(ReflexState.NONE);

        AtomicLong tickClock = new AtomicLong(100L);
        AiApiClient unconfiguredClient = new AiApiClient(config, silentLogger());

        MultiBotAiDispatcher dispatcher = new MultiBotAiDispatcher(
                config,
                unconfiguredClient,
                ServerBehaviorProfile::coldStartDefault,
                applier,
                () -> List.of(bot1, bot2),
                () -> "DAY",
                () -> "",
                Runnable::run,
                tickClock::get,
                silentLogger()
        );

        try {
            // Mark both dirty; maxBotsPerBatch=1 so only oldest (bot1) flushes first
            dispatcher.markDirty(bot1, "INIT_1");
            tickClock.addAndGet(1L);
            dispatcher.markDirty(bot2, "INIT_2");
            assertEquals(2, dispatcher.getPendingDirtyCount());

            dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS);
            verify(applier, times(1)).applyStrategicDecision(eq(bot1), any());
            verify(applier, never()).applyStrategicDecision(eq(bot2), any());
            assertEquals(1, dispatcher.getPendingDirtyCount());

            // Mark bot1 dirty again immediately -> bot1 is on cooldown, so bot2 gets picked!
            tickClock.addAndGet(5L); // tick 106 (delta 6 < 40)
            dispatcher.markDirty(bot1, "TOO_SOON");
            dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS);
            verify(applier, times(1)).applyStrategicDecision(eq(bot1), any());
            verify(applier, times(1)).applyStrategicDecision(eq(bot2), any());
            assertEquals(1, dispatcher.getPendingDirtyCount(), "bot1 should remain queued during cooldown");

            // Still on cooldown at tick 120 -> neither dispatches
            tickClock.set(120L);
            BatchDecisionResponse emptyResp = dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS);
            assertTrue(emptyResp.decisions().isEmpty());

            // Advance past 40-tick cooldown (tick 145) -> bot1 dispatches
            tickClock.set(145L);
            dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS);
            verify(applier, times(2)).applyStrategicDecision(eq(bot1), any());
            assertEquals(0, dispatcher.getPendingDirtyCount());

            // Manual dispatchNowAsync bypasses cooldown immediately even at tick 146
            tickClock.set(146L);
            BatchDecisionResponse manualResp = dispatcher.dispatchNowAsync().get(5, TimeUnit.SECONDS);
            assertEquals(1, manualResp.decisions().size());
            verify(applier, times(4)).applyStrategicDecision(any(), any());

            // removeBot clears pending dirty state for both bots
            dispatcher.removeBot(bot1Id);
            dispatcher.removeBot(bot2Id);
            assertEquals(0, dispatcher.getPendingDirtyCount());
        } finally {
            dispatcher.stop();
            unconfiguredClient.shutdown();
        }
    }

    @Test
    @DisplayName("Heuristic fallback selects FLEE on ambush/low health and EAT on low food when API is unconfigured")
    void testColdStartHeuristicFallbackDecisions() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: ""
                dispatcher:
                  enabled: true
                  cold-start-fallback-enabled: true
                """);

        UUID lowHpId = UUID.randomUUID();
        UUID hungryId = UUID.randomUUID();
        Player lowHpBot = mockBot(lowHpId, "InjuredBot", 3.0, 20, Material.IRON_SWORD);
        Player hungryBot = mockBot(hungryId, "HungryBot", 20.0, 8, Material.COOKED_BEEF);

        DecisionApplier applier = mock(DecisionApplier.class);
        when(applier.getCurrentStrategicState(any())).thenReturn(StrategicState.WANDER);
        when(applier.getCurrentReflexState(lowHpId)).thenReturn(ReflexState.AMBUSHED);
        when(applier.getCurrentReflexState(hungryId)).thenReturn(ReflexState.NONE);

        AiApiClient unconfiguredClient = new AiApiClient(config, silentLogger());
        MultiBotAiDispatcher dispatcher = new MultiBotAiDispatcher(
                config,
                unconfiguredClient,
                ServerBehaviorProfile::coldStartDefault,
                applier,
                () -> List.of(lowHpBot, hungryBot),
                () -> "NIGHT",
                () -> "",
                Runnable::run,
                () -> 500L,
                silentLogger()
        );

        try {
            dispatcher.markDirty(lowHpBot, "DAMAGED");
            dispatcher.markDirty(hungryBot, "LOW_FOOD");
            dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS);

            ArgumentCaptor<BatchDecisionResponse.BotCommand> lowHpCmd =
                    ArgumentCaptor.forClass(BatchDecisionResponse.BotCommand.class);
            verify(applier).applyStrategicDecision(eq(lowHpBot), lowHpCmd.capture());
            assertEquals(StrategicState.FLEE, lowHpCmd.getValue().state());

            ArgumentCaptor<BatchDecisionResponse.BotCommand> hungryCmd =
                    ArgumentCaptor.forClass(BatchDecisionResponse.BotCommand.class);
            verify(applier).applyStrategicDecision(eq(hungryBot), hungryCmd.capture());
            assertEquals(StrategicState.EAT, hungryCmd.getValue().state());
        } finally {
            dispatcher.stop();
            unconfiguredClient.shutdown();
        }
    }

    @Test
    @DisplayName("Persona provider populates BotSnapshot personality and speakingStyle, and traitWeights modulate heuristic fallback")
    void testPersonaPopulationAndWeightedHeuristicFallback() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: "AIzaPersonaKey"
                behavior-weights:
                  combat: 1.0
                  wander: 1.0
                  idle: 1.0
                dispatcher:
                  enabled: true
                  cold-start-fallback-enabled: true
                """);

        UUID botId = UUID.randomUUID();
        Player bot = mockBot(botId, "KnightBot", 20.0, 20, Material.DIAMOND_SWORD);

        AiApiClient mockClient = mock(AiApiClient.class);
        when(mockClient.isConfigured()).thenReturn(true);
        when(mockClient.isRateLimited()).thenReturn(false);

        AtomicReference<BatchDecisionRequest> capturedRequest = new AtomicReference<>();
        when(mockClient.requestBatchDecisions(any())).thenAnswer(inv -> {
            capturedRequest.set(inv.getArgument(0));
            return CompletableFuture.completedFuture(new BatchDecisionResponse(List.of(
                    new BatchDecisionResponse.BotCommand(
                            botId.toString(), StrategicState.WANDER,
                            null, null, null, null, null, 60, 0.4, "ok")
            )));
        });

        DecisionApplier applier = mock(DecisionApplier.class);
        when(applier.getCurrentStrategicState(any())).thenReturn(StrategicState.IDLE);
        when(applier.getCurrentReflexState(any())).thenReturn(ReflexState.NONE);

        MultiBotAiDispatcher dispatcher = new MultiBotAiDispatcher(
                config,
                mockClient,
                ServerBehaviorProfile::coldStartDefault,
                applier,
                () -> List.of(bot),
                () -> "DAY",
                () -> "",
                Runnable::run,
                () -> 200L,
                silentLogger()
        );
        dispatcher.setPersonaProvider(p -> new MultiBotAiDispatcher.BotPersonaInfo(
                "brave dungeon explorer",
                "uses short uppercase callouts",
                Map.of("wander", 0.0, "combat", 2.0)
        ));

        try {
            dispatcher.markDirty(bot, "INIT");
            dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS);

            BatchDecisionRequest sent = capturedRequest.get();
            assertNotNull(sent);
            assertEquals(1, sent.bots().size());
            BatchDecisionRequest.BotSnapshot snap = sent.bots().get(0);
            assertEquals("KnightBot", snap.botName());
            assertEquals("brave dungeon explorer", snap.personality());
            assertEquals("uses short uppercase callouts", snap.speakingStyle());
            assertTrue(snap.equipmentSummary().contains("DIAMOND_SWORD"));

            // With wander traitWeight=0.0, fallback must never select WANDER
            BatchDecisionResponse fallback = dispatcher.buildHeuristicFallback(
                    sent,
                    Map.of(botId, new MultiBotAiDispatcher.BotPersonaInfo("brave", "short", Map.of("wander", 0.0)))
            );
            assertEquals(1, fallback.decisions().size());
            assertNotEquals(StrategicState.WANDER, fallback.decisions().get(0).state());
        } finally {
            dispatcher.stop();
        }
    }

    @Test
    @DisplayName("Self-talk guard, global/per-bot chat cooldowns, behavior-chat-chance, and chat delegation enforce human-paced chat")
    void testSelfTalkGuardCooldownsAndDelegation() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: "AIzaChatGateKey"
                chat-integration:
                  allow-behavior-chat: true
                  delegate-to-chat-engine: true
                  behavior-chat-chance: 1.0
                  min-global-chat-gap-seconds: 25
                  per-bot-chat-cooldown-seconds: 90
                dispatcher:
                  enabled: true
                  min-decision-cooldown-ticks: 0
                """);

        UUID bot1Id = UUID.randomUUID();
        UUID bot2Id = UUID.randomUUID();
        Player bot1 = mockBot(bot1Id, "MinerSteve", 20.0, 20, Material.IRON_PICKAXE);
        Player bot2 = mockBot(bot2Id, "BuilderAlex", 20.0, 20, Material.OAK_PLANKS);

        AtomicReference<String> recentChat = new AtomicReference<>("RealHuman: anyone seen diamonds?");
        AtomicReference<String> plannedBot1Msg = new AtomicReference<>("hey @MinerSteve nice pick");
        AtomicReference<String> plannedBot2Msg = new AtomicReference<>("check y=-54 for deepslate");
        AtomicLong chatClockMs = new AtomicLong(1_000_000L);
        AtomicLong tickClock = new AtomicLong(100L);

        AiApiClient mockClient = mock(AiApiClient.class);
        when(mockClient.isConfigured()).thenReturn(true);
        when(mockClient.isRateLimited()).thenReturn(false);
        when(mockClient.requestBatchDecisions(any())).thenAnswer(inv -> {
            BatchDecisionRequest req = inv.getArgument(0);
            List<BatchDecisionResponse.BotCommand> cmds = new ArrayList<>();
            for (BatchDecisionRequest.BotSnapshot b : req.bots()) {
                String msg = b.botId().equals(bot1Id.toString()) ? plannedBot1Msg.get() : plannedBot2Msg.get();
                cmds.add(new BatchDecisionResponse.BotCommand(
                        b.botId(), StrategicState.CHAT,
                        null, null, null, null, msg, 40, 0.5, "chat"
                ));
            }
            return CompletableFuture.completedFuture(new BatchDecisionResponse(cmds));
        });

        DecisionApplier applier = mock(DecisionApplier.class);
        when(applier.getCurrentStrategicState(any())).thenReturn(StrategicState.IDLE);
        when(applier.getCurrentReflexState(any())).thenReturn(ReflexState.NONE);

        List<String> delegatedChats = new ArrayList<>();
        AtomicBoolean allowChatEngine = new AtomicBoolean(true);

        MultiBotAiDispatcher dispatcher = new MultiBotAiDispatcher(
                config,
                mockClient,
                ServerBehaviorProfile::coldStartDefault,
                applier,
                () -> List.of(bot1, bot2),
                () -> "DAY",
                recentChat::get,
                Runnable::run,
                tickClock::get,
                chatClockMs::get,
                () -> 0.0,
                null,
                (bot, msg) -> {
                    delegatedChats.add(bot.getName() + ":" + msg);
                    return allowChatEngine.get();
                },
                silentLogger()
        );

        try {
            // Cycle 1: bot1 mentions its own name (@MinerSteve) -> suppressed by self-talk guard!
            // bot2 passes self-talk guard and gets delegated to chatInterceptor (raw chatMessage stripped from applier).
            dispatcher.markDirty(bot1, "TEST_1");
            dispatcher.markDirty(bot2, "TEST_1");
            dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS);

            assertEquals(List.of("BuilderAlex:check y=-54 for deepslate"), delegatedChats);
            verify(applier, times(2)).applyStrategicDecision(any(), argThat(c -> c.chatMessage() == null));

            // Cycle 2 at +10s: global gap (25s) blocks bot1 even with a clean message
            chatClockMs.addAndGet(10_000L);
            tickClock.addAndGet(20L);
            plannedBot1Msg.set("found iron down here");
            dispatcher.markDirty(bot1, "TEST_2");
            dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS);
            assertEquals(1, delegatedChats.size(), "Global chat cooldown must block chat within 25s");

            // Cycle 3 at +30s (total +40s): global gap (25s) elapsed, so bot1 succeeds; bot2 still in 90s per-bot cooldown!
            chatClockMs.addAndGet(30_000L);
            tickClock.addAndGet(20L);
            dispatcher.markDirty(bot1, "TEST_3");
            dispatcher.markDirty(bot2, "TEST_3");
            dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS);
            assertEquals(2, delegatedChats.size());
            assertEquals("MinerSteve:found iron down here", delegatedChats.get(1));

            // Cycle 4 at +30s (total +70s): last chat sender in snippet is MinerSteve -> self-talk guard suppresses MinerSteve!
            chatClockMs.addAndGet(30_000L);
            tickClock.addAndGet(20L);
            recentChat.set("RealHuman: hi | MinerSteve: found iron down here");
            plannedBot1Msg.set("yeah me too");
            dispatcher.markDirty(bot1, "TEST_4");
            dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS);
            assertEquals(2, delegatedChats.size(), "Must suppress reply when last chat sender is bot itself");
        } finally {
            dispatcher.stop();
        }
    }

    @Test
    @DisplayName("allow-behavior-chat=false and behavior-chat-chance gate drop chat quietly")
    void testAllowBehaviorChatFalseAndProbabilityGate() throws Exception {
        AiBehaviorConfig disabledChatConfig = writeConfig("""
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: "AIzaDisabledChatKey"
                chat-integration:
                  allow-behavior-chat: false
                  behavior-chat-chance: 1.0
                dispatcher:
                  enabled: true
                  min-decision-cooldown-ticks: 0
                """);

        UUID botId = UUID.randomUUID();
        Player bot = mockBot(botId, "QuietBot", 20.0, 20, Material.AIR);

        AiApiClient mockClient = mock(AiApiClient.class);
        when(mockClient.isConfigured()).thenReturn(true);
        when(mockClient.isRateLimited()).thenReturn(false);
        when(mockClient.requestBatchDecisions(any())).thenReturn(CompletableFuture.completedFuture(
                new BatchDecisionResponse(List.of(
                        new BatchDecisionResponse.BotCommand(
                                botId.toString(), StrategicState.CHAT,
                                null, null, null, null, "hello world", 40, 0.5, "chat"
                        )
                ))
        ));

        DecisionApplier applier = mock(DecisionApplier.class);
        when(applier.getCurrentStrategicState(any())).thenReturn(StrategicState.IDLE);
        when(applier.getCurrentReflexState(any())).thenReturn(ReflexState.NONE);

        MultiBotAiDispatcher disabledDispatcher = new MultiBotAiDispatcher(
                disabledChatConfig, mockClient, ServerBehaviorProfile::coldStartDefault, applier,
                () -> List.of(bot), () -> "DAY", () -> "", Runnable::run, () -> 10L,
                System::currentTimeMillis, () -> 0.0, null, null, silentLogger()
        );
        try {
            disabledDispatcher.markDirty(bot, "TEST");
            disabledDispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS);
            verify(applier).applyStrategicDecision(eq(bot), argThat(c ->
                    c.state() == StrategicState.IDLE && c.chatMessage() == null));
        } finally {
            disabledDispatcher.stop();
        }

        AiBehaviorConfig chanceConfig = writeConfig("""
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: "AIzaChanceKey"
                chat-integration:
                  allow-behavior-chat: true
                  delegate-to-chat-engine: false
                  behavior-chat-chance: 0.12
                dispatcher:
                  enabled: true
                  min-decision-cooldown-ticks: 0
                """);
        DecisionApplier applier2 = mock(DecisionApplier.class);
        when(applier2.getCurrentStrategicState(any())).thenReturn(StrategicState.IDLE);
        when(applier2.getCurrentReflexState(any())).thenReturn(ReflexState.NONE);
        MultiBotAiDispatcher chanceDispatcher = new MultiBotAiDispatcher(
                chanceConfig, mockClient, ServerBehaviorProfile::coldStartDefault, applier2,
                () -> List.of(bot), () -> "DAY", () -> "", Runnable::run, () -> 10L,
                System::currentTimeMillis, () -> 0.50, null, null, silentLogger()
        );
        try {
            chanceDispatcher.markDirty(bot, "TEST");
            chanceDispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS);
            verify(applier2).applyStrategicDecision(eq(bot), argThat(c ->
                    c.state() == StrategicState.IDLE && c.chatMessage() == null));
        } finally {
            chanceDispatcher.stop();
        }
    }

    @Test
    @DisplayName("Matches incoming BotCommand.botId by case-insensitive botName, UUID, and compact alias")
    void testMatchesCommandsByBotNameUuidAndCompactAlias() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: "AIzaMatchIdsKey"
                dispatcher:
                  enabled: true
                  min-decision-cooldown-ticks: 0
                """);

        UUID bot1Id = UUID.randomUUID();
        UUID bot2Id = UUID.randomUUID();
        UUID bot3Id = UUID.randomUUID();
        Player bot1 = mockBot(bot1Id, "MinerAlex", 20.0, 20, Material.IRON_PICKAXE);
        Player bot2 = mockBot(bot2Id, "FarmerSam", 20.0, 20, Material.WOODEN_HOE);
        Player bot3 = mockBot(bot3Id, "", 20.0, 20, Material.AIR);

        AiApiClient mockClient = mock(AiApiClient.class);
        when(mockClient.isConfigured()).thenReturn(true);
        when(mockClient.isRateLimited()).thenReturn(false);
        when(mockClient.requestBatchDecisions(any())).thenReturn(CompletableFuture.completedFuture(
                new BatchDecisionResponse(List.of(
                        new BatchDecisionResponse.BotCommand("mineralex", StrategicState.MINE, null, null, null, null, null, 80, 0.7, "dig"),
                        new BatchDecisionResponse.BotCommand(bot2Id.toString(), StrategicState.GATHER, null, null, null, null, null, 60, 0.6, "crops"),
                        new BatchDecisionResponse.BotCommand("b3", StrategicState.WANDER, null, null, null, null, null, 50, 0.4, "roam")
                ))
        ));

        DecisionApplier applier = mock(DecisionApplier.class);
        when(applier.getCurrentStrategicState(any())).thenReturn(StrategicState.IDLE);
        when(applier.getCurrentReflexState(any())).thenReturn(ReflexState.NONE);

        AtomicLong tickClock = new AtomicLong(100L);
        MultiBotAiDispatcher dispatcher = new MultiBotAiDispatcher(
                config, mockClient, ServerBehaviorProfile::coldStartDefault, applier,
                () -> List.of(bot1, bot2, bot3), () -> "DAY", () -> "", Runnable::run, tickClock::get, silentLogger()
        );
        try {
            dispatcher.markDirty(bot1, "INIT");
            tickClock.incrementAndGet();
            dispatcher.markDirty(bot2, "INIT");
            tickClock.incrementAndGet();
            dispatcher.markDirty(bot3, "INIT");
            BatchDecisionResponse applied = dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS);

            assertEquals(3, applied.decisions().size());
            verify(applier).applyStrategicDecision(eq(bot1), argThat(c -> c.state() == StrategicState.MINE));
            verify(applier).applyStrategicDecision(eq(bot2), argThat(c -> c.state() == StrategicState.GATHER));
            verify(applier).applyStrategicDecision(eq(bot3), argThat(c -> c.state() == StrategicState.WANDER));
        } finally {
            dispatcher.stop();
        }
    }

    @Test
    @DisplayName("Skips periodic and low-priority LLM requests for bots with pending plan work, but flushes urgent interrupts and includes memory/goal in snapshots")
    void testSkipsBusyPlanBotsUnlessUrgentInterruptAndPopulatesMemory() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: "AIzaPlanSkipKey"
                dispatcher:
                  enabled: true
                  min-decision-cooldown-ticks: 0
                  periodic-refresh-ticks: 50
                planning:
                  enabled: true
                  proactive-autonomy: true
                """);

        UUID busyId = UUID.randomUUID();
        UUID freeId = UUID.randomUUID();
        Player busyBot = mockBot(busyId, "BuilderBot", 20.0, 20, Material.OAK_PLANKS);
        Player freeBot = mockBot(freeId, "IdleBot", 20.0, 20, Material.IRON_PICKAXE);

        BotPlanController planController = new BotPlanController(config);
        planController.enqueueSequence(busyId, List.of(
                new BatchDecisionResponse.PlannedStep(StrategicState.BUILD, 10.0, 64.0, 20.0, null, null, 200, "place walls")
        ), true);
        BotGoalPlan goal = planController.startGoal(busyId, GoalType.BUILD_SHELTER, "tiny_shelter");
        goal.setAnchor("world", 10, 64, 20);
        goal.setPhase(BotGoalPlan.Phase.BUILDING);
        planController.recordActionOutcome(busyId, "GATHER", "oak_log", "ok");

        List<BatchDecisionRequest> capturedRequests = new ArrayList<>();
        AiApiClient mockClient = mock(AiApiClient.class);
        when(mockClient.isConfigured()).thenReturn(true);
        when(mockClient.isRateLimited()).thenReturn(false);
        when(mockClient.requestBatchDecisions(any())).thenAnswer(inv -> {
            BatchDecisionRequest req = inv.getArgument(0);
            capturedRequests.add(req);
            List<BatchDecisionResponse.BotCommand> cmds = req.bots().stream()
                    .map(b -> new BatchDecisionResponse.BotCommand(
                            b.botId(), StrategicState.WANDER, null, null, null, null, null, 60, 0.5, "ok"))
                    .toList();
            return CompletableFuture.completedFuture(new BatchDecisionResponse(cmds));
        });

        DecisionApplier applier = mock(DecisionApplier.class);
        when(applier.getCurrentStrategicState(any())).thenReturn(StrategicState.IDLE);
        when(applier.getCurrentReflexState(any())).thenReturn(ReflexState.NONE);
        when(applier.isActionCompleted(any())).thenReturn(true);

        AtomicLong tickClock = new AtomicLong(100L);
        MultiBotAiDispatcher dispatcher = new MultiBotAiDispatcher(
                config, mockClient, ServerBehaviorProfile::coldStartDefault, applier,
                () -> List.of(busyBot, freeBot), () -> "DAY", () -> "",
                Runnable::run, tickClock::get, silentLogger()
        );
        dispatcher.setPlanController(planController);
        assertSame(planController, dispatcher.getPlanController());

        try {
            // Low-priority dirty trigger + periodic refresh on busyBot must be skipped; only freeBot hits LLM
            dispatcher.markDirty(busyBot, "RECENT_CHAT");
            dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS);
            assertEquals(0, dispatcher.getPendingDirtyCount());
            assertEquals(1, capturedRequests.size());
            assertEquals(1, capturedRequests.get(0).bots().size());
            assertEquals(freeId.toString(), capturedRequests.get(0).bots().get(0).botId());

            // Advance past periodicRefreshTicks: busyBot is STILL skipped while plan has pending work
            tickClock.addAndGet(100L);
            dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS);
            assertEquals(2, capturedRequests.size());
            assertEquals(1, capturedRequests.get(1).bots().size());
            assertEquals(freeId.toString(), capturedRequests.get(1).bots().get(0).botId());

            // Urgent DAMAGED interrupt MUST immediately dispatch busyBot and populate memory + activeGoalSummary
            dispatcher.markDirty(busyBot, "DAMAGED");
            dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS);
            assertEquals(3, capturedRequests.size());
            BatchDecisionRequest urgentReq = capturedRequests.get(2);
            BatchDecisionRequest.BotSnapshot busySnap = urgentReq.bots().stream()
                    .filter(b -> b.botId().equals(busyId.toString()))
                    .findFirst()
                    .orElseThrow();
            assertEquals("DAMAGED", busySnap.triggerReason());
            assertTrue(busySnap.recentActionLog().contains("GATHER(oak_log)->ok"),
                    "Expected recentActionLog in snapshot, got: " + busySnap.recentActionLog());
            assertTrue(busySnap.activeGoalSummary().contains("BUILD_SHELTER:BUILDING"),
                    "Expected activeGoalSummary in snapshot, got: " + busySnap.activeGoalSummary());

            // MANUAL_DISPATCH via dispatchNowAsync also dispatches busyBot
            BatchDecisionResponse manualResp = dispatcher.dispatchNowAsync().get(5, TimeUnit.SECONDS);
            assertEquals(2, manualResp.decisions().size());
        } finally {
            dispatcher.stop();
        }
    }

    @Test
    @DisplayName("Proactive autonomy generates multi-step sequence and BUILD_SHELTER goal for idle bots when unconfigured or API fails")
    void testProactiveAutonomyGeneratesMultiStepSequenceWhenUnconfiguredOrApiFails() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: ""
                behavior-weights:
                  combat: 0.5
                  gather: 2.0
                  wander: 1.0
                dispatcher:
                  enabled: true
                  min-decision-cooldown-ticks: 0
                  cold-start-fallback-enabled: true
                planning:
                  enabled: true
                  proactive-autonomy: true
                  sequence-min-steps: 3
                  sequence-max-steps: 6
                  allow-building: true
                """);

        UUID botId = UUID.randomUUID();
        Player idleBot = mockBot(botId, "AutonomyBot", 20.0, 20, Material.WOODEN_AXE);

        BotPlanController planController = new BotPlanController(config);
        AiApiClient unconfiguredClient = new AiApiClient(config, silentLogger());

        DecisionApplier applier = mock(DecisionApplier.class);
        when(applier.getCurrentStrategicState(botId)).thenReturn(StrategicState.IDLE);
        when(applier.getCurrentReflexState(botId)).thenReturn(ReflexState.NONE);
        when(applier.isActionCompleted(botId)).thenReturn(true);

        AtomicLong tickClock = new AtomicLong(100L);
        MultiBotAiDispatcher dispatcher = new MultiBotAiDispatcher(
                config, unconfiguredClient, ServerBehaviorProfile::coldStartDefault, applier,
                () -> List.of(idleBot), () -> "DAY", () -> "",
                Runnable::run, tickClock::get, silentLogger()
        );
        dispatcher.setPlanController(planController);

        try {
            boolean observedBuildGoal = false;
            for (int cycle = 0; cycle < 3; cycle++) {
                tickClock.addAndGet(10L);
                BatchDecisionResponse resp = dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS);
                assertEquals(1, resp.decisions().size());
                BatchDecisionResponse.BotCommand cmd = resp.decisions().get(0);
                assertTrue(cmd.sequence().size() >= 3 && cmd.sequence().size() <= 6,
                        "Expected 3-6 proactive steps, got: " + cmd.sequence().size());
                assertEquals(cmd.sequence().get(0).state(), cmd.state());
                assertTrue(cmd.durationTicks() > 80, "Expected realistic step duration, got: " + cmd.durationTicks());
                if (cmd.sequence().stream().anyMatch(s -> s.state() == StrategicState.BUILD)) {
                    assertEquals("BUILD_SHELTER", cmd.goalType());
                    assertEquals("tiny_shelter", cmd.blueprintId());
                    observedBuildGoal = true;
                }
            }
            assertTrue(observedBuildGoal, "Expected at least one cycle to trigger BUILD_SHELTER sequence");
            verify(applier, times(3)).applyStrategicDecision(eq(idleBot), any());

            // Also verify proactive sequence kicks in when configured AI client fails / returns null
            AiApiClient failingClient = mock(AiApiClient.class);
            when(failingClient.isConfigured()).thenReturn(true);
            when(failingClient.isRateLimited()).thenReturn(false);
            when(failingClient.requestBatchDecisions(any())).thenReturn(CompletableFuture.completedFuture(null));

            DecisionApplier applier2 = mock(DecisionApplier.class);
            when(applier2.getCurrentStrategicState(botId)).thenReturn(StrategicState.IDLE);
            when(applier2.getCurrentReflexState(botId)).thenReturn(ReflexState.NONE);
            when(applier2.isActionCompleted(botId)).thenReturn(true);

            MultiBotAiDispatcher failingDispatcher = new MultiBotAiDispatcher(
                    config, failingClient, ServerBehaviorProfile::coldStartDefault, applier2,
                    () -> List.of(idleBot), () -> "DAY", () -> "",
                    Runnable::run, tickClock::get, silentLogger()
            );
            failingDispatcher.setPlanController(planController);
            try {
                BatchDecisionResponse apiFailResp = failingDispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS);
                assertEquals(1, apiFailResp.decisions().size());
                assertTrue(apiFailResp.decisions().get(0).sequence().size() >= 3);
            } finally {
                failingDispatcher.stop();
            }
        } finally {
            dispatcher.stop();
            unconfiguredClient.shutdown();
        }
    }

    @Test
    @DisplayName("Filters dead, zero-health, and ineligible bots from collection, batch selection, and main-thread delivery")
    void testDeadAndIneligibleBotsFilteredInSelectionAndDelivery() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: "AIzaDeadFilterKey"
                dispatcher:
                  enabled: true
                  min-decision-cooldown-ticks: 0
                """);

        UUID aliveId = UUID.randomUUID();
        UUID deadFlagId = UUID.randomUUID();
        UUID zeroHpId = UUID.randomUUID();
        UUID ineligibleId = UUID.randomUUID();
        UUID diesInFlightId = UUID.randomUUID();
        UUID throwingHealthId = UUID.randomUUID();

        Player aliveBot = mockBot(aliveId, "AliveBot", 20.0, 20, Material.IRON_SWORD);
        Player deadFlagBot = mockBot(deadFlagId, "DeadFlagBot", 20.0, 20, Material.AIR);
        when(deadFlagBot.isDead()).thenReturn(true);
        Player zeroHpBot = mockBot(zeroHpId, "ZeroHpBot", 0.0, 20, Material.AIR);
        Player ineligibleBot = mockBot(ineligibleId, "RespawnPendingBot", 20.0, 20, Material.AIR);
        Player diesInFlightBot = mockBot(diesInFlightId, "DiesInFlightBot", 20.0, 20, Material.AIR);
        Player throwingHealthBot = mockBot(throwingHealthId, "ThrowingHealthBot", 20.0, 20, Material.AIR);
        when(throwingHealthBot.getHealth()).thenThrow(new IllegalStateException("mock health unavailable"));

        // Verify collectOnlineBotPlayers excludes dead entities
        FakePlayerManager fpm = mock(FakePlayerManager.class);
        FakePlayerData dAlive = mock(FakePlayerData.class);
        when(dAlive.getName()).thenReturn("AliveBot");
        FakePlayerData dDead = mock(FakePlayerData.class);
        when(dDead.getName()).thenReturn("DeadFlagBot");
        when(fpm.getOnlineBotsData()).thenReturn(List.of(dAlive, dDead));
        when(fpm.getOnlineBotEntity("AliveBot")).thenReturn(aliveBot);
        when(fpm.getOnlineBotEntity("DeadFlagBot")).thenReturn(deadFlagBot);
        var collected = MultiBotAiDispatcher.collectOnlineBotPlayers(fpm);
        assertEquals(1, collected.size());
        assertSame(aliveBot, collected.iterator().next());

        CompletableFuture<BatchDecisionResponse> inFlightFuture = new CompletableFuture<>();
        List<BatchDecisionRequest> capturedRequests = new ArrayList<>();
        AiApiClient mockClient = mock(AiApiClient.class);
        when(mockClient.isConfigured()).thenReturn(true);
        when(mockClient.isRateLimited()).thenReturn(false);
        when(mockClient.requestBatchDecisions(any())).thenAnswer(inv -> {
            capturedRequests.add(inv.getArgument(0));
            return inFlightFuture;
        });

        DecisionApplier applier = mock(DecisionApplier.class);
        when(applier.getCurrentStrategicState(any())).thenReturn(StrategicState.IDLE);
        when(applier.getCurrentReflexState(any())).thenReturn(ReflexState.NONE);

        MultiBotAiDispatcher dispatcher = new MultiBotAiDispatcher(
                config, mockClient, ServerBehaviorProfile::coldStartDefault, applier,
                () -> List.of(aliveBot, deadFlagBot, zeroHpBot, ineligibleBot, diesInFlightBot, throwingHealthBot),
                () -> "DAY", () -> "", Runnable::run, () -> 100L, silentLogger()
        );
        dispatcher.setBotEligibilityPredicate(id -> !ineligibleId.equals(id));

        try {
            dispatcher.markDirty(deadFlagBot, "DEAD_CHECK");
            dispatcher.markDirty(zeroHpBot, "ZERO_HP_CHECK");
            dispatcher.markDirty(ineligibleBot, "INELIGIBLE_CHECK");
            dispatcher.markDirty(aliveBot, "ALIVE_CHECK");
            dispatcher.markDirty(diesInFlightBot, "IN_FLIGHT_CHECK");
            dispatcher.markDirty(throwingHealthBot, "THROWING_HEALTH_CHECK");

            CompletableFuture<BatchDecisionResponse> cycleFuture = dispatcher.flushBatchCycle();
            assertEquals(1, capturedRequests.size());
            List<String> sentIds = capturedRequests.get(0).bots().stream()
                    .map(BatchDecisionRequest.BotSnapshot::botId)
                    .toList();
            assertEquals(3, sentIds.size(), "Only alive, eligible bots (plus safe throwing-health mock) must enter batch");
            assertTrue(sentIds.contains(aliveId.toString()));
            assertTrue(sentIds.contains(diesInFlightId.toString()));
            assertTrue(sentIds.contains(throwingHealthId.toString()));
            assertFalse(sentIds.contains(deadFlagId.toString()));
            assertFalse(sentIds.contains(zeroHpId.toString()));
            assertFalse(sentIds.contains(ineligibleId.toString()));

            // Bot dies while LLM request is in flight -> must be skipped at delivery
            when(diesInFlightBot.isDead()).thenReturn(true);
            inFlightFuture.complete(new BatchDecisionResponse(List.of(
                    new BatchDecisionResponse.BotCommand(aliveId.toString(), StrategicState.WANDER, null, null, null, null, null, 60, 0.5, "ok"),
                    new BatchDecisionResponse.BotCommand(diesInFlightId.toString(), StrategicState.MINE, null, null, null, null, null, 60, 0.5, "ok"),
                    new BatchDecisionResponse.BotCommand(throwingHealthId.toString(), StrategicState.LOOK_AROUND, null, null, null, null, null, 40, 0.3, "ok")
            )));

            BatchDecisionResponse applied = cycleFuture.get(5, TimeUnit.SECONDS);
            assertEquals(2, applied.decisions().size());
            verify(applier, times(1)).applyStrategicDecision(eq(aliveBot), any());
            verify(applier, times(1)).applyStrategicDecision(eq(throwingHealthBot), any());
            verify(applier, never()).applyStrategicDecision(eq(diesInFlightBot), any());
        } finally {
            dispatcher.stop();
        }
    }

    @Test
    @DisplayName("Skips stale pre-interrupt response when urgent interrupt occurred after dispatchedTick while bot is in defensive/combat state")
    void testStaleInFlightResponseSkippedAfterUrgentInterrupt() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: "AIzaStaleGuardKey"
                dispatcher:
                  enabled: true
                  min-decision-cooldown-ticks: 0
                """);

        UUID bot1Id = UUID.randomUUID();
        UUID bot2Id = UUID.randomUUID();
        Player bot1 = mockBot(bot1Id, "InterruptedBot", 20.0, 20, Material.IRON_SWORD);
        Player bot2 = mockBot(bot2Id, "SafeBot", 20.0, 20, Material.IRON_PICKAXE);

        CompletableFuture<BatchDecisionResponse> inFlightFuture = new CompletableFuture<>();
        AiApiClient mockClient = mock(AiApiClient.class);
        when(mockClient.isConfigured()).thenReturn(true);
        when(mockClient.isRateLimited()).thenReturn(false);
        when(mockClient.requestBatchDecisions(any())).thenReturn(inFlightFuture);

        DecisionApplier applier = mock(DecisionApplier.class);
        when(applier.getCurrentStrategicState(any())).thenReturn(StrategicState.IDLE);
        when(applier.getCurrentReflexState(any())).thenReturn(ReflexState.NONE);

        List<String> logs = new ArrayList<>();
        DebugLogger.setDebugEnabled(true);
        AtomicLong tickClock = new AtomicLong(100L);
        MultiBotAiDispatcher dispatcher = new MultiBotAiDispatcher(
                config, mockClient, ServerBehaviorProfile::coldStartDefault, applier,
                () -> List.of(bot1, bot2), () -> "DAY", () -> "",
                Runnable::run, tickClock::get, capturingAllLogger("stale-guard", logs)
        );

        try {
            dispatcher.markDirty(bot1, "PERIODIC_REFRESH");
            dispatcher.markDirty(bot2, "PERIODIC_REFRESH");
            CompletableFuture<BatchDecisionResponse> cycleFuture = dispatcher.flushBatchCycle();

            // Advance tick and simulate urgent interrupt on bot1 while HTTP call is still in flight
            tickClock.set(105L);
            dispatcher.markDirty(bot1, "DAMAGED");
            when(applier.getCurrentStrategicState(bot1Id)).thenReturn(StrategicState.FLEE);
            when(applier.getCurrentReflexState(bot1Id)).thenReturn(ReflexState.AMBUSHED);

            // Stale response from dispatchedTick=100 arrives
            tickClock.set(110L);
            inFlightFuture.complete(new BatchDecisionResponse(List.of(
                    new BatchDecisionResponse.BotCommand(bot1Id.toString(), StrategicState.WANDER, null, null, null, null, null, 80, 0.3, "stale wander"),
                    new BatchDecisionResponse.BotCommand(bot2Id.toString(), StrategicState.MINE, null, null, null, null, null, 80, 0.5, "mine")
            )));

            BatchDecisionResponse applied = cycleFuture.get(5, TimeUnit.SECONDS);
            assertEquals(1, applied.decisions().size());
            assertEquals(bot2Id.toString(), applied.decisions().get(0).botId());
            verify(applier, never()).applyStrategicDecision(eq(bot1), any());
            verify(applier, times(1)).applyStrategicDecision(eq(bot2), argThat(c -> c.state() == StrategicState.MINE));
            assertTrue(logs.stream().anyMatch(m -> m.contains("[AI-BEHAVIOR]") && m.contains("Skipped stale decision")),
                    "Expected stale decision trace log, got: " + logs);
        } finally {
            DebugLogger.setDebugEnabled(false);
            dispatcher.stop();
        }
    }

    @Test
    @DisplayName("Throttles repetitive skip debug logs across ticks and logs suppressed count on interval, state change, or clear")
    void testSkipDebugLogThrottling() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: "AIzaThrottleKey"
                dispatcher:
                  enabled: true
                  min-decision-cooldown-ticks: 0
                  periodic-refresh-ticks: 100
                planning:
                  enabled: true
                """);

        UUID bot1Id = UUID.randomUUID();
        UUID bot2Id = UUID.randomUUID();
        Player bot1 = mockBot(bot1Id, "BusyBot1", 20.0, 20, Material.OAK_PLANKS);
        Player bot2 = mockBot(bot2Id, "BusyBot2", 20.0, 20, Material.OAK_PLANKS);

        BotPlanController planController = new BotPlanController(config);
        planController.enqueueSequence(bot1Id, List.of(
                new BatchDecisionResponse.PlannedStep(StrategicState.BUILD, 0.0, 64.0, 0.0, null, null, 200, "build1")
        ), true);

        CompletableFuture<BatchDecisionResponse> heldFuture = new CompletableFuture<>();
        AiApiClient mockClient = mock(AiApiClient.class);
        when(mockClient.isConfigured()).thenReturn(true);
        when(mockClient.isRateLimited()).thenReturn(false);
        when(mockClient.requestBatchDecisions(any())).thenReturn(heldFuture);

        DecisionApplier applier = mock(DecisionApplier.class);
        when(applier.getCurrentStrategicState(any())).thenReturn(StrategicState.IDLE);
        when(applier.getCurrentReflexState(any())).thenReturn(ReflexState.NONE);

        List<String> logs = new ArrayList<>();
        DebugLogger.setDebugEnabled(true);
        AtomicLong tickClock = new AtomicLong(100L);
        MultiBotAiDispatcher dispatcher = new MultiBotAiDispatcher(
                config, mockClient, ServerBehaviorProfile::coldStartDefault, applier,
                () -> List.of(bot1, bot2), () -> "DAY", () -> "",
                Runnable::run, tickClock::get, capturingAllLogger("throttle-test", logs)
        );
        dispatcher.setPlanController(planController);

        try {
            // 1. Test in-flight batch skip throttling across repeated flushes within 300 ticks
            dispatcher.flushBatchCycle(); // starts heldFuture (dispatches bot2)
            assertTrue(dispatcher.isBatchInFlight());

            tickClock.set(110L);
            dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS); // logged
            tickClock.set(120L);
            dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS); // suppressed
            tickClock.set(130L);
            dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS); // suppressed
            tickClock.set(420L); // >= 300 ticks later
            dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS); // logged with suppressed=2

            long inFlightSkipCount = logs.stream()
                    .filter(m -> m.contains("Skipped batch flush because another batch is already in flight"))
                    .count();
            assertEquals(2, inFlightSkipCount, "Expected exactly 2 in-flight skip logs (initial + after 300 ticks): " + logs);
            assertTrue(logs.stream().anyMatch(m -> m.contains("(suppressed=2)")),
                    "Expected suppressed count on interval elapsed: " + logs);

            // Suppress one more, then complete heldFuture -> clear message logs suppressed count
            tickClock.set(430L);
            dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS);
            heldFuture.complete(new BatchDecisionResponse(List.of()));
            assertTrue(logs.stream().anyMatch(m -> m.contains("In-flight batch skip cleared after suppressing 1 repeat log(s)")),
                    "Expected clear log on in-flight completion: " + logs);

            // 2. Test busy-plan skip & batch cycle skip throttling when all bots are busy
            logs.clear();
            planController.enqueueSequence(bot2Id, List.of(
                    new BatchDecisionResponse.PlannedStep(StrategicState.BUILD, 0.0, 64.0, 0.0, null, null, 200, "build2")
            ), true);

            tickClock.set(500L);
            dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS); // logs busy=2 and batch cycle skipped
            tickClock.set(520L);
            dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS); // suppressed
            tickClock.set(540L);
            dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS); // suppressed
            tickClock.set(800L); // +300 ticks -> logs again with suppressed=2
            dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS);

            long busyLogs = logs.stream().filter(m -> m.contains("Skipped 2 busy-plan bot(s)")).count();
            long cycleLogs = logs.stream().filter(m -> m.contains("Batch cycle skipped")).count();
            assertEquals(2, busyLogs, "Expected 2 busy-plan skip logs across 300-tick window: " + logs);
            assertEquals(2, cycleLogs, "Expected 2 batch cycle skip logs across 300-tick window: " + logs);

            // State/count change (bot1 finishes plan -> busy=1) logs immediately without waiting 300 ticks
            planController.pollNextStep(bot1Id);
            tickClock.set(820L);
            dispatcher.flushBatchCycle().get(5, TimeUnit.SECONDS);
            assertTrue(logs.stream().anyMatch(m -> m.contains("Skipped 1 busy-plan bot(s)")),
                    "Expected immediate log on busy-plan count change: " + logs);
        } finally {
            DebugLogger.setDebugEnabled(false);
            dispatcher.stop();
        }
    }

    private AiBehaviorConfig writeConfig(String yaml) throws Exception {
        Files.writeString(tempDir.resolve("ai-behavior.yml"), yaml);
        return new AiBehaviorConfig(tempDir.toFile(), silentLogger(), null);
    }

    private Player mockBot(UUID uuid, String name, double health, int foodLevel, Material mainHand) {
        Player bot = mock(Player.class);
        when(bot.getUniqueId()).thenReturn(uuid);
        when(bot.getName()).thenReturn(name);
        when(bot.isOnline()).thenReturn(true);
        when(bot.getHealth()).thenReturn(health);
        when(bot.getFoodLevel()).thenReturn(foodLevel);

        AttributeInstance maxHealthAttr = mock(AttributeInstance.class);
        when(maxHealthAttr.getValue()).thenReturn(20.0);
        when(bot.getAttribute(Attribute.GENERIC_MAX_HEALTH)).thenReturn(maxHealthAttr);

        World world = mock(World.class);
        strongWorldRefs.add(world);
        when(world.getName()).thenReturn("world");
        when(bot.getWorld()).thenReturn(world);
        Location loc = new Location(world, 10.0, 64.0, 20.0, 0.0f, 0.0f);
        when(bot.getLocation()).thenReturn(loc);
        when(world.getBiome(loc)).thenReturn(Biome.PLAINS);

        Block airBlock = mock(Block.class);
        when(airBlock.getType()).thenReturn(Material.AIR);
        when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenReturn(airBlock);
        when(world.getBlockAt(any(Location.class))).thenReturn(airBlock);

        EntityEquipment equipment = mock(EntityEquipment.class);
        ItemStack stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(mainHand);
        when(equipment.getItemInMainHand()).thenReturn(stack);
        when(bot.getEquipment()).thenReturn(equipment);

        when(bot.getNearbyEntities(anyDouble(), anyDouble(), anyDouble())).thenReturn(List.of());
        return bot;
    }

    private static Logger silentLogger() {
        Logger logger = Logger.getLogger("MultiBotAiDispatcherTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        return logger;
    }

    private static Logger capturingAllLogger(String name, List<String> logs) {
        Logger logger = Logger.getLogger("MultiBotAiDispatcherTest-" + name + "-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                logs.add(record.getMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });
        return logger;
    }
}
