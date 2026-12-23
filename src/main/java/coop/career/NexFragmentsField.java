package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI.EncounterOption;
import com.fs.starfarer.api.campaign.ai.FleetAssignmentDataAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.RepairGantry;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Stats;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.procgen.themes.SalvageEntityGeneratorOld;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.SalvageEntity;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.BaseSalvageSpecial;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import exerelin.campaign.intel.missions.remnant.RemnantFragments;
import exerelin.campaign.intel.missions.remnant.RemnantQuestUtils;

import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static coop.compat.CoopNexCommandLedger.json;
import static exerelin.campaign.intel.missions.remnant.RemnantFragments.Stage;

/** Guest visits and combat results for the original Remnant Fragments mission. */
final class NexFragmentsField {
    static final String PREFIX=NexMissionWork.PREFIX+"fragmentsField.";
    static final String REF="$nex_remFragments_ref";
    private static final String SHIP="$nex_remFragments_mothership";
    private static final String CAN_SALVAGE="$nex_remFragments_canSalvage";
    private static final String ROUTED="$coopFragmentsPursuit";
    private static final VarHandle POINT=NexMissionSite.field(RemnantFragments.class,"point1",SectorEntityToken.class);
    private static final VarHandle HULL=NexMissionSite.field(RemnantFragments.class,"mothership",SectorEntityToken.class);
    private static final VarHandle ATTACKER=NexMissionSite.field(RemnantFragments.class,"attacker",CampaignFleetAPI.class);
    private static final VarHandle CORE=NexMissionSite.field(RemnantFragments.class,"aiCore",String.class);
    private static final VarHandle STRENGTH=NexMissionSite.field(RemnantFragments.class,"attackerBaseFP",float.class);
    private static final VarHandle DEPLOYED=NexMissionSite.field(RemnantFragments.class,"shardsDeployed",boolean.class);
    private static final Set<String> STOCK=Set.of("nex_remFragments_engineerConvoDistress","nex_remFragments_engineerConvoNoDistress",
            "nex_remFragments_engineerConvoEvacuate","nex_remFragments_engineerConvoEvacuateAlt","nex_remFragments_engineerConvoNoAI",
            "nex_remFragments_engineerConvoHack","nex_remFragments_engineerConvoHackAI","nex_remFragments_engineerConvoThreaten",
            "nex_remFragments_engineerConvoAlpha","nex_remFragments_engineerConvoBeta","nex_remFragments_engineerConvoGamma",
            "nex_remFragments_engineerConvo9","nex_remFragments_attackerConvoTT_paymentAccept","nex_remFragments_spawnShards",
            "nex_remFragments_salvage1","nex_remFragments_salvage2","nex_remFragments_salvage3","coopNexFragmentsNode");
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Map<String,IntelInfoPlugin> missions;
    private final Map<String,String> owners, watch, rewards, battleOwners;
    private final NexFragmentsLoot salvage;
    private final Map<String,String> room, support, handoffs, absences;
    private final Supplier<Map<String,String>> participants;
    private final Predicate<String> connected;
    private final LongSupplier now, grace;
    record Reward(int credits,int xp,String reputation) {
        String encode(){return json(List.of(credits,xp,reputation));}
        static Reward read(String raw) {
            var list=(List<?>)CoopJson.parse(raw);
            return new Reward(((Number)list.get(0)).intValue(),((Number)list.get(1)).intValue(),(String)list.get(2));
        }
    }

    NexFragmentsField(SectorAPI sector,String host,CareerTransfers transfers,Map<String,IntelInfoPlugin> missions,Map<String,String> owners,
                      Supplier<Map<String,String>> participants,Predicate<String> connected,LongSupplier now,LongSupplier grace){
        this.sector=sector;this.host=host;this.transfers=transfers;this.missions=missions;this.owners=owners;
        this.participants=participants;this.connected=connected;this.now=now;this.grace=grace;
        watch=CareerBoard.table(sector.getPersistentData(),"remnantFragmentsTrack");
        salvage=new NexFragmentsLoot(sector,transfers);
        rewards=CareerBoard.table(sector.getPersistentData(),"remnantFragmentsRewards");
        battleOwners=CareerBoard.table(sector.getPersistentData(),"remnantFragmentsBattleOwners");
        room=CareerBoard.table(sector.getPersistentData(),"remnantFragmentsControlRoom");
        support=CareerBoard.table(sector.getPersistentData(),"remnantFragmentsSupport");
        handoffs=CareerBoard.table(sector.getPersistentData(),"remnantFragmentsHandoffs");
        absences=CareerBoard.table(sector.getPersistentData(),"remnantFragmentsAbsences");
    }
    static boolean stock(String option){return option!=null && STOCK.contains(option);}
    static boolean locked(SectorAPI sector,String id){
        var raw=CareerBoard.table(sector.getPersistentData(),"remnantFragmentsSalvage").get(id);
        if (raw==null) return false;
        try {
            var receipt=CoopJson.parseObject(raw);
            return "PAY".equals(receipt.get("phase")) || !(receipt.get("cargo") instanceof List<?>);
        }
        catch (RuntimeException damaged) {return true;}
    }
    static Reward savedReward(SectorAPI sector,String id){
        String raw=CareerBoard.table(sector.getPersistentData(),"remnantFragmentsRewards").get(id);
        return raw==null?null:Reward.read(raw);
    }

