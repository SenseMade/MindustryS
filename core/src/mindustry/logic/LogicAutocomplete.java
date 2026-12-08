package mindustry.logic;

import arc.*;
import arc.func.*;
import arc.graphics.*;
import arc.input.*;
import arc.math.geom.*;
import arc.scene.*;
import arc.scene.event.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.logic.LCanvas.*;
import mindustry.type.*;
import mindustry.ui.*;
import mindustry.world.*;
import mindustry.world.blocks.logic.LogicBlock.*;

import java.util.*;

import static mindustry.Vars.*;

/** Variable and built-in @constant auto-completion for logic statement text fields. */
public class LogicAutocomplete{
    public static final int defaultMaxResults = 16;

    public enum Kind{
        link("link", Pal.accent),
        variable("var", Color.sky),
        builtin("@var", Pal.logicOperations),
        sensor("sensor", Pal.logicBlocks),
        content("content", Color.lightGray),
        extra("extra", Color.gray);

        public final String defaultTag;
        public final Color color;

        Kind(String defaultTag, Color color){
            this.defaultTag = defaultTag;
            this.color = color;
        }
    }

    public static class Entry{
        public final String text, tag;
        public final Kind kind;
        public final Color color;

        public Entry(String text, Kind kind, String tag){
            this(text, kind, tag, kind.color);
        }

        public Entry(String text, Kind kind, String tag, Color color){
            this.text = text;
            this.kind = kind;
            this.tag = tag;
            this.color = color;
        }
    }

    private static class RankedEntry{
        final Entry entry;
        final int tier;
        final String lower;

        RankedEntry(Entry entry, int tier, String lower){
            this.entry = entry;
            this.tier = tier;
            this.lower = lower;
        }
    }

    private final LogicDialog dialog;
    private final LCanvas canvas;
    private final ObjectMap<TextField, Cons<String>> fieldSetters = new ObjectMap<>();

    private @Nullable Seq<Entry> cachedBuiltins;
    private boolean cachedPrivileged;
    private int cachedGlobalCount = -1;

    private final Table popup;
    private final Table listTable;
    private final ScrollPane listPane;
    private final Seq<Table> rowTables = new Seq<>();

    private @Nullable TextField activeField;
    private Seq<Entry> results = new Seq<>();
    private int selectedIndex = 0;
    private boolean open = false;
    private boolean suppressChanged = false;
    private @Nullable String dismissedText;
    private char consumedChar = 0;

    public LogicAutocomplete(LogicDialog dialog, LCanvas canvas){
        this.dialog = dialog;
        this.canvas = canvas;

        listTable = new Table();
        listTable.top().left();

        listPane = new ScrollPane(listTable, Styles.smallPane);
        listPane.setScrollingDisabled(true, false);
        listPane.setFadeScrollBars(false);

        popup = new Table(Tex.paneSolid);
        popup.margin(4f);
        popup.add(listPane).grow().maxHeight(260f).minWidth(220f);

        popup.update(() -> {
            if(!open) return;

            if(activeField == null || activeField.parent == null || Core.scene == null
                || !activeField.isDescendantOf(Core.scene.root) || !dialog.isShown()
                || Core.scene.getKeyboardFocus() != activeField){
                hide();
                return;
            }

            if(canvas.pane != null && canvas.pane.parent != null){
                Vec2 fieldPos = activeField.localToStageCoordinates(Tmp.v1.set(0f, activeField.getHeight() * 0.5f));
                Vec2 panePos = canvas.pane.localToStageCoordinates(Tmp.v2.set(0f, 0f));
                if(fieldPos.y < panePos.y || fieldPos.y > panePos.y + canvas.pane.getHeight()){
                    hide();
                    return;
                }
            }

            positionPopup();
        });
    }

    public void registerField(TextField field, Cons<String> setter){
        fieldSetters.put(field, setter);
        field.changed(() -> {
            if(!suppressChanged){
                onFieldChanged(field, false);
            }
        });
    }

    public void clearFields(){
        fieldSetters.clear();
    }

    public void hide(){
        open = false;
        activeField = null;
        results.clear();
        rowTables.clear();
        selectedIndex = 0;
        popup.visible = false;
        Core.app.post(() -> {
            if(!open) popup.remove();
        });
    }

