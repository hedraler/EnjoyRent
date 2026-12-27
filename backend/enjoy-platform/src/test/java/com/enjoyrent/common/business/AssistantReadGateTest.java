package com.enjoyrent.common.business;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AssistantReadGateTest {
    @Test void shortBurstWaitsWithNoExtraProviderSlots() throws Exception {
        var gate = new AssistantReadGate(2, 1200);
        var active = new AtomicInteger();
        var maximum = new AtomicInteger();
        var first = new CountDownLatch(2);
        var other = new CountDownLatch(6);
        var proceed = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var work = new java.util.ArrayList<Future<Boolean>>();
            for (int i = 0; i < 8; ++i) work.add(pool.submit(() -> {
                other.countDown();
                if (!gate.enter()) return false;
                try {
                    maximum.accumulateAndGet(active.incrementAndGet(), Math::max);
                    first.countDown();
                    return proceed.await(3, TimeUnit.SECONDS);
                } finally {
                    active.decrementAndGet();
                    gate.leave();
                }
            }));
            assertTrue(other.await(2, TimeUnit.SECONDS));
            assertTrue(first.await(2, TimeUnit.SECONDS));
            proceed.countDown();
            for (var item : work) assertTrue(item.get(2, TimeUnit.SECONDS));
            assertEquals(2, maximum.get());
        }
    }

    @Test void interruptionAndTimeoutDoNotInflatePermits() throws Exception {
        var gate = new AssistantReadGate(1, 25);
        assertTrue(gate.enter());
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            assertTrue(pool.submit(() -> {
                Thread.currentThread().interrupt();
                return !gate.enter() && Thread.currentThread().isInterrupted();
            }).get(2, TimeUnit.SECONDS));
            assertFalse(pool.submit(gate::enter).get(2, TimeUnit.SECONDS));
        } finally {
            gate.leave();
        }
        assertTrue(gate.enter());
        assertFalse(gate.enter());
        gate.leave();
        assertThrows(IllegalArgumentException.class, () -> new AssistantReadGate(0, 200));
        assertThrows(IllegalArgumentException.class, () -> new AssistantReadGate(2, 5000));
    }
}
