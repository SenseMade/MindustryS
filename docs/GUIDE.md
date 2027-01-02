# MindustryS — Visual Demonstration & User Guide (`v0.6.1`)

> **Languages:** **English** · [简体中文](GUIDE_zh_CN.md) · [Русский](GUIDE_ru.md) · [← Back to README](../README.md)

This guide mirrors the official **MindustryS Demonstration Video** chapter-for-chapter, using the exact same framed visuals and real benchmarks measured on **official Vanilla Mindustry `v160.9` vs. MindustryS `v0.6.1`** (RTX 4060 Laptop GPU, 1280×720, un-throttled live measurements).

> [!NOTE]
> **Hardware Utilization:** MindustryS deliberately puts more of your CPU cores and GPU to work to deliver higher FPS and locked 60 TPS. Higher CPU/GPU utilization and heat are expected when uncapped — use **Sim Tick Cap**, **Lighting Resolution**, **Bloom Resolution**, and **Effect Deduplication** to tune your preferred balance.

---

## Quick-Reference Keybinds

| Keybind | Action |
| :--- | :--- |
| **`1 – 0`** *(sidebar open/hovered)* | Switch Left Sidebar tabs & pinned schematic tags |
| **`Alt + Scroll`** | Scroll the active Sidebar tab above viewports and nested mod panels without zooming the map |
| **`Alt + Right-Click`** | Pin any building, unit, or player as a **Rainbow Sticker** (player pins survive respawns) |
| **`Right-Click` on Sticker** | Flip between **Full Stats** and **Live Square Camera Viewport** (`Scroll` zooms viewport) |
| **`F` / `B` / Hold Schematic** | Auto-expand **Temporary Info** with Schematic Breakdown (auto-collapses when done) |
| **`Hold Alt`** *(over any tile)* | Open **Tile Forensics** (who built, rotated, configured, or destroyed the tile — SP & vanilla MP) |
| **`F4`** *(Tap / Hold + `Scroll`)* | Toggle and resize **Cursor Range Viewer** with combined threat border |
| **`F7`** | Take an instant off-thread **Rewind Snapshot** (zero frame freeze) |

---

## 1. Engine Performance Benchmarks *(Official Vanilla `v160.9` vs. MindustryS `v0.6.1`)*

| Benchmark Test | Vanilla `v160.9` | MindustryS `v0.6.1` | Speedup |
| :--- | ---: | ---: | ---: |
| **1. Multi-Core Simulation** *(9,191 buildings + 371 units firing)* | `53.9 FPS` (`18.56 ms`) | **`81.1 FPS`** (`12.32 ms`) | **`1.50×`** |
| **2. GPU-Instanced Rendering & Lighting** *(night lighting + bloom + 264 units)* | `146.2 FPS` (`6.84 ms`) | **`281.1 FPS`** (`3.56 ms`) | **`1.92×`** |
| **3. Effect Deduplication** *(extreme fireball & explosion spam)* | `125.4 FPS` (`7.97 ms`) | **`310.5 FPS`** (`3.22 ms`) | **`2.48×`** |
| **4. Cross-Tick Time-Slicing & Interpolation** *(60 TPS cap, high-Hz pacing)* | `168.7 FPS` (`p99 14.89 ms`) | **`456.8 FPS`** (`p99 2.22 ms`) | **`2.71×` · `6.7×` flatter p99** |
| **5. Spatial Draw Grid & Sub-Pixel Zoom LOD** *(23,927 buildings + 493 units)* | `94.3 FPS` (`10.61 ms`) | **`302.4 FPS`** (`3.31 ms`) | **`3.21×`** |
| **6. Lighting & Bloom Resolution Scaling** *(Low Light 1/8 + Quarter Bloom)* | `166.6 FPS` (`6.00 ms`) | **`324.5 FPS`** (`3.08 ms`) | **`1.95×`** |

### 1.1 Multi-Core Simulation
Parallel 4-color building updates, turrets, units, bullets, and power graphs distribute heavy late-game simulation across CPU P-cores.

![Multi-Core Simulation Benchmark](media/en/guide_bench_01.jpg)

### 1.2 GPU-Instanced Rendering & Circle Lighting
Conveyors, ducts, turrets, units, basic bullets, and dynamic circle lights are batched into instanced GPU draws with explicit VBO orphaning.

![GPU-Instanced Rendering and Lighting Benchmark](media/en/guide_bench_02.jpg)

### 1.3 Effect Deduplication
Spatial effect deduplication caps redundant explosion and smoke spam under heavy combat while preserving battlefield clarity.

![Effect Deduplication Benchmark](media/en/guide_bench_03.jpg)

### 1.4 Cross-Tick Time-Slicing & Zero-GC Render Interpolation
Spreads simulation slices evenly across high-refresh frames and interpolates movement cleanly between ticks, turning jagged `14.9 ms` tick spikes into a flat `2.2 ms` line.

![Cross-Tick Time-Slicing and Interpolation Benchmark](media/en/guide_bench_04.jpg)

