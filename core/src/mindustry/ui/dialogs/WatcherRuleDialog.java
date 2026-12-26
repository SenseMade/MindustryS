package mindustry.ui.dialogs;

import arc.*;
import arc.func.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.scene.*;
import arc.scene.event.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.core.*;
import mindustry.core.SidebarAlerts.*;
import mindustry.core.WatcherRules.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.type.*;
import mindustry.ui.*;
import mindustry.watcher.*;
import mindustry.world.*;
import mindustry.world.blocks.defense.turrets.*;

import static mindustry.Vars.*;

/**
 * Clean, contextual rule editor for Active Watchers (Triggers → Actions).
 * Features 1-click Quick Presets, 8 inline trigger groups with sub-modes,
 * visual Item/Unit/Turret icon grid pickers, online player picker,
 * collapsible Advanced hysteresis (Relief), chip-based Actions with smart
 * contextual hiding, and a safe Test preview button.
 */
public class WatcherRuleDialog extends BaseDialog{
    private enum TriggerGroup{
        coreItem("Core Item", TriggerType.coreItemAmount),
        power("Power Grid", TriggerType.powerBatteryPct),
        units("Units", TriggerType.unitCount),
        wave("Wave", TriggerType.waveTimer),
        danger("Danger", TriggerType.reactorDanger),
        chat("Chat", TriggerType.chatKeyword),
        mpGuard("MP Guard", TriggerType.mpMassDeconstruct);

        final String label;
        final TriggerType defaultType;

        TriggerGroup(String label, TriggerType defaultType){
            this.label = label;
            this.defaultType = defaultType;
        }

        static TriggerGroup of(TriggerType tt){
            return switch(tt){
                case coreItemAmount, coreItemRate -> coreItem;
                case powerBatteryPct, powerNetRate, powerSatisfactionPct -> power;
                case unitCount -> units;
                case waveReached, waveTimer -> wave;
                case reactorDanger, turretNoAmmo -> danger;
                case chatKeyword -> chat;
                case mpMassDeconstruct, mpDangerousReactor, mpWatchedPlayer, mpSuspiciousTamper -> mpGuard;
                default -> coreItem;
            };
        }
    }

    private final WatcherRules store;
    private final @Nullable SidebarAlerts alerts;
    private WatcherRule editing;
    private final WatcherRule initialSnapshot;
    private final boolean isNew;
    private final @Nullable Runnable onChanged;

    private boolean advancedOpen = false;
    private boolean userEditedName;
    private boolean userEditedRelief = false;
    private boolean pickerOpen = false;

    private Table actionsCardHost;
    private Table triggerParamsTable;
    private Table notifySubBox;
    private Table soundSubBox;
    private Table chatSubBox;
    private Table hostActionHost;
    private @Nullable Label testFeedbackLabel;
    private float testFeedbackTimer = 0f;

    private TextField nameField;
    private TextField triggerValField;
    private TextField reliefValField;
    private TextField secondaryValField;
    private TextField secondaryReliefField;
    private TextField targetField;
    private TextField chatMsgField;

    /** Returns true when a button created by {@link #createChamferButton} is hovered or pressed. */
    public static boolean isChamferButtonHot(@Nullable Element e){
        return e != null && e.userObject instanceof boolean[] st && (st[0] || st[1]);
    }

    /**
     * Signature MindustryS animated 45°-chamfered button (hover sheen, press flash, accent border).
     * Never wraps text and auto-sizes comfortably around its label.
     */
    public static Table createChamferButton(
        String text,
        Color accent,
        @Nullable Boolp checkedProv,
        Runnable onClick
    ){
        return createChamferButton(() -> text, accent, checkedProv, onClick);
    }

