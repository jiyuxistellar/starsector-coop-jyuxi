package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.missions.DeadDropMission;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.missions.hub.*;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.Nex_MarketCMD.TempDataInvasion;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.util.CoopLog;
import exerelin.campaign.InvasionRound.InvasionRoundResult;
import exerelin.campaign.intel.EventCancelReason;
import exerelin.campaign.intel.invasion.InvasionIntel;
import exerelin.campaign.intel.missions.*;
import exerelin.campaign.intel.missions.remnant.OmegaWeapons;
import exerelin.campaign.intel.missions.remnant.RemnantFragments;
import exerelin.campaign.intel.missions.remnant.RemnantLostScientist;
import exerelin.campaign.intel.missions.remnant.RemnantSalvation;
import exerelin.utilities.InvasionListener;
import java.util.*;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.Supplier;
import static coop.compat.CoopNexCommandLedger.json;

/** Copies the issuer's actual reward terms before allowing any personal work or funds to change hands. */
final class NexPrivateMissions implements NexMissionWork, InvasionListener, exerelin.utilities.AgentActionListener {
    private static final Map<String,String> TITLES=Map.of("nex_conquest","联系人征服","nex_gbTut","地面战教程",
            "tabo","战术轰炸委托","nex_dcom","破坏产业委托","nex_buildStation","建造空间站","nex_supReb","资助叛乱","nex_omegaWep","欧米伽武器采购");
    private static final String STATION_HANDOFF="stationGive.";
    private static final java.lang.invoke.VarHandle ABANDON_STAGE=NexMissionSite.field(BaseHubMission.class,"abandonStage",Object.class);
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final BiPredicate<String,String> dock;
    private final Supplier<Map<String,String>> participants;
    private final Predicate<String> connected;
    private final NexGuestInvasions invasions;
    private final Map<String,String> owners, privateOwners, records, payments;
    private final Map<String,IntelInfoPlugin> nativeIds;
    private final Map<String,BaseHubMission> contracts;
    private final NexPrivateOffers offers;
    private final NexBarContracts bar;
    private final NexGroundTutorialOffer tutorialOffer;
    private final NexRemnantClosures endings;
    private final NexSalvationJourney salvation;
    private final NexCaptiveCores captiveCores;
    private final NexScientistJourney scientist;
    private final NexDecivTransactions deciv;
    private final NexTimedProposals diplomacy;
    private final NexPublicCampaignIntel publicIntel;
    private final NexStabilityPackages stability;
    private final NexColonyAdministration government;
    private final NexPrismExchange prism;
    private final NexStationInterception stationInterception;
    private final NexDirectConquest directConquest;
    private final NexLegacyInvasion legacyInvasion;
    private final NexPublicConquest publicConquest;
    private final NexFragmentsField fragments;
    private final NexDefenseReinforcement reinforcement;
    private final NexGovernorshipHandoff governorship;
    private final NexAdminDonation donation;
    private final NexColonyExpeditionOrders colonyExpeditions;
    private final NexRebellionSupply rebellionSupply;
    private final NexStrategicActivity strategicActivity;
    private static final Set<String> FINISHED=Set.of("SUCCESS","FAILURE","CANCELLED","OTHER");

    @SuppressWarnings("unchecked")
    NexPrivateMissions(SectorAPI sector,String host,CareerTransfers transfers,BiPredicate<String,String> dock,
                       Supplier<Map<String,String>> participants,NexGuestInvasions invasions,java.util.function.Predicate<String> connected,
                       java.util.function.LongSupplier now,java.util.function.LongSupplier grace) {
        this.sector=sector; this.host=host; this.transfers=transfers; this.dock=dock;
        this.participants=participants; this.invasions=invasions; this.connected=connected;
        var data=sector.getPersistentData();
        owners=CareerBoard.table(data,"owners"); privateOwners=CareerBoard.table(data,"personalNativeMissions");
        records=CareerBoard.table(data,"nexPrivateContractTerms"); payments=CareerBoard.table(data,"nexPrivateContractEscrow");
        nativeIds=(Map<String,IntelInfoPlugin>)data.computeIfAbsent(NativeCareerMissions.REFERENCES,unused->new LinkedHashMap<>());
        contracts=(Map<String,BaseHubMission>)data.computeIfAbsent("coop.nex.privateMissions.v1",unused->new LinkedHashMap<>());
        deciv=new NexDecivTransactions(sector,transfers);
        government=new NexColonyAdministration(sector,dock,transfers);
        prism=new NexPrismExchange(sector,government::verifiedPort,transfers);
        stability=new NexStabilityPackages(sector,dock,transfers);
        publicIntel=new NexPublicCampaignIntel(sector,host);
        diplomacy=new NexTimedProposals(sector,host,participants,transfers);
        endings=new NexRemnantClosures(sector,host,transfers,dock,owners,nativeIds);
        salvation=new NexSalvationJourney(sector,host,transfers,dock,nativeIds,owners);
        captiveCores=new NexCaptiveCores(sector,host,transfers,dock,participants,owners,nativeIds);
        scientist=new NexScientistJourney(sector,host,transfers,dock,connected,now,grace,nativeIds,owners);
        stationInterception=new NexStationInterception(sector,transfers,System::currentTimeMillis);
        directConquest=new NexDirectConquest(sector,transfers);
        legacyInvasion=new NexLegacyInvasion(sector,transfers);
        publicConquest=new NexPublicConquest(sector,host,transfers,invasions,directConquest);
        fragments=new NexFragmentsField(sector,host,transfers,nativeIds,owners,participants,connected,now,grace);
        reinforcement=new NexDefenseReinforcement(sector,host,transfers,dock);
        governorship=new NexGovernorshipHandoff(sector,host,dock,participants);
        donation = new NexAdminDonation(sector, host, dock, transfers);
        colonyExpeditions=new NexColonyExpeditionOrders(sector,transfers);
        rebellionSupply=new NexRebellionSupply(sector,transfers,dock);
        strategicActivity=new NexStrategicActivity(sector,host);
        offers=new NexPrivateOffers(sector,host,transfers,dock,this::accept);
        bar=new NexBarContracts(sector,dock);
        tutorialOffer=new NexGroundTutorialOffer(sector,dock);
        attach();
    }

