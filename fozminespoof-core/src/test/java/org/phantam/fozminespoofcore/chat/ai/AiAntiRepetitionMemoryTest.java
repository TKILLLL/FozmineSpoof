package org.phantam.fozminespoofcore.chat.ai;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class AiAntiRepetitionMemoryTest {

    @Test
    @DisplayName("Blocks exact, diacritic-folded, substring, and Jaccard echoes before broadcast")
    void testEchoChamberRejection() {
        AtomicLong clock = new AtomicLong(1_000L);
        AiAntiRepetitionMemory memory = new AiAntiRepetitionMemory(10, 4, 0.65, 60_000L, clock::get);

        // First line accepted & recorded
        assertFalse(memory.checkAndRecord("BotA", "Mình đang đào kim cương ở hang sâu").repetitive());

        // Exact & diacritic-folded duplicate from another bot blocked
        AiAntiRepetitionMemory.CheckResult folded = memory.check("BotB", "minh dang dao kim cuong o hang sau!");
        assertTrue(folded.repetitive());
        assertTrue(folded.reason().contains("exact duplicate"));

        // High Jaccard overlap blocked
        AiAntiRepetitionMemory.CheckResult jaccard = memory.check("BotB", "dang dao kim cuong o hang sau ne");
        assertTrue(jaccard.repetitive());

        // Distinct line accepted
        assertFalse(memory.checkAndRecord("BotB", "chỗ spawn có ai bán lúa mì không").repetitive());

        // Substring echo blocked
        AiAntiRepetitionMemory.CheckResult substring = memory.check("BotC", "hỏi xíu chỗ spawn có ai bán lúa mì không vậy");
        assertTrue(substring.repetitive());

        // After TTL expires, old entries are pruned and phrase can be used again
        clock.addAndGet(120_000L);
        assertFalse(memory.check("BotA", "Mình đang đào kim cương ở hang sâu").repetitive());
    }

    @Test
    @DisplayName("Sliding window bounds global and per-bot history sizes")
    void testBoundedSlidingWindow() {
        AiAntiRepetitionMemory memory = new AiAntiRepetitionMemory(3, 2, 0.70, 60_000L, () -> 1_000L);

        assertFalse(memory.checkAndRecord("BotA", "alpha one two three").repetitive());
        assertFalse(memory.checkAndRecord("BotB", "beta four five six").repetitive());
        assertFalse(memory.checkAndRecord("BotC", "gamma seven eight nine").repetitive());
        assertFalse(memory.checkAndRecord("BotD", "delta ten eleven twelve").repetitive());

        assertEquals(3, memory.getRecentGlobalLines(10).size());
        // "alpha one two three" was evicted from global window AND BotA only had 1 entry -> wait: per-bot still holds BotA's 1 entry!
        assertTrue(memory.check("BotA", "alpha one two three").repetitive(), "Per-bot memory should still remember BotA's last line");
        assertFalse(memory.check("BotE", "alpha one two three").repetitive(), "Global window evicted alpha, so BotE is allowed");
    }
}
