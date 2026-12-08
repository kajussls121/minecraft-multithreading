package com.mcmt.multithreading.mixin;

import com.mcmt.multithreading.async.PathNavigationAccess;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.pathfinder.Path;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Installs a finished search into the navigation, and nothing else.
 *
 * <p>Vanilla has no setter for the current path, so this has to write the field directly:
 * {@code path} is protected and {@code targetPos} is private, and {@code targetPos} has to
 * follow the installed path or {@code recomputePath()} keeps repathing towards the old
 * destination. This is a class mixin rather than an {@code @Accessor} interface mixin because
 * the extra behaviour is implemented here, not in a caller that casts.
 *
 * <p>The identity check in {@link #mcmt$replacePath} keeps the write safe: if the mob stopped,
 * was redirected, or already received a synchronous path in the meantime, the stored path is no
 * longer our placeholder and the result is dropped.
 */
@Mixin(PathNavigation.class)
public abstract class PathNavigationAccessMixin implements PathNavigationAccess {

    @Shadow
    @Nullable
    protected Path path;

    @Shadow
    @Nullable
    private BlockPos targetPos;

    @Override
    @Nullable
    public Path mcmt$currentPath() {
        return this.path;
    }

    @Override
    public boolean mcmt$replacePath(Path expected, @Nullable Path replacement) {
        if (this.path != expected) {
            return false;
        }
        this.path = replacement;
        if (replacement != null && replacement.getTarget() != null) {
            this.targetPos = replacement.getTarget();
        }
        return true;
    }
}
