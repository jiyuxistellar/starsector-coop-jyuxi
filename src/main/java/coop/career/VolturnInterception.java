package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.FleetTypes;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.ANewHope;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger.TriggerAction;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger.TriggerActionContext;
import com.fs.starfarer.api.impl.campaign.rulecmd.ApplyCRDamage;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Turns the original Volturn patrol toward the assigned traveller and records one actual disposition. */
final class VolturnInterception {
    static final String REF = "$anh_ref";
    static final String BLUFF = "general";
    static final String SEARCH = "VOLTURN_PATROL_SEARCH";
    private static final String STOCK_TYPO = "$ahn_ref";
    private static final String STOCK_FLEET = "$anh_diktatPatrol";
    private static final String HAND_MAN = "$anh_handedOverRobedMan";
    private static final String HAND_ALL = "$anh_handedOverEveryone";
    private static final Set<String> NATIVE = Set.of("anh_diktatPatrolSearch","anh_diktatPatrolSearch2","anh_diktatPatrolBluff",
            "anh_patrolBluffEnd","anh_diktatPatrolOldMan","anh_patrolGiveUpBoth","anh_patrolHostileEnd",
            "anh_diktatPatrolQuestEnd","anh_completeDelivery0","anh_completeDelivery","anh_completeDeliveryOnlyKidDone");
    private static final VarHandle MARKET = field(ANewHope.class,"volturn",MarketAPI.class);
    private static final VarHandle REF_KEY = field(HubMissionWithTriggers.SetFleetMissionRefAction.class,"key",String.class);
    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Map<String,String> assigned, outcomes;
    private final Map<String,CampaignFleetAPI> patrols;

    @SuppressWarnings("unchecked")
    VolturnInterception(SectorAPI sector, CareerTransfers transfers) {
        this.sector = sector;
        this.transfers = transfers;
        var save = sector.getPersistentData();
        assigned = CareerBoard.table(save,"volturnPatrolOwner");
        outcomes = CareerBoard.table(save,"volturnPatrolOutcome");
        patrols = (Map<String,CampaignFleetAPI>)save.computeIfAbsent("coop.career.volturnPatrolRefs.v1", k -> new LinkedHashMap<>());
    }

    private static VarHandle field(Class<?> owner, String name, Class<?> type) {
        try { return MethodHandles.privateLookupIn(owner,MethodHandles.lookup()).findVarHandle(owner,name,type); }
        catch (ReflectiveOperationException unsupported) { return null; }
    }

