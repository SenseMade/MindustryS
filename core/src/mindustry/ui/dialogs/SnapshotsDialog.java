package mindustry.ui.dialogs;

import arc.*;
import arc.func.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.input.*;
import arc.math.*;
import arc.scene.*;
import arc.scene.event.*;
import arc.scene.style.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.core.GameState.*;
import mindustry.core.*;
import mindustry.game.EventType.*;
import mindustry.game.*;
import mindustry.game.SnapshotManager.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.ui.*;

import static mindustry.Vars.*;

/**
 * Esc-menu accessible dialog for inspecting, pinning, promoting, and rewinding snapshots.
 */
public class SnapshotsDialog extends BaseDialog{
    private static @Nullable Texture stickersIconTex;
    private static @Nullable Drawable stickersIconDraw;
    private static @Nullable Texture rewindIconTex;
    private static @Nullable Drawable rewindIconDraw;

    private Table listTable;
    private ScrollPane pane;
    private int lastVersion = -1;
    private int lastEntryCount = -1;
    private @Nullable String expandedSnapshotId = null;
    private final ObjectFloatMap<String> cardExpandAnims = new ObjectFloatMap<>();

    public SnapshotsDialog(){
        super("@snapshots");
        shouldPause = true;

        addCloseButton();
        buttons.button("@sidebar.snapshots.take", Icon.save, () -> {
            if(control != null && control.snapshots != null && control.snapshots.takeSnapshot(true)){
                rebuild();
            }
        }).disabled(b -> control == null || control.snapshots == null || !control.snapshots.canTakeSnapshot()).size(210f, 64f);

        shown(() -> {
            lastVersion = -1;
            lastEntryCount = -1;
            setup();
        });
        onResize(this::setup);

        update(() -> {
            if(state.isMenu() && isShown()){
                hide();
                return;
            }
            if(isShown() && control != null && control.snapshots != null && lastVersion != control.snapshots.version()){
                boolean autoScroll = control.snapshots.getEntries().size != lastEntryCount;
                rebuild(autoScroll);
            }
        });

        Events.on(StateChangeEvent.class, e -> {
            if(e.to == State.menu){
                expandedSnapshotId = null;
                lastEntryCount = -1;
                cardExpandAnims.clear();
                if(isShown()){
                    hide();
                }
            }
        });
    }

    private void setup(){
        cont.clear();
        listTable = new Table();
        listTable.top().margin(8f);

        pane = new ScrollPane(listTable);
        pane.setFadeScrollBars(false);
        pane.setScrollingDisabled(true, false);

        cont.table(hdr -> {
            hdr.left();
            hdr.label(() -> {
                if(control == null || control.snapshots == null) return "";
                if(!ForkQoL.autoSnapshots) return "[lightgray]" + Core.bundle.get("snapshots.disabled", "Auto-Save Snapshots disabled in MindustryS settings.") + "[]";
                if(state.gameOver) return "[scarlet]" + Core.bundle.get("snapshots.gameover", "Game Over — choose a snapshot to rewind.") + "[]";
                if(state.isPaused()) return "[lightgray]" + Core.bundle.format("snapshots.pausednext", formatCountdown(control.snapshots.secondsUntilNextAuto())) + "[]";
                return "[lightgray]" + Core.bundle.format("snapshots.next", formatCountdown(control.snapshots.secondsUntilNextAuto())) + "[]";
            }).left().growX();
        }).width(Math.min(720f, Core.graphics.getWidth() / Scl.scl(1f) * 0.9f)).padBottom(6f).row();

        cont.add(pane).width(Math.min(720f, Core.graphics.getWidth() / Scl.scl(1f) * 0.9f)).growY().row();
        rebuild();
    }

    public void rebuild(){
        rebuild(true);
    }

    private void rebuild(boolean autoScrollBottom){
        if(listTable == null) return;
        float prevScrollY = pane != null ? pane.getScrollY() : 0f;
        listTable.clear();

        if(control == null || control.snapshots == null){
            listTable.add("[lightgray]" + Core.bundle.get("snapshots.unavailable", "Snapshot manager unavailable.") + "[]").pad(20f);
            return;
        }
        lastVersion = control.snapshots.version();

        Seq<SnapshotEntry> entries = control.snapshots.getEntries();
        lastEntryCount = entries.size;
        if(expandedSnapshotId != null && !entries.contains(e -> expandedSnapshotId.equals(e.id))){
            expandedSnapshotId = null;
        }
        int liveIdx = control.snapshots.getCurrentInsertionIndex();

        TextureRegion def = Core.atlas.find("nomap");
        float cardWidth = Math.min(680f, Core.graphics.getWidth() / Scl.scl(1f) * 0.85f);

        for(int i = 0; i <= entries.size; i++){
            if(i == liveIdx){
                listTable.add(buildDialogLiveCard(def)).width(cardWidth).padBottom(6f).row();
            }
            if(i >= entries.size) break;

            final SnapshotEntry entry = entries.get(i);
            ExpandableSnapshotCard card = new ExpandableSnapshotCard(
                false,
                entry,
                def,
                () -> expandedSnapshotId,
                id -> expandedSnapshotId = id.equals(expandedSnapshotId) ? null : id,
                cardExpandAnims,
                pane,
                () -> {
                    if(entry.id.equals(expandedSnapshotId)){
                        expandedSnapshotId = null;
                    }
                    cardExpandAnims.remove(entry.id, 0f);
                }
            );
            listTable.add(card).width(cardWidth).padBottom(6f).row();
        }

        if(entries.isEmpty()){
            listTable.add("[lightgray]" + Core.bundle.get("snapshots.empty", "No saved snapshots yet. Use \"Take Snapshot\" or wait for the auto-snapshot interval.") + "[]")
                .labelAlign(Align.center).pad(16f).row();
        }

        Time.runTask(0f, () -> {
            if(pane != null){
                pane.layout();
                if(autoScrollBottom){
                    pane.setScrollPercentY(1f);
                }else{
                    pane.setScrollY(Mathf.clamp(prevScrollY, 0f, pane.getMaxY()));
                    pane.updateVisualScroll();
                }
            }
        });
    }

