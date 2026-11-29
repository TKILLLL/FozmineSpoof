package org.phantam.fozminespoofcore.chat.ai;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.config.AiConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class AiTrafficControllerTest {

    private AiConfig aiConfig;
    private ScheduledExecutorService scheduler;
    private AtomicLong clock;
    private List<LogRecord> logRecords;
    private Logger logger;
    private AiTrafficController controller;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        clock = new AtomicLong(1_000_000L);
        logRecords = new ArrayList<>();
        logger = Logger.getLogger("AiTrafficControllerTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                logRecords.add(record);
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });

        aiConfig = mock(AiConfig.class);
        when(aiConfig.getPlayerBurstCapacity()).thenReturn(6);
        when(aiConfig.getPlayerRefillPerMinute()).thenReturn(12);
        when(aiConfig.getGlobalMaxRequestsPerMinute()).thenReturn(20);
        when(aiConfig.getMaxConcurrentRequests()).thenReturn(3);
        when(aiConfig.getMaxQueuedRequests()).thenReturn(12);
        when(aiConfig.getHelpCacheTtlSeconds()).thenReturn(300);

        scheduler = mock(ScheduledExecutorService.class);
        when(scheduler.isShutdown()).thenReturn(false);
        when(scheduler.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class)))
                .thenAnswer(inv -> mock(ScheduledFuture.class));

        controller = new AiTrafficController(aiConfig, logger, clock::get, scheduler);
    }

    @Test
    @DisplayName("Per-player token bucket allows burst of 6, throttles 7th with exact retryAfter, refills smoothly without hard turn lock")
    void testPlayerTokenBucketBurstAndContinuousRefill() {
        when(aiConfig.getGlobalMaxRequestsPerMinute()).thenReturn(0); // isolate per-player bucket
        when(aiConfig.getMaxConcurrentRequests()).thenReturn(10);

        UUID playerA = UUID.randomUUID();
        UUID playerB = UUID.randomUUID();
        AtomicInteger executed = new AtomicInteger();

        // Burst of 6 immediate requests accepted
        for (int i = 0; i < 6; i++) {
            AiTrafficController.DispatchDecision decision = controller.submit(
                    playerA, AiTrafficController.Priority.PLAYER, () -> {
                        executed.incrementAndGet();
                        return CompletableFuture.completedFuture("ok");
                    });
            assertEquals(AiTrafficController.SubmitResult.ACCEPTED, decision.result(), "Request #" + (i + 1) + " should be ACCEPTED");
            assertEquals(0, decision.retryAfterSeconds());
        }
        assertEquals(6, executed.get());

        // 7th immediate request throttled with exact 5s retry (12/min = 1 token / 5000ms)
        AiTrafficController.DispatchDecision throttled = controller.submit(
                playerA, AiTrafficController.Priority.PLAYER, () -> CompletableFuture.completedFuture("blocked"));
        assertEquals(AiTrafficController.SubmitResult.PLAYER_THROTTLED, throttled.result());
        assertEquals(5, throttled.retryAfterSeconds());

        // Different player is completely unaffected
        AiTrafficController.DispatchDecision otherPlayer = controller.submit(
                playerB, AiTrafficController.Priority.PLAYER, () -> CompletableFuture.completedFuture("ok"));
        assertEquals(AiTrafficController.SubmitResult.ACCEPTED, otherPlayer.result());

        // Advance 2500ms -> 0.5 token refilled -> still throttled with 3s remaining
        clock.addAndGet(2_500L);
        AiTrafficController.DispatchDecision halfRefilled = controller.submit(
                playerA, AiTrafficController.Priority.PLAYER, () -> CompletableFuture.completedFuture("blocked"));
        assertEquals(AiTrafficController.SubmitResult.PLAYER_THROTTLED, halfRefilled.result());
        assertEquals(3, halfRefilled.retryAfterSeconds());

        // Advance another 2500ms (total 5000ms) -> 1.0 token ready; repeat 12 more sustained turns (18 total, no 3-turn lock!)
        for (int turn = 0; turn < 12; turn++) {
            clock.addAndGet(turn == 0 ? 2_500L : 5_000L);
            AiTrafficController.DispatchDecision sustained = controller.submit(
                    playerA, AiTrafficController.Priority.PLAYER, () -> {
                        executed.incrementAndGet();
                        return CompletableFuture.completedFuture("ok");
                    });
            assertEquals(AiTrafficController.SubmitResult.ACCEPTED, sustained.result(),
                    "Sustained turn #" + (turn + 7) + " should succeed smoothly");
        }
        assertEquals(18, executed.get());
        assertEquals(0, controller.getInFlightCount());
    }

    @Test
    @DisplayName("Per-player refill-per-minute <= 0 disables per-player throttling")
    void testNonPositivePlayerRefillDisablesPerPlayerThrottle() {
        when(aiConfig.getPlayerRefillPerMinute()).thenReturn(0);
        when(aiConfig.getGlobalMaxRequestsPerMinute()).thenReturn(0);
        when(aiConfig.getMaxConcurrentRequests()).thenReturn(20);

        UUID player = UUID.randomUUID();
        for (int i = 0; i < 15; i++) {
            AiTrafficController.DispatchDecision decision = controller.submit(
                    player, AiTrafficController.Priority.PLAYER, () -> CompletableFuture.completedFuture("ok"));
            assertEquals(AiTrafficController.SubmitResult.ACCEPTED, decision.result());
        }
    }

    @Test
    @DisplayName("Concurrency cap enforces max-concurrent-requests and drains priority queue strictly HELP > PLAYER > AMBIENT with FIFO tie-breaking")
    void testConcurrencyCapAndPriorityOrdering() {
        when(aiConfig.getMaxConcurrentRequests()).thenReturn(2);
        when(aiConfig.getGlobalMaxRequestsPerMinute()).thenReturn(0);
        when(aiConfig.getPlayerBurstCapacity()).thenReturn(20);
        when(aiConfig.getPlayerRefillPerMinute()).thenReturn(60);

        CompletableFuture<String> active1 = new CompletableFuture<>();
        CompletableFuture<String> active2 = new CompletableFuture<>();

        assertEquals(AiTrafficController.SubmitResult.ACCEPTED,
                controller.submit(UUID.randomUUID(), AiTrafficController.Priority.PLAYER, () -> active1).result());
        assertEquals(AiTrafficController.SubmitResult.ACCEPTED,
                controller.submit(UUID.randomUUID(), AiTrafficController.Priority.PLAYER, () -> active2).result());
        assertEquals(2, controller.getInFlightCount());

        List<String> executionOrder = new ArrayList<>();
        CompletableFuture<String> next1 = new CompletableFuture<>();
        CompletableFuture<String> next2 = new CompletableFuture<>();

        // Enqueue in mixed order: AMBIENT, PLAYER-1, HELP-1, PLAYER-2, HELP-2
        assertEquals(AiTrafficController.SubmitResult.QUEUED,
                controller.submit(null, AiTrafficController.Priority.AMBIENT, () -> {
                    executionOrder.add("AMBIENT-1");
                    return CompletableFuture.completedFuture("done");
                }).result());
        assertEquals(AiTrafficController.SubmitResult.QUEUED,
                controller.submit(UUID.randomUUID(), AiTrafficController.Priority.PLAYER, () -> {
                    executionOrder.add("PLAYER-1");
                    return CompletableFuture.completedFuture("done");
                }).result());
        assertEquals(AiTrafficController.SubmitResult.QUEUED,
                controller.submit(UUID.randomUUID(), AiTrafficController.Priority.HELP, () -> {
                    executionOrder.add("HELP-1");
                    return next1;
                }).result());
        assertEquals(AiTrafficController.SubmitResult.QUEUED,
                controller.submit(UUID.randomUUID(), AiTrafficController.Priority.PLAYER, () -> {
                    executionOrder.add("PLAYER-2");
                    return CompletableFuture.completedFuture("done");
                }).result());
        assertEquals(AiTrafficController.SubmitResult.QUEUED,
                controller.submit(UUID.randomUUID(), AiTrafficController.Priority.HELP, () -> {
                    executionOrder.add("HELP-2");
                    return next2;
                }).result());

        assertEquals(5, controller.getPendingQueueSize());
        assertTrue(executionOrder.isEmpty(), "Queued tasks must wait while concurrency permits are full");

        // Completing active1 drains HELP-1 (still capped at 2 in-flight)
        active1.complete("done");
        assertEquals(List.of("HELP-1"), executionOrder);
        assertEquals(2, controller.getInFlightCount());

        // Completing active2 drains HELP-2
        active2.complete("done");
        assertEquals(List.of("HELP-1", "HELP-2"), executionOrder);
        assertEquals(2, controller.getInFlightCount());

        // Completing next1 drains PLAYER-1, PLAYER-2, AMBIENT-1 (all immediately completing)
        next1.complete("done");
        next2.complete("done");
        assertEquals(List.of("HELP-1", "HELP-2", "PLAYER-1", "PLAYER-2", "AMBIENT-1"), executionOrder);
        assertEquals(0, controller.getPendingQueueSize());
        assertEquals(0, controller.getInFlightCount());
    }

    @Test
    @DisplayName("Global RPM token bucket bursts up to min(maxConcurrent, max(2, globalRpm/3)) and paces subsequent queued work")
    void testGlobalRpmPacingAndScheduledDrain() {
        // globalRpm = 20 (1 token / 3000ms), maxConcurrent = 3 -> burst = min(3, max(2, 6)) = 3
        when(aiConfig.getGlobalMaxRequestsPerMinute()).thenReturn(20);
        when(aiConfig.getMaxConcurrentRequests()).thenReturn(3);

        assertEquals(3, AiTrafficController.computeGlobalBurst(20, 3));
        assertEquals(2, AiTrafficController.computeGlobalBurst(6, 3));
        assertEquals(1, AiTrafficController.computeGlobalBurst(20, 1));

        AtomicInteger runs = new AtomicInteger();
        for (int i = 0; i < 3; i++) {
            AiTrafficController.DispatchDecision d = controller.submit(
                    UUID.randomUUID(), AiTrafficController.Priority.PLAYER, () -> {
                        runs.incrementAndGet();
                        return CompletableFuture.completedFuture("ok");
                    });
            assertEquals(AiTrafficController.SubmitResult.ACCEPTED, d.result());
        }
        assertEquals(3, runs.get());

        // 4th request exceeds global burst -> QUEUED and schedules drain ~3000ms later
        AiTrafficController.DispatchDecision queued = controller.submit(
                UUID.randomUUID(), AiTrafficController.Priority.PLAYER, () -> {
                    runs.incrementAndGet();
                    return CompletableFuture.completedFuture("ok");
                });
        assertEquals(AiTrafficController.SubmitResult.QUEUED, queued.result());
        assertEquals(3, runs.get());
        assertEquals(1, controller.getPendingQueueSize());

        ArgumentCaptor<Runnable> drainCaptor = ArgumentCaptor.forClass(Runnable.class);
        ArgumentCaptor<Long> delayCaptor = ArgumentCaptor.forClass(Long.class);
        verify(scheduler, atLeastOnce()).schedule(drainCaptor.capture(), delayCaptor.capture(), eq(TimeUnit.MILLISECONDS));
        assertEquals(3000L, delayCaptor.getValue());

        // Advance clock by 3000ms and run scheduled drain -> 4th task executes
        clock.addAndGet(3_000L);
        drainCaptor.getValue().run();
        assertEquals(4, runs.get());
        assertEquals(0, controller.getPendingQueueSize());
    }

    @Test
    @DisplayName("Multi-item global RPM drain schedules follow-up timer from inside running callback without deadlock")
    void testMultiItemGlobalRpmScheduledDrainReschedulesCleanly() {
        // globalRpm = 20 (1 token / 3000ms), maxConcurrent = 3 -> burst = 3
        when(aiConfig.getGlobalMaxRequestsPerMinute()).thenReturn(20);
        when(aiConfig.getMaxConcurrentRequests()).thenReturn(3);

        List<Runnable> scheduledCallbacks = new ArrayList<>();
        List<Long> scheduledDelays = new ArrayList<>();
        when(scheduler.schedule(any(Runnable.class), anyLong(), eq(TimeUnit.MILLISECONDS)))
                .thenAnswer(inv -> {
                    scheduledCallbacks.add(inv.getArgument(0));
                    scheduledDelays.add(inv.getArgument(1));
                    ScheduledFuture<?> future = mock(ScheduledFuture.class);
                    when(future.isDone()).thenReturn(false); // simulates JDK FutureTask still executing run()
                    return future;
                });

        AtomicInteger runs = new AtomicInteger();
        // Exhaust burst of 3 synchronously completing tasks
        for (int i = 0; i < 3; i++) {
            assertEquals(AiTrafficController.SubmitResult.ACCEPTED,
                    controller.submit(UUID.randomUUID(), AiTrafficController.Priority.PLAYER, () -> {
                        runs.incrementAndGet();
                        return CompletableFuture.completedFuture("ok");
                    }).result());
        }

        // Queue 2 more synchronously completing tasks (#4 and #5)
        assertEquals(AiTrafficController.SubmitResult.QUEUED,
                controller.submit(UUID.randomUUID(), AiTrafficController.Priority.PLAYER, () -> {
                    runs.incrementAndGet();
                    return CompletableFuture.completedFuture("ok");
                }).result());
        assertEquals(AiTrafficController.SubmitResult.QUEUED,
                controller.submit(UUID.randomUUID(), AiTrafficController.Priority.PLAYER, () -> {
                    runs.incrementAndGet();
                    return CompletableFuture.completedFuture("ok");
                }).result());

        assertEquals(1, scheduledCallbacks.size(), "Initial queued items should deduplicate to one scheduled drain");
        assertEquals(3_000L, scheduledDelays.get(0));
        assertEquals(2, controller.getPendingQueueSize());

        // Callback #1 fires at +3000ms -> runs item #4 and MUST schedule callback #2 for item #5 even while Future #1 isDone()==false
        clock.addAndGet(3_000L);
        scheduledCallbacks.get(0).run();
        assertEquals(4, runs.get());
        assertEquals(1, controller.getPendingQueueSize());
        assertEquals(2, scheduledCallbacks.size(), "Follow-up drain for item #5 must be scheduled from inside callback #1");
        assertEquals(3_000L, scheduledDelays.get(1));

        // Callback #2 fires 1ms early (+2999ms) -> item #5 still waits and schedules callback #3 for remaining 1ms
        clock.addAndGet(2_999L);
        scheduledCallbacks.get(1).run();
        assertEquals(4, runs.get());
        assertEquals(1, controller.getPendingQueueSize());
        assertEquals(3, scheduledCallbacks.size(), "Early wakeup must reschedule for remaining token wait");
        assertEquals(1L, scheduledDelays.get(2));

        // Callback #3 fires at +1ms -> item #5 executes
        clock.addAndGet(1L);
        scheduledCallbacks.get(2).run();
        assertEquals(5, runs.get());
        assertEquals(0, controller.getPendingQueueSize());
    }

    @Test
    @DisplayName("Extended 429 backoff cancels obsolete pre-backoff timer and early wakeup during backoff reschedules cleanly")
    void testExtended429BackoffAndEarlyWakeupRescheduling() {
        when(aiConfig.getGlobalMaxRequestsPerMinute()).thenReturn(0);
        when(aiConfig.getMaxConcurrentRequests()).thenReturn(3);

        List<Runnable> scheduledCallbacks = new ArrayList<>();
        List<Long> scheduledDelays = new ArrayList<>();
        List<ScheduledFuture<?>> scheduledFutures = new ArrayList<>();
        when(scheduler.schedule(any(Runnable.class), anyLong(), eq(TimeUnit.MILLISECONDS)))
                .thenAnswer(inv -> {
                    scheduledCallbacks.add(inv.getArgument(0));
                    scheduledDelays.add(inv.getArgument(1));
                    ScheduledFuture<?> future = mock(ScheduledFuture.class);
                    when(future.isDone()).thenReturn(false);
                    scheduledFutures.add(future);
                    return future;
                });

        // 1st 429 -> 5s backoff (backoffUntil = t + 5000), queue a PLAYER task
        controller.recordUpstreamRateLimit(0);
        AtomicInteger runs = new AtomicInteger();
        assertEquals(AiTrafficController.SubmitResult.QUEUED,
                controller.submit(UUID.randomUUID(), AiTrafficController.Priority.PLAYER, () -> {
                    runs.incrementAndGet();
                    return CompletableFuture.completedFuture("ok");
                }).result());

        assertEquals(1, scheduledCallbacks.size());
        assertEquals(5_000L, scheduledDelays.get(0));

        // At +1000ms, 2nd 429 extends backoff to 10s (backoffUntil = now + 10000) -> obsolete 5s timer cancelled & rescheduled for 10s
        clock.addAndGet(1_000L);
        controller.recordUpstreamRateLimit(0);
        verify(scheduledFutures.get(0)).cancel(false);
        assertEquals(2, scheduledCallbacks.size());
        assertEquals(10_000L, scheduledDelays.get(1));

        // Simulate callback #2 waking early at +6000ms (still 4000ms before backoffUntil) -> MUST reschedule for remaining 4000ms
        clock.addAndGet(6_000L);
        scheduledCallbacks.get(1).run();
        assertEquals(0, runs.get());
        assertEquals(1, controller.getPendingQueueSize());
        assertEquals(3, scheduledCallbacks.size(), "Early wakeup during active backoff must schedule new drain");
        assertEquals(4_000L, scheduledDelays.get(2));

        // Advance remaining 4000ms and invoke callback #3 -> queued request drains
        clock.addAndGet(4_000L);
        scheduledCallbacks.get(2).run();
        assertEquals(1, runs.get());
        assertEquals(0, controller.getPendingQueueSize());
    }

    @Test
    @DisplayName("Queue-full drops AMBIENT above 50% capacity and refunds player token when queue is completely full")
    void testAmbientSheddingAndQueueFullTokenRefund() {
        when(aiConfig.getMaxConcurrentRequests()).thenReturn(1);
        when(aiConfig.getGlobalMaxRequestsPerMinute()).thenReturn(0);
        when(aiConfig.getMaxQueuedRequests()).thenReturn(4);
        when(aiConfig.getPlayerBurstCapacity()).thenReturn(1);
        when(aiConfig.getPlayerRefillPerMinute()).thenReturn(12);

        CompletableFuture<String> blocker = new CompletableFuture<>();
        assertEquals(AiTrafficController.SubmitResult.ACCEPTED,
                controller.submit(UUID.randomUUID(), AiTrafficController.Priority.PLAYER, () -> blocker).result());

        // Fill queue to 50% (2 of 4)
        assertEquals(AiTrafficController.SubmitResult.QUEUED,
                controller.submit(UUID.randomUUID(), AiTrafficController.Priority.PLAYER, () -> CompletableFuture.completedFuture("1")).result());
        assertEquals(AiTrafficController.SubmitResult.QUEUED,
                controller.submit(UUID.randomUUID(), AiTrafficController.Priority.PLAYER, () -> CompletableFuture.completedFuture("2")).result());

        // At exactly 50% (2/4), AMBIENT is still allowed (becomes 3/4 = 75%)
        assertEquals(AiTrafficController.SubmitResult.QUEUED,
                controller.submit(null, AiTrafficController.Priority.AMBIENT, () -> CompletableFuture.completedFuture("amb1")).result());
        assertEquals(3, controller.getPendingQueueSize());

        // At >50% (3/4), AMBIENT is cleanly dropped to preserve remaining slot for real players
        AiTrafficController.DispatchDecision ambientDrop = controller.submit(
                null, AiTrafficController.Priority.AMBIENT, () -> CompletableFuture.completedFuture("amb2"));
        assertEquals(AiTrafficController.SubmitResult.QUEUE_FULL, ambientDrop.result());
        assertEquals(3, controller.getPendingQueueSize());

        // Real player takes the 4th (final) queue slot
        assertEquals(AiTrafficController.SubmitResult.QUEUED,
                controller.submit(UUID.randomUUID(), AiTrafficController.Priority.PLAYER, () -> CompletableFuture.completedFuture("4")).result());
        assertEquals(4, controller.getPendingQueueSize());

        // Another real player (with burst=1) hits QUEUE_FULL -> player's token MUST be refunded!
        UUID refundedPlayer = UUID.randomUUID();
        AiTrafficController.DispatchDecision fullDecision = controller.submit(
                refundedPlayer, AiTrafficController.Priority.PLAYER, () -> CompletableFuture.completedFuture("overflow"));
        assertEquals(AiTrafficController.SubmitResult.QUEUE_FULL, fullDecision.result());
        assertTrue(fullDecision.retryAfterSeconds() >= 1);

        // Drain the blocker so queue empties; refundedPlayer must immediately succeed without waiting 5s
        blocker.complete("done");
        assertEquals(0, controller.getPendingQueueSize());
        AiTrafficController.DispatchDecision retryAfterRefund = controller.submit(
                refundedPlayer, AiTrafficController.Priority.PLAYER, () -> CompletableFuture.completedFuture("ok"));
        assertEquals(AiTrafficController.SubmitResult.ACCEPTED, retryAfterRefund.result(),
                "Player token must be refunded on QUEUE_FULL so player is not unfairly throttled");
    }

    @Test
    @DisplayName("Upstream HTTP 429 triggers exponential backoff (5s->10s->20s->30s, Retry-After clamped <=60s), pauses AMBIENT, queues HELP/PLAYER, and recovers on success")
    void testUpstream429ExponentialBackoffAndRecovery() {
        when(aiConfig.getGlobalMaxRequestsPerMinute()).thenReturn(0);
        when(aiConfig.getMaxQueuedRequests()).thenReturn(2);

        // 1st 429 -> 5s backoff
        controller.recordUpstreamRateLimit(0);
        assertTrue(controller.isInGlobalBackoff());
        assertEquals(5_000L, controller.getBackoffRemainingMs());
        assertEquals(1, logRecords.stream().filter(r -> r.getLevel() == Level.WARNING).count());

        // AMBIENT rejected immediately with GLOBAL_BACKOFF
        AiTrafficController.DispatchDecision amb = controller.submit(
                null, AiTrafficController.Priority.AMBIENT, () -> CompletableFuture.completedFuture("amb"));
        assertEquals(AiTrafficController.SubmitResult.GLOBAL_BACKOFF, amb.result());
        assertEquals(5, amb.retryAfterSeconds());

        // HELP and PLAYER are queued during backoff
        AtomicInteger executed = new AtomicInteger();
        assertEquals(AiTrafficController.SubmitResult.QUEUED,
                controller.submit(UUID.randomUUID(), AiTrafficController.Priority.HELP, () -> {
                    executed.incrementAndGet();
                    return CompletableFuture.completedFuture("help");
                }).result());
        assertEquals(AiTrafficController.SubmitResult.QUEUED,
                controller.submit(UUID.randomUUID(), AiTrafficController.Priority.PLAYER, () -> {
                    executed.incrementAndGet();
                    return CompletableFuture.completedFuture("player");
                }).result());
        assertEquals(0, executed.get());

        // Queue full during backoff -> GLOBAL_BACKOFF and token refunded
        // Use slow refill (1/min = 1 token/60s) so advancing 5s cannot refill a token unless genuinely refunded
        UUID overflowPlayer = UUID.randomUUID();
        when(aiConfig.getPlayerBurstCapacity()).thenReturn(1);
        when(aiConfig.getPlayerRefillPerMinute()).thenReturn(1);
        AiTrafficController.DispatchDecision overflow = controller.submit(
                overflowPlayer, AiTrafficController.Priority.PLAYER, () -> CompletableFuture.completedFuture("overflow"));
        assertEquals(AiTrafficController.SubmitResult.GLOBAL_BACKOFF, overflow.result());

        // Advance past 5s and drain -> queued tasks execute
        clock.addAndGet(5_000L);
        controller.drainQueue();
        assertEquals(2, executed.get());
        assertFalse(controller.isInGlobalBackoff());

        // Overflow player still has refunded token
        assertEquals(AiTrafficController.SubmitResult.ACCEPTED,
                controller.submit(overflowPlayer, AiTrafficController.Priority.PLAYER, () -> CompletableFuture.completedFuture("ok")).result());

        // Consecutive 429s escalate: 10s -> 20s -> 30s -> 30s
        controller.recordUpstreamRateLimit(0);
        assertEquals(10_000L, controller.getBackoffRemainingMs());

        clock.addAndGet(10_000L);
        controller.recordUpstreamRateLimit(0);
        assertEquals(20_000L, controller.getBackoffRemainingMs());

        clock.addAndGet(20_000L);
        controller.recordUpstreamRateLimit(0);
        assertEquals(30_000L, controller.getBackoffRemainingMs());

        clock.addAndGet(30_000L);
        controller.recordUpstreamRateLimit(0);
        assertEquals(30_000L, controller.getBackoffRemainingMs());

        // Recovery resets escalation back to 5s
        clock.addAndGet(30_000L);
        controller.recordUpstreamSuccess();
        controller.recordUpstreamRateLimit(0);
        assertEquals(5_000L, controller.getBackoffRemainingMs());

        // Explicit Retry-After is honored and clamped to <= 60s
        clock.addAndGet(5_000L);
        controller.recordUpstreamRateLimit(120);
        assertEquals(60_000L, controller.getBackoffRemainingMs());
    }

    @Test
    @DisplayName("Help FAQ cache supports hit, TTL expiry, disabled TTL <= 0, 200-entry LRU bound, and reset()")
    void testHelpCacheTtlBoundAndReset() {
        controller.cacheHelpResponse("how to claim land", "Use a golden shovel!");
        assertEquals("Use a golden shovel!", controller.getCachedHelpResponse("how to claim land"));

        // Before TTL (299s) -> still cached
        clock.addAndGet(299_000L);
        assertEquals("Use a golden shovel!", controller.getCachedHelpResponse("how to claim land"));

        // At TTL (300s) -> expired
        clock.addAndGet(1_000L);
        assertNull(controller.getCachedHelpResponse("how to claim land"));

        // LRU cap at 200 entries
        for (int i = 0; i < 205; i++) {
            controller.cacheHelpResponse("q" + i, "a" + i);
        }
        assertNull(controller.getCachedHelpResponse("q0"), "Oldest entry beyond 200 must be evicted");
        assertEquals("a204", controller.getCachedHelpResponse("q204"));

        // TTL <= 0 disables cache
        when(aiConfig.getHelpCacheTtlSeconds()).thenReturn(0);
        assertNull(controller.getCachedHelpResponse("q204"));
        controller.cacheHelpResponse("disabled-key", "value");
        when(aiConfig.getHelpCacheTtlSeconds()).thenReturn(300);
        assertNull(controller.getCachedHelpResponse("disabled-key"));

        // reset() clears cache, backoff, and buckets
        controller.recordUpstreamRateLimit(15);
        controller.reset();
        assertFalse(controller.isInGlobalBackoff());
        assertNull(controller.getCachedHelpResponse("q204"));
    }

    @AfterEach
    void tearDown() {
        DebugLogger.setDebugEnabled(false);
    }

    @Test
    @DisplayName("5-tier Priority drains HELP > PLAYER > BEHAVIOR_BATCH > AMBIENT > PROFILE_LEARN and treats system traffic uniformly")
    void testFiveTierPriorityAndSystemTraffic() {
        DebugLogger.setDebugEnabled(true);
        when(aiConfig.getMaxConcurrentRequests()).thenReturn(1);
        when(aiConfig.getGlobalMaxRequestsPerMinute()).thenReturn(0);
        when(aiConfig.getMaxQueuedRequests()).thenReturn(10);

        CompletableFuture<String> blocker = new CompletableFuture<>();
        assertEquals(AiTrafficController.SubmitResult.ACCEPTED,
                controller.submit(UUID.randomUUID(), AiTrafficController.Priority.PLAYER, () -> blocker).result());

        List<String> order = new ArrayList<>();
        assertEquals(AiTrafficController.SubmitResult.QUEUED,
                controller.submit(null, AiTrafficController.Priority.PROFILE_LEARN, () -> {
                    order.add("LEARN");
                    return CompletableFuture.completedFuture("ok");
                }).result());
        assertEquals(AiTrafficController.SubmitResult.QUEUED,
                controller.submit(null, AiTrafficController.Priority.AMBIENT, () -> {
                    order.add("AMBIENT");
                    return CompletableFuture.completedFuture("ok");
                }).result());
        assertEquals(AiTrafficController.SubmitResult.QUEUED,
                controller.submit(null, AiTrafficController.Priority.BEHAVIOR_BATCH, () -> {
                    order.add("BATCH");
                    return CompletableFuture.completedFuture("ok");
                }).result());
        assertEquals(AiTrafficController.SubmitResult.QUEUED,
                controller.submit(UUID.randomUUID(), AiTrafficController.Priority.PLAYER, () -> {
                    order.add("PLAYER");
                    return CompletableFuture.completedFuture("ok");
                }).result());
        assertEquals(AiTrafficController.SubmitResult.QUEUED,
                controller.submit(UUID.randomUUID(), AiTrafficController.Priority.HELP, () -> {
                    order.add("HELP");
                    return CompletableFuture.completedFuture("ok");
                }).result());

        blocker.complete("done");
        assertEquals(List.of("HELP", "PLAYER", "BATCH", "AMBIENT", "LEARN"), order);
        assertTrue(logRecords.stream().anyMatch(r -> r.getMessage() != null && r.getMessage().contains("[AI-TRAFFIC]")));

        // System traffic (BEHAVIOR_BATCH / PROFILE_LEARN) pauses during 429 backoff
        controller.recordUpstreamRateLimit(5);
        assertEquals(AiTrafficController.SubmitResult.GLOBAL_BACKOFF,
                controller.submit(null, AiTrafficController.Priority.BEHAVIOR_BATCH,
                        () -> CompletableFuture.completedFuture("batch")).result());
        assertEquals(AiTrafficController.SubmitResult.GLOBAL_BACKOFF,
                controller.submit(null, AiTrafficController.Priority.PROFILE_LEARN,
                        () -> CompletableFuture.completedFuture("learn")).result());
    }

    @Test
    @DisplayName("Throwing or null-returning work supplier releases permit cleanly and shutdown stops scheduler")
    void testExceptionReleasesPermitAndShutdown() {
        when(aiConfig.getMaxConcurrentRequests()).thenReturn(1);
        when(aiConfig.getGlobalMaxRequestsPerMinute()).thenReturn(0);

        AiTrafficController.DispatchDecision throwing = controller.submit(
                UUID.randomUUID(), AiTrafficController.Priority.PLAYER, () -> {
                    throw new RuntimeException("boom");
                });
        assertEquals(AiTrafficController.SubmitResult.ACCEPTED, throwing.result());
        assertEquals(0, controller.getInFlightCount(), "Permit must be released when supplier throws");

        AiTrafficController.DispatchDecision nullFuture = controller.submit(
                UUID.randomUUID(), AiTrafficController.Priority.PLAYER, () -> null);
        assertEquals(AiTrafficController.SubmitResult.ACCEPTED, nullFuture.result());
        assertEquals(0, controller.getInFlightCount(), "Permit must be released when supplier returns null");

        controller.shutdown();
        verify(scheduler).shutdownNow();
        assertEquals(AiTrafficController.SubmitResult.GLOBAL_BACKOFF,
                controller.submit(UUID.randomUUID(), AiTrafficController.Priority.HELP,
                        () -> CompletableFuture.completedFuture("after")).result());
    }
}
