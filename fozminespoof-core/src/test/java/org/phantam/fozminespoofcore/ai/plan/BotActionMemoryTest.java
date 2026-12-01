package org.phantam.fozminespoofcore.ai.plan;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BotActionMemoryTest {

    @Test
    @DisplayName("Bounds rolling episodic log per bot, evicts oldest entries, and formats compact log")
    void testRollingBoundAndCompactFormat() {
        BotActionMemory memory = new BotActionMemory(3);
        UUID bot1 = UUID.randomUUID();
        UUID bot2 = UUID.randomUUID();

        memory.record(bot1, "MINE", "stone", "ok");
        memory.record(bot1, "GATHER", "oak_log", "4x");
        memory.record(bot1, "BUILD", "shelter", "suspended(combat)");
        memory.record(bot1, "ATTACK", "zombie", "ok");

        List<BotActionMemory.Entry> entries = memory.getRecentEntries(bot1);
        assertEquals(3, entries.size());
        assertEquals("GATHER", entries.get(0).action());
        assertEquals("BUILD", entries.get(1).action());
        assertEquals("ATTACK", entries.get(2).action());

        assertEquals(
                "GATHER(oak_log)->4x; BUILD(shelter)->suspended(combat); ATTACK(zombie)->ok",
                memory.formatRecentLog(bot1, 10)
        );
        assertEquals(
                "BUILD(shelter)->suspended(combat); ATTACK(zombie)->ok",
                memory.formatRecentLog(bot1, 2)
        );

        assertTrue(memory.getRecentEntries(bot2).isEmpty());
        assertEquals("", memory.formatRecentLog(bot2, 5));

        memory.removeBot(bot1);
        assertTrue(memory.getRecentEntries(bot1).isEmpty());
    }

    @Test
    @DisplayName("Handles null inputs, newlines, and clear cleanly")
    void testSanitizationAndClear() {
        BotActionMemory memory = new BotActionMemory(0); // clamped >= 1
        assertEquals(1, memory.getMaxEntriesPerBot());

        UUID bot = UUID.randomUUID();
        memory.record(null, "MINE", "coal", "ok");
        memory.record(bot, "CHAT\n", "hello\r\nworld", null);

        assertEquals("CHAT(hello  world)->ok", memory.formatRecentLog(bot, 1));
        assertEquals("", memory.formatRecentLog(bot, 0));
        assertEquals("", memory.formatRecentLog(null, 5));

        memory.clear();
        assertTrue(memory.getRecentEntries(bot).isEmpty());
    }
}
