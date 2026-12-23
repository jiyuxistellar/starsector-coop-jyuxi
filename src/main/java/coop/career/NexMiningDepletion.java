package coop.career;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_GetMiningResults;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.save.CoopGuestSnapshotStore;
import coop.seed.CoopWorldIdentityRegistry;
import exerelin.campaign.MiningHelperLegacy;
import exerelin.campaign.abilities.AutoMineAbility;
import exerelin.campaign.intel.groundbattle.GBConstants;
import org.lazywizard.lazylib.MathUtils;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/** The owning client's Nex plugin rolls goods, XP and accidents. The room owns depletion and pursuit. */
final class NexMiningDepletion implements CareerNexMining {
    private static final String COOLDOWN="$nex_miningCooldown";
    private final SectorAPI sector;
    private final Map<String,String> pending, history, last;
    private final NexMiningHarassment harassment;
    private float remaining;
    private long observed;
    private boolean initialized;
    private AutoMineAbility activeMine;
    private String nearby="";
    private String localActor;
    private boolean guest;
    NexMiningDepletion(SectorAPI sector,String scope){
        this.sector=sector;
        var data=sector.getPersistentData();
        pending=CareerBoard.table(data,"miningPending."+CareerBoard.hash(scope));
        history=CareerBoard.table(data,"miningResolved");
        last=CareerBoard.table(data,"miningLastCycle");
        harassment=new NexMiningHarassment(sector);
    }
    static String depletionAddress(SectorAPI sector, SectorEntityToken target) {
        // D always returns zero exhaustion for asteroids, including named asteroids.
        if (target == null || target instanceof AsteroidAPI || target.getId() == null || target.getId().isBlank()) return "";
        var index=CoopWorldIdentityRegistry.currentOrNull(sector);
        try {return index==null?target.getId():index.toWireEntity(target.getId());}
        catch(IllegalArgumentException unavailable){return "";}
    }
    private static SectorEntityToken nearest(CampaignFleetAPI fleet){
        if(fleet==null||fleet.getContainingLocation()==null)return null;
        List<SectorEntityToken> candidates=new ArrayList<>(fleet.getContainingLocation().getPlanets());
        candidates.addAll(fleet.getContainingLocation().getAsteroids());
        float min=Float.MAX_VALUE;SectorEntityToken nearest=null;
        for(var body:candidates){
            if(!MiningHelperLegacy.canMine(body))continue;
            float distance=MathUtils.getDistance(fleet,body);
            if(distance<=GBConstants.MAX_SUPPORT_DIST && distance<min){nearest=body;min=distance;}
        }
        return nearest;
    }
    public void observeLocal(String actor,boolean guest){
        localActor=actor;this.guest=guest;
        harassment.attach();
        var fleet=sector.getPlayerFleet();
        if(fleet==null || sector.getCharacterData()==null || sector.getClock()==null) {
            activeMine=null;
            initialized=false;
            return;
        }
        var clock=sector.getClock();long stamp=clock.getTimestamp();
        var mem=sector.getCharacterData().getMemoryWithoutUpdate();
        float now=mem.contains(COOLDOWN)?Math.max(0,mem.getExpire(COOLDOWN)):0;
        float elapsed=initialized?Math.max(0,clock.getElapsedDaysSince(observed)):0;
        boolean cycle=initialized && now>0 && now>Math.max(0,remaining-elapsed)+0.12f;
        initialized=true;observed=stamp;remaining=now;
        var mine=fleet.getAbility("nex_auto_mine") instanceof AutoMineAbility plugin?plugin:null;
        var prior=activeMine;
        activeMine=mine!=null && mine.isActive()?mine:null;
        // The native toggle's last callback can roll a cycle after switching its active flag off.
        if(!cycle || fleet.getBattle()!=null || mine==null || activeMine!=mine && prior!=mine)return;
        record(fleet,mine.getNearestMineable(),MiningHelperLegacy.getFleetMiningStrength(fleet),false);
    }

    public void release(){
        harassment.release();localActor=null;initialized=false;activeMine=null;
    }

