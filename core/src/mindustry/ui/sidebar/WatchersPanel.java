package mindustry.ui.sidebar;

import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.scene.*;
import arc.scene.event.*;
import arc.scene.style.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.core.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.ui.*;
import mindustry.ui.dialogs.*;
import mindustry.watcher.*;

import static mindustry.Vars.*;

/**
 * Pure Watcher management panel for the Watchers sidebar tab.
 * Organizes rules into collapsible {@link WatcherGroup} sections with non-destructive master ON/OFF switches
 * and custom group management. Never mixes live notification feed entries into this tab.
 */
public final class WatchersPanel{
    private final SidebarAlerts alerts;
    private final Runnable onRulesMutated;

    private Table listTable;
    private ScrollPane scrollPane;
    private int lastRulesVersion = -1;
    private int lastTriggerHash = -1;

    public WatchersPanel(SidebarAlerts alerts, Runnable onRulesMutated){
        this.alerts = alerts;
        this.onRulesMutated = onRulesMutated;
    }

    public Table build(arc.func.Cons<ScrollPane> scrollFocusGuard, arc.func.Func<ScrollPane, Table> jumpBottomFactory){
        Table page = new Table();
        page.top().left();

        listTable = new Table();
        listTable.top().left().margin(SidebarTheme.HEADER_HEIGHT + 4f, 6f, 6f, 6f);

        scrollPane = new ScrollPane(listTable, Styles.noBarPane);
        scrollPane.setScrollingDisabled(true, false);
        scrollPane.setFadeScrollBars(true);
        if(scrollFocusGuard != null) scrollFocusGuard.get(scrollPane);

        Table jump = jumpBottomFactory != null ? jumpBottomFactory.get(scrollPane) : new Table();
        page.stack(scrollPane, jump).width(SidebarTheme.DRAWER_WIDTH).growY().top().left().row();

        Table bottomBar = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                Draw.color(0f, 0f, 0f, 0.28f * parentAlpha);
                SidebarTheme.fillBottomRightChamferedRect(x, y, width, height, Scl.scl(12f - SidebarTheme.FRAME_BORDER));
                Draw.color(1f, 1f, 1f, 0.16f * parentAlpha);
                Fill.crect(x, y + height - Scl.scl(1f), width, Scl.scl(1f));
                Draw.reset();
            }
        };
        bottomBar.left().margin(4f, 8f, 4f, 10f);

        Table addBtn = WatcherRuleDialog.createChamferButton(arc.Core.bundle.get("sidebar.watchers.add", "+ Watcher"), Pal.accent, null, () -> {
            new WatcherRuleDialog(alerts.rules, alerts, null, () -> {
                invalidate();
                onRulesMutated.run();
            }).show();
        });
        bottomBar.add(addBtn).height(26f).padRight(5f).left();

        Table grpBtn = WatcherRuleDialog.createChamferButton(arc.Core.bundle.get("sidebar.watchers.addgroup", "+ Group"), Color.lightGray, null, this::showCreateGroupDialog);
        bottomBar.add(grpBtn).height(26f).left();

        bottomBar.label(() -> {
            int armed = alerts.rules.enabledCount();
            int active = alerts.rules.triggeredCount();
            return "[lightgray]" + arc.Core.bundle.format("sidebar.watchers.armed", armed)
                + (active > 0 ? " \u00B7 [accent]" + arc.Core.bundle.format("sidebar.watchers.active", active) + "[]" : "[]");
        }).style(Styles.smallLabel).right().growX().get().setAlignment(Align.right);

        page.add(bottomBar).width(SidebarTheme.DRAWER_WIDTH).height(36f).left();
        return page;
    }

    public void invalidate(){
        lastRulesVersion = -1;
        lastTriggerHash = -1;
    }

    public void snapVisualScroll(){
        if(scrollPane != null){
            scrollPane.layout();
            scrollPane.updateVisualScroll();
        }
    }

    private int computeTriggerHash(){
        Seq<WatcherRules.WatcherRule> allRules = alerts.rules.rules;
        int h = 1;
        for(int i = 0, n = allRules.size; i < n; i++){
            WatcherRules.WatcherRule r = allRules.get(i);
            h = 31 * h + (r.triggered ? 1 : 0);
        }
        return h;
    }

    public void sync(){
        alerts.rules.ensureLoaded();
        int rVer = alerts.rules.version();
        int tHash = computeTriggerHash();
        if((lastRulesVersion == rVer && lastTriggerHash == tHash) || listTable == null) return;
        lastRulesVersion = rVer;
        lastTriggerHash = tHash;

        float prevScrollY = scrollPane != null ? scrollPane.getScrollY() : 0f;
        listTable.clearChildren();

        Seq<WatcherGroup> groups = alerts.rules.groups;
        Seq<WatcherRules.WatcherRule> allRules = alerts.rules.rules;
        float rowW = SidebarTheme.DRAWER_WIDTH - 16f;
        boolean firstSection = true;

        // Render Custom + user-created groups first, then Built-in, then System at bottom
        Seq<WatcherGroup> ordered = buildDisplayGroupOrder(groups);
        for(int gi = 0; gi < ordered.size; gi++){
            WatcherGroup group = ordered.get(gi);
            Seq<WatcherRules.WatcherRule> members = collectRulesInGroup(allRules, group.id);
            // Hide empty built-in Custom group only if user hasn't created custom rules? No — keep Custom visible if it has rules, always show user-created groups, Built-in, and System.
            if(WatcherGroup.ID_CUSTOM.equals(group.id) && members.isEmpty()) continue;
            if(WatcherGroup.ID_SYSTEM.equals(group.id) && members.isEmpty()) continue;

            int armedInGroup = 0;
            for(int i = 0; i < members.size; i++){
                if(members.get(i).enabled) armedInGroup++;
            }

            Table header = buildGroupHeader(group, armedInGroup, members.size);
            listTable.add(header).width(rowW).left().padTop(firstSection ? 2f : 7f).padBottom(3f).row();
            firstSection = false;

            if(!group.collapsed){
                if(members.isEmpty()){
                    listTable.add("[gray]" + arc.Core.bundle.get("sidebar.watchers.group.empty", "No watchers in this group yet.") + "[]", Styles.smallLabel).left().padLeft(10f).padBottom(4f).row();
                }else{
                    for(int i = 0; i < members.size; i++){
                        WatcherRules.WatcherRule r = members.get(i);
                        listTable.add(buildRuleCard(r, group.enabled))
                            .width(rowW).left().padBottom(r.triggerType.isSystemOnly() ? 3f : 4f).row();
                    }
                }
            }
        }

        if(scrollPane != null && prevScrollY > 0.5f){
            scrollPane.layout();
            scrollPane.setScrollYForce(prevScrollY);
            scrollPane.updateVisualScroll();
        }
    }

    private static Seq<WatcherGroup> buildDisplayGroupOrder(Seq<WatcherGroup> groups){
        Seq<WatcherGroup> out = new Seq<>(groups.size);
        WatcherGroup custom = WatcherGroup.findById(groups, WatcherGroup.ID_CUSTOM);
        WatcherGroup builtin = WatcherGroup.findById(groups, WatcherGroup.ID_BUILTIN);
        WatcherGroup system = WatcherGroup.findById(groups, WatcherGroup.ID_SYSTEM);

        if(custom != null) out.add(custom);
        for(int i = 0; i < groups.size; i++){
            WatcherGroup g = groups.get(i);
            if(g != null && !g.builtInGroup){
                out.add(g);
            }
        }
        if(builtin != null) out.add(builtin);
        if(system != null) out.add(system);
        return out;
    }

    private static Seq<WatcherRules.WatcherRule> collectRulesInGroup(Seq<WatcherRules.WatcherRule> allRules, String groupId){
        Seq<WatcherRules.WatcherRule> out = new Seq<>();
        for(int i = 0; i < allRules.size; i++){
            WatcherRules.WatcherRule r = allRules.get(i);
            if(groupId.equals(r.resolveGroupId())){
                out.add(r);
            }
        }
        return out;
    }

    private Table buildGroupHeader(WatcherGroup group, int armedCount, int totalCount){
        final Element[] switchRef = new Element[1];
        final ImageButton[] actionBtnRefs = new ImageButton[2];
        boolean isSystem = WatcherGroup.ID_SYSTEM.equals(group.id);
        boolean isBuiltin = WatcherGroup.ID_BUILTIN.equals(group.id);

        Table header = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                boolean onCtrl = WatcherRuleDialog.isChamferButtonHot(switchRef[0])
                    || (actionBtnRefs[0] != null && actionBtnRefs[0].hasMouse())
                    || (actionBtnRefs[1] != null && actionBtnRefs[1].hasMouse());
                if(hasMouse() && !onCtrl){
                    Draw.color(1f, 1f, 1f, 0.06f * parentAlpha);
                    Fill.crect(x, y, width, height);
                    Draw.reset();
                }
                Draw.color(group.enabled ? Color.white : Color.gray, (group.enabled ? 0.14f : 0.08f) * parentAlpha);
                Fill.crect(x, y, width, Scl.scl(1f));
                Draw.reset();
            }
        };
        header.touchable = Touchable.enabled;
        header.left().margin(3f, 4f, 4f, 4f);

        String arrow = group.collapsed ? "\u25B8" : "\u25BE";
        String titleColor = !group.enabled ? "[gray]" : (isBuiltin || isSystem ? "[lightgray]" : "[accent]");
        String countText = totalCount > 0 ? (" [gray](" + armedCount + "/" + totalCount + ")[]") : " [gray](0)[]";
        Label titleLbl = header.add(titleColor + arrow + " " + group.localizedName() + "[]" + countText, Styles.smallOutlineLabel)
            .left().ellipsis(true).growX().minWidth(0f).get();
        titleLbl.touchable = Touchable.disabled;

        if(!group.builtInGroup){
            ImageButton.ImageButtonStyle iconStyle = new ImageButton.ImageButtonStyle();
            iconStyle.imageUpColor = Color.lightGray;
            iconStyle.imageOverColor = Color.white;
            iconStyle.imageDownColor = Pal.accent;

            ImageButton.ImageButtonStyle editStyle = new ImageButton.ImageButtonStyle(iconStyle);
            editStyle.imageUp = Icon.pencilSmall;
            ImageButton renameBtn = new ImageButton(editStyle);
            renameBtn.resizeImage(13f);
            renameBtn.clicked(() -> showRenameGroupDialog(group));
            renameBtn.addListener(new Tooltip(t -> t.label(() -> arc.Core.bundle.get("sidebar.watchers.group.rename", "Rename group")).style(Styles.outlineLabel)));
            actionBtnRefs[0] = renameBtn;
            header.add(renameBtn).size(20f).padLeft(3f);

            ImageButton.ImageButtonStyle delStyle = new ImageButton.ImageButtonStyle(iconStyle);
            delStyle.imageUp = Icon.trashSmall;
            delStyle.imageOverColor = Color.scarlet;
            ImageButton delBtn = new ImageButton(delStyle);
            delBtn.resizeImage(13f);
            delBtn.clicked(() -> {
                if(ui != null){
                    ui.showConfirm(
                        arc.Core.bundle.get("sidebar.watchers.group.delete", "Delete Group"),
                        arc.Core.bundle.format("sidebar.watchers.group.deleteconfirm", group.localizedName()),
                        () -> {
                            alerts.rules.deleteCustomGroup(group.id, alerts);
                            invalidate();
                            onRulesMutated.run();
                        }
                    );
                }else{
                    alerts.rules.deleteCustomGroup(group.id, alerts);
                    invalidate();
                    onRulesMutated.run();
                }
            });
            delBtn.addListener(new Tooltip(t -> t.label(() -> arc.Core.bundle.get("sidebar.watchers.group.delete", "Delete group")).style(Styles.outlineLabel)));
            actionBtnRefs[1] = delBtn;
            header.add(delBtn).size(20f).padLeft(2f);
        }

        Table groupSwitch = WatcherRuleDialog.createChamferButton(
            () -> group.enabled ? arc.Core.bundle.get("sidebar.watchers.on", "ON") : arc.Core.bundle.get("sidebar.watchers.off", "OFF"),
            SidebarTheme.ON_GREEN_COLOR,
            () -> group.enabled,
            () -> {
                alerts.rules.setGroupEnabled(group.id, !group.enabled, alerts);
                invalidate();
                onRulesMutated.run();
            }
        );
        groupSwitch.addListener(new Tooltip(t -> t.label(() ->
            group.enabled
                ? arc.Core.bundle.format("sidebar.watchers.group.mute", group.localizedName())
                : arc.Core.bundle.format("sidebar.watchers.group.unmute", group.localizedName())
        ).style(Styles.outlineLabel)));
        switchRef[0] = groupSwitch;
        header.add(groupSwitch).height(21f).minWidth(40f).padLeft(6f).right();

        header.addListener(new ClickListener(){
            @Override
            public void clicked(InputEvent event, float x, float y){
                if(event.targetActor != null){
                    if(switchRef[0] != null && event.targetActor.isDescendantOf(switchRef[0])) return;
                    if(actionBtnRefs[0] != null && event.targetActor.isDescendantOf(actionBtnRefs[0])) return;
                    if(actionBtnRefs[1] != null && event.targetActor.isDescendantOf(actionBtnRefs[1])) return;
                }
                if(Sounds.uiButton != null) Sounds.uiButton.play();
                alerts.rules.setGroupCollapsed(group.id, !group.collapsed);
                invalidate();
            }
        });
        return header;
    }

    private Table buildRuleCard(WatcherRules.WatcherRule rule, boolean groupEnabled){
        final ClickListener[] clickRef = new ClickListener[1];
        final Element[] btnRefs = new Element[1];
        boolean systemOnly = rule.triggerType.isSystemOnly();
        boolean isTracker = rule.isAlwaysTracker();
        boolean effectiveOn = groupEnabled && rule.enabled;
        boolean isActive = !isTracker && effectiveOn && rule.triggered && !rule.triggerType.discreteEvent;
        Color ruleCol = rule.resolveNotifColor();
        Color stripeCol = !effectiveOn ? Color.gray : (isTracker ? ruleCol : (isActive ? ruleCol : SidebarTheme.ON_GREEN_COLOR));

        Table card = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Scl.scl(5f);
                ClickListener cl = clickRef[0];
                boolean onBtn = WatcherRuleDialog.isChamferButtonHot(btnRefs[0]);
                boolean hovered = !systemOnly && cl != null && cl.isOver() && !onBtn;
                boolean pressed = !systemOnly && cl != null && cl.isPressed() && !onBtn;

                if(pressed){
                    Draw.color(Tmp.c1.set(stripeCol).lerp(Color.white, 0.25f), 0.26f * parentAlpha);
                }else if(hovered){
                    Draw.color(0.14f, 0.17f, 0.23f, 0.92f * parentAlpha);
                }else{
                    Draw.color(0.03f, 0.035f, 0.05f, (effectiveOn ? 0.82f : 0.44f) * parentAlpha);
                }
                SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                Draw.color(stripeCol, (effectiveOn ? 0.95f : 0.35f) * parentAlpha);
                Fill.crect(x, y + cut * 0.5f, Scl.scl(3f), Math.max(0f, height - cut));
                Draw.color(pressed ? Color.white : (hovered ? Tmp.c2.set(stripeCol).lerp(Color.white, 0.35f) : stripeCol),
                    (isActive ? 0.95f : (effectiveOn ? 0.45f : 0.18f)) * parentAlpha);
                SidebarTheme.strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.5f));
                Draw.reset();
            }
        };
        card.touchable = Touchable.enabled;
        card.left().margin(systemOnly ? 4f : 6f, 8f, systemOnly ? 4f : 6f, 10f);

        if(!systemOnly){
            TextureRegion sprite = rule.resolveSpriteIcon();
            if(sprite != null && sprite.found()){
                card.add(SidebarTheme.createFittedIconElement(sprite, null, new Color(1f, 1f, 1f, effectiveOn ? 1f : 0.40f), 18f)).size(20f).padRight(8f);
            }else{
                Drawable fallback = resolveRuleFallbackIcon(rule.triggerType);
                Color tint = !effectiveOn ? Color.gray : (isActive ? ruleCol : Color.lightGray);
                card.add(SidebarTheme.createFittedIconElement(null, fallback, tint, 17f)).size(20f).padRight(8f);
            }
        }

        Table textCol = new Table();
        textCol.left();
        String baseName = rule.localizedDisplayName();
        boolean overridden = !systemOnly && rule.enabled != rule.defaultEnabled;
        String onText = arc.Core.bundle.get("sidebar.watchers.on", "ON");
        String offText = arc.Core.bundle.get("sidebar.watchers.off", "OFF");
        String overrideTag = overridden ? (" [lightgray](" + arc.Core.bundle.format("sidebar.watchers.def", rule.defaultEnabled ? onText : offText) + ")[]") : "";
        String mutedTag = (!groupEnabled && rule.enabled) ? (" [gray](" + arc.Core.bundle.get("sidebar.watchers.muted", "muted") + ")[]") : "";
        String nameLabel = (effectiveOn ? "" : "[gray]") + baseName
            + (rule.sessionOnly ? (" [lightgray](" + arc.Core.bundle.get("sidebar.watchers.session", "session") + ")[]") : "")
            + overrideTag
            + mutedTag
            + (effectiveOn && isTracker
                ? " [#" + ruleCol + "]" + arc.Core.bundle.get("sidebar.watchers.live", "LIVE") + "[]"
                : (isActive ? " [#" + ruleCol + "]" + arc.Core.bundle.get("sidebar.watchers.activebadge", "ACTIVE") + "[]" : ""));
        textCol.add(nameLabel, systemOnly ? Styles.smallLabel : Styles.smallOutlineLabel).left().ellipsis(true).growX().minWidth(0f).row();
        if(!systemOnly){
            textCol.add((effectiveOn ? "[lightgray]" : "[gray]") + rule.conditionSummaryText() + "[]", Styles.smallLabel)
                .left().ellipsis(true).growX().minWidth(0f);
        }
        card.add(textCol).growX().minWidth(0f).left();

        Color toggleAccent = overridden ? Pal.accent : (groupEnabled ? SidebarTheme.ON_GREEN_COLOR : Color.gray);
        Table toggleBtn = WatcherRuleDialog.createChamferButton(
            () -> (rule.enabled ? arc.Core.bundle.get("sidebar.watchers.on", "ON") : arc.Core.bundle.get("sidebar.watchers.off", "OFF"))
                + (!systemOnly && rule.enabled != rule.defaultEnabled ? "*" : ""),
            toggleAccent,
            () -> rule.enabled || (!systemOnly && rule.enabled != rule.defaultEnabled),
            () -> {
                alerts.rules.setRuleEnabled(rule, !rule.enabled, alerts);
                if(systemOnly){
                    rule.defaultEnabled = rule.enabled;
                    alerts.rules.save();
                }
                invalidate();
                onRulesMutated.run();
            }
        );
        toggleBtn.addListener(new Tooltip(t -> t.label(() -> systemOnly
            ? arc.Core.bundle.get("sidebar.watchers.togglesystem", "Toggle system watcher")
            : arc.Core.bundle.format("sidebar.watchers.thismatchonly", rule.defaultEnabled ? onText : offText)
        ).style(Styles.outlineLabel)));
        btnRefs[0] = toggleBtn;
        card.add(toggleBtn).height(systemOnly ? 22f : 24f).minWidth(46f).padLeft(6f).right();

        if(!systemOnly){
            ClickListener click = new ClickListener(){
                @Override
                public void clicked(InputEvent event, float x, float y){
                    if(btnRefs[0] != null && event.targetActor != null && event.targetActor.isDescendantOf(btnRefs[0])){
                        return;
                    }
                    if(Sounds.uiButton != null) Sounds.uiButton.play();
                    new WatcherRuleDialog(alerts.rules, alerts, rule, () -> {
                        invalidate();
                        onRulesMutated.run();
                    }).show();
                }
            };
            clickRef[0] = click;
            card.addListener(click);
        }
        return card;
    }

    private void showCreateGroupDialog(){
        if(ui == null) return;
        ui.showTextInput(
            arc.Core.bundle.get("sidebar.watchers.group.new", "New Watcher Group"),
            arc.Core.bundle.get("sidebar.watchers.group.nameprompt", "Group name:"),
            24, "", false, text -> {
                String trimmed = text != null ? text.trim() : "";
                if(trimmed.isEmpty()) return;
                alerts.rules.createCustomGroup(trimmed);
                invalidate();
                onRulesMutated.run();
            }
        );
    }

    private void showRenameGroupDialog(WatcherGroup group){
        if(ui == null) return;
        ui.showTextInput(
            arc.Core.bundle.get("sidebar.watchers.group.rename", "Rename Group"),
            arc.Core.bundle.get("sidebar.watchers.group.nameprompt", "Group name:"),
            24, group.name, false, text -> {
                String trimmed = text != null ? text.trim() : "";
                if(trimmed.isEmpty()) return;
                alerts.rules.renameCustomGroup(group.id, trimmed);
                invalidate();
                onRulesMutated.run();
            }
        );
    }

    public static Drawable resolveRuleFallbackIcon(WatcherRules.TriggerType tt){
        return switch(tt){
            case builtinCoreAttack -> Icon.home;
            case unitCount -> Icon.units;
            case builtinPowerDeficit, powerBatteryPct, powerNetRate, powerSatisfactionPct -> Icon.power;
            case builtinCoreItemEmpty, coreItemAmount, coreItemRate -> Icon.box;
            case builtinReactorExplosion, reactorDanger, explosiveHazard, mpDangerousReactor, builtinEffectDedupEmergency -> Icon.warning;
            case builtinBlocksDestroyed, blockLowHp, mpMassDeconstruct -> Icon.defense;
            case mpMaliciousProcessor -> Icon.terminal;
            case builtinPlayerPing -> SidebarTheme.PING_DIAMOND_ICON;
            case builtinServerOverlayBlocked -> Icon.eyeOff;
            case chatKeyword -> Icon.chat;
            case waveReached, waveTimer -> Icon.play;
            case mpWatchedPlayer, mpSuspiciousTamper -> Icon.eye;
        };
    }
}