    record Control(String actor, boolean distress, boolean opened, CareerTransfers.Effect pending, boolean failedTech) {
        String wire() { return json(List.of(actor, distress ? 1 : 0, opened ? 1 : 0, pending == null ? Map.of() : pending.wire(), failedTech ? 1 : 0)); }
        static Control read(String saved) {
            if (saved == null) return null;
            var row = (List<?>) CoopJson.parse(saved);
            var effect = coop.compat.CoopNexCommandLedger.map(row.get(3));
            return new Control((String) row.get(0), ((Number) row.get(1)).intValue()!=0, ((Number) row.get(2)).intValue()!=0,
                    effect.isEmpty() ? null : CareerTransfers.Effect.parse(effect), row.size()>4 && ((Number)row.get(4)).intValue()!=0);
        }
    }

    boolean managed(Object mission) {
        return mission instanceof RemnantFragments fragments && missions.entrySet().stream()
                .anyMatch(row -> row.getValue() == mission
                        && (rewards.containsKey(row.getKey()) || manages(row.getKey(),fragments,owners.get(row.getKey()))));
    }

    static boolean original(Object mission) {
        return mission instanceof RemnantFragments fragments && fragments.getClass() == RemnantFragments.class
                && NexMissionWork.REMNANT_FRAGMENTS.equals(fragments.getMissionId())
                && fragments.getPerson() != null && RemnantQuestUtils.PERSON_DISSONANT.equals(fragments.getPerson().getId());
    }

    String accept(String actor, RemnantFragments mission, BaseMissionHub hub) {
        if (!original(mission) || mission.getCurrentStage() != null || mission.getHub() != hub
                || mission.isMissionCreationAborted() || sector.getMemoryWithoutUpdate().get(REF) != mission
                || !hub.getOfferedMissions().contains(mission)
                || hub.getOfferedMissions().stream().filter(offer -> NexMissionWork.REMNANT_FRAGMENTS.equals(offer.getMissionId())).count() != 1)
            return "异响的原生母舰委托已变化";
        String id = NativeCareerMissions.registerOwnedMission(sector.getPersistentData(),mission,actor);
        if (id == null) return "这份委托已归另一位执行人";
        NexMissionTravel.bind(mission,actor);
        try {
            hub.accept(null,null,NexMissionWork.REMNANT_FRAGMENTS);
        } catch (RuntimeException | LinkageError late) {
            coop.util.CoopLog.warn(getClass(),"Read back the native Remnant Fragments acceptance",late);
        }
        if (mission.getCurrentStage() != Stage.GO_TO_SYSTEM || !sector.getIntelManager().hasIntel(mission))
            return "原生母舰委托的接取结果待核对";
        return "已接取破碎之物，请前往原调查星系";
    }

