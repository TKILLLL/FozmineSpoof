package org.phantam.fozminespoofcore.ai.world;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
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
import java.util.Random;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BotWorldDistributorTest {

    @TempDir
    Path tempDir;

    private Logger logger;
    private ConfigManager coreConfig;

    @BeforeEach
    void setUp() {
        logger = Logger.getLogger("BotWorldDistributorTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        coreConfig = mock(ConfigManager.class);
        when(coreConfig.getBotWorldName()).thenReturn("botworld");
    }

    private AiBehaviorConfig writeConfig(String yaml) throws Exception {
        Files.writeString(tempDir.resolve("ai-config.yml"), yaml);
        return new AiBehaviorConfig(tempDir.toFile(), logger);
    }

    private World mockWorld(String name) {
        World w = mock(World.class);
        when(w.getName()).thenReturn(name);
        when(w.getSpawnLocation()).thenReturn(new Location(w, 0.5, 64.0, 0.5));
        return w;
    }

    @Test
    @DisplayName("Always excludes botworld even if omitted from blacklist or listed in active-worlds, and enforces case-insensitive blacklist")
    void testWorldFilteringAndBotworldAlwaysExcluded() throws Exception {
        // Deliberately omit "botworld" from world-blacklist and even try putting it in active-worlds
        AiBehaviorConfig config = writeConfig("""
                worlds:
                  world-blacklist:
                    - "WORLD_THE_END"
                  active-worlds:
                    - "botworld"
                    - "world_the_end"
                    - "world_nether"
                    - "survival"
                """);

        World botWorld = mockWorld("botworld");
        World endWorld = mockWorld("world_the_end");
        World netherWorld = mockWorld("world_nether");
        World survivalWorld = mockWorld("survival");
        World creativeWorld = mockWorld("creative"); // not in active-worlds

        LoadedChunkSafeLocator locator = new LoadedChunkSafeLocator(
                config, new LoadedChunkSafeLocatorTest.InMemoryWorldAccess(World.Environment.NORMAL, 0, 128),
                uuid -> false, logger, new Random(1L));
        StaggeredWorldPlacementQueue queue = new StaggeredWorldPlacementQueue(config, locator, logger);

        BotWorldDistributor distributor = new BotWorldDistributor(
                config,
                coreConfig,
                queue,
                () -> List.of(botWorld, endWorld, netherWorld, survivalWorld, creativeWorld),
                name -> switch (name) {
                    case "botworld" -> botWorld;
                    case "world_the_end" -> endWorld;
                    case "world_nether" -> netherWorld;
                    case "survival" -> survivalWorld;
                    case "creative" -> creativeWorld;
                    default -> null;
                },
                (bot, loc) -> {},
                logger,
                new Random(1L)
        );

        List<String> eligibleNames = distributor.getEligibleWorldNames();
        assertEquals(List.of("world_nether", "survival"), eligibleNames);
        assertFalse(eligibleNames.contains("botworld"), "botworld must ALWAYS be excluded");
        assertFalse(eligibleNames.contains("world_the_end"), "blacklisted world must be excluded case-insensitively");
        assertFalse(eligibleNames.contains("creative"), "worlds outside active-worlds must be excluded");

        Player botInBotWorld = mock(Player.class);
        when(botInBotWorld.getWorld()).thenReturn(botWorld);
        Player botInSurvival = mock(Player.class);
        when(botInSurvival.getWorld()).thenReturn(survivalWorld);
        Player botInCreative = mock(Player.class);
        when(botInCreative.getWorld()).thenReturn(creativeWorld);

        assertTrue(distributor.isBotInExcludedOrBotWorld(botInBotWorld));
        assertFalse(distributor.isBotInExcludedOrBotWorld(botInSurvival));
        assertTrue(distributor.isBotInExcludedOrBotWorld(botInCreative));
    }

    @Test
    @DisplayName("distributeOnlineBots enqueues only bots in excluded/botworld and respects auto-distribute=false")
    void testDistributeOnlineBots() throws Exception {
        AiBehaviorConfig autoTrue = writeConfig("""
                worlds:
                  auto-distribute: true
                  world-blacklist:
                    - "botworld"
                    - "world_the_end"
                  active-worlds: []
                """);

        World botWorld = mockWorld("botworld");
        World survivalWorld = mockWorld("world");

        LoadedChunkSafeLocator locator = new LoadedChunkSafeLocator(
                autoTrue, new LoadedChunkSafeLocatorTest.InMemoryWorldAccess(World.Environment.NORMAL, 0, 128),
                uuid -> false, logger, new Random(1L));
        StaggeredWorldPlacementQueue queue = new StaggeredWorldPlacementQueue(autoTrue, locator, logger);

        BotWorldDistributor distributor = new BotWorldDistributor(
                autoTrue, coreConfig, queue,
                () -> List.of(botWorld, survivalWorld),
                name -> "botworld".equals(name) ? botWorld : survivalWorld,
                (bot, loc) -> {}, logger, new Random(1L)
        );

        Player botA = mock(Player.class);
        when(botA.getUniqueId()).thenReturn(UUID.randomUUID());
        when(botA.isOnline()).thenReturn(true);
        when(botA.getWorld()).thenReturn(botWorld);

        Player botB = mock(Player.class);
        when(botB.getUniqueId()).thenReturn(UUID.randomUUID());
        when(botB.isOnline()).thenReturn(true);
        when(botB.getWorld()).thenReturn(survivalWorld); // already in eligible survival world

        assertEquals(1, distributor.distributeOnlineBots(List.of(botA, botB)));
        assertEquals(1, distributor.getPendingPlacementCount());
        assertTrue(queue.isPending(botA.getUniqueId()));
        assertFalse(queue.isPending(botB.getUniqueId()));

        // Now verify auto-distribute: false skips distribution
        AiBehaviorConfig autoFalse = writeConfig("""
                worlds:
                  auto-distribute: false
                """);
        StaggeredWorldPlacementQueue queue2 = new StaggeredWorldPlacementQueue(autoFalse, locator, logger);
        BotWorldDistributor disabledDistributor = new BotWorldDistributor(
                autoFalse, coreConfig, queue2,
                () -> List.of(botWorld, survivalWorld),
                name -> "botworld".equals(name) ? botWorld : survivalWorld,
                (bot, loc) -> {}, logger, new Random(1L)
        );
        assertEquals(0, disabledDistributor.distributeOnlineBots(List.of(botA)));
        assertEquals(0, disabledDistributor.getPendingPlacementCount());
    }

    @Test
    @DisplayName("returnBotsToBotWorld cancels pending queue, restores god-mode, and teleports survival bots to botworld")
    void testReturnBotsToBotWorld() throws Exception {
        AiBehaviorConfig config = writeConfig("""
                worlds:
                  auto-distribute: true
                """);

        World botWorld = mockWorld("botworld");
        World survivalWorld = mockWorld("world");

        LoadedChunkSafeLocator locator = new LoadedChunkSafeLocator(
                config, new LoadedChunkSafeLocatorTest.InMemoryWorldAccess(World.Environment.NORMAL, 0, 128),
                uuid -> false, logger, new Random(1L));
        StaggeredWorldPlacementQueue queue = new StaggeredWorldPlacementQueue(config, locator, logger);

        List<Player> teleportedBots = new ArrayList<>();
        List<Location> teleportTargets = new ArrayList<>();
        BotWorldDistributor distributor = new BotWorldDistributor(
                config, coreConfig, queue,
                () -> List.of(botWorld, survivalWorld),
                name -> "botworld".equals(name) ? botWorld : survivalWorld,
                (bot, loc) -> {
                    teleportedBots.add(bot);
                    teleportTargets.add(loc);
                },
                logger,
                new Random(1L)
        );

        List<UUID> godModeRestored = new ArrayList<>();
        distributor.setRestoreGodModeCallback(bot -> godModeRestored.add(bot.getUniqueId()));

        Player botInSurvival = mock(Player.class);
        UUID survivalBotId = UUID.randomUUID();
        when(botInSurvival.getUniqueId()).thenReturn(survivalBotId);
        when(botInSurvival.isOnline()).thenReturn(true);
        when(botInSurvival.getWorld()).thenReturn(survivalWorld);

        Player botAlreadyInBotworld = mock(Player.class);
        UUID waitingBotId = UUID.randomUUID();
        when(botAlreadyInBotworld.getUniqueId()).thenReturn(waitingBotId);
        when(botAlreadyInBotworld.isOnline()).thenReturn(true);
        when(botAlreadyInBotworld.getWorld()).thenReturn(botWorld);

        distributor.enqueueBotPlacement(botAlreadyInBotworld);
        assertEquals(1, distributor.getPendingPlacementCount());

        int returned = distributor.returnBotsToBotWorld(List.of(botInSurvival, botAlreadyInBotworld));
        assertEquals(0, distributor.getPendingPlacementCount(), "Pending placement queue must be cleared");
        assertEquals(1, returned, "Only bot outside botworld needs teleport");
        assertEquals(List.of(survivalBotId, waitingBotId), godModeRestored);
        assertEquals(List.of(botInSurvival), teleportedBots);
        assertEquals(botWorld, teleportTargets.get(0).getWorld());
    }
}
