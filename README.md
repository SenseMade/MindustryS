# MindustryS

A performance-focused fork of **[Anuken/Mindustry](https://github.com/Anuken/Mindustry)** (v8 build 160.8), licensed under **GPLv3** (see [LICENSE](LICENSE)).

## Key Enhancements
- **Multi-Core Simulation:** Up to 8 worker threads for parallel building, turret, unit, bullet, collision, physics, avoidance, power graph, and quadtree updates (with a `MultiCoreConfig.enabled` vanilla-parity toggle).
- **OpenGL 3.3+ GPU Instancing & Static Caching:** Hardware-instanced rendering for high-volume world layers (conveyors, ducts, conduits, turrets & parts, unit bands, power lasers, bridges, pumps, basic bullets) plus expanded `drawCached` static chunks, with automatic fallback to `SpriteBatch` on older GPUs.
- **Zero-Allocation Spatial Indexing:** Flat `SpatialGridQuadTree` and 16×16 chunked `TileSpatialIndex` replacing recursive `QuadTree` allocations.
- **Adaptive Effect Deduplication:** Startup-probed (`EffectSizeProber`), visual-size-aware staggered dual-grid effect deduplication to keep heavy combat waves smooth without dropping gameplay-critical visuals.
- **Integrated Desktop QoL & Launcher:** World/HUD overlays (`ForkQoL`), logic autocomplete, unlimited schematic sizes, audio/taskbar QoL, and `MindustryS-Launcher` with P-core affinity and SHA-256 verified auto-updates.

## Benchmarks

Headless simulation (`MultiCoreTests` with 8 workers):

| Scenario | Vanilla | MindustryS | Speedup |
| :--- | :---: | :---: | :---: |
| **Standard Heavy** (~1.9k buildings, 800 turrets, 1.6k units) | `14.08 ms/tick` | `6.14 ms/tick` | **2.29x** |
| **Mega Late-Game** (~5.5k buildings, 1.6k turrets, 2.4k units) | `15.13 ms/tick` | `7.11 ms/tick` | **2.13x** |

Heavy-base rendering (`RenderProfiler`, ~2.6k visible blocks): **~2.18 ms/frame** render time with `SpriteBatch` fallback quads reduced by ~80% via GPU instancing and `drawCached` chunks.

## Requirements & Running
- **Java 17+** required. **OpenGL 3.3+** recommended for GPU instancing (automatically falls back to `SpriteBatch` when unavailable).
- **Back up your saves** before running a custom fork.
- Download the latest build from [GitHub Releases](https://github.com/SenseMade/MindustryS/releases):
  - **Desktop Client:** `java -jar Mindustry.jar`
  - **Dedicated Server:** `java -jar server-release.jar`
  - **Launcher:** `java -jar MindustryS-Launcher.jar`
  - **Steam Compatibility:** Steam owners can launch `Mindustry.jar` in Steam mode via `MindustryS-Launcher.jar` (uses your own Steam installation's `steam_api` library at runtime; no Valve binaries are distributed).

## Building from Source

Make sure [JDK 17](https://adoptium.net/temurin/releases/?os=any&arch=any&version=17) or newer is installed.

- **Windows:**
  - Desktop JAR: `gradlew.bat desktop:dist` → `desktop/build/libs/Mindustry.jar`
  - Server JAR: `gradlew.bat server:dist` → `server/build/libs/server-release.jar`
  - Launcher JAR: `gradlew.bat :launcher:jar` → `launcher/build/libs/MindustryS-Launcher.jar`
  - Tests: `gradlew.bat :tests:test --tests MultiCoreTests`, `ForkQoLTests`, `ApplicationTests`, `:launcher:test`
- **Linux / macOS:** Replace `gradlew.bat` with `./gradlew` (run `chmod +x ./gradlew` once if needed).

## Troubleshooting
- **Permission denied on `./gradlew` (Linux/macOS):** Run `chmod +x ./gradlew` once.
- **Where is `mindustry.gen`?** The `mindustry.gen` package is generated at build time by `:annotations` (from `@Remote`, entity components in `mindustry.entities.comp`, and asset indices) and is not checked into source control.

## License & Credits
- Licensed under the **GNU General Public License v3.0** ([LICENSE](LICENSE)).
- Based on **[Anuken/Mindustry](https://github.com/Anuken/Mindustry)** by Anuken and Mindustry contributors.