    private void attach() {
        var listeners=sector.getListenerManager();
        if (listeners==null) return;
        if (!listeners.hasListener(this)) listeners.addListener(this,true);
        for (var mission:contracts.values()) if ((mission instanceof ConquestMissionContact || NexMilitaryContract.supported(mission)) && listeners.hasListener(mission))
            listeners.removeListener(mission);
    }
    @Override public boolean managed(Object m) { return contracts.containsValue(m) || offers.locked(m) || endings.managed(m,host) || fragments.managed(m) || captiveCores.managed(m) || deciv.reserved(m) || stability.reserved(m) || government.reserved(m) || prism.reserved(m); }
    @Override public void observeLegacyLandingCargo(String actor, Object inventory) { legacyInvasion.observe(actor, inventory); }
    @Override public List<String> assignedEndings() { return endings.assigned(host); }
    @Override public Map<String,Object> fragmentsState(String actor,Object deployment) { return fragments.state(actor,deployment); }
    @Override public void release() {
        if (sector.getListenerManager()!=null) sector.getListenerManager().removeListener(this);
        diplomacy.release();
        offers.clear();
        bar.clear();
    }
    @Override public void contact(String actor,Map<String,Object> msg) {
        offers.contact(actor,msg);bar.observe(actor,msg);deciv.visit(actor,msg);stability.visit(actor,msg);government.visit(actor,msg);
        tutorialOffer.observe(actor, msg);
        stationInterception.receive(actor,msg);
        donation.receive(actor,msg);
        rebellionSupply.observe(actor,msg);
    }

    @Override public Map<String,Object> governmentState(String actor,Map<String,Object> msg){return government.snapshot(actor,msg);}
    @Override public Map<String,Object> stabilityState(String actor,Map<String,Object> msg){return stability.snapshot(actor,msg);}
    @Override public Map<String,Object> decivState(String actor){return deciv.snapshot(actor);}
    private static boolean supported(BaseHubMission m) {
        return NexMilitaryContract.supported(m) || m instanceof BuildStation || m instanceof SupplyRebellion || m instanceof ConquestMissionContact || m instanceof GroundBattleTutorial;
    }
    private String title(BaseHubMission m) { return TITLES.getOrDefault(m.getMissionId(),"争霸委托"); }
    private static boolean live(BaseHubMission m) { return m!=null && !m.isEnding() && !m.isEnded() && m.getResult()==null; }

    private Map<String,Object> terms(BaseHubMission m,String actor) {
        String reputation=m.getPerson()==null ? json(List.of("","","","")) : CoopGuestMilitaryBountyStanding.nativeTerms(m);
        if (reputation==null) return null;
        Map<String,Object> terms=new LinkedHashMap<>(Map.of("actor",actor,"rep",reputation,"credits",m.getCreditsReward(),"xp",m.getXPReward(),
                "status","ACTIVE","mission",m.getMissionId()));
        if (NexMilitaryContract.supported(m)) {
            var market=NexMilitaryContract.target(m);
            if (!NexMissionSite.current(market,sector)) return null;
            terms.put("targetFaction",market.getFactionId());
        }
        return terms;
    }
    private void bind(String id,String actor,BaseHubMission m,Map<String,Object> record) {
        contracts.put(id,m); records.put(id,json(record));
        owners.put(id,actor); privateOwners.put(id,actor);
        m.setCreditReward(0); m.setXPReward(0); m.setRepPersonChangesNone(); m.setRepFactionChangesNone();
        m.setDoNotAutoAddPotentialContactsOnSuccess();
        if (m instanceof BuildStation build) NexStationInterception.bind(build,actor);
        NexMissionTravel.bind(m,actor);
        if ((m instanceof ConquestMissionContact || NexMilitaryContract.supported(m)) && sector.getListenerManager().hasListener(m)) sector.getListenerManager().removeListener(m);
    }
    private String accept(String actor,BaseHubMission m,BaseMissionHub hub) {
        if (NativeDeadDrops.remnant(m)) return acceptDeadDrop(actor, (DeadDropMission) m, hub);
        if (NexScientistJourney.original(m)) return scientist.accept(actor,(RemnantLostScientist)m,hub);
        if (NexFragmentsField.original(m)) return fragments.accept(actor,(RemnantFragments)m,hub);
        if (m instanceof CoopRemnantBrawl battle) return battle.acceptFor(sector,actor,hub);
        if (m instanceof RemnantSalvation finale) return salvation.accept(actor,finale,hub);
        return accept(actor,m,()->hub.accept(null,null,m.getMissionId()));
    }

    private String acceptDeadDrop(String actor, DeadDropMission mission, BaseMissionHub hub) {
        if (mission.getCurrentStage() != null || !live(mission) || sector.getIntelManager() == null
                || !NativeDeadDrops.hasOriginalNode(mission)
                || hub.getOfferedMissions().stream().filter(offer -> NativeDeadDrops.REMNANT_ID.equals(offer.getMissionId())).count() != 1)
            return "原生委托已变化";

        try {
            NexMissionTravel.bind(mission, actor);
            hub.accept(null, null, NativeDeadDrops.REMNANT_ID);
        } catch (RuntimeException | LinkageError late) {
            CoopLog.warn(getClass(), "Read back the native Remnant dead-drop acceptance", late);
        }
        if (mission.getCurrentStage() != DeadDropMission.Stage.DROP_OFF
                || !sector.getIntelManager().hasIntel(mission)) return "原生接取结果待核对";
        String id = UUID.randomUUID().toString();
        nativeIds.put(id, mission);
        owners.put(id, actor);
        return "已由本人接取原余晖死信委托";
    }

