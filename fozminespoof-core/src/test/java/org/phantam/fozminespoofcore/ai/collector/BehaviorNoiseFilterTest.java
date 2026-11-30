package org.phantam.fozminespoofcore.ai.collector;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.phantam.fozminespoofapi.FozminespoofApi;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BehaviorNoiseFilterTest {

    private BehaviorNoiseFilter filter;

    @BeforeEach
    void setUp() {
        DebugLogger.setDebugEnabled(false);
        filter = new BehaviorNoiseFilter(64.0, 15_000L);
    }

    @AfterEach
    void tearDown() {
        DebugLogger.setDebugEnabled(false);
    }

    @Test
    @DisplayName("Validates null/offline, bot/NPC, GameMode, and ping filters cleanly")
    void testValidateSampleCandidateAndNpcRegistry() {
        FozminespoofApi bridge = mock(FozminespoofApi.class);
        FakePlayerManager fpm = mock(FakePlayerManager.class);

        assertEquals(BehaviorNoiseFilter.SkipReason.NULL_OR_OFFLINE,
                filter.validateSampleCandidate(null, bridge, fpm, 200));

        Player offline = mockPlayer(UUID.randomUUID(), "Offline", false, GameMode.SURVIVAL, 30, false);
        assertEquals(BehaviorNoiseFilter.SkipReason.NULL_OR_OFFLINE,
                filter.validateSampleCandidate(offline, bridge, fpm, 200));

        UUID botUuid = UUID.randomUUID();
        Player bridgeBot = mockPlayer(botUuid, "BridgeBot", true, GameMode.SURVIVAL, 10, false);
        when(bridge.isFakePlayer(botUuid)).thenReturn(true);
        assertEquals(BehaviorNoiseFilter.SkipReason.BOT_OR_NPC,
                filter.validateSampleCandidate(bridgeBot, bridge, fpm, 200));
        assertTrue(filter.isKnownNpc(botUuid));
        assertTrue(filter.isBotSenderThreadSafe(botUuid, "BridgeBot", null, null));

        Player creative = mockPlayer(UUID.randomUUID(), "Builder", true, GameMode.CREATIVE, 20, false);
        assertEquals(BehaviorNoiseFilter.SkipReason.DISALLOWED_GAMEMODE,
                filter.validateSampleCandidate(creative, bridge, fpm, 200));

        Player spectator = mockPlayer(UUID.randomUUID(), "Spec", true, GameMode.SPECTATOR, 20, false);
        assertEquals(BehaviorNoiseFilter.SkipReason.DISALLOWED_GAMEMODE,
                filter.validateSampleCandidate(spectator, bridge, fpm, 200));

        Player laggy = mockPlayer(UUID.randomUUID(), "Laggy", true, GameMode.SURVIVAL, 250, false);
        assertEquals(BehaviorNoiseFilter.SkipReason.HIGH_PING,
                filter.validateSampleCandidate(laggy, bridge, fpm, 200));

        Player valid = mockPlayer(UUID.randomUUID(), "Human", true, GameMode.ADVENTURE, 120, false);
        assertEquals(BehaviorNoiseFilter.SkipReason.NONE,
                filter.validateSampleCandidate(valid, bridge, fpm, 200));
    }

    @Test
    @DisplayName("Detects world mismatch, teleport spikes, AFK inactivity, and non-finite locations")
    void testWorldMismatchTeleportAndFiniteLocation() {
        World w1 = mock(World.class);
        World w2 = mock(World.class);

        assertTrue(BehaviorNoiseFilter.isWorldMismatch(w1, new Location(w2, 0, 64, 0)));
        assertTrue(BehaviorNoiseFilter.isWorldMismatch(w1, null));
        assertFalse(BehaviorNoiseFilter.isWorldMismatch(w1, new Location(w1, 1, 64, 1)));

        assertFalse(filter.isTeleportSpike(3.0, 0.0, 4.0)); // 9 + 16 = 25 <= 64
        assertTrue(filter.isTeleportSpike(8.1, 0.0, 0.0));  // 65.61 > 64
        assertTrue(filter.isTeleportSpike(Double.NaN, 0.0, 0.0));
        assertTrue(filter.isTeleportSpike(0.0, Double.POSITIVE_INFINITY, 0.0));

        assertTrue(BehaviorNoiseFilter.isFiniteLocation(new Location(w1, 10.0, 64.0, -5.0, 90.0f, -15.0f)));
        assertFalse(BehaviorNoiseFilter.isFiniteLocation(new Location(w1, Double.NaN, 64.0, 0.0, 0.0f, 0.0f)));
        assertFalse(BehaviorNoiseFilter.isFiniteLocation(new Location(w1, 0.0, 64.0, 0.0, Float.POSITIVE_INFINITY, 0.0f)));

        assertTrue(BehaviorNoiseFilter.isAfk(0.0, 0.0, 0.0f, 3500L, 3000L));
        assertFalse(BehaviorNoiseFilter.isAfk(0.0, 0.0, 0.0f, 3000L, 3000L));
    }

    @Test
    @DisplayName("Rate-limited skip tracing logs first skip then summarizes only after interval elapses")
    void testRateLimitedSkipTracing() {
        List<String> messages = new ArrayList<>();
        Logger logger = Logger.getLogger("NoiseFilterTrace-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                messages.add(record.getMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });

        DebugLogger.setDebugEnabled(true);
        filter.recordSkipAndTrace(BehaviorNoiseFilter.SkipReason.AFK, "Steve", 1_000L, logger);
        filter.recordSkipAndTrace(BehaviorNoiseFilter.SkipReason.AFK, "Steve", 2_000L, logger);
        filter.recordSkipAndTrace(BehaviorNoiseFilter.SkipReason.AFK, "Steve", 3_000L, logger);
        assertEquals(1, messages.size(), "Rapid skips within interval must not spam");

        filter.recordSkipAndTrace(BehaviorNoiseFilter.SkipReason.AFK, "Steve", 16_500L, logger);
        assertEquals(2, messages.size());
        assertTrue(messages.get(0).contains("[AI-COLLECT]"));
        assertTrue(messages.get(1).contains("count=3"));
    }

    private static Player mockPlayer(UUID uuid,
                                    String name,
                                    boolean online,
                                    GameMode mode,
                                    int ping,
                                    boolean npcMeta) {
        Player p = mock(Player.class);
        when(p.getUniqueId()).thenReturn(uuid);
        when(p.getName()).thenReturn(name);
        when(p.isOnline()).thenReturn(online);
        when(p.getGameMode()).thenReturn(mode);
        when(p.getPing()).thenReturn(ping);
        when(p.hasMetadata("NPC")).thenReturn(npcMeta);
        return p;
    }
}