    private void onFieldChanged(TextField field, boolean force){
        if(Core.scene == null) return;
        if(!force && Core.scene.getKeyboardFocus() != field) return;

        String text = field.getText();
        if(!force && text.equals(dismissedText)) return;
        dismissedText = null;

        Seq<Entry> filtered = filterAndRank(text, collectLiveProgramEntries(), getBuiltins(), defaultMaxResults, force);
        if(filtered.isEmpty()){
            hide();
            return;
        }

        activeField = field;
        results = filtered;
        selectedIndex = 0;
        rebuildPopupRows();

        if(popup.parent == null){
            Core.scene.add(popup);
        }
        popup.visible = true;
        popup.pack();
        positionPopup();
        open = true;
    }

    private void rebuildPopupRows(){
        listTable.clearChildren();
        rowTables.clear();

        for(int i = 0; i < results.size; i++){
            int rowIdx = i;
            Entry entry = results.get(i);

            Table row = new Table();
            row.margin(2f, 6f, 2f, 6f);
            row.touchable = Touchable.enabled;

            Label nameLabel = row.add(entry.text).left().growX().padRight(12f).get();
            nameLabel.update(() -> nameLabel.setColor(selectedIndex == rowIdx ? Pal.accent : Color.white));

            row.add(entry.tag).color(entry.color).right();

            row.update(() -> row.setBackground(selectedIndex == rowIdx ? Tex.buttonOver : null));
            row.addListener(new InputListener(){
                @Override
                public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                    if(button == KeyCode.mouseLeft){
                        accept(rowIdx);
                        event.stop();
                        event.cancel();
                        return false;
                    }
                    return false;
                }

                @Override
                public void enter(InputEvent event, float x, float y, int pointer, Element fromActor){
                    if(pointer == -1){
                        selectedIndex = rowIdx;
                    }
                }
            });

            listTable.add(row).growX().minWidth(220f).height(30f).row();
            rowTables.add(row);
        }