    Map<String,Object> state(String actor,Object deployment) {
        for (var entry : missions.entrySet()) if (entry.getValue() instanceof RemnantFragments mission) {
            String id=entry.getKey(), target="";
            var saved=support.get(id);
            if (saved!=null) {
                var permit=CareerTransfers.Effect.parse(CoopJson.parseObject(saved));
                var order=NexFragmentsSupport.Order.read(permit.payload());
                if (actor.equals(order.actor()) && NexFragmentsSupport.matchesDeployment(sector.getPersistentData(),actor,order.target(),deployment)) {
                    DEPLOYED.set(mission,true);
                    sector.getMemoryWithoutUpdate().set("$nex_remFragments_deployedShards",true);
                }
                if (actor.equals(order.actor()) && mission.getCurrentStage()==Stage.BATTLE) target=order.target();
            }
            if (!actor.equals(owners.get(id)) && !actor.equals(handoffs.get(id)) || mission.isEnded() || mission.isEnding()
                    || !(mission.getCurrentStage() instanceof Stage stage)) continue;
            var site=switch (stage) {
                case GO_TO_SYSTEM -> (SectorEntityToken)POINT.get(mission);
                case FOLLOW_MOTHERSHIP, SALVAGE_MOTHERSHIP -> hull(mission);
                case BATTLE -> attacker(mission);
                case RETURN -> mission.getData(stage).important.stream().filter(mark -> "$nex_remFragments_return".equals(mark.flag))
                        .map(mark -> mark.person!=null && mark.person.getMarket()!=null?mark.person.getMarket().getPrimaryEntity():mark.entity)
                        .filter(java.util.Objects::nonNull).findFirst().orElse(null);
                default -> null;
            };
            if (site!=null && site.isAlive() && site.getContainingLocation()!=null && site.getLocation()!=null) {
                return Map.of("target",target,"scene",NexFragmentsSupport.Scene.of(site).wire(),
                        "title","破碎之物 · "+site.getName());
            }
            if (!target.isEmpty()) return Map.of("target",target);
        }
        return Map.of("target","");
    }
    private Reward preserveReward(String id,RemnantFragments mission) {
        var terms=savedReward(sector,id);
        if (terms!=null) return terms;
        String rep=CoopGuestMilitaryBountyStanding.nativeTerms(mission);
        if (rep==null) return null;
        terms=new Reward(mission.getCreditsReward(),mission.getXPReward(),rep);
        rewards.put(id,terms.encode());
        mission.setCreditReward(0);mission.setXPReward(0);mission.setRepFactionChangesNone();mission.setRepPersonChangesNone();
        mission.setDoNotAutoAddPotentialContactsOnSuccess();
        return terms;
    }
    private boolean manages(String id,RemnantFragments mission,String actor){
        return actor!=null && !host.equals(actor) && actor.equals(owners.get(id)) && !mission.isEnded() && !mission.isEnding()
                && mission.getResult()==null && sector.getMemoryWithoutUpdate().get(REF)==mission;
    }
    private CampaignFleetAPI visitor(String actor){
        var fleet=host.equals(actor)?sector.getPlayerFleet():CoopGuestMirrorHandle.current(actor);
        return fleet!=null && fleet.isAlive() && !fleet.isDespawning() && !fleet.isInHyperspaceTransition() && fleet.getBattle()==null?fleet:null;
    }
    private static boolean at(CampaignFleetAPI actor,SectorEntityToken site){
        return site!=null && site.isAlive() && NativeCareerMissions.near(actor,site);
    }
    private static SectorEntityToken hull(RemnantFragments mission){
        return (SectorEntityToken)HULL.get(mission);
    }
    private static CampaignFleetAPI attacker(RemnantFragments mission){
        return (CampaignFleetAPI)ATTACKER.get(mission);
    }
    private static boolean liveHull(SectorEntityToken ship){
        return ship!=null && ship.isAlive() && Entities.DERELICT_MOTHERSHIP.equals(ship.getCustomEntityType())
                && ship.getMemoryWithoutUpdate().getBoolean(SHIP);
    }