    public boolean manual(InteractionDialogAPI dialog,Map<String,MemoryAPI> scopes,boolean perform){
        var fleet=sector.getPlayerFleet();
        var target=dialog==null?null:dialog.getInteractionTarget();
        if(localActor==null || target==null || !MiningHelperLegacy.canMine(target))return false;
        if(!perform)return true;
        if(fleet==null || fleet.getBattle()!=null
                || !withinMiningRange(fleet,target) || sector.getCharacterData()==null || sector.getClock()==null)return false;
        var memory=sector.getCharacterData().getMemoryWithoutUpdate();
        if(memory.contains(COOLDOWN))return false;
        float strength=MiningHelperLegacy.getFleetMiningStrength(fleet);
        if(!Float.isFinite(strength) || strength<=0)return false;
        memory.set(COOLDOWN,true,1f);
        boolean success=new Nex_GetMiningResults().execute("coopNexMiningStart",dialog,List.of(new Misc.Token("1",Misc.TokenType.LITERAL)),scopes);
        if(success){
            initialized=true;observed=sector.getClock().getTimestamp();remaining=1;
            record(fleet,target,strength,true);
        }
        return success;
    }

    private void record(CampaignFleetAPI fleet,SectorEntityToken target,float strength,boolean manual){
        int pressure=harassment.takeRecordedPressure();
        if(target==null || target.getContainingLocation()==null || !Float.isFinite(strength) || strength<=0)return;
        if(!guest){harassment.record(localActor,fleet,target.getContainingLocation(),pressure);return;}
        boolean asteroid=target instanceof AsteroidAPI;
        String site=asteroid?CoopWorldIdentityRegistry.locationKey(target.getContainingLocation()):depletionAddress(sector,target);
        if(site==null || site.isBlank() || pending.size()>=16 || asteroid && pressure==0)return;
        float heavy=fleet.getCargo().getCommodityQuantity("heavy_machinery");
        String id=UUID.randomUUID().toString();
        pending.put(id,json(Map.of("id",id,"entity",site,"strength",Float.toString(strength),"machinery",Float.toString(heavy),
                "mode",manual?"manual":"auto","site",asteroid?"asteroid":"planet","pressure",pressure)));
    }

    private static boolean withinMiningRange(CampaignFleetAPI fleet,SectorEntityToken target){
        return target.getContainingLocation()==fleet.getContainingLocation() && MathUtils.getDistance(fleet,target)<=GBConstants.MAX_SUPPORT_DIST;
    }

    private SectorEntityToken claimedSite(CampaignFleetAPI fleet,SectorEntityToken nearest,Map<?,?> claim){
        if(!(claim.get("entity") instanceof String address) || address.isBlank() || address.length()>256)return null;
        boolean manual="manual".equals(claim.get("mode"));
        if("asteroid".equals(claim.get("site"))){
            var location=fleet.getContainingLocation();
            if(!address.equals(CoopWorldIdentityRegistry.locationKey(location)))return null;
            if(!manual)return nearest instanceof AsteroidAPI?nearest:null;
            return location.getAsteroids().stream().filter(body->withinMiningRange(fleet,body)&&MiningHelperLegacy.canMine(body)).findFirst().orElse(null);
        }
        if(!manual)return address.equals(depletionAddress(sector,nearest))?nearest:null;
        var body=CoopWorldIdentityRegistry.resolveEntity(sector,address);
        return body instanceof PlanetAPI && withinMiningRange(fleet,body) && MiningHelperLegacy.canMine(body)?body:null;
    }
    public void writeGuest(Map<String,Object> data){
        var fleet=sector.getPlayerFleet();nearby=depletionAddress(sector,nearest(fleet));
        if(!nearby.isBlank())data.put("miningNearby",nearby);
        if(!pending.isEmpty())data.put("miningCycle",CoopJson.parseObject(pending.values().iterator().next()));
    }
    public Map<String,Object> authority(String actor,Map<String,Object> request){
        var fleet=CoopGuestMirrorHandle.current(actor);
        if(fleet==null || !fleet.isAlive() || fleet.getBattle()!=null || fleet.getContainingLocation()==null)return Map.of();
        Object watch=request.get("miningNearby"),claim=request.get("miningCycle");
        if(!(watch instanceof String) && !(claim instanceof Map<?,?>))return Map.of();
        var mine=nearest(fleet);String canonical=depletionAddress(sector,mine);
        Map<String,Object> answer=new LinkedHashMap<>();
        if (claim instanceof Map<?,?> row && row.get("id") instanceof String id && id.matches("[a-f0-9-]{36}")
                && settleCycle(actor, fleet, mine, row, id)) {
            answer.put("miningAck",id);
        }
        if(mine!=null && !canonical.isBlank() && canonical.equals(watch)){
            answer.put("miningNearby",canonical);answer.put("miningLevel",Float.toString(MiningHelperLegacy.getExhaustion(mine)));
        }
        return answer;
    }

