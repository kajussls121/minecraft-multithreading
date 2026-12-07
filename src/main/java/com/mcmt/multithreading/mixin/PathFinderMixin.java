package com.mcmt.multithreading.mixin;

import com.mcmt.multithreading.async.AsyncPathFinder;
import com.mcmt.multithreading.async.AsyncPathService;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathFinder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Hands eligible searches to the worker pool instead of running them on the calling thread.
 *
 * <p>The hook sits on {@code PathFinder#findPath} rather than on {@code PathNavigation},
 * because that is the exact boundary between work that must stay on the server thread
 * (building the {@code PathNavigationRegion} touches the chunk source) and the A* search
 * itself, which is pure computation over that region.
 */
@Mixin(PathFinder.class)
public abstract class PathFinderMixin implements AsyncPathFinder {

    @Unique
    private volatile boolean mcmt$inFlight;

    @Unique
    @Nullable
    private volatile Path mcmt$placeholder;

    @Shadow
    @Nullable
    public abstract Path findPath(
            PathNavigationRegion region,
            Mob mob,
            Set<BlockPos> targets,
            float maxDistance,
            int accuracy,
            float followRange);

    @Inject(
            method = "findPath(Lnet/minecraft/world/level/PathNavigationRegion;Lnet/minecraft/world/entity/Mob;Ljava/util/Set;FIF)Lnet/minecraft/world/level/pathfinder/Path;",
            at = @At("HEAD"),
            cancellable = true)
    private void mcmt$dispatchAsync(
            PathNavigationRegion region,
            Mob mob,
            Set<BlockPos> targets,
            float maxDistance,
            int accuracy,
            float followRange,
            CallbackInfoReturnable<Path> callback) {

        Path placeholder = AsyncPathService.dispatch(
                (PathFinder) (Object) this, region, mob, targets, maxDistance, accuracy, followRange);
        if (placeholder != null) {
            callback.setReturnValue(placeholder);
        }
    }

    @Override
    public boolean mcmt$inFlight() {
        return this.mcmt$inFlight;
    }

    @Override
    @Nullable
    public Path mcmt$placeholder() {
        return this.mcmt$placeholder;
    }

    @Override
    public void mcmt$startRequest(Path placeholder) {
        this.mcmt$placeholder = placeholder;
        this.mcmt$inFlight = true;
    }

    @Override
    public void mcmt$endRequest() {
        this.mcmt$inFlight = false;
        this.mcmt$placeholder = null;
    }

    @Override
    @Nullable
    public Path mcmt$runSearch(
            PathNavigationRegion region,
            Mob mob,
            Set<BlockPos> targets,
            float maxDistance,
            int accuracy,
            float followRange) {
        // Runs vanilla's body. The head injection above sees ON_WORKER and does not re-dispatch.
        return this.findPath(region, mob, targets, maxDistance, accuracy, followRange);
    }
}
