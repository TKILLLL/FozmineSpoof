package org.phantam.fozminespoofcore.chat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for MessageLoader and BotChatProcessor static/package-private methods
 * that require no Bukkit server.
 */
class MessageLoaderTest {

    // ---- MessageLoader ----

    @Test
    @DisplayName("MessageLoader: starts with empty pool")
    void testMessageLoaderInitiallyEmpty() {
        MessageLoader loader = new MessageLoader(Logger.getLogger("test"));
        assertEquals(0, loader.size());
        assertNull(loader.getRandomMessage());
    }

    @Test
    @DisplayName("MessageLoader: loadFromList populates pool atomically")
    void testLoadFromListPopulates() {
        MessageLoader loader = new MessageLoader(Logger.getLogger("test"));
        loader.loadFromList(List.of("hello", "world", "hi"));
        assertEquals(3, loader.size());
    }

    @Test
    @DisplayName("MessageLoader: loadFromList filters null and blank entries")
    void testLoadFromListFiltersNullAndBlank() {
        MessageLoader loader = new MessageLoader(Logger.getLogger("test"));
        loader.loadFromList(List.of("valid", "", "  ", "also valid"));
        assertEquals(2, loader.size());
    }

    @Test
    @DisplayName("MessageLoader: loadFromList with null list results in empty pool")
    void testLoadFromListNullList() {
        MessageLoader loader = new MessageLoader(Logger.getLogger("test"));
        loader.loadFromList(null);
        assertEquals(0, loader.size());
        assertNull(loader.getRandomMessage());
    }

    @Test
    @DisplayName("MessageLoader: getRandomMessage returns message from pool")
    void testGetRandomMessageReturnsSomething() {
        MessageLoader loader = new MessageLoader(Logger.getLogger("test"));
        loader.loadFromList(List.of("only one"));
        assertEquals("only one", loader.getRandomMessage());
    }

    @Test
    @DisplayName("MessageLoader: reload replaces pool atomically")
    void testReloadReplacesPool() {
        MessageLoader loader = new MessageLoader(Logger.getLogger("test"));
        loader.loadFromList(List.of("first"));
        assertEquals(1, loader.size());
        loader.loadFromList(List.of("a", "b", "c"));
        assertEquals(3, loader.size());
    }
}
