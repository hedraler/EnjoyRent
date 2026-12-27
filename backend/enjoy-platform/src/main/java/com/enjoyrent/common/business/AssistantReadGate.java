package com.enjoyrent.common.business;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** A short FIFO wait absorbs bursts. A timeout or interrupt never owns a permit. */
public final class AssistantReadGate {
    private final Semaphore slots;
    private final int waitMillis;

    public AssistantReadGate(int concurrency, int waitMillis) {
        if (concurrency < 1 || waitMillis < 1 || waitMillis > 1500) {
            throw new IllegalArgumentException("Invalid assistant read budget");
        }
        this.slots = new Semaphore(concurrency, true);
        this.waitMillis = waitMillis;
    }

    public boolean enter() {
        try {
            return slots.tryAcquire(waitMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    public void leave() {
        slots.release();
    }
}
