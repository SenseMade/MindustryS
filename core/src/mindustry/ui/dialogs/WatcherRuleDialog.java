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

        String localizedLabel(){
            return Core.bundle != null ? Core.bundle.get("watcher.dialog.group." + name(), label) : label;
        }

        static TriggerGroup of(TriggerType tt){
            return switch(tt){
                case coreItemAmount, coreItemRate -> coreItem;
                case powerBatteryPct, powerNetRate, powerSatisfactionPct -> power;
                case unitCount -> units;
                case waveReached, waveTimer -> wave;
                case reactorDanger, explosiveHazard, blockLowHp -> danger;
                case chatKeyword -> chat;
                case mpMassDeconstruct, mpDangerousReactor, mpMaliciousProcessor, mpWatchedPlayer, mpSuspiciousTamper -> mpGuard;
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

                Draw.color(0.04f, 0.04f, 0.04f, (0.80f + 0.14f * h) * parentAlpha);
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
                Draw.color(0.03f, 0.03f, 0.03f, 0.86f * parentAlpha);
                SnapshotsDialog.fillOctagonRect(x, y, this.width, height, cut);
                Draw.color(0.50f, 0.50f, 0.50f, 0.42f * parentAlpha);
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

    private static String tr(String key, String fallback){
        return Core.bundle != null ? Core.bundle.get(key, fallback) : fallback;
    }

    public WatcherRuleDialog(WatcherRules store, @Nullable SidebarAlerts alerts, @Nullable WatcherRule existing, @Nullable Runnable onChanged){
        super(existing == null ? "@watcher.dialog.new" : (existing.builtIn ? "@watcher.dialog.editbuiltin" : "@watcher.dialog.edit"));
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
            ui.showConfirm(tr("watcher.dialog.unsaved.title", "Unsaved Changes"), tr("watcher.dialog.unsaved.msg", "Discard unsaved changes to this watcher?"), this::hide);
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
            Table presetCard = createSectionCard("@watcher.dialog.presets", w);
            if(w < 740f){
                Table pRow1 = new Table();
                pRow1.left();
                addPresetBtn(pRow1, tr("watcher.preset.reactor", "Thorium Meltdown"), "reactor", Pal.remove);
                addPresetBtn(pRow1, tr("watcher.preset.silicon", "Low Silicon"), "silicon", Pal.accent);
                addPresetBtn(pRow1, tr("watcher.preset.wave", "Pre-Wave Snapshot"), "wave", Color.sky);
                Table pRow2 = new Table();
                pRow2.left();
                addPresetBtn(pRow2, tr("watcher.preset.mention", "Chat Mention"), "mention", new Color(0.65f, 0.85f, 1f, 1f));
                addPresetBtn(pRow2, tr("watcher.preset.griefer", "Griefer Watch"), "griefer", Pal.remove);
                presetCard.add(pRow1).left().padBottom(5f).row();
                presetCard.add(pRow2).left();
            }else{
                Table pRow = new Table();
                pRow.left();
                addPresetBtn(pRow, tr("watcher.preset.reactor", "Thorium Meltdown"), "reactor", Pal.remove);
                addPresetBtn(pRow, tr("watcher.preset.silicon", "Low Silicon"), "silicon", Pal.accent);
                addPresetBtn(pRow, tr("watcher.preset.wave", "Pre-Wave Snapshot"), "wave", Color.sky);
                addPresetBtn(pRow, tr("watcher.preset.mention", "Chat Mention"), "mention", new Color(0.65f, 0.85f, 1f, 1f));
                addPresetBtn(pRow, tr("watcher.preset.griefer", "Griefer Watch"), "griefer", Pal.remove);
                presetCard.add(pRow).left();
            }
            body.add(presetCard).width(w).left().padBottom(10f).row();
        }

        // Card 1: General (no duplicate Enabled checkbox — controlled via ON/OFF in sidebar)
        Table generalCard = createSectionCard("@watcher.dialog.general", w);
        Table nameRow = new Table();
        nameRow.left();
        nameRow.add("@watcher.dialog.name", Styles.smallLabel).color(Color.lightGray).width(62f).left();
        nameField = new TextField(editing.localizedDisplayName());
        nameField.setMessageText(tr("watcher.dialog.namehint", "Watcher name..."));
        nameField.changed(() -> {
            editing.name = nameField.getText();
            userEditedName = true;
            editing.customName = !editing.name.trim().isEmpty();
        });
        nameRow.add(nameField).growX().left();
        generalCard.add(nameRow).width(innerW).left().padBottom(8f).row();

        Table scaleRow = new Table();
        scaleRow.left();
        scaleRow.add("@watcher.dialog.scale", Styles.smallLabel).color(Color.lightGray).width(62f).left();
        int[] scaleChoices = {80, 90, 100, 115, 130, 140};
        for(int pct : scaleChoices){
            final int v = pct;
            scaleRow.add(createChamferButton(v + "%", Pal.accent, () -> editing.scalePct == v, () -> editing.scalePct = v))
                .height(25f).padRight(5f);
        }
        generalCard.add(scaleRow).left().padBottom(8f).row();

        Table defRow = new Table();
        defRow.left();
        defRow.add("@watcher.dialog.default", Styles.smallLabel).color(Color.lightGray).width(62f).left();
        Color onGreen = new Color(0.42f, 0.84f, 0.56f, 1f);
        Table defOnBtn = createChamferButton(tr("sidebar.watchers.on", "ON"), onGreen, () -> editing.defaultEnabled, () -> editing.defaultEnabled = true);
        Table defOffBtn = createChamferButton(tr("sidebar.watchers.off", "OFF"), Color.lightGray, () -> !editing.defaultEnabled, () -> editing.defaultEnabled = false);
        defOnBtn.addListener(new Tooltip(t -> t.label(() -> tr("watcher.dialog.default.on.tip", "Start every match ON (card ON/OFF only overrides current match)")).style(Styles.outlineLabel)));
        defOffBtn.addListener(new Tooltip(t -> t.label(() -> tr("watcher.dialog.default.off.tip", "Start every match OFF (card ON/OFF only overrides current match)")).style(Styles.outlineLabel)));
        defRow.add(defOnBtn).height(25f).minWidth(52f).padRight(5f);
        defRow.add(defOffBtn).height(25f).minWidth(52f).padRight(10f);
        defRow.add("[lightgray]" + tr("watcher.dialog.default.note", "(applies to new matches)") + "[]", Styles.smallLabel).left();
        generalCard.add(defRow).left().padBottom(editing.builtIn ? 2f : 8f).row();

        if(!editing.builtIn){
            store.ensureLoaded();
            Table groupRow = new Table();
            groupRow.left();
            groupRow.add("@watcher.dialog.group", Styles.smallLabel).color(Color.lightGray).width(62f).left();
            Table groupChips = new Table();
            groupChips.left();
            int chipCol = 0;
            for(int i = 0; i < store.groups.size; i++){
                WatcherGroup g = store.groups.get(i);
                if(g == null) continue;
                if(WatcherGroup.ID_BUILTIN.equals(g.id) || WatcherGroup.ID_SYSTEM.equals(g.id)) continue;
                final String gid = g.id;
                groupChips.add(createChamferButton(g.localizedName(), Pal.accent, () -> gid.equals(editing.resolveGroupId()), () -> {
                    editing.groupId = gid;
                })).height(25f).padRight(5f).padBottom(3f);
                if(++chipCol >= 5){
                    groupChips.row();
                    chipCol = 0;
                }
            }
            groupChips.add(createChamferButton(tr("watcher.dialog.group.newbtn", "+ New"), Color.lightGray, null, () -> {
                if(ui == null) return;
                ui.showTextInput(tr("sidebar.watchers.group.new", "New Watcher Group"), tr("sidebar.watchers.group.nameprompt", "Group name:"), 24, "", false, text -> {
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
            CheckBox sessCb = flagsRow.check("@watcher.dialog.sessiononly", editing.sessionOnly, b -> editing.sessionOnly = b).left().padRight(24f).get();
            sessCb.addListener(new Tooltip(t -> t.label(() -> tr("watcher.dialog.sessiononly.tip", "Removed automatically on world exit")).style(Styles.outlineLabel)));
            CheckBox oneCb = flagsRow.check("@watcher.dialog.oneshot", editing.oneShot, b -> editing.oneShot = b).left().get();
            oneCb.addListener(new Tooltip(t -> t.label(() -> tr("watcher.dialog.oneshot.tip", "Disables itself after firing once")).style(Styles.outlineLabel)));
            generalCard.add(flagsRow).left();
        }
        body.add(generalCard).width(w).left().padBottom(10f).row();

        // Card 2: Trigger (IF) — omitted for built-ins without configurable threshold
        if(!editing.builtIn || editing.triggerType == TriggerType.builtinPowerDeficit || editing.triggerType == TriggerType.builtinBlocksDestroyed){
            Table triggerCard = createSectionCard(tr("watcher.dialog.trigger", "Trigger  [lightgray](IF)[]"), w);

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
                    targetRow.add(createChamferButton(g.localizedLabel(), acc, () -> TriggerGroup.of(editing.triggerType) == g, () -> {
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
        actionsCardHost = createSectionCard(tr("watcher.dialog.actions", "Actions  [lightgray](THEN)[]"), w);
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
            buttons.button("@iconstudio.reset", Icon.refresh, () -> {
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
            buttons.button("@watcher.dialog.delete", Icon.trash, () -> {
                store.removeRule(editing.id, alerts);
                if(onChanged != null) onChanged.run();
                hide();
            }).size(150f, 52f);
        }
        buttons.button("@watcher.dialog.test", Icon.play, () -> {
            syncFieldsToRule();
            store.testFireRule(editing, alerts);
            if(testFeedbackLabel != null){
                testFeedbackLabel.setText(tr("watcher.dialog.testfired", "\u2713 Test notification fired"));
                testFeedbackTimer = 2.0f;
            }
        }).size(140f, 52f);
        buttons.button("@save", Icon.ok, () -> {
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
            trackInfo.add(tr("watcher.dialog.livetracker", "[#6ee7b7]Live Tracker[]  [lightgray](always shown in live strip, no alarm actions)[]"), Styles.smallLabel).left().padBottom(8f).row();
            addNotifColorRow(trackInfo, 68f);
            actionsCardHost.add(trackInfo).left().padBottom(4f).row();
            return;
        }

        boolean canLoc = editing.triggerType.supportsLocation();

        Table chipRow = new Table();
        chipRow.left();
        chipRow.add(createChamferButton(tr("watcher.action.notify", "Notify"), Pal.accent, () -> editing.actionNotify, () -> {
            editing.actionNotify = !editing.actionNotify;
            rebuildNotifySub(innerW);
        })).height(28f).padRight(6f);
        chipRow.add(createChamferButton(tr("watcher.action.sound", "Sound"), Color.sky, () -> editing.actionSound, () -> {
            editing.actionSound = !editing.actionSound;
            rebuildSoundSub();
        })).height(28f).padRight(6f);
        chipRow.add(createChamferButton(tr("watcher.action.flash", "Flash"), Color.lightGray, () -> editing.actionFlashTaskbar, () -> {
            editing.actionFlashTaskbar = !editing.actionFlashTaskbar;
        })).height(28f).padRight(6f);
        if(canLoc){
            chipRow.add(createChamferButton(tr("watcher.action.autopan", "Auto-Pan"), new Color(0.42f, 0.84f, 0.56f, 1f), () -> editing.actionAutoPan, () -> {
                editing.actionAutoPan = !editing.actionAutoPan;
            })).height(28f).padRight(6f);
        }
        Table pauseBtn = createChamferButton(tr("watcher.action.pause", "Pause"), Pal.accent, () -> editing.actionAutoPause, () -> {
            editing.actionAutoPause = !editing.actionAutoPause;
        });
        pauseBtn.addListener(new Tooltip(t -> t.label(() -> tr("watcher.action.sphost.tip", "Singleplayer / Host only (inactive as multiplayer guest)")).style(Styles.outlineLabel)));
        chipRow.add(pauseBtn).height(28f).padRight(6f);
        Table snapBtn = createChamferButton(tr("watcher.action.snapshot", "Snapshot"), new Color(0.78f, 0.71f, 1f, 1f), () -> editing.actionSnapshot, () -> {
            editing.actionSnapshot = !editing.actionSnapshot;
        });
        snapBtn.addListener(new Tooltip(t -> t.label(() -> tr("watcher.action.sphost.tip", "Singleplayer / Host only (inactive as multiplayer guest)")).style(Styles.outlineLabel)));
        chipRow.add(snapBtn).height(28f).padRight(6f);
        chipRow.add(createChamferButton(tr("watcher.action.sendchat", "Send Chat"), Color.white, () -> editing.actionSendChat, () -> {
            editing.actionSendChat = !editing.actionSendChat;
            if(editing.actionSendChat && (editing.chatMessage == null || editing.chatMessage.trim().isEmpty())){
                editing.chatMessage = WatcherRule.defaultChatTemplate();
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
        row.add("@color", Styles.smallLabel).color(Color.lightGray).width(labelW).left();

        for(int i = 0; i < mindustry.ui.sidebar.SidebarTheme.NOTIF_PRESET_HEXES.length; i++){
            final String hex = mindustry.ui.sidebar.SidebarTheme.NOTIF_PRESET_HEXES[i];
            final String name = mindustry.ui.sidebar.SidebarTheme.localizedPresetName(i);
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
                        Draw.color(0.80f, 0.80f, 0.80f, 0.25f * parentAlpha);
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
                Draw.color(isCustom ? cur : Color.valueOf("242424"), (isCustom ? (customHov[0] ? 0.34f : 0.24f) : (customHov[0] ? 0.92f : 0.72f)) * parentAlpha);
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
        Label customLbl = customBtn.add("@watcher.dialog.customcolor", Styles.smallLabel).color(Color.white).get();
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
        customBtn.addListener(new Tooltip(t -> t.label(() -> tr("watcher.dialog.customcolor.tip", "Pick any custom notification color")).style(Styles.outlineLabel)));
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
            combRow.add("@watcher.dialog.combine", Styles.smallLabel).color(Color.lightGray).width(80f).left();
            for(CombineMode cm : CombineMode.values()){
                combRow.add(createChamferButton(cm.localizedLabel(), Pal.accent, () -> editing.combineMode == cm, () -> {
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
                String label = editing.combineMode == CombineMode.nearby
                    ? tr("watcher.dialog.combine.radius", "Cluster radius (tiles):")
                    : tr("watcher.dialog.combine.window", "Combine window (s):");
                paramRow.add(label, Styles.smallLabel).color(Color.lightGray).padRight(8f);
                addNumField(paramRow, editing.combineParam, v -> editing.combineParam = Math.max(1f, v));
                inner.add(paramRow).left().padBottom(4f).row();
            }
        }else{
            inner.add("[lightgray]" + tr("watcher.dialog.combine.live", "Updates one live alert row while active.") + "[]", Styles.smallLabel).left().padBottom(2f).row();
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
        sndRow.add("@watcher.action.sound", Styles.smallLabel).color(Color.lightGray).width(80f).left();
        for(SoundCue sc : SoundCue.values()){
            sndRow.add(createChamferButton(sc.localizedLabel(), Color.sky, () -> editing.soundCue == sc, () -> {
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
        chatMsgField = null;
        if(!editing.actionSendChat) return;

        addHairline(chatSubBox, innerW);
        Table inner = new Table();
        inner.left();

        Table head = new Table();
        head.left();
        head.check("@watcher.dialog.teamchat", editing.chatTeamOnly, b -> editing.chatTeamOnly = b).left().padRight(18f);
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

        String displayMsg = editing.chatMessage;
        if(WatcherRule.DEFAULT_CHAT_TEMPLATE.equals(displayMsg != null ? displayMsg.trim() : "")){
            displayMsg = WatcherRule.defaultChatTemplate();
        }
        chatMsgField = new TextField(displayMsg);
        chatMsgField.setMessageText(WatcherRule.defaultChatTemplate());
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
        hostRow.add("[scarlet]" + tr("watcher.dialog.hostaction", "Host Action") + "[]", Styles.smallLabel).width(92f).left();
        for(HostPlayerAction ha : HostPlayerAction.values()){
            String shortLbl = switch(ha){
                case none -> tr("watcher.hostaction.short.none", "None");
                case kick -> tr("watcher.hostaction.short.kick", "Kick");
                case ban -> tr("watcher.hostaction.short.ban", "Ban");
                case team0 -> tr("watcher.hostaction.short.team0", "Team 0");
            };
            Color c = ha == HostPlayerAction.none ? Color.lightGray : Pal.remove;
            hostRow.add(createChamferButton(shortLbl, c, () -> editing.hostPlayerAction == ha, () -> editing.hostPlayerAction = ha))
                .height(27f).padRight(6f);
        }
        hostActionHost.add(hostRow).left().padBottom(editing.triggerType == TriggerType.mpMaliciousProcessor ? 6f : 4f).row();
        if(editing.triggerType == TriggerType.mpMaliciousProcessor){
            CheckBox clearCb = hostActionHost.check("@watcher.dialog.hostclearproc", editing.hostClearBlock, b -> editing.hostClearBlock = b).left().get();
            clearCb.addListener(new Tooltip(t -> t.label(() -> tr("watcher.dialog.hostclearproc.tip", "Host only: immediately wipe code and disable the offending processor")).style(Styles.outlineLabel)));
            hostActionHost.row();
        }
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
            case explosiveHazard -> "Explosive Hazard";
            case blockLowHp -> "Block Low HP";
            case chatKeyword -> "Chat Mention";
            case mpMassDeconstruct -> "Mass Deconstruct";
            case mpDangerousReactor -> "Dangerous Build";
            case mpMaliciousProcessor -> "Malicious Processor";
            case mpWatchedPlayer -> editing.targetName.isEmpty() ? "Watched Player" : ("Watch " + editing.targetName);
            case mpSuspiciousTamper -> "Tamper / Overwrite";
            default -> editing.triggerType.label;
        };
        if(nameField != null) nameField.setText(editing.name);
    }

    private void applyDefaultParamsForType(TriggerType tt){
        switch(tt){
            case coreItemAmount -> { editing.compareOp = CompareOp.lt; editing.triggerValue = 500f; editing.reliefValue = 575f; editing.matchAll = false; if(editing.targetName.isEmpty()) editing.targetName = "silicon"; }
            case coreItemRate -> { editing.compareOp = CompareOp.lt; editing.triggerValue = 0f; editing.reliefValue = 5f; editing.matchAll = false; if(editing.targetName.isEmpty()) editing.targetName = "silicon"; }
            case powerBatteryPct -> { editing.compareOp = CompareOp.lt; editing.triggerValue = 25f; editing.reliefValue = 35f; }
            case powerNetRate -> { editing.compareOp = CompareOp.lt; editing.triggerValue = -100f; editing.reliefValue = 0f; }
            case powerSatisfactionPct -> { editing.compareOp = CompareOp.lt; editing.triggerValue = 80f; editing.reliefValue = 90f; }
            case unitCount -> { editing.compareOp = CompareOp.gt; editing.triggerValue = 5f; editing.reliefValue = 3f; editing.flagA = true; editing.matchAll = false; editing.targetName = ""; }
            case waveReached -> { editing.triggerValue = 10f; editing.flagA = false; }
            case waveTimer -> { editing.compareOp = CompareOp.lte; editing.triggerValue = 15f; editing.reliefValue = 25f; }
            case reactorDanger -> { editing.triggerValue = 20f; editing.reliefValue = 30f; editing.secondaryValue = 40f; editing.secondaryRelief = 30f; editing.matchAll = false; }
            case explosiveHazard -> { editing.flagA = true; editing.flagB = true; }
            case blockLowHp -> { editing.targetName = WatcherRules.defaultVolatileBlockNames(); editing.triggerValue = 50f; editing.reliefValue = 65f; }
            case chatKeyword -> { editing.targetName = ""; editing.flagA = true; }
            case mpMassDeconstruct -> { editing.triggerValue = 6f; editing.secondaryValue = 10f; editing.combineMode = CombineMode.sameSource; }
            case mpDangerousReactor -> { editing.triggerValue = 16f; editing.flagA = true; editing.flagB = true; editing.flagC = true; editing.combineMode = CombineMode.nearby; editing.combineParam = 14f; }
            case mpMaliciousProcessor -> { editing.flagA = true; editing.flagB = true; editing.flagC = false; editing.hostClearBlock = true; editing.combineMode = CombineMode.sameSource; }
            case mpWatchedPlayer -> { editing.targetName = ""; editing.combineMode = CombineMode.sameSource; }
            case mpSuspiciousTamper -> { editing.triggerValue = 5f; editing.secondaryValue = 10f; editing.flagA = true; editing.flagB = true; editing.combineMode = CombineMode.sameSource; }
            default -> {}
        }
    }

    private void rebuildTriggerParams(float w){
        if(triggerParamsTable == null) return;
        triggerParamsTable.clearChildren();
        triggerValField = null;
        reliefValField = null;
        secondaryValField = null;
        secondaryReliefField = null;
        targetField = null;
        TriggerType tt = editing.triggerType;

        if(tt == TriggerType.builtinPowerDeficit){
            Table r = new Table();
            r.left();
            r.add(tr("watcher.dialog.powerdeficit.warn", "Warn time before blackout (s, 0 = Down Only):"), Styles.smallLabel).padRight(10f);
            triggerValField = addNumField(r, editing.triggerValue, v -> editing.triggerValue = v);
            triggerParamsTable.add(r).left();
            return;
        }
        if(tt == TriggerType.builtinBlocksDestroyed){
            Table r = new Table();
            r.left();
            r.add(tr("watcher.dialog.blocksdestroyed.gt", "Blocks destroyed > (0 = any):"), Styles.smallLabel).padRight(10f);
            triggerValField = addNumField(r, editing.triggerValue, v -> editing.triggerValue = Math.max(0f, v));
            triggerParamsTable.add(r).left();
            return;
        }

        // Inline sub-mode toggle row per group
        switch(TriggerGroup.of(tt)){
            case coreItem -> {
                addSubModeRow(
                    new String[]{tr("watcher.mode.amount", "Amount"), tr("watcher.mode.rate", "Rate/s")},
                    new TriggerType[]{TriggerType.coreItemAmount, TriggerType.coreItemRate},
                    w
                );
                addItemPickerRow(w);
                addCompareRow(tt == TriggerType.coreItemAmount ? tr("watcher.mode.amount", "Amount") : tr("watcher.mode.rate", "Rate/s"), w);
            }
            case power -> {
                addSubModeRow(
                    new String[]{tr("watcher.mode.battery", "Battery %"), tr("watcher.mode.net", "Net/s"), tr("watcher.mode.satisfaction", "Satisfaction %")},
                    new TriggerType[]{TriggerType.powerBatteryPct, TriggerType.powerNetRate, TriggerType.powerSatisfactionPct},
                    w
                );
                addCompareRow(tt == TriggerType.powerNetRate ? tr("watcher.mode.net", "Net/s") : "%", w);
            }
            case units -> {
                Table teamRow = new Table();
                teamRow.left();
                teamRow.add("@watcher.dialog.team", Styles.smallLabel).color(Color.lightGray).width(68f).left();
                teamRow.add(createChamferButton(tr("watcher.dialog.enemy", "Enemy"), Pal.remove, () -> editing.flagA, () -> {
                    editing.flagA = true;
                    maybeUpdateAutoName();
                })).height(26f).padRight(6f);
                teamRow.add(createChamferButton(tr("watcher.dialog.ally", "Ally"), new Color(0.42f, 0.84f, 0.56f, 1f), () -> !editing.flagA, () -> {
                    editing.flagA = false;
                    maybeUpdateAutoName();
                })).height(26f);
                triggerParamsTable.add(teamRow).left().padBottom(8f).row();
                addUnitPickerRow(w);
                addCompareRow(tr("watcher.dialog.count", "Count"), w);
            }
            case wave -> {
                Table modeRow = new Table();
                modeRow.left();
                modeRow.add("@watcher.dialog.mode", Styles.smallLabel).color(Color.lightGray).width(68f).left();
                modeRow.add(createChamferButton(tr("watcher.mode.countdown", "Countdown <= s"), Pal.accent, () -> editing.triggerType == TriggerType.waveTimer, () -> {
                    editing.triggerType = TriggerType.waveTimer;
                    userEditedRelief = false;
                    applyDefaultParamsForType(TriggerType.waveTimer);
                    maybeUpdateAutoName();
                    rebuildTriggerParams(w);
                    rebuildActionsCard(w);
                })).height(26f).padRight(6f);
                modeRow.add(createChamferButton(tr("watcher.mode.atwave", "At Wave"), Pal.accent, () -> editing.triggerType == TriggerType.waveReached && !editing.flagA, () -> {
                    editing.triggerType = TriggerType.waveReached;
                    editing.flagA = false;
                    maybeUpdateAutoName();
                    rebuildTriggerParams(w);
                    rebuildActionsCard(w);
                })).height(26f).padRight(6f);
                modeRow.add(createChamferButton(tr("watcher.mode.everyn", "Every N Waves"), Pal.accent, () -> editing.triggerType == TriggerType.waveReached && editing.flagA, () -> {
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
                    r.add("@watcher.dialog.condition", Styles.smallLabel).color(Color.lightGray).width(68f).left();
                    r.add(createChamferButton("<=", Pal.accent, () -> editing.compareOp != CompareOp.always, () -> {
                        editing.compareOp = CompareOp.lte;
                        maybeUpdateAutoName();
                        rebuildTriggerParams(w);
                        rebuildActionsCard(w);
                    })).height(26f).padRight(5f);
                    r.add(createChamferButton(CompareOp.always.localizedSymbol(), Color.valueOf("6ee7b7"), () -> editing.compareOp == CompareOp.always, () -> {
                        editing.compareOp = CompareOp.always;
                        editing.actionNotify = true;
                        editing.notifySeverity = Severity.info;
                        maybeUpdateAutoName();
                        rebuildTriggerParams(w);
                        rebuildActionsCard(w);
                    })).height(26f).padRight(10f);
                    if(editing.compareOp != CompareOp.always){
                        r.add("@watcher.dialog.seconds", Styles.smallLabel).color(Color.lightGray).padRight(6f);
                        triggerValField = addNumField(r, editing.triggerValue, v -> {
                            editing.triggerValue = v;
                            if(!userEditedRelief){
                                editing.reliefValue = WatcherRules.suggestReliefValue(editing.triggerType, CompareOp.lte, v);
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
                    r.add(editing.flagA ? "@watcher.dialog.everyn" : "@watcher.dialog.wavegte", Styles.smallLabel).padRight(8f);
                    triggerValField = addNumField(r, editing.triggerValue, v -> editing.triggerValue = Math.max(1f, v));
                    triggerParamsTable.add(r).left();
                }
            }
            case danger -> {
                addSubModeRow(
                    new String[]{
                        tr("watcher.trigger.reactorDanger", "Reactor Danger"),
                        tr("watcher.trigger.explosiveHazard", "Explosive Hazard"),
                        tr("watcher.trigger.blockLowHp", "Block Low HP")
                    },
                    new TriggerType[]{TriggerType.reactorDanger, TriggerType.explosiveHazard, TriggerType.blockLowHp},
                    w
                );
                if(tt == TriggerType.reactorDanger){
                    Table r = new Table();
                    r.left();
                    r.add("@watcher.dialog.cryolt", Styles.smallLabel).padRight(6f);
                    triggerValField = addNumField(r, editing.triggerValue, v -> {
                        editing.triggerValue = Math.max(0f, v);
                        if(!userEditedRelief){
                            editing.reliefValue = Math.min(100f, editing.triggerValue + 10f);
                            if(reliefValField != null) reliefValField.setText(Strings.autoFixed(editing.reliefValue, 1));
                        }
                    });
                    r.add(createChamferButton(tr("watcher.dialog.logic.or", "OR"), Pal.accent, () -> !editing.matchAll, () -> editing.matchAll = false))
                        .height(25f).padLeft(10f).padRight(3f);
                    r.add(createChamferButton(tr("watcher.dialog.logic.and", "AND"), Pal.accent, () -> editing.matchAll, () -> editing.matchAll = true))
                        .height(25f).padRight(10f);
                    r.add("@watcher.dialog.heatgt", Styles.smallLabel).padRight(6f);
                    secondaryValField = addNumField(r, editing.secondaryValue, v -> {
                        editing.secondaryValue = Math.max(0f, v);
                        if(!userEditedRelief){
                            editing.secondaryRelief = Math.max(0f, editing.secondaryValue - 10f);
                            if(secondaryReliefField != null) secondaryReliefField.setText(Strings.autoFixed(editing.secondaryRelief, 1));
                        }
                    });
                    r.add(" [lightgray](" + tr("watcher.dialog.zerooff", "0 = off") + ")[]", Styles.smallLabel).padLeft(8f);
                    triggerParamsTable.add(r).left().padBottom(6f).row();
                    addAdvancedReliefSection(w, true);
                }else if(tt == TriggerType.explosiveHazard){
                    triggerParamsTable.check("@watcher.dialog.hazard.blastgen", editing.flagA, b -> editing.flagA = b).left().padBottom(4f).row();
                    triggerParamsTable.check("@watcher.dialog.hazard.liquidclash", editing.flagB, b -> editing.flagB = b).left();
                }else{
                    addBlockPickerRow(w);
                    Table r = new Table();
                    r.left();
                    r.add("@watcher.dialog.hplt", Styles.smallLabel).padRight(6f);
                    triggerValField = addNumField(r, editing.triggerValue, v -> {
                        editing.triggerValue = Mathf.clamp(v, 1f, 99f);
                        if(!userEditedRelief){
                            editing.reliefValue = Math.min(100f, editing.triggerValue + 15f);
                            if(reliefValField != null) reliefValField.setText(Strings.autoFixed(editing.reliefValue, 1));
                        }
                    });
                    triggerParamsTable.add(r).left().padBottom(6f).row();
                    addAdvancedReliefSection(w, false);
                }
            }
            case chat -> {
                addTargetRow(tr("watcher.dialog.keyword", "Keyword (blank = my name only):"), "help");
                triggerParamsTable.check("@watcher.dialog.matchmyname", editing.flagA, b -> editing.flagA = b).left();
            }
            case mpGuard -> {
                addSubModeRow(
                    new String[]{
                        tr("watcher.mode.massbreak", "Mass Break"),
                        tr("watcher.mode.tamper", "Tamper / Overwrite"),
                        tr("watcher.mode.riskyreactor", "Dangerous Build"),
                        tr("watcher.mode.maliciousproc", "Malicious Processor"),
                        tr("watcher.mode.watchplayer", "Watch Player")
                    },
                    new TriggerType[]{TriggerType.mpMassDeconstruct, TriggerType.mpSuspiciousTamper, TriggerType.mpDangerousReactor, TriggerType.mpMaliciousProcessor, TriggerType.mpWatchedPlayer},
                    w
                );
                switch(tt){
                    case mpMassDeconstruct -> {
                        Table r = new Table();
                        r.left();
                        r.add("@watcher.dialog.blocksbroken", Styles.smallLabel).padRight(6f);
                        triggerValField = addNumField(r, editing.triggerValue, v -> editing.triggerValue = v);
                        r.add("@watcher.dialog.within", Styles.smallLabel).padLeft(16f).padRight(6f);
                        secondaryValField = addNumField(r, editing.secondaryValue, v -> editing.secondaryValue = v);
                        triggerParamsTable.add(r).left();
                    }
                    case mpDangerousReactor -> {
                        Table r = new Table();
                        r.left();
                        r.add("@watcher.dialog.coreradius", Styles.smallLabel).padRight(6f);
                        triggerValField = addNumField(r, editing.triggerValue, v -> editing.triggerValue = Math.max(0f, v));
                        r.add(" [lightgray](" + tr("watcher.dialog.zerooff", "0 = off") + ")[]", Styles.smallLabel).padLeft(8f);
                        triggerParamsTable.add(r).left().padBottom(8f).row();
                        triggerParamsTable.check("@watcher.dialog.flagmissingcryo", editing.flagA, b -> editing.flagA = b).left().padBottom(4f).row();
                        triggerParamsTable.check("@watcher.dialog.flagvolatilenearcore", editing.flagB, b -> editing.flagB = b).left().padBottom(4f).row();
                        triggerParamsTable.check("@watcher.dialog.flagblastgen", editing.flagC, b -> editing.flagC = b).left();
                    }
                    case mpMaliciousProcessor -> {
                        triggerParamsTable.check("@watcher.dialog.proc.selfrep", editing.flagA, b -> editing.flagA = b).left().padBottom(4f).row();
                        triggerParamsTable.check("@watcher.dialog.proc.reactor", editing.flagB, b -> editing.flagB = b).left().padBottom(4f).row();
                        triggerParamsTable.check("@watcher.dialog.proc.deconstruct", editing.flagC, b -> editing.flagC = b).left();
                    }
                    case mpWatchedPlayer -> {
                        addOnlinePlayerChips(w);
                        addTargetRow(tr("watcher.dialog.playername", "Player name (contains, blank = any):"), "Player");
                    }
                    case mpSuspiciousTamper -> {
                        Table r = new Table();
                        r.left();
                        r.add("@watcher.dialog.actionsgte", Styles.smallLabel).padRight(6f);
                        triggerValField = addNumField(r, editing.triggerValue, v -> editing.triggerValue = v);
                        r.add("@watcher.dialog.within", Styles.smallLabel).padLeft(16f).padRight(6f);
                        secondaryValField = addNumField(r, editing.secondaryValue, v -> editing.secondaryValue = v);
                        triggerParamsTable.add(r).left().padBottom(8f).row();
                        triggerParamsTable.check("@watcher.dialog.detectoverwrite", editing.flagA, b -> editing.flagA = b).left().padBottom(4f).row();
                        triggerParamsTable.check("@watcher.dialog.detecttamper", editing.flagB, b -> editing.flagB = b).left();
                    }
                    default -> {}
                }
            }
        }
    }

    private void addSubModeRow(String[] labels, TriggerType[] types, float w){
        Table wrap = new Table();
        wrap.left();
        wrap.add("@watcher.dialog.mode", Styles.smallLabel).color(Color.lightGray).width(68f).top().padTop(4f).left();
        Table chips = new Table();
        chips.left();
        int perRow = w < 720f ? 3 : 5;
        for(int i = 0; i < labels.length; i++){
            final TriggerType t = types[i];
            chips.add(createChamferButton(labels[i], Pal.accent, () -> editing.triggerType == t, () -> {
                if(editing.triggerType == t) return;
                editing.triggerType = t;
                userEditedRelief = false;
                pickerOpen = false;
                applyDefaultParamsForType(t);
                maybeUpdateAutoName();
                rebuildTriggerParams(w);
                rebuildActionsCard(w);
            })).height(26f).padRight(6f).padBottom(3f);
            if((i + 1) % perRow == 0 && i + 1 < labels.length){
                chips.row();
            }
        }
        wrap.add(chips).left();
        triggerParamsTable.add(wrap).left().padBottom(6f).row();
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
                    Draw.color(0.08f, 0.08f, 0.08f, 0.55f * parentAlpha);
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
        row.add("@watcher.dialog.items", Styles.smallLabel).color(Color.lightGray).width(68f).left();
        int shown = Math.min(5, selected.size);
        for(int i = 0; i < shown; i++){
            Item si = selected.get(i);
            if(si.uiIcon != null && si.uiIcon.found()){
                row.image(si.uiIcon).scaling(Scaling.fit).size(20f).padRight(3f);
            }
        }
        if(shown > 0) row.add("").width(3f);
        String label = selected.isEmpty() ? tr("watcher.dialog.chooseitems", "Choose items...") : WatcherRule.displayItemNames(editing.targetName);
        row.add(createChamferButton(label + (pickerOpen ? " \u25B4" : " \u25BE"), Pal.accent, () -> pickerOpen, () -> {
            pickerOpen = !pickerOpen;
            rebuildTriggerParams(w);
        })).height(28f).padRight(6f);
        if(selected.size > 1 && editing.compareOp != CompareOp.always){
            addMatchModeButtons(row);
        }
        triggerParamsTable.add(row).left().padBottom(6f).row();

        if(pickerOpen && content != null){
            Table tray = createPickerTray();
            Table bar = new Table();
            bar.left();
            bar.add(createChamferButton(tr("watcher.dialog.selectall", "Select All"), Color.sky, null, () -> {
                StringBuilder sb = new StringBuilder();
                Seq<Item> items = content.items();
                for(int i = 0; i < items.size; i++){
                    Item it = items.get(i);
                    if(it == null || it.uiIcon == null || !it.uiIcon.found()) continue;
                    if(sb.length() > 0) sb.append(',');
                    sb.append(it.name);
                }
                editing.targetName = sb.toString();
                maybeUpdateAutoName();
                rebuildTriggerParams(w);
            })).height(24f).padRight(6f);
            bar.add(createChamferButton(tr("watcher.dialog.clear", "Clear"), Color.lightGray, null, () -> {
                Seq<Item> cur = WatcherRules.findItems(editing.targetName);
                editing.targetName = !cur.isEmpty() ? cur.first().name : "silicon";
                maybeUpdateAutoName();
                rebuildTriggerParams(w);
            })).height(24f);
            tray.add(bar).left().padBottom(6f).row();

            Table grid = new Table();
            grid.left();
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
            tray.add(grid).left();
            triggerParamsTable.add(tray).left().padBottom(8f).row();
        }
    }

    private void addMatchModeButtons(Table row){
        row.add(createChamferButton(tr("watcher.dialog.match.any", "Any (OR)"), Pal.accent, () -> !editing.matchAll, () -> editing.matchAll = false))
            .height(25f).padRight(4f);
        row.add(createChamferButton(tr("watcher.dialog.match.all", "All (AND)"), Pal.accent, () -> editing.matchAll, () -> editing.matchAll = true))
            .height(25f).padRight(4f);
    }

    private void addUnitPickerRow(float w){
        Seq<UnitType> selected = WatcherRules.findUnitTypes(editing.targetName);
        Table row = new Table();
        row.left();
        row.add("@watcher.dialog.units", Styles.smallLabel).color(Color.lightGray).width(68f).left();
        int shown = Math.min(5, selected.size);
        for(int i = 0; i < shown; i++){
            UnitType su = selected.get(i);
            if(su.uiIcon != null && su.uiIcon.found()){
                row.image(su.uiIcon).scaling(Scaling.fit).size(20f).padRight(3f);
            }
        }
        if(shown > 0) row.add("").width(3f);
        String label = selected.isEmpty() ? tr("watcher.dialog.anyunit", "Any Unit") : WatcherRule.displayUnitNames(editing.targetName);
        row.add(createChamferButton(label + (pickerOpen ? " \u25B4" : " \u25BE"), Pal.accent, () -> pickerOpen, () -> {
            pickerOpen = !pickerOpen;
            rebuildTriggerParams(w);
        })).height(28f).padRight(6f);
        if(selected.size > 1 && editing.compareOp != CompareOp.always){
            addMatchModeButtons(row);
        }
        triggerParamsTable.add(row).left().padBottom(6f).row();

        if(pickerOpen && content != null){
            Table tray = createPickerTray();
            Table bar = new Table();
            bar.left();
            bar.add(createChamferButton(tr("watcher.dialog.selectall", "Select All"), Color.sky, null, () -> {
                StringBuilder sb = new StringBuilder();
                Seq<UnitType> units = content.units();
                for(int i = 0; i < units.size; i++){
                    UnitType u = units.get(i);
                    if(u == null || u.hidden || u.uiIcon == null || !u.uiIcon.found()) continue;
                    if(sb.length() > 0) sb.append(',');
                    sb.append(u.name);
                }
                editing.targetName = sb.toString();
                maybeUpdateAutoName();
                rebuildTriggerParams(w);
            })).height(24f).padRight(6f);
            bar.add(createChamferButton(tr("watcher.dialog.clear", "Clear"), Color.lightGray, null, () -> {
                editing.targetName = "";
                maybeUpdateAutoName();
                rebuildTriggerParams(w);
            })).height(24f);
            tray.add(bar).left().padBottom(6f).row();

            Table grid = new Table();
            grid.left();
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
            tray.add(grid).left();
            triggerParamsTable.add(tray).left().padBottom(8f).row();
        }
    }

    private void addBlockPickerRow(float w){
        Seq<Block> selected = WatcherRules.findBlocks(editing.targetName);
        Table row = new Table();
        row.left();
        row.add("@watcher.dialog.blocks", Styles.smallLabel).color(Color.lightGray).width(68f).left();
        int shown = Math.min(5, selected.size);
        for(int i = 0; i < shown; i++){
            Block sb = selected.get(i);
            if(sb.uiIcon != null && sb.uiIcon.found()){
                row.image(sb.uiIcon).scaling(Scaling.fit).size(20f).padRight(3f);
            }
        }
        if(shown > 0) row.add("").width(3f);
        String label = selected.isEmpty() ? tr("watcher.dialog.anyblock", "Any Block") : WatcherRule.displayBlockNames(editing.targetName);
        row.add(createChamferButton(label + (pickerOpen ? " \u25B4" : " \u25BE"), Pal.accent, () -> pickerOpen, () -> {
            pickerOpen = !pickerOpen;
            rebuildTriggerParams(w);
        })).height(28f).padRight(6f);
        triggerParamsTable.add(row).left().padBottom(6f).row();

        if(pickerOpen && content != null){
            Table tray = createPickerTray();
            Table bar = new Table();
            bar.left();
            bar.add(createChamferButton(tr("watcher.dialog.blocks.volatile", "Volatile"), Pal.remove, null, () -> {
                editing.targetName = WatcherRules.defaultVolatileBlockNames();
                maybeUpdateAutoName();
                rebuildTriggerParams(w);
            })).height(24f).padRight(5f);
            bar.add(createChamferButton(tr("watcher.dialog.blocks.critical", "Critical"), Pal.accent, null, () -> {
                editing.targetName = WatcherRules.defaultCriticalBlockNames();
                maybeUpdateAutoName();
                rebuildTriggerParams(w);
            })).height(24f).padRight(5f);
            bar.add(createChamferButton(tr("watcher.dialog.selectall", "Select All"), Color.sky, null, () -> {
                StringBuilder sb = new StringBuilder();
                Seq<Block> blocks = content.blocks();
                for(int i = 0; i < blocks.size; i++){
                    Block b = blocks.get(i);
                    if(!isSelectableBlockForLowHp(b)) continue;
                    if(sb.length() > 0) sb.append(',');
                    sb.append(b.name);
                }
                editing.targetName = sb.toString();
                maybeUpdateAutoName();
                rebuildTriggerParams(w);
            })).height(24f).padRight(5f);
            bar.add(createChamferButton(tr("watcher.dialog.clear", "Clear"), Color.lightGray, null, () -> {
                editing.targetName = "";
                maybeUpdateAutoName();
                rebuildTriggerParams(w);
            })).height(24f);
            tray.add(bar).left().padBottom(6f).row();

            Table grid = new Table();
            grid.left();
            Seq<Block> blocks = content.blocks();
            int perRow = 10;
            int col = 0;
            for(int i = 0; i < blocks.size; i++){
                Block b = blocks.get(i);
                if(!isSelectableBlockForLowHp(b)) continue;
                Table tile = createSelectableIconTile(b.uiIcon, b.localizedName,
                    () -> WatcherRules.findBlocks(editing.targetName).contains(b, true),
                    () -> {
                        Seq<Block> cur = WatcherRules.findBlocks(editing.targetName);
                        if(cur.contains(b, true)){
                            cur.remove(b, true);
                        }else{
                            cur.add(b);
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
            ScrollPane blockScroll = new ScrollPane(grid, Styles.noBarPane);
            blockScroll.setScrollingDisabled(true, false);
            blockScroll.setFadeScrollBars(false);
            tray.add(blockScroll).maxHeight(210f).left();
            triggerParamsTable.add(tray).left().padBottom(8f).row();
        }
    }

    private static boolean isSelectableBlockForLowHp(@Nullable Block b){
        if(b == null || !b.hasBuilding() || b.uiIcon == null || !b.uiIcon.found()) return false;
        if(b.buildVisibility == mindustry.world.meta.BuildVisibility.hidden
            || b.buildVisibility == mindustry.world.meta.BuildVisibility.sandboxOnly
            || b.buildVisibility == mindustry.world.meta.BuildVisibility.editorOnly) return false;
        return b.isPlaceable() || b instanceof mindustry.world.blocks.storage.CoreBlock;
    }

    private Table createPickerTray(){
        Table tray = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Scl.scl(5f);
                Draw.color(0.02f, 0.02f, 0.02f, 0.92f * parentAlpha);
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
        chips.add("@watcher.dialog.online", Styles.smallLabel).color(Color.lightGray).width(68f).left();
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
        condRow.add("@watcher.dialog.condition", Styles.smallLabel).color(Color.lightGray).width(68f).left();
        boolean allowAlways = editing.triggerType.supportsAlways();
        for(CompareOp op : CompareOp.values()){
            if(op == CompareOp.always && !allowAlways) continue;
            Color accent = op == CompareOp.always ? Color.valueOf("6ee7b7") : Pal.accent;
            condRow.add(createChamferButton(op.localizedSymbol(), accent, () -> editing.compareOp == op, () -> {
                if(editing.compareOp == op) return;
                editing.compareOp = op;
                if(op == CompareOp.always){
                    editing.actionNotify = true;
                    editing.notifySeverity = Severity.info;
                }else if(!userEditedRelief){
                    editing.reliefValue = WatcherRules.suggestReliefValue(editing.triggerType, op, editing.triggerValue);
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
                    editing.reliefValue = WatcherRules.suggestReliefValue(editing.triggerType, editing.compareOp, v);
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
        bar.add(createChamferButton(arrow + " " + tr("watcher.dialog.advanced", "Advanced"), Color.lightGray, () -> advancedOpen, () -> {
            advancedOpen = !advancedOpen;
            rebuildTriggerParams(w);
        })).height(24f).padRight(10f);

        String autoNote = isReactor
            ? Core.bundle.format("watcher.dialog.autoreset.reactor", Strings.autoFixed(editing.reliefValue, 0), Strings.autoFixed(editing.secondaryRelief, 0))
            : Core.bundle.format("watcher.dialog.autoreset", Strings.autoFixed(editing.reliefValue, 1));
        bar.add("[lightgray]" + autoNote + "[]", Styles.smallLabel).left();
        triggerParamsTable.add(bar).left().padBottom(advancedOpen ? 6f : 2f).row();

        if(advancedOpen){
            Table adv = new Table();
            adv.left().marginLeft(12f);
            if(isReactor){
                adv.add("@watcher.dialog.cryorelief", Styles.smallLabel).color(Color.lightGray).padRight(6f);
                reliefValField = addNumField(adv, editing.reliefValue, v -> {
                    editing.reliefValue = v;
                    userEditedRelief = true;
                });
                adv.add("@watcher.dialog.heatrelief", Styles.smallLabel).padLeft(14f).padRight(6f);
                secondaryReliefField = addNumField(adv, editing.secondaryRelief, v -> {
                    editing.secondaryRelief = v;
                    userEditedRelief = true;
                });
                adv.add(createChamferButton(tr("watcher.dialog.auto", "Auto"), Color.lightGray, null, () -> {
                    userEditedRelief = false;
                    editing.reliefValue = Math.min(100f, editing.triggerValue + 10f);
                    editing.secondaryRelief = Math.max(0f, editing.secondaryValue - 10f);
                    rebuildTriggerParams(w);
                })).height(25f).padLeft(8f);
            }else{
                adv.add("@watcher.dialog.relief", Styles.smallLabel).color(Color.lightGray).padRight(6f);
                reliefValField = addNumField(adv, editing.reliefValue, v -> {
                    editing.reliefValue = v;
                    userEditedRelief = true;
                });
                adv.add(createChamferButton(tr("watcher.dialog.auto", "Auto"), Color.lightGray, null, () -> {
                    userEditedRelief = false;
                    if(editing.triggerType == TriggerType.blockLowHp){
                        editing.reliefValue = Math.min(100f, editing.triggerValue + 15f);
                    }else{
                        editing.reliefValue = WatcherRules.suggestReliefValue(editing.triggerType, editing.compareOp, editing.triggerValue);
                    }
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

    private static float syncNumField(@Nullable TextField field, float current){
        if(field == null) return current;
        String text = field.getText();
        if(text == null || text.equals(Strings.autoFixed(current, 1))) return current;
        return Strings.parseFloat(text, current);
    }

    private void syncFieldsToRule(){
        if(nameField != null && userEditedName) editing.name = nameField.getText().trim();
        if(chatMsgField != null) editing.chatMessage = chatMsgField.getText().trim();
        if(targetField != null) editing.targetName = targetField.getText().trim();
        editing.triggerValue = syncNumField(triggerValField, editing.triggerValue);
        editing.reliefValue = syncNumField(reliefValField, editing.reliefValue);
        editing.secondaryValue = syncNumField(secondaryValField, editing.secondaryValue);
        editing.secondaryRelief = syncNumField(secondaryReliefField, editing.secondaryRelief);
    }
}