    private CareerBoard.Card card(String id,RemnantFragments mission,String actor){
        if (mission.getCurrentStage()==Stage.SALVAGE_MOTHERSHIP && rewards.containsKey(id)) return salvageCard(id,mission,actor);
        if (!manages(id,mission,actor) || locked(sector,id)) return null;
        var fleet=visitor(actor);
        if (fleet==null) return null;
        var result=new ArrayList<CareerBoard.Choice>();
        SectorEntityToken site=null;
        if (mission.getCurrentStage()==Stage.GO_TO_SYSTEM && POINT.get(mission) instanceof SectorEntityToken point
                && at(fleet,point) && point.getMemoryWithoutUpdate().getBoolean("$nex_remFragments_target")) {
            site=point;result.add(new CareerBoard.Choice("TRACK","调查原残骸并追踪母舰"));
        } else if (mission.getCurrentStage()==Stage.FOLLOW_MOTHERSHIP && liveHull(hull(mission)) && at(fleet,hull(mission))) {
            site=hull(mission);
            controlChoices(Control.read(room.get(id)),result);
        } else if (mission.getCurrentStage()==Stage.BATTLE && at(fleet,attacker(mission))
                && attacker(mission).getBattle()==null) {
            site=attacker(mission);
            if (CORE.get(mission)!=null && liveHull(hull(mission)) && NexFragmentsSupport.Scene.of(hull(mission)).close(fleet,100)
                    && !support.containsKey(id)) result.add(new CareerBoard.Choice("DEPLOY","请求启动母舰增援并继续迎战"));
            if (!support.containsKey(id) && Factions.TRITACHYON.equals(attacker(mission).getFaction().getId())) {
                int multiplier=offer(attacker(mission),fleet);
                var saved=savedReward(sector,id);
                int credits=saved==null?mission.getCreditsReward():saved.credits();
                if (multiplier>=0) result.add(new CareerBoard.Choice("BUYOUT."+multiplier,
                        "把母舰交给速子科技并终止委托，报酬 "+(long)credits*multiplier+" 信用点"));
            }
        } else if (mission.getCurrentStage()==Stage.SALVAGE_MOTHERSHIP && !salvage.exists(id)
                && liveHull(hull(mission)) && at(fleet,hull(mission)) && hull(mission).getMemoryWithoutUpdate().getBoolean(CAN_SALVAGE)) {
            site=hull(mission);result.add(new CareerBoard.Choice("SALVAGE","回收原母舰的打捞物并返回报告"));
        }
        return site==null || result.isEmpty()?null:CareerBoard.Card.of(PREFIX+id,11,"破碎之物 · "+site.getName(),mission.getCurrentStage().toString(),
                actor,site.getId(),"可处理",site.getId(),result);
    }

    static void controlChoices(Control state,List<CareerBoard.Choice> choices) {
        if (state==null) {
            choices.add(new CareerBoard.Choice("TT_CONTROL","确认求救信号已发出，调查母舰控制室"));
            choices.add(new CareerBoard.Choice("PATH_CONTROL","确认未发送求救信号，调查母舰控制室"));
            choices.add(new CareerBoard.Choice("TT","迎战速子科技，暂不启动增援"));
            choices.add(new CareerBoard.Choice("PATH","迎战左径，暂不启动增援"));
            choices.add(new CareerBoard.Choice("EVAC_TT","确认发过求救信号，撤出人员并摧毁母舰"));
            choices.add(new CareerBoard.Choice("EVAC_PATH","确认没有求救信号，撤出人员并摧毁母舰"));
        } else if (state.pending()==null) {
            if (state.failedTech() && !state.opened()) {
                choices.add(new CareerBoard.Choice("THREAT","破解失败。用 1 故事点迫使工程师开启控制室"));
                choices.add(new CareerBoard.Choice("EVAC","撤出人员并摧毁母舰"));
                return;
            }
            if (state.opened()) {
                choices.add(new CareerBoard.Choice(Commodities.ALPHA_CORE,"接入本舰队的阿尔法核心"));
                choices.add(new CareerBoard.Choice(Commodities.BETA_CORE,"接入本舰队的贝塔核心"));
                choices.add(new CareerBoard.Choice("GAMMA","接入母舰里的伽马核心"));
            } else {
                choices.add(new CareerBoard.Choice("TECH","用本人的技术技能破解控制系统"));
                choices.add(new CareerBoard.Choice("AI","用本舰队的阿尔法或贝塔核心破解"));
                choices.add(new CareerBoard.Choice("THREAT","用 1 故事点迫使工程师开启控制室"));
            }
            choices.add(new CareerBoard.Choice("WITHOUT","不使用增援，继续迎战"));
            choices.add(new CareerBoard.Choice("EVAC","撤出人员并摧毁母舰"));
        }
    }

