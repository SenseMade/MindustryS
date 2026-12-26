<div align="center">

# MindustryS

*A high-performance, quality-of-life desktop fork of Mindustry v8 — built for smoother late-game megabases and everyday play.*

[![Release](https://img.shields.io/github/v/release/SenseMade/MindustryS?include_prereleases&label=Release)](https://github.com/SenseMade/MindustryS/releases)
![Mindustry Version](https://img.shields.io/badge/Mindustry-v8%20(160.9)-orange)
![Java](https://img.shields.io/badge/Java-17%2B-blue)
[![License](https://img.shields.io/badge/License-GPLv3-green)](LICENSE)

[Performance](#performance) · [MindustryS Exclusives](#mindustrys-exclusives) · [More Quality of Life](#more-quality-of-life) · [Benchmarks](#benchmarks) · [Getting Started](#getting-started) · [Compatibility & Safety](#compatibility--safety) · [Build from Source](#building-from-source)

</div>

---

## Performance

MindustryS is engineered to keep late-game sectors, massive waves, and dense factories responsive long after single-core vanilla begins to slow down:

- **Multi-Core Simulation:** Spreads heavy building, turret, unit, bullet, and physics updates across up to 8 CPU worker threads so megabases stay smooth instead of bottlenecking on a single core.
- **Hardware-Accelerated World Rendering:** Uses OpenGL 3.3+ GPU acceleration to keep camera panning and zooming fluid over thousands of conveyors, ducts, conduits, turrets, and units (automatically falls back cleanly on older GPUs).
- **Adaptive Effect De-Cluttering:** Intelligently merges stacked, overlapping visual effects during intense combat with 5 presets (**Off**, **Conservative**, **Balanced**, **Aggressive**, and **Dynamic**) — powered by a pre-baked vanilla effect cache for instant ~5–10 ms cold starts plus incremental post-launch frame-sliced probing that automatically learns modded effects.
- **Smart Idle & Menu GPU Throttling:** Automatically caps unfocused/minimized frames at **30 FPS** and caps the Main Menu at your **monitor's maximum refresh rate**, preventing 100% GPU usage while idle.
- **Compare Anytime In-Game:** Toggle **Multi-Core Engine**, **GPU Instanced Rendering**, and **Effect Deduplication** live under **Settings → MindustryS** (**Performance & Engine**) to feel the difference against vanilla on your own saves.

---

## MindustryS Exclusives

Features built specifically for MindustryS to make inspecting, managing, and playing large games effortless:

- **Slide-Out Left Command Sidebar:** A unified command rail housing **Chat**, **Watchers**, **Console**, **Stickers**, **Rewind**, and **Pinned Schematic Tags**.
  - Opens smoothly on hover-dwell (with a **Pin** toggle), supports **mouse-wheel scrolling on the tool rail** to flip tabs/tags, and assigns **shortcuts `#1–#10`** under **Controls → MindustryS**.
  - Press **Enter** to focus the active tab's input prompt (or jump straight to Chat), and the sidebar stays open after sending messages or returning from fullscreen dialogs.
  - Includes an optional **Server Overlay Blocker** that catches intrusive left-side server overlays and routes them cleanly through Watchers.
- **Active Watchers & Live Trackers:** Real-time alerts and live HUD trackers merged cleanly with Chat (with zero clutter — updated alerts flash in place without jumping around).
  - Includes 6 configurable gameplay built-ins (**Core Under Attack** with instant trigger, **Power Deficit**, **Core Item Empty**, **Reactor Explosion**, **Blocks Destroyed**, and **Player Pings**), 2 system toggles (**Effect Dedup**, **Overlay Blocked**), and 4 optional starter example watchers (*Support Fleet*, *Low Silicon & Graphite*, *Thorium Meltdown*, *Griefer Watch*).
  - Full-height rule editor with custom **Watcher Groups** (including non-destructive group mute/unmute), per-rule notification colors, quick presets, multi-unit & multi-item metric chips, **`Always` live tracker mode**, demand-weighted active-grid power satisfaction & FPS-independent net power rate, per-watcher **Scale (`80%–140%`)**, **Default ON/OFF** vs. this-match override, optional auto-pause/snapshot (SP/Host), sound, flash, auto-pan, chat alerts, and smart clustering.
- **Cursor-Centered Range Viewer:** Tap the **Range Viewer** keybind (**Controls → MindustryS**) to toggle ON/OFF, or hold + scroll wheel to resize the mouse probe circle (with a spinning dashed indicator).
  - Highlights every combat turret (including off-screen long-range turrets, ammo range bonuses, and `minRange` deadzones) and weaponed unit that can reach the probe circle — even while paused — with team-colored dashed pointer lines, range rings, and a shared range opacity slider.
- **Campaign Buildings in Custom Games & Mid-Game Rules:** Toggle **Allow Campaign Blocks** in custom rules to place campaign-only buildings like the **Landing Pad** (with infinite water-supplied configured item delivery in custom games), and adjust custom rules live mid-match via the **Rules** button in the Pause (`Esc`) menu (Singleplayer/Host).
- **Built-In Chat Translation:** Seamless multiplayer communication powered by a 36-language Mindustry game-term glossary.
  - Click any incoming chat line (expanded or collapsed) to translate or toggle back to the original text, or enable optional **Auto-Translate** with a skip-language list.
  - Compact **Send-Chat Translation** globe picker right above the chat bar — supports `/t` & `/a` prefixes, passes slash commands through untouched, and offers `/tr <lang> <msg>` for one-off messages.
- **Snapshots, Rewind & Forced-Pause Game Over:** Automatic periodic snapshots plus instant manual snapshots (**`F7`**).
  - Favorite snapshots (protected from auto-cleanup), rename them, or export them as standard saves right from the Sidebar.
  - Replaces the intrusive vanilla Game Over popup with a clean **forced pause** so you can inspect the battlefield or rewind immediately.
- **Stickers (Pinned Info Cards):** Pin live telemetry for any building or unit — ally or visible enemy — right onto your HUD and manage them from the **Stickers** sidebar tab.
  - Hold **Alt** (rebindable under **Controls → MindustryS**) + **Left-Click** a building or unit to pick up its info card, then drag and drop it onto the HUD info box — or **Right-Click** while holding to quick-lock it in place.
  - Click a sticker anytime to **pan to the building**, **spectate the unit** (with a crisp unit outline), or **jump straight to a unit's controlling logic processor**. Lost targets freeze in grayscale so you keep their last-known stats.
- **Detailed Minimap & Map Thumbnails:** Three selectable quality modes — **Vanilla**, **Block Colors**, and **Detailed Sprites** — with crisp outlines, visible units, team-colored enemy stripes, and real-sprite map/save thumbnails.
- **Audio Balancer & Desktop Window QoL:**
  - **Audio Balancer** (**Settings → Sound**) provides zoom-aware spatial audio and per-category mixing with a live tuning dialog so distant action stays audible when zoomed out without blasting your ears up close.
  - **Mute In Background** silences music, sound effects, and ambient audio whenever you alt-tab while keeping UI cues active.
  - **Flash Taskbar On Win/Lose** (**Settings → MindustryS**) flashes the taskbar icon orange when a match ends while the window is in the background.
- **Logic Editor Autocomplete & Live Processor Inspector:**
  - Real-time ranked autocomplete popup as you type inside logic statement fields — covering linked buildings, local variables, `@` built-ins, sensors, and content names.
  - Hover any logic processor to view live variable values (with adjustable row limit and font size), highlighted building links, and bound units.
- **Dedicated Launcher (`MindustryS-Launcher.jar`):**
  - Runs on Java 8+ while launching `Mindustry.jar` on Java 17+, avoiding Windows `.jar` double-click errors when Java 8 is the system default.
  - Automatically detects **Performance Cores (P-cores)** on hybrid CPUs (Windows) to keep the game off slower efficiency cores.
  - Built-in **Steam Mode** with automatic vanilla restore on exit, plus **SHA-256 verified auto-updates** from GitHub Releases once stable releases begin.
- **In-Game Server Switcher & Isolated Mod List:**
  - Jump straight to the **Join Game** browser from the pause menu without returning to the title screen (automatically saves your current sector before leaving).
  - Keeps MindustryS's enabled mod toggles completely separate from vanilla Steam settings so sharing a saves folder never disrupts your vanilla setup.

---

## More Quality of Life

Every QoL feature below can be toggled individually under **Settings → MindustryS**, with a one-click reset back to vanilla defaults:

- **Combat & World Overlays:** Compact unit HP & shield bars, active status effect timers, carried item counts on units, ally & enemy turret range circles, hovered unit range circles, placement range previews, enemy hover info & ranges (with team-colored names), building craft/factory progress bars with time-remaining labels, and aggregated floating damage & heal numbers (with configurable minimum threshold).
- **HUD & Inspection:** Compact wave HUD (active vs. next wave HP & unit breakdown, low-tier summary, and **Multi-Wave Skip**), core item HUD showing all unlocked planet items even at `0` with configurable **Columns (`2–10`)**, core item net gain/loss rates with near-full tinting, building input item/payload progress bars, liquid volume & per-second flux bars, compact power HUD with net grid load %, numeric HP inside health bars, a unit carried-item bar, plus the **`MDTS` version badge** and relocated `fps / ping` metrics next to the minimap.
- **Building, Database, Branding & Camera:** Unlimited schematic size (with clean scaled previews), expanded min/max camera zoom multipliers, Core Database **Show Hidden Content** toggle with a sandbox **Environmental** category, an option to hide non-solid decorative blocks (**Settings → Graphics**), full **English, Simplified Chinese (`zh_CN`), and Russian (`ru`)** UI localization, and an in-game **Icon Studio** (**Settings → MindustryS**) to customize the MindustryS title emblem live.

---

## Benchmarks

Headless simulation (warmed JIT, MindustryS with P-core affinity enabled vs. default vanilla):

| Scenario | Vanilla | MindustryS | Frame Time Decrease | Speedup |
| :--- | :---: | :---: | :---: | :---: |
| **Standard Heavy** (~1,900 buildings, 800 turrets, 1,600 units) | `6.08 ms/tick` | `1.49 ms/tick` | **-75% frame time** (`-4.59 ms`) | **4.08x faster** |
| **Mega Late-Game** (~5,500 buildings, 1,600 turrets, 2,400 units) | `6.63 ms/tick` | `2.40 ms/tick` | **-64% frame time** (`-4.23 ms`) | **2.76x faster** |

Even when vanilla is also pinned to P-cores (`4.33 ms` / `4.67 ms`), MindustryS cuts simulation tick time by **-66%** (`2.91x`) on Standard Heavy and **-49%** (`1.94x`) on Mega Late-Game.

In heavy-base rendering (~2,600 visible blocks), MindustryS averages **~2.18 ms/frame** with roughly **80% fewer fallback draw calls** on OpenGL 3.3+ GPUs (and eliminates periodic `glGetError()` pipeline stalls, chunked minimap upload spikes, and viewport rebuild hitches while panning).

> [!NOTE]
> Actual gains depend on your CPU core count, GPU, and map layout. You can toggle **Multi-Core Engine** and **GPU Instanced Rendering** in **Settings → MindustryS** anytime to compare directly on your own saves.

---

## Getting Started

- **Requirements:** [Java 17+](https://adoptium.net/temurin/releases/?os=any&arch=any&version=17) is required to run the game (**OpenGL 3.3+** recommended for GPU acceleration).

### Recommended — Using the Launcher (`MindustryS-Launcher.jar`)

1. Download `MindustryS-Launcher.jar` and `Mindustry.jar` from [GitHub Releases](https://github.com/SenseMade/MindustryS/releases) and place them in the same folder. *(During `v0.x` pre-releases, keep `Mindustry.jar` alongside the launcher; once `v1.0.0` stable releases begin, the launcher will auto-download and SHA-256 verify updates automatically.)*
2. Double-click `MindustryS-Launcher.jar` (or run `java -jar MindustryS-Launcher.jar`).
3. Choose **Steam (Saves & Multiplayer)** (for Steam owners — automatically detects your Steam Mindustry folder and restores vanilla config on exit) or **Standalone**, then click **Launch Mindustry**.

### Manual Launch (Direct JAR)

- **Desktop Client:** `java -jar Mindustry.jar`
- **Dedicated Server:** `java -jar server-release.jar`

> [!TIP]
> **Windows users:** If double-clicking `Mindustry.jar` shows *"A Java Exception has occurred"*, Windows is opening `.jar` files with an older Java 8 runtime. Use `MindustryS-Launcher.jar` instead, or launch `Mindustry.jar` from PowerShell/Terminal with Java 17+.

---

## Compatibility & Safety

- **Vanilla Multiplayer & Saves:** Built on Mindustry v8 (**build 160.9**), so it joins standard v8 160.9 multiplayer servers and reads/writes standard saves.
- **Steam Compatibility & Legality:** Steam mode uses your own locally installed Steam Mindustry libraries at runtime. **No Valve or Steamworks proprietary files are bundled or distributed** in this repository or its releases.
- **Mod Compatibility:** MindustryS stores its mod enabled/disabled state separately from vanilla Steam settings so sharing a saves directory will not alter your vanilla mod list. Mods that replace core engine or renderer systems (such as MindustryX) are automatically disabled to prevent crashes.
- **Pre-Release Notice:** MindustryS is currently in `v0.x` pre-release — **back up your saves** before testing new builds, and report any issues on [GitHub Issues](https://github.com/SenseMade/MindustryS/issues).

---

<details id="building-from-source">
<summary><strong>Building from Source</strong></summary>

Make sure [JDK 17](https://adoptium.net/temurin/releases/?os=any&arch=any&version=17) or newer is installed.

- **Windows:**
  - Desktop JAR: `gradlew.bat desktop:dist` → `desktop/build/libs/Mindustry.jar`
  - Server JAR: `gradlew.bat server:dist` → `server/build/libs/server-release.jar`
  - Launcher JAR: `gradlew.bat :launcher:jar` → `launcher/build/libs/MindustryS-Launcher.jar`
  - Tests: `gradlew.bat :tests:test :launcher:test` (runs all 499 upstream + MindustryS tests, including `MultiCoreTests`, `ForkQoLTests`, `WatcherSimulationTests`, `WatcherEngineTests`, `MindustrySSimulationTests`, and `LauncherTests`)
- **Linux / macOS:** Replace `gradlew.bat` with `./gradlew` (run `chmod +x ./gradlew` once if needed).

</details>

<details>
<summary><strong>Troubleshooting</strong></summary>

- **Double-clicking `Mindustry.jar` fails on Windows ("A Java Exception has occurred"):** Your `.jar` file association points to Java 8. Launch via `MindustryS-Launcher.jar`, or run `java -jar Mindustry.jar` from PowerShell/Terminal using Java 17+.
- **Permission denied on `./gradlew` (Linux/macOS):** Run `chmod +x ./gradlew` once.
- **Launcher cannot find `Mindustry.jar` during pre-release:** Place `Mindustry.jar` in the same folder as `MindustryS-Launcher.jar`, or set **Local JAR** in the launcher's Settings.
- **Launcher cannot find your Steam folder:** Open **Settings** in `MindustryS-Launcher.jar` and click **Browse...** next to **Steam Folder** to select your Steam Mindustry installation directory.

</details>

---

## License & Credits

- Licensed under the **GNU General Public License v3.0** ([LICENSE](LICENSE)).
- Based on **[Anuken/Mindustry](https://github.com/Anuken/Mindustry)** by Anuken and the Mindustry contributors.
- Found a bug or have feedback? Open an issue on [GitHub Issues](https://github.com/SenseMade/MindustryS/issues).