    private String accept(String actor,BaseHubMission m,Runnable original) {
        if (!supported(m) || m.getCurrentStage()!=null || !live(m)) return "原生委托已变化";
        var saved=terms(m,actor);
        if (saved==null) return "发布人身份尚未就绪";
        String id=UUID.randomUUID().toString();
        nativeIds.put(id,m);
        bind(id,actor,m,saved);
        try {
            original.run();
            if (!sector.getIntelManager().hasIntel(m) || !NexMissionSite.initial(m)) throw new IllegalStateException("missing native acceptance");
            attach();
            return "已由本人接取，目标与报酬已登记";
        } catch (RuntimeException ex) {
            status(id,saved,"REVIEW");
            CoopLog.warn(getClass(),"Unconfirmed native contract acceptance " + id,ex);
            return "原生接取结果待核对";
        }
    }
    private void status(String id,Map<String,Object> r,String state) { r.put("status",state); records.put(id,json(r)); }

    @Override public List<CareerBoard.Card> cards(String actor) {
        List<CareerBoard.Card> rows=new ArrayList<>(diplomacy.cards(actor));
        rows.addAll(publicIntel.cards(actor));
        rows.addAll(publicConquest.cards(actor));
        if (!host.equals(actor)) {
            rows.addAll(directConquest.marketCards(actor));
            rows.addAll(legacyInvasion.cards(actor));
        }
        rows.addAll(reinforcement.cards(actor));
        rows.addAll(governorship.cards(actor));
        rows.addAll(donation.cards(actor));
        rows.addAll(colonyExpeditions.cards(actor));
        rows.addAll(strategicActivity.cards(actor));
        rows.addAll(captiveCores.cards(actor));
        rows.addAll(scientist.cards(actor));
        rows.addAll(endings.cards(actor));
        rows.addAll(fragments.cards(actor));
        rows.addAll(salvation.cards(actor));
        if (host.equals(actor)) {
            for (var entry:nativeIds.entrySet()) {
                if (!(entry.getValue() instanceof BaseHubMission m) || !supported(m) || !live(m) || !NexMissionSite.initial(m)
                        || records.containsKey(entry.getKey()) || !actor.equals(owners.getOrDefault(entry.getKey(),host))) continue;
                var options=new ArrayList<CareerBoard.Choice>();
                for (var peer:participants.get().entrySet()) if (!host.equals(peer.getKey()) && options.size()<31)
                    options.add(new CareerBoard.Choice("give."+CareerBoard.hash(peer.getKey()),"交给 "+peer.getValue()));
                if (!options.isEmpty()) rows.add(CareerBoard.Card.of(PREFIX+entry.getKey(),10,title(m),"将本合同的执行权和报酬交给所选玩家。",host,"",
                        "选择执行人",Objects.toString(m.getCurrentStage()),options));
            }
            return rows;
        }
        rows.addAll(offers.cards(actor));
        rows.addAll(bar.cards(actor));
        var tutorial = tutorialOffer.card(actor);
        if (tutorial != null) rows.add(tutorial);
        rows.addAll(deciv.cards(actor));
        rows.addAll(rebellionSupply.cards(actor));
        rows.addAll(stability.cards(actor));
        rows.addAll(government.cards(actor));
        rows.addAll(prism.cards(actor));
        for (var e:records.entrySet()) {
            var r=CoopJson.parseObject(e.getValue());
            if (!actor.equals(r.get("actor"))) continue;
            var m=contracts.get(e.getKey()); if (m==null) continue;
            if (FINISHED.contains(r.get("status"))) {
                if (m instanceof GroundBattleTutorial) rows.add(tutorialResult(e.getKey(), actor, (String) r.get("status")));
                continue;
            }
            var opts=new ArrayList<CareerBoard.Choice>();
            String note="委托报酬 "+r.get("credits")+" 信用点"+NexMilitaryContract.description(m);
            if (m instanceof GroundBattleTutorial && m.getCurrentStage() == GroundBattleTutorial.Stage.BATTLE)
                rows.add(CareerBoard.Card.of(GROUND_TUTORIAL_GUIDE, 10, "戴蒙德的地面战指导",
                        "地面战随生涯时钟推进，每天一回合。打开生涯情报的原地面战，选定产业，再部署个人陆战队或重装部队。"
                        + "部署会花费补给。部队会攻击同一产业的敌人。用本人部队卡调兵、撤军和查看士气，支援卡会列出可用条件及消耗。"
                        + "防守胜利后回伊尔姆向戴蒙德报告。", actor, GROUND_TUTORIAL_PORT, "防守进行中", e.getKey(), List.of()));
            String phase=(String)r.get("status");
            if (m instanceof BuildStation build && !payments.containsKey(e.getKey())) {
                var intercept=stationInterception.card(e.getKey(),build,actor);
                if (intercept!=null) rows.add(intercept);
            }
            if (payments.containsKey(e.getKey())) note+=" · "+paymentLabel((String)CoopJson.parseObject(payments.get(e.getKey())).get("state"));
            else if (stationInterception.blocked(e.getKey())) note+=" · 正在核对拦截舰的物资移交";
            else if ("ACTIVE".equals(phase) && NexMissionSite.atSite(m,actor,CoopGuestMirrorHandle.current(actor),sector,dock)) {
                if (m instanceof GroundBattleTutorial tut) {
                    boolean start=tut.getCurrentStage()==GroundBattleTutorial.Stage.START;
                    opts.add(new CareerBoard.Choice(start?"start":"finish",start?"接受防守部署":"向戴蒙德汇报战果"));
                } else {
                    var costs=NexMissionSite.materials(m);
                    note+=" · "+costText(costs);
                    opts.add(new CareerBoard.Choice("deliver."+CareerBoard.hash(json(costs)),"确认交付本人货舱的物资"));
                }
            }
            if (m instanceof ConquestMissionContact c && NexMissionSite.CONQUEST.get(c) instanceof MarketAPI market) {
                note+=" · 可出资本次入侵，也可用本人的陆战队攻占"+market.getName();
                if ("ACTIVE".equals(phase)) opts.addAll(directConquest.choices(e.getKey(),c,actor));
            }
            if (m instanceof BuildStation build && stationChanges(e.getKey(),build,r,actor)) {
                if (ABANDON_STAGE.get(build)==BaseHubMission.Abandon.ABANDON)
                    opts.add(new CareerBoard.Choice(STATION_ABANDON,"放弃本人的建站委托"));
                if (NexMissionSite.originalBuilder(build)!=null) participants.get().forEach((peer,name)->{
                    if (eligibleStationReceiver(actor,peer) && opts.size()<31)
                        opts.add(new CareerBoard.Choice(STATION_HANDOFF+CareerBoard.hash(peer),"交给 "+name+" 向同一艘施工船交货"));
                });
            }
            if (reviewable(e.getKey(),r)) opts.add(new CareerBoard.Choice("recheck","复核原委托和本人回执"));
            String target = m instanceof GroundBattleTutorial ? GROUND_TUTORIAL_PORT : "";
            rows.add(CareerBoard.Card.of(PREFIX+e.getKey(),10,title(m),note,actor,target,phase.equals("REVIEW")?"原生结果待核对":"本人执行",
                    phase+Objects.toString(m.getCurrentStage()),opts));
        }
        return rows;
    }

