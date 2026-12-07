package com.mcmt.multithreading.metrics;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Counters for the pathfinding pipeline. Everything here is lock free; the server thread
 * increments the outcome counters and workers add their own timing samples, so the stats
 * are eventually consistent rather than exact at any single instant.
 */
public final class MtMetrics {

    private final LongAdder dispatched = new LongAdder();
    private final LongAdder installed = new LongAdder();
    private final LongAdder discarded = new LongAdder();
    private final LongAdder failed = new LongAdder();
    private final LongAdder timedOut = new LongAdder();
    private final LongAdder rejected = new LongAdder();
    private final LongAdder searches = new LongAdder();
    private final LongAdder searchNanos = new LongAdder();
    private final AtomicLong longestSearchNanos = new AtomicLong();
    private final AtomicInteger inFlight = new AtomicInteger();

    public void recordDispatched() {
        this.dispatched.increment();
        this.inFlight.incrementAndGet();
    }

    public void recordInstalled() {
        this.installed.increment();
    }

    public void recordDiscarded() {
        this.discarded.increment();
    }

    public void recordFailed() {
        this.failed.increment();
    }

    public void recordTimedOut() {
        this.timedOut.increment();
    }

    public void recordRejected() {
        this.rejected.increment();
    }

    public void recordInFlightFinished() {
        this.inFlight.updateAndGet(value -> Math.max(0, value - 1));
    }

    /** Called on the worker that ran the search. */
    public void recordSearch(long nanos) {
        this.searches.increment();
        this.searchNanos.add(nanos);
        this.longestSearchNanos.accumulateAndGet(nanos, Math::max);
    }

    public int inFlight() {
        return this.inFlight.get();
    }

    public Snapshot snapshot() {
        long searchCount = this.searches.sum();
        long totalNanos = this.searchNanos.sum();
        return new Snapshot(
                this.dispatched.sum(),
                this.installed.sum(),
                this.discarded.sum(),
                this.failed.sum(),
                this.timedOut.sum(),
                this.rejected.sum(),
                searchCount,
                searchCount == 0 ? 0.0 : (totalNanos / 1_000_000.0) / searchCount,
                this.longestSearchNanos.get() / 1_000_000.0,
                this.inFlight.get());
    }

    /**
     * A point-in-time copy of the counters.
     *
     * @param dispatched  searches handed to a worker
     * @param installed   results that were installed into their navigation
     * @param discarded   results dropped because the mob had already changed its mind
     * @param failed      searches that threw on a worker
     * @param timedOut    searches abandoned after the configured timeout
     * @param rejected    requests that ran synchronously because the pool was full
     * @param searches    searches that actually completed on a worker
     * @param averageSearchMs mean worker search time
     * @param longestSearchMs longest single worker search
     * @param inFlight    searches currently running or queued
     */
    public record Snapshot(
            long dispatched,
            long installed,
            long discarded,
            long failed,
            long timedOut,
            long rejected,
            long searches,
            double averageSearchMs,
            double longestSearchMs,
            int inFlight) {
    }
}
