# MindustryS Sidebar Tool API

MindustryS provides a unified **Sidebar Tool API** (`mindustry.ui.sidebar`) used by both built-in sidebar tabs (**Chat, Watcher, Console, Stickers, Rewind, Schematics**) and external **Java / JavaScript mods**.

Mods can register custom **drawer panel tools** and **collapsed-edge status pills** safely at any time—even before the HUD finishes building or when the player has disabled the Left Sidebar in settings.

---

## Core Classes

| Class | Purpose |
|---|---|
| `mindustry.ui.sidebar.SidebarTools` | Global registry (`register`, `unregister`, `get`, `all`), user ordering/hiding/pill preferences, and crash isolation. |
| `mindustry.ui.sidebar.SidebarTool` | Tool descriptor with fluent builder methods for UI, header actions, badges, collapsed pills, visibility, and lifecycle hooks. |
| `mindustry.ui.sidebar.SidebarToolContext` | Runtime context passed into tool callbacks (`open`, `close`, `focusField`, `snapScrollBottom`, `guardScrollFocus`, `refreshHeader`, `refreshPills`, `notifyAlert`). |
| `mindustry.ui.sidebar.SidebarToolPill` | Structured compact status pill shown on the left edge when the sidebar is collapsed (icon + short text + accent color + optional click handler). |
| `mindustry.ui.sidebar.SidebarToolUI` | Shared dark-glass UI helpers (`pageBody`, `card`, `sectionHeader`, `scrollPane`, `metricRow`, `actionButton`, `iconButton`, `searchField`). |

---

## Quick Start — Java Mod

```java
import arc.graphics.*;
import arc.scene.ui.layout.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.mod.*;
import mindustry.ui.sidebar.*;

public class DpsMeterMod extends Mod{
    private final SidebarToolPill pill = SidebarToolPill.of(Icon.turret, "DPS: 0/s", Color.valueOf("6ee7b7"));
    private float currentDps = 0f;

    @Override
    public void init(){
        SidebarTools.register(
            new SidebarTool("dps-meter.main")
                .title("DPS Meter")
                .source("DPS Meter")
                .icon(Icon.turret)
                .order(100)
                .headerActions((bar, ctx) -> {
                    bar.add(SidebarToolUI.iconButton(Icon.refresh, "Reset", () -> currentDps = 0f)).size(28f);
                })
                .page((root, ctx) -> {
                    Table body = SidebarToolUI.pageBody(root, ctx);
                    SidebarToolUI.sectionHeader(body, "Defense Output");
                    SidebarToolUI.card(body, card -> {
                        SidebarToolUI.metricRow(card, "Total DPS", () -> Math.round(currentDps) + " /s", Pal.accent);
                    });
                })
                .pill(() -> pill.text("DPS: " + Math.round(currentDps) + "/s").visible(currentDps > 0f))
                .onUpdate((visibleInDrawer, ctx) -> {
                    // Runs each frame while sidebar is active (even when closed, so pills stay live)
                })
                .onWorldLoad(ctx -> currentDps = 0f)
        );
    }
}
```

---

## Quick Start — JavaScript Mod

```js
// Detect MindustryS gracefully so your mod still loads on vanilla Mindustry:
try {
    const SidebarTools = Packages.mindustry.ui.sidebar.SidebarTools;
    const SidebarTool = Packages.mindustry.ui.sidebar.SidebarTool;
    const SidebarToolPill = Packages.mindustry.ui.sidebar.SidebarToolPill;
    const SidebarToolUI = Packages.mindustry.ui.sidebar.SidebarToolUI;

    let count = 0;
    const pill = SidebarToolPill.of(Icon.star, "Clicks: 0", Pal.accent);

    const tool = new SidebarTool("example-js.counter")
        .title("Click Counter")
        .source("Example JS")
        .icon(Icon.star)
        .page((root, ctx) => {
            const body = SidebarToolUI.pageBody(root, ctx);
            SidebarToolUI.card(body, card => {
                SidebarToolUI.metricRow(card, "Clicks", () => String(count), Pal.accent);
                card.add(SidebarToolUI.actionButton("+1 Click", () => {
                    count++;
                    ctx.refreshPills();
                })).growX().height(32).padTop(6);
            });
        })
        .pill(() => pill.text("Clicks: " + count));

    Events.on(ClientLoadEvent, () => SidebarTools.register(tool));
} catch (ignored) {
    // Running on vanilla Mindustry without MindustryS Sidebar Tool API
}
```

---

## Lifecycle & Best Practices

- **Unique IDs:** Namespace your tool ID with your mod name (e.g. `my-mod.calculator`). Built-in IDs use `mindustrys.*`.
- **Reuse `SidebarToolPill` instances:** Mutate and return a single `SidebarToolPill` from `.pill(...)` to avoid per-frame allocations. At most 5 active pills are displayed on the collapsed left edge at once, and players can toggle pills per tool in **Manage Sidebar Tools**.
- **Scroll panes:** Always wrap scrollable lists with `SidebarToolUI.scrollPane(content, ctx)` so mouse-wheel scrolling works cleanly without fighting camera zoom. Use `ctx.snapScrollBottom(pane)` inside `.onReveal(...)` to avoid animated scroll rolling when opening the drawer.
- **Per-tool crash isolation:** Any uncaught exception thrown in `page`, `headerActions`, `onUpdate`, `onReveal`, `onHide`, `badge`, or `pill` is caught and isolated—only your tool's tab shows an error card with **Disable** and **Retry** buttons while the rest of the sidebar and game HUD remain unaffected.
- **Player control:** Players can reorder tools, hide any non-core tool, or disable collapsed pills from the rail **⚙** button or **Settings → MindustryS → Sidebar Tools**. Built-in **Chat** and **Watcher** remain locked as core tabs; hiding **Console** automatically restores vanilla F8 Console.
