package org.phantam.fozminespoofcore.ai.world;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.config.ConfigManager;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BotSurvivalLifecycleHandlerTest {

    @TempDir
    Path tempDir;

    private Logger logger;
    private ConfigManager coreConfig;

    @BeforeEach
    void setUp() {
        logger = Logger.getLogger("BotSurvivalLifecycleHandlerTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        coreConfig = mock(ConfigManager.class);
        when(coreConfig.getBotWorldName()).thenReturn("botworld");
    }

    private AiBehaviorConfig writeConfig(String yaml) throws Exception {
        Files.writeString(tempDir.resolve("ai-config.yml"), yaml);
        return new AiBehaviorConfig(tempDir.toFile(), logger);
    }

    private BotWorldDistributor createDistributor(AiBehaviorConfig config) {
        World survival = mock(World.class);
        when(survival.getName()).thenReturn("world");
        when(survival.getSpawnLocation()).thenReturn(new Location(survival, 0.5, 64.0, 0.5));

        LoadedChunkSafeLocator locator = new LoadedChunkSafeLocator(
                config,
                new LoadedChunkSafeLocatorTest.InMemoryWorldAccess(World.Environment.NORMAL, 0, 128),
                uuid -> false,
                logger,
                new Random(1L)
        );
        StaggeredWorldPlacementQueue queue = new StaggeredWorldPlacementQueue(config, locator, logger);
        return new BotWorldDistributor(
                config, coreConfig, queue,
                () -> List.of(survival),
                name -> "world".equals(name) ? survival : null,
                (bot, loc) -> {},
                logger,
                new Random(1L)
        );
    }

    @Test
    @DisplayName("applySurvivalMode toggles mortal mode, sets SURVIVAL, restores health/food, and NEVER adds inventory items")
    void testMortalModeToggleAndNoStarterKit() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                survival:
                  god-mode: false
                  auto-respawn-on-death: true
                """);

        BotWorldDistributor distributor = createDistributor(config);
        Map<UUID, Boolean> mortalFlags = new ConcurrentHashMap<>();
        BotSurvivalLifecycleHandler.MortalModeController controller = new BotSurvivalLifecycleHandler.MortalModeController() {
            @Override
            public void setMortalMode(UUID botId, boolean mortal) {
                mortalFlags.put(botId, mortal);
            }

            @Override
            public boolean isMortalMode(UUID botId) {
                return mortalFlags.getOrDefault(botId, false);
            }
        };

        BotSurvivalLifecycleHandler handler = new BotSurvivalLifecycleHandler(
                config, distributor, controller, uuid -> true, (delay, task) -> {}, null, logger
        );

        UUID botId = UUID.randomUUID();
        Player bot = mock(Player.class);
        PlayerInventory inventory = mock(PlayerInventory.class);
        when(bot.getUniqueId()).thenReturn(botId);
        when(bot.getHealth()).thenReturn(0.0);
        when(bot.getInventory()).thenReturn(inventory);

        handler.applySurvivalMode(bot);

        assertTrue(controller.isMortalMode(botId));
        verify(bot).setInvulnerable(false);
        verify(bot).setGameMode(GameMode.SURVIVAL);
        verify(bot).setHealth(20.0);
        verify(bot).setFoodLevel(20);
        verifyNoInteractions(inventory);

        handler.restoreGodMode(bot);
        assertFalse(controller.isMortalMode(botId));
        verify(bot).setInvulnerable(true);
        verifyNoInteractions(inventory);
    }

    @Test
    @DisplayName("Bot death clears movement state, schedules delayed respawn in range, respawns, and enqueues relocation")
    void testDeathSchedulesDelayedRespawnAndEnqueuesRelocation() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                enabled: true
                survival:
                  god-mode: false
                  auto-respawn-on-death: true
                  respawn-delay-seconds: "4-6"
                """);

        BotWorldDistributor distributor = createDistributor(config);
        Map<UUID, Boolean> mortalFlags = new ConcurrentHashMap<>();
        BotSurvivalLifecycleHandler.MortalModeController controller = mortalFlags::put;

        List<Long> scheduledDelays = new ArrayList<>();
        AtomicReference<Runnable> scheduledTask = new AtomicReference<>();
        List<UUID> clearedMovement = new ArrayList<>();

        BotSurvivalLifecycleHandler handler = new BotSurvivalLifecycleHandler(
                config,
                distributor,
                controller,
                uuid -> true,
                (delayTicks, task) -> {
                    scheduledDelays.add(delayTicks);
                    scheduledTask.set(task);
                },
                clearedMovement::add,
                logger
        );

        UUID botId = UUID.randomUUID();
        Player bot = mock(Player.class);
        Player.Spigot spigot = mock(Player.Spigot.class);
        PlayerInventory inventory = mock(PlayerInventory.class);
        when(bot.getUniqueId()).thenReturn(botId);
        when(bot.isOnline()).thenReturn(true);
        when(bot.isDead()).thenReturn(true);
        when(bot.getHealth()).thenReturn(0.0);
        when(bot.spigot()).thenReturn(spigot);
        when(bot.getInventory()).thenReturn(inventory);

        PlayerDeathEvent event = mock(PlayerDeathEvent.class);
        when(event.getEntity()).thenReturn(bot);

        handler.onBotDeath(event);

        assertEquals(List.of(botId), clearedMovement, "Must clear active movement state on death");
        assertTrue(handler.isRespawnPending(botId));
        assertEquals(1, scheduledDelays.size());
        long ticks = scheduledDelays.get(0);
        assertTrue(ticks >= 80L && ticks <= 120L, "4-6s delay must schedule 80-120 ticks, got " + ticks);
        assertNotNull(scheduledTask.get());

        // Execute scheduled respawn task
        scheduledTask.get().run();

        assertFalse(handler.isRespawnPending(botId));
        verify(spigot).respawn();
        verify(bot).setHealth(20.0);
        verify(bot).setFoodLevel(20);
        verify(bot).setFireTicks(0);
        verify(bot).setGameMode(GameMode.SURVIVAL);
        assertEquals(Boolean.TRUE, mortalFlags.get(botId));
        assertEquals(1, distributor.getPendingPlacementCount(), "Respawned bot must be enqueued for safe world placement");
        verifyNoInteractions(inventory);
    }

    @Test
    @DisplayName("Ignores non-bot deaths and skips auto-respawn when god-mode=true")
    void testIgnoresNonBotsAndGodModeDeaths() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                survival:
                  god-mode: true
                  auto-respawn-on-death: true
                """);

        BotWorldDistributor distributor = createDistributor(config);
        List<Runnable> scheduled = new ArrayList<>();
        UUID botId = UUID.randomUUID();
        UUID humanId = UUID.randomUUID();

        BotSurvivalLifecycleHandler handler = new BotSurvivalLifecycleHandler(
                config,
                distributor,
                (id, mortal) -> {},
                id -> id.equals(botId),
                (delay, task) -> scheduled.add(task),
                null,
                logger
        );

        Player human = mock(Player.class);
        when(human.getUniqueId()).thenReturn(humanId);
        PlayerDeathEvent humanDeath = mock(PlayerDeathEvent.class);
        when(humanDeath.getEntity()).thenReturn(human);
        handler.onBotDeath(humanDeath);

        Player bot = mock(Player.class);
        when(bot.getUniqueId()).thenReturn(botId);
        PlayerDeathEvent botDeath = mock(PlayerDeathEvent.class);
        when(botDeath.getEntity()).thenReturn(bot);
        handler.onBotDeath(botDeath);

        assertTrue(scheduled.isEmpty(), "Must not schedule respawn for non-bots or when god-mode=true");
        assertEquals(0, distributor.getPendingPlacementCount());
    }
}