    private CareerBoard.Card salvageCard(String id,RemnantFragments mission,String actor) {
        var site=hull(mission);
        if (!liveHull(site) || !site.getMemoryWithoutUpdate().getBoolean(CAN_SALVAGE) || salvage.exists(id)) return null;
        String holder=owners.get(id);
        if (holder==null || mission.isEnded() || mission.isEnding() || mission.getResult()!=null
                || sector.getMemoryWithoutUpdate().get(REF)!=mission) return null;
        var choices=new ArrayList<CareerBoard.Choice>();
        if (holder.equals(actor)) {
            if (at(visitor(actor),site)) choices.add(new CareerBoard.Choice("SALVAGE","回收原母舰的打捞物并返回报告"));
            participants.get().forEach((seat,name) -> {
                if (!holder.equals(seat) && connected.test(seat)) choices.add(new CareerBoard.Choice("PASS."+seat,"允许「"+name+"」接手打捞"));
            });
        } else if (connected.test(actor) && at(visitor(actor),site) && mayRecover(actor,holder,handoffs.get(id),
                connected.test(holder),Long.parseLong(absences.getOrDefault(id,"0")),now.getAsLong(),grace.getAsLong())) {
            choices.add(new CareerBoard.Choice("SALVAGE","接手打捞同一母舰并返回报告"));
        }
        return choices.isEmpty()?null:CareerBoard.Card.of(PREFIX+id,11,"破碎之物 · "+site.getName(),"打捞权与返程交接",
                actor,site.getId(),"可处理",holder,choices);
    }

    static boolean mayRecover(String actor,String holder,String assigned,boolean holderOnline,long absent,long now,long grace) {
        return !actor.equals(holder) && (actor.equals(assigned)
                || !holderOnline && ResearchCustody.graceElapsed(absent,now,grace));
    }
    List<CareerBoard.Card> cards(String actor){
        var cards=new ArrayList<>(salvage.cards(actor));
        missions.forEach((id,intel)->{
            if (intel instanceof RemnantFragments mission) {
                var available=card(id,mission,actor);
                if (available!=null) cards.add(available);
            }
        });
        return cards;
    }
    String choose(String actor,CareerBoard.Card expected,String option){
        if (expected.id().startsWith(NexFragmentsLoot.PREFIX)) return salvage.recheck(actor,expected,option);
        String id=expected.id().substring(PREFIX.length());
        if (!(missions.get(id) instanceof RemnantFragments mission)) return "原余晖委托已结束";
        var current=card(id,mission,actor);
        if (current==null || !current.equals(expected) || !current.choices().stream().anyMatch(c -> option.equals(c.id())))
            return "原母舰、拦截舰或执行人已变化";
        if (preserveReward(id,mission)==null) return "无法核对原委托人的报酬条款";
        if ("TRACK".equals(option)) {
            NativeIndependentStory.call(mission,"pursue_mothership");
        } else if ("SALVAGE".equals(option)) {
            var cargo=loot(hull(mission),visitor(actor),actor,id);
            if (cargo==null) return "原母舰的物品回执暂时无法生成";
            owners.put(id,actor);
            handoffs.remove(id);
            absences.remove(id);
            salvage.start(id,actor,cargo);
            advanceGrant(id,mission);
        } else if (option.startsWith("PASS.")) {
            handoffs.put(id,option.substring("PASS.".length()));
        } else if ("DEPLOY".equals(option)) {
            authorizeSupport(id,mission,actor);
        } else if (option.startsWith("BUYOUT.")) {
            return buyout(id,mission,actor,Integer.parseInt(option.substring("BUYOUT.".length())));
        } else {
            control(id,mission,actor,option);
        }
        return "已登记本人对原母舰的处置";
    }

    private void control(String id,RemnantFragments mission,String actor,String option) {
        var before=Control.read(room.get(id));
        if (option.endsWith("_CONTROL")) {
            room.put(id,new Control(actor,"TT_CONTROL".equals(option),false,null,false).wire());
        } else if (Set.of("AI","TECH","THREAT",Commodities.ALPHA_CORE,Commodities.BETA_CORE).contains(option)) {
            String scene=NexFragmentsSupport.Scene.of(hull(mission)).wire();
            String key="fragments-room."+UUID.randomUUID();
            var effect="THREAT".equals(option)
                    ?new CareerTransfers.Effect(key+".story",actor,NativeStoryPointReceipt.KIND,NexFragmentsSupport.STORY,scene,-1)
                    :new CareerTransfers.Effect(key+".proof",actor,NexFragmentsSupport.CHECK,option,scene,1);
            room.put(id,new Control(actor,before.distress(),before.opened(),effect,before.failedTech()).wire());
            transfers.queue(effect);
        } else {
            if ("GAMMA".equals(option)) NativeIndependentStory.call(mission,"plugGamma");
            startBattle(id,mission,before==null?option.endsWith("TT"):before.distress(),option.startsWith("EVAC"));
        }
    }

    private void startBattle(String id,RemnantFragments mission,boolean distress,boolean leave) {
        NativeIndependentStory.call(mission,distress?"setDistress":"setNoDistress");
        NativeIndependentStory.call(mission,leave?"evacuate":"battle");
        room.remove(id);
    }

