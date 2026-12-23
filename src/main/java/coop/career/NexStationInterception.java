package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopJson;
import exerelin.campaign.intel.missions.BuildStation;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.stream.Stream;

import static coop.compat.CoopNexCommandLedger.json;

/** Authority-side disposition of the station mission's original intercept fleet. */
final class NexStationInterception {
    static final String PREFIX=NexMissionWork.PREFIX+"stationIntercept.";
    static final String DEBIT="NEX_STATION_INTERCEPT_DEBIT";
    private static final String REF="$nex_buildStation_ref";
    private static final String INTERCEPT="$nex_buildStation_interception";
    private static final String PROBE="stationIntercept";
    private static final List<String> MATERIALS=BuildStation.COMMODITIES_REQUIRED.keySet().stream().sorted().toList();
    private static final long QUOTE_LIFETIME=5000;
    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final LongSupplier now;
    private final Map<String,String> verdicts;
    private final Map<String,Probe> evidence=new LinkedHashMap<>();

    private record Probe(String fleet, Map<String,Float> stock, long at, boolean hostile) {}

    NexStationInterception(SectorAPI sector,CareerTransfers transfers,LongSupplier now) {
        this.sector=sector; this.transfers=transfers; this.now=now;
        verdicts=CareerBoard.table(sector.getPersistentData(),"nexStationInterception");
    }

    static void bind(BuildStation mission,String actor) {
        for (var trigger:mission.getTriggers()) {
            if (!trigger.getStages().contains(BuildStation.Stage.DELIVER)) continue;
            int index=CoopKallichorePatrol.uniqueAction(trigger,HubMissionWithTriggers.OrderFleetInterceptPlayerAction.class);
            if (index>=0) trigger.getActions().set(index,new Follow(actor));
        }
    }

    private record Follow(String actor) implements MissionTrigger.TriggerAction {
        @Override public void doAction(MissionTrigger.TriggerActionContext context) {
            if (context.mission instanceof BuildStation mission && original(mission,context.fleet)) {
                var sector=Global.getSector();
                String id=NativeCareerMissions.savedIdentity(sector,mission);
                String owner=id==null?actor:CareerBoard.table(sector.getPersistentData(),"owners").getOrDefault(id,actor);
                CoopMissionPursuit.bind(context.fleet,owner,1000);
            }
        }
    }

    private static boolean original(BuildStation mission,CampaignFleetAPI patrol) {
        if (patrol==null || !patrol.isAlive() || patrol.isDespawning() || patrol.getMemoryWithoutUpdate()==null) return false;
        var flags=patrol.getMemoryWithoutUpdate();
        return flags.get(REF)==mission && flags.getBoolean(INTERCEPT);
    }

    private static boolean available(BuildStation mission) {
        return mission.getCurrentStage()==BuildStation.Stage.DELIVER && mission.getResult()==null
                && !mission.isEnding() && !mission.isEnded() && NativePassengerContracts.beforeDeadline(mission);
    }

    private CampaignFleetAPI originalPatrol(BuildStation mission,String actor) {
        if (sector.getHyperspace()==null || !available(mission)) return null;
        var mirror=CoopGuestMirrorHandle.current(actor);
        var local=mirror==null?null:mirror.getContainingLocation();
        var fleets=sector.getHyperspace().getFleets().stream();
        if (local!=null && local!=sector.getHyperspace()) fleets=Stream.concat(fleets,local.getFleets().stream());
        var matches=fleets.filter(patrol -> original(mission,patrol)).distinct().limit(2).toList();
        if (matches.size()!=1) return null;
        var patrol=matches.get(0);
        var mem=patrol.getMemoryWithoutUpdate();
        if (actor.equals(mem.get(CoopMissionPursuit.OWNER))) return patrol;
        var order=patrol.getCurrentAssignment();
        if (patrol.getBattle()!=null || mem.contains(CoopMissionPursuit.OWNER) || Misc.isFleetReturningToDespawn(patrol)
                || order==null || order.getAssignment()!=FleetAssignment.INTERCEPT
                || order.getTarget()!=mirror && order.getTarget()!=sector.getPlayerFleet()) return null;
        float remaining=order.getMaxDurationInDays()-order.getElapsedDays();
        if (!Float.isFinite(remaining) || remaining<=0) return null;
        patrol.removeFirstAssignment();
        return CoopMissionPursuit.bind(patrol,actor,remaining)?patrol:null;
    }

