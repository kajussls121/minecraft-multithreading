package com.mcmt.multithreading.async;

import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.pathfinder.Path;

/**
 * Implemented onto {@code net.minecraft.world.level.pathfinder.PathFinder} by
 * {@code PathFinderMixin}.
 *
 * <p>A {@code PathFinder} is owned by one {@code PathNavigation}, which is owned by one mob,
 * so the state below is per-mob by construction. At most one search per finder is in
 * flight at a time; that is what makes it safe to hand the finder to a worker.
 */
public interface AsyncPathFinder {

    boolean mcmt$inFlight();

    @Nullable
    Path mcmt$placeholder();

    /** Marks a request as in flight and records the path handed to the mob meanwhile. */
    void mcmt$startRequest(Path placeholder);

    /** Clears the in-flight state; must be called exactly once per successful request. */
    void mcmt$endRequest();

    /**
     * Runs the real search. Called on a worker thread, with the dispatch hook bypassed so
     * this executes vanilla's {@code findPath} body.
     */
    @Nullable
    Path mcmt$runSearch(
            PathNavigationRegion region,
            Mob mob,
            Set<BlockPos> targets,
            float maxDistance,
            int accuracy,
            float followRange);
}