    private void advanceControl(String id,RemnantFragments mission) {
        var state=Control.read(room.get(id));
        if (state==null || state.pending()==null) return;
        var effect=state.pending();
        transfers.queue(effect);
        String receipt=transfers.status(effect.id());
        if ("PENDING".equals(receipt) || "REVIEW".equals(receipt)) return;
        boolean story=NativeStoryPointReceipt.KIND.equals(effect.kind());
        if (mission.getCurrentStage()!=Stage.FOLLOW_MOTHERSHIP || !state.actor().equals(owners.get(id)) || !liveHull(hull(mission))) {
            if (story && "APPLIED".equals(receipt)) transfers.queue(NativeStoryPointReceipt.refund(effect));
            room.remove(id);
        } else if ("REFUSED".equals(receipt) || NexFragmentsSupport.techFailureReceipt(effect,receipt)) {
            room.put(id,new Control(state.actor(),state.distress(),state.opened(),null,
                    state.failedTech() || NexFragmentsSupport.techFailureReceipt(effect,receipt)).wire());
        } else if (state.opened()) {
            NativeIndependentStory.call(mission,Commodities.ALPHA_CORE.equals(effect.item())?"plugAlpha":"plugBeta");
            startBattle(id,mission,state.distress(),false);
        } else {
            if (story) transfers.queue(new CareerTransfers.Effect(effect.id().replace(".story",".threat"),
                    state.actor(),NexFragmentsSupport.TRAIT,"$ethosRuthless","",1));
            room.put(id,new Control(state.actor(),state.distress(),true,null,state.failedTech()).wire());
        }
    }

    private void authorizeSupport(String id,RemnantFragments mission,String actor) {
        int shards=Math.max(2,Math.min(RemnantFragments.MAX_SHARDS,(int)((float)STRENGTH.get(mission)/45f)));
        var order=new NexFragmentsSupport.Order(attacker(mission).getId(),actor,(String)CORE.get(mission),shards,
                mission.getGenRandom().nextLong(),NexFragmentsSupport.Scene.of(hull(mission)));
        var permit=new CareerTransfers.Effect("fragments-room."+UUID.randomUUID()+".shards",actor,NexFragmentsSupport.SUPPORT,"",order.wire(),1);
        support.put(id,json(permit.wire()));
        transfers.queue(permit);
    }