    private static boolean nearby(CampaignFleetAPI actor,CampaignFleetAPI patrol) {
        return actor!=null && actor.isAlive() && !actor.isDespawning() && !actor.isInHyperspaceTransition() && actor.getBattle()==null
                && patrol!=null && patrol.getBattle()==null && NativeCareerMissions.near(actor,patrol);
    }

    static void advertise(SectorAPI sector,List<CareerBoard.Card> cards,Map<String,Object> msg) {
        var owner=sector.getPlayerFleet();
        if (owner==null || owner.getCargo()==null) return;
        for (var card:cards) if (card.id().startsWith(PREFIX)) {
            var patrol=localPatrol(owner,card.target());
            if (patrol==null || patrol.getFaction()==null || owner.getFaction()==null) continue;
            int hostile=patrol.getFaction().isHostileTo(owner.getFaction())?1:0;
            msg.put(PROBE,List.of(card.target(),MATERIALS.stream().map(item -> Float.toHexString(quantity(owner,item))).toList(),hostile));
            return;
        }
    }

    void receive(String actor,Map<String,Object> msg) {
        evidence.remove(actor);
        if (!(msg.get(PROBE) instanceof List<?> probe) || probe.size()!=3 || !(probe.get(0) instanceof String ref)
                || ref.isBlank() || ref.length()>200 || !(probe.get(1) instanceof List<?> stock) || stock.size()!=MATERIALS.size()
                || !(probe.get(2) instanceof Number hostile) || hostile.longValue()<0 || hostile.longValue()>1) return;
        var counts=new TreeMap<String,Float>();
        for (int i=0;i<MATERIALS.size();i++) {
            if (!(stock.get(i) instanceof String raw) || raw.length()>30) return;
            float count;
            try { count=Float.parseFloat(raw); }
            catch (NumberFormatException malformed) { return; }
            if (!Float.isFinite(count) || count<0 || count>10_000_000) return;
            counts.put(MATERIALS.get(i),count);
        }
        evidence.put(actor,new Probe(ref,counts,now.getAsLong(),hostile.intValue()==1));
    }

    private Probe probe(String actor,CampaignFleetAPI patrol) {
        var report=evidence.get(actor);
        if (report==null || !patrol.getId().equals(report.fleet())) return null;
        long age=now.getAsLong()-report.at();
        return age>=0 && age<=QUOTE_LIFETIME?report:null;
    }

    boolean processing(String id) {
        String raw=verdicts.get(id);
        return raw!=null && List.of("PAY","APPLYING").contains(CoopJson.parseObject(raw).get("phase"));
    }

    boolean blocked(String id) {
        String raw=verdicts.get(id);
        return raw!=null && List.of("PAY","APPLYING","REVIEW").contains(CoopJson.parseObject(raw).get("phase"));
    }