    public static Table createChamferButton(
        Prov<String> textProv,
        Color accent,
        @Nullable Boolp checkedProv,
        Runnable onClick
    ){
        final boolean[] state = {false, false}; // [hovered, pressed]
        final float[] hoverAnim = {0f};
        final float[] pressAnim = {0f};

        Table btn = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                boolean checked = checkedProv != null && checkedProv.get();
                float cut = Math.min(Scl.scl(5f), Math.min(width, height) * 0.28f);
                float h = hoverAnim[0];
                float p = pressAnim[0];

                Draw.color(0.03f, 0.035f, 0.05f, (0.80f + 0.14f * h) * parentAlpha);
                SnapshotsDialog.fillOctagonRect(x, y, width, height, cut);

                if(checked){
                    Draw.color(accent, (0.18f + 0.08f * h) * parentAlpha);
                    SnapshotsDialog.fillOctagonRect(x, y, width, height, cut);
                }else if(h > 0.01f){
                    Draw.color(1f, 1f, 1f, 0.08f * h * parentAlpha);
                    SnapshotsDialog.fillOctagonRect(x, y, width, height, cut);
                }
                if(p > 0.01f){
                    Draw.color(1f, 1f, 1f, 0.18f * p * parentAlpha);
                    SnapshotsDialog.fillOctagonRect(x, y, width, height, cut);
                }

                Color border = checked ? accent : Color.white;
                float bAlpha = checked ? Mathf.lerp(0.88f, 1.0f, h) : Mathf.lerp(0.40f, 0.95f, h);
                Draw.color(border, bAlpha * parentAlpha);
                SnapshotsDialog.strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.4f));
                Draw.reset();
            }
        };
        btn.userObject = state;
        btn.touchable = Touchable.enabled;
        btn.center().margin(4f, 11f, 4f, 11f);

        Label lbl = btn.add(textProv.get(), Styles.smallOutlineLabel).center().get();
        lbl.setWrap(false);
        lbl.setAlignment(Align.center);
        lbl.touchable = Touchable.disabled;

        btn.update(() -> {
            if(!state[0] || !Core.input.isTouched()){
                state[1] = false;
            }
            hoverAnim[0] = Mathf.lerpDelta(hoverAnim[0], state[0] ? 1f : 0f, 0.30f);
            pressAnim[0] = Mathf.lerpDelta(pressAnim[0], state[1] ? 1f : 0f, 0.45f);

            String next = textProv.get();
            if(!lbl.textEquals(next)){
                lbl.setText(next);
            }
            boolean checked = checkedProv != null && checkedProv.get();
            lbl.color.set(checked ? Color.white : Color.lightGray).lerp(Color.white, hoverAnim[0] * 0.85f);
        });

        btn.addListener(new InputListener(){
            @Override
            public void enter(InputEvent event, float x, float y, int pointer, Element fromActor){
                if(pointer == -1) state[0] = true;
            }

            @Override
            public void exit(InputEvent event, float x, float y, int pointer, Element toActor){
                if(pointer == -1){
                    state[0] = false;
                    state[1] = false;
                }
            }

            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, arc.input.KeyCode button){
                if(pointer == 0){
                    state[1] = true;
                    return true;
                }
                return false;
            }

            @Override
            public void touchUp(InputEvent event, float x, float y, int pointer, arc.input.KeyCode button){
                if(pointer == 0){
                    boolean wasPressed = state[1];
                    state[1] = false;
                    if(wasPressed && x >= 0f && y >= 0f && x <= btn.getWidth() && y <= btn.getHeight()){
                        if(Sounds.uiButton != null) Sounds.uiButton.play();
                        if(onClick != null) onClick.run();
                    }
                }
            }
        });

        return btn;
    }

    private static Table createSectionCard(String heading, float width){
        Table card = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Scl.scl(7f);
                Draw.color(0.025f, 0.03f, 0.045f, 0.86f * parentAlpha);
                SnapshotsDialog.fillOctagonRect(x, y, this.width, height, cut);
                Draw.color(0.45f, 0.50f, 0.60f, 0.42f * parentAlpha);
                SnapshotsDialog.strokeOctagonRect(x, y, this.width, height, cut, Scl.scl(1.3f));
                Draw.reset();
            }
        };
        card.top().left().margin(12f, 16f, 12f, 16f);
        card.add(heading, Styles.outlineLabel).color(Pal.accent).left().padBottom(4f).row();
        card.image().color(Pal.accent).height(1.5f).width(width - 32f).padBottom(9f).row();
        return card;
    }

    private static final Color HAIRLINE_COLOR = new Color(1f, 1f, 1f, 0.09f);

    private static void addHairline(Table parent, float width){
        parent.image().color(HAIRLINE_COLOR).height(1f).width(width).padTop(4f).padBottom(8f).row();
    }

    public WatcherRuleDialog(WatcherRules store, @Nullable WatcherRule existing, @Nullable Runnable onChanged){
        this(store, null, existing, onChanged);
    }

    public WatcherRuleDialog(WatcherRules store, @Nullable SidebarAlerts alerts, @Nullable WatcherRule existing, @Nullable Runnable onChanged){
        super(existing == null ? "New Watcher" : (existing.builtIn ? "Edit Built-in Watcher" : "Edit Watcher"));
        this.store = store;
        this.alerts = alerts;
        this.isNew = existing == null;
        this.onChanged = onChanged;
        if(existing != null){
            this.editing = existing.copy();
            this.userEditedName = existing.customName;
        }else{
            this.editing = WatcherRules.createPreset("silicon");
            this.userEditedName = false;
        }
        this.initialSnapshot = this.editing.copy();
        keyDown(key -> {
            if(key == arc.input.KeyCode.escape || key == arc.input.KeyCode.back){
                attemptClose();
            }
        });
        onResize(this::rebuildDialog);
        rebuildDialog();
    }

    private void attemptClose(){
        syncFieldsToRule();
        if(editing.contentEquals(initialSnapshot)){
            hide();
            return;
        }
        if(ui != null){
            ui.showConfirm("Unsaved Changes", "Discard unsaved changes to this watcher?", this::hide);
        }else{
            hide();
        }
    }

    private float dialogWidth(){
        return Math.min(860f, Core.graphics != null ? Core.graphics.getWidth() / Scl.scl(1f) * 0.92f : 860f);
    }

    private void rebuildDialog(){
        syncFieldsToRule();
        cont.clear();
        buttons.clear();

        float w = dialogWidth();
        float innerW = w - 32f;

        Table body = new Table();
        body.top().left().margin(6f);

        // Card 0: Quick Presets (new custom watchers only)
        if(isNew){
            Table presetCard = createSectionCard("Quick Presets", w);
            if(w < 740f){
                Table pRow1 = new Table();
                pRow1.left();
                addPresetBtn(pRow1, "Thorium Meltdown", "reactor", Pal.remove);
                addPresetBtn(pRow1, "Low Silicon", "silicon", Pal.accent);
                addPresetBtn(pRow1, "Pre-Wave Snapshot", "wave", Color.sky);
                Table pRow2 = new Table();
                pRow2.left();
                addPresetBtn(pRow2, "Chat Mention", "mention", new Color(0.65f, 0.85f, 1f, 1f));
                addPresetBtn(pRow2, "Griefer Watch", "griefer", Pal.remove);
                presetCard.add(pRow1).left().padBottom(5f).row();
                presetCard.add(pRow2).left();
            }else{
                Table pRow = new Table();
                pRow.left();
                addPresetBtn(pRow, "Thorium Meltdown", "reactor", Pal.remove);
                addPresetBtn(pRow, "Low Silicon", "silicon", Pal.accent);
                addPresetBtn(pRow, "Pre-Wave Snapshot", "wave", Color.sky);
                addPresetBtn(pRow, "Chat Mention", "mention", new Color(0.65f, 0.85f, 1f, 1f));
                addPresetBtn(pRow, "Griefer Watch", "griefer", Pal.remove);
                presetCard.add(pRow).left();
            }
            body.add(presetCard).width(w).left().padBottom(10f).row();
        }

        // Card 1: General (no duplicate Enabled checkbox — controlled via ON/OFF in sidebar)
        Table generalCard = createSectionCard("General", w);
        Table nameRow = new Table();
        nameRow.left();
        nameRow.add("Name", Styles.smallLabel).color(Color.lightGray).width(62f).left();
        nameField = new TextField(editing.name);
        nameField.setMessageText("Watcher name...");
        nameField.changed(() -> {
            editing.name = nameField.getText();
            userEditedName = true;
            editing.customName = !editing.name.trim().isEmpty();
        });
        nameRow.add(nameField).growX().left();
        generalCard.add(nameRow).width(innerW).left().padBottom(8f).row();

        Table scaleRow = new Table();
        scaleRow.left();
        scaleRow.add("Scale", Styles.smallLabel).color(Color.lightGray).width(62f).left();
        int[] scaleChoices = {80, 90, 100, 115, 130, 140};
        for(int pct : scaleChoices){
            final int v = pct;
            scaleRow.add(createChamferButton(v + "%", Pal.accent, () -> editing.scalePct == v, () -> editing.scalePct = v))
                .height(25f).padRight(5f);
        }
        generalCard.add(scaleRow).left().padBottom(8f).row();

        Table defRow = new Table();
        defRow.left();
        defRow.add("Default", Styles.smallLabel).color(Color.lightGray).width(62f).left();
        Color onGreen = new Color(0.42f, 0.84f, 0.56f, 1f);
        Table defOnBtn = createChamferButton("ON", onGreen, () -> editing.defaultEnabled, () -> editing.defaultEnabled = true);
        Table defOffBtn = createChamferButton("OFF", Color.lightGray, () -> !editing.defaultEnabled, () -> editing.defaultEnabled = false);
        defOnBtn.addListener(new Tooltip(t -> t.label(() -> "Start every match ON (card ON/OFF only overrides current match)").style(Styles.outlineLabel)));
        defOffBtn.addListener(new Tooltip(t -> t.label(() -> "Start every match OFF (card ON/OFF only overrides current match)").style(Styles.outlineLabel)));
        defRow.add(defOnBtn).height(25f).minWidth(52f).padRight(5f);
        defRow.add(defOffBtn).height(25f).minWidth(52f).padRight(10f);
        defRow.add("[lightgray](applies to new matches)[]", Styles.smallLabel).left();
        generalCard.add(defRow).left().padBottom(editing.builtIn ? 2f : 8f).row();

        if(!editing.builtIn){
            store.ensureLoaded();
            Table groupRow = new Table();
            groupRow.left();
            groupRow.add("Group", Styles.smallLabel).color(Color.lightGray).width(62f).left();
            Table groupChips = new Table();
            groupChips.left();
            int chipCol = 0;
            for(int i = 0; i < store.groups.size; i++){
                WatcherGroup g = store.groups.get(i);
                if(g == null) continue;
                if(WatcherGroup.ID_BUILTIN.equals(g.id) || WatcherGroup.ID_SYSTEM.equals(g.id)) continue;
                final String gid = g.id;
                groupChips.add(createChamferButton(g.name, Pal.accent, () -> gid.equals(editing.resolveGroupId()), () -> {
                    editing.groupId = gid;
                })).height(25f).padRight(5f).padBottom(3f);
                if(++chipCol >= 5){
                    groupChips.row();
                    chipCol = 0;
                }
            }
            groupChips.add(createChamferButton("+ New", Color.lightGray, null, () -> {
                if(ui == null) return;
                ui.showTextInput("New Watcher Group", "Group name:", 24, "", false, text -> {
                    String trimmed = text != null ? text.trim() : "";
                    if(trimmed.isEmpty()) return;
                    WatcherGroup created = store.createCustomGroup(trimmed);
                    editing.groupId = created.id;
                    rebuildDialog();
                });
            })).height(25f).padBottom(3f);
            groupRow.add(groupChips).left();
            generalCard.add(groupRow).left().padBottom(8f).row();

            Table flagsRow = new Table();
            flagsRow.left();
            CheckBox sessCb = flagsRow.check("Session Only", editing.sessionOnly, b -> editing.sessionOnly = b).left().padRight(24f).get();
            sessCb.addListener(new Tooltip(t -> t.label(() -> "Removed automatically on world exit").style(Styles.outlineLabel)));
            CheckBox oneCb = flagsRow.check("One-Shot", editing.oneShot, b -> editing.oneShot = b).left().get();
            oneCb.addListener(new Tooltip(t -> t.label(() -> "Disables itself after firing once").style(Styles.outlineLabel)));
            generalCard.add(flagsRow).left();
        }
        body.add(generalCard).width(w).left().padBottom(10f).row();

        // Card 2: Trigger (IF) — omitted for built-ins without configurable threshold
        if(!editing.builtIn || editing.triggerType == TriggerType.builtinPowerDeficit){
            Table triggerCard = createSectionCard("Trigger  [lightgray](IF)[]", w);

            if(!editing.builtIn){
                Table groupRow1 = new Table();
                groupRow1.left();
                Table groupRow2 = new Table();
                groupRow2.left();
                TriggerGroup[] groups = TriggerGroup.values();
                for(int i = 0; i < groups.length; i++){
                    TriggerGroup g = groups[i];
                    Table targetRow = i < 4 ? groupRow1 : groupRow2;
                    Color acc = g == TriggerGroup.mpGuard || g == TriggerGroup.danger ? Pal.remove : Pal.accent;
                    targetRow.add(createChamferButton(g.label, acc, () -> TriggerGroup.of(editing.triggerType) == g, () -> {
                        if(TriggerGroup.of(editing.triggerType) == g) return;
                        editing.triggerType = g.defaultType;
                        userEditedRelief = false;
                        pickerOpen = false;
                        applyDefaultParamsForType(g.defaultType);
                        maybeUpdateAutoName();
                        rebuildDialog();
                    })).height(28f).padRight(6f);
                }
                triggerCard.add(groupRow1).left().padBottom(5f).row();
                triggerCard.add(groupRow2).left().padBottom(8f).row();
                addHairline(triggerCard, innerW);
            }

            triggerParamsTable = new Table();
            triggerParamsTable.top().left();
            rebuildTriggerParams(innerW);
            triggerCard.add(triggerParamsTable).width(innerW).left();
            body.add(triggerCard).width(w).left().padBottom(10f).row();
        }

        // Card 3: Actions (THEN) — chip bar + progressive sub-panels
        actionsCardHost = createSectionCard("Actions  [lightgray](THEN)[]", w);
        rebuildActionsCard(innerW);
        body.add(actionsCardHost).width(w).left().row();

        // Test feedback banner
        testFeedbackLabel = new Label("", Styles.smallOutlineLabel);
        testFeedbackLabel.setColor(new Color(0.42f, 0.84f, 0.56f, 1f));
        testFeedbackLabel.update(() -> {
            if(testFeedbackTimer > 0f){
                testFeedbackTimer -= Time.delta / 60f;
                if(testFeedbackTimer <= 0f){
                    testFeedbackTimer = 0f;
                    testFeedbackLabel.setText("");
                }
            }
        });
        body.add(testFeedbackLabel).left().padTop(6f).row();

        ScrollPane pane = new ScrollPane(body, Styles.noBarPane);
        pane.setScrollingDisabled(true, false);
        pane.setFadeScrollBars(true);
        cont.add(pane).width(w + 20f).growY().top();

        buttons.button("@cancel", Icon.cancel, this::attemptClose).size(160f, 52f);
        if(editing.builtIn){
            buttons.button("Reset", Icon.refresh, () -> {
                WatcherRule def = WatcherRules.createBuiltInDefault(editing.triggerType);
                if(def != null){
                    editing = def;
                    userEditedName = false;
                    userEditedRelief = false;
                    pickerOpen = false;
                    rebuildDialog();
                }
            }).size(150f, 52f);
        }else if(!isNew){
            buttons.button("Delete", Icon.trash, () -> {
                store.removeRule(editing.id, alerts);
                if(onChanged != null) onChanged.run();
                hide();
            }).size(150f, 52f);
        }
        buttons.button("Test", Icon.play, () -> {
            syncFieldsToRule();
            store.testFireRule(editing, alerts);
            if(testFeedbackLabel != null){
                testFeedbackLabel.setText("\u2713 Test notification fired");
                testFeedbackTimer = 2.0f;
            }
        }).size(140f, 52f);
        buttons.button("Save", Icon.ok, () -> {
            syncFieldsToRule();
            store.upsertRule(editing, alerts);
            if(onChanged != null) onChanged.run();
            hide();
        }).size(160f, 52f);
    }

    private void addPresetBtn(Table row, String label, String key, Color accent){
        row.add(createChamferButton(label, accent, null, () -> {
            editing = WatcherRules.createPreset(key);
            userEditedName = false;
            userEditedRelief = false;
            pickerOpen = false;
            rebuildDialog();
        })).height(28f).padRight(6f);
    }

    private void rebuildActionsCard(float innerW){
        if(actionsCardHost == null) return;
        // Preserve heading & accent underline (first 2 children), rebuild the rest
        while(actionsCardHost.getChildren().size > 2){
            actionsCardHost.getChildren().peek().remove();
        }
        actionsCardHost.getCells().truncate(2);

        boolean isTracker = editing.isAlwaysTracker();
        if(isTracker){
            Table trackInfo = new Table();
            trackInfo.left();
            trackInfo.add("[#6ee7b7]Live Tracker[]  [lightgray](always shown in live strip, no alarm actions)[]", Styles.smallLabel).left().padBottom(8f).row();
            addNotifColorRow(trackInfo, 68f);
            actionsCardHost.add(trackInfo).left().padBottom(4f).row();
            return;
        }

        boolean canLoc = editing.triggerType.supportsLocation();

        Table chipRow = new Table();
        chipRow.left();
        chipRow.add(createChamferButton("Notify", Pal.accent, () -> editing.actionNotify, () -> {
            editing.actionNotify = !editing.actionNotify;
            rebuildNotifySub(innerW);
        })).height(28f).padRight(6f);
        chipRow.add(createChamferButton("Sound", Color.sky, () -> editing.actionSound, () -> {
            editing.actionSound = !editing.actionSound;
            rebuildSoundSub();
        })).height(28f).padRight(6f);
        chipRow.add(createChamferButton("Flash", Color.lightGray, () -> editing.actionFlashTaskbar, () -> {
            editing.actionFlashTaskbar = !editing.actionFlashTaskbar;
        })).height(28f).padRight(6f);
        if(canLoc){
            chipRow.add(createChamferButton("Auto-Pan", new Color(0.42f, 0.84f, 0.56f, 1f), () -> editing.actionAutoPan, () -> {
                editing.actionAutoPan = !editing.actionAutoPan;
            })).height(28f).padRight(6f);
        }
        Table pauseBtn = createChamferButton("Pause", Pal.accent, () -> editing.actionAutoPause, () -> {
            editing.actionAutoPause = !editing.actionAutoPause;
        });
        pauseBtn.addListener(new Tooltip(t -> t.label(() -> "Singleplayer / Host only (inactive as multiplayer guest)").style(Styles.outlineLabel)));
        chipRow.add(pauseBtn).height(28f).padRight(6f);
        Table snapBtn = createChamferButton("Snapshot", new Color(0.78f, 0.71f, 1f, 1f), () -> editing.actionSnapshot, () -> {
            editing.actionSnapshot = !editing.actionSnapshot;
        });
        snapBtn.addListener(new Tooltip(t -> t.label(() -> "Singleplayer / Host only (inactive as multiplayer guest)").style(Styles.outlineLabel)));
        chipRow.add(snapBtn).height(28f).padRight(6f);
        chipRow.add(createChamferButton("Send Chat", Color.white, () -> editing.actionSendChat, () -> {
            editing.actionSendChat = !editing.actionSendChat;
            if(editing.actionSendChat && (editing.chatMessage == null || editing.chatMessage.trim().isEmpty())){
                editing.chatMessage = WatcherRule.DEFAULT_CHAT_TEMPLATE;
            }
            rebuildChatSub(innerW);
        })).height(28f);

        actionsCardHost.add(chipRow).left().padBottom(8f).row();

        notifySubBox = new Table();
        notifySubBox.top().left();
        rebuildNotifySub(innerW);
        actionsCardHost.add(notifySubBox).width(innerW).left().row();

        soundSubBox = new Table();
        soundSubBox.top().left();
        rebuildSoundSub();
        actionsCardHost.add(soundSubBox).width(innerW).left().row();

        chatSubBox = new Table();
        chatSubBox.top().left();
        rebuildChatSub(innerW);
        actionsCardHost.add(chatSubBox).width(innerW).left().row();

        hostActionHost = new Table();
        hostActionHost.top().left();
        rebuildHostActions(innerW);
        actionsCardHost.add(hostActionHost).width(innerW).left().row();
    }

    private void addNotifColorRow(Table parent, float labelW){
        Table row = new Table();
        row.left();
        row.add("Color", Styles.smallLabel).color(Color.lightGray).width(labelW).left();

        for(int i = 0; i < mindustry.ui.sidebar.SidebarTheme.NOTIF_PRESET_HEXES.length; i++){
            final String hex = mindustry.ui.sidebar.SidebarTheme.NOTIF_PRESET_HEXES[i];
            final String name = mindustry.ui.sidebar.SidebarTheme.NOTIF_PRESET_NAMES[i];
            final Color swatch = Color.valueOf(hex);
            final boolean[] hov = {false};
            Table tile = new Table(){
                @Override
                protected void drawBackground(float x, float y){
                    boolean sel = hex.equals(editing.resolvedNotifColorHex());
                    float cut = Scl.scl(4f);
                    Draw.color(swatch, (sel ? 0.96f : (hov[0] ? 0.86f : 0.68f)) * parentAlpha);
                    SnapshotsDialog.fillOctagonRect(x + Scl.scl(2f), y + Scl.scl(2f), width - Scl.scl(4f), height - Scl.scl(4f), cut);
                    if(sel){
                        Draw.color(Color.white, 0.98f * parentAlpha);
                        SnapshotsDialog.strokeOctagonRect(x, y, width, height, Scl.scl(5f), Scl.scl(2.0f));
                    }else if(hov[0]){
                        Draw.color(Color.white, 0.65f * parentAlpha);
                        SnapshotsDialog.strokeOctagonRect(x, y, width, height, Scl.scl(5f), Scl.scl(1.3f));
                    }else{
                        Draw.color(0.75f, 0.80f, 0.88f, 0.25f * parentAlpha);
                        SnapshotsDialog.strokeOctagonRect(x, y, width, height, Scl.scl(5f), Scl.scl(1.0f));
                    }
                    Draw.reset();
                }
            };
            tile.touchable = Touchable.enabled;
            tile.addListener(new InputListener(){
                @Override
                public void enter(InputEvent event, float x, float y, int pointer, Element fromActor){
                    if(pointer == -1) hov[0] = true;
                }
                @Override
                public void exit(InputEvent event, float x, float y, int pointer, Element toActor){
                    if(pointer == -1) hov[0] = false;
                }
            });
            tile.clicked(() -> {
                editing.notifyColor = hex;
                if(Sounds.uiButton != null) Sounds.uiButton.play();
            });
            tile.addListener(new Tooltip(t -> t.label(() -> name).style(Styles.outlineLabel)));
            row.add(tile).size(26f).padRight(5f);
        }

        // Free color picker button showing live custom swatch + "Custom" label
        final boolean[] customHov = {false};
        Table customBtn = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                boolean isCustom = !mindustry.ui.sidebar.SidebarTheme.isPresetNotifHex(editing.resolvedNotifColorHex());
                Color cur = editing.resolveNotifColor();
                float cut = Scl.scl(5f);
                Draw.color(isCustom ? cur : Color.valueOf("1b2230"), (isCustom ? (customHov[0] ? 0.34f : 0.24f) : (customHov[0] ? 0.92f : 0.72f)) * parentAlpha);
                SnapshotsDialog.fillOctagonRect(x, y, width, height, cut);
                Draw.color(isCustom ? Color.white : (customHov[0] ? Pal.accent : Color.lightGray), (isCustom ? 0.95f : (customHov[0] ? 0.85f : 0.40f)) * parentAlpha);
                SnapshotsDialog.strokeOctagonRect(x, y, width, height, cut, Scl.scl(isCustom ? 1.8f : 1.2f));
                Draw.reset();
            }
        };
        customBtn.touchable = Touchable.enabled;
        customBtn.left().margin(0f, 7f, 0f, 8f);
        Element swatchDot = new Element(){
            @Override
            public void draw(){
                Draw.color(editing.resolveNotifColor(), parentAlpha);
                SnapshotsDialog.fillOctagonRect(x, y, width, height, Scl.scl(2.5f));
                Draw.color(Color.white, 0.7f * parentAlpha);
                SnapshotsDialog.strokeOctagonRect(x, y, width, height, Scl.scl(2.5f), Scl.scl(1f));
                Draw.reset();
            }
        };
        swatchDot.touchable = Touchable.disabled;
        customBtn.add(swatchDot).size(12f).padRight(5f);
        Label customLbl = customBtn.add("Custom", Styles.smallLabel).color(Color.white).get();
        customLbl.touchable = Touchable.disabled;
        customBtn.addListener(new InputListener(){
            @Override
            public void enter(InputEvent event, float x, float y, int pointer, Element fromActor){
                if(pointer == -1) customHov[0] = true;
            }
            @Override
            public void exit(InputEvent event, float x, float y, int pointer, Element toActor){
                if(pointer == -1) customHov[0] = false;
            }
        });
        customBtn.clicked(() -> {
            if(Sounds.uiButton != null) Sounds.uiButton.play();
            if(ui != null && ui.picker != null){
                ui.picker.show(editing.resolveNotifColor(), false, chosen -> {
                    String hex = mindustry.ui.sidebar.SidebarTheme.normalizeHex6(chosen.toString());
                    if(hex != null){
                        editing.notifyColor = hex;
                    }
                });
            }
        });
        customBtn.addListener(new Tooltip(t -> t.label(() -> "Pick any custom notification color").style(Styles.outlineLabel)));
        row.add(customBtn).height(26f).padLeft(3f);

        parent.add(row).left().padBottom(6f).row();
    }

    private void rebuildNotifySub(float innerW){
        if(notifySubBox == null) return;
        notifySubBox.clearChildren();
        if(!editing.actionNotify) return;

        addHairline(notifySubBox, innerW);
        Table inner = new Table();
        inner.left();

        addNotifColorRow(inner, 80f);

        if(editing.triggerType.supportsCombine()){
            Table combRow = new Table();
            combRow.left();
            combRow.add("Combine", Styles.smallLabel).color(Color.lightGray).width(80f).left();
            for(CombineMode cm : CombineMode.values()){
                combRow.add(createChamferButton(cm.label, Pal.accent, () -> editing.combineMode == cm, () -> {
                    editing.combineMode = cm;
                    if(cm == CombineMode.nearby && editing.combineParam <= 0f) editing.combineParam = 14f;
                    if(cm == CombineMode.withinTime && editing.combineParam <= 0f) editing.combineParam = 60f;
                    rebuildNotifySub(innerW);
                })).height(27f).padRight(6f);
            }
            inner.add(combRow).left().padBottom(6f).row();

            if(editing.combineMode == CombineMode.nearby || editing.combineMode == CombineMode.withinTime){
                Table paramRow = new Table();
                paramRow.left().marginLeft(80f);
                String label = editing.combineMode == CombineMode.nearby ? "Cluster radius (tiles):" : "Combine window (s):";
                paramRow.add(label, Styles.smallLabel).color(Color.lightGray).padRight(8f);
                addNumField(paramRow, editing.combineParam, v -> editing.combineParam = Math.max(1f, v));
                inner.add(paramRow).left().padBottom(4f).row();
            }
        }else{
            inner.add("[lightgray]Updates one live alert row while active.[]", Styles.smallLabel).left().padBottom(2f).row();
        }

        notifySubBox.add(inner).left().padBottom(4f);
        cont.invalidateHierarchy();
    }

    private void rebuildSoundSub(){
        if(soundSubBox == null) return;
        soundSubBox.clearChildren();
        if(!editing.actionSound) return;

        Table sndRow = new Table();
        sndRow.left().marginTop(4f);
        sndRow.add("Sound", Styles.smallLabel).color(Color.lightGray).width(80f).left();
        for(SoundCue sc : SoundCue.values()){
            sndRow.add(createChamferButton(sc.label, Color.sky, () -> editing.soundCue == sc, () -> {
                editing.soundCue = sc;
                var snd = sc.resolve();
                if(snd != null) snd.play();
            })).height(27f).padRight(6f);
        }
        soundSubBox.add(sndRow).left().padBottom(6f);
        cont.invalidateHierarchy();
    }

    private void rebuildChatSub(float innerW){
        if(chatSubBox == null) return;
        chatSubBox.clearChildren();
        if(!editing.actionSendChat) return;

        addHairline(chatSubBox, innerW);
        Table inner = new Table();
        inner.left();

        Table head = new Table();
        head.left();
        head.check("Team Chat Only (/t)", editing.chatTeamOnly, b -> editing.chatTeamOnly = b).left().padRight(18f);
        String[] tokens = {"{name}", "{detail}", "{player}", "{x},{y}"};
        for(String tok : tokens){
            head.add(createChamferButton(tok, Color.lightGray, null, () -> {
                String cur = editing.chatMessage == null ? "" : editing.chatMessage;
                String next = cur.isEmpty() || cur.endsWith(" ") ? cur + tok : cur + " " + tok;
                editing.chatMessage = next;
                if(chatMsgField != null){
                    chatMsgField.setText(next);
                    chatMsgField.setCursorPosition(next.length());
                }
            })).height(23f).padRight(4f);
        }
        inner.add(head).left().padBottom(6f).row();

        chatMsgField = new TextField(editing.chatMessage);
        chatMsgField.setMessageText(WatcherRule.DEFAULT_CHAT_TEMPLATE);
        chatMsgField.changed(() -> editing.chatMessage = chatMsgField.getText());
        inner.add(chatMsgField).width(innerW - 8f).left();

        chatSubBox.add(inner).left().padBottom(6f);
        cont.invalidateHierarchy();
    }

    private void rebuildHostActions(float innerW){
        if(hostActionHost == null) return;
        hostActionHost.clearChildren();
        if(!editing.triggerType.isMultiplayerBehavior()) return;

        addHairline(hostActionHost, innerW);
        Table hostRow = new Table();
        hostRow.left();
        hostRow.add("[scarlet]Host Action[]", Styles.smallLabel).width(92f).left();
        for(HostPlayerAction ha : HostPlayerAction.values()){
            String shortLbl = switch(ha){
                case none -> "None";
                case kick -> "Kick";
                case ban -> "Ban";
                case team0 -> "Team 0";
            };
            Color c = ha == HostPlayerAction.none ? Color.lightGray : Pal.remove;
            hostRow.add(createChamferButton(shortLbl, c, () -> editing.hostPlayerAction == ha, () -> editing.hostPlayerAction = ha))
                .height(27f).padRight(6f);
        }
        hostActionHost.add(hostRow).left().padBottom(4f);
        cont.invalidateHierarchy();
    }

    private void maybeUpdateAutoName(){
        if(userEditedName) return;
        editing.customName = false;
        editing.name = switch(editing.triggerType){
            case coreItemAmount -> "Low " + WatcherRule.displayItemNames(editing.targetName);
            case coreItemRate -> WatcherRule.displayItemNames(editing.targetName) + " Rate";
            case powerBatteryPct -> "Battery Level";
            case powerNetRate -> "Power Net";
            case powerSatisfactionPct -> "Power Satisfaction";
            case unitCount -> (editing.flagA ? "Enemy " : "Ally ") + (editing.targetName.isEmpty() ? "Units" : WatcherRule.displayUnitNames(editing.targetName));
            case waveReached -> editing.flagA ? "Every N Waves" : "Wave Reached";
            case waveTimer -> editing.isAlwaysTracker() ? "Wave Timer" : "Pre-Wave Warning";
            case reactorDanger -> "Reactor Danger";
            case turretNoAmmo -> "Turret Out of Ammo";
            case chatKeyword -> "Chat Mention";
            case mpMassDeconstruct -> "Mass Deconstruct";
            case mpDangerousReactor -> "Dangerous Reactor";
            case mpWatchedPlayer -> editing.targetName.isEmpty() ? "Watched Player" : ("Watch " + editing.targetName);
            case mpSuspiciousTamper -> "Tamper / Overwrite";
            default -> editing.triggerType.label;
        };
        if(nameField != null) nameField.setText(editing.name);
    }

    private void applyDefaultParamsForType(TriggerType tt){
        switch(tt){
            case coreItemAmount -> { editing.compareOp = CompareOp.lt; editing.triggerValue = 500f; editing.reliefValue = 575f; if(editing.targetName.isEmpty()) editing.targetName = "silicon"; }
            case coreItemRate -> { editing.compareOp = CompareOp.lt; editing.triggerValue = 0f; editing.reliefValue = 5f; if(editing.targetName.isEmpty()) editing.targetName = "silicon"; }
            case powerBatteryPct -> { editing.compareOp = CompareOp.lt; editing.triggerValue = 25f; editing.reliefValue = 35f; }
            case powerNetRate -> { editing.compareOp = CompareOp.lt; editing.triggerValue = -100f; editing.reliefValue = 0f; }
            case powerSatisfactionPct -> { editing.compareOp = CompareOp.lt; editing.triggerValue = 80f; editing.reliefValue = 90f; }
            case unitCount -> { editing.compareOp = CompareOp.gt; editing.triggerValue = 5f; editing.reliefValue = 3f; editing.flagA = true; editing.targetName = ""; }
            case waveReached -> { editing.triggerValue = 10f; editing.flagA = false; }
            case waveTimer -> { editing.compareOp = CompareOp.lte; editing.triggerValue = 15f; editing.reliefValue = 25f; }
            case reactorDanger -> { editing.triggerValue = 20f; editing.reliefValue = 30f; editing.secondaryValue = 40f; editing.secondaryRelief = 30f; }
            case turretNoAmmo -> { editing.triggerValue = 1f; editing.reliefValue = 0f; editing.targetName = ""; }
            case chatKeyword -> { editing.targetName = ""; editing.flagA = true; }
            case mpMassDeconstruct -> { editing.triggerValue = 6f; editing.secondaryValue = 10f; editing.combineMode = CombineMode.sameSource; }
            case mpDangerousReactor -> { editing.triggerValue = 16f; editing.flagA = true; editing.combineMode = CombineMode.nearby; editing.combineParam = 14f; }
            case mpWatchedPlayer -> { editing.targetName = ""; editing.combineMode = CombineMode.sameSource; }
            case mpSuspiciousTamper -> { editing.triggerValue = 5f; editing.secondaryValue = 10f; editing.flagA = true; editing.flagB = true; editing.combineMode = CombineMode.sameSource; }
            default -> {}
        }
    }

    private void rebuildTriggerParams(float w){
        if(triggerParamsTable == null) return;
        triggerParamsTable.clearChildren();
        TriggerType tt = editing.triggerType;

        if(tt == TriggerType.builtinPowerDeficit){
            Table r = new Table();
            r.left();
            r.add("Warn time before blackout (s, 0 = Down Only):", Styles.smallLabel).padRight(10f);
            triggerValField = addNumField(r, editing.triggerValue, v -> editing.triggerValue = v);
            triggerParamsTable.add(r).left();
            return;
        }

        // Inline sub-mode toggle row per group
        switch(TriggerGroup.of(tt)){
            case coreItem -> {
                addSubModeRow(
                    new String[]{"Amount", "Rate/s"},
                    new TriggerType[]{TriggerType.coreItemAmount, TriggerType.coreItemRate},
                    w
                );
                addItemPickerRow(w);
                addCompareRow(tt == TriggerType.coreItemAmount ? "Amount" : "Rate/s", w);
            }
            case power -> {
                addSubModeRow(
                    new String[]{"Battery %", "Net/s", "Satisfaction %"},
                    new TriggerType[]{TriggerType.powerBatteryPct, TriggerType.powerNetRate, TriggerType.powerSatisfactionPct},
                    w
                );
                addCompareRow(tt == TriggerType.powerNetRate ? "Net/s" : "%", w);
            }
            case units -> {
                Table teamRow = new Table();
                teamRow.left();
                teamRow.add("Team", Styles.smallLabel).color(Color.lightGray).width(68f).left();
                teamRow.add(createChamferButton("Enemy", Pal.remove, () -> editing.flagA, () -> {
                    editing.flagA = true;
                    maybeUpdateAutoName();
                })).height(26f).padRight(6f);
                teamRow.add(createChamferButton("Ally", new Color(0.42f, 0.84f, 0.56f, 1f), () -> !editing.flagA, () -> {
                    editing.flagA = false;
                    maybeUpdateAutoName();
                })).height(26f);
                triggerParamsTable.add(teamRow).left().padBottom(8f).row();
                addUnitPickerRow(w);
                addCompareRow("Count", w);
            }
            case wave -> {
                Table modeRow = new Table();
                modeRow.left();
                modeRow.add("Mode", Styles.smallLabel).color(Color.lightGray).width(68f).left();
                modeRow.add(createChamferButton("Countdown <= s", Pal.accent, () -> editing.triggerType == TriggerType.waveTimer, () -> {
                    editing.triggerType = TriggerType.waveTimer;
                    userEditedRelief = false;
                    applyDefaultParamsForType(TriggerType.waveTimer);
                    maybeUpdateAutoName();
                    rebuildTriggerParams(w);
                    rebuildActionsCard(w);
                })).height(26f).padRight(6f);
                modeRow.add(createChamferButton("At Wave", Pal.accent, () -> editing.triggerType == TriggerType.waveReached && !editing.flagA, () -> {
                    editing.triggerType = TriggerType.waveReached;
                    editing.flagA = false;
                    maybeUpdateAutoName();
                    rebuildTriggerParams(w);
                    rebuildActionsCard(w);
                })).height(26f).padRight(6f);
                modeRow.add(createChamferButton("Every N Waves", Pal.accent, () -> editing.triggerType == TriggerType.waveReached && editing.flagA, () -> {
                    editing.triggerType = TriggerType.waveReached;
                    editing.flagA = true;
                    maybeUpdateAutoName();
                    rebuildTriggerParams(w);
                    rebuildActionsCard(w);
                })).height(26f);
                triggerParamsTable.add(modeRow).left().padBottom(8f).row();

                if(editing.triggerType == TriggerType.waveTimer){
                    Table r = new Table();
                    r.left();
                    r.add("Condition", Styles.smallLabel).color(Color.lightGray).width(68f).left();
                    r.add(createChamferButton("<=", Pal.accent, () -> editing.compareOp != CompareOp.always, () -> {
                        editing.compareOp = CompareOp.lte;
                        maybeUpdateAutoName();
                        rebuildTriggerParams(w);
                        rebuildActionsCard(w);
                    })).height(26f).padRight(5f);
                    r.add(createChamferButton("Always", Color.valueOf("6ee7b7"), () -> editing.compareOp == CompareOp.always, () -> {
                        editing.compareOp = CompareOp.always;
                        editing.actionNotify = true;
                        editing.notifySeverity = Severity.info;
                        maybeUpdateAutoName();
                        rebuildTriggerParams(w);
                        rebuildActionsCard(w);
                    })).height(26f).padRight(10f);
                    if(editing.compareOp != CompareOp.always){
                        r.add("Seconds:", Styles.smallLabel).color(Color.lightGray).padRight(6f);
                        triggerValField = addNumField(r, editing.triggerValue, v -> {
                            editing.triggerValue = v;
                            if(!userEditedRelief){
                                editing.reliefValue = WatcherRules.suggestReliefValue(CompareOp.lte, v);
                            }
                        });
                    }
                    triggerParamsTable.add(r).left().padBottom(6f).row();
                    if(editing.compareOp != CompareOp.always){
                        addAdvancedReliefSection(w, false);
                    }
                }else{
                    Table r = new Table();
                    r.left();
                    r.add(editing.flagA ? "Every N waves:" : "Wave >= :", Styles.smallLabel).padRight(8f);
                    triggerValField = addNumField(r, editing.triggerValue, v -> editing.triggerValue = Math.max(1f, v));
                    triggerParamsTable.add(r).left();
                }
            }
            case danger -> {
                addSubModeRow(
                    new String[]{"Reactor Danger", "Turret No Ammo"},
                    new TriggerType[]{TriggerType.reactorDanger, TriggerType.turretNoAmmo},
                    w
                );
                if(tt == TriggerType.reactorDanger){
                    Table r = new Table();
                    r.left();
                    r.add("Cryo < %:", Styles.smallLabel).padRight(6f);
                    triggerValField = addNumField(r, editing.triggerValue, v -> {
                        editing.triggerValue = v;
                        if(!userEditedRelief){
                            editing.reliefValue = Math.min(100f, v + 10f);
                        }
                    });
                    r.add("Heat > %:", Styles.smallLabel).padLeft(18f).padRight(6f);
                    secondaryValField = addNumField(r, editing.secondaryValue, v -> {
                        editing.secondaryValue = v;
                        if(!userEditedRelief){
                            editing.secondaryRelief = Math.max(0f, v - 10f);
                        }
                    });
                    triggerParamsTable.add(r).left().padBottom(6f).row();
                    addAdvancedReliefSection(w, true);
                }else{
                    addTurretPickerRow(w);
                    Table r = new Table();
                    r.left();
                    r.add("Dry >= :", Styles.smallLabel).padRight(6f);
                    triggerValField = addNumField(r, editing.triggerValue, v -> {
                        editing.triggerValue = Math.max(1f, v);
                        if(!userEditedRelief){
                            editing.reliefValue = Math.max(0f, v - 1f);
                        }
                    });
                    triggerParamsTable.add(r).left().padBottom(6f).row();
                    addAdvancedReliefSection(w, false);
                }
            }
            case chat -> {
                addTargetRow("Keyword (blank = my name only):", "help");
                triggerParamsTable.check("Also match my player name", editing.flagA, b -> editing.flagA = b).left();
            }
            case mpGuard -> {
                addSubModeRow(
                    new String[]{"Mass Break", "Tamper / Overwrite", "Risky Reactor", "Watch Player"},
                    new TriggerType[]{TriggerType.mpMassDeconstruct, TriggerType.mpSuspiciousTamper, TriggerType.mpDangerousReactor, TriggerType.mpWatchedPlayer},
                    w
                );
                switch(tt){
                    case mpMassDeconstruct -> {
                        Table r = new Table();
                        r.left();
                        r.add("Blocks broken >= :", Styles.smallLabel).padRight(6f);
                        triggerValField = addNumField(r, editing.triggerValue, v -> editing.triggerValue = v);
                        r.add("Within (s):", Styles.smallLabel).padLeft(16f).padRight(6f);
                        secondaryValField = addNumField(r, editing.secondaryValue, v -> editing.secondaryValue = v);
                        triggerParamsTable.add(r).left();
                    }
                    case mpDangerousReactor -> {
                        Table r = new Table();
                        r.left();
                        r.add("Core radius (tiles):", Styles.smallLabel).padRight(6f);
                        triggerValField = addNumField(r, editing.triggerValue, v -> editing.triggerValue = v);
                        triggerParamsTable.add(r).left().padBottom(8f).row();
                        triggerParamsTable.check("Also flag missing cryo nearby", editing.flagA, b -> editing.flagA = b).left();
                    }
                    case mpWatchedPlayer -> {
                        addOnlinePlayerChips(w);
                        addTargetRow("Player name (contains, blank = any):", "Player");
                    }
                    case mpSuspiciousTamper -> {
                        Table r = new Table();
                        r.left();
                        r.add("Actions >= :", Styles.smallLabel).padRight(6f);
                        triggerValField = addNumField(r, editing.triggerValue, v -> editing.triggerValue = v);
                        r.add("Within (s):", Styles.smallLabel).padLeft(16f).padRight(6f);
                        secondaryValField = addNumField(r, editing.secondaryValue, v -> editing.secondaryValue = v);
                        triggerParamsTable.add(r).left().padBottom(8f).row();
                        triggerParamsTable.check("Detect mass block overwriting (skips exact upgrades)", editing.flagA, b -> editing.flagA = b).left().padBottom(4f).row();
                        triggerParamsTable.check("Detect rapid config & direction tampering", editing.flagB, b -> editing.flagB = b).left();
                    }
                    default -> {}
                }
            }
        }
    }

    private void addSubModeRow(String[] labels, TriggerType[] types, float w){
        Table row = new Table();
        row.left();
        row.add("Mode", Styles.smallLabel).color(Color.lightGray).width(68f).left();
        for(int i = 0; i < labels.length; i++){
            final TriggerType t = types[i];
            row.add(createChamferButton(labels[i], Pal.accent, () -> editing.triggerType == t, () -> {
                if(editing.triggerType == t) return;
                editing.triggerType = t;
                userEditedRelief = false;
                pickerOpen = false;
                applyDefaultParamsForType(t);
                maybeUpdateAutoName();
                rebuildTriggerParams(w);
                rebuildActionsCard(w);
            })).height(26f).padRight(6f);
        }
        triggerParamsTable.add(row).left().padBottom(8f).row();
    }

    private Table createSelectableIconTile(TextureRegion icon, String tooltipText, Boolp selectedProv, Runnable onClick){
        final boolean[] hovered = {false};
        Table tile = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                boolean sel = selectedProv.get();
                float cut = Scl.scl(3f);
                if(sel){
                    Draw.color(Pal.accent, (hovered[0] ? 0.34f : 0.24f) * parentAlpha);
                    SnapshotsDialog.fillOctagonRect(x, y, width, height, cut);
                    Draw.color(Pal.accent, (hovered[0] ? 1.0f : 0.92f) * parentAlpha);
                    SnapshotsDialog.strokeOctagonRect(x, y, width, height, cut, Scl.scl(2.0f));
                }else if(hovered[0]){
                    Draw.color(1f, 1f, 1f, 0.12f * parentAlpha);
                    SnapshotsDialog.fillOctagonRect(x, y, width, height, cut);
                    Draw.color(1f, 1f, 1f, 0.45f * parentAlpha);
                    SnapshotsDialog.strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.1f));
                }else{
                    Draw.color(0.06f, 0.08f, 0.11f, 0.50f * parentAlpha);
                    SnapshotsDialog.fillOctagonRect(x, y, width, height, cut);
                }
                Draw.reset();
            }
        };
        tile.touchable = Touchable.enabled;
        Image img = tile.image(icon).scaling(Scaling.fit).size(24f).get();
        img.touchable = Touchable.disabled;
        tile.addListener(new InputListener(){
            @Override
            public void enter(InputEvent event, float x, float y, int pointer, Element fromActor){
                if(pointer == -1) hovered[0] = true;
            }

            @Override
            public void exit(InputEvent event, float x, float y, int pointer, Element toActor){
                if(pointer == -1) hovered[0] = false;
            }
        });
        tile.addListener(new Tooltip(t -> t.label(() -> tooltipText).style(Styles.outlineLabel)));
        tile.clicked(() -> {
            if(Sounds.uiButton != null) Sounds.uiButton.play();
            onClick.run();
        });
        return tile;
    }

    private void addItemPickerRow(float w){
        Seq<Item> selected = WatcherRules.findItems(editing.targetName);
        Table row = new Table();
        row.left();
        row.add("Items", Styles.smallLabel).color(Color.lightGray).width(68f).left();
        int shown = Math.min(5, selected.size);
        for(int i = 0; i < shown; i++){
            Item si = selected.get(i);
            if(si.uiIcon != null && si.uiIcon.found()){
                row.image(si.uiIcon).scaling(Scaling.fit).size(20f).padRight(3f);
            }
        }
        if(shown > 0) row.add("").width(3f);
        String label = selected.isEmpty() ? "Choose items..." : WatcherRule.displayItemNames(editing.targetName);
        row.add(createChamferButton(label + (pickerOpen ? " \u25B4" : " \u25BE"), Pal.accent, () -> pickerOpen, () -> {
            pickerOpen = !pickerOpen;
            rebuildTriggerParams(w);
        })).height(28f).padRight(6f);
        if(selected.size > 1){
            row.add(createChamferButton("Clear", Color.lightGray, null, () -> {
                editing.targetName = selected.first().name;
                maybeUpdateAutoName();
                rebuildTriggerParams(w);
            })).height(26f);
        }
        triggerParamsTable.add(row).left().padBottom(6f).row();

        if(pickerOpen && content != null){
            Table grid = createPickerTray();
            Seq<Item> items = content.items();
            int perRow = 10;
            int col = 0;
            for(int i = 0; i < items.size; i++){
                Item it = items.get(i);
                if(it == null || it.uiIcon == null || !it.uiIcon.found()) continue;
                Table tile = createSelectableIconTile(it.uiIcon, it.localizedName,
                    () -> WatcherRules.findItems(editing.targetName).contains(it, true),
                    () -> {
                        Seq<Item> cur = WatcherRules.findItems(editing.targetName);
                        if(cur.contains(it, true)){
                            if(cur.size > 1) cur.remove(it, true);
                        }else{
                            cur.add(it);
                        }
                        StringBuilder sb = new StringBuilder();
                        for(int k = 0; k < cur.size; k++){
                            if(k > 0) sb.append(',');
                            sb.append(cur.get(k).name);
                        }
                        editing.targetName = sb.toString();
                        maybeUpdateAutoName();
                        rebuildTriggerParams(w);
                    });
                grid.add(tile).size(34f).pad(2f);
                if(++col >= perRow){
                    grid.row();
                    col = 0;
                }
            }
            triggerParamsTable.add(grid).left().padBottom(8f).row();
        }
    }

    private void addUnitPickerRow(float w){
        Seq<UnitType> selected = WatcherRules.findUnitTypes(editing.targetName);
        Table row = new Table();
        row.left();
        row.add("Units", Styles.smallLabel).color(Color.lightGray).width(68f).left();
        int shown = Math.min(5, selected.size);
        for(int i = 0; i < shown; i++){
            UnitType su = selected.get(i);
            if(su.uiIcon != null && su.uiIcon.found()){
                row.image(su.uiIcon).scaling(Scaling.fit).size(20f).padRight(3f);
            }
        }
        if(shown > 0) row.add("").width(3f);
        String label = selected.isEmpty() ? "Any Unit" : WatcherRule.displayUnitNames(editing.targetName);
        row.add(createChamferButton(label + (pickerOpen ? " \u25B4" : " \u25BE"), Pal.accent, () -> pickerOpen, () -> {
            pickerOpen = !pickerOpen;
            rebuildTriggerParams(w);
        })).height(28f).padRight(6f);
        if(!selected.isEmpty()){
            row.add(createChamferButton("Any", Color.lightGray, null, () -> {
                editing.targetName = "";
                pickerOpen = false;
                maybeUpdateAutoName();
                rebuildTriggerParams(w);
            })).height(26f).padRight(5f);
        }
        if(content != null){
            Table allBtn = createChamferButton("All", Color.sky, null, () -> {
                StringBuilder sb = new StringBuilder();
                Seq<UnitType> units = content.units();
                for(int i = 0; i < units.size; i++){
                    UnitType u = units.get(i);
                    if(u == null || u.hidden || u.uiIcon == null || !u.uiIcon.found()) continue;
                    if(sb.length() > 0) sb.append(',');
                    sb.append(u.name);
                }
                editing.targetName = sb.toString();
                pickerOpen = true;
                maybeUpdateAutoName();
                rebuildTriggerParams(w);
            });
            allBtn.addListener(new Tooltip(t -> t.label(() -> "Select all units so you can uncheck specific ones to exclude").style(Styles.outlineLabel)));
            row.add(allBtn).height(26f);
        }
        triggerParamsTable.add(row).left().padBottom(6f).row();

        if(pickerOpen && content != null){
            Table grid = createPickerTray();
            Seq<UnitType> units = content.units();
            int perRow = 10;
            int col = 0;
            for(int i = 0; i < units.size; i++){
                UnitType u = units.get(i);
                if(u == null || u.hidden || u.uiIcon == null || !u.uiIcon.found()) continue;
                Table tile = createSelectableIconTile(u.uiIcon, u.localizedName,
                    () -> WatcherRules.findUnitTypes(editing.targetName).contains(u, true),
                    () -> {
                        Seq<UnitType> cur = WatcherRules.findUnitTypes(editing.targetName);
                        if(cur.contains(u, true)){
                            cur.remove(u, true);
                        }else{
                            cur.add(u);
                        }
                        StringBuilder sb = new StringBuilder();
                        for(int k = 0; k < cur.size; k++){
                            if(k > 0) sb.append(',');
                            sb.append(cur.get(k).name);
                        }
                        editing.targetName = sb.toString();
                        maybeUpdateAutoName();
                        rebuildTriggerParams(w);
                    });
                grid.add(tile).size(34f).pad(2f);
                if(++col >= perRow){
                    grid.row();
                    col = 0;
                }
            }
            triggerParamsTable.add(grid).left().padBottom(8f).row();
        }
    }

    private void addTurretPickerRow(float w){
        Block cur = editing.targetName.isEmpty() ? null : WatcherRules.findBlock(editing.targetName);
        Table row = new Table();
        row.left();
        row.add("Turret", Styles.smallLabel).color(Color.lightGray).width(68f).left();
        if(cur != null && cur.uiIcon != null && cur.uiIcon.found()){
            row.image(cur.uiIcon).scaling(Scaling.fit).size(22f).padRight(6f);
        }
        String label = cur != null ? cur.localizedName : (editing.targetName.isEmpty() ? "Any Turret" : editing.targetName);
        row.add(createChamferButton(label + (pickerOpen ? " \u25B4" : " \u25BE"), Pal.accent, () -> pickerOpen, () -> {
            pickerOpen = !pickerOpen;
            rebuildTriggerParams(w);
        })).height(28f).padRight(6f);
        if(!editing.targetName.isEmpty()){
            row.add(createChamferButton("Any", Color.lightGray, null, () -> {
                editing.targetName = "";
                pickerOpen = false;
                maybeUpdateAutoName();
                rebuildTriggerParams(w);
            })).height(26f);
        }
        triggerParamsTable.add(row).left().padBottom(6f).row();

        if(pickerOpen && content != null){
            Table grid = createPickerTray();
            Seq<Block> blocks = content.blocks();
            int perRow = 10;
            int col = 0;
            for(int i = 0; i < blocks.size; i++){
                Block b = blocks.get(i);
                if(!(b instanceof Turret) || b.uiIcon == null || !b.uiIcon.found()) continue;
                Table tile = createSelectableIconTile(b.uiIcon, b.localizedName,
                    () -> cur == b,
                    () -> {
                        editing.targetName = b.name;
                        pickerOpen = false;
                        maybeUpdateAutoName();
                        rebuildTriggerParams(w);
                    });
                grid.add(tile).size(34f).pad(2f);
                if(++col >= perRow){
                    grid.row();
                    col = 0;
                }
            }
            triggerParamsTable.add(grid).left().padBottom(8f).row();
        }
    }

    private Table createPickerTray(){
        Table tray = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Scl.scl(5f);
                Draw.color(0.015f, 0.02f, 0.03f, 0.92f * parentAlpha);
                SnapshotsDialog.fillOctagonRect(x, y, width, height, cut);
                Draw.color(Pal.accent, 0.40f * parentAlpha);
                SnapshotsDialog.strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.1f));
                Draw.reset();
            }
        };
        tray.left().margin(6f);
        return tray;
    }

    private void addOnlinePlayerChips(float w){
        if(Groups.player == null || Groups.player.isEmpty()) return;
        Table chips = new Table();
        chips.left();
        chips.add("Online", Styles.smallLabel).color(Color.lightGray).width(68f).left();
        int shown = 0;
        for(Player p : Groups.player){
            if(p == null || p.name == null) continue;
            String clean = ChatTranslator.stripFormatting(p.name).trim();
            if(clean.isEmpty()) continue;
            chips.add(createChamferButton(clean, Color.sky, () -> clean.equalsIgnoreCase(editing.targetName), () -> {
                editing.targetName = clean;
                if(targetField != null) targetField.setText(clean);
                maybeUpdateAutoName();
            })).height(25f).padRight(5f);
            if(++shown >= 5) break;
        }
        if(shown > 0){
            triggerParamsTable.add(chips).left().padBottom(8f).row();
        }
    }

    private void addTargetRow(String label, String hint){
        Table r = new Table();
        r.left();
        r.add(label, Styles.smallLabel).color(Color.lightGray).padRight(10f);
        targetField = new TextField(editing.targetName);
        targetField.setMessageText(hint);
        targetField.changed(() -> {
            editing.targetName = targetField.getText();
            maybeUpdateAutoName();
        });
        r.add(targetField).width(240f);
        triggerParamsTable.add(r).left().padBottom(8f).row();
    }

    private void addCompareRow(String unitLabel, float w){
        Table condRow = new Table();
        condRow.left();
        condRow.add("Condition", Styles.smallLabel).color(Color.lightGray).width(68f).left();
        boolean allowAlways = editing.triggerType.supportsAlways();
        for(CompareOp op : CompareOp.values()){
            if(op == CompareOp.always && !allowAlways) continue;
            Color accent = op == CompareOp.always ? Color.valueOf("6ee7b7") : Pal.accent;
            condRow.add(createChamferButton(op.symbol, accent, () -> editing.compareOp == op, () -> {
                if(editing.compareOp == op) return;
                editing.compareOp = op;
                if(op == CompareOp.always){
                    editing.actionNotify = true;
                    editing.notifySeverity = Severity.info;
                }else if(!userEditedRelief){
                    editing.reliefValue = WatcherRules.suggestReliefValue(op, editing.triggerValue);
                    if(reliefValField != null) reliefValField.setText(Strings.autoFixed(editing.reliefValue, 1));
                }
                rebuildTriggerParams(w);
                rebuildActionsCard(w);
            })).height(26f).padRight(5f);
        }
        if(editing.compareOp != CompareOp.always){
            condRow.add(unitLabel + ":", Styles.smallLabel).color(Color.lightGray).padLeft(12f).padRight(6f);
            triggerValField = addNumField(condRow, editing.triggerValue, v -> {
                editing.triggerValue = v;
                if(!userEditedRelief){
                    editing.reliefValue = WatcherRules.suggestReliefValue(editing.compareOp, v);
                    if(reliefValField != null) reliefValField.setText(Strings.autoFixed(editing.reliefValue, 1));
                }
            });
        }
        triggerParamsTable.add(condRow).left().padBottom(8f).row();
        if(editing.compareOp != CompareOp.always){
            addAdvancedReliefSection(w, false);
        }
    }

    private void addAdvancedReliefSection(float w, boolean isReactor){
        Table bar = new Table();
        bar.left();
        String arrow = advancedOpen ? "\u25BE" : "\u25B8";
        bar.add(createChamferButton(arrow + " Advanced", Color.lightGray, () -> advancedOpen, () -> {
            advancedOpen = !advancedOpen;
            rebuildTriggerParams(w);
        })).height(24f).padRight(10f);

        String autoNote = isReactor
            ? "Auto-resets at Cryo >= " + Strings.autoFixed(editing.reliefValue, 0) + "% & Heat <= " + Strings.autoFixed(editing.secondaryRelief, 0) + "%"
            : "Auto-resets at " + Strings.autoFixed(editing.reliefValue, 1);
        bar.add("[lightgray]" + autoNote + "[]", Styles.smallLabel).left();
        triggerParamsTable.add(bar).left().padBottom(advancedOpen ? 6f : 2f).row();

        if(advancedOpen){
            Table adv = new Table();
            adv.left().marginLeft(12f);
            if(isReactor){
                adv.add("Cryo relief >= %:", Styles.smallLabel).color(Color.lightGray).padRight(6f);
                reliefValField = addNumField(adv, editing.reliefValue, v -> {
                    editing.reliefValue = v;
                    userEditedRelief = true;
                });
                adv.add("Heat relief <= %:", Styles.smallLabel).padLeft(14f).padRight(6f);
                secondaryReliefField = addNumField(adv, editing.secondaryRelief, v -> {
                    editing.secondaryRelief = v;
                    userEditedRelief = true;
                });
                adv.add(createChamferButton("Auto", Color.lightGray, null, () -> {
                    userEditedRelief = false;
                    editing.reliefValue = Math.min(100f, editing.triggerValue + 10f);
                    editing.secondaryRelief = Math.max(0f, editing.secondaryValue - 10f);
                    rebuildTriggerParams(w);
                })).height(25f).padLeft(8f);
            }else{
                adv.add("Relief threshold:", Styles.smallLabel).color(Color.lightGray).padRight(6f);
                reliefValField = addNumField(adv, editing.reliefValue, v -> {
                    editing.reliefValue = v;
                    userEditedRelief = true;
                });
                adv.add(createChamferButton("Auto", Color.lightGray, null, () -> {
                    userEditedRelief = false;
                    editing.reliefValue = WatcherRules.suggestReliefValue(editing.compareOp, editing.triggerValue);
                    rebuildTriggerParams(w);
                })).height(25f).padLeft(8f);
            }
            triggerParamsTable.add(adv).left().padBottom(4f).row();
        }
    }

    private TextField addNumField(Table parent, float initial, Floatc setter){
        TextField f = new TextField(Strings.autoFixed(initial, 1));
        f.changed(() -> setter.get(Strings.parseFloat(f.getText(), initial)));
        parent.add(f).width(84f);
        return f;
    }

    private void syncFieldsToRule(){
        if(nameField != null) editing.name = nameField.getText().trim();
        if(chatMsgField != null) editing.chatMessage = chatMsgField.getText().trim();
        if(targetField != null) editing.targetName = targetField.getText().trim();
        if(triggerValField != null) editing.triggerValue = Strings.parseFloat(triggerValField.getText(), editing.triggerValue);
        if(reliefValField != null) editing.reliefValue = Strings.parseFloat(reliefValField.getText(), editing.reliefValue);
        if(secondaryValField != null) editing.secondaryValue = Strings.parseFloat(secondaryValField.getText(), editing.secondaryValue);
        if(secondaryReliefField != null) editing.secondaryRelief = Strings.parseFloat(secondaryReliefField.getText(), editing.secondaryRelief);
    }
}
