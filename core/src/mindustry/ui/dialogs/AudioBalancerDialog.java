package mindustry.ui.dialogs;

import arc.*;
import arc.audio.*;
import arc.func.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.scene.*;
import arc.scene.event.*;
import arc.scene.style.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.audio.*;
import mindustry.audio.AudioBalancer.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.ui.*;

import java.util.*;

/**
 * Dedicated manual audio mixer opened from Settings -> Sound.
 * Supports Master x Category x Sound Clip x Entity (Block/Unit) x Part cascade with higher-layer indicators.
 */
public class AudioBalancerDialog extends BaseDialog{
    public enum MixerTab{
        categories("Categories"),
        blocks("Blocks"),
        units("Units"),
        clips("Sound Clips");

        public final String title;

        MixerTab(String title){
            this.title = title;
        }

        public String localizedTitle(){
            return Core.bundle != null ? Core.bundle.get("audiobalancer.tab." + name(), title) : title;
        }
    }

    private MixerTab activeTab = MixerTab.categories;
    private String searchQuery = "";
    private boolean filterModified = false;
    private boolean filterRecent = false;
    private final ObjectSet<String> expandedEntities = new ObjectSet<>();

    private Table listTable;
    private ScrollPane pane;
    private TextField searchField;

    private float searchDebounceTimer = -1f;
    private float recentRefreshTimer = 0f;
    private int lastBuiltVersion = -1;

    public AudioBalancerDialog(){
        super("@audiobalancer");
        shouldPause = true;

        addCloseButton();
        buttons.button("@audiobalancer.resetall", Icon.refresh, () -> {
            Vars.ui.showConfirm("@confirm", Core.bundle.get("audiobalancer.resetall.confirm", "Reset all Audio Balancer volume and mute overrides back to 100%?"), () -> {
                AudioBalancer.resetAll();
                rebuild(true);
            });
        }).disabled(b -> AudioBalancer.modifiedCount() == 0).size(210f, 64f);

        shown(() -> {
            AudioBalancer.install();
            setup();
        });
        hidden(AudioBalancer::stopPreview);
        onResize(this::setup);

        update(() -> {
            if(!isShown()) return;

            if(searchDebounceTimer >= 0f){
                searchDebounceTimer -= Time.delta / 60f;
                if(searchDebounceTimer <= 0f){
                    searchDebounceTimer = -1f;
                    rebuild(true);
                }
            }

            if(filterRecent && !Core.input.isTouched()){
                recentRefreshTimer += Time.delta / 60f;
                if(recentRefreshTimer >= 1.0f){
                    recentRefreshTimer = 0f;
                    rebuild(true);
                }
            }
        });
    }

    private float dialogWidth(){
        return Math.min(820f, Core.graphics.getWidth() / Scl.scl(1f) * 0.92f);
    }

    private void setup(){
        cont.clear();
        float w = dialogWidth();

        // Top tab bar
        cont.table(tabs -> {
            tabs.left();
            tabs.defaults().height(42f).padRight(6f).growX().uniformX();
            for(MixerTab tab : MixerTab.values()){
                TextButton.TextButtonStyle st = new TextButton.TextButtonStyle(Styles.togglet);
                TextButton btn = tabs.button(tab.localizedTitle(), st, () -> {
                    if(activeTab != tab){
                        activeTab = tab;
                        rebuild(true);
                    }
                }).get();
                btn.update(() -> btn.setChecked(activeTab == tab));
            }
        }).width(w).padBottom(6f).row();

        // Search + Filter pills
        cont.table(bar -> {
            bar.left();

            bar.image(Icon.zoom).size(20f).color(Color.lightGray).padRight(6f);
            searchField = bar.field(searchQuery, text -> {
                searchQuery = text == null ? "" : text;
                searchDebounceTimer = 0.08f;
            }).growX().height(36f).get();
            searchField.setMessageText(Core.bundle.get("audiobalancer.search", "Search blocks, units, or sounds..."));

            bar.button(Icon.cancelSmall, Styles.emptyi, 16f, () -> {
                searchQuery = "";
                if(searchField != null) searchField.setText("");
                searchDebounceTimer = -1f;
                rebuild(true);
            }).size(32f).padLeft(4f).visible(() -> !searchQuery.isEmpty()).tooltip("@audiobalancer.clearsearch");

            TextButton.TextButtonStyle pillStyle = new TextButton.TextButtonStyle(Styles.togglet);
            TextButton modBtn = bar.button("@audiobalancer.modified", pillStyle, () -> {
                filterModified = !filterModified;
                rebuild(true);
            }).height(36f).width(124f).padLeft(10f).get();
            modBtn.update(() -> {
                modBtn.setChecked(filterModified);
                int cnt = AudioBalancer.modifiedCount();
                String base = Core.bundle.get("audiobalancer.modified", "Modified");
                modBtn.setText(cnt > 0 ? base + " (" + cnt + ")" : base);
            });

            TextButton.TextButtonStyle recStyle = new TextButton.TextButtonStyle(Styles.togglet);
            TextButton recBtn = bar.button("@audiobalancer.recent", recStyle, () -> {
                filterRecent = !filterRecent;
                recentRefreshTimer = 0f;
                rebuild(true);
            }).height(36f).width(114f).padLeft(6f).tooltip("@audiobalancer.recent.tip").get();
            recBtn.update(() -> recBtn.setChecked(filterRecent));
        }).width(w).padBottom(6f).row();

        listTable = new Table();
        listTable.top().left().margin(6f);

        pane = new ScrollPane(listTable);
        pane.setFadeScrollBars(false);
        pane.setScrollingDisabled(true, false);

        cont.add(pane).width(w).growY().row();
        rebuild(false);
    }