    private static CareerBoard.Card tutorialResult(String id, String actor, String result) {
        String status = switch (result) {
            case "SUCCESS" -> "防守胜利，已向戴蒙德复命";
            case "FAILURE" -> "原生防守失败";
            case "CANCELLED" -> "原生演练已关闭";
            default -> "原生演练已结束";
        };
        return CareerBoard.Card.of(PREFIX + id, 10, "地面战教程结果", "人员伤亡和幸存者请查看本人的地面部队回执。",
                actor, GROUND_TUTORIAL_PORT, status, result, List.of());
    }
    private static String paymentLabel(String state) {
        return switch(state) { case "PAY" -> "正在核对个人货舱"; case "REFUND" -> "正在退回已扣物资";
            case "COMMIT" -> "正在核对原生交付"; default -> "交付记录待核对"; };
    }
    private static String costText(Map<String,Integer> costs) {
        List<String> items=new ArrayList<>();
        costs.forEach((id,q)->items.add(Global.getSettings().getCommoditySpec(id).getName()+" × "+q));
        return String.join("、",items);
    }
    @Override public String execute(String actor,CareerBoard.Card card,String option) {
        if (card.id().startsWith(NexLegacyInvasion.PREFIX)) return legacyInvasion.choose(actor,card,option);
        if (card.id().startsWith(MARKET_INVASION)) return directConquest.chooseMarket(actor,card,option);
        if (GROUND_TUTORIAL.equals(card.id())) return tutorialOffer.accept(actor,card,option,this::accept);
        if (card.id().startsWith(NexPublicConquest.PREFIX)) return publicConquest.choose(actor,card,option);
        if (card.id().startsWith(NexFragmentsField.PREFIX)) return fragments.choose(actor,card,option);
        if (card.id().startsWith(NexSalvationJourney.PREFIX)) return salvation.execute(actor,card,option);
        if (card.id().startsWith(NexDefenseReinforcement.PREFIX)) return reinforcement.choose(actor,card,option);
        if (card.id().startsWith(NexGovernorshipHandoff.PREFIX)) return governorship.choose(actor,card,option);
        if (card.id().startsWith(NexAdminDonation.PREFIX)) return donation.execute(actor,card,option);
        if (card.id().startsWith(NexStationInterception.PREFIX)) {
            String id=card.id().substring(NexStationInterception.PREFIX.length());
            if (!actor.equals(owners.get(id)) || !(contracts.get(id) instanceof BuildStation build) || payments.containsKey(id))
                return "原建站委托或执行权已变化";
            return stationInterception.choose(id,build,actor,card,option);
        }
        if (card.id().startsWith(NexPrismExchange.PREFIX)) return prism.purchase(actor,card,option);
        if (card.id().startsWith(NexColonyAdministration.PREFIX)) return government.execute(actor,card,option);
        if (card.id().startsWith(NexStabilityPackages.PREFIX)) return stability.execute(actor,card,option);
        if (card.id().startsWith(NexTimedProposals.PREFIX)) return diplomacy.act(actor,card,option);
        if (card.id().startsWith(NexColonyExpeditionOrders.PREFIX)) return colonyExpeditions.act(actor,card,option);
        if (card.id().startsWith(NexDecivTransactions.PREFIX)) return deciv.execute(actor,card,option);
        if (card.id().startsWith(NexRebellionSupply.PREFIX)) return rebellionSupply.act(actor,card,option);
        if (card.id().startsWith(NexRemnantClosures.PREFIX)) return endings.execute(actor,card,option);
        if (card.id().startsWith(NexCaptiveCores.PREFIX)) return captiveCores.execute(actor,card,option);
        if (card.id().startsWith(NexScientistJourney.PREFIX)) return scientist.execute(actor,card,option);
        if (offers.owns(card)) return offers.execute(actor,card,option);
        if (bar.owns(card)) return bar.accept(actor,card,option,this::accept);
        String id=card.id().substring(PREFIX.length());
        if (host.equals(actor) && option.startsWith("give.") && nativeIds.get(id) instanceof BaseHubMission m && supported(m)
                && live(m) && NexMissionSite.initial(m) && host.equals(owners.getOrDefault(id,host)) && !records.containsKey(id)) {
            for (var peer:participants.get().keySet()) if (!host.equals(peer) && option.equals("give."+CareerBoard.hash(peer))) {
                var r=terms(m,peer); if (r==null) return "发布人身份尚未就绪";
                bind(id,peer,m,r); return "执行权与报酬已交给该玩家";
            }
        }
        var m=contracts.get(id);
        if (!actor.equals(owners.get(id)) || !records.containsKey(id) || m==null) return "任务状态已变化";
        var r=CoopJson.parseObject(records.get(id));
        var fleet=CoopGuestMirrorHandle.current(actor);
        if ("recheck".equals(option) && actor.equals(r.get("actor")) && reviewable(id,r)) {
            recheck(id,r,m,actor,fleet);
            return reviewable(id,r) ? "原委托仍在等待凭据" : "已按原委托核对并续办";
        }
        if (payments.containsKey(id) || stationInterception.blocked(id) || !live(m)) return "任务状态已变化";
        if (m instanceof BuildStation build && (STATION_ABANDON.equals(option) || option.startsWith(STATION_HANDOFF)))
            return changeStation(id,build,r,actor,option);
        if (m instanceof ConquestMissionContact c && actor.equals(r.get("actor")) && "ACTIVE".equals(r.get("status")))
            return directConquest.choose(id,c,actor,option);
        if (!actor.equals(r.get("actor")) || !"ACTIVE".equals(r.get("status")) || !NexMissionSite.atSite(m,actor,fleet,sector,dock)) return "尚未抵达原生交接目标";
        if (m instanceof GroundBattleTutorial tut) {
            if ("start".equals(option) && tut.getCurrentStage()==GroundBattleTutorial.Stage.START) {
                Integer marines = tutorialOffer.marineCount(actor);
                if (marines == null) return "正在核对本人舰队的陆战队数量，请在原港再确认";
                startTutorial(id, r, tut, fleet, actor, marines);
                return "已提交本人的原生防守部署";
            }
            if ("finish".equals(option) && tut.getCurrentStage()==GroundBattleTutorial.Stage.TALK_TO_CONTACT_AFTER) {
                status(id,r,"COMMIT");
                tut.setCurrentStage(GroundBattleTutorial.Stage.COMPLETED,null,null);
                settle(id,r,m); return "防守结果已提交";
            }
        }
        var costs=NexMissionSite.materials(m);
        if (costs.isEmpty() || costs.values().stream().anyMatch(q->q<=0) || !option.equals("deliver."+CareerBoard.hash(json(costs)))) return "物资要求已变化";
        payments.put(id,json(Map.of("state","PAY","costs",costs,"tx",UUID.randomUUID().toString(),"actor",actor)));
        return "已确认本人的交付清单，等待货舱回执";
    }

