package com.mcmt.multithreading.config;

/**
 * How much pathfinding code this mod is willing to run on worker threads.
 *
 * <p>Ordered from most conservative to most permissive; the config compares by
 * {@link #ordinal()}.
 */
public enum PathfindingTier {

    /**
     * Only exactly vanilla {@code GroundPathNavigation} instances with a plain
     * {@code PathFinder} and a {@code WalkNodeEvaluator}, on vanilla mob classes.
     * Vanilla's walking evaluator keeps all of its state in the evaluator itself and its
     * {@code prepare}/{@code done} hooks on {@code Mob} are empty, so nothing off-thread
     * writes to the mob or the level.
     */
    SAFE,

    /**
     * Any navigation, evaluator and mob from {@code net.minecraft.*}, still with a plain
     * {@code PathFinder}. This admits swimming and flying vanilla mobs. Their evaluators
     * run {@code prepare}/{@code done} on the worker too, which touches the mob, so use it
     * only if you accept the (small, documented) risk.
     */
    VANILLA,

    /**
     * No class checks at all: modded navigations, evaluators, path finder subclasses and
     * mobs all get dispatched. Nothing is verified about that code. Keep backups.
     */
    ALL
}
