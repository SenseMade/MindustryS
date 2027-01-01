package mindustry.ui.dialogs;

import arc.*;
import arc.graphics.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.mod.*;
import mindustry.mod.ModFaultQuarantine.*;
import mindustry.ui.*;

import static mindustry.Vars.*;

/**
 * Displays runtime mod faults caught or quarantined by {@link ModFaultQuarantine},
 * allowing players to inspect/copy stack traces or un-quarantine and retry hooks.
 */
public class ModQuarantineDialog extends BaseDialog{
    private Table listTable;

    public ModQuarantineDialog(){
        super("@modquarantine.title");
        addCloseButton();
        buttons.button("@modquarantine.clearall", Icon.trash, () -> {
            ModFaultQuarantine.clearAll();
            rebuild();
        }).size(180f, 64f).disabled(b -> ModFaultQuarantine.totalRecordCount() == 0);

        shown(this::rebuild);
    }

    private void rebuild(){
        cont.clear();
        cont.top();

        Seq<FaultRecord> recs = ModFaultQuarantine.getRecords();
        if(recs.isEmpty()){
            cont.add("@modquarantine.empty", Styles.outlineLabel).color(Color.lightGray).pad(24f).wrap().width(520f);
            return;
        }

        float uiScl = Math.max(0.01f, Scl.scl(1f));
        float availW = Core.graphics.getWidth() / uiScl;
        float availH = Core.graphics.getHeight() / uiScl;

        cont.add("@modquarantine.desc", Styles.outlineLabel).color(Color.lightGray).wrap().width(Math.min(640f, availW * 0.85f)).padBottom(10f).row();

        listTable = new Table();
        listTable.top().left();

        float cardW = Math.min(660f, availW * 0.86f);
        for(int i = 0; i < recs.size; i++){
            FaultRecord rec = recs.get(i);
            listTable.table(Styles.black6, card -> {
                card.left().margin(10f);
                card.table(top -> {
                    top.left();
                    String badge = rec.quarantined
                        ? "[scarlet]" + Core.bundle.get("modquarantine.status.quarantined", "QUARANTINED") + "[]"
                        : "[accent]" + Core.bundle.format("modquarantine.status.strikes", rec.totalStrikes) + "[]";
                    top.add(badge, Styles.outlineLabel).padRight(10f);
                    Label nameLbl = top.add("[white]" + rec.modName + "[] [lightgray]· " + rec.targetName + " (" + rec.phase.tag + ")[]", Styles.outlineLabel)
                        .left().minWidth(0f).growX().get();
                    nameLbl.setEllipsis(true);

                    top.button("@modquarantine.copy", Icon.copySmall, Styles.flatt, () -> {
                        Core.app.setClipboardText(rec.stackTrace);
                        if(ui != null) ui.showInfoFade("@copied");
                    }).height(34f).padLeft(8f);

                    top.button("@modquarantine.retry", Icon.refreshSmall, Styles.flatt, () -> {
                        ModFaultQuarantine.retry(rec.key);
                        rebuild();
                    }).height(34f).padLeft(6f);
                }).growX().row();

                Label errLbl = card.add("[lightgray]" + rec.errorSummary + "[]", Styles.outlineLabel)
                    .left().wrap().width(cardW - 24f).padTop(5f).get();
                errLbl.setFontScale(0.86f);
            }).width(cardW).padBottom(8f).row();
        }

        ScrollPane pane = new ScrollPane(listTable);
        pane.setScrollingDisabled(true, false);
        cont.add(pane).width(cardW + 16f).maxHeight(Math.min(480f, availH * 0.65f)).growY();
    }
}
