package mindustry.ui.sidebar;

import arc.func.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.scene.event.*;
import arc.scene.style.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.core.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.type.*;
import mindustry.ui.*;

import static mindustry.Vars.*;

/**
 * Stateless, single-source-of-truth alert row renderer shared by expanded Chat and the Collapsed HUD.
 *
 * Spacing invariants:
 * <ul>
 *   <li>Live constant numeric trackers ({@code entry.equalWidthIcons == true}) render in an equal-width column grid.</li>
 *   <li>Discrete icon rows such as Core Item Empty ({@code entry.equalWidthIcons == false}) render in a compact
 *       natural left-aligned flow with tight icon spacing (never stretched across empty width).</li>
 * </ul>
 */
public final class AlertRowView{
    private static final GlyphLayout measureLayout = new GlyphLayout();

    private AlertRowView(){}

    public static Touchable collapsedAlertTouchable(boolean hasLocation){
        return hasLocation ? Touchable.enabled : Touchable.disabled;
    }

    public static boolean usesSpriteAlertIcon(@Nullable SidebarAlerts.AlertEntry entry){
        if(entry == null || entry.icon == null || !entry.icon.found()) return false;
        return switch(entry.kind){
            case coreAttack, coreItemEmpty, reactorExplosion, blocksDestroyed, customWatcher -> true;
            default -> false;
        };
    }

    public static @Nullable Drawable resolveAlertFallbackIcon(@Nullable SidebarAlerts.AlertEntry entry){
        if(entry == null) return Icon.warning;
        return switch(entry.kind){
            case coreAttack -> Icon.home;
            case powerDeficit -> Icon.power;
            case coreItemEmpty -> Icon.box;
            case reactorExplosion -> Icon.warning;
            case blocksDestroyed -> Icon.defense;
            case serverOverlayBlocked -> Icon.eyeOff;
            case gameOver -> entry.severity == SidebarAlerts.Severity.info ? Icon.star : Icon.cancel;
            case playerPing -> SidebarTheme.PING_DIAMOND_ICON;
            case effectDedupEmergency -> Icon.warning;
            case customWatcher -> Icon.eye;
        };
    }

    /** Computes the number of equal-width columns that fit inside {@code availWidthPx}. */
    public static int computeEqualGridColumns(int itemCount, float maxItemWidthPx, float availWidthPx){
        if(itemCount <= 1) return 1;
        int fit = Math.max(1, (int)Math.floor(availWidthPx / Math.max(1f, maxItemWidthPx)));
        return Math.min(itemCount, fit);
    }

    public static Color resolveAlertTitleColor(@Nullable SidebarAlerts.AlertEntry entry, Color sevColor){
        if(entry != null && entry.kind == SidebarAlerts.AlertKind.playerPing){
            if(entry.iconTint != null){
                float lum = 0.299f * entry.iconTint.r + 0.587f * entry.iconTint.g + 0.114f * entry.iconTint.b;
                return lum < 0.25f ? new Color(entry.iconTint).lerp(Color.white, 0.35f) : entry.iconTint;
            }
            return Color.white;
        }
        return sevColor;
    }

    public static int countUnclosedColorTags(@Nullable String s){
        if(s == null || s.isEmpty()) return 0;
        int depth = 0;
        int len = s.length();
        for(int i = 0; i < len; i++){
            if(s.charAt(i) != '[') continue;
            if(i + 1 < len && s.charAt(i + 1) == '['){
                i++;
                continue;
            }
            int end = s.indexOf(']', i + 1);
            if(end == -1) break;
            if(end == i + 1){
                if(depth > 0) depth--;
            }else{
                depth++;
            }
            i = end;
        }
        return depth;
    }

