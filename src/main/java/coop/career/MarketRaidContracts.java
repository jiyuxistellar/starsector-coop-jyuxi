package coop.career;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.listeners.GroundRaidObjectivesListener;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.graid.GroundRaidObjectivePlugin;
import com.fs.starfarer.api.impl.campaign.missions.*;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.AddRaidObjective.CustomRaidObjective;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD.RaidDangerLevel;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD.RaidType;
import coop.net.CoopJson;
import java.lang.invoke.*;
import java.util.*;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import static coop.compat.CoopNexCommandLedger.json;

final class MarketRaidContracts implements GroundRaidObjectivesListener {
    private static final String RAID="MISSION_PORT_RAID", RETURN="MISSION_PORT_RETURN";
    private static final String PARLEY="MISSION_PORT_PARLEY.";
    private static final String CUSTODY="MISSION_PORT_CUSTODY.", TAKE="MISSION_PORT_TAKE.";
    private static final String SHARE_HOST="MISSION_PORT_SHARE_HOST";
    private static final String TABLE="marketRaidContracts";
    private static final VarHandle CONNECTIONS;
    static {
        try {
            CONNECTIONS=MethodHandles.privateLookupIn(BaseHubMission.class,MethodHandles.lookup())
                    .findVarHandle(BaseHubMission.class,"connections",List.class);
        } catch (ReflectiveOperationException err) { throw new ExceptionInInitializerError(err); }
    }
    enum Contract {
        WAREHOUSE(DisruptCompetitorMission.class,"dcom","DISRUPT","DCOMRaidFinished"),
        JAIL(JailbreakMission.class,"jabr","JAILBREAK","JABRRaidFinished"),
        EXTRACTION(ExtractionMission.class,"extr","EXTRACT","extrRaidFinished");

        final String id, start, originalTrigger;
        final Class<?> type;
        final VarHandle market, danger, variation, price;
        Contract(Class<?> type,String id,String start,String trigger) {
            this.type=type;this.id=id;this.start=start;this.originalTrigger=trigger;
            try {
                var fields=MethodHandles.privateLookupIn(type,MethodHandles.lookup());
                market=fields.findVarHandle(type,"market",MarketAPI.class);
                danger="dcom".equals(id)?null:fields.findVarHandle(type,"danger",RaidDangerLevel.class);
                variation="extr".equals(id)?fields.findVarHandle(type,"variation",ExtractionMission.Variation.class):null;
                price="dcom".equals(id)?null:fields.findVarHandle(type,"storyCost",int.class);
            } catch (ReflectiveOperationException err) {throw new ExceptionInInitializerError(err);}
        }
        static Contract of(Object mission) {
            if(mission!=null) for(var c:values()) if(mission.getClass()==c.type) return c;
            return null;
        }
        MarketRaidObjective.Terms terms(BaseHubMission m) {
            var port=(MarketAPI)market.get(m);
            var difficulty=danger==null?DisruptCompetitorMission.RAID_DANGER:(RaidDangerLevel)danger.get(m);
            var mode=variation==null?null:variation.get(m);
            if(port==null || difficulty==null || this==EXTRACTION && mode==null || port.getId()==null || port.getFactionId()==null)return null;
            int xp=this==WAREHOUSE || this==EXTRACTION && mode!=ExtractionMission.Variation.COLONY?5000:3000;
            return new MarketRaidObjective.Terms(port.getId(),port.getFactionId(),difficulty,xp);
        }
        String ref(){return "$"+id+"_ref";}
    }
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Map<String,String> journal, owners, hostStarts;
    private final Function<String,CampaignFleetAPI> fleets;
    private final BiPredicate<String,String> docked;
    private final Predicate<String> connected;
    private final LongSupplier now, grace;