    private void rebuild(boolean preserveScroll){
        if(listTable == null) return;
        float prevScrollY = (preserveScroll && pane != null) ? pane.getScrollY() : 0f;
        lastBuiltVersion = AudioBalancer.version();
        listTable.clearChildren();

        float w = dialogWidth() - 28f;
        long now = Time.millis();
        String q = searchQuery.trim().toLowerCase(Locale.ROOT);

        switch(activeTab){
            case categories -> buildCategoriesTab(w, now, q);
            case blocks -> buildEntitiesTab(AudioBalancer.blocks, w, now, q);
            case units -> buildEntitiesTab(AudioBalancer.units, w, now, q);
            case clips -> buildClipsTab(w, now, q);
        }

        if(preserveScroll && pane != null){
            Time.runTask(0f, () -> {
                if(pane != null){
                    pane.layout();
                    pane.setScrollY(Mathf.clamp(prevScrollY, 0f, pane.getMaxY()));
                    pane.updateVisualScroll();
                }
            });
        }else if(pane != null){
            Time.runTask(0f, () -> {
                if(pane != null){
                    pane.layout();
                    pane.setScrollY(0f);
                    pane.updateVisualScroll();
                }
            });
        }
    }

    private void buildCategoriesTab(float w, long now, String q){
        listTable.add("[lightgray]" + Core.bundle.get("audiobalancer.hint", "Category multipliers stack with vanilla Master volume (Settings -> Sound).") + "[]", Styles.smallLabel)
            .left().padBottom(8f).row();

        int shown = 0;
        for(AudioCategory cat : AudioCategory.all){
            if(!q.isEmpty() && !cat.displayName.toLowerCase(Locale.ROOT).contains(q) && !cat.name().toLowerCase(Locale.ROOT).contains(q)){
                continue;
            }
            if(filterModified && !AudioBalancer.isModified(cat.key)) continue;
            if(filterRecent && !(cat.lastPlayedMs > 0L && now - cat.lastPlayedMs <= AudioBalancer.RECENTLY_PLAYED_WINDOW_MS)) continue;

            shown++;
            listTable.add(buildMixerRow(
                cat.displayName,
                "Master: " + masterName(cat.master) + " " + AudioBalancer.getMasterPct(cat.master) + "%",
                cat.key,
                cat,
                null,
                null,
                null,
                null,
                () -> cat.lastPlayedMs > 0L && Time.millis() - cat.lastPlayedMs <= AudioBalancer.RECENTLY_PLAYED_WINDOW_MS,
                false
            )).width(w).padBottom(6f).row();
        }
        if(shown == 0){
            addEmptyHint(Core.bundle.get("audiobalancer.empty.categories", "No categories match the current filters."));
        }
    }

