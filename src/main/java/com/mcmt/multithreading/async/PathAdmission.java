package com.mcmt.multithreading.async;

import com.mcmt.multithreading.config.MultithreadingConfig;
import com.mcmt.multithreading.config.PathfindingTier;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.pathfinder.NodeEvaluator;
import net.minecraft.world.level.pathfinder.PathFinder;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;

/**
 * Decides whether a particular search may leave the server thread.
 *
 * <p>Everything here is a class check rather than a claim about behaviour, because nothing
 * about an arbitrary mod's pathfinding code can be established at runtime. Failing closed
 * costs a synchronous search, which is exactly what vanilla does.
 */
public final class PathAdmission {

    private static final String VANILLA_ENTITY_PREFIX = "net.minecraft.world.entity.";
    private static final String VANILLA_EVALUATOR_PREFIX = "net.minecraft.world.level.pathfinder.";

    private PathAdmission() {
    }

    public static boolean accepts(
            Mob mob,
            PathNavigation navigation,
            PathFinder finder,
            Set<BlockPos> targets) {

        String navName = navigation.getClass().getName();

        // A PathFinder subclass may override the search in ways we cannot inspect.
        if (finder.getClass() != PathFinder.class) {
            return false;
        }

        PathfindingTier tier = MultithreadingConfig.pathfindingTier();

        if (tier == PathfindingTier.SAFE) {
            // Exact class checks: the vanilla walking navigation and evaluator only.
            // Their prepare()/done() run on the worker and touch nothing but evaluator state,
            // and Mob#onPathfindingStart/onPathfindingDone are empty in vanilla.
            if (navigation.getClass() != GroundPathNavigation.class) {
                return false;
            }
            if (mob.getClass().getName().startsWith(VANILLA_ENTITY_PREFIX) == false) {
                return false;
            }
            NodeEvaluator evaluator = navigation.getNodeEvaluator();
            if (evaluator == null || evaluator.getClass() != WalkNodeEvaluator.class) {
                return false;
            }
        } else if (tier == PathfindingTier.VANILLA) {
            if (!mob.getClass().getName().startsWith(VANILLA_ENTITY_PREFIX)) {
                return false;
            }
            if (!navName.startsWith("net.minecraft.world.entity.ai.navigation.")) {
                return false;
            }
            NodeEvaluator evaluator = navigation.getNodeEvaluator();
            if (evaluator != null && !evaluator.getClass().getName().startsWith(VANILLA_EVALUATOR_PREFIX)) {
                return false;
            }
        }

        if (mob.isRemoved() || !mob.isAlive()) {
            return false;
        }
        if (!(mob.level() instanceof ServerLevel)) {
            return false;
        }
        if (mob.getNavigation() != navigation) {
            // Not this mob's navigation: we would have nowhere to install the result.
            return false;
        }

        // Short searches are cheap and the hand-off is not free.
        return nearestTargetDistanceSq(mob, targets) >= MultithreadingConfig.minTargetDistanceSq();
    }

    private static double nearestTargetDistanceSq(Mob mob, Set<BlockPos> targets) {
        BlockPos from = mob.blockPosition();
        double best = Double.MAX_VALUE;
        for (BlockPos target : targets) {
            double distance = from.distSqr(target);
            if (distance < best) {
                best = distance;
            }
        }
        return best;
    }

    /** First target of a request, used as the placeholder path's target. */
    @Nullable
    static BlockPos firstTarget(Set<BlockPos> targets) {
        for (BlockPos target : targets) {
            return target;
        }
        return null;
    }
}