    /**
     * Packs an alert title + " · "-separated detail pieces into lines so every complete piece
     * stays unbroken on a single line while overflowing cleanly onto extra rows when needed.
     */
    public static Seq<String> packAlertLines(String title, @Nullable String detail, String sevHex, float maxWidthPx, Floatf<String> measurer){
        Seq<String> lines = new Seq<>();
        int extraClose = countUnclosedColorTags(title);
        StringBuilder tb = new StringBuilder(title.length() + 16 + extraClose * 2);
        tb.append("[#").append(sevHex).append(']').append(title);
        for(int i = 0; i < extraClose; i++) tb.append("[]");
        tb.append("[]");
        String titleMarkup = tb.toString();

        Seq<String> pieces = new Seq<>();
        if(detail != null && !detail.isEmpty()){
            String[] split = detail.split(" \u00B7 ");
            for(String s : split){
                String trimmed = s.trim();
                if(!trimmed.isEmpty()) pieces.add(trimmed);
            }
        }
        if(pieces.isEmpty()){
            lines.add(titleMarkup);
            return lines;
        }

        StringBuilder oneLine = new StringBuilder(titleMarkup);
        for(int i = 0; i < pieces.size; i++){
            oneLine.append(" [gray]\u00B7[] [lightgray]").append(pieces.get(i)).append("[]");
        }
        String single = oneLine.toString();
        if(measurer.get(single) <= maxWidthPx){
            lines.add(single);
            return lines;
        }

        lines.add(titleMarkup);
        StringBuilder cur = new StringBuilder("[lightgray]").append(pieces.get(0)).append("[]");
        for(int i = 1; i < pieces.size; i++){
            String next = pieces.get(i);
            String candidate = cur + " [gray]\u00B7[] [lightgray]" + next + "[]";
            if(measurer.get(candidate) <= maxWidthPx){
                cur.append(" [gray]\u00B7[] [lightgray]").append(next).append("[]");
            }else{
                lines.add(cur.toString());
                cur.setLength(0);
                cur.append("[lightgray]").append(next).append("[]");
            }
        }
        lines.add(cur.toString());
        return lines;
    }

    public static void drawAlertFlashSweep(float x, float y, float w, float h, Color sevColor, float progress, float alpha){
        float t = Interp.pow2Out.apply(progress);
        float env = Mathf.sin(progress * Mathf.PI);
        if(env <= 0.005f || w <= 1f || h <= 1f) return;

        float bandW = w * 0.44f;
        float skew = Math.min(Scl.scl(12f), h * 0.35f);
        float cx = Mathf.lerp(x - bandW * 0.5f, x + w + bandW * 0.5f, t);
        Color sweepCol = Tmp.c1.set(sevColor).lerp(Color.white, 0.55f);

        float[] scales = {1.0f, 0.55f, 0.22f};
        float[] alphas = {0.10f, 0.16f, 0.24f};
        for(int i = 0; i < scales.length; i++){
            float hw = bandW * scales[i] * 0.5f;
            float lx = cx - hw;
            float rx = cx + hw;
            Draw.color(sweepCol, alphas[i] * env * alpha);
            Fill.quad(lx, y, rx, y, rx + skew, y + h, lx + skew, y + h);
        }
    }

    public static float measureSmallTextWidth(String markup, float fontScale){
        if(Styles.smallOutlineLabel == null || Styles.smallOutlineLabel.font == null) return markup.length() * 6f * fontScale;
        measureLayout.setText(Styles.smallOutlineLabel.font, markup);
        return measureLayout.width * fontScale;
    }

    /** Resolves the notification accent color for an alert entry (custom color > rule color > severity fallback). */
    public static Color resolveAlertAccentColor(@Nullable SidebarAlerts alerts, @Nullable SidebarAlerts.AlertEntry entry){
        if(entry == null) return SidebarTheme.INFO_ALERT_COLOR;
        if(entry.accentColor != null) return entry.accentColor;
        if(alerts != null && entry.ruleId != null){
            WatcherRules.WatcherRule rule = alerts.rules.findRuleById(entry.ruleId);
            if(rule != null) return rule.resolveNotifColor();
        }
        return SidebarTheme.alertSeverityColor(entry.severity);
    }

