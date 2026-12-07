package com.mcmt.multithreading.compat;

import com.mcmt.multithreading.MultithreadingMod;
import com.mcmt.multithreading.config.MultithreadingConfig;
import java.util.LinkedHashMap;
import java.util.Map;
import net.neoforged.fml.ModList;

/**
 * Warns about mods that already do what this mod is doing or that patch the same vanilla
 * classes.
 *
 * <p>This is a notice, not a hard dependency rule: nothing is disabled here. Two mods
 * offloading the same work costs CPU for no gain, and two mods injecting into the same
 * method can disagree about what "the path" is.
 */
public final class ModCompatibility {

    private static final Map<String, String> OVERLAPS = new LinkedHashMap<>();

    static {
        OVERLAPS.put("c2me", "parallel chunk generation, I/O and lighting");
        OVERLAPS.put("c2me_fabric", "parallel chunk generation, I/O and lighting");
        OVERLAPS.put("c2meopts", "parallel chunk generation, I/O and lighting");
        OVERLAPS.put("pathweaver", "async mob pathfinding");
        OVERLAPS.put("asyncpathfinding", "async mob pathfinding");
        OVERLAPS.put("aiimprovements", "optimised pathfinding");
        OVERLAPS.put("starlight", "parallel lighting engine");
        OVERLAPS.put("scalablelux", "parallel lighting engine");
        OVERLAPS.put("threadtweak", "server thread priority tuning");
        OVERLAPS.put("folia", "regionised multithreaded ticking");
    }

    private ModCompatibility() {
    }

    public static void reportOverlappingMods() {
        if (!MultithreadingConfig.warnAboutOverlappingMods()) {
            return;
        }
        ModList mods;
        try {
            mods = ModList.get();
        } catch (RuntimeException e) {
            return;
        }
        if (mods == null) {
            return;
        }

        for (Map.Entry<String, String> entry : OVERLAPS.entrySet()) {
            if (mods.isLoaded(entry.getKey())) {
                MultithreadingMod.LOGGER.warn(
                        "Mod '{}' is installed and already does {}; consider disabling the matching "
                                + "feature of Multithreading to avoid duplicate work.",
                        entry.getKey(),
                        entry.getValue());
            }
        }
    }
}
