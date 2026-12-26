package mindustry.watcher;

import arc.struct.*;
import arc.util.*;
import mindustry.core.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.type.*;

import java.util.*;

import static mindustry.Vars.*;

/**
 * Pure unit counting &amp; chip builder for Unit Watchers.
 *
 * When Unit Type is {@code Any} (no specific filter), enumerates every unit type with
 * {@code count > 0} on the chosen side (Ally or Enemy), sorted high tier to low tier then
 * content ID, so each unit type is displayed with its own icon and count instead of one raw total.
 */
public final class UnitMetricsEvaluator{
    private int[] countsById = new int[64];
    private final Seq<UnitType> presentTypes = new Seq<>();

    /**
     * Populates an internal zero-allocation array indexed by {@link UnitType#id} with counts
     * for either allied ({@code !countEnemy}) or enemy ({@code countEnemy}) units.
     */
    public int[] countUnitsByType(@Nullable Team myTeam, boolean countEnemy){
        int maxId = content != null && content.units() != null ? content.units().size : 64;
        if(countsById.length < maxId){
            countsById = new int[Math.max(maxId, countsById.length * 2)];
        }
        Arrays.fill(countsById, 0);
        if(myTeam == null) return countsById;

        if(state != null && state.teams != null){
            if(!countEnemy){
                Teams.TeamData td = state.teams.get(myTeam);
                if(td != null && td.unitCount > 0 && td.typeCounts != null){
                    int len = Math.min(countsById.length, td.typeCounts.length);
                    System.arraycopy(td.typeCounts, 0, countsById, 0, len);
                }
                return countsById;
            }else{
                for(Team t : Team.all){
                    if(t == myTeam || t == Team.derelict) continue;
                    Teams.TeamData td = state.teams.get(t);
                    if(td == null || td.unitCount <= 0 || td.typeCounts == null) continue;
                    int len = Math.min(countsById.length, td.typeCounts.length);
                    int[] tc = td.typeCounts;
                    for(int i = 0; i < len; i++){
                        countsById[i] += tc[i];
                    }
                }
                return countsById;
            }
        }

        if(Groups.unit == null) return countsById;

        for(Unit u : Groups.unit){
            if(u == null || u.dead() || u.type == null) continue;
            boolean matchSide = countEnemy ? (u.team != myTeam && u.team != Team.derelict) : (u.team == myTeam);
            if(!matchSide) continue;
            int id = u.type.id;
            if(id >= 0 && id < countsById.length){
                countsById[id]++;
            }
        }
        return countsById;
    }

    public int totalCount(int[] counts){
        int sum = 0;
        for(int i = 0; i < counts.length; i++){
            sum += counts[i];
        }
        return sum;
    }

    /**
     * Builds per-unit-type metric chips for {@code Any} mode: every unit type with {@code count > 0},
     * sorted by tier descending (T5 -> T1) then content ID ascending.
     */
    public Seq<SidebarAlerts.MetricChip> buildAnyUnitChips(int[] counts, @Nullable Seq<UnitType> allUnits, int unitCap, boolean countEnemy){
        Seq<SidebarAlerts.MetricChip> chips = new Seq<>();
        if(allUnits == null || counts == null) return chips;

        presentTypes.clear();
        for(int i = 0; i < allUnits.size; i++){
            UnitType t = allUnits.get(i);
            if(t == null || t.id < 0 || t.id >= counts.length) continue;
            if(counts[t.id] > 0){
                presentTypes.add(t);
            }
        }
        presentTypes.sort((a, b) -> {
            int cmp = Integer.compare(ForkQoL.unitTier(b), ForkQoL.unitTier(a));
            if(cmp != 0) return cmp;
            return Integer.compare(a.id, b.id);
        });

        for(int i = 0; i < presentTypes.size; i++){
            UnitType t = presentTypes.get(i);
            int c = counts[t.id];
            boolean atCap = !countEnemy && t.useUnitCap && unitCap > 0 && c >= unitCap;
            chips.add(new SidebarAlerts.MetricChip(t.uiIcon, String.valueOf(c), atCap));
        }
        return chips;
    }

    /** Builds metric chips for an explicit list of selected unit types. */
    public Seq<SidebarAlerts.MetricChip> buildSelectedUnitChips(Seq<UnitType> selected, int[] counts, int unitCap, boolean countEnemy){
        Seq<SidebarAlerts.MetricChip> chips = new Seq<>();
        if(selected == null || counts == null) return chips;
        for(int i = 0; i < selected.size; i++){
            UnitType t = selected.get(i);
            if(t == null) continue;
            int c = (t.id >= 0 && t.id < counts.length) ? counts[t.id] : 0;
            boolean atCap = !countEnemy && t.useUnitCap && unitCap > 0 && c >= unitCap;
            chips.add(new SidebarAlerts.MetricChip(t.uiIcon, String.valueOf(c), atCap));
        }
        return chips;
    }
}
