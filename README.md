<div align="center">

# MindustryS

*A high-performance engine fork of Mindustry v8 — engineered for multi-core late-game megabases, ultra-smooth high-refresh pacing, and clean everyday QoL.*

[![Release](https://img.shields.io/github/v/release/SenseMade/MindustryS?include_prereleases&label=Release)](https://github.com/SenseMade/MindustryS/releases)
![Mindustry Version](https://img.shields.io/badge/Mindustry-v8%20(160.9)-orange)
![Java](https://img.shields.io/badge/Java-17%2B-blue)
[![License](https://img.shields.io/badge/License-GPLv3-green)](LICENSE)

[Performance](#performance) · [Benchmarks](#benchmarks) · [Quick Start & Guide](#quick-start--user-guide) · [Quality of Life](#quality-of-life) · [Getting Started](#getting-started) · [Compatibility & Safety](#compatibility--safety)

</div>

---

## Performance

MindustryS is first and foremost an **engine-level performance fork**. Every core hot path — simulation, rendering, lighting, effects, and CPU thread scheduling — is rebuilt to keep massive late-game sectors, mega-waves, and high-refresh monitors fluid long after single-threaded vanilla stalls.

<p align="center">
  <img src="docs/media/performance-live.gif" alt="MindustryS live multi-core and cross-tick time-sliced gameplay" width="100%">
  <br>
  <em>Live combat running Multi-Core Simulation (8 threads), GPU Instancing, and Cross-Tick Time-Slicing (60 TPS sim at 700+ interpolated FPS).</em>
</p>

> [!IMPORTANT]
> **Significantly Higher Hardware Utilization:** Because MindustryS actively spreads simulation across multiple CPU cores and drives your GPU at much higher framerates than single-threaded vanilla, **CPU and GPU utilization, power draw, heat, and fan speed will increase significantly** — especially with uncapped FPS and bloom enabled.
> For cooler, quieter operation on laptops or quiet builds, tune **Sim Tick Cap** (`60–240 TPS`), **Bloom Resolution** (`Half` / `Quarter`), or **FPS Cap / VSync** in Settings.

### Core Engine Upgrades

- **Multi-Core Simulation:** Parallelizes buildings (4-color spatial chunking), turrets, projectors, units, bullets, collisions, power graphs, and effects across up to 8 worker threads — with automatic main-thread routing for modded entities to preserve compatibility.
- **Cross-Tick Pipelined Time-Slicing & Render Interpolation:** Optional **Sim Tick Cap** (`60–240 TPS`, or **Uncapped** by default) slices heavy simulation ticks evenly across rendered frames with zero-GC interpolation for units, bullets, turrets, effects, and camera follow — delivering flat, hitch-free high-refresh frame pacing while preserving exact vanilla simulation order.
- **GPU Instanced World & Lighting Rendering:** OpenGL 3.3+ instancing with explicit VBO buffer orphaning batches conveyors, ducts, conduits, walls, status indicators, units, bullets, and dynamic circle lights (~80% fewer fallback draw calls), paired with spatial block indexing, overscan caching, and coarse **Spatial Grid Culling** for entity draws and Sticker Viewports (clean automatic fallback on older GPUs).
- **Sub-Pixel Zoom LOD, Bloom & Lighting Resolution:** 3-tier distance culling skips invisible sub-pixel details when zoomed out; selectable **Full / Half / Quarter** bloom capture resolution cuts bloom pixel fill by **75%–94%**, and **High / Medium / Low** lighting resolution trims GPU fillrate on dark maps.
- **Adaptive Effect Deduplication:** Merges stacked combat effects across 5 presets (**Off**, **Conservative**, **Balanced**, **Aggressive**, **Dynamic**), backed by a pre-baked vanilla size cache (~10 ms startup) and automatic background probing for modded effects.
- **P-Core Affinity & Clean Frame Policy:** The dedicated launcher pins hybrid Intel/AMD CPUs (Windows) to **Performance Cores (P-cores)**. The Main Menu caps to your monitor's refresh rate, while gameplay runs unthrottled — even when unfocused — with smooth Windows dGPU borderless fullscreen and native IME support.
- **Compare Live Anytime:** Toggle **Multi-Core Engine**, **GPU Instanced Rendering**, **Sim Tick Cap**, **Zoom LOD**, and **Effect Deduplication** live under **Settings → MindustryS** on your own saves.

---

## Benchmarks

Real side-by-side benchmarks comparing **official stock Vanilla `v160.9`** vs. **MindustryS `v0.6.1`** on identical deterministic stress-test worlds (RTX 4060 Laptop GPU, 1280×720, un-throttled live measurements):

<p align="center">
  <img src="docs/media/en/guide_bench_04.jpg" alt="Vanilla v160.9 vs MindustryS v0.6.1 Cross-Tick Time-Slicing and Frame-Time Pacing" width="100%">
</p>

<p align="center">
  <img src="docs/media/en/guide_bench_05.jpg" alt="Vanilla v160.9 vs MindustryS v0.6.1 Spatial Draw Grid and Sub-Pixel Zoom LOD" width="100%">
</p>

| Benchmark Scenario | Vanilla `v160.9` | MindustryS `v0.6.1` | Speedup |
| :--- | :---: | :---: | :---: |
| **Multi-Core Simulation** *(9,191 buildings + 371 units firing)* | `53.9 FPS` (`18.56 ms`) | **`81.1 FPS`** (`12.32 ms`) | **1.50x FPS** |
| **GPU-Instanced Rendering & Lighting** *(night lighting + bloom + 264 units)* | `146.2 FPS` (`6.84 ms`) | **`281.1 FPS`** (`3.56 ms`) | **1.92x FPS** |
| **Effect Deduplication** *(extreme fireball & explosion spam)* | `125.4 FPS` (`7.97 ms`) | **`310.5 FPS`** (`3.22 ms`) | **2.48x FPS** |
| **Cross-Tick Time-Slicing & Interpolation** *(60 TPS cap, high-Hz pacing)* | `168.7 FPS` (`p99 14.89 ms`) | **`456.8 FPS`** (`p99 2.22 ms`) | **2.71x FPS · 6.7x flatter p99** |
| **Spatial Draw Grid & Sub-Pixel Zoom LOD** *(23,927 buildings + 493 units)* | `94.3 FPS` (`10.61 ms`) | **`302.4 FPS`** (`3.31 ms`) | **3.21x FPS** |
| **Lighting & Bloom Resolution Scaling** *(Low Light 1/8 + Quarter Bloom)* | `166.6 FPS` (`6.00 ms`) | **`324.5 FPS`** (`3.08 ms`) | **1.95x FPS** |

Headless simulation (warmed JIT, MindustryS with P-core affinity vs. default vanilla):

| Scenario | Vanilla | MindustryS | Tick Time Reduction | Speedup |
| :--- | :---: | :---: | :---: | :---: |
| **Standard Heavy** (~1,900 buildings, 800 turrets, 1,600 units) | `6.08 ms/tick` | `1.49 ms/tick` | **-75%** (`-4.59 ms`) | **4.08x faster** |
| **Mega Late-Game** (~5,500 buildings, 1,600 turrets, 2,400 units) | `6.63 ms/tick` | `2.40 ms/tick` | **-64%** (`-4.23 ms`) | **2.76x faster** |

---

## Quick Start & User Guide

<p align="center">
  <img src="docs/media/en/guide_qol_02_stickers.jpg" alt="MindustryS Rainbow Stickers and Live Square Camera Viewport" width="100%">
</p>

<p align="center">
  <img src="docs/media/demo-stickers-viewport.gif" alt="Live Rainbow Stickers and Square Camera Viewport tracking active combat" width="49%">
  <img src="docs/media/demo-range-viewer.gif" alt="Live Cursor Range Viewer (F4) sweeping allied and enemy turret perimeters" width="49%">
  <br>
  <em>Left: Live square Sticker Viewport tracking real-time laser combat + GPU unit outline. Right: Cursor Range Viewer (<code>F4</code>) dynamically highlighting allied &amp; enemy threats.</em>
</p>

| Input | Action |
| :--- | :--- |
| <kbd>Alt</kbd> + <kbd>Right-Click</kbd> | Pin building, unit, or player-locked **Sticker** |
| <kbd>Right-Click</kbd> sticker card | Flip **Stats ↔ Live Camera Viewport** (<kbd>Scroll</kbd> zoom · <kbd>Alt</kbd>+<kbd>Scroll</kbd> scroll list) |
| <kbd>Hold Alt</kbd> + Hover tile | Lock info & open **Tile Forensics** (SP & MP) |
| <kbd>F4</kbd> (Tap / Hold+<kbd>Scroll</kbd>) | Toggle & resize **Cursor Range Viewer** |
| <kbd>F7</kbd> · <kbd>F</kbd> / <kbd>B</kbd> · <kbd>1</kbd>–<kbd>0</kbd> | **Rewind Snapshot** · **Temp Info Breakdown** · Jump sidebar tabs |

<p align="center">
  <strong>Full Product Showcase &amp; Visual Guide (Localized Visuals):</strong>&nbsp;
  <a href="docs/GUIDE.md"><strong>English</strong></a> ·
  <a href="docs/GUIDE_zh_CN.md"><strong>简体中文</strong></a> ·
  <a href="docs/GUIDE_ru.md"><strong>Русский</strong></a>
</p>

---

## Quality of Life

Alongside the engine overhaul, MindustryS includes a clean, vanilla-styled QoL suite — every feature is individually toggleable under **Settings → MindustryS** (with one-click reset to vanilla defaults) and localized in **English, Simplified Chinese (`zh_CN`), and Russian (`ru`)**.

<p align="center">
  <img src="docs/media/en/guide_qol_03_breakdown.jpg" alt="Auto-Expanding Temporary Info Tab with Unified Schematic Breakdown" width="100%">
</p>

<p align="center">
  <img src="docs/media/en/guide_qol_07_safety.jpg" alt="Watchers Alert Engine and F7 Off-Thread Instant Rewind" width="100%">
</p>

### Command Sidebar, Stickers & Planning
- **Left Command Sidebar & Mod HUD Merger:** Unified hover/pin sidebar for **Chat**, **Watchers**, **Console**, **Stickers**, **Rewind**, and **Pinned Schematic Tags**, plus a **Sidebar Tool API** and automatic **Mod HUD Merger & Reflow** to dock floating mod panels cleanly into sidebar tabs (`Alt + Scroll` scrolls the outer tab directly above nested widgets).
- **Rainbow Spectrum Stickers + Live Viewports:** Pin live building, unit, or player-locked cards (`Alt + Click` — player stickers automatically rebind across respawns and unit switches) with auto-allocated spectrum colors, always-on world halos / GPU unit silhouette outlines, and **Right-Click** to flip any sticker into a zoomable square live camera viewport.
- **Temporary Contextual Info Tab:** Auto-expands and auto-collapses smoothly to show **Unified Schematic Breakdown** (building counts, core costs, net power/item/liquid rates) when holding a schematic, dragging a region (`F`), or rebuilding ghosts (`B`), plus **`Alt`-Hover Tile Forensics** (per-tile build/config/break history in SP & MP).
- **Watchers & Rewind Snapshots:** Custom rule engine & live HUD trackers (reactor/explosive hazards, power deficit, core empty, destruction thresholds, malicious processor guard) alongside automatic/manual (`F7`) off-thread rewind snapshots and forced-pause Game Over.

### Multiplayer, Mod Safety & Input
- **Clean MP Network Telemetry:** Burst-coalesced UDP snapshot cadence, loss %, jitter, and server TPS tracking with clean top-right `version / fps / tps / ping` HUD readouts (auto-hiding telemetry on clean connections) and 100% vanilla entity sync.
- **Mod Fault Quarantine:** Engine-boundary crash isolation catches faulty mod blocks, units, bullets, and event hooks before they crash your match, with a built-in Fault Log dialog (copy trace / retry / clear).
- **Multiplayer Helpers:** Built-in **Chat Translation** (36-language game-term glossary), **Ghost-Plan Assist** (`B`), **Press-and-Release Quick Config** with bounded nearest-cone drag-connect (bridges, power nodes, mass drivers, logic processors) & clean gold linkage animations, and an in-game **Server Switcher**.

### Overlays, Audio & Utilities
- **Gameplay & Combat Overlays:** Clean single-row **Drill Placement Yield** (`speed/boosted` in booster color, plus `actual/max` built drill hover bars), **Cursor-Centered Range Viewer** with combined perimeter outlines, **Detailed Sprite Minimap**, compact unit HP/status/item bars, floating damage/heal numbers, and compact wave & core-item HUDs.
- **Logic, Audio & Customization:** Ranked **Logic Editor Autocomplete** + live processor variable hover, zoom-aware **Audio Balancer** + background mute, **Campaign Buildings in Custom Games** + mid-game Rules editor, **Unlimited Schematic Size**, and **Icon Studio**.

---

## Getting Started

- **Requirements:** [Java 17+](https://adoptium.net/temurin/releases/?os=any&arch=any&version=17) (**OpenGL 3.3+** recommended for GPU instancing).

### Recommended — Launcher (`MindustryS-Launcher.jar`)

1. Download `MindustryS-Launcher.jar` and `Mindustry.jar` from [GitHub Releases](https://github.com/SenseMade/MindustryS/releases) into the same folder.
2. Double-click `MindustryS-Launcher.jar` (runs on Java 8+ and boots `Mindustry.jar` on Java 17+ with automatic Windows P-core affinity).
3. Choose **Steam (Saves & Multiplayer)** (uses your local Steam install and restores vanilla config on exit) or **Standalone**, then click **Launch Mindustry**.

### Manual Launch (Direct JAR)

- **Desktop Client:** `java -jar Mindustry.jar`
- **Dedicated Server:** `java -jar server-release.jar`

> [!TIP]
> **Windows:** If double-clicking `Mindustry.jar` fails with *"A Java Exception has occurred"*, Windows is using Java 8 for `.jar` files. Use `MindustryS-Launcher.jar` or run `java -jar Mindustry.jar` with Java 17+.

---

## Compatibility & Safety

- **Vanilla Multiplayer & Saves:** Built on Mindustry v8 (**build 160.9**) — joins standard v8 160.9 servers and reads/writes standard saves.
- **Steam Compatibility:** Steam mode uses your locally installed Steam Mindustry libraries at runtime. **No Valve or Steamworks files are bundled or distributed.**
- **Mod Isolation:** MindustryS stores its enabled mod list separately from vanilla Steam settings, automatically disables conflicting core-engine mods (such as MindustryX), and protects matches with **Mod Fault Quarantine**.
- **Pre-Release Notice:** MindustryS is in `v0.x` pre-release — back up your saves before testing new builds and report issues on [GitHub Issues](https://github.com/SenseMade/MindustryS/issues).

---

<details id="building-from-source">
<summary><strong>Building from Source</strong></summary>

Requires [JDK 17](https://adoptium.net/temurin/releases/?os=any&arch=any&version=17) or newer.

- **Windows:**
  - Desktop JAR: `gradlew.bat desktop:dist` → `desktop/build/libs/Mindustry.jar`
  - Server JAR: `gradlew.bat server:dist` → `server/build/libs/server-release.jar`
  - Launcher JAR: `gradlew.bat :launcher:jar` → `launcher/build/libs/MindustryS-Launcher.jar`
  - Tests: `gradlew.bat :tests:test :launcher:test` (**531 automated tests**: 515 upstream + MindustryS core/simulation/QoL tests + 16 launcher tests)
- **Linux / macOS:** Replace `gradlew.bat` with `./gradlew` (run `chmod +x ./gradlew` once if needed).

</details>

<details>
<summary><strong>Troubleshooting</strong></summary>

- **Double-clicking `Mindustry.jar` fails on Windows:** Your `.jar` association points to Java 8. Launch via `MindustryS-Launcher.jar` or run `java -jar Mindustry.jar` with Java 17+.
- **High fan noise / GPU temperatures:** MindustryS pushes multi-core CPU and GPU hard at uncapped FPS. Set a **Sim Tick Cap** (`60–120 TPS`), switch **Bloom Resolution** to **Half** or **Quarter**, or enable **VSync / FPS Cap**.
- **Launcher cannot find `Mindustry.jar` or Steam folder:** Place `Mindustry.jar` next to `MindustryS-Launcher.jar` (or set **Local JAR** / **Steam Folder** in Launcher Settings).

</details>

---

## License & Credits

- Licensed under the **GNU General Public License v3.0** ([LICENSE](LICENSE)).
- Based on **[Anuken/Mindustry](https://github.com/Anuken/Mindustry)** by Anuken and the Mindustry contributors.
- Found a bug or have feedback? Open an issue on [GitHub Issues](https://github.com/SenseMade/MindustryS/issues).