    CareerBoard.Card card(String id,BuildStation mission,String actor) {
        var saved=verdicts.get(id);
        if (saved!=null) {
            var row=CoopJson.parseObject(saved);
            if (!actor.equals(row.get("actor")) || !"REVIEW".equals(row.get("phase"))) return null;
            return CareerBoard.Card.of(PREFIX+id,5,"建站货检原单","复核原巡逻舰和本人物资",actor,(String)row.get("fleet"),
                    "待核对",saved,List.of(new CareerBoard.Choice("RECHECK","按原货检回执续办")));
        }
        var patrol=originalPatrol(mission,actor);
        if (!nearby(CoopGuestMirrorHandle.current(actor),patrol)
                || patrol.getMemoryWithoutUpdate().getBoolean("$ignorePlayerCommRequests")) return null;
        var report=probe(actor,patrol);
        if (report==null) return CareerBoard.Card.of(PREFIX+id,5,"空间站任务遭拦截","检查本人舰队的建站物资。",
                actor,patrol.getId(),"等待本人货舱",patrol.getId(),List.of());
        if (report.hostile()) return CareerBoard.Card.of(PREFIX+id,5,"空间站任务遭拦截","该势力对本人敌对，沿用原交战入口。",
                actor,patrol.getId(),"已敌对",patrol.getId(),List.of());
        var option=canDeny(report.stock())?new CareerBoard.Choice("SCAN","接受货检，扫描可疑物资及附近货舱")
                :new CareerBoard.Choice("SURRENDER","将本人随船的所列物资移交拦截舰");
        return CareerBoard.Card.of(PREFIX+id,5,"空间站任务遭拦截",patrol.getName(),actor,patrol.getId(),
                "可交涉",json(report.stock().values().stream().map(Float::toHexString).toList()),
                List.of(option,new CareerBoard.Choice("REFUSE","拒绝命令，保留原舰队交战")));
    }

    String choose(String id,BuildStation mission,String actor,CareerBoard.Card expected,String option) {
        var current=card(id,mission,actor);
        if (current==null || !current.revision().equals(expected.revision())
                || current.choices().stream().noneMatch(item -> item.id().equals(option))) return "原拦截舰或本人货舱已变化";
        if ("RECHECK".equals(option)) {
            var row=CoopJson.parseObject(verdicts.get(id));
            var debits=debits(row,actor);
            if (row.containsKey("before")) row.put("phase","APPLYING");
            else if ("refund".equals(row.get("result")) || debits.stream().anyMatch(effect->"REVIEW".equals(transfers.status(effect.id()))))
                row.put("phase","PAY");
            else return "缺少旧货检写入结果，保留原物资回执";
            debits.forEach(effect->{transfers.recheck(effect);transfers.recheck(refund(effect));});
            verdicts.put(id,json(row));
            return "已提交原货检复核";
        }
        var patrol=originalPatrol(mission,actor);
        var report=probe(actor,patrol);
        String tx=UUID.randomUUID().toString();
        var row=new LinkedHashMap<String,Object>(Map.of("actor",actor,"fleet",patrol.getId(),"tx",tx,"option",option,
                "phase","SURRENDER".equals(option)?"PAY":"DONE"));
        if ("SURRENDER".equals(option)) {
            var costs=new TreeMap<String,Integer>();
            report.stock().forEach((item,count) -> {
                int amount=Math.min((int)Math.floor(count),BuildStation.getCommodityRequired(item));
                if (amount>0) costs.put(item,amount);
            });
            var person=patrol.getCommander();
            if (person==null || person.getFaction()==null || patrol.getFaction()==null) return "无法确认原拦截舰指挥官";
            String repPerson=PersonalStoryStanding.payload(person,person.getFaction().getId(),.03f,com.fs.starfarer.api.campaign.RepLevel.COOPERATIVE);
            String repFaction=PersonalStoryStanding.payload(null,patrol.getFaction().getId(),.02f,com.fs.starfarer.api.campaign.RepLevel.FRIENDLY);
            if (repPerson==null || repFaction==null) return "无法确认拦截舰的声望条款";
            row.put("costs",costs); row.put("person",repPerson); row.put("faction",repFaction);
            verdicts.put(id,json(row));
            advance(id,mission,actor);
            return "已提交本人移交，等待实际货舱回执";
        }
        boolean allow="SCAN".equals(option) && canDeny(visibleStock(report.stock(),patrol));
        verdicts.put(id,json(row));
        resolve(patrol,allow);
        return allow?"货检未确认建站物资，拦截舰已放行":"拦截舰继续维持敌对";
    }