    private static int offer(CampaignFleetAPI patrol,CampaignFleetAPI actor){
        if (patrol.getAI()==null || actor==null) return -1;
        EncounterOption evaluate=patrol.getAI().pickEncounterOption(null,actor,true);
        return evaluate==null?-1:switch (evaluate){case DISENGAGE,HOLD_VS_STRONGER -> 2;case HOLD -> 1;case ENGAGE -> 0;};
    }
    private String buyout(String id,RemnantFragments mission,String actor,int multiplier){
        var patrol=attacker(mission);
        int amount=Math.toIntExact((long)savedReward(sector,id).credits()*multiplier);
        var commander=patrol.getCommander();
        String standing=commander==null || commander.getFaction()==null || multiplier==0?"":
                PersonalStoryStanding.payload(commander,commander.getFaction().getId(),multiplier==2?.05f:.02f,RepLevel.COOPERATIVE);
        watch.put(id,json(List.of(actor,"buyout",patrol.getId(),amount,standing==null?"":standing)));
        NativeIndependentStory.call(mission,"acceptedBribe");
        var flags=patrol.getMemoryWithoutUpdate();
        Misc.clearFlag(flags,MemFlags.MEMORY_KEY_MAKE_HOSTILE);
        flags.unset(MemFlags.MEMORY_KEY_MAKE_HOSTILE);
        Misc.setFlagWithReason(flags,MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE,"nex_remFragments",true,99999);
        Misc.giveStandardReturnToSourceAssignments(patrol,true);
        finishBuyout(id,mission,(List<?>)CoopJson.parse(watch.get(id)));
        return "已与原速子舰队确认移交";
    }
    private void finishBuyout(String id,RemnantFragments mission,List<?> receipt){
        if (mission.getCurrentStage()!=Stage.FAILED) return;
        String actor=(String)receipt.get(0);
        int amount=((Number)receipt.get(3)).intValue();
        if (amount>0) {
            transfers.queue(new CareerTransfers.Effect(id+".fragments.buyout",actor,"CREDITS","","",amount));
            transfers.queue(new CareerTransfers.Effect(id+".od.return.ethosMercenary",actor,NativeIndependentStory.ODDITY_ETHOS,"$ethosMercenary","",1));
        }
        String rep=(String)receipt.get(4);
        if (!rep.isBlank()) transfers.queue(new CareerTransfers.Effect(id+".storyrep.0",actor,PersonalStoryStanding.KIND,"",rep,1));
        failure(id,actor);
        watch.remove(id);
    }
    private void failure(String id,String actor){
        var saved=savedReward(sector,id);
        if (actor!=null && !host.equals(actor) && saved!=null)
            CoopGuestMilitaryBountyStanding.effects(id,actor,saved.reputation(),false,transfers::queue);
    }
    void advance(){
        salvage.advance();
        for (var entry:List.copyOf(missions.entrySet())) if (entry.getValue() instanceof RemnantFragments mission) {
            String id=entry.getKey(),actor=owners.get(id);
            advanceControl(id,mission);
            String permit=support.get(id);
            if (permit!=null) {
                var order=CareerTransfers.Effect.parse(CoopJson.parseObject(permit));
                if ("REFUSED".equals(transfers.status(order.id()))) support.remove(id);
            }
            if (actor!=null && mission.getCurrentStage()==Stage.SALVAGE_MOTHERSHIP && rewards.containsKey(id)) {
                long absent=ResearchCustody.absentSince(Long.parseLong(absences.getOrDefault(id,"0")),connected.test(actor),now.getAsLong());
                if (absent==0) absences.remove(id);
                else absences.put(id,Long.toString(absent));
            }
            if (salvage.waitingForReturn(id)) advanceGrant(id,mission);
            var old=watch.get(id);
            var marked=old==null?null:(List<?>)CoopJson.parse(old);
            if (marked!=null && "buyout".equals(marked.get(1))) {finishBuyout(id,mission,marked);continue;}
            if (mission.getCurrentStage()==Stage.FAILED) {
                String failed=marked==null?actor:(String)marked.get(0);
                failure(id,failed);
                continue;
            }
            if (!manages(id,mission,actor)) continue;
            if (mission.getCurrentStage()==Stage.GO_TO_SYSTEM && (marked==null || !actor.equals(marked.get(0)))) {
                NexMissionTravel.bind(mission,actor);
                watch.put(id,json(List.of(actor,"travel")));
            }
            var patrol=attacker(mission);
            if (patrol==null || mission.getCurrentStage()!=Stage.BATTLE && mission.getCurrentStage()!=Stage.RETURN) continue;
            if (preserveReward(id,mission)==null) continue;
            watch.put(id,json(List.of(actor,"patrol")));
            var current=battleOwners.get(id);
            var joined=current==null?new ArrayList<String>():new ArrayList<>(((List<?>)CoopJson.parse(current)).stream().map(String.class::cast).toList());
            if (!joined.contains(actor)) {joined.add(actor);battleOwners.put(id,json(joined));}
            sector.getListenerManager().removeListener(mission);
            Misc.removeDefeatTrigger(patrol,"Nex_RemFragments_AttackFleetDefeated");
            var fleet=visitor(actor);
            if (patrol.isAlive() && !patrol.isDespawning() && patrol.getBattle()==null && patrol.getAI()!=null)
                aim(mission,patrol,fleet,actor);
            if (mission.getCurrentStage()!=Stage.BATTLE) continue;
            if (liveHull(hull(mission)) && joined.stream().anyMatch(seat -> settledVictory(sector.getPersistentData(),seat,patrol.getId()))) {
                mission.reportFleetDefeated(null,null);
                watch.remove(id);
            } else if ((!patrol.isAlive() || patrol.isDespawning()) && (hull(mission)==null || !hull(mission).isAlive())) {
                mission.setCurrentStage(Stage.FAILED,null,null);
            }
        }
    }

