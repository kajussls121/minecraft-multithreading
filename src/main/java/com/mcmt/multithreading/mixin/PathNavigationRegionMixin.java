package com.mcmt.multithreading.mixin;

import com.mcmt.multithreading.async.AsyncPathService;
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.level.PathNavigationRegion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Keeps workers out of the level's profiler.
 *
 * <p>{@code PathFinder} pushes a {@code find_path} section on the profiler it gets from the
 * region, and the region forwards to {@code Level#getProfiler()}. That profiler is a single
 * mutable object owned by the server thread; touching it from a worker would corrupt the
 * active section stack. Workers get the stateless inactive profiler instead, so their
 * searches simply do not appear in profiler output.
 */
@Mixin(PathNavigationRegion.class)
public abstract class PathNavigationRegionMixin {

    @Inject(method = "getProfiler", at = @At("HEAD"), cancellable = true)
    private void mcmt$inactiveProfilerOnWorkers(CallbackInfoReturnable<ProfilerFiller> callback) {
        if (AsyncPathService.isWorkerThread()) {
            callback.setReturnValue(InactiveProfiler.INSTANCE);
        }
    }
}