    void advance(String id,BuildStation mission,String actor) {
        if (!processing(id)) {
            if (!verdicts.containsKey(id)) originalPatrol(mission,actor);
            return;
        }
        var row=CoopJson.parseObject(verdicts.get(id));
        if (!actor.equals(row.get("actor"))) return;
        var patrol=originalPatrol(mission,actor);
        String tx=(String)row.get("tx"), ref=(String)row.get("fleet");
        boolean valid=patrol!=null && ref.equals(patrol.getId()) && patrol.getCargo()!=null && patrol.getBattle()==null;
        var costs=debits(row,actor);
        if ("APPLYING".equals(row.get("phase"))) {
            if (valid) applyDelivery(id,row,patrol,costs);
            else {row.put("phase","REVIEW");verdicts.put(id,json(row));}
            return;
        }
        if (valid && !"refund".equals(row.get("result"))) for (var cost:costs) transfers.queue(cost);
        boolean refund="refund".equals(row.get("result")) || !valid || costs.stream()
                .anyMatch(cost -> "REFUSED".equals(transfers.status(cost.id())));
        if (refund) { row.put("result","refund"); verdicts.put(id,json(row)); }
        if (costs.stream().anyMatch(cost -> transfers.isQueued(cost.id()) && transfers.status(cost.id()).equals("PENDING"))) return;
        if (costs.stream().anyMatch(cost -> transfers.status(cost.id()).equals("REVIEW"))) {
            row.put("phase","REVIEW"); verdicts.put(id,json(row)); return;
        }
        if (refund) {
            for (var cost:costs) if ("APPLIED".equals(transfers.status(cost.id()))) {
                var back=refund(cost);
                transfers.queue(back);
                String result=transfers.status(back.id());
                if (List.of("REFUSED","REVIEW").contains(result)) {row.put("phase","REVIEW");verdicts.put(id,json(row));}
                if (!"APPLIED".equals(result)) return;
            }
            verdicts.remove(id);
            return;
        }
        var before=new TreeMap<String,String>();
        for (var cost:costs) before.put(cost.item(),Float.toHexString(patrol.getCargo().getCommodityQuantity(cost.item())));
        row.put("before",before);
        row.put("phase","APPLYING"); verdicts.put(id,json(row));
        applyDelivery(id,row,patrol,costs);
    }

    private static List<CareerTransfers.Effect> debits(Map<String,Object> row,String actor) {
        return coop.compat.CoopNexCommandLedger.map(row.get("costs")).entrySet().stream().map(entry ->
                new CareerTransfers.Effect(row.get("tx")+".station."+entry.getKey(),actor,DEBIT,entry.getKey(),
                        (String)row.get("fleet"),-((Number)entry.getValue()).intValue())).toList();
    }

    private static CareerTransfers.Effect refund(CareerTransfers.Effect debit) {
        return new CareerTransfers.Effect(debit.id()+".refund",debit.player(),"COMMODITY",debit.item(),"",-debit.quantity());
    }

    private void applyDelivery(String id,Map<String,Object> row,CampaignFleetAPI patrol,List<CareerTransfers.Effect> costs) {
        var before=coop.compat.CoopNexCommandLedger.map(row.get("before"));
        var cargo=patrol.getCargo();
        for (var cost:costs) {
            Object saved=before.get(cost.item());
            float original=saved instanceof Number number?number.floatValue():Float.parseFloat((String)saved);
            float expected=original-cost.quantity();
            float actual=cargo.getCommodityQuantity(cost.item());
            if (actual==expected) continue;
            if (actual==original) cargo.addCommodity(cost.item(),-cost.quantity());
            if (cargo.getCommodityQuantity(cost.item())!=expected) {
                row.put("phase","REVIEW");verdicts.put(id,json(row));return;
            }
        }
        resolve(patrol,true);
        String tx=(String)row.get("tx"),actor=(String)row.get("actor");
        transfers.queue(new CareerTransfers.Effect(tx+".storyrep.0",actor,PersonalStoryStanding.KIND,"",(String)row.get("person"),1));
        transfers.queue(new CareerTransfers.Effect(tx+".storyrep.1",actor,PersonalStoryStanding.KIND,"",(String)row.get("faction"),1));
        row.put("phase","DONE"); verdicts.put(id,json(row));
    }

