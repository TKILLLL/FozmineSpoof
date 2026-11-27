package org.phantam.fozminespoofcore.manager;

import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.phantam.fozminespoofapi.model.FakePlayerData;

import java.util.Collection;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class FakePlayerRegistryTest {

    private FakePlayerRegistry registry;
    private Player mockPlayer1;
    private Player mockPlayer2;

    @BeforeEach
    void setUp() {
        registry = new FakePlayerRegistry();
        mockPlayer1 = Mockito.mock(Player.class);
        mockPlayer2 = Mockito.mock(Player.class);
    }

    @Test
    @DisplayName("Should register fake player and support case-insensitive lookups")
    void testRegisterAndLookups() {
        UUID uuid = UUID.randomUUID();
        FakePlayerData data = FakePlayerData.builder()
                .name("AlexMiner")
                .uuid(uuid)
                .world("world")
                .location(100.0, 64.0, -200.0, 0f, 0f)
                .active(true)
                .build();

        registry.register(data, mockPlayer1);

        assertTrue(registry.isOnline("AlexMiner"));
        assertTrue(registry.isOnline("alexminer"));
        assertTrue(registry.isOnline("ALEXMINER"));
        assertFalse(registry.isOnline("Steve"));

        assertEquals(data, registry.getData("alexminer"));
        assertEquals("AlexMiner", registry.getData("ALEXMINER").getName());
        assertSame(mockPlayer1, registry.getEntity("ALEXMINER"));
    }

    @Test
    @DisplayName("Should atomically update entity reference while keeping player data intact")
    void testUpdateEntity() {
        UUID uuid = UUID.randomUUID();
        FakePlayerData data = FakePlayerData.builder()
                .name("SteveBuilder")
                .uuid(uuid)
                .world("world")
                .location(0, 70, 0, 0f, 0f)
                .active(true)
                .build();

        registry.register(data, mockPlayer1);
        assertSame(mockPlayer1, registry.getEntity("stevebuilder"));

        // Simulate NMS skin refresh replacing ServerPlayer entity
        registry.updateEntity("stevebuilder", mockPlayer2);

        assertSame(mockPlayer2, registry.getEntity("stevebuilder"));
        assertEquals(data, registry.getData("stevebuilder"));
    }

    @Test
    @DisplayName("Should unregister fake player properly")
    void testUnregister() {
        FakePlayerData data = FakePlayerData.builder()
                .name("MinerOne")
                .uuid(UUID.randomUUID())
                .world("world")
                .active(true)
                .build();

        registry.register(data, mockPlayer1);
        assertTrue(registry.isOnline("MinerOne"));

        registry.unregister("minerone");
        assertFalse(registry.isOnline("MinerOne"));
        assertNull(registry.getData("MinerOne"));
        assertNull(registry.getEntity("MinerOne"));
    }

    @Test
    @DisplayName("Should clear all entries on clearAll")
    void testClearAll() {
        FakePlayerData data1 = FakePlayerData.builder().name("Bot1").uuid(UUID.randomUUID()).world("w").build();
        FakePlayerData data2 = FakePlayerData.builder().name("Bot2").uuid(UUID.randomUUID()).world("w").build();

        registry.register(data1, mockPlayer1);
        registry.register(data2, mockPlayer2);

        assertEquals(2, registry.getOnlineNames().size());

        registry.clearAll();

        assertEquals(0, registry.getOnlineNames().size());
        assertEquals(0, registry.getOnlineData().size());
        assertFalse(registry.isOnline("Bot1"));
    }

    @Test
    @DisplayName("Should return canonical names and data collections")
    void testCollections() {
        FakePlayerData data = FakePlayerData.builder()
                .name("CustomCasedBot")
                .uuid(UUID.randomUUID())
                .world("world")
                .build();

        registry.register(data, mockPlayer1);

        Collection<String> names = registry.getOnlineNames();
        assertTrue(names.contains("CustomCasedBot"));

        Collection<FakePlayerData> dataList = registry.getOnlineData();
        assertTrue(dataList.contains(data));
    }

    @Test
    @DisplayName("Should safely handle null arguments without throwing exceptions")
    void testNullSafety() {
        assertDoesNotThrow(() -> registry.unregister(null));
        assertDoesNotThrow(() -> registry.updateEntity(null, mockPlayer1));
        assertDoesNotThrow(() -> registry.updateEntity("bot", null));
        assertFalse(registry.isOnline(null));
        assertNull(registry.getData(null));
        assertNull(registry.getEntity(null));
    }
}
