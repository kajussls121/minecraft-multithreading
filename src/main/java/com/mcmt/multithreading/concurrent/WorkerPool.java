package com.mcmt.multithreading.concurrent;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A small fixed pool of named daemon threads with a bounded queue.
 *
 * <p>Bounded and rejecting on purpose: queueing unbounded work turns a burst into latency,
 * and for pathfinding a result that arrives late is worthless because the mob has already
 * asked again. Callers that see a rejection fall back to doing the work inline.
 *
 * <p>Worker threads run one priority step below normal so that, on JVMs and operating
 * systems that honour thread priorities, a busy worker loses a scheduling race with the
 * server thread rather than the other way round.
 */
public final class WorkerPool implements AutoCloseable {

    private static final AtomicInteger POOL_IDS = new AtomicInteger();
    private static final AtomicInteger THREAD_IDS = new AtomicInteger();

    private final int threads;
    private final int queueCapacity;
    private final ThreadPoolExecutor executor;
    private final AtomicInteger rejections = new AtomicInteger();

    private WorkerPool(int threads, int queueCapacity) {
        this.threads = threads;
        this.queueCapacity = queueCapacity;

        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "Multithreading-Worker-" + THREAD_IDS.getAndIncrement());
            thread.setDaemon(true);
            thread.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
            return thread;
        };

        this.executor = new ThreadPoolExecutor(
                threads,
                threads,
                30L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCapacity),
                factory,
                new ThreadPoolExecutor.AbortPolicy());
        this.executor.allowCoreThreadTimeOut(true);
    }

    /**
     * Creates a pool.
     *
     * @param threads       worker count, clamped to at least 1
     * @param queueCapacity how many tasks may wait; 0 means "no queue, reject instead"
     */
    public static WorkerPool create(int threads, int queueCapacity) {
        int workers = Math.max(1, threads);
        int queue = Math.max(1, queueCapacity);
        return new WorkerPool(workers, queue);
    }

    /**
     * Runs {@code task} on a worker if one is free or the queue has room.
     *
     * @return {@code false} when the task was rejected; the caller must then do the work
     *         itself (or drop it) so that behaviour never depends on pool pressure
     */
    public boolean tryExecute(Runnable task) {
        try {
            this.executor.execute(task);
            return true;
        } catch (RejectedExecutionException e) {
            this.rejections.incrementAndGet();
            return false;
        }
    }

    public int threads() {
        return this.threads;
    }

    public int queueCapacity() {
        return this.queueCapacity;
    }

    public int queued() {
        return this.executor.getQueue().size();
    }

    public int active() {
        return this.executor.getActiveCount();
    }

    public long completed() {
        return this.executor.getCompletedTaskCount();
    }

    public int rejections() {
        return this.rejections.get();
    }

    @Override
    public void close() {
        this.executor.shutdownNow();
        try {
            this.executor.awaitTermination(2L, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
