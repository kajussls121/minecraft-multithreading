package com.mcmt.multithreading.async;

import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.pathfinder.Path;

/** One path search that has been handed to a worker. */
final class PathRequest {

    final AsyncPathFinder finderState;
    final PathNavigation navigation;
    final Mob mob;
    final Path placeholder;
    final Set<BlockPos> targets;
    final int submittedTick;
    final CompletableFuture<Path> future = new CompletableFuture<>();

    /**
     * Set by the worker after the search returns and before the future is completed, so the
     * server thread never sees a completed future while the worker still holds the finder.
     */
    volatile boolean workerFinished;

    /** Set by the server thread when the request timed out; the worker releases it. */
    volatile boolean abandoned;

    /** Guards finder state and semaphore release so exactly one side performs it. */
    private final AtomicBoolean released = new AtomicBoolean();

    PathRequest(
            AsyncPathFinder finderState,
            PathNavigation navigation,
            Mob mob,
            Path placeholder,
            Set<BlockPos> targets,
            int submittedTick) {
        this.finderState = finderState;
        this.navigation = navigation;
        this.mob = mob;
        this.placeholder = placeholder;
        this.targets = targets;
        this.submittedTick = submittedTick;
    }

    /** @return {@code true} for the single caller that has to undo the request's reservations */
    boolean claimRelease() {
        return this.released.compareAndSet(false, true);
    }
}