        listTable.pack();
        listPane.layout();
        scrollSelectedIntoView();
    }

    private void scrollSelectedIntoView(){
        if(selectedIndex < 0 || selectedIndex >= rowTables.size) return;
        Table row = rowTables.get(selectedIndex);
        listPane.scrollTo(row.x, row.y, row.getWidth(), row.getHeight());
    }

    private void positionPopup(){
        if(activeField == null || Core.scene == null) return;

        popup.pack();
        float popW = Math.max(popup.getPrefWidth(), activeField.getWidth());
        float popH = Math.min(popup.getPrefHeight(), 260f);
        popup.setSize(popW, popH);

        Vec2 bottomLeft = activeField.localToStageCoordinates(Tmp.v1.set(0f, 0f));
        float x = bottomLeft.x;
        float belowY = bottomLeft.y - 2f;

        if(belowY - popH >= 4f){
            popup.setPosition(x, belowY, Align.topLeft);
        }else{
            popup.setPosition(x, bottomLeft.y + activeField.getHeight() + 2f, Align.bottomLeft);
        }

        popup.keepInStage();
        popup.toFront();
    }

    private void accept(int index){
        if(activeField == null || index < 0 || index >= results.size) return;

        Entry entry = results.get(index);
        TextField target = activeField;

        suppressChanged = true;
        try{
            target.setText(entry.text);
            target.setCursorPosition(entry.text.length());
            Cons<String> setter = fieldSetters.get(target);
            if(setter != null){
                setter.get(LStatement.sanitize(entry.text));
            }
        }finally{
            suppressChanged = false;
        }

        dismissedText = entry.text;
        hide();

        if(Core.scene != null){
            Core.app.post(() -> {
                if(target.parent != null && target.isDescendantOf(Core.scene.root)){
                    Core.scene.setKeyboardFocus(target);
                    target.setCursorPosition(entry.text.length());
                }
            });
        }
    }

    public boolean handleKeyDown(InputEvent event, KeyCode keycode){
        Element focus = Core.scene != null ? Core.scene.getKeyboardFocus() : null;
        if(!(focus instanceof TextField tf) || !fieldSetters.containsKey(tf)){
            return false;
        }

        if(keycode == KeyCode.space && Core.input.ctrl()){
            onFieldChanged(tf, true);
            consumedChar = ' ';
            event.stop();
            event.cancel();
            return true;
        }

        if(open && activeField == tf){
            if(keycode == KeyCode.down){
                selectedIndex = (selectedIndex + 1) % results.size;
                scrollSelectedIntoView();
                event.stop();
                event.cancel();
                return true;
            }else if(keycode == KeyCode.up){
                selectedIndex = (selectedIndex - 1 + results.size) % results.size;
                scrollSelectedIntoView();
                event.stop();
                event.cancel();
                return true;
            }else if(keycode == KeyCode.tab){
                accept(selectedIndex);
                consumedChar = '\t';
                event.stop();
                event.cancel();
                return true;
            }else if(keycode == KeyCode.enter && !Core.input.shift()){
                accept(selectedIndex);
                consumedChar = '\n';
                event.stop();
                event.cancel();
                return true;
            }else if(keycode == KeyCode.escape){
                dismissedText = tf.getText();
                hide();
                event.stop();
                event.cancel();
                return true;
            }
        }

        return false;
    }

    public boolean handleKeyTyped(InputEvent event, char character){
        if(consumedChar != 0 && (character == consumedChar || (consumedChar == '\n' && character == '\r'))){
            consumedChar = 0;
            event.stop();
            event.cancel();
            return true;
        }
        consumedChar = 0;
        return false;
    }

    private Seq<Entry> getBuiltins(){
        int globalCount = Vars.logicVars != null ? Vars.logicVars.getEntries().size : 0;
        if(cachedBuiltins == null || cachedPrivileged != dialog.privileged || cachedGlobalCount != globalCount){
            cachedBuiltins = collectBuiltins(Vars.logicVars, dialog.privileged);
            cachedPrivileged = dialog.privileged;
            cachedGlobalCount = globalCount;
        }
        return cachedBuiltins;
    }

    private Seq<Entry> collectLiveProgramEntries(){
        Seq<LStatement> statements = new Seq<>();
        for(Element child : canvas.statements.getChildren()){
            if(child instanceof StatementElem se && se.st != null){
                se.st.saveUI();
                statements.add(se.st);
            }
        }
        return collectProgramEntries(statements, dialog.executor, dialog.privileged);
    }

    // ---- Pure static completion engine (headless-testable) ----

    public static boolean shouldAutoTrigger(@Nullable String query, boolean force){
        if(query == null || query.isEmpty()) return force;
        if(query.startsWith("\"")) return false;
        if(!force && isNumericOrColorLiteral(query)) return false;
        return true;
    }

    private static boolean isNumericOrColorLiteral(String s){
        char first = s.charAt(0);
        if((first >= '0' && first <= '9') || first == '.' || first == '%') return true;
        if(first == '+' || first == '-'){
            if(s.length() == 1) return true;
            char second = s.charAt(1);
            return (second >= '0' && second <= '9') || second == '.';
        }
        return false;
    }

    public static Seq<Entry> collectBuiltins(@Nullable GlobalVars globals, boolean privileged){
        Seq<Entry> out = new Seq<>();
        ObjectSet<String> seen = new ObjectSet<>();

        String[] processorLocals = {"@this", "@thisx", "@thisy", "@links", "@ipt", "@counter", "@unit"};
        for(String name : processorLocals){
            if(seen.add(name)){
                out.add(new Entry(name, Kind.builtin, "@var"));
            }
        }

        if(globals == null) return out;

        for(var e : globals.getEntries()){
            if(e.name == null || e.name.startsWith("section")) continue;
            if(e.privileged && !privileged) continue;
            if(seen.add(e.name)){
                out.add(new Entry(e.name, Kind.builtin, "@var"));
            }
        }

        globals.eachVar(privileged, (name, var) -> {
            if(name == null || name.isEmpty() || name.startsWith("___") || "the end".equals(name) || "π".equals(name)) return;
            if(!seen.add(name)) return;

            Object obj = var != null ? var.objval : null;
            if(obj instanceof LAccess){
                out.add(new Entry(name, Kind.sensor, "sensor"));
            }else if("true".equals(name) || "false".equals(name) || "null".equals(name)){
                out.add(new Entry(name, Kind.builtin, "const"));
            }else if(name.startsWith("@sfx-")){
                out.add(new Entry(name, Kind.extra, "sound"));
            }else if(name.startsWith("@color")){
                out.add(new Entry(name, Kind.extra, "color"));
            }else if(obj instanceof StatusEffect){
                out.add(new Entry(name, Kind.extra, "status"));
            }else if(obj instanceof Weather){
                out.add(new Entry(name, Kind.extra, "weather"));
            }else if(obj instanceof Item){
                out.add(new Entry(name, Kind.content, "item"));
            }else if(obj instanceof Liquid){
                out.add(new Entry(name, Kind.content, "liquid"));
            }else if(obj instanceof UnitType){
                out.add(new Entry(name, Kind.content, "unit"));
            }else if(obj instanceof Block){
                out.add(new Entry(name, Kind.content, "block"));
            }else if(obj instanceof Team){
                out.add(new Entry(name, Kind.content, "team"));
            }else{
                out.add(new Entry(name, Kind.builtin, "@var"));
            }
        });

        return out;
    }

    public static Seq<Entry> collectProgramEntries(@Nullable Seq<LStatement> statements, @Nullable LExecutor executor, boolean privileged){
        Seq<Entry> out = new Seq<>();
        ObjectSet<String> seen = new ObjectSet<>();

        if(executor != null && executor.build != null && executor.build.links != null){
            for(LogicLink link : executor.build.links){
                if(link != null && link.valid && link.name != null && !link.name.isEmpty() && seen.add(link.name)){
                    out.add(new Entry(link.name, Kind.link, "link"));
                }
            }
        }

        if(statements != null){
            LAssembler asm = new LAssembler();
            asm.privileged = privileged;
            for(LStatement st : statements){
                if(st == null) continue;
                try{
                    st.build(asm);
                }catch(Throwable ignored){
                }
            }
            for(LVar v : asm.vars.values()){
                if(v == null || v.constant || v.name == null || v.name.isEmpty()
                    || v.name.startsWith("___") || v.name.startsWith("@")
                    || "null".equals(v.name) || "invalid".equals(v.name)){
                    continue;
                }
                if(seen.add(v.name)){
                    out.add(new Entry(v.name, Kind.variable, "var"));
                }
            }
        }

        if(executor != null && executor.vars != null){
            for(LVar v : executor.vars){
                if(v == null || v.constant || v.name == null || v.name.isEmpty()
                    || v.name.startsWith("___") || v.name.startsWith("@")){
                    continue;
                }
                if(seen.add(v.name)){
                    if(v.isobj && v.objval instanceof Building){
                        out.add(new Entry(v.name, Kind.link, "link"));
                    }else{
                        out.add(new Entry(v.name, Kind.variable, "var"));
                    }
                }
            }
        }

        return out;
    }

    public static Seq<Entry> filterAndRank(@Nullable String query, @Nullable Seq<Entry> programEntries, @Nullable Seq<Entry> builtinEntries, int maxResults, boolean force){
        Seq<Entry> out = new Seq<>();
        if(!shouldAutoTrigger(query, force) || maxResults <= 0) return out;

        String q = query == null ? "" : query;
        String qLower = q.toLowerCase(Locale.ROOT);
        boolean requireAt = q.startsWith("@");

        Seq<RankedEntry> ranked = new Seq<>();
        ObjectSet<String> seen = new ObjectSet<>();

        collectRanked(q, qLower, requireAt, force, programEntries, seen, ranked);
        collectRanked(q, qLower, requireAt, force, builtinEntries, seen, ranked);

        ranked.sort((a, b) -> {
            int c = Integer.compare(a.tier, b.tier);
            if(c != 0) return c;
            c = Integer.compare(a.entry.kind.ordinal(), b.entry.kind.ordinal());
            if(c != 0) return c;
            c = Integer.compare(a.entry.text.length(), b.entry.text.length());
            if(c != 0) return c;
            return a.lower.compareTo(b.lower);
        });

        int limit = Math.min(maxResults, ranked.size);
        for(int i = 0; i < limit; i++){
            out.add(ranked.get(i).entry);
        }
        return out;
    }

    private static void collectRanked(String q, String qLower, boolean requireAt, boolean force, @Nullable Seq<Entry> source, ObjectSet<String> seen, Seq<RankedEntry> ranked){
        if(source == null) return;
        for(Entry entry : source){
            if(entry == null || entry.text == null || !seen.add(entry.text)) continue;
            if(!force && entry.text.equals(q)) continue;
            if(requireAt != entry.text.startsWith("@")) continue;

            String candLower = entry.text.toLowerCase(Locale.ROOT);
            int tier = matchTier(entry.text, candLower, qLower, requireAt);
            if(tier >= 0){
                ranked.add(new RankedEntry(entry, tier, candLower));
            }
        }
    }

    private static int matchTier(String text, String candLower, String qLower, boolean requireAt){
        if(qLower.isEmpty()) return 0;
        if(candLower.startsWith(qLower)) return 0;
        String search = requireAt ? qLower.substring(1) : qLower;
        if(search.isEmpty()) return 0;
        if(matchesWordBoundary(text, search)) return 1;
        if(candLower.indexOf(search, requireAt ? 1 : 0) >= 0) return 2;
        return -1;
    }

    private static boolean matchesWordBoundary(String text, String qLower){
        int qLen = qLower.length();
        for(int i = 1; i <= text.length() - qLen; i++){
            char prev = text.charAt(i - 1);
            char curr = text.charAt(i);
            boolean boundary = prev == '-' || prev == '_' || (Character.isUpperCase(curr) && !Character.isUpperCase(prev));
            if(boundary && text.regionMatches(true, i, qLower, 0, qLen)){
                return true;
            }
        }
        return false;
    }
}