    MarketRaidContracts(SectorAPI sector,String host,CareerTransfers transfers,Function<String,CampaignFleetAPI> fleets,
                        BiPredicate<String,String> docked,Predicate<String> connected,LongSupplier now,LongSupplier grace) {
        this.sector=sector;this.host=host;this.transfers=transfers;this.fleets=fleets;this.docked=docked;
        this.connected=connected;this.now=now;this.grace=grace;
        var data=sector.getPersistentData();
        journal=CareerBoard.table(data,TABLE);owners=CareerBoard.table(data,"owners");
        hostStarts=CareerBoard.table(data,"marketRaidHostStarts");
    }
    boolean locked(String id){return journal.containsKey(id);}
    boolean active(String id){String raw=journal.get(id);return raw!=null && !"DONE".equals(CoopJson.parseObject(raw).get("state"));}
    private boolean real(MarketAPI market){return market!=null && market.isInEconomy() && sector.getEconomy()!=null && sector.getEconomy().getMarket(market.getId())==market;}
    private boolean present(String actor,MarketAPI port) {
        var fleet=fleets.apply(actor);
        return real(port) && ready(actor,fleet)
                && docked.test(actor,port.getId()) && NativeCareerMissions.near(fleet,port.getPrimaryEntity());
    }
    private boolean online(String actor) {return host.equals(actor) || connected.test(actor);}
    private boolean ready(String actor,CampaignFleetAPI fleet) {
        return online(actor) && fleet!=null && fleet.isAlive() && !fleet.isDespawning()
                && !fleet.isInHyperspaceTransition() && fleet.getBattle()==null;
    }
    private boolean live(BaseHubMission mission){return mission.getResult()==null && !mission.isEnded() && !mission.isEnding();}
    private static boolean openExtractionWindow(Contract contract,BaseHubMission mission) {
        return contract!=Contract.EXTRACTION || NativePassengerContracts.beforeDeadline(mission);
    }
    private static void isolate(BaseHubMission m){
        m.setCreditReward(0);m.setXPReward(0);m.setRepPersonChangesNone();m.setRepFactionChangesNone();m.setDoNotAutoAddPotentialContactsOnSuccess();
    }
    private void listen() {
        var lm=sector.getListenerManager();
        if(lm!=null && !lm.hasListenerOfClass(MarketRaidContracts.class))lm.addListener(this,true);
    }
    boolean assign(String id,BaseHubMission m,String actor) {
        var c=Contract.of(m);
        if(c==null || locked(id) || !live(m) || !openExtractionWindow(c,m) || !c.start.equals(String.valueOf(m.getCurrentStage())) || !id.equals(NativeCareerMissions.savedIdentity(sector,m)))return false;
        var port=(MarketAPI)c.market.get(m);
        if(!real(port) || port.getMemoryWithoutUpdate().get(c.ref())!=m || m.getPerson()==null || m.getPerson().getMemoryWithoutUpdate().get(c.ref())!=m)return false;
        var terms=c.terms(m);String rep=CoopGuestMilitaryBountyStanding.nativeTerms(m);
        if(terms==null || rep==null || m.getCreditsReward()<0 || m.getXPReward()<0)return false;
        if(!guardTransitions(id,c,m,port,false))return false;
        if(c==Contract.JAIL)NexMissionTravel.bindJailbreakReturn(m,actor);
        var e=new CareerTransfers.Effect("port.raid."+UUID.randomUUID(),actor,MarketRaidObjective.GRANT,c.id,terms.wire(),1);
        journal.put(id,json(Map.of("actor",actor,"state","OFFER","effect",e.wire(),"rep",rep,
                "credits",m.getCreditsReward(),"xp",m.getXPReward(),"protected","yes")));
        owners.put(id,actor);
        isolate(m);listen();return true;
    }
    void observe(String id,IntelInfoPlugin intel) {
        var c=Contract.of(intel);
        if(c==null || c==Contract.WAREHOUSE)return;
        var m=(BaseHubMission)intel;
        if(locked(id) || !host.equals(owners.getOrDefault(id,host)) || !live(m))hostStarts.remove(id);
        else if(c.start.equals(String.valueOf(m.getCurrentStage()))) {
            var terms=c.terms(m);
            if(terms!=null && sameSite(c,m,terms))hostStarts.put(id,host);
        }
    }
    void pruneHostStarts(Set<String> registered) {hostStarts.keySet().retainAll(registered);}

