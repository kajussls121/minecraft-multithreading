package com.mcmt.multithreading.async;

import javax.annotation.Nullable;
import net.minecraft.world.level.pathfinder.Path;

/**
 * Implemented onto {@code net.minecraft.world.entity.ai.navigation.PathNavigation} by
 * {@code PathNavigationAccessMixin}.
 *
 * <p>Vanilla has no setter for the current path, and installing the finished search means
 * replacing the placeholder the mob is holding. The identity check keeps that safe: if the
 * mob stopped, was redirected, or already received a synchronous path in the meantime,
 * the stored path is no longer our placeholder and the result is dropped.
 */
public interface PathNavigationAccess {

    @Nullable
    Path mcmt$currentPath();

    /** @return {@code true} when {@code expected} was the current path and has been replaced */
    boolean mcmt$replacePath(Path expected, @Nullable Path replacement);
}
