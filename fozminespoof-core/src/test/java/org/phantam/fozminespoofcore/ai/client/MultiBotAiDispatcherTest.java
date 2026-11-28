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
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionRequest;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionResponse;
import org.phantam.fozminespoofcore.ai.model.DecisionApplier;
import org.phantam.fozminespoofcore.ai.model.ProfileProvider;
import org.phantam.fozminespoofcore.ai.model.ReflexState;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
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
}