    private boolean stationChanges(String id,BuildStation mission,Map<String,Object> terms,String actor) {
        var fleet=CoopGuestMirrorHandle.current(actor);
        return actor.equals(terms.get("actor")) && "ACTIVE".equals(terms.get("status")) && live(mission)
                && mission.getCurrentStage()==BuildStation.Stage.DELIVER && NativePassengerContracts.beforeDeadline(mission)
                && !payments.containsKey(id) && !stationInterception.blocked(id)
                && fleet!=null && fleet.isAlive() && !fleet.isDespawning() && fleet.getBattle()==null && !fleet.isInHyperspaceTransition();
    }

    private boolean eligibleStationReceiver(String actor,String peer) {
        return !host.equals(peer) && !actor.equals(peer) && connected.test(peer);
    }

    private String changeStation(String id,BuildStation mission,Map<String,Object> terms,String actor,String option) {
        if (!stationChanges(id,mission,terms,actor)) return "原建站委托正在核对，请稍后重试";
        if (STATION_ABANDON.equals(option)) {
            if (ABANDON_STAGE.get(mission)!=BaseHubMission.Abandon.ABANDON) return "原建站委托已锁定";
            mission.setImportant(false);
            mission.setCurrentStage(BaseHubMission.Abandon.ABANDON,null,null);
            settle(id,terms,mission);
            return "已放弃本人的建站委托";
        }
        if (NexMissionSite.originalBuilder(mission)==null) return "原施工船已变化";
        for (String peer:participants.get().keySet()) if (eligibleStationReceiver(actor,peer)
                && option.equals(STATION_HANDOFF+CareerBoard.hash(peer))) {
            terms.put("actor",peer);
            owners.put(id,peer);
            privateOwners.put(id,peer);
            records.put(id,json(terms));
            NexMissionTravel.bind(mission,peer);
            return "执行权与报酬已交给该玩家";
        }
        return "接手玩家的会话已变化";
    }

    private void startTutorial(String id, Map<String,Object> terms, GroundBattleTutorial tutorial, CampaignFleetAPI fleet,
                               String actor, int marines) {
        terms.put("tutorialMarines", marines);
        status(id, terms, "STARTING");
        var aid = tutorialAid(id, actor, marines);
        if (aid != null) transfers.queue(aid);
        NexMissionSite.startTutorial(sector, tutorial, fleet, actor);
        status(id, terms, NexMissionSite.tutorialStarted(sector, tutorial, actor) ? "ACTIVE" : "REVIEW");
    }

    static CareerTransfers.Effect tutorialAid(String id, String actor, int marines) {
        return marines >= 0 && marines < 150 ? new CareerTransfers.Effect(id + ".tutorial.marines", actor, "COMMODITY",
                com.fs.starfarer.api.impl.campaign.ids.Commodities.MARINES, "", 40) : null;
    }

