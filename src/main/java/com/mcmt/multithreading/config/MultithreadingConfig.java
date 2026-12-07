package com.mcmt.multithreading.config;

import net.neoforged.neoforge.common.ModConfigSpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The mod's common config ({@code config/multithreading-common.toml}).
 *
 * <p>Every getter is defensive: config values are only bound once NeoForge has loaded the
 * file, and a hook can in theory run before that (or after an unload), in which case the
 * defaults below are used.
 */
public final class MultithreadingConfig {

    private static final Logger LOGGER = LoggerFactory.getLogger("Multithreading/Config");

    /** Leave at least one core for the server thread and the operating system. */
    private static final int DEFAULT_WORKERS =
            Math.max(1, Math.min(Runtime.getRuntime().availableProcessors() - 1, 16));

    public static final ModConfigSpec SPEC;

    public static final ModConfigSpec.BooleanValue ENABLED;
    public static final ModConfigSpec.IntValue WORKER_THREADS;
    public static final ModConfigSpec.BooleanValue LOG_STATS;
    public static final ModConfigSpec.BooleanValue WARN_ABOUT_OVERLAPPING_MODS;

    public static final ModConfigSpec.BooleanValue ASYNC_PATHFINDING;
    public static final ModConfigSpec.EnumValue<PathfindingTier> PATHFINDING_TIER;
    public static final ModConfigSpec.IntValue PATHFINDING_MIN_DISTANCE;
    public static final ModConfigSpec.IntValue PATHFINDING_MAX_IN_FLIGHT;
    public static final ModConfigSpec.IntValue PATHFINDING_TIMEOUT_TICKS;

    static {
        ModConfigSpec.Builder builder = new ModConfigSpec.Builder();

        builder.comment(
                "Multithreading moves self-contained work off the server thread.",
                "Turning the master switch off makes every feature behave exactly like vanilla.")
                .push("general");
        ENABLED = builder
                .comment("Master switch for everything the mod does.")
                .define("enabled", true);
        WORKER_THREADS = builder
                .comment(
                        "Size of the worker pool. Defaults to cores - 1 so the server thread",
                        "keeps a core to itself. Loading screens and world generation also want",
                        "cores; on a 4-core machine 2 workers is usually the sweet spot.")
                .defineInRange("workerThreads", DEFAULT_WORKERS, 1, 64);
        LOG_STATS = builder
                .comment("Log a one-line summary of pathfinding statistics every 600 ticks (30 s).")
                .define("logStats", false);
        builder.pop();

        builder.comment(
                "Async mob pathfinding.",
                "Vanilla runs every mob's A* search on the server thread, inside the mob's own",
                "tick. One search is cheap; a few hundred mobs re-pathing in the same tick is",
                "what shows up as a tick spike. This moves the search itself to a worker and",
                "installs the finished path back on the server thread.")
                .push("pathfinding");
        ASYNC_PATHFINDING = builder
                .comment("Move eligible mob path searches off the server thread.")
                .define("async", true);
        PATHFINDING_TIER = builder
                .comment(
                        "How much code is allowed to run on workers.",
                        "SAFE    - vanilla walking navigation only (recommended).",
                        "VANILLA - every vanilla navigation/evaluator (swimming, flying too).",
                        "ALL     - also modded navigations, evaluators and path finders (unverified).")
                .defineEnum("tier", PathfindingTier.SAFE);
        PATHFINDING_MIN_DISTANCE = builder
                .comment(
                        "Skip the hand-off for targets closer than this many blocks.",
                        "Short searches are cheap and the dispatch is not free.")
                .defineInRange("minTargetDistance", 6, 0, 128);
        PATHFINDING_MAX_IN_FLIGHT = builder
                .comment(
                        "Maximum number of searches running or queued at once.",
                        "At the limit new requests run synchronously, exactly like vanilla,",
                        "instead of queueing behind work whose result may be stale by the time",
                        "it arrives.")
                .defineInRange("maxInFlight", Math.max(16, DEFAULT_WORKERS * 8), 1, 4096);
        PATHFINDING_TIMEOUT_TICKS = builder
                .comment(
                        "Abandon a search that has not finished after this many ticks.",
                        "The mob simply falls back to vanilla pathfinding on its next request.")
                .defineInRange("timeoutTicks", 40, 1, 400);
        builder.pop();

        builder.comment("Interoperability with mods that already parallelise the same systems.")
                .push("compat");
        WARN_ABOUT_OVERLAPPING_MODS = builder
                .comment(
                        "Log a warning when a mod that also multithreads pathfinding, chunks or",
                        "lighting is installed. Two mods offloading the same work is wasted CPU,",
                        "and two mods patching the same classes can disagree.")
                .define("warnAboutOverlappingMods", true);
        builder.pop();

        SPEC = builder.build();
    }

    private MultithreadingConfig() {
    }

    private static boolean loaded() {
        return SPEC.isLoaded();
    }

    public static boolean isEnabled() {
        try {
            return !loaded() || ENABLED.get();
        } catch (RuntimeException e) {
            return true;
        }
    }

    public static int workerThreads() {
        try {
            return loaded() ? WORKER_THREADS.get() : DEFAULT_WORKERS;
        } catch (RuntimeException e) {
            return DEFAULT_WORKERS;
        }
    }

    public static boolean logStats() {
        try {
            return loaded() && LOG_STATS.get();
        } catch (RuntimeException e) {
            return false;
        }
    }

    public static boolean warnAboutOverlappingMods() {
        try {
            return !loaded() || WARN_ABOUT_OVERLAPPING_MODS.get();
        } catch (RuntimeException e) {
            return true;
        }
    }

    public static boolean isAsyncPathfindingEnabled() {
        if (!isEnabled()) {
            return false;
        }
        try {
            return loaded() && ASYNC_PATHFINDING.get();
        } catch (RuntimeException e) {
            return false;
        }
    }

    public static PathfindingTier pathfindingTier() {
        try {
            return loaded() ? PATHFINDING_TIER.get() : PathfindingTier.SAFE;
        } catch (RuntimeException e) {
            return PathfindingTier.SAFE;
        }
    }

    /** Squared minimum distance below which a search is left on the server thread. */
    public static double minTargetDistanceSq() {
        int distance;
        try {
            distance = loaded() ? PATHFINDING_MIN_DISTANCE.get() : 6;
        } catch (RuntimeException e) {
            distance = 6;
        }
        return (double) distance * (double) distance;
    }

    public static int maxInFlight() {
        try {
            return loaded() ? PATHFINDING_MAX_IN_FLIGHT.get() : Math.max(16, DEFAULT_WORKERS * 8);
        } catch (RuntimeException e) {
            return Math.max(16, DEFAULT_WORKERS * 8);
        }
    }

    public static int pathfindingTimeoutTicks() {
        try {
            return loaded() ? PATHFINDING_TIMEOUT_TICKS.get() : 40;
        } catch (RuntimeException e) {
            return 40;
        }
    }

    /** Called once at startup so a broken config file is visible in the log. */
    public static void logSummary() {
        LOGGER.info(
                "Multithreading config: enabled={}, workers={}, asyncPathfinding={}, tier={}, maxInFlight={}, timeout={} ticks",
                isEnabled(),
                workerThreads(),
                isAsyncPathfindingEnabled(),
                pathfindingTier(),
                maxInFlight(),
                pathfindingTimeoutTicks());
    }
}