### 1.5 Spatial Draw Grid Culling & Sub-Pixel Zoom LOD
A lazy O(1) 16×16-tile spatial grid skips off-screen entities across 240+ FPS frames and viewports, while Sub-Pixel Zoom LOD strips invisible belt items and micro-clutter when zoomed far out.

![Spatial Draw Grid and Zoom LOD Benchmark](media/en/guide_bench_05.jpg)

### 1.6 Lighting & Bloom Resolution Scaling
Tune **Lighting Resolution** (`High` 1/4, `Medium` 1/6, `Low` 1/8) and **Bloom Resolution** (`Full`, `Half`, `Quarter`) under *Settings → Graphics* to cut GPU fill load dramatically.

![Lighting and Bloom Resolution Benchmark](media/en/guide_bench_06.jpg)

---

## 2. Unified Left Sidebar & Mod HUD Merger

All MindustryS tools live in one collapsible dark-glass **Left Sidebar** (`1–0` to switch tabs, `Alt + Scroll` to scroll above nested views). If you run HUD mods such as **MI2U**, MindustryS automatically docks floating windows into sidebar tabs and reflows them cleanly. Open **Manage Sidebar** to reorder tools, toggle visibility, or pin schematic tags to the rail.

![Unified Left Sidebar and Mod HUD Merger](media/en/guide_qol_01_sidebar.jpg)

---

## 3. Rainbow Stickers & Live Square Camera Viewports

Press **`Alt + Right-Click`** on any building, unit, or player to pin them with an auto-spaced rainbow border and minimap dot. Player stickers lock onto the **player**, following them automatically across respawns and unit swaps. **`Right-Click`** any sticker card to flip between full stats and a **Live Square Camera Viewport** (`Scroll` to zoom) so you can watch two fronts at once.

![Rainbow Stickers and Live Square Viewport](media/en/guide_qol_02_stickers.jpg)

---

## 4. Temporary Info: Schematic Breakdown & Tile Forensics

### 4.1 Auto-Expanding Schematic Breakdown
Select a schematic, drag-select with **`F`**, or select ghosts with **`B`**: the **Temporary Info** tab slides out automatically showing building counts, material costs vs. core stock, and net power/item/liquid rates — then slides away cleanly once you finish.

![Auto Schematic Breakdown](media/en/guide_qol_03_breakdown.jpg)

### 4.2 Instant Tile Forensics
**`Hold Alt`** over any tile to inspect its recent action history (who built, configured, rotated, or destroyed it). Works natively in singleplayer and on vanilla multiplayer servers with zero plugins.

![Tile Forensics](media/en/guide_qol_04_forensics.jpg)

---

## 5. Smart Building & Battlefield Vision

### 5.1 Nearest-Cone Drag-Connect & Single-Row Drill Yield
Drag-connecting bridges, mass drivers, power nodes, and logic processors snaps cleanly to the nearest valid target along your drag direction. Drill placement shows a clean single-row `base / boosted` yield readout, and built drills show exact `actual / max` bars.

![Nearest-Cone Drag-Connect and Drill Yield](media/en/guide_qol_05_build.jpg)

### 5.2 `F4` Cursor Range Viewer & Detailed Sprite Minimap
Tap **`F4`** — or **hold `F4` + `Scroll`** — to probe enemy and allied turret ranges right under your cursor with a combined union threat outline. Pair it with **Detailed Sprite Minimap** under *Settings → MindustryS* to recognize individual turrets and structures at a glance.

![Cursor Range Viewer and Detailed Minimap](media/en/guide_qol_06_vision.jpg)

---

## 6. Safety Net, Crash Protection & Multiplayer

### 6.1 Watchers Alert Engine & `F7` Instant Rewind
Configure built-in and custom **Watchers** (reactor overheat, empty core items, mass deconstruct, malicious processors) and click any alert to jump directly to the problem. Press **`F7`** anytime to save an off-thread snapshot with zero frame hitch and roll back mistakes in one click.

![Watchers and Instant Rewind](media/en/guide_qol_07_safety.jpg)

### 6.2 Mod Fault Quarantine
Engine-boundary isolation catches crashing mod blocks, units, bullets, and event listeners after 3 strikes (or immediately on linkage errors), letting you copy the trace or retry without losing a long match.

![Mod Fault Quarantine](media/en/guide_qol_08_quarantine.jpg)

### 6.3 Multiplayer Chat Auto-Translation & Audio Balancer
Built-in multilingual chat translation (with a Mindustry glossary) translates server messages inline, alongside ghost-plan assist, clean connection telemetry, and a per-sound **Audio Balancer** (*Settings → Sound*).

![MP Chat Translation and Audio Balancer](media/en/guide_qol_09_mp_audio.jpg)

---

## 7. Launcher, Steam Mode & Performance Tuning

Use **MindustryS Launcher** to enable **Steam Mode** (keeping all existing Steam saves, achievements, and Workshop mods), automatic **P-Core Affinity** on hybrid CPUs, Windows dGPU borderless fullscreen + native IME visibility, and 1-click GitHub updates.

![MindustryS Launcher and Performance Settings](media/en/guide_launcher_settings.jpg)