    private boolean mayShareHostReturn(String id,Contract c,BaseHubMission m,String player) {
        return c!=Contract.WAREHOUSE && host.equals(player) && host.equals(hostStarts.get(id))
                && host.equals(owners.getOrDefault(id,host)) && live(m) && "RETURN".equals(String.valueOf(m.getCurrentStage()))
                && ready(player,fleets.apply(player)) && m.getPerson()!=null && m.getPerson().getMemoryWithoutUpdate().get(c.ref())==m;
    }

    private boolean shareHostReturn(String id,Contract c,BaseHubMission m) {
        var terms=c.terms(m);
        String rep=CoopGuestMilitaryBountyStanding.nativeTerms(m);
        if (terms==null || rep==null || m.getCreditsReward()<0 || m.getXPReward()<0) return false;
        var pursuit=c==Contract.JAIL?JailbreakMercenaryDeal.activePursuit(sector,m):List.<CampaignFleetAPI>of();
        if(pursuit.stream().anyMatch(fleet -> fleet.getAI()==null || fleet.getBattle()!=null))return false;
        if (!guardTransitions(id,c,m,(MarketAPI)c.market.get(m),true))return false;
        var e=new CareerTransfers.Effect("port.raid."+UUID.randomUUID(),host,MarketRaidObjective.GRANT,c.id,terms.wire(),1);
        journal.put(id,json(Map.of("actor",host,"state","CARRY","offered","yes","effect",e.wire(),"rep",rep,
                "credits",m.getCreditsReward(),"xp",m.getXPReward(),"protected","yes")));
        hostStarts.remove(id);owners.put(id,host);isolate(m);
        if(c==Contract.JAIL) {
            NexMissionTravel.bindJailbreakReturn(m,host);
            pursuit.forEach(fleet -> CoopMissionPursuit.adoptJailbreak(fleet,host,m,fleets.apply(host)));
        }
        return true;
    }
    @SuppressWarnings("unchecked")
    private boolean guardTransitions(String id,Contract c,BaseHubMission m,MarketAPI port,boolean deliveryOnly) {
        var transitions=((List<BaseHubMission.StageConnection>)CONNECTIONS.get(m)).stream()
                .filter(link -> (!deliveryOnly || "COMPLETED".equals(String.valueOf(link.to))) && stockTransition(c,m,port,link)).toList();
        if(transitions.size()!=(deliveryOnly || c==Contract.WAREHOUSE?1:2))return false;
        for(var link:transitions)link.checker=new RaidTransition(id,c!=Contract.WAREHOUSE && "COMPLETED".equals(String.valueOf(link.to)),link.checker);
        return true;
    }
    private boolean stockTransition(Contract c,BaseHubMission m,MarketAPI port,BaseHubMission.StageConnection link) {
        if(!(link.checker instanceof BaseHubMission.MemoryBooleanChecker checker))return false;
        String to=String.valueOf(link.to), from=String.valueOf(link.from);
        if(c!=Contract.WAREHOUSE && "COMPLETED".equals(to))return (link.from==null || "RETURN".equals(from))
                && m.getPerson()!=null && checker.memory==m.getPerson().getMemoryWithoutUpdate() && ("$"+c.id+"_completed").equals(checker.flag);
        return (c.start.equals(from) || c==Contract.WAREHOUSE && link.from==null) && checker.memory==port.getMemoryWithoutUpdate()
                && (c==Contract.WAREHOUSE?"COMPLETED":"RETURN").equals(to)
                && ("$"+c.id+(c==Contract.WAREHOUSE?"_completed":"_needToReturn")).equals(checker.flag);
    }
    private record RaidTransition(String id,boolean delivery,BaseHubMission.ConditionChecker original) implements BaseHubMission.ConditionChecker {
        @Override public boolean conditionsMet() {
            var s=com.fs.starfarer.api.Global.getSector();
            if(s==null)return false;
            String raw=CareerBoard.table(s.getPersistentData(),TABLE).get(id);
            if(raw==null)return false;
            String state=phase(CoopJson.parseObject(raw));
            return (delivery?"DELIVER".equals(state):"WITNESS".equals(state)||"PARLEY_COMMIT".equals(state)) && original.conditionsMet();
        }
    }
    @SuppressWarnings("unchecked")
    private static CareerTransfers.Effect effect(Map<String,Object> r){return CareerTransfers.Effect.parse((Map<String,Object>)r.get("effect"));}
    private static String phase(Map<String,Object> row){return (String)row.get("state");}
    private static String carrier(Map<String,Object> row){return (String)row.getOrDefault("carrier",row.get("actor"));}
    private void state(String id,Map<String,Object> r,String value){r.put("state",value);journal.put(id,json(r));}
    private boolean sameSite(Contract c,BaseHubMission m,MarketRaidObjective.Terms terms) {
        var port=(MarketAPI)c.market.get(m);
        return real(port) && terms.equals(c.terms(m)) && port.getMemoryWithoutUpdate().get(c.ref())==m;
    }
    CareerBoard.Choice choice(String id,Object intel,String actor,String owner) {
        var c=Contract.of(intel);if(c==null || !actor.equals(owner) || !active(id))return null;
        var m=(BaseHubMission)intel;var r=CoopJson.parseObject(journal.get(id));
        if(!actor.equals(carrier(r)) || !live(m))return null;
        if("OFFER".equals(phase(r)) && !host.equals(actor) && c.start.equals(String.valueOf(m.getCurrentStage())) && openExtractionWindow(c,m) &&
                sameSite(c,m,MarketRaidObjective.Terms.read(effect(r).payload())) && present(actor,(MarketAPI)c.market.get(m)))
            return new CareerBoard.Choice(RAID,"在本港的原版突袭菜单加入任务目标");
        var person=m.getPerson();
        if(carrying(r,m) && !offered(r) && person!=null
                && person.getMemoryWithoutUpdate().get(c.ref())==m && present(actor,person.getMarket()))
            return new CareerBoard.Choice(RETURN,"在委托人处交接已救出的人");
        return null;
    }
    private boolean carrying(Map<String,Object> row,BaseHubMission mission) {
        return "CARRY".equals(phase(row)) && "RETURN".equals(String.valueOf(mission.getCurrentStage())) && live(mission);
    }
    private static boolean offered(Map<String,Object> row) {return "yes".equals(row.get("offered"));}
    private static long custodyVersion(Map<String,Object> row) {return ((Number)row.getOrDefault("custodyVersion",0)).longValue();}
    private static long absentSince(Map<String,Object> row) {return ((Number)row.getOrDefault("absent",0)).longValue();}
    private boolean mayTake(Map<String,Object> row,String player,String current) {
        if (!ready(player,fleets.apply(player))) return false;
        var currentFleet=fleets.apply(current);
        if (currentFleet!=null && currentFleet.getBattle()!=null) return false;
        return offered(row) || !online(current) && ResearchCustody.graceElapsed(absentSince(row),now.getAsLong(),grace.getAsLong());
    }
    private int parleyPrice(Contract c,BaseHubMission m,MarketRaidObjective.Terms terms) {
        if(c.price==null || !live(m) || !NativePassengerContracts.beforeDeadline(m)
                || !c.start.equals(String.valueOf(m.getCurrentStage())) || !sameSite(c,m,terms))return 0;
        var port=(MarketAPI)c.market.get(m);
        int price=(int)c.price.get(m);
        return price>0 && price<=100_000_000 && port.getMemoryWithoutUpdate().getBoolean("$"+c.id+"_target") ?price:0;
    }
    List<CareerBoard.Choice> choices(String id,Object intel,String actor,String owner) {
        var c=Contract.of(intel);
        var raw=journal.get(id);
        if(c==null)return List.of();
        var m=(BaseHubMission)intel;
        if(raw==null) return mayShareHostReturn(id,c,m,actor)
                ? List.of(new CareerBoard.Choice(SHARE_HOST,"将已救出的人交给队友护送")) : List.of();
        var row=CoopJson.parseObject(raw);
        var first=choice(id,intel,actor,owner);
        if(carrying(row,m) && carrier(row).equals(owner)) {
            String current=carrier(row);
            long version=custodyVersion(row);
            if (!current.equals(actor)) return mayTake(row,actor,current)
                    ? List.of(new CareerBoard.Choice(TAKE+version,"接手返程委托和已救出的人")) : List.of();
            if (!ready(actor,fleets.apply(actor))) return List.of();
            var options=new ArrayList<CareerBoard.Choice>();
            if(first!=null)options.add(first);
            options.add(new CareerBoard.Choice(CUSTODY+version,offered(row)?"收回交接申请":"将已救出的人交给队友护送"));
            if(c==Contract.JAIL && !offered(row)) options.addAll(JailbreakMercenaryDeal.choices(sector,m,fleets.apply(actor)));
            return options;
        }
        if(first==null)return List.of();
        if(!RAID.equals(first.id()))return List.of(first);
        if(!"yes".equals(row.get("protected")))return List.of(first);
        int price=parleyPrice(c,m,MarketRaidObjective.Terms.read(effect(row).payload()));
        if(price==0)return List.of(first);
        return List.of(first,new CareerBoard.Choice(PARLEY+price,"在酒馆支付 "+ price +" 信用点和 1 故事点，安排和平交接"));
    }
    NativeMissionChoice.NativeReply execute(String id,Object intel,String actor,String owner,String action) {
        if(!Set.of(RAID,RETURN,SHARE_HOST).contains(action) && !action.startsWith(PARLEY) && !action.startsWith(CUSTODY)
                && !action.startsWith(TAKE) && !JailbreakMercenaryDeal.isChoice(action))return null;
        if(choices(id,intel,actor,owner).stream().noneMatch(choice -> choice.id().equals(action)))
            return new NativeMissionChoice.NativeReply("委托人、归属、当前港口或报价已变化");
        if(SHARE_HOST.equals(action)) return new NativeMissionChoice.NativeReply(shareHostReturn(id,Contract.of(intel),(BaseHubMission)intel)
                ? "已登记原版委托，队友可接手返程" : "原版任务、报酬或佣兵状态已变化，暂不能交接");
        var row=CoopJson.parseObject(journal.get(id));
        if(action.startsWith(CUSTODY) || action.startsWith(TAKE)) {
            row.put("custodyVersion",custodyVersion(row)+1);
            if(action.startsWith(CUSTODY) && !offered(row))row.put("offered","yes");
            else row.remove("offered");
            if(action.startsWith(TAKE)) {
                row.put("carrier",actor);row.remove("absent");
                state(id,row,"CARRY");
                owners.put(id,actor);
                if(Contract.of(intel)==Contract.JAIL)NexMissionTravel.bindJailbreakReturn((BaseHubMission)intel,actor);
                return new NativeMissionChoice.NativeReply("已接手同一份原版委托和返程交付权");
            }
            state(id,row,"CARRY");
            return new NativeMissionChoice.NativeReply("已更新返程交接申请");
        }
        if(action.startsWith(PARLEY)){
            row.put("fee",Integer.parseInt(action.substring(PARLEY.length())));
            row.put("attempt","port.parley."+UUID.randomUUID());
            row.put("stockStory","yes");
            state(id,row,"PARLEY_PAY");
            advance(Map.of(id,(IntelInfoPlugin)intel));
            return new NativeMissionChoice.NativeReply("正在等本人支付费用和故事点");
        }
        if(action.equals(RAID)){
            state(id,row,"PERMITTED");transfers.queue(effect(row));
            return new NativeMissionChoice.NativeReply("在港口选择突袭并向指定任务目标分派陆战队");
        }
        if(JailbreakMercenaryDeal.isChoice(action)) {
            row.put("mercenary",JailbreakMercenaryDeal.targetId(action));
            state(id,row,"SURRENDER");
            advance(Map.of(id,(IntelInfoPlugin)intel));
            return new NativeMissionChoice.NativeReply("已提交向该佣兵交人的选择，原委托将按失败处理");
        }
        state(id,row,"DELIVER");
        advance(Map.of(id,(IntelInfoPlugin)intel));
        return new NativeMissionChoice.NativeReply("已提交本人交接回执");
    }
    void advance(Map<String,IntelInfoPlugin> missions) {
        if(journal.isEmpty())return;
        for(String id:List.copyOf(journal.keySet())){
            var r=CoopJson.parseObject(journal.get(id));
            if("DONE".equals(phase(r)) || !(missions.get(id) instanceof BaseHubMission m) || !(r.get("actor") instanceof String actor))continue;
            var c=Contract.of(m);if(c==null)continue;
            var e=effect(r);
            if(r.get("carrier") instanceof String current) {
                if(!current.equals(owners.put(id,current)) && c==Contract.JAIL) NexMissionTravel.bindJailbreakReturn(m,current);
                actor=current;
            }
            if(owners.get(id)==null)continue;
            if(actor.equals(owners.get(id)) && live(m) && c.start.equals(String.valueOf(m.getCurrentStage())) && !openExtractionWindow(c,m)) {
                // A delayed permission or raid receipt cannot clear the original extraction deadline.
                isolate(m);
                m.setCurrentStage(ExtractionMission.Stage.FAILED,null,null);
            }
            if(phase(r).startsWith("PARLEY_")){
                advanceParley(id,r,actor.equals(owners.get(id)),c,m,e);
                continue;
            }
            if(!actor.equals(owners.get(id))){retire(id,r,e);continue;}
            listen();
            if(m.getResult()==null && live(m)) {
                isolate(m);
                if (c.start.equals(String.valueOf(m.getCurrentStage())) && Set.of("OFFER", "WITNESS").contains(phase(r))
                        && !sameSite(c, m, MarketRaidObjective.Terms.read(e.payload()))) {
                    withdraw(e);
                    state(id, r, "RECHECK");
                    continue;
                }
                if("OFFER".equals(phase(r)) && !"yes".equals(r.get("protected"))
                        && c.start.equals(String.valueOf(m.getCurrentStage())) && sameSite(c,m,MarketRaidObjective.Terms.read(e.payload()))
                        && guardTransitions(id,c,m,(MarketAPI)c.market.get(m),false)) {
                    if(c==Contract.JAIL)NexMissionTravel.bindJailbreakReturn(m,actor);
                    r.put("protected","yes");state(id,r,"OFFER");
                }
                if("RECHECK".equals(phase(r)) && c.start.equals(String.valueOf(m.getCurrentStage()))) {
                    var current=c.terms(m);
                    if(current!=null && sameSite(c,m,current)){
                        var renewed=new CareerTransfers.Effect("port.raid."+UUID.randomUUID(),actor,MarketRaidObjective.GRANT,c.id,current.wire(),1);
                        r.put("effect",renewed.wire());state(id,r,"OFFER");
                    }
                }
                if("PERMITTED".equals(phase(r))) {
                    if(!sameSite(c,m,MarketRaidObjective.Terms.read(e.payload())) || !c.start.equals(String.valueOf(m.getCurrentStage()))) {
                        withdraw(e);
                        state(id,r,"RECHECK");continue;
                    }
                    transfers.queue(e);
                    if("APPLIED".equals(transfers.status(e.id())))state(id,r,"WITNESS");
                }
                if("WITNESS".equals(phase(r)) && c.start.equals(String.valueOf(m.getCurrentStage())) && sameSite(c,m,MarketRaidObjective.Terms.read(e.payload()))) {
                    var memory=((MarketAPI)c.market.get(m)).getMemoryWithoutUpdate();
                    memory.set("$"+c.id+(c==Contract.WAREHOUSE?"_completed":"_needToReturn"),true);
                    if (c==Contract.WAREHOUSE) CoopDelayedMissionPursuit.run(sector,"dcom",actor,"",
                            () -> m.checkStageChangesAndTriggers(null,null));
                    else m.checkStageChangesAndTriggers(null,null);
                }
                if("WITNESS".equals(phase(r)) && c!=Contract.WAREHOUSE && "RETURN".equals(String.valueOf(m.getCurrentStage()))) state(id,r,"CARRY");
                if(carrying(r,m)) {
                    long absent=ResearchCustody.absentSince(absentSince(r),online(actor),now.getAsLong());
                    if(absent!=absentSince(r)){r.put("absent",absent);state(id,r,"CARRY");}
                }
                if("SURRENDER".equals(phase(r))) {
                    var fleet=fleets.apply(actor);
                    if(!ready(actor,fleet) || !JailbreakMercenaryDeal.surrender(sector,m,fleet,(String)r.get("mercenary"))) {
                        r.remove("mercenary");state(id,r,"CARRY");
                    }
                }
                if("DELIVER".equals(phase(r)) && "RETURN".equals(String.valueOf(m.getCurrentStage())) && m.getPerson()!=null
                        && real(m.getPerson().getMarket()) && m.getPerson().getMemoryWithoutUpdate().get(c.ref())==m) {
                    m.getPerson().getMemoryWithoutUpdate().set("$"+c.id+"_completed",true);
                    m.checkStageChangesAndTriggers(null,null);
                }
            }
            if(m.getResult()==null)continue;
            boolean ok=m.getResult().success;
            if(ok && ((c==Contract.WAREHOUSE && "WITNESS".equals(phase(r))) || "DELIVER".equals(phase(r)))) {
                for(String name:List.of("credits","xp")){
                    int amount=((Number)r.get(name)).intValue();
                    if(amount>0)transfers.queue(new CareerTransfers.Effect("port.reward."+id+"."+name,actor,name.toUpperCase(Locale.ROOT),"","",amount));
                }
                CoopGuestMilitaryBountyStanding.queue(sector.getPersistentData(),CareerBoard.hash("port.reward."+id),actor,(String)r.get("rep"),true);
            } else if(!ok && "FAILED".equals(String.valueOf(m.getCurrentStage()))) {
                CoopGuestMilitaryBountyStanding.queue(sector.getPersistentData(),CareerBoard.hash("port.reward."+id),actor,(String)r.get("rep"),false);
            }
            retire(id,r,e);
        }
    }
    boolean reviewable(String id, String actor) {
        var raw = journal.get(id);
        if (raw == null) return false;
        var row = CoopJson.parseObject(raw);
        return "PARLEY_REVIEW".equals(phase(row)) && actor.equals(row.get("actor"));
    }