    private boolean settleCycle(String actor, CampaignFleetAPI fleet, SectorEntityToken nearest, Map<?,?> row, String id) {
        String key = actor + '|' + id;
        if (history.containsKey(key)) return true;

        var target = claimedSite(fleet, nearest, row);
        float strength = quantity(row.get("strength"));
        float machinery = quantity(row.get("machinery"));
        if (target == null || fleet.isDespawning() || fleet.isInHyperspaceTransition() || !Float.isFinite(strength)
                || strength <= 0 || !Float.isFinite(machinery) || machinery < 0) {
            remember(actor, key, "SKIPPED");
            return true;
        }
        strength = Math.min(strength, MiningHelperLegacy.getFleetMiningStrength(fleet));
        if (!Float.isFinite(strength) || strength <= 0) {
            remember(actor, key, "SKIPPED");
            return true;
        }

        var clock = sector.getClock();
        String prior = last.get(actor);
        // The next queued cycle may arrive immediately after the first acknowledgment on reconnect.
        if (prior != null && clock.getElapsedDaysSince(Long.parseLong(prior)) < 0.85f) return false;

        var snapshot = CoopGuestSnapshotStore.latest(actor);
        double available = snapshot == null ? 0 : snapshot.getCargo().stream()
                .filter(c -> "RESOURCES".equals(c.getType()) && "heavy_machinery".equals(c.getId()))
                .mapToDouble(coop.save.CoopGuestSnapshot.CargoStack::getQuantity).sum();
        float required = MiningHelperLegacy.getRequiredMachinery(strength);
        float ratio = required > 0 ? (float) Math.min(1, Math.min(machinery, available) / required) : 1;
        if (!(target instanceof AsteroidAPI)) MiningHelperLegacy.applyResourceExhaustion(target, strength * (0.5f + 0.5f * ratio));
        last.put(actor, Long.toString(clock.getTimestamp()));
        // Persist the cycle before requesting a patrol so retries cannot create another attacker.
        remember(actor, key, "APPLIED");
        if (row.get("pressure") instanceof Long pressure && pressure >= 1 && pressure <= 4)
            harassment.record(actor, fleet, target.getContainingLocation(), pressure.intValue());
        return true;
    }

    private void remember(String actor, String key, String status) {
        history.put(key, status);
        var own = history.keySet().stream().filter(entry -> entry.startsWith(actor + '|')).toList();
        if (own.size() > 48) history.remove(own.get(0));
    }

    private static float quantity(Object value) {
        if (!(value instanceof String text) || text.length() > 32) return Float.NaN;
        try { return Float.parseFloat(text); } catch (NumberFormatException invalid) { return Float.NaN; }
    }
    public void apply(Map<String,Object> updates){
        if(updates.get("miningAck") instanceof String ack)pending.remove(ack);
        if(!pending.isEmpty() || !(updates.get("miningNearby") instanceof String target) || !target.equals(nearby)
                || !(updates.get("miningLevel") instanceof String text))return;
        var entity=nearest(sector.getPlayerFleet()); if(entity==null || !target.equals(depletionAddress(sector,entity)))return;
        float level=quantity(text);if(!Float.isFinite(level)||level<0||level>MiningHelperLegacy.MAX_EXHAUSTION)return;
        var map=MiningHelperLegacy.getExhaustionMap();if(level==0)map.remove(entity);else map.put(entity,level);
    }
}