    /** Builds a Fade Ribbon alert row for either expanded Chat (interactive) or Collapsed HUD. */
    public static Table build(SidebarAlerts alerts, SidebarAlerts.AlertEntry entry, boolean interactive, float rowWidth){
        final ClickListener[] rowClickRef = new ClickListener[1];
        final ImageButton[] closeBtnRef = new ImageButton[1];
        boolean clickableLocation = entry.hasLocation;
        Color sevColor = resolveAlertAccentColor(alerts, entry);
        boolean hasChips = !entry.metricChips.isEmpty();
        boolean chipsHaveIcons = hasChips && entry.metricChips.contains(c -> c != null && c.icon != null && c.icon.found());
        boolean hasClose = interactive && !entry.persistentState;
        float wScale = entry.scale > 0.1f ? entry.scale : 1.0f;
        float availW = Math.max(80f, rowWidth - 14f - (chipsHaveIcons ? 0f : 22f * wScale) - (hasClose ? 22f : 0f) - 4f);

        Table row = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                long uiNow = alerts != null ? alerts.clock.uiNowMs() : Time.millis();
                float flashP = entry.flashProgress(uiNow);
                ClickListener cl = rowClickRef[0];
                ImageButton cb = closeBtnRef[0];
                boolean closeActive = cb != null && (cb.isOver() || cb.isPressed());
                boolean hovered = clickableLocation && cl != null && cl.isOver() && !closeActive;
                boolean pressed = clickableLocation && cl != null && cl.isPressed() && !closeActive;

                float leftAlpha = (pressed ? 0.40f : (hovered ? 0.32f : 0.24f)) * parentAlpha;
                float ribbonW = Math.max(1f, width * 0.92f);
                float cL = Color.toFloatBits(sevColor.r, sevColor.g, sevColor.b, leftAlpha);
                float cR = Color.toFloatBits(sevColor.r, sevColor.g, sevColor.b, 0f);
                Fill.quad(x, y, cL, x + ribbonW, y, cR, x + ribbonW, y + height, cR, x, y + height, cL);

                if(flashP >= 0f){
                    if(clipBegin(x, y, width, height)){
                        drawAlertFlashSweep(x, y, width, height, sevColor, flashP, parentAlpha);
                        clipEnd();
                    }
                }
                Draw.color(sevColor, (pressed || hovered ? 1f : 0.95f) * parentAlpha);
                Fill.crect(x, y, Scl.scl(2.5f), height);
                Draw.reset();
            }
        };
        if(!interactive){
            row.update(() -> row.color.a = entry.collapsedAlpha());
        }
        row.touchable = interactive ? Touchable.enabled : collapsedAlertTouchable(clickableLocation);
        row.left().margin(3f, 8f, 3f, 6f);

        if(!chipsHaveIcons){
            TextureRegion spriteIcon = usesSpriteAlertIcon(entry) ? entry.icon : null;
            Drawable fallbackIcon = spriteIcon == null ? resolveAlertFallbackIcon(entry) : null;
            Color iconTint = spriteIcon != null ? Color.white : (entry.iconTint != null ? entry.iconTint : sevColor);
            row.add(SidebarTheme.createFittedIconElement(spriteIcon, fallbackIcon != null ? fallbackIcon : Icon.warning, iconTint, 14f * wScale))
                .size(16f * wScale).top().padTop(1f).padRight(6f);
        }

        boolean showItemIcons = false;
        if(!hasChips && entry.kind == SidebarAlerts.AlertKind.coreItemEmpty && !entry.items.isEmpty()){
            for(int i = 0; i < entry.items.size; i++){
                Item it = entry.items.get(i);
                if(it != null && it.uiIcon != null && it.uiIcon.found()){
                    showItemIcons = true;
                    break;
                }
            }
        }

        if(hasChips){
            buildMetricChipsContent(row, entry, sevColor, wScale, availW);
        }else if(showItemIcons){
            buildCoreEmptyIconsContent(row, entry, sevColor, wScale, availW);
        }else{
            Color titleColor = resolveAlertTitleColor(entry, sevColor);
            Seq<String> packed = packAlertLines(entry.title, entry.detail, titleColor.toString(), Scl.scl(availW), s -> measureSmallTextWidth(s, wScale));
            Table textCol = new Table();
            textCol.left();
            for(int i = 0; i < packed.size; i++){
                Label lbl = textCol.add(packed.get(i), Styles.smallOutlineLabel).wrap().width(availW).left().get();
                lbl.setFontScale(wScale);
                lbl.touchable = Touchable.disabled;
                if(i < packed.size - 1){
                    textCol.row();
                }
            }
            row.add(textCol).growX().minWidth(0f).left();
        }

        if(hasClose){
            ImageButton.ImageButtonStyle closeStyle = new ImageButton.ImageButtonStyle();
            closeStyle.imageUp = Icon.cancelSmall;
            closeStyle.imageUpColor = new Color(0.75f, 0.78f, 0.84f, 0.55f);
            closeStyle.imageOverColor = Color.scarlet;
            closeStyle.imageDownColor = Color.white;
            ImageButton closeBtn = new ImageButton(closeStyle);
            closeBtn.resizeImage(12f);
            closeBtn.clicked(() -> {
                if(Sounds.uiButton != null) Sounds.uiButton.play();
                if(alerts != null) alerts.dismiss(entry.id);
            });
            closeBtnRef[0] = closeBtn;
            row.add(closeBtn).size(18f).top().padLeft(4f).right();
        }

        if(interactive || clickableLocation){
            ClickListener click = new ClickListener(){
                @Override
                public void clicked(InputEvent event, float x, float y){
                    ImageButton cb = closeBtnRef[0];
                    if(cb != null && event.targetActor != null && event.targetActor.isDescendantOf(cb)) return;
                    if(entry.hasLocation && control != null && control.input != null){
                        if(Sounds.uiButton != null) Sounds.uiButton.play();
                        control.input.panCamera(Tmp.v1.set(entry.worldX, entry.worldY));
                    }
                }
            };
            rowClickRef[0] = click;
            row.addListener(click);
        }
        return row;
    }

    private static void buildMetricChipsContent(Table row, SidebarAlerts.AlertEntry entry, Color sevColor, float wScale, float availW){
        float maxPx = Scl.scl(availW);
        float maxChipPx = 0f;
        float iconSlot = 16f * wScale;
        float iconGap = 3f * wScale;
        for(int i = 0; i < entry.metricChips.size; i++){
            SidebarAlerts.MetricChip chip = entry.metricChips.get(i);
            if(chip == null) continue;
            boolean hasIco = chip.icon != null && chip.icon.found();
            float chipPx = (hasIco ? Scl.scl(iconSlot + iconGap) : 0f) + measureSmallTextWidth(chip.text, wScale) + Scl.scl(8f);
            if(chipPx > maxChipPx) maxChipPx = chipPx;
        }

        boolean hasTitle = entry.title != null && !entry.title.isEmpty();
        float titlePx = hasTitle ? measureSmallTextWidth(entry.title, wScale) + Scl.scl(8f) : 0f;

        Table contentCol = new Table();
        contentCol.left();
        if(hasTitle && entry.metricChips.size == 1 && titlePx + maxChipPx <= maxPx){
            Table inline = new Table();
            inline.left();
            Label tLbl = inline.add("[#" + sevColor + "]" + entry.title + "[]", Styles.smallOutlineLabel).left().padRight(8f).get();
            tLbl.setFontScale(wScale);
            tLbl.touchable = Touchable.disabled;

            SidebarAlerts.MetricChip chip = entry.metricChips.first();
            if(chip.icon != null && chip.icon.found()){
                inline.add(SidebarTheme.createFittedIconElement(chip.icon, null, Color.white, 15f * wScale)).size(iconSlot).padRight(iconGap);
            }
            Label valLbl = inline.add(chip.text, Styles.smallOutlineLabel).color(chip.atCap ? Pal.accent : Color.white).left().get();
            valLbl.setFontScale(wScale);
            valLbl.touchable = Touchable.disabled;
            contentCol.add(inline).left();
        }else{
            if(hasTitle){
                Label tLbl = contentCol.add("[#" + sevColor + "]" + entry.title + "[]", Styles.smallOutlineLabel).left().padBottom(2f).get();
                tLbl.setFontScale(wScale);
                tLbl.touchable = Touchable.disabled;
                contentCol.row();
            }
            int cols = entry.equalWidthIcons
                ? computeEqualGridColumns(entry.metricChips.size, maxChipPx, maxPx)
                : Math.max(1, (int)Math.floor(maxPx / Math.max(1f, maxChipPx)));
            float colW = entry.equalWidthIcons ? (availW / cols) : -1f;
            Table grid = new Table();
            grid.left();
            for(int i = 0; i < entry.metricChips.size; i++){
                SidebarAlerts.MetricChip chip = entry.metricChips.get(i);
                if(chip == null) continue;
                Table chipTbl = new Table();
                chipTbl.left();
                if(chip.icon != null && chip.icon.found()){
                    chipTbl.add(SidebarTheme.createFittedIconElement(chip.icon, null, Color.white, 15f * wScale)).size(iconSlot).padRight(iconGap);
                }
                Label valLbl = chipTbl.add(chip.text, Styles.smallOutlineLabel).color(chip.atCap ? Pal.accent : Color.white).left().get();
                valLbl.setFontScale(wScale);
                valLbl.touchable = Touchable.disabled;
                Cell<Table> cell = grid.add(chipTbl).left().padBottom(i + cols < entry.metricChips.size ? 2f : 0f);
                if(colW > 0f){
                    cell.width(colW);
                }else{
                    cell.padRight(8f);
                }
                if((i + 1) % cols == 0 && i < entry.metricChips.size - 1){
                    grid.row();
                }
            }
            contentCol.add(grid).width(availW).left();
        }
        row.add(contentCol).growX().minWidth(0f).left();
    }

    /**
     * Compact natural left-aligned icon flow for one-time Core Item Empty alerts (NEVER stretched across equal columns).
     */
    private static void buildCoreEmptyIconsContent(Table row, SidebarAlerts.AlertEntry entry, Color sevColor, float wScale, float availW){
        Seq<Item> validItems = new Seq<>();
        for(int i = 0; i < entry.items.size; i++){
            Item it = entry.items.get(i);
            if(it != null && it.uiIcon != null && it.uiIcon.found()) validItems.add(it);
        }
        float maxPx = Scl.scl(availW);
        float iconSlot = 15f * wScale;
        float iconGap = 4f * wScale;
        float stepPx = Scl.scl(iconSlot + iconGap);
        float titlePx = measureSmallTextWidth(entry.title, wScale) + Scl.scl(8f);
        float iconsNeedPx = validItems.size * stepPx;

        Table col = new Table();
        col.left();
        if(titlePx + iconsNeedPx <= maxPx){
            Table inline = new Table();
            inline.left();
            Label tLbl = inline.add(entry.title, Styles.smallOutlineLabel).color(sevColor).left().padRight(6f).get();
            tLbl.setFontScale(wScale);
            tLbl.touchable = Touchable.disabled;
            for(int i = 0; i < validItems.size; i++){
                inline.add(SidebarTheme.createFittedIconElement(validItems.get(i).uiIcon, null, Color.white, 14f * wScale))
                    .size(iconSlot).padRight(i < validItems.size - 1 ? iconGap : 0f);
            }
            col.add(inline).left();
        }else{
            Label tLbl = col.add(entry.title, Styles.smallOutlineLabel).color(sevColor).left().padBottom(2f).get();
            tLbl.setFontScale(wScale);
            tLbl.touchable = Touchable.disabled;
            col.row();
            int perRow = Math.max(1, (int)Math.floor((maxPx + Scl.scl(iconGap)) / Math.max(1f, stepPx)));
            Table flow = new Table();
            flow.left();
            for(int i = 0; i < validItems.size; i++){
                int colIdx = i % perRow;
                boolean lastInRow = colIdx == perRow - 1 || i == validItems.size - 1;
                flow.add(SidebarTheme.createFittedIconElement(validItems.get(i).uiIcon, null, Color.white, 14f * wScale))
                    .size(iconSlot)
                    .padRight(lastInRow ? 0f : iconGap)
                    .padBottom(i + perRow < validItems.size ? 3f : 0f);
                if(colIdx == perRow - 1 && i < validItems.size - 1){
                    flow.row();
                }
            }
            col.add(flow).left();
        }
        row.add(col).growX().minWidth(0f).left();
    }

    /** Produces a stable content fingerprint for incremental row reconciliation in expanded Chat. */
    public static String fingerprint(SidebarAlerts.AlertEntry e){
        return fingerprint(null, e);
    }

    public static String fingerprint(@Nullable SidebarAlerts alerts, SidebarAlerts.AlertEntry e){
        StringBuilder sb = new StringBuilder(64);
        sb.append(e.id).append('|')
            .append(e.severity.ordinal()).append('|')
            .append(resolveAlertAccentColor(alerts, e).rgba8888()).append('|')
            .append(e.persistentState ? 'P' : 'E').append('|')
            .append(e.equalWidthIcons ? 'G' : 'F').append('|')
            .append(Math.round(e.scale * 100f)).append('|')
            .append(e.hasLocation ? 'L' : 'N').append('|')
            .append(e.count).append('|')
            .append(e.title != null ? e.title : "").append('|')
            .append(e.detail != null ? e.detail : "").append('|')
            .append(e.items.size).append('|')
            .append(e.metricChips.size);
        for(int i = 0; i < e.items.size; i++){
            Item it = e.items.get(i);
            if(it != null) sb.append(',').append(it.id);
        }
        for(int i = 0; i < e.metricChips.size; i++){
            SidebarAlerts.MetricChip c = e.metricChips.get(i);
            if(c != null){
                sb.append(';').append(c.text).append(c.atCap ? '!' : '.');
            }
        }
        return sb.toString();
    }
}