    @Override public void advance() {
        attach(); offers.advance(); endings.advance(); captiveCores.advance(); scientist.advance(); deciv.advance(); diplomacy.refresh(); stability.advance(); government.advance(); prism.advance(); publicIntel.refresh();
        publicConquest.refresh();
        directConquest.advanceMarketOrders();
        legacyInvasion.advance();
        fragments.advance();
        reinforcement.advance();
        governorship.advance();
        donation.advance();
        colonyExpeditions.advance();
        rebellionSupply.advance();
        strategicActivity.refresh();
        for (var id:List.copyOf(records.keySet())) {
            var r=CoopJson.parseObject(records.get(id));
            var m=contracts.get(id); if (m==null) continue;
            try {
                if (m instanceof BuildStation build) stationInterception.advance(id,build,(String)r.get("actor"));
                if (m instanceof ConquestMissionContact conquest) directConquest.advance(id,conquest,(String)r.get("actor"));
                if (FINISHED.contains(r.get("status"))) continue;
                if (m instanceof GroundBattleTutorial tut) NexMissionSite.resumeTutorial(sector, tut, (String) r.get("actor"));
                if (payments.containsKey(id)) advanceEscrow(id,r,m);
                else if ("STARTING".equals(r.get("status")) || "REVIEW".equals(r.get("status")) && "STARTING".equals(r.get("reviewFrom"))) {
                    if (m instanceof GroundBattleTutorial tut && NexMissionSite.tutorialStarted(sector,tut,(String)r.get("actor"))) {
                        if (tut.getCurrentStage()==GroundBattleTutorial.Stage.START) tut.setCurrentStage(GroundBattleTutorial.Stage.BATTLE,null,null);
                        NexMissionSite.resumeTutorial(sector, tut, (String) r.get("actor"));
                        status(id,r,"ACTIVE");
                    } else {
                        r.put("reviewFrom","STARTING");
                        status(id,r,"REVIEW");
                    }
                } else if (!"REVIEW".equals(r.get("status"))) {
                    if ("COMMIT".equals(r.get("status")) && r.containsKey("militaryWitness") && NexMilitaryContract.initial(m)) {
                        if (m instanceof Nex_TacticallyBombardColony) {
                            var target=NexMilitaryContract.target(m);
                            if (target==null || !target.getMemoryWithoutUpdate().getBoolean("$tabo_bombardedColony")) {
                                status(id,r,"REVIEW");
                                continue;
                            }
                            // The native callback already rolled its patrol. Never roll it a second time.
                            m.setCurrentStage(com.fs.starfarer.api.impl.campaign.missions.TacticallyBombardColony.Stage.COMPLETED,null,null);
                        } else {
                            m.setCurrentStage(com.fs.starfarer.api.impl.campaign.missions.BaseDisruptIndustry.Stage.COMPLETED,null,null);
                        }
                    }
                    settle(id,r,m);
                }
            } catch (RuntimeException ex) {
                if (!"REVIEW".equals(r.get("status"))) r.put("reviewFrom",r.get("status"));
                status(id,r,"REVIEW");
                if (payments.containsKey(id)) {
                    var pay=CoopJson.parseObject(payments.get(id));
                    reviewPayment(id,pay);
                }
                CoopLog.warn(getClass(),"Unconfirmed personal mission " + id,ex);
            }
        }
    }
    private void settle(String id,Map<String,Object> r,BaseHubMission m) {
        if (m.getResult()==null) return;
        boolean success=m.getResult().success;
        if (success && !"COMMIT".equals(r.get("status"))) { status(id,r,"OTHER"); return; }
        boolean noPenalty=m.getCurrentStage() instanceof EventCancelReason || m.getCurrentStage()==null;
        if (!success && !noPenalty && !"FAILED".equals(Objects.toString(m.getCurrentStage()))) noPenalty=m.canAbandonWithoutPenalty();
        String actor=(String)r.get("actor");
        if (success) {
            if (m instanceof GroundBattleTutorial) sector.getMemoryWithoutUpdate().set("$nex_gbTut_missionCompleted",true);
            for (String kind:List.of("credits","xp")) {
                int quantity=((Number)r.get(kind)).intValue();
                if (quantity>0) transfers.queue(new CareerTransfers.Effect(id+"."+kind,actor,kind.toUpperCase(Locale.ROOT),"","",quantity));
            }
        }
        if (success || !noPenalty) CoopGuestMilitaryBountyStanding.queue(sector.getPersistentData(),id,actor,(String)r.get("rep"),success);
        status(id,r,success?"SUCCESS":noPenalty?"CANCELLED":"FAILURE");
    }
    private boolean reviewable(String id, Map<String,Object> terms) {
        String raw=payments.get(id);
        return "REVIEW".equals(terms.get("status")) || raw!=null && "REVIEW".equals(CoopJson.parseObject(raw).get("state"));
    }

