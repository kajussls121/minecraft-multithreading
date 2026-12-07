package com.mcmt.multithreading.mixin;

import com.mcmt.multithreading.async.PathNavigationAccess;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.pathfinder.Path;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Accessors for the navigation fields an async result has to write.
 *
 * <p>{@code path} is protected, so a shadow would do; {@code targetPos} is private and set
 * by vanilla when it accepts a path, so the installed path has to update it the same way or
 * {@code recomputePath()} would keep repathing towards a stale destination.
 */
@Mixin(PathNavigation.class)
public interface PathNavigationAccessor extends PathNavigationAccess {

    @Accessor("path")
    @Nullable
    Path mcmt$rawPath();

    @Accessor("path")
    void mcmt$setRawPath(@Nullable Path path);

    @Accessor("targetPos")
    void mcmt$setTargetPos(@Nullable BlockPos targetPos);

    @Override
    @Nullable
    default Path mcmt$currentPath() {
        return this.mcmt$rawPath();
    }

    @Override
    default boolean mcmt$replacePath(Path expected, @Nullable Path replacement) {
        if (this.mcmt$rawPath() != expected) {
            return false;
        }
        this.mcmt$setRawPath(replacement);
        if (replacement != null && replacement.getTarget() != null) {
            this.mcmt$setTargetPos(replacement.getTarget());
        }
        return true;
    }
}
