# Multithreading

A NeoForge **1.21.1** mod that moves work off Minecraft's single server thread onto a small
worker pool. Today that means **mob A\* pathfinding** — the one large, frequent, genuinely
parallelisable job in a vanilla tick — plus a documented job API other mods can use for their
own independent work.

* Mod id: `multithreading`
* Loader: NeoForge `21.1.x` (built against `21.1.268`), Minecraft `1.21.1`, Java 21
* Side: server-side feature, safe to install on a client (it just does nothing on a pure client
  until an integrated server starts)

---

## What it actually changes

### 1. Async mob pathfinding

Every mob that wants to move runs an A\* search on the server thread, inside its own tick.
One search is cheap. A few hundred mobs re-pathing in the same tick — a raid, a village, a mob
farm, a group of zombies converging on a player — is a measurable tick spike.

The mod keeps everything that must stay on the server thread where it is, and moves only the
search itself:

1. `PathNavigation` builds a `PathNavigationRegion` (this touches the chunk source — server
   thread only, still vanilla time).
2. `PathFinder#findPath` is intercepted. If the search is eligible, it is handed to a worker.
3. The mob is given a one-node **placeholder** path for the tick or two the search takes, and
   the finished path is installed back on the server thread at the end of the tick.

The placeholder matters more than it looks:

* Returning `null` would make vanilla's `PathNavigation#moveTo` skip storing the speed
  modifier, leaving the mob with a path it cannot walk.
* Returning a fresh path every tick would be thrown away by `Path#sameAs`, so the finished
  result would never match the path the mob is holding.
* A single node at the mob's own block position is harmless to follow and keeps goals that
  check `path.canReach()` working, which is what lets brain-driven mobs (villagers, piglins)
  use the async path too.

A result is installed only if the navigation still holds *our* placeholder. If the mob was
stopped, retargeted or given a synchronous path in the meantime, the result is dropped and the
mob simply behaves like vanilla.

### 2. A job API for other mods

`com.mcmt.multithreading.api.Multithreading` exposes the pool:

```java
Multithreading.submit("my-mod:scan", () -> expensivePureComputation(input))
        .thenAcceptAsync(result -> server.execute(() -> apply(result)), server);
```

The contract is in the Javadoc: **the job must not touch game state**. Independent units of
work only; if the pool is full the job runs on the calling thread instead of being dropped.

### 3. Observability

* `/multithreading` – pool size, tier, searches in flight and queued.
* `/multithreading stats` – dispatched / installed / discarded / failed / timed out, plus
  average and longest worker search time.
* `/multithreading selftest` – exercises the pool from inside the running server: result
  ordering, isolation of a throwing job, whether work really ran on worker threads, and a
  serial-vs-parallel timing of a pure CPU job.

---

## Prior art this is built on

The design is deliberately derivative. These projects established what works:

| Project | What it does | What this mod takes from it |
| --- | --- | --- |
| [C2ME](https://www.curseforge.com/minecraft/mc-mods/c2me) (RelativityMC) | Parallel chunk generation, I/O and lighting | The idea of moving work at a narrow, well-defined boundary instead of rewriting a subsystem; the warning that upstream itself ships alpha schedulers |
| [Leaf](https://github.com/Winds-Studio/Leaf) | Async pathfinding in a Paper fork | Async path objects, a bounded executor, a rejection policy that degrades to synchronous work |
| [PathWeaver](https://github.com/zimdin12/PathWeaver) | Async pathfinding for Fabric | Restricting dispatch to evaluators whose `prepare`/`done` are known to be safe; one search per mob; installing on the server thread; documented "path is computed against live chunks" caveat |
| [Folia](https://github.com/PaperMC/Folia) | Regionised multithreaded ticking | The demonstration that ticking entities off-thread requires ownership rules — and therefore why this mod does **not** tick anything on a worker |
| [Starlight](https://modrinth.com/mod/starlight) / ScalableLux | Parallel light engine | Same lesson at the chunk-section level: safe parallelism needs a data model that allows it |
| [Async Locator](https://www.curseforge.com/minecraft/mc-mods/async-locator) | `/locate` in the background | Offloading a single expensive read-only query rather than a tick loop |
| [ThreadTweak](https://www.curseforge.com/minecraft/mc-mods/threadtweak) | Server thread priority tuning | Worker threads run one priority step below the server thread |

### What is deliberately *not* here

* **Entity ticking, collision, AI goals** — entities mutate each other and the world. Folia
  needed region ownership to do this; doing it with a thread pool corrupts worlds.
* **Chunk generation / I/O** — C2ME already exists, upstream is alpha, and the scheduler
  rewrite is a project of its own. Reimplementing a worse version would be reckless.
* **Lighting** — the light engine mutates the same chunk sections the server thread reads.
  Starlight and ScalableLux do this properly.
* **Regionised ticking** — that is Folia's model and it does not fit inside a mod that must
  remain compatible with everything else on NeoForge.

If you want those, install those mods. This mod's job is the gap they leave: the server thread
still spends a large share of its time in mob pathfinding, and that work is embarrassingly
parallel.

---

## Safety model (read this)

Async pathfinding trades a small amount of behavioural certainty for tick time. The honesty
matters more than the sales pitch:

1. **Workers read live chunks.** `PathNavigationRegion` is a read-only *view* over live chunk
   data, not an immutable snapshot. A block change made by the server thread during a search
   can be observed by the worker. That cannot corrupt anything (the region is never written,
   and palette entries are replaced rather than mutated), but the path returned can reflect a
   world a tick out of date — a mob stepping towards a block that was just removed, for at most
   one tick, before vanilla's next re-path fixes it. A private snapshot was measured by
   PathWeaver and rejected as too expensive; the same trade applies here.

2. **Paths arrive one tick later.** A mob whose search is offloaded stands still for the one to
   three ticks the search takes, then walks. Moves are never *lost*, only slightly deferred.

3. **Admission is by class, not by trust** (see `pathfinding.tier`):
   * `SAFE` (default) — only exact `GroundPathNavigation` + `PathFinder` + `WalkNodeEvaluator`
     on vanilla mob classes. Vanilla's walking evaluator keeps its state inside itself and
     `Mob#onPathfindingStart` / `onPathfindingDone` are empty, so nothing off-thread writes to
     the mob.
   * `VANILLA` — every `net.minecraft.*` navigation and evaluator, including swimming and
     flying. Their evaluators run `prepare`/`done` on the worker and those touch the mob.
   * `ALL` — modded navigations, evaluators and path-finder subclasses too. Nothing is
     verified about that code. Back up your worlds.

4. **The profiler is protected.** `PathFinder` pushes a profiler section; the region forwards
   to the level's profiler, which is a single mutable object owned by the server thread.
   Workers get the stateless inactive profiler instead, so their searches simply do not appear
   in profiler output.

5. **Failures degrade to vanilla.** Anything thrown on a worker is caught, counted, logged once
   per exception type, and the mob re-paths synchronously on its next request. A timed-out
   search (default 40 ticks) is abandoned and its finder is only released once the worker has
   actually returned, so two searches for one mob can never overlap.

### Not verified here

The sources compile against the real 1.21.1 Minecraft/NeoForge jars with `-Xlint:all` and zero
warnings, and every `@Mixin`/`@Inject`/`@Accessor`/`@Shadow` reference was checked against those
classes with a static verifier. But **it has not been run in a game**, and the full Gradle build
could not be completed on the 4 GB machine it was written on (NeoForm's Vineflower decompile step
runs out of heap there), so no jar is included. Run `./gradlew build` on a normal desktop.

Numbers you should trust only after measuring yourself: start with `/multithreading stats` on a
mob-heavy world and compare MSPT with `pathfinding.async` on and off.

---

## Configuration

`config/multithreading-common.toml`, all under `[general]` and `[pathfinding]`:

| Key | Default | Meaning |
| --- | --- | --- |
| `general.enabled` | `true` | Master switch; off means every feature behaves like vanilla |
| `general.workerThreads` | cores − 1 (capped at 16) | Pool size; the server thread keeps a core |
| `general.logStats` | `false` | Log a summary every 30 s |
| `pathfinding.async` | `true` | Move eligible searches off the server thread |
| `pathfinding.tier` | `SAFE` | `SAFE`, `VANILLA` or `ALL` admission |
| `pathfinding.minTargetDistance` | `6` | Shorter searches stay synchronous (they are cheap) |
| `pathfinding.maxInFlight` | workers × 8 | Above this, requests run synchronously rather than queueing |
| `pathfinding.timeoutTicks` | `40` | Abandon searches that take longer |
| `compat.warnAboutOverlappingMods` | `true` | Warn when C2ME, PathWeaver, Starlight, Folia, … are installed |

Overlapping mods are only *warned* about, never disabled — but running two async pathfinders is
wasted CPU, so pick one.

---

## Building

```bash
# Requires JDK 21; the included wrapper downloads Gradle 8.14.3
./gradlew build          # jar lands in build/libs/multithreading-0.1.0.jar
./gradlew runServer      # dev server with the mod
```

`gradle/gradle-daemon-jvm.properties` pins the Gradle *daemon* to Java 21, so this works even
when `java` on your PATH is newer: Gradle 8.14 itself cannot run on Java 25
(`Unsupported class file major version 69`). Gradle needs a JDK 21 it can find — from
`JAVA_HOME`, `/usr/lib/jvm`, `~/.sdkman/candidates/java` or `~/.gradle/jdks`.

The first Gradle run downloads Minecraft and decompiles it (NeoForm), which needs a couple of
gigabytes for Vineflower; `org.gradle.jvmargs=-Xmx2G` in `gradle.properties` covers that, and
the decompile is the one step that fails on very small CI boxes.

**Network:** the build needs `libraries.minecraft.net` and `piston-data.mojang.com`. If those are
blocked or reset on your network (common where Mojang's CDN is filtered), dependency resolution
fails with `Connection reset` before anything is compiled. A proxy/VPN that can reach them is the
only fix — NeoForm has no mirror setting; `maven.neoforged.net` alone is not enough.

## Layout

```
src/main/java/com/mcmt/multithreading/
├── MultithreadingMod.java        entry point, config + event wiring
├── api/Multithreading.java       public job API for other mods
├── async/                        dispatch, admission, request bookkeeping, install
├── command/                      /multithreading
├── compat/                       overlapping-mod detection
├── concurrent/WorkerPool.java    named, bounded, daemon worker pool
├── config/                       ModConfigSpec + admission tiers
├── metrics/                      lock-free counters
└── mixin/
    ├── PathFinderMixin.java           dispatch on PathFinder#findPath
    ├── PathNavigationAccessMixin.java install a finished path into a navigation
    └── PathNavigationRegionMixin.java worker-safe profiler
```