    private void buildEntitiesTab(Seq<EntityEntry> list, float w, long now, String q){
        int shown = 0;
        for(int i = 0; i < list.size; i++){
            EntityEntry entity = list.get(i);
            boolean matchesQuery = q.isEmpty()
                || entity.localizedName.toLowerCase(Locale.ROOT).contains(q)
                || entity.name.toLowerCase(Locale.ROOT).contains(q)
                || entity.subCategory.toLowerCase(Locale.ROOT).contains(q)
                || entity.parts.contains(p -> p.label.toLowerCase(Locale.ROOT).contains(q) || p.clipKey.toLowerCase(Locale.ROOT).contains(q));
            if(!matchesQuery) continue;
            if(filterModified && !AudioBalancer.isEntityModified(entity)) continue;
            if(filterRecent && !entity.isRecentlyPlayed(now)) continue;

            shown++;
            listTable.add(buildEntityCard(entity, w, now, q)).width(w).padBottom(6f).row();
        }
        if(shown == 0){
            addEmptyHint(Core.bundle.get("audiobalancer.empty.entries", "No entries match the current filters."));
        }
    }

    private Table buildEntityCard(EntityEntry entity, float w, long now, String q){
        final boolean isExpanded = expandedEntities.contains(entity.entityKey);

        Table card = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Scl.scl(6f);
                Draw.color(0.02f, 0.025f, 0.035f, 0.80f * parentAlpha);
                SnapshotsDialog.fillOctagonRect(x, y, width, height, cut);
                Color border = AudioBalancer.isEntityModified(entity) ? Pal.accent : Color.valueOf("9aa6b8");
                Draw.color(border, 0.65f * parentAlpha);
                SnapshotsDialog.strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.2f));
                Draw.reset();
            }
        };
        card.top().left().margin(6f, 8f, 6f, 8f);

        // Header row: chevron + icon + name + entity-wide controls
        Table header = new Table();
        header.left();

        Table toggleArea = new Table();
        toggleArea.touchable = Touchable.enabled;
        toggleArea.left();

        Drawable chevron = SnapshotsDialog.createChevronDrawable(() -> isExpanded ? 2 : 0);
        toggleArea.image(chevron).size(14f).color(Color.lightGray).padRight(6f);

        if(entity.icon != null && entity.icon.found()){
            toggleArea.image(entity.icon).scaling(Scaling.fit).size(30f).padRight(8f);
        }
        toggleArea.table(nameCol -> {
            nameCol.left();
            nameCol.table(titleRow -> {
                titleRow.left();
                titleRow.add(createRecentDot(() -> entity.isRecentlyPlayed(Time.millis()))).size(8f).padRight(5f);
                titleRow.add(entity.localizedName).left();
            }).left().row();
            nameCol.add("[gray]" + entity.parts.size + (entity.parts.size == 1 ? " part" : " parts") + "[]", Styles.smallLabel).left();
        }).left();

        toggleArea.clicked(() -> {
            if(expandedEntities.contains(entity.entityKey)){
                expandedEntities.remove(entity.entityKey);
            }else{
                expandedEntities.add(entity.entityKey);
            }
            rebuild(true);
        });

        header.add(toggleArea).width(230f).left().padRight(8f);
        header.add(buildControlsStrip(
            entity.entityKey,
            null,
            null,
            entity.entityKey,
            null,
            null,
            () -> AudioBalancer.resetEntity(entity),
            () -> !AudioBalancer.isEntityModified(entity)
        )).growX().right();

        card.add(header).growX().left().row();

        if(isExpanded){
            card.image().color(new Color(0.75f, 0.80f, 0.88f, 0.22f)).height(1f).growX().padTop(6f).padBottom(6f).row();
            for(int p = 0; p < entity.parts.size; p++){
                PartEntry part = entity.parts.get(p);
                if(filterModified && !AudioBalancer.isModified(part.partKey) && !AudioBalancer.isModified(entity.entityKey)) continue;
                if(filterRecent && !part.isRecentlyPlayed(now)) continue;

                card.add(buildMixerRow(
                    part.label,
                    "[gray]" + part.clipKey + "[]",
                    part.partKey,
                    part.category,
                    part.clipKey,
                    entity.entityKey,
                    part.partKey,
                    part.rawSound,
                    () -> part.isRecentlyPlayed(Time.millis()),
                    true
                )).growX().padLeft(18f).padBottom(p == entity.parts.size - 1 ? 0f : 4f).row();
            }
        }

        return card;
    }

    private void buildClipsTab(float w, long now, String q){
        int shown = 0;
        for(int i = 0; i < AudioBalancer.clips.size; i++){
            SoundClipEntry clip = AudioBalancer.clips.get(i);
            boolean matchesQuery = q.isEmpty()
                || clip.clipKey.toLowerCase(Locale.ROOT).contains(q)
                || clip.category.displayName.toLowerCase(Locale.ROOT).contains(q)
                || clip.usedByNames.contains(n -> n.toLowerCase(Locale.ROOT).contains(q));
            if(!matchesQuery) continue;
            if(filterModified && !AudioBalancer.isModified(clip.nodeKey())) continue;
            if(filterRecent && !clip.isRecentlyPlayed(now)) continue;

            shown++;
            String sub = clip.category.displayName;
            if(clip.usedByNames.size > 0){
                StringBuilder sb = new StringBuilder("[gray]").append(sub).append(" \u2022 ");
                int limit = Math.min(3, clip.usedByNames.size);
                for(int k = 0; k < limit; k++){
                    if(k > 0) sb.append(", ");
                    sb.append(clip.usedByNames.get(k));
                }
                if(clip.usedByNames.size > limit){
                    sb.append(" +").append(clip.usedByNames.size - limit);
                }
                sb.append("[]");
                sub = sb.toString();
            }else{
                sub = "[gray]" + sub + "[]";
            }

            listTable.add(buildMixerRow(
                clip.clipKey,
                sub,
                clip.nodeKey(),
                clip.category,
                clip.clipKey,
                null,
                null,
                clip.rawSound,
                () -> clip.isRecentlyPlayed(Time.millis()),
                false
            )).width(w).padBottom(5f).row();
        }
        if(shown == 0){
            addEmptyHint(Core.bundle.get("audiobalancer.empty.clips", "No sound clips match the current filters."));
        }
    }

    private Table buildMixerRow(
        String title,
        String subtitle,
        String nodeKey,
        AudioCategory category,
        @Nullable String clipKey,
        @Nullable String entityKey,
        @Nullable String partKey,
        @Nullable Sound previewSound,
        Boolp recentProv,
        boolean compactPart
    ){
        Table row = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                if(!compactPart){
                    float cut = Scl.scl(5f);
                    Draw.color(0.02f, 0.025f, 0.035f, 0.78f * parentAlpha);
                    SnapshotsDialog.fillOctagonRect(x, y, width, height, cut);
                    Color border = AudioBalancer.isModified(nodeKey) ? Pal.accent : Color.valueOf("8e99aa");
                    Draw.color(border, 0.55f * parentAlpha);
                    SnapshotsDialog.strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.1f));
                    Draw.reset();
                }else{
                    Draw.color(1f, 1f, 1f, 0.04f * parentAlpha);
                    Fill.crect(x, y, width, height);
                    Draw.reset();
                }
            }
        };
        row.left().margin(compactPart ? 4f : 6f, 8f, compactPart ? 4f : 6f, 8f);

        row.table(lblCol -> {
            lblCol.left();
            lblCol.table(tRow -> {
                tRow.left();
                tRow.add(createRecentDot(recentProv)).size(8f).padRight(5f);
                tRow.add(title, compactPart ? Styles.smallLabel : Styles.defaultLabel).left().ellipsis(true).growX();
            }).growX().left().row();
            lblCol.add(subtitle, Styles.smallLabel).color(Color.lightGray).left().ellipsis(true).growX();
        }).width(compactPart ? 210f : 250f).left().padRight(8f);

        row.add(buildControlsStrip(
            nodeKey,
            category,
            clipKey,
            entityKey,
            partKey,
            previewSound,
            () -> AudioBalancer.resetNode(nodeKey),
            () -> !AudioBalancer.isModified(nodeKey)
        )).growX().right();

        return row;
    }

    private Table buildControlsStrip(
        String nodeKey,
        @Nullable AudioCategory category,
        @Nullable String clipKey,
        @Nullable String entityKey,
        @Nullable String partKey,
        @Nullable Sound previewSound,
        Runnable onReset,
        Boolp resetDisabled
    ){
        Table strip = new Table();
        strip.right();

        // Top control line: Preview + Mute + Slider + % + Reset
        strip.table(line -> {
            line.right();

            if(previewSound != null){
                line.add(SnapshotsDialog.createSnapshotIconButton(
                    () -> Icon.play,
                    28f, 14f,
                    () -> Color.white,
                    () -> Pal.accent,
                    () -> false,
                    () -> false,
                    () -> Core.bundle.get("audiobalancer.preview", "Preview sound"),
                    () -> {
                        EffectiveInfo info = AudioBalancer.computeEffective(category, clipKey, entityKey, partKey, nodeKey);
                        AudioBalancer.previewSound(previewSound, category, info.effectiveGain);
                    }
                )).size(28f).padRight(5f);
            }

            line.add(SnapshotsDialog.createSnapshotIconButton(
                () -> {
                    GainNode n = AudioBalancer.getNode(nodeKey);
                    return (n != null && n.muted) ? Icon.volumeOff : Icon.volumeUp;
                },
                28f, 15f,
                () -> {
                    GainNode n = AudioBalancer.getNode(nodeKey);
                    return (n != null && n.muted) ? Pal.remove : Color.white;
                },
                () -> {
                    GainNode n = AudioBalancer.getNode(nodeKey);
                    return (n != null && n.muted) ? Pal.remove : Color.white;
                },
                () -> {
                    GainNode n = AudioBalancer.getNode(nodeKey);
                    return n != null && n.muted;
                },
                () -> false,
                () -> {
                    GainNode n = AudioBalancer.getNode(nodeKey);
                    return (n != null && n.muted) ? Core.bundle.get("audiobalancer.unmute", "Unmute") : Core.bundle.get("audiobalancer.mute", "Mute");
                },
                () -> {
                    GainNode n = AudioBalancer.getNode(nodeKey);
                    int pct = n != null ? n.volumePct : 100;
                    boolean muted = n != null && n.muted;
                    AudioBalancer.setNode(nodeKey, pct, !muted, true);
                }
            )).size(28f).padRight(8f);

            GainNode initial = AudioBalancer.getNode(nodeKey);
            Slider slider = new Slider(0f, 200f, 5f, false);
            slider.setValue(initial != null ? initial.volumePct : 100);
            slider.changed(() -> {
                GainNode cur = AudioBalancer.getNode(nodeKey);
                boolean muted = cur != null && cur.muted;
                AudioBalancer.setNode(nodeKey, Math.round(slider.getValue()), muted, true);
            });
            line.add(slider).width(170f).growX().padRight(8f);

            line.label(() -> {
                GainNode n = AudioBalancer.getNode(nodeKey);
                if(n != null && n.muted) return "[scarlet]" + Core.bundle.get("audiobalancer.muted", "MUTED") + "[]";
                int pct = n != null ? n.volumePct : 100;
                return (pct == 100 ? "[lightgray]" : "[accent]") + pct + "%[]";
            }).style(Styles.smallLabel).width(52f).right().padRight(6f).get().setAlignment(Align.right);

            line.add(SnapshotsDialog.createSnapshotIconButton(
                () -> Icon.refresh,
                28f, 14f,
                () -> Color.white,
                () -> Color.white,
                () -> false,
                resetDisabled,
                () -> Core.bundle.get("audiobalancer.reset100", "Reset to 100%"),
                () -> {
                    onReset.run();
                    slider.setValue(100f);
                }
            )).size(28f);
        }).growX().right().row();

        // Higher-layer cascade indicator row
        if(category != null || clipKey != null || entityKey != null){
            Label cascadeLbl = strip.label(() -> {
                EffectiveInfo info = AudioBalancer.computeEffective(category, clipKey, entityKey, partKey, nodeKey);
                if(info.higherMutedBy != null){
                    return "[scarlet]" + Core.bundle.format("audiobalancer.mutedby", info.higherMutedBy) + "[]";
                }
                if(!info.higherSummary.isEmpty()){
                    return "[accent]" + Core.bundle.format("audiobalancer.eff", info.effectivePct) + "[] [lightgray](" + info.higherSummary + ")[]";
                }
                return "";
            }).style(Styles.smallLabel).right().get();
            cascadeLbl.setAlignment(Align.right);
        }

        return strip;
    }

    private static Element createRecentDot(Boolp activeProv){
        Element el = new Element(){
            @Override
            public void draw(){
                if(!activeProv.get()) return;
                float pulse = 0.65f + 0.35f * Mathf.sin(Time.globalTime * 0.14f);
                Draw.color(0.32f, 0.95f, 0.66f, pulse * parentAlpha);
                Fill.circle(x + width * 0.5f, y + height * 0.5f, Math.min(width, height) * 0.42f);
                Draw.reset();
            }
        };
        el.touchable = Touchable.disabled;
        return el;
    }

    private void addEmptyHint(String text){
        listTable.add("[lightgray]" + text + "[]", Styles.smallLabel).pad(20f).left().row();
    }

    private static String masterName(MasterKind master){
        return switch(master){
            case sfx -> Core.bundle.get("audiobalancer.master.sfx", "SFX");
            case ambient -> Core.bundle.get("audiobalancer.master.ambient", "Ambient");
            case music -> Core.bundle.get("audiobalancer.master.music", "Music");
        };
    }
}
