package com.mcmt.multithreading.api;

import com.mcmt.multithreading.async.AsyncPathService;
import com.mcmt.multithreading.metrics.MtMetrics;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Public entry point for other mods.
 *
 * <h2>Contract</h2>
 * Work submitted here runs on a worker thread while the server thread keeps ticking, so the
 * job <strong>must not touch game state</strong>: no client or server level, no entities, no
 * chunk or block-entity data, no registries being mutated, no rendering, no networking, no
 * {@code MinecraftServer} calls that expect the server thread. Reading plain immutable or
 * synchronized data that you own is fine.
 *
 * <p>The pool is small and bounded on purpose. Submit independent units of work - one job per
 * chunk, per mob, per item - not one job that internally fans out. If the pool is full the
 * job runs on the calling thread instead of being dropped, so a submission never fails
 * because of pool pressure; it can therefore block the calling thread for as long as the job
 * takes.
 *
 * <p>Results arrive through a {@link CompletableFuture}. Do not touch the game from the
 * future's completion thread either: mark a flag, push to a queue you drain in a tick
 * handler, or hop back with {@code MinecraftServer#execute} before changing anything.
 *
 * <pre>{@code
 * Multithreading.submit("my-mod:scan", () -> expensivePureComputation(input))
 *         .thenAcceptAsync(result -> server.execute(() -> apply(result)), server);
 * }</pre>
 */
public final class Multithreading {

    private Multithreading() {
    }

    /** Number of worker threads, or {@code 0} when no server (and therefore no pool) is running. */
    public static int workerCount() {
        return AsyncPathService.workerCount();
    }

    /** Whether the calling thread is one of this mod's workers. */
    public static boolean isWorkerThread() {
        return AsyncPathService.isWorkerThread();
    }

    /**
     * Submits a job for asynchronous execution.
     *
     * @param label short description used in log messages when the job throws
     * @return a future completed with the job's value, or completed exceptionally with
     *         whatever the job threw
     */
    public static <T> CompletableFuture<T> submit(String label, Supplier<T> job) {
        return AsyncPathService.submit(label, job);
    }

    /** Fire-and-forget variant of {@link #submit(String, Supplier)}. */
    public static CompletableFuture<Void> run(String label, Runnable job) {
        return AsyncPathService.submit(label, () -> {
            job.run();
            return null;
        });
    }

    /** Live pathfinding counters; all zero when no pool is running. */
    public static MtMetrics.Snapshot stats() {
        return AsyncPathService.stats();
    }
}