    private void recheck(String id, Map<String,Object> terms, BaseHubMission m, String actor, CampaignFleetAPI fleet) {
        String raw=payments.get(id);
        if (raw!=null) {
            var payment=CoopJson.parseObject(raw);
            if (!actor.equals(payment.get("actor"))) return;
            String tx=(String)payment.get("tx");
            boolean refund="REFUND".equals(payment.get("resume"));
            boolean paid=true;
            for (var item:costs(payment).entrySet()) {
                var debit=paymentEffect(tx,actor,item,false);
                var credit=paymentEffect(tx,actor,item,true);
                paid&="APPLIED".equals(transfers.status(debit.id()));
                refund|=transfers.isQueued(credit.id());
                transfers.recheck(debit);
                transfers.recheck(credit);
            }
            boolean nativeCommit="COMMIT".equals(payment.get("resume")) || "COMMIT".equals(terms.get("reviewFrom"))
                    || "COMMIT".equals(terms.get("status")) || paid && !payment.containsKey("resume");
            payment.put("state",refund ? "REFUND" : nativeCommit ? "COMMIT" : "PAY");
            payments.put(id,json(payment));
            status(id,terms,nativeCommit && !refund ? "COMMIT" : "ACTIVE");
            try {
                advanceEscrow(id,terms,m);
            } catch (RuntimeException ex) {
                terms.put("reviewFrom",terms.get("status"));
                status(id,terms,"REVIEW");
                reviewPayment(id,CoopJson.parseObject(payments.get(id)));
                CoopLog.warn(getClass(),"Unconfirmed personal mission " + id,ex);
            }
            return;
        }
        if (m instanceof GroundBattleTutorial tutorial) {
            if (NexMissionSite.tutorialStarted(sector,tutorial,actor)) {
                if (tutorial.getCurrentStage()==GroundBattleTutorial.Stage.START)
                    tutorial.setCurrentStage(GroundBattleTutorial.Stage.BATTLE,null,null);
                status(id,terms,tutorial.getCurrentStage()==GroundBattleTutorial.Stage.COMPLETED ? "COMMIT" : "ACTIVE");
                settle(id,terms,m);
            } else if (tutorial.getCurrentStage()==GroundBattleTutorial.Stage.START && NexMissionSite.BATTLE.get(tutorial)==null
                    && NexMissionSite.atSite(tutorial,actor,fleet,sector,dock)) {
                Integer marines = tutorialOffer.marineCount(actor);
                if (terms.get("tutorialMarines") instanceof Number saved) marines = saved.intValue();
                if (marines != null) startTutorial(id, terms, tutorial, fleet, actor, marines);
            }
            return;
        }
        if (terms.get("militaryWitness") instanceof String witness && !witness.isBlank()) {
            var market=NexMilitaryContract.target(m);
            if (m.getResult()!=null && m.getResult().success || NexMilitaryContract.matches(sector,m,terms,market)
                    && (!(m instanceof Nex_TacticallyBombardColony)
                    || market.getMemoryWithoutUpdate().getBoolean("$tabo_bombardedColony"))) {
                status(id,terms,"COMMIT");
                if (m.getResult()==null) {
                    if (m instanceof Nex_TacticallyBombardColony)
                        m.setCurrentStage(com.fs.starfarer.api.impl.campaign.missions.TacticallyBombardColony.Stage.COMPLETED,null,null);
                    else m.setCurrentStage(com.fs.starfarer.api.impl.campaign.missions.BaseDisruptIndustry.Stage.COMPLETED,null,null);
                }
                settle(id,terms,m);
            }
        } else if (!terms.containsKey("reviewFrom") && sector.getIntelManager().hasIntel(m) && NexMissionSite.initial(m)) {
            status(id,terms,"ACTIVE");
        }
    }

    private void reviewPayment(String id, Map<String,Object> payment) {
        if (!"REVIEW".equals(payment.get("state"))) payment.put("resume",payment.get("state"));
        payment.put("state","REVIEW");
        payments.put(id,json(payment));
    }

    private static Map<String,Integer> costs(Map<String,Object> payment) {
        var costs=new TreeMap<String,Integer>();
        ((Map<?,?>)payment.get("costs")).forEach((item,q)->costs.put((String)item,((Number)q).intValue()));
        return costs;
    }

    private static CareerTransfers.Effect paymentEffect(String tx,String actor,Map.Entry<String,Integer> item,boolean refund) {
        return new CareerTransfers.Effect(tx+(refund ? ".return." : ".pay.")+item.getKey(),actor,"COMMODITY",
                item.getKey(),"",refund ? item.getValue() : -item.getValue());
    }

    private void advanceEscrow(String id,Map<String,Object> terms,BaseHubMission m) {
        var payment=CoopJson.parseObject(payments.get(id));
        String phase=(String)payment.get("state"), tx=(String)payment.get("tx"), actor=(String)payment.get("actor");
        if ("REVIEW".equals(phase)) return;
        if ("COMMIT".equals(phase)) {
            if (!actor.equals(owners.get(id)) || !actor.equals(terms.get("actor"))) return;
            boolean paid = costs(payment).entrySet().stream().allMatch(item ->
                    "APPLIED".equals(transfers.status(paymentEffect(tx,actor,item,false).id())));
            if (paid && NexMissionSite.confirmDelivery(sector,m,tx)) { settle(id,terms,m); payments.remove(id); }
            else reviewPayment(id,payment);
            return;
        }
        var costs=costs(payment);
        boolean ownsDelivery = actor.equals(owners.get(id)) && actor.equals(terms.get("actor"))
                && costs.equals(NexMissionSite.materials(m));
        var fleet = CoopGuestMirrorHandle.current(actor);
        if ("PAY".equals(phase) && ownsDelivery && live(m) && fleet == null) return;
        boolean atSite=ownsDelivery && NexMissionSite.atSite(m,actor,fleet,sector,dock);
        boolean refund="REFUND".equals(phase) || !atSite;
        for (var key:costs.keySet()) if ("REFUSED".equals(transfers.status(tx+".pay."+key))) refund=true;
        if (refund) { payment.put("state","REFUND");payments.put(id,json(payment)); }
        boolean ready=true;
        for (var item:costs.entrySet()) {
            var debit=paymentEffect(tx,actor,item,false);
            if (!refund) transfers.queue(debit);
            if (!transfers.isQueued(debit.id())) continue;
            String state=transfers.status(debit.id());
            if (refund && "REFUSED".equals(state)) continue;
            if (refund && "APPLIED".equals(state)) {
                var undo=paymentEffect(tx,actor,item,true);
                transfers.queue(undo);
                state=transfers.status(undo.id());
                if ("REFUSED".equals(state)) {reviewPayment(id,payment);return;}
            }
            if ("REVIEW".equals(state)) {reviewPayment(id,payment);return;}
            ready&="APPLIED".equals(state);
        }
        if (!ready) return;
        if (refund) { payments.remove(id); return; }
        if (!NexMissionSite.prepareDelivery(sector,m,tx,costs)) {
            payment.put("state","REFUND");
            payments.put(id,json(payment));
            return;
        }
        payment.put("state","COMMIT");payments.put(id,json(payment));status(id,terms,"COMMIT");
        if (NexMissionSite.confirmDelivery(sector,m,tx)) { settle(id,terms,m);payments.remove(id); }
        else reviewPayment(id,payment);
    }