    public static Drawable getStickersIcon(){
        if(stickersIconDraw != null && (stickersIconTex == null || !stickersIconTex.isDisposed())){
            return stickersIconDraw;
        }
        Drawable loaded = loadCustomIconDrawable("sprites/icon-select-add.png", () -> Icon.star);
        if(stickersIconTex != null){
            stickersIconDraw = loaded;
        }
        return loaded;
    }

    public static Drawable getRewindIcon(){
        if(rewindIconDraw != null && (rewindIconTex == null || !rewindIconTex.isDisposed())){
            return rewindIconDraw;
        }
        Drawable loaded = loadCustomIconDrawable("sprites/icon-save-rewind.png", () -> Icon.undo);
        if(rewindIconTex != null){
            rewindIconDraw = loaded;
        }
        return loaded;
    }

    public static float customGlyphSize(){
        return (Icon.save != null && Icon.save.getMinWidth() > 4f) ? Icon.save.getMinWidth() : Scl.scl(28f);
    }

    private static Drawable loadCustomIconDrawable(String assetPath, Prov<Drawable> fallback){
        if(!headless && Core.graphics != null && Core.files != null && Core.files.internal(assetPath).exists()){
            try{
                Texture tex = new Texture(Core.files.internal(assetPath));
                tex.setFilter(Texture.TextureFilter.linear);
                if(assetPath.contains("select-add")){
                    stickersIconTex = tex;
                }else if(assetPath.contains("save-rewind")){
                    rewindIconTex = tex;
                }
                TextureRegionDrawable draw = new TextureRegionDrawable(new TextureRegion(tex)){
                    @Override
                    public void draw(float x, float y, float width, float height){
                        float s = customGlyphSize();
                        float cx = x + width * 0.5f;
                        float cy = y + height * 0.5f;
                        Draw.rect(region, cx, cy, s, s);
                    }

                    @Override
                    public void draw(float x, float y, float originX, float originY, float width, float height, float scaleX, float scaleY, float rotation){
                        float s = customGlyphSize();
                        float cx = x + width * scaleX * 0.5f;
                        float cy = y + height * scaleY * 0.5f;
                        float w = s * scaleX;
                        float h = s * scaleY;
                        Draw.rect(region, cx, cy, w, h, w * 0.5f, h * 0.5f, rotation);
                    }

                    @Override
                    public float imageSize(){
                        return customGlyphSize() / Math.max(0.01f, Scl.scl(1f));
                    }

                    @Override
                    public float getMinWidth(){
                        return customGlyphSize();
                    }

                    @Override
                    public float getMinHeight(){
                        return customGlyphSize();
                    }
                };
                return draw;
            }catch(Throwable t){
                Log.err("Failed to load custom icon " + assetPath, t);
            }
        }
        Drawable fb = fallback != null ? fallback.get() : null;
        if(fb != null) return fb;
        return new BaseDrawable(){
            {
                setMinWidth(30f);
                setMinHeight(30f);
            }
        };
    }

