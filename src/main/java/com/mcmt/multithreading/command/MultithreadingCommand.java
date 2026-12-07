package com.mcmt.multithreading.command;

import com.mcmt.multithreading.api.Multithreading;
import com.mcmt.multithreading.async.AsyncPathService;
import com.mcmt.multithreading.config.MultithreadingConfig;
import com.mcmt.multithreading.metrics.MtMetrics;
import com.mojang.brigadier.CommandDispatcher;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/**
 * {@code /multithreading}: what the pool is doing, and a self-test that exercises it.
 */
public final class MultithreadingCommand {

    private MultithreadingCommand() {
    }

    public static void register(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        dispatcher.register(Commands.literal("multithreading")
                .executes(context -> status(context.getSource()))
                .then(Commands.literal("stats").executes(context -> stats(context.getSource())))
                .then(Commands.literal("status").executes(context -> status(context.getSource())))
                .then(Commands.literal("selftest")
                        .requires(source -> source.hasPermission(2))
                        .executes(context -> selfTest(context.getSource()))));
    }

    private static int status(CommandSourceStack source) {
        if (!AsyncPathService.isRunning()) {
            source.sendSuccess(() -> Component.literal(
                    "Multithreading: no worker pool (no server running, or the mod is disabled)."), false);
            return 0;
        }
        source.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "Multithreading: %d worker(s), async pathfinding %s (tier %s), %d search(es) in flight, %d queued.",
                AsyncPathService.workerCount(),
                MultithreadingConfig.isAsyncPathfindingEnabled() ? "on" : "off",
                MultithreadingConfig.pathfindingTier(),
                AsyncPathService.inFlightCount(),
                AsyncPathService.queuedCount())), false);
        return 1;
    }

    private static int stats(CommandSourceStack source) {
        if (!AsyncPathService.isRunning()) {
            source.sendFailure(Component.literal("No worker pool is running."));
            return 0;
        }
        MtMetrics.Snapshot stats = AsyncPathService.stats();
        source.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "Path searches: %d dispatched, %d installed, %d discarded, %d failed, %d timed out, %d ran on the server thread.",
                stats.dispatched(),
                stats.installed(),
                stats.discarded(),
                stats.failed(),
                stats.timedOut(),
                stats.rejected())), false);
        source.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "Worker search time: %.3f ms average, %.3f ms longest, %d searches completed.",
                stats.averageSearchMs(),
                stats.longestSearchMs(),
                stats.searches())), false);
        source.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "Pool: %d worker(s), %d in flight, %d queued, %d rejection(s).",
                AsyncPathService.workerCount(),
                AsyncPathService.inFlightCount(),
                AsyncPathService.queuedCount(),
                AsyncPathService.rejectionCount())), false);
        return 1;
    }

    /**
     * Exercises the pool from inside the running server: ordering of results, isolation of a
     * throwing job, that work really happens on worker threads, and a serial-vs-parallel
     * timing of a pure CPU job.
     */
    private static int selfTest(CommandSourceStack source) {
        int count = 2000;
        List<CompletableFuture<Integer>> futures = new ArrayList<>(count);
        Set<String> threads = ConcurrentHashMap.newKeySet();

        long submitStart = System.nanoTime();
        for (int i = 0; i < count; i++) {
            final int value = i;
            futures.add(Multithreading.submit("selftest", () -> {
                threads.add(Thread.currentThread().getName());
                return value * value;
            }));
        }

        boolean ordered = true;
        for (int i = 0; i < count; i++) {
            Integer result = futures.get(i).join();
            if (result == null || result != i * i) {
                ordered = false;
            }
        }
        double submitMs = (System.nanoTime() - submitStart) / 1_000_000.0;

        boolean isolated;
        try {
            isolated = Multithreading
                    .submit("selftest-failure", () -> {
                        throw new IllegalStateException("intentional failure");
                    })
                    .handle((value, error) -> error != null)
                    .join();
        } catch (RuntimeException e) {
            isolated = false;
        }

        // A pure CPU job, serial then split across the pool, to show the work really moved.
        int work = 400_000;
        long serialStart = System.nanoTime();
        long serialSum = 0L;
        for (int i = 0; i < work; i++) {
            serialSum += mix(i);
        }
        double serialMs = (System.nanoTime() - serialStart) / 1_000_000.0;

        int parts = Math.max(1, Math.min(32, Runtime.getRuntime().availableProcessors() * 4));
        long parallelStart = System.nanoTime();
        List<CompletableFuture<Long>> chunkFutures = new ArrayList<>(parts);
        for (int part = 0; part < parts; part++) {
            final int from = part * work / parts;
            final int to = (part + 1) * work / parts;
            chunkFutures.add(Multithreading.submit("selftest-benchmark", () -> {
                long sum = 0L;
                for (int i = from; i < to; i++) {
                    sum += mix(i);
                }
                return sum;
            }));
        }
        long parallelSum = 0L;
        for (CompletableFuture<Long> future : chunkFutures) {
            parallelSum += future.join();
        }
        double parallelMs = (System.nanoTime() - parallelStart) / 1_000_000.0;

        boolean sumsMatch = serialSum == parallelSum;
        boolean usedWorkers = threads.stream().anyMatch(name -> name.startsWith("Multithreading-Worker-"));
        boolean passed = ordered && isolated && sumsMatch && usedWorkers;

        final boolean finalOrdered = ordered;
        final boolean finalIsolated = isolated;
        final boolean finalWorkers = usedWorkers;
        source.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "Self-test %s: results ordered=%s, throwing job isolated=%s, ran on workers=%s, threads used=%s.",
                passed ? "PASSED" : "FAILED",
                finalOrdered,
                finalIsolated,
                finalWorkers,
                threads.isEmpty() ? "none" : String.join(", ", threads.stream().sorted().toList()))), false);
        source.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "%d jobs in %.1f ms; CPU job %.1f ms serial vs %.1f ms over %d job(s) (sums %s).",
                count,
                submitMs,
                serialMs,
                parallelMs,
                parts,
                sumsMatch ? "match" : "DIFFER")), false);
        return passed ? 1 : 0;
    }

    /** Deliberately not optimisable away and cheap enough to run inside a tick. */
    private static long mix(int value) {
        long x = value * 0x9E3779B1L;
        x ^= x >>> 17;
        x *= 0x85EBCA6BL;
        x ^= x >>> 13;
        return x;
    }
}