    @Override public void raid(String actor, coop.colony.CoopRaidOutcomeSync.Outcome result) {
        if (result.decivilized() || !actor.equals(result.actingPlayerId()) || sector.getEconomy()==null) return;
        var market=sector.getEconomy().getMarket(result.marketId());
        if (market==null || !NativeCareerMissions.near(CoopGuestMirrorHandle.current(actor),market.getPrimaryEntity())) return;
        completeMilitary(actor,market,result.outcomeId(),m -> NexMilitaryContract.raid(m,market,result),true);
    }

    @Override public void reportAgentAction(exerelin.campaign.intel.agents.CovertActionIntel action) {
        if (!(action instanceof exerelin.campaign.intel.agents.SabotageIndustry sabotage) || sabotage.getResult()==null
                || !sabotage.getResult().isSuccessful() || !(sabotage.getAgent() instanceof NexAgentRoster.Personal agent)) return;
        var order=NexAgentRoster.paidSabotage(sector,agent,sabotage);
        var industry=sabotage.getIndustry();
        var market=sabotage.getMarket();
        if (order==null || market==null || industry==null || market.getIndustry(industry.getId())!=industry) return;
        completeMilitary(agent.owner,market,order,m -> NexMilitaryContract.industry(m)==industry,false);
    }

    private void completeMilitary(String actor,MarketAPI market,String witness,java.util.function.Predicate<BaseHubMission> matches,boolean field) {
        for (var entry:contracts.entrySet()) {
            var m=entry.getValue();
            if (!NexMilitaryContract.supported(m) || !live(m) || !actor.equals(owners.get(entry.getKey()))) continue;
            var row=CoopJson.parseObject(records.get(entry.getKey()));
            if (!"ACTIVE".equals(row.get("status")) || !actor.equals(row.get("actor"))
                    || !NexMilitaryContract.matches(sector,m,row,market) || !matches.test(m)) continue;
            row.put("militaryWitness",witness);
            status(entry.getKey(),row,"COMMIT");
            if (m instanceof Nex_TacticallyBombardColony bombard) {
                // The original listener owns the delayed patrol roll and the correct market flag.
                CoopDelayedMissionPursuit.run(sector,"tabo",actor,market.getFactionId(),
                        () -> bombard.reportTacticalBombardmentFinished(null,market,null));
                bombard.setCurrentStage(com.fs.starfarer.api.impl.campaign.missions.TacticallyBombardColony.Stage.COMPLETED,null,null);
            } else if (m instanceof Nex_DisruptIndustry disrupt) {
                if (field) disrupt.reportRaidToDisruptFinished(null,market,null,NexMilitaryContract.industry(m));
                disrupt.setCurrentStage(com.fs.starfarer.api.impl.campaign.missions.BaseDisruptIndustry.Stage.COMPLETED,null,null);
            }
            settle(entry.getKey(),row,m);
        }
    }

    @Override public void reportMarketTransfered(MarketAPI market,FactionAPI next,FactionAPI old,boolean player,boolean capture,List<String> affected,float rep) {
        if (next==null || old==null || market==null || old==next || market.getFaction()!=next) return;
        rebellionSupply.transferred(market,next,capture);
        coop.colony.CoopColonyProvenance.clear(market);
        publicConquest.transferred(market,next,old,player,capture);
        for (var e:contracts.entrySet()) {
            if (!(e.getValue() instanceof ConquestMissionContact m) || m.getCurrentStage()!=ConquestMissionContact.Stage.CAPTURE
                    || NexMissionSite.CONQUEST.get(m)!=market || !live(m)) continue;
            var r=CoopJson.parseObject(records.get(e.getKey()));
            if (NexMissionSite.SPONSOR.get(m)!=next) {
                m.reportMarketTransfered(market,next,old,player,capture,affected,rep); continue;
            }
            boolean verified=directConquest.delivered(e.getKey(),(String)r.get("actor"),market,next,old,capture);
            if (!verified && capture && !player && next==market.getFaction()) for (var subject:invasions.captureSubjects(market)) {
                if (!(subject.intel() instanceof InvasionIntel invasion) || invasion.getTarget()!=market || invasion.getFaction()!=next
                        || invasion.getTargetFaction()!=old || !invasions.paidCapture((String)r.get("actor"),subject,market,old.getId(),next.getId())) continue;
                var ground=invasion.getGroundBattle();
                if (NexGuestInvasionCapture.wins(ground,market,next,old) && NexGuestInvasionCapture.contributed(invasion,ground,next)) {verified=true;break;}
            }
            if (verified) { status(e.getKey(),r,"COMMIT");m.setCurrentStage(ConquestMissionContact.Stage.COMPLETED,null,null); }
            else m.setCurrentStage(EventCancelReason.ALREADY_CAPTURED,null,null);
            settle(e.getKey(),r,m);
        }
    }
    @Override public void reportInvadeLoot(InteractionDialogAPI dialog,MarketAPI m,TempDataInvasion action,CargoAPI loot) {}
    @Override public void reportInvasionRound(InvasionRoundResult result,CampaignFleetAPI fleet,MarketAPI m,float attackers,float defenders) {}
    @Override public void reportInvasionFinished(CampaignFleetAPI fleet,FactionAPI attacker,MarketAPI m,float rounds,boolean won) {}
}