    void recheckParley(String id, BaseHubMission mission) {
        var row = CoopJson.parseObject(journal.get(id));
        var contract = Contract.of(mission);
        if (contract == null) return;
        state(id,row,"PARLEY_RETRY");
        advanceParley(id,row,Objects.equals(row.get("actor"),owners.get(id)),contract,mission,effect(row));
    }

    private void advanceParley(String id,Map<String,Object> r,boolean owns,Contract c,BaseHubMission m,CareerTransfers.Effect permit) {
        String actor=permit.player(), attempt=(String)r.get("attempt");
        int price=((Number)r.get("fee")).intValue();
        var money=new CareerTransfers.Effect(attempt+".credits",actor,"CREDITS","","",-price);
        var terms=MarketRaidObjective.Terms.read(permit.payload());
        boolean stock="yes".equals(r.get("stockStory"));
        var point=stock ? new CareerTransfers.Effect(attempt+".story",actor,NativeStoryPointReceipt.KIND,
                c==Contract.JAIL?NativeStoryPointReceipt.JAIL:NativeStoryPointReceipt.EXTRACTION,terms.market(),-1)
                : new CareerTransfers.Effect(attempt+".story",actor,"STORY","","协商原版委托目标和平交接",-1);
        boolean quote=owns && price==parleyPrice(c,m,terms);
        if ("PARLEY_RETRY".equals(phase(r))) {
            transfers.recheck(money);
            transfers.recheck(point);
            transfers.recheck(refundEffect(money));
            transfers.recheck(refundEffect(point));
            state(id,r,"PARLEY_REFUND");
        }
        if("PARLEY_PAY".equals(phase(r))) {
            String creditStatus=transfers.status(money.id()), pointStatus=transfers.status(point.id());
            if(!quote || failed(creditStatus) || failed(pointStatus))state(id,r,"PARLEY_REFUND");
            else {
                transfers.queue(money);
                if(stock && !"APPLIED".equals(creditStatus))return;
                transfers.queue(point);
                if(!"APPLIED".equals(creditStatus) || !"APPLIED".equals(pointStatus))return;
                state(id,r,"PARLEY_COMMIT");
            }
        }
        if("PARLEY_COMMIT".equals(phase(r))) {
            if (quote) {
                var port=(MarketAPI)c.market.get(m);
                port.getMemoryWithoutUpdate().set("$"+c.id+"_needToReturn",true);
                m.checkStageChangesAndTriggers(null,null);
            }
            if(owns && "RETURN".equals(String.valueOf(m.getCurrentStage())))state(id,r,"CARRY");
            else if(!quote)state(id,r,"PARLEY_REFUND");
        }
        if("PARLEY_REFUND".equals(phase(r))) {
            String credit=refund(money), story=refund(point);
            if(failed(credit) || failed(story))state(id,r,"PARLEY_REVIEW");
            else if("APPLIED".equals(credit) && "APPLIED".equals(story))state(id,r,owns && live(m)?"RECHECK":"DONE");
        }
    }
    private static boolean failed(String result) {return "REFUSED".equals(result)||"REVIEW".equals(result);}
    private String refund(CareerTransfers.Effect debit) {
        if(!transfers.isQueued(debit.id()))return "APPLIED";
        String status=transfers.status(debit.id());
        if("REFUSED".equals(status))return "APPLIED";
        if(!"APPLIED".equals(status))return status;
        var refund=refundEffect(debit);
        transfers.queue(refund);
        return transfers.status(refund.id());
    }
    private static CareerTransfers.Effect refundEffect(CareerTransfers.Effect debit) {
        return NativeStoryPointReceipt.KIND.equals(debit.kind()) ? NativeStoryPointReceipt.refund(debit)
                : new CareerTransfers.Effect(debit.id()+".refund",debit.player(),debit.kind(),"","",-debit.quantity());
    }
    private void retire(String id,Map<String,Object> row,CareerTransfers.Effect e) {
        withdraw(e);
        state(id,row,"DONE");
    }
    private void withdraw(CareerTransfers.Effect e){
        if(transfers.isQueued(e.id())){
            transfers.queue(MarketRaidObjective.withdrawal(e));
            transfers.acknowledge(e.player(),e.id(),"REFUSED");
        }
    }