    private void aim(RemnantFragments mission,CampaignFleetAPI patrol,CampaignFleetAPI fleet,String actor){
        var ai=patrol.getAI();
        if (sector.getPlayerFleet()!=null) ai.doNotAttack(sector.getPlayerFleet(),1);
        CoopGuestMirrorHandle.allCurrent().forEach((seat,other) -> { if (!actor.equals(seat)) ai.doNotAttack(other,1); });
        var flags=patrol.getMemoryWithoutUpdate();
        if (fleet==null) return;
        if (flags.get(ROUTED)==null && patrol.getContainingLocation()==fleet.getContainingLocation()) {
            float angle=mission.getGenRandom().nextFloat()*360;
            var pos=org.lazywizard.lazylib.MathUtils.getPointOnCircumference(fleet.getLocation(),Math.min(2000,fleet.getMaxSensorRangeToDetect(patrol)),angle);
            patrol.setLocation(pos.x,pos.y);
        }
        flags.set(ROUTED,actor);
        var current=ai.getAssignmentsCopy();
        if (current.stream().noneMatch(o -> o.getAssignment()==FleetAssignment.ATTACK_LOCATION && o.getTarget()!=fleet)) return;
        patrol.clearAssignments();
        for (FleetAssignmentDataAPI item:current) {
            var target=item.getAssignment()==FleetAssignment.ATTACK_LOCATION?fleet:item.getTarget();
            float remaining=item.getMaxDurationInDays()-item.getElapsedDays();
            if (remaining>0 && target!=null)
                patrol.addAssignment(item.getAssignment(),target,remaining,item.getActionText(),item.getOnCompletion());
        }
    }

    static boolean settledVictory(Map<String,Object> saved,String actor,String target){
        return CoopEncounterRounds.settledDefeats(saved,target).stream().anyMatch(fact -> {
            var round=CoopEncounterRounds.get(saved,fact.round());
            return round!=null && actor.equals(round.initiator()) && round.authority().equals(fact.authority())
                    && round.players().contains(actor) && round.targets().contains(target);
        });
    }

    private List<CareerTransfers.Effect> loot(SectorEntityToken site,CampaignFleetAPI fleet,String actor,String id){
        if (fleet==null || fleet.getStats()==null || fleet.getCargo()==null || !liveHull(site)) return null;
        var spec=SalvageEntityGeneratorOld.getSalvageSpec(Entities.DERELICT_MOTHERSHIP);
        if (spec==null) return null;
        var base=new ArrayList<>(spec.getDropValue());var rare=new ArrayList<>(spec.getDropRandom());
        base.addAll(site.getDropValue());rare.addAll(site.getDropRandom());
        var stats=fleet.getStats().getDynamic();
        float value=.25f+RepairGantry.getAdjustedGantryModifier(fleet,null,0);
        for (var entry:SalvageEntity.computeRequiredToSalvage(site).entrySet()) {
            if (entry.getValue()<=0) continue;
            float fraction=(int)fleet.getCargo().getCommodityQuantity(entry.getKey())/(float)entry.getValue();
            if (Commodities.HEAVY_MACHINERY.equals(entry.getKey())) value+=Math.round(Math.min(.75f,fraction)*100)/100f;
            else value*=Math.min(1,fraction);
        }
        for (String stat:List.of(Stats.SALVAGE_VALUE_MULT_FLEET_INCLUDES_RARE,Stats.SALVAGE_VALUE_MULT_FLEET_NOT_RARE))
            for (var mod:stats.getStat(stat).getFlatMods().values()) value+=Math.round(mod.value*100)/100f;
        var loot=SalvageEntity.generateSalvage(Misc.getRandom(site.getMemoryWithoutUpdate().getLong(MemFlags.SALVAGE_SEED),100),
                Math.max(0,value),stats.getValue(Stats.SALVAGE_VALUE_MULT_FLEET_INCLUDES_RARE),1,
                stats.getValue(Stats.FUEL_SALVAGE_VALUE_MULT_FLEET),base,rare);
        loot.addAll(BaseSalvageSpecial.getCombinedExtraSalvage(site));
        try {
            return SalvageAssets.manifest(loot,id+".fragments.loot.",actor);
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }
    private void advanceGrant(String id,RemnantFragments mission){
        salvage.track(id);
        if (!salvage.waitingForReturn(id)) return;
        var site=hull(mission);
        if (mission.getCurrentStage()==Stage.SALVAGE_MOTHERSHIP) {
            if (site!=null && site.isAlive()) site.addTag(Tags.NON_CLICKABLE);
            NativeIndependentStory.call(mission,"despawnShards");
        }
        var stage=mission.getCurrentStage();
        if (stage!=Stage.RETURN && stage!=Stage.COMPLETED) return;
        salvage.returned(id);
        if (site!=null && site.isAlive()) {
            site.getMemoryWithoutUpdate().unset(CAN_SALVAGE);
            Misc.fadeAndExpire(site);
        }
        salvage.advance();
    }
}