    private static void resolve(CampaignFleetAPI patrol,boolean released) {
        var mem=patrol.getMemoryWithoutUpdate();
        if (!released) { mem.set("$ignorePlayerCommRequests",true,1); return; }
        Misc.clearFlag(mem,MemFlags.MEMORY_KEY_MAKE_HOSTILE);
        Misc.clearFlag(mem,MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE);
        mem.unset(MemFlags.MEMORY_KEY_MAKE_HOSTILE);
        mem.unset(MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE);
        mem.unset(MemFlags.MEMORY_KEY_MAKE_HOSTILE_WHILE_TOFF);
        Misc.setFlagWithReason(mem,MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE,"nex_buildStation",true,-1);
        mem.set(MemFlags.MEMORY_KEY_AVOID_PLAYER_SLOWLY,true);
        mem.set("$ignorePlayerCommRequests",true);
        patrol.removeScriptsOfClass(CoopMissionPursuit.class);
        Misc.giveStandardReturnToSourceAssignments(patrol,true);
        Misc.makeUnimportant(patrol,"nex_buildStation");
    }

    static boolean canDeny(Map<String,Float> stock) {
        return MATERIALS.stream().filter(item -> stock.getOrDefault(item,0f)<.5f*BuildStation.getCommodityRequired(item)).count()>=2;
    }

    private static Map<String,Float> visibleStock(Map<String,Float> manifest,CampaignFleetAPI patrol) {
        var result=new TreeMap<>(manifest);
        for (var site:patrol.getContainingLocation().getAllEntities()) {
            if (!Entities.CARGO_PODS.equals(site.getCustomEntityType()) || site.getCargo()==null) continue;
            var visible=site.getVisibilityLevelTo(patrol);
            if (visible!=SectorEntityToken.VisibilityLevel.COMPOSITION_DETAILS
                    && visible!=SectorEntityToken.VisibilityLevel.COMPOSITION_AND_FACTION_DETAILS) continue;
            for (String item:MATERIALS) result.merge(item,site.getCargo().getCommodityQuantity(item),Float::sum);
        }
        return result;
    }

    private static float quantity(CampaignFleetAPI owner,String item) {
        return Math.max(0,Math.min(10000000,owner.getCargo().getCommodityQuantity(item)));
    }
    private static CampaignFleetAPI localPatrol(CampaignFleetAPI guest,String original) {
        if (guest==null || guest.getContainingLocation()==null) return null;
        var matches=guest.getContainingLocation().getFleets().stream().filter(patrol -> patrol!=guest && patrol.isAlive()
                && !patrol.isDespawning() && nearby(guest,patrol) && patrol.getMemoryWithoutUpdate()!=null
                && (original.equals(patrol.getId()) && patrol.getMemoryWithoutUpdate().getBoolean(INTERCEPT)
                || original.equals(patrol.getMemoryWithoutUpdate().get(CoopMirrorTags.NPC_MIRROR_TAG)))).limit(2).toList();
        return matches.size()==1?matches.get(0):null;
    }
    static boolean valid(String id,String item,String ref,int quantity) {
        return ref!=null && !ref.isBlank() && MATERIALS.contains(item) && quantity<0 && quantity>=-BuildStation.getCommodityRequired(item)
                && id.matches("[a-f0-9-]{36}\\.station\\."+item);
    }
    static boolean localDebit(CareerTransfers.Effect payment,CampaignFleetAPI owner) {
        var sector=Global.getSector();
        return sector!=null && sector.getPlayerFleet()==owner && localPatrol(owner,payment.payload())!=null
                && quantity(owner,payment.item())>=-payment.quantity();
    }
}