    static boolean managesJailbreak(SectorAPI sector,BaseHubMission mission) {
        String id=NativeCareerMissions.savedIdentity(sector,mission);
        if(id==null)return false;
        String raw=CareerBoard.table(sector.getPersistentData(),TABLE).get(id);
        if(raw==null)return false;
        String state=phase(CoopJson.parseObject(raw));
        return "CARRY".equals(state) || "SURRENDER".equals(state) || "DELIVER".equals(state);
    }

    @Override public void modifyRaidObjectives(MarketAPI market,SectorEntityToken site,List<GroundRaidObjectivePlugin> objectives,
                                               RaidType type,int marines,int priority) {
        if(priority!=9 || type!=RaidType.VALUABLE || !real(market) || site!=market.getPrimaryEntity())return;
        var mem=market.getMemoryWithoutUpdate();
        for(var c:Contract.values()){
            Object mission=mem.get(c.ref());
            if(Contract.of(mission)!=c)continue;
            String id=NativeCareerMissions.savedIdentity(sector,mission);
            if(id!=null && active(id)) objectives.removeIf(o->o instanceof CustomRaidObjective n && n.adder!=null && n.adder.market==market && c.originalTrigger.equals(n.adder.trigger));
        }
    }
    @Override public void reportRaidObjectivesAchieved(RaidResultData data,InteractionDialogAPI dialog,Map<String,MemoryAPI> memory) {}
}
