package internal.p5.start;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import coop.fleet.CoopShipLoadout;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;
import static internal.p5.start.SingleTrial.*;

/** All positions are Corvus local units. No fallback anchor, suppression of nearby ships or battle trigger. */
final class SceneSpace {
    static final int X = 13300, Y = 8560;
    static final String LAS = "lasher_Strike", HOUND = "hound_Standard";
    static final String LEAD = "试航海盗·前哨", REAR = "试航海盗·斥候";
    private SceneSpace() {}

    record Party(FleetMemberAPI wolf, FleetMemberAPI kite) {
        boolean marked() { return WOLF_NAME.equals(wolf.getShipName()) && KITE_NAME.equals(kite.getShipName()); }
    }

    static boolean variant(FleetMemberAPI ship, String variant) {
        if (ship == null || ship.isFighterWing() || ship.isMothballed() || ship.getVariant() == null) return false;
        var v = ship.getVariant();
        if (!variant.substring(0, variant.indexOf('_')).equals(ship.getHullId())
                || v.hasHullMod("coop_test_supplies_01")) return false;
        if (variant.equals(v.getHullVariantId()) || variant.equals(v.getOriginalVariant())) return true;
        // CoopFleetMirror fits a private clone and clears its original ID. The empty loadout
        // is "unavailable" in production, so it cannot certify an exact stock match here.
        String expected = CoopShipLoadout.capture(Global.getSettings().getVariant(variant));
        boolean match=!expected.isEmpty() && CoopShipLoadout.matches(ship, expected);
        if(coop.presence.Flight.on())coop.presence.Flight.log("START","MIRROR_FIT","CHANGE",match?"OK":"SKIP","STOCK_COMPARE","","","","","member",coop.presence.Flight.ref(ship),"expected",coop.presence.Flight.hash("fit",expected),"match",match);
        return match;
    }

    static Party party(CampaignFleetAPI f, boolean requireNames, String mirrorOwner) {
        if (f == null || f.getFleetData() == null) return null;
        var members = f.getFleetData().getMembersListCopy();
        if (members == null || members.size() != 2) return null;
        FleetMemberAPI wolf=null, kite=null;
        for (var ship : members) {
            if (variant(ship, WOLF)) wolf=ship;
            else if (variant(ship, KITE)) kite=ship;
            else return null;
            if (mirrorOwner != null) {
                String source = CoopGuestMirrorHandle.sourceMemberId(f, ship.getId());
                if(coop.presence.Flight.on())coop.presence.Flight.log("START","SOURCE_MAP","CHANGE",source==null?"UNKNOWN":"INFO",ship==wolf?"WOLF":"KITE","","",mirrorOwner,source,"member",coop.presence.Flight.ref(ship));
                if (!CoopGuestMirrorHandle.confirmsSource(mirrorOwner, f, ship.getId(), source)) return null;
            }
        }
        if (wolf == null || kite == null) return null;
        var verified = new Party(wolf, kite);
        return !requireNames || verified.marked() ? verified : null;
    }

    static boolean atStart(CampaignFleetAPI f, boolean host) {
        var p = f.getLocation();
        return p != null && Math.hypot(p.x - START_X, p.y - (host ? HOST_Y : GUEST_Y)) <= 70;
    }

    static boolean ready(CampaignFleetAPI f) {
        return f != null && f.isAlive() && !f.isDespawning() && !f.isStationMode()
                && !f.isInHyperspace() && !f.isInHyperspaceTransition()
                && f.getBattle() == null && f.getInteractionTarget() == null;
    }

    // Project onto each approach segment, not just the target point.
    static double corridor(Vector2f a, Vector2f p) {
        double dx=X-a.x, dy=Y-a.y, l=dx*dx+dy*dy;
        if (!(l>0)) return 0;
        double t=Math.max(0,Math.min(1,((p.x-a.x)*dx+(p.y-a.y)*dy)/l));
        return Math.hypot(p.x-a.x-t*dx,p.y-a.y-t*dy);
    }

    private static boolean blocked(String reason){
        coop.presence.Flight.log("START","SCENE_GATE","CHANGE","HOLD",reason,"","","","");
        return false;
    }