    public static Table createSnapshotIconButton(
        Prov<Drawable> iconProv,
        float btnSize,
        float iconSize,
        Prov<Color> iconColorProv,
        Prov<Color> borderColorProv,
        Boolp litProv,
        Boolp disabledProv,
        Prov<String> tooltipProv,
        Runnable onClick
    ){
        final boolean[] hovered = {false};
        final boolean[] pressed = {false};
        final float[] hoverAnim = {0f};
        final float[] pressAnim = {0f};

        Table btn = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                boolean disabled = disabledProv != null && disabledProv.get();
                boolean lit = litProv != null && litProv.get();
                float cut = Scl.scl(4f);
                float h = disabled ? 0f : hoverAnim[0];
                float p = disabled ? 0f : pressAnim[0];
                float aScale = disabled ? 0.35f : 1f;

                Draw.color(0.03f, 0.035f, 0.05f, (0.78f + 0.14f * h) * parentAlpha * aScale);
                fillOctagonRect(x, y, width, height, cut);

                if(lit){
                    Color bc = borderColorProv != null ? borderColorProv.get() : Pal.accent;
                    Draw.color(bc, (0.14f + 0.08f * h) * parentAlpha * aScale);
                    fillOctagonRect(x, y, width, height, cut);
                }else if(h > 0.01f){
                    Draw.color(1f, 1f, 1f, 0.08f * h * parentAlpha * aScale);
                    fillOctagonRect(x, y, width, height, cut);
                }
                if(p > 0.01f){
                    Draw.color(1f, 1f, 1f, 0.18f * p * parentAlpha * aScale);
                    fillOctagonRect(x, y, width, height, cut);
                }

                Color border = borderColorProv != null ? borderColorProv.get() : Color.white;
                float bAlpha = lit ? Mathf.lerp(0.85f, 1.0f, h) : Mathf.lerp(0.42f, 0.98f, h);
                Draw.color(border, bAlpha * parentAlpha * aScale);
                strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.3f));
                Draw.reset();
            }
        };
        btn.touchable = Touchable.enabled;

        Element iconEl = new Element(){
            @Override
            public void draw(){
                Drawable icon = iconProv != null ? iconProv.get() : null;
                if(icon == null) return;
                boolean disabled = disabledProv != null && disabledProv.get();
                float h = disabled ? 0f : hoverAnim[0];
                float p = disabled ? 0f : pressAnim[0];
                Color c = iconColorProv != null ? iconColorProv.get() : Color.white;
                Draw.color(c.r, c.g, c.b, c.a * parentAlpha * (disabled ? 0.35f : 1f));
                if(icon instanceof TransformDrawable td){
                    float nat = Math.max(1f, icon.getMinWidth());
                    float sc = (Scl.scl(iconSize) / nat) * (1f + 0.14f * h - 0.14f * p);
                    float cx = x + width * 0.5f;
                    float cy = y + height * 0.5f - Scl.scl(1.0f * p);
                    td.draw(cx, cy, 0f, 0f, 0f, 0f, sc, sc, 0f);
                }else{
                    float sz = Scl.scl(iconSize) * (1f + 0.14f * h - 0.14f * p);
                    float ix = x + (width - sz) * 0.5f;
                    float iy = y + (height - sz) * 0.5f - Scl.scl(1.0f * p);
                    icon.draw(ix, iy, sz, sz);
                }
                Draw.reset();
            }
        };
        iconEl.touchable = Touchable.disabled;
        btn.add(iconEl).grow();

        btn.update(() -> {
            if(!hovered[0] || !Core.input.isTouched()){
                pressed[0] = false;
            }
            boolean disabled = disabledProv != null && disabledProv.get();
            hoverAnim[0] = Mathf.lerpDelta(hoverAnim[0], (!disabled && hovered[0]) ? 1f : 0f, 0.30f);
            pressAnim[0] = Mathf.lerpDelta(pressAnim[0], (!disabled && pressed[0]) ? 1f : 0f, 0.45f);
        });
        btn.addListener(new InputListener(){
            @Override
            public void enter(InputEvent event, float x, float y, int pointer, Element fromActor){
                if(pointer == -1) hovered[0] = true;
            }

            @Override
            public void exit(InputEvent event, float x, float y, int pointer, Element toActor){
                if(pointer == -1){
                    hovered[0] = false;
                    pressed[0] = false;
                }
            }

            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(button == KeyCode.mouseLeft && pointer == 0 && (disabledProv == null || !disabledProv.get())){
                    pressed[0] = true;
                }
                return false;
            }
        });
        if(tooltipProv != null){
            btn.addListener(new Tooltip(t -> t.background(Styles.black8).margin(4f).label(tooltipProv::get).style(Styles.outlineLabel)));
        }
        btn.clicked(() -> {
            if((disabledProv == null || !disabledProv.get()) && onClick != null){
                onClick.run();
            }
        });
        return btn;
    }

    public static Table createSnapshotLabeledButton(
        Prov<Drawable> iconProv,
        float iconSize,
        Prov<Color> iconColorProv,
        Prov<Color> borderColorProv,
        Boolp litProv,
        Prov<String> textProv,
        Prov<String> tooltipProv,
        Runnable onClick
    ){
        final boolean[] hovered = {false};
        final boolean[] pressed = {false};
        final float[] hoverAnim = {0f};
        final float[] pressAnim = {0f};

        Table btn = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                boolean lit = litProv != null && litProv.get();
                float cut = Scl.scl(4f);
                float h = hoverAnim[0];
                float p = pressAnim[0];

                Draw.color(0.03f, 0.035f, 0.05f, (0.78f + 0.14f * h) * parentAlpha);
                fillOctagonRect(x, y, width, height, cut);

                if(lit){
                    Color bc = borderColorProv != null ? borderColorProv.get() : Pal.accent;
                    Draw.color(bc, (0.14f + 0.08f * h) * parentAlpha);
                    fillOctagonRect(x, y, width, height, cut);
                }else if(h > 0.01f){
                    Draw.color(1f, 1f, 1f, 0.08f * h * parentAlpha);
                    fillOctagonRect(x, y, width, height, cut);
                }
                if(p > 0.01f){
                    Draw.color(1f, 1f, 1f, 0.18f * p * parentAlpha);
                    fillOctagonRect(x, y, width, height, cut);
                }

                Color border = borderColorProv != null ? borderColorProv.get() : Color.white;
                float bAlpha = lit ? Mathf.lerp(0.85f, 1.0f, h) : Mathf.lerp(0.42f, 0.98f, h);
                Draw.color(border, bAlpha * parentAlpha);
                strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.3f));
                Draw.reset();
            }
        };
        btn.touchable = Touchable.enabled;
        btn.left().margin(4f, 12f, 4f, 12f);

        Element iconEl = new Element(){
            @Override
            public void draw(){
                Drawable icon = iconProv != null ? iconProv.get() : null;
                if(icon == null) return;
                float h = hoverAnim[0];
                float p = pressAnim[0];
                Color c = iconColorProv != null ? iconColorProv.get() : Color.white;
                Draw.color(c.r, c.g, c.b, c.a * parentAlpha);
                if(icon instanceof TransformDrawable td){
                    float nat = Math.max(1f, icon.getMinWidth());
                    float sc = (Scl.scl(iconSize) / nat) * (1f + 0.12f * h - 0.12f * p);
                    float cx = x + width * 0.5f;
                    float cy = y + height * 0.5f - Scl.scl(1.0f * p);
                    td.draw(cx, cy, 0f, 0f, 0f, 0f, sc, sc, 0f);
                }else{
                    float sz = Scl.scl(iconSize) * (1f + 0.12f * h - 0.12f * p);
                    float ix = x + (width - sz) * 0.5f;
                    float iy = y + (height - sz) * 0.5f - Scl.scl(1.0f * p);
                    icon.draw(ix, iy, sz, sz);
                }
                Draw.reset();
            }
        };
        iconEl.touchable = Touchable.disabled;
        btn.add(iconEl).size(iconSize + 4f).padRight(8f);
        btn.label(textProv::get).left().growX();

        btn.update(() -> {
            if(!hovered[0] || !Core.input.isTouched()){
                pressed[0] = false;
            }
            hoverAnim[0] = Mathf.lerpDelta(hoverAnim[0], hovered[0] ? 1f : 0f, 0.30f);
            pressAnim[0] = Mathf.lerpDelta(pressAnim[0], pressed[0] ? 1f : 0f, 0.45f);
        });
        btn.addListener(new InputListener(){
            @Override
            public void enter(InputEvent event, float x, float y, int pointer, Element fromActor){
                if(pointer == -1) hovered[0] = true;
            }

            @Override
            public void exit(InputEvent event, float x, float y, int pointer, Element toActor){
                if(pointer == -1){
                    hovered[0] = false;
                    pressed[0] = false;
                }
            }

            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(button == KeyCode.mouseLeft && pointer == 0){
                    pressed[0] = true;
                }
                return false;
            }
        });
        if(tooltipProv != null){
            btn.addListener(new Tooltip(t -> t.background(Styles.black8).margin(4f).label(tooltipProv::get).style(Styles.outlineLabel)));
        }
        btn.clicked(() -> {
            if(onClick != null) onClick.run();
        });
        return btn;
    }

    public static class ExpandableSnapshotCard extends Table{
        private final boolean compact;
        private final SnapshotEntry entry;
        private final boolean pendingReplace;
        private final Prov<String> expandedIdProv;
        private final Cons<String> onToggleExpand;
        private final ObjectFloatMap<String> animCache;
        private final @Nullable ScrollPane ownerScroll;

        private final float pad;
        private final float thumbSmall;
        private final float thumbLarge;
        private final float headerH;
        private final float headerGap;
        private final float dividerGap;
        private final float btnColGap;
        private final float btnSize;
        private final float collapsedH;
        private final float expandedH;

        private final Table thumbWrap;
        private final Table headerGroup;
        private final Table btnsCol;

        private float expandAnim;
        private float dividerAlpha;
        private float cardHoverAnim;
        private boolean headerHovered;
        private boolean thumbHovered;

        public ExpandableSnapshotCard(
            boolean compact,
            SnapshotEntry entry,
            TextureRegion fallbackTex,
            Prov<String> expandedIdProv,
            Cons<String> onToggleExpand,
            ObjectFloatMap<String> animCache,
            @Nullable ScrollPane ownerScroll,
            Runnable onAfterDelete
        ){
            this.compact = compact;
            this.entry = entry;
            this.pendingReplace = control != null && control.snapshots != null && control.snapshots.isPendingReplace(entry);
            this.expandedIdProv = expandedIdProv;
            this.onToggleExpand = onToggleExpand;
            this.animCache = animCache;
            this.ownerScroll = ownerScroll;

            this.pad = compact ? 8f : 10f;
            this.thumbSmall = compact ? 64f : 76f;
            this.thumbLarge = compact ? 210f : 160f;
            this.headerH = compact ? 64f : 76f;
            this.headerGap = compact ? 8f : 12f;
            this.dividerGap = compact ? 10f : 12f;
            this.btnColGap = compact ? 12f : 16f;
            this.btnSize = compact ? 40f : 42f;
            float btnIconSize = compact ? 22f : 20f;
            float starSize = compact ? 16f : 18f;
            float starSlotSize = compact ? 34f : 40f;
            float row1H = compact ? 22f : 26f;
            float rowGap = compact ? 6f : 8f;
            float row2H = compact ? 36f : 42f;

            this.collapsedH = thumbSmall + pad * 2f;
            this.expandedH = headerH + dividerGap + thumbLarge + pad * 2f;

            boolean isExpanded = entry.id.equals(expandedIdProv.get());
            this.expandAnim = animCache.get(entry.id, isExpanded ? 1f : 0f);

            setClip(true);
            touchable = Touchable.childrenOnly;
            if(pendingReplace){
                color.a = 0.78f;
            }

            // 1. Thumbnail wrapper (click to expand/collapse)
            thumbWrap = new Table();
            thumbWrap.touchable = Touchable.enabled;
            BorderImage thumbImg = buildSnapshotThumb(entry, fallbackTex, compact ? 2f : 3f);
            thumbWrap.add(thumbImg).grow();
            thumbWrap.addListener(new InputListener(){
                @Override public void enter(InputEvent event, float x, float y, int pointer, Element fromActor){ if(pointer == -1) thumbHovered = true; }
                @Override public void exit(InputEvent event, float x, float y, int pointer, Element toActor){ if(pointer == -1) thumbHovered = false; }
            });
            thumbWrap.clicked(() -> onToggleExpand.get(entry.id));

            // 2. Header group (click to expand/collapse)
            headerGroup = new Table();
            headerGroup.touchable = Touchable.enabled;
            headerGroup.top().left();

            Label.LabelStyle waveStyle = compact ? Styles.smallOutlineLabel : Styles.defaultLabel;
            Label.LabelStyle textStyle = compact ? Styles.smallLabel : Styles.defaultLabel;

            headerGroup.table(top -> {
                top.left();
                top.add((compact ? "[accent]W" : "[accent]Wave ") + entry.wave + "[]", waveStyle)
                    .padRight(compact ? 5f : 8f).left();
                top.add(Strings.formatMillis(entry.playtimeMs), textStyle)
                    .color(Color.lightGray).growX().left();
                top.label(() -> SnapshotManager.formatPlaytimeDelta(
                    control != null && control.snapshots != null ? control.snapshots.getCurrentPlaytimeMs() : entry.playtimeMs,
                    entry.playtimeMs
                )).style(textStyle).color(Color.gray).right().padLeft(compact ? 4f : 8f);
            }).height(row1H).growX().left().row();

            headerGroup.table(row2 -> {
                row2.left();
                row2.table(badges -> {
                    badges.left();
                    badges.add(entry.manual ? "[accent]" + Core.bundle.get("snapshots.manual", "MANUAL") + "[]" : "[lightgray]" + Core.bundle.get("snapshots.auto", "AUTO") + "[]", textStyle).padRight(compact ? 6f : 8f);
                    if(pendingReplace){
                        badges.label(() -> {
                            if(control == null || control.snapshots == null) return "[orange]" + Core.bundle.get("snapshots.willreplace", "WILL REPLACE") + "[]";
                            if(state != null && state.isPaused()){
                                return "[orange]" + Core.bundle.get(compact ? "snapshots.willreplace" : "snapshots.willreplace.paused", compact ? "WILL REPLACE" : "WILL REPLACE (PAUSED)") + "[]";
                            }
                            return "[orange]" + Core.bundle.format(compact ? "snapshots.replacein.short" : "snapshots.replacein", formatCountdown(control.snapshots.secondsUntilNextAuto())) + "[]";
                        }).style(textStyle);
                    }
                }).growX().left();

                Table starSlot = new Table();
                starSlot.center();
                Image starImg = starSlot.image(Icon.star).size(starSize).color(Pal.accent).get();
                starImg.visible(() -> entry.pinned);
                row2.add(starSlot).size(starSlotSize).right().padLeft(4f);
            }).height(row2H).growX().left().padTop(rowGap);

            headerGroup.addListener(new InputListener(){
                @Override public void enter(InputEvent event, float x, float y, int pointer, Element fromActor){ if(pointer == -1) headerHovered = true; }
                @Override public void exit(InputEvent event, float x, float y, int pointer, Element toActor){ if(pointer == -1) headerHovered = false; }
            });
            headerGroup.clicked(() -> onToggleExpand.get(entry.id));

            // 3. Action buttons area (icon-only vertical column in sidebar, 2x2 labeled grid in dialog)
            btnsCol = new Table();
            if(compact){
                btnsCol.top().center();
                float bGap = 5f;

                btnsCol.add(createSnapshotIconButton(
                    SnapshotsDialog::getRewindIcon,
                    btnSize, btnIconSize,
                    () -> Color.white,
                    () -> Pal.accent,
                    () -> false,
                    () -> false,
                    () -> Core.bundle.get("snapshots.rewind.tip", "Rewind to this snapshot"),
                    () -> confirmRewind(entry)
                )).size(btnSize).padBottom(bGap).row();

                btnsCol.add(createSnapshotIconButton(
                    () -> Icon.star,
                    btnSize, btnIconSize,
                    () -> entry.pinned ? Pal.accent : Color.lightGray,
                    () -> entry.pinned ? Pal.accent : Color.white,
                    () -> entry.pinned,
                    () -> false,
                    () -> entry.pinned ? Core.bundle.get("snapshots.unfavorite.tip", "Unfavorite snapshot") : Core.bundle.get("snapshots.favorite.tip", "Favorite (prevent auto-cleanup)"),
                    () -> {
                        if(control != null && control.snapshots != null){
                            control.snapshots.togglePin(entry);
                        }
                    }
                )).size(btnSize).row();

                btnsCol.image().color(new Color(0.75f, 0.80f, 0.88f, 0.25f))
                    .height(1f).width(btnSize * 0.72f).padTop(bGap).padBottom(bGap).row();

                btnsCol.add(createSnapshotIconButton(
                    () -> Icon.save,
                    btnSize, btnIconSize,
                    () -> Color.white,
                    () -> Color.white,
                    () -> false,
                    () -> false,
                    () -> Core.bundle.get("snapshots.export", "Export Save"),
                    () -> promptSaveAsSlot(entry)
                )).size(btnSize).padBottom(bGap).row();

                btnsCol.add(createSnapshotIconButton(
                    () -> Icon.trash,
                    btnSize, btnIconSize,
                    () -> Pal.remove,
                    () -> Pal.remove,
                    () -> false,
                    () -> false,
                    () -> Core.bundle.get("snapshots.delete.tip", "Delete snapshot"),
                    () -> ui.showConfirm("@confirm", Core.bundle.format("snapshots.delete.confirm", entry.wave), () -> {
                        if(onAfterDelete != null) onAfterDelete.run();
                        if(control != null && control.snapshots != null){
                            control.snapshots.deleteSnapshot(entry);
                        }
                    })
                )).size(btnSize).row();
            }else{
                btnsCol.center().left();

                // Group 1: Rewind + Favorite side by side
                btnsCol.table(g1 -> {
                    g1.left();
                    g1.defaults().height(btnSize).growX().uniformX();
                    g1.add(createSnapshotLabeledButton(
                        SnapshotsDialog::getRewindIcon,
                        btnIconSize,
                        () -> Color.white,
                        () -> Pal.accent,
                        () -> false,
                        () -> Core.bundle.get("sidebar.tab.snapshots", "Rewind"),
                        () -> Core.bundle.get("snapshots.rewind.tip", "Rewind to this snapshot"),
                        () -> confirmRewind(entry)
                    )).padRight(8f);
                    g1.add(createSnapshotLabeledButton(
                        () -> Icon.star,
                        btnIconSize,
                        () -> entry.pinned ? Pal.accent : Color.lightGray,
                        () -> entry.pinned ? Pal.accent : Color.white,
                        () -> entry.pinned,
                        () -> entry.pinned ? "[gold]" + Core.bundle.get("snapshots.favorited", "Favorited") + "[]" : Core.bundle.get("snapshots.favorite", "Favorite"),
                        () -> entry.pinned ? Core.bundle.get("snapshots.unfavorite.tip", "Unfavorite snapshot") : Core.bundle.get("snapshots.favorite.tip", "Favorite (prevent auto-cleanup)"),
                        () -> {
                            if(control != null && control.snapshots != null){
                                control.snapshots.togglePin(entry);
                            }
                        }
                    ));
                }).growX().row();

                btnsCol.image().color(new Color(0.75f, 0.80f, 0.88f, 0.25f))
                    .height(1f).growX().padTop(8f).padBottom(8f).row();

                // Group 2: Save Slot + Delete side by side
                btnsCol.table(g2 -> {
                    g2.left();
                    g2.defaults().height(btnSize).growX().uniformX();
                    g2.add(createSnapshotLabeledButton(
                        () -> Icon.save,
                        btnIconSize,
                        () -> Color.white,
                        () -> Color.white,
                        () -> false,
                        () -> Core.bundle.get("snapshots.export", "Export Save"),
                        () -> Core.bundle.get("snapshots.export", "Export Save"),
                        () -> promptSaveAsSlot(entry)
                    )).padRight(8f);
                    g2.add(createSnapshotLabeledButton(
                        () -> Icon.trash,
                        btnIconSize,
                        () -> Pal.remove,
                        () -> Pal.remove,
                        () -> false,
                        () -> Core.bundle.get("watcher.dialog.delete", "Delete"),
                        () -> Core.bundle.get("snapshots.delete.tip", "Delete snapshot"),
                        () -> ui.showConfirm("@confirm", Core.bundle.format("snapshots.delete.confirm", entry.wave), () -> {
                            if(onAfterDelete != null) onAfterDelete.run();
                            if(control != null && control.snapshots != null){
                                control.snapshots.deleteSnapshot(entry);
                            }
                        })
                    ));
                }).growX();
            }

            addChild(thumbWrap);
            addChild(headerGroup);
            addChild(btnsCol);
        }

        @Override
        public void act(float delta){
            super.act(delta);
            boolean target = entry.id.equals(expandedIdProv.get());
            float goal = target ? 1f : 0f;
            float prev = expandAnim;
            if(Math.abs(expandAnim - goal) <= 0.002f){
                expandAnim = goal;
            }else{
                expandAnim = Mathf.lerpDelta(expandAnim, goal, 0.24f);
                if(Math.abs(expandAnim - goal) <= 0.002f) expandAnim = goal;
            }
            animCache.put(entry.id, expandAnim);

            float hoverGoal = (headerHovered || thumbHovered) ? 1f : 0f;
            cardHoverAnim = Mathf.lerpDelta(cardHoverAnim, hoverGoal, 0.28f);

            if(Math.abs(expandAnim - prev) > 1e-4f){
                invalidateHierarchy();
                if(ownerScroll != null && target && parent != null){
                    ownerScroll.layout();
                    float cardBottomFromTop = parent.getHeight() - y;
                    float scrollY = ownerScroll.getScrollY();
                    float viewH = ownerScroll.getScrollHeight();
                    if(cardBottomFromTop > scrollY + viewH){
                        ownerScroll.setScrollY(Mathf.clamp(cardBottomFromTop - viewH + Scl.scl(8f), 0f, ownerScroll.getMaxY()));
                        ownerScroll.updateVisualScroll();
                    }
                }
            }
        }

        @Override
        public float getPrefHeight(){
            return Scl.scl(Mathf.lerp(collapsedH, expandedH, expandAnim));
        }

        @Override
        public float getMinHeight(){
            return Scl.scl(Mathf.lerp(collapsedH, expandedH, expandAnim));
        }

        @Override
        public void layout(){
            float s = Scl.scl(1f);
            float padPx = pad * s;
            float innerW = Math.max(0f, width - padPx * 2f);
            float headerHPx = headerH * s;
            float headerBottom = height - padPx - headerHPx;
            float t = expandAnim;
            float tClear = headerH / (expandedH - collapsedH);

            float thumbPx;
            float headerX;
            float headerW;
            float btnsAlpha;

            if(t <= tClear){
                thumbPx = thumbSmall * s;
                headerX = padPx + thumbPx + headerGap * s;
                headerW = Math.max(0f, innerW - thumbPx - headerGap * s);
                btnsAlpha = 0f;
                dividerAlpha = 0f;
            }else{
                float u = Mathf.clamp((t - tClear) / (1f - tClear));
                float headerSlide = Interp.pow2Out.apply(Mathf.clamp(u * 2.0f));
                headerX = Mathf.lerp(padPx + thumbSmall * s + headerGap * s, padPx, headerSlide);
                headerW = Math.max(0f, innerW - (headerX - padPx));
                dividerAlpha = Interp.smooth.apply(u);
                float availH = (headerBottom - padPx) - dividerGap * s * dividerAlpha;
                thumbPx = Mathf.clamp(availH, thumbSmall * s, thumbLarge * s);
                btnsAlpha = Interp.smooth.apply(Mathf.clamp((u - 0.15f) / 0.85f));
            }

            thumbWrap.setBounds(padPx, padPx, thumbPx, thumbPx);
            thumbWrap.validate();

            headerGroup.setBounds(headerX, headerBottom, headerW, headerHPx);
            headerGroup.validate();

            float btnColW = compact ? (btnSize * s) : Math.max(0f, innerW - thumbPx - btnColGap * s);
            float btnColH = btnsCol.getPrefHeight();
            float btnX = padPx + thumbPx + btnColGap * s + (1f - btnsAlpha) * Scl.scl(8f);
            float btnY = padPx + (thumbPx - btnColH) * 0.5f;
            btnsCol.setBounds(btnX, btnY, btnColW, btnColH);
            btnsCol.validate();
            btnsCol.color.a = btnsAlpha;
            btnsCol.visible = btnsAlpha > 0.01f;
            btnsCol.touchable = btnsAlpha > 0.6f ? Touchable.childrenOnly : Touchable.disabled;
        }

        @Override
        protected void drawBackground(float x, float y){
            float cut = Scl.scl(compact ? 6f : 7f);
            if(pendingReplace && control != null && control.snapshots != null){
                drawPendingReplaceCardBackground(x, y, width, height, cut, parentAlpha, control.snapshots.getAutoProgress());
            }else{
                Color borderColor = entry.pinned ? Pal.accent : Color.valueOf("b8c4d4");
                Draw.color(0.02f, 0.025f, 0.035f, 0.80f * parentAlpha);
                fillOctagonRect(x, y, width, height, cut);
                if(cardHoverAnim > 0.01f){
                    Draw.color(1f, 1f, 1f, 0.05f * cardHoverAnim * parentAlpha);
                    fillOctagonRect(x, y, width, height, cut);
                }
                Draw.color(borderColor, 0.85f * parentAlpha);
                strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.5f));
            }
            if(dividerAlpha > 0.01f){
                float padPx = pad * Scl.scl(1f);
                float headerBottom = height - padPx - headerH * Scl.scl(1f);
                float divY = y + headerBottom - dividerGap * Scl.scl(1f) * 0.5f;
                Draw.color(0.75f, 0.80f, 0.88f, 0.24f * dividerAlpha * parentAlpha);
                Fill.crect(x + padPx, divY, Math.max(0f, width - padPx * 2f), Scl.scl(1f));
            }
            Draw.reset();
        }
    }

    private static BorderImage buildSnapshotThumb(SnapshotEntry entry, TextureRegion def, float stroke){
        Texture initialTex = entry.previewTexture();
        TextureRegion initialReg = initialTex != null ? new TextureRegion(initialTex) : def;
        BorderImage img = new BorderImage(initialReg, stroke);
        img.setScaling(Scaling.fit);
        img.update(() -> {
            TextureRegionDrawable draw = (TextureRegionDrawable)img.getDrawable();
            if(draw.getRegion().texture.isDisposed()){
                draw.setRegion(def);
            }
            Texture tex = entry.previewTexture();
            if(tex != null && (draw.getRegion() == def || draw.getRegion().texture != tex)){
                draw.setRegion(new TextureRegion(tex));
            }
        });
        return img;
    }

    private Table buildDialogLiveCard(TextureRegion fallbackTex){
        Table card = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                drawLiveCardBackground(x, y, width, height, Scl.scl(7f), parentAlpha, state != null && state.gameOver);
            }
        };
        card.margin(10f);

        Texture liveTex = (!headless && renderer != null && renderer.minimap != null) ? renderer.minimap.getTexture() : null;
        TextureRegion initReg = (liveTex != null && !liveTex.isDisposed()) ? new TextureRegion(liveTex) : fallbackTex;
        BorderImage liveImg = new BorderImage(initReg, 3f);
        liveImg.setScaling(Scaling.fit);
        card.add(liveImg).update(im -> {
            TextureRegionDrawable draw = (TextureRegionDrawable)im.getDrawable();
            Texture tex = (!headless && renderer != null && renderer.minimap != null) ? renderer.minimap.getTexture() : null;
            if(tex != null && !tex.isDisposed()){
                if(draw.getRegion() == fallbackTex || draw.getRegion().texture != tex){
                    draw.setRegion(new TextureRegion(tex));
                }
            }else if(draw.getRegion().texture.isDisposed()){
                draw.setRegion(fallbackTex);
            }
        }).size(76f).padRight(12f);

        card.table(info -> {
            info.left().top();
            info.table(top -> {
                top.left();
                top.label(() -> "[accent]Wave " + (state != null ? state.wave : 1) + "[]").padRight(8f);
                top.label(() -> "[lightgray]" + Strings.formatMillis(control != null && control.snapshots != null ? control.snapshots.getCurrentPlaytimeMs() : 0L) + "[]")
                    .growX().left();
                top.label(() -> (state != null && state.gameOver) ? "[scarlet]\u25cf LIVE[]" : "[#52f2a8]\u25cf LIVE[]")
                    .right().padLeft(8f);
            }).height(26f).growX().left().row();

            info.table(bottom -> {
                bottom.left();
                bottom.label(() -> {
                    if(state != null && state.gameOver) return "[scarlet]Game Over \u2014 Paused[]";
                    SnapshotEntry anchor = control != null && control.snapshots != null ? control.snapshots.getCurrentAnchorEntry() : null;
                    String prefix = anchor != null ? ("[lightgray]Branched from W" + anchor.wave + " \u2022 ") : "[lightgray]";
                    if(state != null && state.isPaused()){
                        return prefix + "Paused[]";
                    }
                    float sec = control != null && control.snapshots != null ? control.snapshots.secondsUntilNextAuto() : 0f;
                    return prefix + "Next auto in [accent]" + formatCountdown(sec) + "[]";
                }).growX().left();

                bottom.add(createSnapshotIconButton(
                    () -> Icon.save,
                    40f, 22f,
                    () -> Color.white,
                    () -> Color.white,
                    () -> false,
                    () -> control == null || control.snapshots == null || !control.snapshots.canTakeSnapshot(),
                    () -> "Take Snapshot Now",
                    () -> {
                        if(control != null && control.snapshots != null){
                            control.snapshots.takeSnapshot(true);
                        }
                    }
                )).size(40f).padLeft(6f).right();
            }).height(42f).growX().left().padTop(8f);
        }).growX().left();

        return card;
    }

    public static void fillOctagonRect(float x, float y, float w, float h, float cut){
        if(w <= 0f || h <= 0f) return;
        float c = Math.min(Math.max(0f, cut), Math.min(w, h) * 0.45f);
        Fill.crect(x + c, y, w - c * 2f, h);
        if(c > 0f){
            Fill.crect(x, y + c, c, h - c * 2f);
            Fill.crect(x + w - c, y + c, c, h - c * 2f);
            Fill.tri(x, y + c, x + c, y, x + c, y + c);
            Fill.tri(x + w - c, y, x + w, y + c, x + w - c, y + c);
            Fill.tri(x + w - c, y + h, x + w - c, y + h - c, x + w, y + h - c);
            Fill.tri(x, y + h - c, x + c, y + h - c, x + c, y + h);
        }
    }

    public static void strokeOctagonRect(float x, float y, float w, float h, float cut, float stroke){
        if(w <= stroke || h <= stroke) return;
        float half = stroke * 0.5f;
        float x0 = x + half, y0 = y + half, x1 = x + w - half, y1 = y + h - half;
        float c = Math.min(Math.max(0f, cut), Math.min(x1 - x0, y1 - y0) * 0.45f);
        Lines.stroke(stroke);
        Lines.beginLine();
        Lines.linePoint(x0 + c, y0);
        Lines.linePoint(x1 - c, y0);
        Lines.linePoint(x1, y0 + c);
        Lines.linePoint(x1, y1 - c);
        Lines.linePoint(x1 - c, y1);
        Lines.linePoint(x0 + c, y1);
        Lines.linePoint(x0, y1 - c);
        Lines.linePoint(x0, y0 + c);
        Lines.endLine(true);
    }

    public static void strokeOctagonClockwiseSpan(float x, float y, float w, float h, float cut, float stroke, float startFrac, float spanFrac){
        if(w <= stroke || h <= stroke || spanFrac <= 0.001f) return;
        float half = stroke * 0.5f;
        float x0 = x + half, y0 = y + half, x1 = x + w - half, y1 = y + h - half;
        float c = Math.min(Math.max(0f, cut), Math.min(x1 - x0, y1 - y0) * 0.45f);
        float xm = (x0 + x1) * 0.5f;

        float[] px = {xm, x1 - c, x1, x1, x1 - c, x0 + c, x0, x0, x0 + c, xm};
        float[] py = {y1, y1, y1 - c, y0 + c, y0, y0, y0 + c, y1 - c, y1, y1};

        float totalLen = 0f;
        float[] segLen = new float[9];
        for(int i = 0; i < 9; i++){
            segLen[i] = Mathf.len(px[i + 1] - px[i], py[i + 1] - py[i]);
            totalLen += segLen[i];
        }
        if(totalLen <= 0.001f) return;

        float normStart = ((startFrac % 1f) + 1f) % 1f;
        float normSpan = Math.min(1f, spanFrac);
        if(normStart + normSpan > 1f){
            strokeOctagonSegmentRange(px, py, segLen, totalLen, normStart, 1f, stroke);
            strokeOctagonSegmentRange(px, py, segLen, totalLen, 0f, normStart + normSpan - 1f, stroke);
        }else{
            strokeOctagonSegmentRange(px, py, segLen, totalLen, normStart, normStart + normSpan, stroke);
        }
    }

    private static void strokeOctagonSegmentRange(float[] px, float[] py, float[] segLen, float totalLen, float startFrac, float endFrac, float stroke){
        float dStart = startFrac * totalLen;
        float dEnd = endFrac * totalLen;
        if(dEnd <= dStart + 0.01f) return;

        Lines.stroke(stroke);
        float capR = stroke * 0.5f;
        boolean drewAny = false;
        float lastX = 0f, lastY = 0f;
        float acc = 0f;
        for(int i = 0; i < 9; i++){
            float len = segLen[i];
            float nextAcc = acc + len;
            if(len > 0.001f && nextAcc >= dStart && acc <= dEnd){
                float t0 = Math.max(0f, (dStart - acc) / len);
                float t1 = Math.min(1f, (dEnd - acc) / len);
                if(t1 > t0 + 1e-5f){
                    float x0 = Mathf.lerp(px[i], px[i + 1], t0);
                    float y0 = Mathf.lerp(py[i], py[i + 1], t0);
                    float x1 = Mathf.lerp(px[i], px[i + 1], t1);
                    float y1 = Mathf.lerp(py[i], py[i + 1], t1);
                    Lines.line(x0, y0, x1, y1, false);
                    Fill.circle(x0, y0, capR);
                    lastX = x1;
                    lastY = y1;
                    drewAny = true;
                }
            }
            acc = nextAcc;
        }
        if(drewAny){
            Fill.circle(lastX, lastY, capR);
        }
    }

    public static void drawLiveCardBackground(float x, float y, float w, float h, float cut, float parentAlpha, boolean gameOver){
        float pulse = 0.5f + 0.5f * Mathf.sin(Time.globalTime * 0.09f);
        Color accent = gameOver ? Pal.health : Color.valueOf("52f2a8");
        Color glint = gameOver ? Color.valueOf("ffb0b0") : Color.valueOf("b8fff0");

        Draw.color(0.02f, 0.03f, 0.04f, 0.86f * parentAlpha);
        fillOctagonRect(x, y, w, h, cut);
        Draw.color(accent, (0.07f + 0.06f * pulse) * parentAlpha);
        fillOctagonRect(x, y, w, h, cut);

        Draw.color(accent, (0.72f + 0.16f * pulse) * parentAlpha);
        strokeOctagonRect(x, y, w, h, cut, Scl.scl(1.6f));

        float phase = (Time.globalTime * 0.005f) % 1f;
        Draw.color(glint, 0.92f * parentAlpha);
        strokeOctagonClockwiseSpan(x, y, w, h, cut, Scl.scl(2.4f), phase, 0.24f);
        Draw.reset();
    }

    public static void drawPendingReplaceCardBackground(float x, float y, float w, float h, float cut, float parentAlpha, float progress){
        Draw.color(0.02f, 0.025f, 0.035f, 0.68f * parentAlpha);
        fillOctagonRect(x, y, w, h, cut);

        Draw.color(Color.valueOf("ffb347"), 0.38f * parentAlpha);
        strokeOctagonRect(x, y, w, h, cut, Scl.scl(1.5f));

        if(progress > 0.005f){
            Draw.color(Color.valueOf("ff5a36"), 0.95f * parentAlpha);
            strokeOctagonClockwiseSpan(x, y, w, h, cut, Scl.scl(2.2f), 0f, Mathf.clamp(progress));
        }
        Draw.reset();
    }

    public static Drawable createChevronDrawable(Intp dirProv){
        return new BaseDrawable(){
            {
                setMinWidth(24f);
                setMinHeight(24f);
            }

            @Override
            public void draw(float x, float y, float width, float height){
                int dir = dirProv != null ? dirProv.get() : 0;
                float stroke = Math.max(1.6f, Math.min(width, height) * 0.14f);
                float capR = stroke * 0.5f;
                Lines.stroke(stroke);
                float ax, ay, bx, by, cx, cy;
                if(dir == 1){
                    // Left '<'
                    ax = x + width * 0.68f; ay = y + height * 0.80f;
                    bx = x + width * 0.32f; by = y + height * 0.50f;
                    cx = x + width * 0.68f; cy = y + height * 0.20f;
                }else if(dir == 2){
                    // Down 'v'
                    ax = x + width * 0.20f; ay = y + height * 0.66f;
                    bx = x + width * 0.50f; by = y + height * 0.34f;
                    cx = x + width * 0.80f; cy = y + height * 0.66f;
                }else{
                    // Right '>'
                    ax = x + width * 0.32f; ay = y + height * 0.80f;
                    bx = x + width * 0.68f; by = y + height * 0.50f;
                    cx = x + width * 0.32f; cy = y + height * 0.20f;
                }
                Lines.line(ax, ay, bx, by, false);
                Lines.line(bx, by, cx, cy, false);
                Fill.circle(ax, ay, capR);
                Fill.circle(bx, by, capR);
                Fill.circle(cx, cy, capR);
            }
        };
    }

    public static void confirmRewind(SnapshotEntry entry){
        if(entry == null || control == null || control.snapshots == null) return;
        StringBuilder msg = new StringBuilder();
        msg.append(Core.bundle.format("snapshots.rewind.confirm", entry.wave, Strings.formatMillis(entry.playtimeMs)));
        if(entry.isSector){
            msg.append("\n\n[lightgray]").append(Core.bundle.get("snapshots.rewind.sectornote", "Note: Global Tech Tree unlocks and other sectors are not changed.")).append("[]");
        }else if(net != null && net.server()){
            msg.append("\n\n[lightgray]").append(Core.bundle.get("snapshots.rewind.mpnote", "All connected players will be resynced to this snapshot.")).append("[]");
        }
        ui.showConfirm("@confirm", msg.toString(), () -> control.snapshots.rewind(entry));
    }

    public static void promptSaveAsSlot(SnapshotEntry entry){
        if(entry == null || control == null || control.snapshots == null) return;
        String base = (entry.mapName == null || entry.mapName.isEmpty()) ? "Snapshot" : entry.mapName;
        String defName = base + " W" + entry.wave;
        if(defName.length() > 30) defName = defName.substring(0, 30);
        ui.showTextInput("@save", "@save.newslot", 30, defName, text -> {
            try{
                control.snapshots.promoteToSaveSlot(entry, text);
                ui.showInfoFade("@snapshots.exported");
            }catch(Throwable t){
                Log.err(t);
                ui.showException("[accent]" + Core.bundle.get("savefail"), t);
            }
        });
    }

    public static String formatCountdown(float sec){
        int s = Math.max(0, Mathf.ceil(sec));
        int m = s / 60;
        int rem = s % 60;
        return m + ":" + (rem < 10 ? "0" : "") + rem;
    }
}
