package com.mcmt.multithreading.async;

import com.mcmt.multithreading.concurrent.WorkerPool;
import com.mcmt.multithreading.config.MultithreadingConfig;
import com.mcmt.multithreading.metrics.MtMetrics;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathFinder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Owns the worker pool and the async mob pathfinding pipeline.
 *
 * <h2>How a search leaves the server thread</h2>
 * <ol>
 *   <li>{@code PathNavigation} builds a {@code PathNavigationRegion} on the server thread -
 *       that step touches the chunk source and must stay there.</li>
 *   <li>{@code PathFinder#findPath} is intercepted. If the search is eligible, a worker is
 *       given the finder and the region, and the mob is handed a one-node <em>placeholder</em>
 *       path for the tick(s) the search runs.</li>
 *   <li>At the end of each server tick, finished searches are installed into their
 *       navigation, but only if the navigation is still holding our placeholder.</li>
 * </ol>
 *
 * <h2>Why the placeholder</h2>
 * Vanilla's {@code PathNavigation#moveTo} only stores the speed modifier when the path is
 * non-null and non-empty, and {@code moveTo} keeps the object it already holds when
 * {@code Path#sameAs} says the paths are equivalent. Returning {@code null} while a search is
 * pending would leave the mob with a path it cannot walk (speed 0); returning a new object
 * each tick would be discarded by {@code sameAs}. So one placeholder is created per request,
 * handed out for every repeat request until the search lands, and reset to its first node so
 * vanilla still treats it as a path that has not started yet.
 *
 * <h2>Safety model</h2>
 * <ul>
 *   <li>One search per {@code PathFinder} at a time. A finder is created per navigation and
 *       owned by one mob, so no two workers ever share the finder's scratch arrays.</li>
 *   <li>The only state the worker reads outside the finder is the region, which is a
 *       read-only view over <em>live</em> chunks: a block change made by the server thread
 *       while a search runs can be observed by the worker. It cannot corrupt anything, but it
 *       can make the returned path reflect a world a tick or two out of date.</li>
 *   <li>The worker never touches the level's profiler (the region returns an inactive
 *       profiler off-thread), never loads chunks and, at the default tier, never mutates the
 *       mob.</li>
 *   <li>Anything thrown on a worker is caught, counted and logged once per exception type;
 *       the mob gets vanilla behaviour on its next request.</li>
 *   <li>A finder is only marked free again once the worker that used it has returned, so a
 *       timed-out search can never overlap the next search for the same mob.</li>
 * </ul>
 */
public final class AsyncPathService {

    private static final Logger LOGGER = LoggerFactory.getLogger("Multithreading/Pathfinding");

    /**
     * True while the current thread executes one of our worker tasks. The dispatch hook
     * checks it so a worker re-entering vanilla {@code findPath} is not dispatched again.
     */
    private static final ThreadLocal<Boolean> ON_WORKER = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private static final AtomicReference<AsyncPathService> CURRENT = new AtomicReference<>();

    private final WorkerPool workers;
    private final MtMetrics metrics = new MtMetrics();
    private final Semaphore admission;
    private final Set<PathRequest> inFlight = ConcurrentHashMap.newKeySet();
    private final Set<String> reportedFailures = ConcurrentHashMap.newKeySet();
    private final AtomicInteger tick = new AtomicInteger();
    private int lastStatsLogTick = -600;

    private AsyncPathService(int threads, int maxInFlight) {
        this.workers = WorkerPool.create(threads, Math.max(16, threads * 8));
        this.admission = new Semaphore(maxInFlight, true);
    }

    // ------------------------------------------------------------------ lifecycle

    public static void start(MinecraftServer server) {
        stop();
        if (!MultithreadingConfig.isEnabled()) {
            LOGGER.info("Multithreading is disabled in the config; no worker pool started.");
            return;
        }
        MultithreadingConfig.logSummary();
        AsyncPathService service = new AsyncPathService(
                MultithreadingConfig.workerThreads(),
                MultithreadingConfig.maxInFlight());
        CURRENT.set(service);
        LOGGER.info(
                "Worker pool started: {} thread(s), up to {} path searches in flight.",
                service.workers.threads(),
                MultithreadingConfig.maxInFlight());
    }

    public static void stop() {
        AsyncPathService service = CURRENT.getAndSet(null);
        if (service != null) {
            service.shutdown();
        }
    }

    private void shutdown() {
        for (PathRequest request : List.copyOf(this.inFlight)) {
            request.abandoned = true;
            request.future.cancel(false);
            request.claimRelease();
        }
        this.inFlight.clear();
        this.workers.close();
        LOGGER.info("Worker pool stopped. {}", this.metrics.snapshot());
    }

    public static boolean isWorkerThread() {
        return ON_WORKER.get();
    }

    public static int workerCount() {
        AsyncPathService service = CURRENT.get();
        return service == null ? 0 : service.workers.threads();
    }

    public static MtMetrics.Snapshot stats() {
        AsyncPathService service = CURRENT.get();
        return service == null
                ? new MtMetrics.Snapshot(0, 0, 0, 0, 0, 0, 0, 0.0, 0.0, 0)
                : service.metrics.snapshot();
    }

    public static boolean isRunning() {
        return CURRENT.get() != null;
    }

    public static int inFlightCount() {
        AsyncPathService service = CURRENT.get();
        return service == null ? 0 : service.metrics.inFlight();
    }

    public static int queuedCount() {
        AsyncPathService service = CURRENT.get();
        return service == null ? 0 : service.workers.queued();
    }

    public static int rejectionCount() {
        AsyncPathService service = CURRENT.get();
        return service == null ? 0 : service.workers.rejections();
    }

    // ------------------------------------------------------------------ dispatch hook

    /**
     * Called by {@code PathFinderMixin} at the head of {@code PathFinder#findPath}.
     *
     * @return a placeholder path when the search was handed to a worker, {@code null} when
     *         vanilla should run the search on the calling thread
     */
    @Nullable
    public static Path dispatch(
            PathFinder finder,
            PathNavigationRegion region,
            Mob mob,
            Set<BlockPos> targets,
            float maxDistance,
            int accuracy,
            float followRange) {

        if (isWorkerThread()) {
            return null;
        }
        AsyncPathService service = CURRENT.get();
        if (service == null) {
            return null;
        }
        return service.tryDispatch(finder, region, mob, targets, maxDistance, accuracy, followRange);
    }

    @Nullable
    private Path tryDispatch(
            PathFinder finder,
            PathNavigationRegion region,
            Mob mob,
            Set<BlockPos> targets,
            float maxDistance,
            int accuracy,
            float followRange) {

        if (!MultithreadingConfig.isAsyncPathfindingEnabled() || targets.isEmpty()) {
            return null;
        }

        AsyncPathFinder finderState = (AsyncPathFinder) finder;

        if (finderState.mcmt$inFlight()) {
            // The mob asked again before its previous search finished. Hand back the same
            // placeholder object (rewound to its first node) so that moveTo keeps it and the
            // finished result still matches the path the mob is holding.
            Path pending = finderState.mcmt$placeholder();
            if (pending == null) {
                return null;
            }
            pending.setNextNodeIndex(0);
            return pending;
        }

        PathNavigation navigation = mob.getNavigation();
        if (navigation == null || !PathAdmission.accepts(mob, navigation, finder, targets)) {
            return null;
        }

        if (!this.admission.tryAcquire()) {
            this.metrics.recordRejected();
            return null;
        }

        Path placeholder = createPlaceholder(mob, targets);
        if (placeholder == null) {
            this.admission.release();
            return null;
        }

        Set<BlockPos> snapshot = Set.copyOf(targets);
        finderState.mcmt$startRequest(placeholder);

        PathRequest request = new PathRequest(
                finderState,
                navigation,
                mob,
                placeholder,
                snapshot,
                this.tick.get());
        this.inFlight.add(request);

        boolean accepted = this.workers.tryExecute(() -> runSearch(request, region, maxDistance, accuracy, followRange));
        if (!accepted) {
            release(request);
            this.metrics.recordRejected();
            return null;
        }

        this.metrics.recordDispatched();
        return placeholder;
    }

    /**
     * A one-node path sitting exactly where the mob stands.
     *
     * <p>It has to look like a plausible path to vanilla's navigation (non-null, non-empty,
     * a target, {@code canReach() == true}) so that {@code moveTo} stores the speed modifier
     * and brain-based mobs do not decide the destination is unreachable. It has to be
     * harmless to follow, which is why the single node is the mob's own block position.
     */
    @Nullable
    private static Path createPlaceholder(Mob mob, Set<BlockPos> targets) {
        BlockPos target = PathAdmission.firstTarget(targets);
        if (target == null) {
            return null;
        }
        BlockPos from = mob.blockPosition();
        List<Node> nodes = new ArrayList<>(1);
        nodes.add(new Node(from.getX(), from.getY(), from.getZ()));
        return new Path(nodes, target, true);
    }

    // ------------------------------------------------------------------ worker side

    private void runSearch(
            PathRequest request,
            PathNavigationRegion region,
            float maxDistance,
            int accuracy,
            float followRange) {

        ON_WORKER.set(Boolean.TRUE);
        Path result = null;
        Throwable error = null;
        long start = System.nanoTime();
        try {
            result = request.finderState.mcmt$runSearch(
                    region,
                    request.mob,
                    request.targets,
                    maxDistance,
                    accuracy,
                    followRange);
        } catch (Throwable t) {
            error = t;
        } finally {
            ON_WORKER.set(Boolean.FALSE);
            this.metrics.recordSearch(System.nanoTime() - start);
        }

        // Publish completion in this order: the server thread must never observe a finished
        // future while this worker is still touching the finder.
        request.workerFinished = true;

        if (error != null) {
            request.future.completeExceptionally(error);
        } else {
            request.future.complete(result);
        }

        if (request.abandoned) {
            // The server thread gave up on this request (timeout or shutdown) while we were
            // still searching; the finder and the permit are ours to release.
            release(request);
        }
    }

    // ------------------------------------------------------------------ server side

    public static void onServerTick(MinecraftServer server) {
        AsyncPathService service = CURRENT.get();
        if (service != null) {
            service.collectFinished();
        }
    }

    private void collectFinished() {
        int now = this.tick.incrementAndGet();
        int timeout = MultithreadingConfig.pathfindingTimeoutTicks();

        for (PathRequest request : this.inFlight) {
            if (request.abandoned) {
                continue;
            }

            if (!request.future.isDone()) {
                if (now - request.submittedTick > timeout) {
                    request.abandoned = true;
                    this.metrics.recordTimedOut();
                    request.future.cancel(false);
                    if (request.workerFinished) {
                        release(request);
                    }
                }
                continue;
            }

            Path result = null;
            Throwable error = null;
            try {
                result = request.future.join();
            } catch (CompletionException e) {
                error = e.getCause() != null ? e.getCause() : e;
            } catch (CancellationException e) {
                release(request);
                continue;
            }

            if (error != null) {
                reportFailure(error);
                this.metrics.recordFailed();
                release(request);
                clearPlaceholder(request);
            } else {
                install(request, result);
            }
        }

        if (MultithreadingConfig.logStats() && now - this.lastStatsLogTick >= 600) {
            this.lastStatsLogTick = now;
            LOGGER.info("Pathfinding stats: {}", this.metrics.snapshot());
        }
    }

    private void install(PathRequest request, @Nullable Path result) {
        PathNavigationAccess access = (PathNavigationAccess) request.navigation;
        Path current = access.mcmt$currentPath();
        release(request);

        if (current != request.placeholder) {
            // The mob stopped, was redirected, or already got a synchronous path.
            this.metrics.recordDiscarded();
            return;
        }
        if (request.mob.isRemoved() || !request.mob.isAlive()) {
            this.metrics.recordDiscarded();
            return;
        }
        access.mcmt$replacePath(request.placeholder, result);
        if (result != null) {
            this.metrics.recordInstalled();
        } else {
            this.metrics.recordDiscarded();
        }
    }

    private void clearPlaceholder(PathRequest request) {
        PathNavigationAccess access = (PathNavigationAccess) request.navigation;
        access.mcmt$replacePath(request.placeholder, null);
        this.metrics.recordDiscarded();
    }

    /** Frees the finder and one admission permit, exactly once per request. */
    private void release(PathRequest request) {
        if (!request.claimRelease()) {
            return;
        }
        this.inFlight.remove(request);
        request.finderState.mcmt$endRequest();
        this.admission.release();
        this.metrics.recordInFlightFinished();
    }

    private void reportFailure(Throwable error) {
        String key = error.getClass().getName();
        if (this.reportedFailures.add(key)) {
            LOGGER.warn(
                    "A path search threw on a worker; affected mobs fall back to vanilla pathfinding. "
                            + "This message is logged once per exception type.",
                    error);
        }
    }

    // ------------------------------------------------------------------ external API

    public static <T> CompletableFuture<T> submit(String label, Supplier<T> job) {
        AsyncPathService service = CURRENT.get();
        if (service == null) {
            return runInline(job);
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        boolean accepted = service.workers.tryExecute(() -> {
            ON_WORKER.set(Boolean.TRUE);
            try {
                future.complete(job.get());
            } catch (Throwable t) {
                future.completeExceptionally(t);
            } finally {
                ON_WORKER.set(Boolean.FALSE);
            }
        });
        if (!accepted) {
            return runInline(job);
        }
        return future;
    }

    private static <T> CompletableFuture<T> runInline(Supplier<T> job) {
        try {
            return CompletableFuture.completedFuture(job.get());
        } catch (Throwable t) {
            return CompletableFuture.failedFuture(t);
        }
    }
}