    static boolean clear(StarSystemAPI zone, CampaignFleetAPI h, CampaignFleetAPI g, float enemyRadius) {
        if (zone == null || !ready(h) || !ready(g) || h.getContainingLocation()!=zone || g.getContainingLocation()!=zone
                || !atStart(h,true) || !atStart(g,false) || !(enemyRadius>=0)) return blocked("ORIGIN_OR_RADIUS");
        float join = Misc.getBattleJoinRange();
        if (!Float.isFinite(join) || join<=0) return blocked("RANGE_UNAVAILABLE");
        var fleets=zone.getFleets();
        if (!fleets.contains(h) || !fleets.contains(g) || h==g) return blocked("ROSTER");
        for (var ally : List.of(h,g)) {
            var a=ally.getLocation();
            float buffer=ally.getRadius()+enemyRadius+160f;
            double distance=Math.hypot(a.x-X,a.y-Y);
            if(coop.presence.Flight.on()) coop.presence.Flight.log("START","SCENE_CLEARANCE","CHANGE",distance>buffer+join?"INFO":"HOLD",ally==h?"HOST":"GUEST","","","","",
                    "fleet",coop.presence.Flight.ref(ally),"actual",distance,"expected",buffer+join,"radius",enemyRadius,"range",join);
            if (!(distance>buffer+join)) return blocked("DISTANCE");
            for (var f:fleets) {
                if (f==h || f==g) continue;
                if (f==null || f.getLocation()==null || !(corridor(a,f.getLocation())>join+f.getRadius()+buffer+200f))
                    return blocked("OTHER_FLEET");
            }
            for (var e:zone.getAllEntities()) {
                if (e instanceof CampaignFleetAPI || e instanceof CampaignTerrainAPI) continue;
                if (e==null || e.getLocation()==null || !(corridor(a,e.getLocation())>e.getRadius()+buffer)) return blocked("OTHER_ENTITY");
            }
            for (var terrain:zone.getTerrainCopy()) {
                if (terrain==null || terrain.getPlugin()==null) return blocked("TERRAIN_UNAVAILABLE");
                for (int i=0;i<=24;i++) {
                    float t=i/24f;
                    if (terrain.getPlugin().containsPoint(new Vector2f(a.x+(X-a.x)*t,a.y+(Y-a.y)*t),buffer))
                        return blocked("TERRAIN");
                }
            }
        }
        coop.presence.Flight.log("START","SCENE_GATE","CHANGE","INFO","CLEAR_AT_SAMPLE","","","","");
        return true;
    }

    static boolean matchesEnemy(CampaignFleetAPI f) {
        var list=f.getFleetData().getMembersListCopy();
        return list.size()==2 && list.stream().anyMatch(m->variant(m,LAS)&&LEAD.equals(m.getShipName()))
                && list.stream().anyMatch(m->variant(m,HOUND)&&REAR.equals(m.getShipName()))
                && f.getFaction()!=null && "pirates".equals(f.getFaction().getId());
    }

    /** Construct a native pirate patrol once. No reload repair, forced engagement or relationship changes. */
    static CampaignFleetAPI patrol() {
        var factory=Global.getFactory();
        var f=factory.createEmptyFleet("pirates", "试航海盗巡逻队", true);
        int crew=0;
        for (String id : List.of(LAS,HOUND)) {
            var m=factory.createFleetMember(FleetMemberType.SHIP,id);
            m.setShipName(id.equals(LAS)?LEAD:REAR);
            f.getFleetData().addFleetMember(m);
            hull(LAS.equals(id)?"LASHER":"HOUND",m);
            if (id.equals(LAS)) f.getFleetData().setFlagship(m);
            crew+=(int)Math.ceil(m.getMinCrew());
            var repair=m.getRepairTracker();
            repair.setCR(repair.getMaxCR());
        }
        f.getCargo().addCrew(crew);
        f.getCargo().addSupplies(18);
        f.getCargo().addFuel(16);
        f.setTransponderOn(true);
        f.forceSync();
        if (f.getFlagship()==null || !matchesEnemy(f) || crew<=0 || f.getCargo().getCrew()<crew
                || f.getFleetData().getCombatReadyMembersListCopy().size()!=2)
            throw new IllegalStateException("patrol roster");
        return f;
    }

    static String mirrorId(StarSystemAPI zone, CampaignFleetAPI guest) {
        String id=null; int copies=0;
        for (var f:zone.getFleets()) {
            if (f==null || f==guest || f.getMemoryWithoutUpdate()==null) continue;
            Object tag=f.getMemoryWithoutUpdate().get(CoopMirrorTags.NPC_MIRROR_TAG);
            if (tag instanceof String ref && !ref.isBlank() && matchesEnemy(f)) {
                if(!ready(f))return unavailable("NOT_READY",ref);
                if(!f.isVisibleToSensorsOf(guest))return unavailable("NOT_VISIBLE",ref);
                if(!f.isHostileTo(guest))return unavailable("NOT_HOSTILE",ref);
                copies++; id=ref;
            }
        }
        if (copies!=1){
            coop.presence.Flight.log("START","MIRROR_GATE","CHANGE","HOLD",copies==0?"NONE":"NOT_UNIQUE","","","","","count",copies);return null;}
        String expected=id;
        long count=zone.getFleets().stream().filter(f->f!=null && f.getMemoryWithoutUpdate()!=null
                && expected.equals(f.getMemoryWithoutUpdate().get(CoopMirrorTags.NPC_MIRROR_TAG))).count();
        if(count!=1)return unavailable("TAG_COUNT",expected);
        return expected;
    }
    private static String unavailable(String at,String ref){
        coop.presence.Flight.log("START","MIRROR_GATE","CHANGE","HOLD",at,ref,"","","");
        return null;
    }
}
