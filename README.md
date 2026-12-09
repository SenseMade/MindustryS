<div align="center">

# MindustryS

*A high-performance, quality-of-life desktop fork of Mindustry v8 — built for smoother late-game megabases and everyday play.*

[![Release](https://img.shields.io/github/v/release/SenseMade/MindustryS?include_prereleases&label=Release)](https://github.com/SenseMade/MindustryS/releases)
![Mindustry Version](https://img.shields.io/badge/Mindustry-v8%20(160.8)-orange)
![Java](https://img.shields.io/badge/Java-17%2B-blue)
[![License](https://img.shields.io/badge/License-GPLv3-green)](LICENSE)

[Performance](#performance) · [MindustryS Exclusives](#mindustrys-exclusives) · [More Quality of Life](#more-quality-of-life) · [Benchmarks](#benchmarks) · [Getting Started](#getting-started) · [Compatibility & Safety](#compatibility--safety) · [Build from Source](#building-from-source)

</div>

---

## Performance

MindustryS is engineered to keep late-game sectors, massive waves, and dense factories responsive long after single-core vanilla begins to slow down:

- **Multi-Core Simulation:** Spreads heavy building, turret, unit, bullet, and physics updates across up to 8 CPU worker threads so megabases stay smooth instead of bottlenecking on a single core.
- **Hardware-Accelerated World Rendering:** Uses OpenGL 3.3+ GPU acceleration to keep camera panning and zooming fluid over thousands of conveyors, ducts, conduits, turrets, and units (automatically falls back cleanly on older GPUs).
- **Adaptive Effect De-Cluttering:** Intelligently merges stacked, overlapping visual effects during intense combat with 5 presets (**Off**, **Conservative**, **Balanced**, **Aggressive**, and **Dynamic**) — keeping frame rates high without hiding important combat cues.
- **Compare Anytime In-Game:** Toggle **Multi-Core Engine**, **GPU Instanced Rendering**, and **Effect Deduplication** live under **Settings → Graphics** to feel the difference against vanilla on your own saves.

---

## MindustryS Exclusives

Features built specifically for MindustryS to make inspecting, managing, and playing large games effortless:

- **Info Card Stamping ("Stampify"):** Pin live telemetry for any building or unit — ally or visible enemy — right onto your HUD.
  - Hold **Alt** (rebindable under **Controls → Fork QoL**) + **Left-Click** a building or unit to pick up its info card, then drag and drop it onto the HUD info box — or **Right-Click** while holding to quick-lock it in place.
  - Click a stamped card anytime to **pan the camera to the building**, **spectate the unit**, or **jump straight to a unit's controlling logic processor**.
  - If a stamped target disappears into fog of war or is destroyed, the card freezes in grayscale so you keep its last-known stats until you dismiss it.
- **Balanced Spatial Audio & Desktop Window QoL:**
  - **Balanced Spatial Audio** (**Settings → Sound**) scales sound falloff with camera zoom so distant action stays audible when zoomed out without blasting your ears up close, trims harsh center loudness, and smoothly compresses stacked ambient loops from drills, generators, and reactors.
  - **Mute In Background** silences music, sound effects, and ambient audio whenever you alt-tab while keeping UI cues active.
  - **Flash Taskbar On Win/Lose** (**Settings → Game**) flashes the taskbar icon orange when a match ends while the window is in the background.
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

Every QoL feature below can be toggled individually under **Settings → Fork QoL**, with a one-click reset back to vanilla defaults:

- **Combat & World Overlays:** Compact unit HP & shield bars, active status effect timers, carried item counts on units, ally & enemy turret range circles, enemy hover info & ranges (with team-colored names), building craft/factory progress bars, and aggregated floating damage & heal numbers (with configurable minimum threshold).
- **HUD & Inspection:** Next-wave preview (unit breakdown, total HP, and boss indicator), core item net gain/loss rates with near-full tinting, building input item/payload progress bars, liquid volume & per-second flux bars, compact power HUD with net grid load %, numeric HP inside health bars, and a unit carried-item bar.
- **Building & Camera:** Unlimited schematic size (with clean scaled previews), expanded min/max camera zoom multipliers, and an option to hide non-solid decorative blocks (**Settings → Graphics**).

---

## Benchmarks

Headless simulation across 8 worker threads:

| Scenario | Vanilla | MindustryS | Speedup |
| :--- | :---: | :---: | :---: |
| **Standard Heavy** (~1,900 buildings, 800 turrets, 1,600 units) | `14.08 ms/tick` | `6.14 ms/tick` | **2.29x faster** |
| **Mega Late-Game** (~5,500 buildings, 1,600 turrets, 2,400 units) | `15.13 ms/tick` | `7.11 ms/tick` | **2.13x faster** |

In heavy-base rendering (~2,600 visible blocks), MindustryS averages **~2.18 ms/frame** with roughly **80% fewer fallback draw calls** on OpenGL 3.3+ GPUs.

> [!NOTE]
> Actual gains depend on your CPU core count, GPU, and map layout. You can toggle **Multi-Core Engine** and **GPU Instanced Rendering** in **Settings → Graphics** anytime to compare directly on your own saves.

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

- **Vanilla Multiplayer & Saves:** Built on Mindustry v8 (**build 160.8**), so it joins standard v8 160.8 multiplayer servers and reads/writes standard saves.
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
  - Tests: `gradlew.bat :tests:test --tests MultiCoreTests --tests ForkQoLTests --tests ApplicationTests` and `gradlew.bat :launcher:test`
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