    boolean locked(String id) {
        String receipt = outcomes.get(id);
        if (receipt != null && !"DONE".equals(CoopJson.parseObject(receipt).get("state"))) return true;
        var patrol = patrols.get(id);
        return patrol != null && patrol.isAlive() && !patrol.isDespawning()
                && !patrol.getMemoryWithoutUpdate().getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN);
    }

    boolean reservedForGuest(String id, String host) {
        String owner = assigned.get(id);
        return owner != null && !host.equals(owner);
    }

    boolean assignedTo(String id, String owner) { return owner.equals(assigned.get(id)); }
    boolean pending(String id) {
        String raw=outcomes.get(id);
        if (raw==null) return false;
        Object state=CoopJson.parseObject(raw).get("state");
        return "PAY".equals(state) || "COMMIT".equals(state) || "REVIEW".equals(state);
    }
    static boolean stockOption(String option) { return option != null && NATIVE.contains(option); }

    static boolean sameLocalPatrol(CampaignFleetAPI actor, String id) {
        return actor != null && actor.getContainingLocation() != null && actor.getContainingLocation().getFleets().stream()
                .filter(fleet -> fleet != actor && fleet.isAlive() && !fleet.isDespawning() && fleet.getBattle()==null
                        && NativeCareerMissions.near(actor,fleet) && fleet.getFaction()!=null
                        && Factions.DIKTAT.equals(fleet.getFaction().getId())
                        && (id.equals(fleet.getId()) && fleet.getMemoryWithoutUpdate().getBoolean(STOCK_FLEET)
                        || id.equals(fleet.getMemoryWithoutUpdate().get(coop.fleet.CoopMirrorTags.NPC_MIRROR_TAG))))
                .limit(2).count()==1;
    }
    private static boolean live(SectorAPI sector,ANewHope mission) {
        return sector.getMemoryWithoutUpdate().get(REF)==mission && mission.getCurrentStage()==ANewHope.Stage.GO_TO_VOLTURN
                && mission.getResult()==null && !mission.isEnding() && !mission.isEnded();
    }

    boolean assign(String id, ANewHope mission, String owner) {
        if (MARKET == null || REF_KEY == null || !(live(sector,mission) || unstarted(mission))
                || !(MARKET.get(mission) instanceof MarketAPI port) || port.getStarSystem()==null) return false;
        String previous = assigned.get(id);
        if ((previous != null && !previous.isEmpty()) || locked(id)) return owner.equals(previous);
        if (rebind(id, mission, owner)) return true;
        if (previous != null && patrols.containsKey(id)) {
            assigned.put(id, owner);
            return true;
        }
        var found = port.getStarSystem().getFleets().stream().filter(fleet -> exact(mission,fleet)).toList();
        if (found.size()>1) return false;
        if (found.size()==1) {
            var fleet = found.get(0);
            var order = fleet.getCurrentAssignment();
            if (fleet.getBattle()!=null || order==null || order.getAssignment()!=FleetAssignment.INTERCEPT
                    || order.getTarget()!=sector.getPlayerFleet()) return false;
            fleet.removeFirstAssignment();
            capture(sector,id,owner,mission,fleet);
            return true;
        }
        if (!NexMissionTravel.GuestPosition.available()) return false;
        for (var trigger : mission.getTriggers()) {
            var stages=trigger.getStages();
            if (!stages.equals(Set.of(ANewHope.Stage.GO_TO_VOLTURN)) && !stages.equals(Set.of(false,ANewHope.Stage.GO_TO_VOLTURN))
                    || !(trigger.getCondition() instanceof BaseHubMission.EnteredLocationChecker range)
                    || range.location != port.getStarSystem()) continue;
            int creation = CoopKallichorePatrol.uniqueAction(trigger,HubMissionWithTriggers.CreateFleetAction.class);
            int binding = CoopKallichorePatrol.uniqueAction(trigger,HubMissionWithTriggers.SetFleetMissionRefAction.class);
            int place = CoopKallichorePatrol.uniqueAction(trigger,HubMissionWithTriggers.PickLocationTowardsPlayerAction.class);
            int order = CoopKallichorePatrol.uniqueAction(trigger,HubMissionWithTriggers.OrderFleetInterceptPlayerAction.class);
            var actions = trigger.getActions();
            if (creation<0 || binding<0 || place<0 || order<0 || !STOCK_TYPO.equals(REF_KEY.get(actions.get(binding)))) continue;
            var create = (HubMissionWithTriggers.CreateFleetAction)actions.get(creation);
            if (create.params==null || !Factions.DIKTAT.equals(create.params.factionId) || !FleetTypes.PATROL_SMALL.equals(create.params.fleetType)) continue;
            trigger.setCondition(new TravellerRange(owner, range));
            actions.set(place,new NexMissionTravel.GuestPosition(owner,actions.get(place)));
            actions.set(order,new Follow(id,owner));
            assigned.put(id,owner);
            return true;
        }
        // A stock patrol previously turned away remains a completed obstacle in its original save.
        var global = sector.getMemoryWithoutUpdate();
        if (!global.getBoolean("$anh_diktatPatrolBluffed") && !global.getBoolean(HAND_MAN)) return false;
        assigned.put(id, owner);
        return true;
    }

    private boolean unstarted(ANewHope mission) {
        return sector.getMemoryWithoutUpdate().get(REF) == mission && mission.getCurrentStage() == null
                && !mission.isMissionCreationAborted() && mission.getResult() == null;
    }

    boolean release(String id, ANewHope mission, String owner) {
        if (!owner.equals(assigned.get(id)) || locked(id)) return false;
        if (rebind(id, mission, null)) return true;
        var flags = sector.getMemoryWithoutUpdate();
        if (!patrols.containsKey(id) && !flags.getBoolean("$anh_diktatPatrolBluffed") && !flags.getBoolean(HAND_MAN)) return false;
        assigned.put(id, "");
        return true;
    }

    private boolean rebind(String id, ANewHope mission, String owner) {
        for (var trigger : mission.getTriggers()) {
            if (!(trigger.getCondition() instanceof TravellerRange range)) continue;
            var actions = trigger.getActions();
            int place = CoopKallichorePatrol.uniqueAction(trigger, NexMissionTravel.GuestPosition.class);
            int order = CoopKallichorePatrol.uniqueAction(trigger, Follow.class);
            if (place < 0 || order < 0 || !id.equals(((Follow)actions.get(order)).id())) continue;
            var placement = (NexMissionTravel.GuestPosition) actions.get(place);
            trigger.setCondition(new TravellerRange(owner, range.stock()));
            actions.set(place, new NexMissionTravel.GuestPosition(owner, placement.original()));
            actions.set(order, new Follow(id, owner));
            assigned.put(id, owner == null ? "" : owner);
            return true;
        }
        return false;
    }

    private record TravellerRange(String actor, BaseHubMission.EnteredLocationChecker stock) implements BaseHubMission.ConditionChecker {
        @Override public boolean conditionsMet() {
            var fleet=NexMissionTravel.returnActor(Global.getSector(),actor);
            return fleet != null && fleet.isAlive() && !fleet.isDespawning() && fleet.getContainingLocation()==stock.location;
        }
    }

    private record Follow(String id,String owner) implements TriggerAction {
        @Override public void doAction(TriggerActionContext context) {
            if (context.mission instanceof ANewHope mission) capture(Global.getSector(),id,owner,mission,context.fleet);
        }
    }

    private static void capture(SectorAPI sector,String id,String owner,ANewHope mission,CampaignFleetAPI fleet) {
        if (owner==null || !exact(mission,fleet)) return;
        var adapter=new VolturnInterception(sector,null);
        if (adapter.patrols.putIfAbsent(id,fleet)!=null) return;
        adapter.assigned.put(id,owner);
        fleet.getMemoryWithoutUpdate().set(REF,mission);
        CoopMissionPursuit.bind(fleet,owner,1000);
    }

    private static boolean exact(ANewHope mission,CampaignFleetAPI fleet) {
        return fleet!=null && fleet.isAlive() && !fleet.isDespawning() && fleet.getFaction()!=null
                && fleet.getMemoryWithoutUpdate()!=null && Factions.DIKTAT.equals(fleet.getFaction().getId())
                && fleet.getMemoryWithoutUpdate().getBoolean(STOCK_FLEET)
                && fleet.getMemoryWithoutUpdate().get(STOCK_TYPO)==mission;
    }

    private enum Answer {
        MAN("交出戴兜帽的乘客，保留其余乘客",8000,.05f,.02f,RepLevel.FRIENDLY,RepLevel.COOPERATIVE),
        ALL("移交全部乘客并结束乘客任务",15000,.1f,.03f,RepLevel.FRIENDLY,RepLevel.COOPERATIVE),
        BLUFF("花费 1 故事点，用伪造清单蒙混过去",0,-.01f,-.01f,RepLevel.SUSPICIOUS,RepLevel.SUSPICIOUS),
        SEARCH("接受搜查，按原版扣除本人舰船战备",0,-.05f,-.02f,RepLevel.SUSPICIOUS,RepLevel.SUSPICIOUS),
        REFUSE("拒绝盘查，准备迎战",0,-.1f,-.05f,RepLevel.SUSPICIOUS,RepLevel.SUSPICIOUS);

        final String label;
        final int credits;
        final float person, faction;
        final RepLevel personLimit, factionLimit;

        Answer(String label,int credits,float person,float faction,RepLevel personLimit,RepLevel factionLimit) {
            this.label=label;this.credits=credits;this.person=person;this.faction=faction;this.personLimit=personLimit;this.factionLimit=factionLimit;
        }
        String choice() { return "VOLTURN_PATROL_"+name(); }
        static Answer read(String key) { return Arrays.stream(values()).filter(value -> value.choice().equals(key)).findFirst().orElse(null); }
    }

    List<CareerBoard.Choice> choices(String id, Object intel, String actor) {
        if (!(intel instanceof ANewHope mission) || !actor.equals(assigned.get(id)) || !live(sector,mission)
                || outcomes.containsKey(id) || sector.getMemoryWithoutUpdate().getBoolean(HAND_ALL)) return List.of();
        var patrol = patrols.get(id);
        var fleet = CoopGuestMirrorHandle.current(actor);
        if (!exact(mission,patrol) || patrol.getBattle()!=null || patrol.getMemoryWithoutUpdate().getBoolean("$ignorePlayerCommRequests")
                || !NativeCareerMissions.near(fleet,patrol) || fleet==null || fleet.getBattle()!=null) return List.of();
        return Arrays.stream(Answer.values()).map(answer -> new CareerBoard.Choice(answer.choice(),answer.label)).toList();
    }

    NativeMissionChoice.NativeReply choose(String id, Object intel, String actor, String choice) {
        var answer=Answer.read(choice);
        if (answer==null) return null;
        if (choices(id,intel,actor).stream().noneMatch(item -> choice.equals(item.id()))) return new NativeMissionChoice.NativeReply("原伏尔图恩巡逻舰或乘客归属已变化");
        var patrol=patrols.get(id);
        var person=patrol.getCommander();
        if (person==null) return new NativeMissionChoice.NativeReply("未能确认原巡逻舰指挥官");
        String a=PersonalStoryStanding.payload(person,Factions.DIKTAT,answer.person,answer.personLimit);
        String b=PersonalStoryStanding.payload(null,Factions.DIKTAT,answer.faction,answer.factionLimit);
        if (a==null || b==null) return new NativeMissionChoice.NativeReply("原巡逻舰声望条款已变化");
        String action=UUID.randomUUID().toString();
        var row=new LinkedHashMap<String,Object>(Map.of("actor",actor,"answer",answer.name(),"action",action,"person",a,"faction",b));
        if (answer==Answer.BLUFF) {
            row.put("cost",new CareerTransfers.Effect("volturn."+action+".story",actor,NativeStoryPointReceipt.KIND,
                    BLUFF,patrol.getId(),-1).wire());
        } else if (answer==Answer.SEARCH) {
            long seed=(Misc.getSalvageSeed(patrol)+"anhDiktatPatrolSearch".hashCode())/321L;
            seed *= sector.getClock().getMonth()+10+patrol.getFleetPoints()*.4f*3f*10f;
            row.put("cost",new CareerTransfers.Effect("volturn."+action+".search",actor,SEARCH,"",
                    json(List.of(Integer.toString(patrol.getFleetPoints()),Long.toString(seed))),1).wire());
        }
        row.put("state",row.containsKey("cost")?"PAY":"COMMIT");
        outcomes.put(id,json(row));
        advance(id,(ANewHope)intel,row);
        return new NativeMissionChoice.NativeReply("已登记本人与原巡逻舰的处置");
    }

    void advance(Map<String,IntelInfoPlugin> missions) {
        for (var entry : List.copyOf(outcomes.entrySet())) if (missions.get(entry.getKey()) instanceof ANewHope mission)
            advance(entry.getKey(),mission,CoopJson.parseObject(entry.getValue()));
    }

    boolean reviewable(String id, String actor) {
        String raw = outcomes.get(id);
        if (raw == null) return false;
        var row = CoopJson.parseObject(raw);
        if (!actor.equals(row.get("actor"))) return false;
        if ("REVIEW".equals(row.get("state"))) return true;
        if (!"PAY".equals(row.get("state")) || !row.containsKey("cost")) return false;
        var cost = CareerTransfers.Effect.parse(coop.compat.CoopNexCommandLedger.map(row.get("cost")));
        return "REVIEW".equals(transfers.status(cost.id())) || NativeStoryPointReceipt.KIND.equals(cost.kind())
                && List.of("REVIEW", "REFUSED").contains(transfers.status(NativeStoryPointReceipt.refund(cost).id()));
    }

    void recheck(String id, ANewHope mission) {
        var row = CoopJson.parseObject(outcomes.get(id));
        if (!row.get("actor").equals(assigned.get(id))) return;
        if (row.containsKey("cost")) {
            var cost = CareerTransfers.Effect.parse(coop.compat.CoopNexCommandLedger.map(row.get("cost")));
            transfers.recheck(cost);
            if (NativeStoryPointReceipt.KIND.equals(cost.kind())) transfers.recheck(NativeStoryPointReceipt.refund(cost));
            row.put("state", "PAY");
        } else {
            row.put("state", "COMMIT");
        }
        outcomes.put(id,json(row));
        advance(id, mission, row);
    }

    private void advance(String id, ANewHope mission, Map<String,Object> row) {
        String actor=(String)row.get("actor"), state=(String)row.get("state"), action=(String)row.get("action");
        if ("DONE".equals(state) || "REVIEW".equals(state)) return;
        var answer=Answer.valueOf((String)row.get("answer"));
        var patrol=patrols.get(id);
        var global=sector.getMemoryWithoutUpdate();
        boolean valid=live(sector,mission) && exact(mission,patrol) && actor.equals(assigned.get(id));
        if ("PAY".equals(state)) {
            var cost=CareerTransfers.Effect.parse(coop.compat.CoopNexCommandLedger.map(row.get("cost")));
            if (valid) transfers.queue(cost);
            if (!transfers.isQueued(cost.id()) || "REFUSED".equals(transfers.status(cost.id()))) { outcomes.remove(id); return; }
            if (!"APPLIED".equals(transfers.status(cost.id()))) return;
            if (!valid && answer==Answer.BLUFF) {
                var refund=NativeStoryPointReceipt.refund(cost);
                transfers.queue(refund);
                if ("APPLIED".equals(transfers.status(refund.id()))) outcomes.remove(id);
                return;
            }
            row.put("state","COMMIT");
            outcomes.put(id,json(row));
        }
        if (valid) {
            var flags=patrol.getMemoryWithoutUpdate();
            if (patrol.getBattle()!=null) return;
            Misc.makeUnimportant(patrol,REF);
            if (answer==Answer.REFUSE) {
                global.set("$anh_diktatPatrolHostile",true);
                flags.set("$ignorePlayerCommRequests",true,1);
                Misc.setFlagWithReason(flags,MemFlags.MEMORY_KEY_MAKE_HOSTILE,"anh",true,-1);
                Misc.setFlagWithReason(flags,MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE,"anh",true,-1);
            } else {
                patrol.removeScriptsOfClass(CoopMissionPursuit.class);
                if (!flags.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN))
                    Misc.giveStandardReturnToSourceAssignments(patrol,true);
                Misc.clearFlag(flags,MemFlags.MEMORY_KEY_MAKE_HOSTILE);
                flags.unset(MemFlags.MEMORY_KEY_MAKE_HOSTILE);
                Misc.clearFlag(flags,MemFlags.MEMORY_KEY_MAKE_HOSTILE_WHILE_TOFF);
                flags.unset(MemFlags.MEMORY_KEY_MAKE_HOSTILE_WHILE_TOFF);
                flags.set(MemFlags.MEMORY_KEY_AVOID_PLAYER_SLOWLY,true);
                flags.set("$ignorePlayerCommRequests",true);
                Misc.setFlagWithReason(flags,MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE,"anh",true,-1);
                if (answer==Answer.MAN) global.set(HAND_MAN,true);
                if (answer==Answer.ALL) {
                    global.set(HAND_ALL,true);
                    global.set("$anh_completed",true);
                    mission.checkStageChangesAndTriggers(null,null);
                }
                if (answer==Answer.BLUFF) global.set("$anh_diktatPatrolBluffed",true);
            }
        }
        // Handing everyone over ends the native mission before the separate patrol reward is earned.
        if (answer==Answer.ALL && global.getBoolean(HAND_ALL)) {
            if (mission.getCurrentStage()!=ANewHope.Stage.COMPLETED) return;
            valid=true;
        }
        if (valid) {
            row.put("native","confirmed");
            outcomes.put(id,json(row));
        }
        if (!"confirmed".equals(row.get("native"))) {
            row.put("state","REVIEW");outcomes.put(id,json(row));return;
        }
        transfers.queue(new CareerTransfers.Effect(action+".storyrep.0",actor,PersonalStoryStanding.KIND,"",(String)row.get("person"),1));
        transfers.queue(new CareerTransfers.Effect(action+".storyrep.1",actor,PersonalStoryStanding.KIND,"",(String)row.get("faction"),1));
        if (answer.credits>0) transfers.queue(new CareerTransfers.Effect(action+".patrol.credits",actor,"CREDITS","","",answer.credits));
        row.put("state","DONE");
        outcomes.put(id,json(row));
    }

    static boolean validSearch(String id,String item,String raw,int amount) {
        if (amount!=1 || !item.isEmpty() || !id.matches("volturn\\.[a-f0-9-]{36}\\.search")) return false;
        try {
            if (!(CoopJson.parse(raw) instanceof List<?> data) || data.size()!=2) return false;
            float points=Float.parseFloat((String)data.get(0));
            Long.parseLong((String)data.get(1));
            return Float.isFinite(points) && points>0 && points<=3000;
        } catch (RuntimeException invalid) { return false; }
    }

    static String search(CareerTransfers.Effect effect,String hash,CampaignFleetAPI fleet,Map<String,String> receipts) {
        var sector=Global.getSector();
        if (sector==null || fleet==null || sector.getPlayerFleet()!=fleet || fleet.getBattle()!=null) return "WAIT";
        if (hash.equals(receipts.get(effect.id()))) return "APPLIED";
        if (receipts.containsKey(effect.id())) return "REVIEW";
        var terms=(List<?>)CoopJson.parse(effect.payload());
        receipts.put(effect.id(),"applying:"+hash);
        ApplyCRDamage.applyCRDamage(fleet,Float.parseFloat((String)terms.get(0))*.4f,3,"巡逻舰强行搜查",null,
                Misc.getRandom(Long.parseLong((String)terms.get(1)),7));
        receipts.put(effect.id(),hash);
        return "APPLIED";
    }
}
