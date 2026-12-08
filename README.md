# MindustryS

A performance-focused fork of **[Anuken/Mindustry](https://github.com/Anuken/Mindustry)** (v8 build 160.8), licensed under **GPLv3** (see [LICENSE](LICENSE)).

### Key Enhancements
- **Multi-Core Simulation:** Up to 8 worker threads for parallel building, turret, unit, bullet, collision, physics, avoidance, power graph, and quadtree updates (with a `MultiCoreConfig.enabled` vanilla-parity toggle).
- **OpenGL 3.3+ GPU Instancing & Static Caching:** Hardware-instanced rendering for high-volume world layers (conveyors, ducts, conduits, turrets & parts, unit bands, power lasers, bridges, pumps, basic bullets) plus expanded `drawCached` static chunks, with automatic fallback to `SpriteBatch` on older GPUs.
- **Zero-Allocation Spatial Indexing:** Flat `SpatialGridQuadTree` and 16×16 chunked `TileSpatialIndex` replacing recursive `QuadTree` allocations.
- **Adaptive Effect Deduplication:** Startup-probed (`EffectSizeProber`), visual-size-aware staggered dual-grid effect deduplication to prevent late-game particle lag without dropping gameplay-critical effects.
- **Integrated Desktop QoL & Launcher:** World/HUD overlays (`ForkQoL`), logic autocomplete, unlimited schematic sizes, audio/taskbar QoL, and `Mindustry-MultiCore-Launcher` with P-core affinity and SHA-256 verified auto-updates.

### Requirements & Running
- **Java 17+** required. **OpenGL 3.3+** recommended for GPU instancing (automatically falls back to `SpriteBatch` when unavailable).
- **Back up your saves** before running a custom fork.
- **Desktop Client:** `java -jar Mindustry.jar`
- **Dedicated Server:** `java -jar server-release.jar`
- **Multi-Core Launcher:** `java -jar Mindustry-MultiCore-Launcher.jar`

### Building from Source
- Desktop JAR: `./gradlew desktop:dist` (`gradlew.bat desktop:dist` on Windows)
- Server JAR: `./gradlew server:dist`
- Launcher JAR: `./gradlew :launcher:jar`
- Tests: `./gradlew :tests:test --tests MultiCoreTests`, `ForkQoLTests`, `ApplicationTests`, `:launcher:test`

---

![Logo](core/assets-raw/sprites/ui/logo.png)

[![Build Status](https://github.com/Anuken/Mindustry/workflows/Tests/badge.svg?event=push)](https://github.com/Anuken/Mindustry/actions)
[![Discord](https://img.shields.io/discord/391020510269669376.svg?logo=discord&logoColor=white&logoWidth=20&labelColor=7289DA&label=Discord&color=17cf48)](https://discord.gg/mindustry)  

The automation tower defense RTS, written in Java.

_[Trello Board](https://trello.com/b/aE2tcUwF/mindustry-40-plans)_  
_[Wiki](https://mindustrygame.github.io/wiki)_  
_[Javadoc](https://mindustrygame.github.io/docs/)_ 

## Contributing

See [CONTRIBUTING](CONTRIBUTING.md) for general code style and PR guidelines.

If you are a first-time contributor looking for features to implement or bugs to fix, see the issues tagged with 'candidate' [in the Mindustry-Suggestions repostiory](https://github.com/Anuken/Mindustry-Suggestions/issues?q=is%3Aissue%20state%3Aopen%20label%3Acandidate).

## Building

Bleeding-edge builds are generated automatically for every commit. You can see them [here](https://github.com/Anuken/MindustryBuilds/releases).

If you'd rather compile on your own, follow these instructions.
First, make sure you have [JDK 17](https://adoptium.net/temurin/releases/?os=any&arch=any&version=17) installed. **Other JDK versions will not work.** Open a terminal in the Mindustry directory and run the following commands:

### Windows

_Running:_ `gradlew desktop:run`  
_Building:_ `gradlew desktop:dist`  
_Sprite Packing:_ `gradlew tools:pack`

### Linux/Mac OS

_Running:_ `./gradlew desktop:run`  
_Building:_ `./gradlew desktop:dist`  
_Sprite Packing:_ `./gradlew tools:pack`

### Server

Server builds are bundled with each released build (in Releases). If you'd rather compile on your own, replace 'desktop' with 'server', e.g. `gradlew server:dist`.

### Android

1. Install the Android SDK [here.](https://developer.android.com/studio#command-tools) Make sure you're downloading the "Command line tools only", as Android Studio is not required.
2. In the unzipped Android SDK folder, find the cmdline-tools directory. Then create a folder inside of it called `latest` and put all of its contents into the newly created folder.
3. In the same directory run the command `sdkmanager --licenses` (or `./sdkmanager --licenses` if on linux/mac)
4. Set the `ANDROID_HOME` environment variable to point to your unzipped Android SDK directory.
5. Enable developer mode on your device/emulator. If you are on testing on a phone you can follow [these instructions](https://developer.android.com/studio/command-line/adb#Enabling), otherwise you need to google how to enable your emulator's developer mode specifically.
6. Run `gradlew android:assembleDebug` (or `./gradlew` if on linux/mac). This will create an unsigned APK in `android/build/outputs/apk`.

To debug the application on a connected device/emulator, run `gradlew android:installDebug android:run`.

### Troubleshooting

#### Permission Denied

If the terminal returns `Permission denied` or `Command not found` on Mac/Linux, run `chmod +x ./gradlew` before running `./gradlew`. *This is a one-time procedure.*

#### Where is the `mindustry.gen` package?

As the name implies, `mindustry.gen` is generated *at build time* based on other code. You will not find source code for this package in the repository, and it should not be edited by hand.

The following is a non-exhaustive list of the "source" of generated code in `mindustry.gen`:

- `Call`, `*Packet` classes: Generated from methods marked with `@Remote`.
- All entity classes (`Unit`, `EffectState`, `Posc`, etc): Generated from component classes in the `mindustry.entities.comp` package, and combined using definitions in `mindustry.content.UnitTypes`.
- `Sounds`, `Musics`, `Tex`, `Icon`, etc: Generated based on files in the respective asset folders.

---

Gradle may take up to several minutes to download files. Be patient. <br>
After building, the output .JAR file should be in `/desktop/build/libs/Mindustry.jar` for desktop builds, and in `/server/build/libs/server-release.jar` for server builds.

## Feature Requests

Post feature requests and feedback [here](https://github.com/Anuken/Mindustry-Suggestions/issues/new/choose).

## AI

- Mindustry does not and **will never** contain art, music, sounds, icons or other assets generated by AI.
- The same applies to any base writing in the game (`bundle.properties`).
    - There have historically been a few user-submitted *translation* PRs that used AI (as well as terrible machine-translated ones before mainstream LLMs existed), but they are frowned upon.
    - AI can be used to check work, but don't use it for translations verbatim, as it is usually awful and lacking context.
    - I cannot personally verify the quality or amount of machine-translated content in a translation bundle, since I don't speak every language.
- Pull requests with AI-generated code are **not accepted**.
- Mindustry **does** contain code written with AI, particularly in tests.

## Downloads

| [![](https://static.itch.io/images/badge.svg)](https://anuke.itch.io/mindustry)    |    [![](https://play.google.com/intl/en_us/badges/images/generic/en-play-badge.png)](https://play.google.com/store/apps/details?id=io.anuke.mindustry)   |    [![](https://fdroid.gitlab.io/artwork/badge/get-it-on.png)](https://f-droid.org/packages/io.anuke.mindustry)	| [![](https://flathub.org/assets/badges/flathub-badge-en.svg)](https://flathub.org/apps/details/com.github.Anuken.Mindustry)  
|---	|---	|---	|---	|
