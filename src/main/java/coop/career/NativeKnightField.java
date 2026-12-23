package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicKnightErrant;
import coop.net.CoopJson;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Function;

import static com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicKnightErrant.Stage;
import static coop.compat.CoopNexCommandLedger.json;

/** Owner-operated RC8 Knight Errant visits, with one native branch and a personal payment ledger. */
final class NativeKnightField {
    static final String STORY="lke_mazBarAgentRespSiyavong";
    static final String TRAIT="NATIVE_KNIGHT_TRAIT";
    static final String CONTACT="NATIVE_KNIGHT_CONTACT_FLAG";
    private static final String PREFIX="KNIGHT_FIELD.";
    private static final String RAIDED="$lke_raidedMazalotForVirens";
    private static final String MEETING="$lkeMeetingSet", WAIT_FOR_MEETING="$lkeMeetingWait", PATH_ATTITUDE="$luddicAttitudePather";
    private static final Set<String> STOCK_MUTATIONS=Set.of("lke_chalcedonThreatSedge2","lke_chalcedonLookingRecruiter",
            "lke_chalcedonLookingBornanewA3","lke_chalcedonLookingRecC2b","lke_chalcedonBarMeetingSet","lke_sedgeShowPic2",
            "lke_chalcedonBarBribe5k","lke_chalcedonBarBribe3k","lke_chalcedonBarBribe2k","lke_chalcedonBarBribe1kOffer",
            "llke_chalcedonBarBribeWalk","lke_chalcedonBarNextday6","lke_barMammoniteDrink5","lke_barMammoniteDrink6",
            "lke_chalcedonBarSedge1","lke_chalcedonBarSedgeRespTea3","lke_askSedgeSmashA","lke_askSedgeSmashB",
            "lke_sedgeFaithA","lke_sedgeFaithB","lke_askSedgeMurderB","lke_askSedgeMurderD","lke_askSedgeMurderE",
            "lke_chalcedonSedgeKillOptD","lke_chalcedonSedgeKillOptE","lke_sedgeEndBarShoot","lke_sedgeEndShoot",
            "lke_sedgeEndGuardShoot","lke_sedgeEndShoot2","lke_sedgeEndShootEnd","lke_sedgeEnd2",
            "lke_mazBarAgentRespBribe2","lke_mazBarAgentRespSiyavong","lke_returnToGileadDeadJaspis4",
            "lke_returnToGileadDeadJaspis6a2","lke_returnToGileadDeadJaspis6b2","lke_returnToGileadDeadJaspis6c2",
            "lke_returnToGileadDeadJaspis6d","lke_endingJaspis1","lke_endingWrapup1","lke_endingWrapup2","lke_virensRaidStart");
    private static final Set<String> TRAITS=Set.of("$luddicAttitudeAgnostic","$luddicAttitudeFaithful","$ethosTruth","$ethosFreedom","$ethosLiar");
    private static final Set<String> SEDGE_FLAGS=Set.of("$shotSedge","$killedSedge","$shotSedgeOutside","$gotSedgeFaithSpeech",
            "$agreedWithSedgeTheology","sedge-contact","sedge-contact-faith","sedge-contact-after-rebuke");
    private static final VarHandle CHALCEDON=field("chalcedon",MarketAPI.class), MAZALOT=field("mazalot",MarketAPI.class),
            GILEAD=field("gilead",MarketAPI.class), VIRENS=field("nile_virens",PersonAPI.class),
            BORNANEW=field("bornanew",PersonAPI.class), JASPIS=field("jaspis",PersonAPI.class);
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Function<String,CampaignFleetAPI> fleets;
    private final BiPredicate<String,String> docked;
    private final Map<String,String> owners, transactions, raidOwners, handovers;

    private enum Choice {
        ASK(Stage.GO_TO_CHALCEDON,"向原查尔塞冬港的官员打听招募人"),
        MAMMONITE(Stage.GO_TO_CHALCEDON,"用本人 5,000 信用点委托掮客安排会面"),
        MAMMONITE_HAGGLE(Stage.GO_TO_CHALCEDON,"议价到 3,000 信用点，委托掮客安排会面"),
        MAMMONITE_FINAL(Stage.GO_TO_CHALCEDON,"先作势离开，再接受 2,000 信用点的最终报价"),
        SEDGE(Stage.CONTACT_RECRUITER,"请原招募人塞奇说出博恩纽的去向，随后让他离开"),
        SEDGE_FAITH(Stage.CONTACT_RECRUITER,"在追问塞奇的做法后认同其信仰观点，让他离开"),
        SEDGE_REBUKE(Stage.CONTACT_RECRUITER,"质问塞奇的做法并反驳其信仰观点，让他离开"),
        SEDGE_SHOT(Stage.CONTACT_RECRUITER,"听取博恩纽的去向后，向塞奇开枪"),
        PORTMASTER(Stage.GO_TO_MAZALOT,"与马扎洛特港务官交涉，取得维伦斯的通讯号"),
        SUPPLIES(Stage.GO_TO_MAZALOT,"向马扎洛特军需官打听维伦斯"),
        ADMIN(Stage.GO_TO_MAZALOT,"向卡托索取维伦斯线索"),
        FREEBIE(Stage.GO_TO_MAZALOT,"接受维伦斯主动发来的会面邀请"),
        BRIBE(Stage.GO_TO_MAZALOT,"用本人 6,000 信用点向治安官买线索"),
        INTEL(Stage.GO_TO_MAZALOT,"花费本人 1 故事点，冒充塞亚冯取得线索"),
        VIRENS(Stage.CONTACT_VIRENS,"与原维伦斯会面并取得博恩纽的坐标"),
        RAID(Stage.CONTACT_VIRENS,"准备从原据点突袭并拘押维伦斯"),
        RAID_LEAD(Stage.CONTACT_VIRENS,"向被拘押的维伦斯询问博恩纽的坐标"),
        ESCORT(Stage.CONTACT_BORNANEW,"劝博恩纽随本人返回基列"),
        RELEASE(Stage.CONTACT_BORNANEW,"让博恩纽离开，承诺为他保密"),
        RELEASE_AGNOSTIC(Stage.CONTACT_BORNANEW,"祝愿博恩纽自由生活，让他离开"),
        RELEASE_FAITHFUL(Stage.CONTACT_BORNANEW,"祝博恩纽的道路蒙福，让他离开"),
        SUBSTITUTE(Stage.RETURN_TO_GILEAD2,"在马扎洛特为博恩纽安排替代遗体"),
        RETURN_ALIVE(Stage.RETURN_TO_GILEAD,"将博恩纽交给雅斯皮斯"),
        RETURN_GOODBYE(Stage.RETURN_TO_GILEAD,"将博恩纽交给雅斯皮斯，并与本人告别"),
        RETURN_BODY(Stage.RETURN_TO_GILEAD2,"以替代遗体向雅斯皮斯报告死讯"),
        TRUTH(Stage.RETURN_TO_GILEAD2,"向雅斯皮斯说明真相并请求她接受"),
        FREED(Stage.RETURN_TO_GILEAD2,"向雅斯皮斯说明真相并为博恩纽的自由辩护"),
        FETCH(Stage.RETURN_TO_GILEAD2,"向雅斯皮斯说明真相，询问是否还要带他回来"),
        THREAT(Stage.RETURN_TO_GILEAD2,"向雅斯皮斯说明真相，质问她是否要一具真遗体");
        final Stage stage;
        final String label;
        Choice(Stage stage,String label){this.stage=stage;this.label=label;}
        String id(){return PREFIX+name();}
        static Choice read(String raw) {
            if (!raw.startsWith(PREFIX)) return null;
            try { return valueOf(raw.substring(PREFIX.length())); }
            catch (IllegalArgumentException invalid) {return null;}
        }
        int credits() {
            return switch(this) { case BRIBE -> 6000; case MAMMONITE -> 5000; case MAMMONITE_HAGGLE -> 3000; case MAMMONITE_FINAL -> 2000; default -> 0; };
        }
        boolean ending(){return this!=SUBSTITUTE && (stage==Stage.RETURN_TO_GILEAD || stage==Stage.RETURN_TO_GILEAD2);}
    }
    private record Decision(String actor,String tx,Choice choice,String phase,String site) {
        Decision at(String phase){return new Decision(actor,tx,choice,phase,site);}
        String wire(){return json(List.of(actor,tx,choice.name(),phase,site));}
        static Decision read(String raw) {
            var data=(List<?>)CoopJson.parse(raw);
            return new Decision((String)data.get(0),(String)data.get(1),Choice.valueOf((String)data.get(2)),
                    (String)data.get(3),data.size()>4?(String)data.get(4):"");
        }
        CareerTransfers.Effect price(){
            if (choice.credits()>0) return new CareerTransfers.Effect(tx+".knight.bribe",actor,"CREDITS","","",-choice.credits());
            if (choice==Choice.INTEL) return new CareerTransfers.Effect(tx+".knight.story",actor,NativeStoryPointReceipt.KIND,STORY,"mazalot",-1);
            if (choice==Choice.RAID) return new CareerTransfers.Effect("academy.raid."+tx,actor,AcademyContactRaid.KIND,
                    AcademyContactRaid.VIRENS_COMPOUND.name(),site,1);
            return null;
        }
    }

    NativeKnightField(SectorAPI sector,String host,CareerTransfers transfers,Function<String,CampaignFleetAPI> fleets,
                     BiPredicate<String,String> docked,Map<String,String> owners) {
        this.sector=sector;this.host=host;this.transfers=transfers;this.fleets=fleets;this.docked=docked;this.owners=owners;
        transactions=CareerBoard.table(sector.getPersistentData(),"knightFieldDecisions");
        raidOwners=CareerBoard.table(sector.getPersistentData(),"knightCompoundRaidOwners");
        handovers=CareerBoard.table(sector.getPersistentData(),"knightHandovers");
    }
    private static VarHandle field(String name,Class<?> type){
        try{return MethodHandles.privateLookupIn(LuddicKnightErrant.class,MethodHandles.lookup()).findVarHandle(LuddicKnightErrant.class,name,type);}
        catch(ReflectiveOperationException unavailable){return null;}
    }
    private static MarketAPI market(VarHandle field,LuddicKnightErrant mission){return field==null?null:(MarketAPI)field.get(mission);}
    private static PersonAPI person(VarHandle field,LuddicKnightErrant mission){return field==null?null:(PersonAPI)field.get(mission);}
    static boolean guards(String option){return option!=null && STOCK_MUTATIONS.contains(option);}
    boolean pending(String id){return transactions.containsKey(id);}
    boolean awaitingHandover(String id) { return handovers.containsKey(id); }

    void bindTravel(String id, LuddicKnightErrant mission, String owner) {
        NexMissionTravel.bind(mission, owner);
        if (owner == null) handovers.put(id, "RELEASED");
        else handovers.remove(id);
    }

    private MarketAPI venue(LuddicKnightErrant mission,Choice option){
        if (option.stage==Stage.GO_TO_CHALCEDON || option.stage==Stage.CONTACT_RECRUITER) return market(CHALCEDON,mission);
        if (option.ending()) return market(GILEAD,mission);
        return market(MAZALOT,mission);
    }
    private boolean at(String actor,MarketAPI market){
        var fleet=fleets.apply(actor);
        return fleet!=null && fleet.isAlive() && !fleet.isDespawning() && fleet.getBattle()==null && !fleet.isInHyperspaceTransition()
                && market!=null && market.isInEconomy() && !market.isHidden() && sector.getEconomy()!=null
                && sector.getEconomy().getMarket(market.getId())==market && docked.test(actor,market.getId())
                && NativeCareerMissions.near(fleet,market.getPrimaryEntity());
    }
    private static boolean contact(MarketAPI market,PersonAPI person){
        return person!=null && person.getMarket()==market && market.getCommDirectory()!=null
                && market.getCommDirectory().getEntryForPerson(person.getId())!=null;
    }
    private static PersonAPI sedge(SectorAPI sector,MarketAPI market) {
        var people=sector.getImportantPeople();
        var candidate=people==null?null:people.getPerson(People.SEDGE);
        return market!=null && contact(market,candidate) && candidate.getFaction()!=null
                && Factions.LUDDIC_PATH.equals(candidate.getFaction().getId()) ? candidate : null;
    }
    private boolean live(LuddicKnightErrant mission,Choice choice) {
        return sector.getMemoryWithoutUpdate().get(NativeKnightOptions.REF)==mission && mission.getCurrentStage()==choice.stage
                && mission.getResult()==null && !mission.isEnding() && !mission.isEnded();
    }
    private boolean permitted(LuddicKnightErrant mission,Choice option,String actor){
        var site=venue(mission,option);
        if (!live(mission,option) || !at(actor,site)) return false;
        var flags=sector.getMemoryWithoutUpdate();
        var port=site.getMemoryWithoutUpdate();
        return switch (option) {
            case MAMMONITE, MAMMONITE_HAGGLE, MAMMONITE_FINAL -> sector.getClock()!=null && sedge(sector,site)!=null
                    && !port.getBoolean(MEETING) && port.getInt("$lkeBuggedVIPs")<=1;
            case SEDGE, SEDGE_FAITH, SEDGE_REBUKE, SEDGE_SHOT -> !port.getBoolean(WAIT_FOR_MEETING) && sedge(sector,site)!=null;
            case PORTMASTER -> hasPost(site,Ranks.POST_PORTMASTER) && contact(site,person(VIRENS,mission));
            case SUPPLIES -> hasPost(site,Ranks.POST_SUPPLY_OFFICER) && contact(site,person(VIRENS,mission));
            case ADMIN -> site.getAdmin()!=null && "dardan_kato".equals(site.getAdmin().getId())
                    && contact(site,site.getAdmin()) && contact(site,person(VIRENS,mission)) && !port.getBoolean("$dardanWontTalkLKE");
            case FREEBIE -> flags.getBoolean("$lke_didMazBarAgentEncounter") && port.getInt("$buggedVIPsAboutBornanew")>1
                    && !port.getBoolean("$lkeSetUpVirensMeeting");
            case BRIBE, INTEL -> flags.getBoolean("$lke_didMazBarAgentEncounter") && contact(site,person(VIRENS,mission));
            case VIRENS -> contact(site,person(VIRENS,mission)) && !flags.getBoolean(RAIDED);
            case RAID -> contact(site,person(VIRENS,mission)) && !flags.getBoolean(RAIDED)
                    && AcademyContactRaid.VIRENS_COMPOUND.validTarget(sector,site.getPrimaryEntity())
                    && !CoopAcademyRuinsMission.adjacentThreat(fleets.apply(actor));
            case RAID_LEAD -> flags.getBoolean(RAIDED) && contact(site,person(VIRENS,mission));
            case ESCORT, RELEASE, RELEASE_AGNOSTIC, RELEASE_FAITHFUL -> person(BORNANEW,mission)!=null;
            case SUBSTITUTE -> !flags.getBoolean("$lke_helpedFakeBornanewDeath");
            case RETURN_BODY -> flags.getBoolean("$lke_helpedFakeBornanewDeath") && contact(site,person(JASPIS,mission));
            case RETURN_ALIVE, RETURN_GOODBYE, TRUTH, FREED, FETCH, THREAT -> contact(site,person(JASPIS,mission));
            default -> true;
        };
    }
    private static boolean hasPost(MarketAPI market,String post) {
        return market.getPeopleCopy()!=null && market.getPeopleCopy().stream().anyMatch(person -> post.equals(person.getPostId()) && contact(market,person));
    }

    List<CareerBoard.Choice> choices(String id,Object intel,String actor){
        if (!(intel instanceof LuddicKnightErrant mission) || host.equals(actor) || !actor.equals(owners.get(id)) || pending(id)) return List.of();
        return Arrays.stream(Choice.values()).filter(option -> permitted(mission,option,actor))
                .map(option -> new CareerBoard.Choice(option.id(),option.label)).toList();
    }
    NativeMissionChoice.NativeReply choose(String id,Object intel,String actor,String key){
        var action=Choice.read(key);
        if (action==null) return null;
        if (choices(id,intel,actor).stream().noneMatch(option -> key.equals(option.id())))
            return new NativeMissionChoice.NativeReply("原剧情人物、办理地点或执行人已变化");
        var mission=(LuddicKnightErrant)intel;
        var place=venue(mission,action);
        String site=switch(action) {
            case RAID -> place.getPrimaryEntity().getId();
            case SEDGE, SEDGE_FAITH, SEDGE_REBUKE, SEDGE_SHOT -> place.getMemoryWithoutUpdate().getBoolean(MEETING)?"alley":"";
            default -> "";
        };
        var choice=new Decision(actor,UUID.randomUUID().toString(),action,"READY",site);
        transactions.put(id,choice.wire());
        advance(id,mission,choice);
        return new NativeMissionChoice.NativeReply(pending(id)?"已登记本人的剧情选择，等待回执":"原剧情已推进");
    }
    void advance(Map<String,IntelInfoPlugin> missions){
        for (var entry:List.copyOf(transactions.entrySet())) {
            var decision=Decision.read(entry.getValue());
            if (missions.get(entry.getKey()) instanceof LuddicKnightErrant mission) advance(entry.getKey(),mission,decision);
            else if ("READY".equals(decision.phase()) && decision.price()!=null) {
                if (decision.choice()==Choice.RAID) revokeRaid(entry.getKey(),decision.price());
                else refund(entry.getKey(),decision);
            }
        }
    }
    boolean reviewable(String id, String actor) {
        String raw = transactions.get(id);
        if (raw == null) return false;
        var row = Decision.read(raw);
        return row.actor().equals(actor) && List.of("REVIEW", "CHOSEN_REVIEW", "REFUND").contains(row.phase());
    }

    void recheck(String id, LuddicKnightErrant mission) {
        var row = Decision.read(transactions.get(id));
        if (!row.actor().equals(owners.get(id))) return;
        var cost = row.price();
        if (row.choice() == Choice.RAID) {
            if (row.actor().equals(raidOwners.get(id)) && sector.getMemoryWithoutUpdate().getBoolean(RAIDED)) {
                standing(row,person(VIRENS,mission),null,-.50f,RepLevel.VENGEFUL,0);
                transactions.remove(id);
            } else if (!"CHOSEN_REVIEW".equals(row.phase())) {
                transfers.recheck(cost);
                transfers.recheck(AcademyContactRaid.revocation(cost));
                transactions.put(id,row.at("READY").wire());
                advanceRaid(id,mission,row.at("READY"));
            }
            return;
        }
        if (cost != null && transfers.isQueued(refundEffect(row).id())) {
            transfers.recheck(refundEffect(row));
            refund(id, row);
            return;
        }
        if ("CHOSEN_REVIEW".equals(row.phase())) {
            row = row.at("CHOSEN");
        } else if (cost != null && transfers.recheck(cost)
                || live(mission, row.choice()) && (cost == null || "APPLIED".equals(transfers.status(cost.id())))) {
            row = row.at("READY");
        } else {
            return;
        }
        transactions.put(id,row.wire());
        advance(id,mission,row);
    }

    private void advance(String id,LuddicKnightErrant mission,Decision row){
        if (List.of("REVIEW", "CHOSEN_REVIEW").contains(row.phase())) return;
        if ("REFUND".equals(row.phase())) {
            refund(id,row);
            return;
        }
        if (row.choice()==Choice.RAID) {
            advanceRaid(id,mission,row);
            return;
        }
        boolean valid=row.actor().equals(owners.get(id)) && live(mission,row.choice());
        var cost=row.price();
        if ("READY".equals(row.phase()) && cost!=null) {
            if (valid) transfers.queue(cost);
            String status=transfers.status(cost.id());
            if (!transfers.isQueued(cost.id()) || "REFUSED".equals(status)) { transactions.remove(id); return; }
            if ("REVIEW".equals(status)) {transactions.put(id,row.at("REVIEW").wire());return;}
            if (!"APPLIED".equals(status)) return;
            if (!valid) {
                refund(id,row);
                return;
            }
        }
        Stage result=result(row.choice());
        if ("READY".equals(row.phase())) {
            if (!valid) { transactions.remove(id); return; }
            transactions.put(id,row.at("CHOSEN").wire());
            applyNative(mission,row,result);
        } else if (valid && mission.getCurrentStage()!=result) {
            applyNative(mission,row,result);
        }
        if (mission.getCurrentStage()!=result || row.choice()==Choice.SUBSTITUTE && !sector.getMemoryWithoutUpdate().getBoolean("$lke_helpedFakeBornanewDeath")) {
            if (!live(mission,row.choice())) transactions.put(id,row.at("CHOSEN_REVIEW").wire());
            return;
        }
        reward(mission,row);
        transactions.remove(id);
    }

    private void refund(String id,Decision decision) {
        var cost=decision.price();
        String status=transfers.status(cost.id());
        if (!transfers.isQueued(cost.id()) || "REFUSED".equals(status)) { transactions.remove(id); return; }
        if ("REVIEW".equals(status)) { transactions.put(id,decision.at("REVIEW").wire()); return; }
        if (!"APPLIED".equals(status)) return;
        var refund=refundEffect(decision);
        transactions.put(id,decision.at("REFUND").wire());
        transfers.queue(refund);
        if ("APPLIED".equals(transfers.status(refund.id()))) transactions.remove(id);
    }
    private static CareerTransfers.Effect refundEffect(Decision row) {
        var cost=row.price();
        return row.choice()==Choice.INTEL?NativeStoryPointReceipt.refund(cost):
                new CareerTransfers.Effect(cost.id()+".refund",row.actor(),"CREDITS","","",-cost.quantity());
    }
    private static Stage result(Choice choice){
        return switch (choice) {
            case ASK, MAMMONITE, MAMMONITE_HAGGLE, MAMMONITE_FINAL -> Stage.CONTACT_RECRUITER;
            case SEDGE, SEDGE_FAITH, SEDGE_REBUKE, SEDGE_SHOT -> Stage.GO_TO_MAZALOT;
            case PORTMASTER, SUPPLIES, ADMIN, FREEBIE, BRIBE, INTEL, RAID -> Stage.CONTACT_VIRENS;
            case VIRENS, RAID_LEAD -> Stage.CONTACT_BORNANEW;
            case ESCORT -> Stage.RETURN_TO_GILEAD;
            case RELEASE, RELEASE_AGNOSTIC, RELEASE_FAITHFUL, SUBSTITUTE -> Stage.RETURN_TO_GILEAD2;
            default -> Stage.COMPLETED;
        };
    }
    private void advanceRaid(String id,LuddicKnightErrant mission,Decision row) {
        var flags=sector.getMemoryWithoutUpdate();
        var market=venue(mission,Choice.RAID);
        var target=market==null?null:market.getPrimaryEntity();
        var permit=row.price();
        if (!row.actor().equals(owners.get(id)) || !live(mission,Choice.RAID)
                || !AcademyContactRaid.VIRENS_COMPOUND.validTarget(sector,target) || !row.site().equals(target.getId())) {
            if ("READY".equals(row.phase())) revokeRaid(id,permit);
            else transactions.put(id,row.at("CHOSEN_REVIEW").wire());
            return;
        }
        if ("READY".equals(row.phase())) {
            if (flags.getBoolean(RAIDED)) { revokeRaid(id,permit); return; }
            transfers.queue(permit);
            if ("REFUSED".equals(transfers.status(permit.id()))) {transactions.remove(id);return;}
            if (!"APPLIED".equals(transfers.status(permit.id()))) return;
            transactions.put(id,row.at("CHOSEN").wire());
            if (!NativeIndependentStory.call(mission,"didMazalotRaid")) {
                transactions.put(id,row.at("CHOSEN_REVIEW").wire());return;
            }
            flags.set(RAIDED,true);
            raidOwners.put(id,row.actor());
        }
        if (!row.actor().equals(raidOwners.get(id)) || !flags.getBoolean(RAIDED)) {
            transactions.put(id,row.at("CHOSEN_REVIEW").wire());return;
        }
        standing(row,person(VIRENS,mission),null,-.50f,RepLevel.VENGEFUL,0);
        transactions.remove(id);
    }

    private void revokeRaid(String id,CareerTransfers.Effect permit) {
        if (!transfers.isQueued(permit.id()) || "REFUSED".equals(transfers.status(permit.id()))) {
            transactions.remove(id);
            return;
        }
        var reverse=AcademyContactRaid.revocation(permit);
        transfers.queue(reverse);
        if ("APPLIED".equals(transfers.status(reverse.id()))) transactions.remove(id);
    }

    private void applyNative(LuddicKnightErrant mission,Decision row,Stage result){
        var option=row.choice();
        var flags=sector.getMemoryWithoutUpdate();
        var port=venue(mission,option);
        switch (result) {
            case CONTACT_RECRUITER -> {
                if (option!=Choice.ASK) {
                    port.getMemoryWithoutUpdate().set(MEETING,true);
                    port.getMemoryWithoutUpdate().set(WAIT_FOR_MEETING,true,1f);
                }
                flags.set("$lke_contactRecruiter",true);
            }
            case GO_TO_MAZALOT -> {
                if ("alley".equals(row.site())) flags.set("$lke_sedgeKilledMammonite",true);
                flags.set("$lke_gotBornanewLead",true);
                port.getMemoryWithoutUpdate().unset(MEETING);
            }
            case CONTACT_VIRENS -> {
                var person=person(VIRENS,mission);
                if (contact(port,person)) port.getCommDirectory().getEntryForPerson(person.getId()).setHidden(false);
                flags.set("$lke_contactVirens",true);
                if (option==Choice.FREEBIE) {
                    flags.set("$lke_gotVirensContactFreebie",true);
                    port.getMemoryWithoutUpdate().set("$lkeSetUpVirensMeeting",true);
                }
            }
            case CONTACT_BORNANEW -> {
                flags.unset("$lke_contactVirens");flags.set("$lke_contactBornanew",true);
            }
            case RETURN_TO_GILEAD -> {
                flags.set("$lke_foundBornanew",true);flags.set("$jethroName","Jethro");
            }
            case RETURN_TO_GILEAD2 -> {
                if (option==Choice.SUBSTITUTE) flags.set("$lke_helpedFakeBornanewDeath",true);
                else {flags.set("$lke_foundBornanew2",true);flags.set("$jethroName","Jethro");}
            }
            case COMPLETED -> {
                if (option==Choice.RETURN_ALIVE || option==Choice.RETURN_GOODBYE) flags.unset("$lke_foundBornanew");
                else {
                    flags.set("$bfin_delay",true,7);
                    if (option==Choice.THREAT) flags.set("$lke_fakeBornanewDeathButToldWasJerk",true);
                    else if (option!=Choice.RETURN_BODY) flags.set("$lke_fakeBornanewDeathButTold",true);
                }
                NativeIndependentStory.call(mission,"doCleanup");
                flags.set("$lke_completed",true);
            }
            default -> { }
        }
        mission.checkStageChangesAndTriggers(null,null);
    }
    private void reward(LuddicKnightErrant mission,Decision row){
        var option=row.choice();String actor=row.actor();String tx=row.tx();
        if (option==Choice.MAMMONITE_HAGGLE || option==Choice.MAMMONITE_FINAL) standing(row,null,Factions.INDEPENDENT,-.01f,RepLevel.SUSPICIOUS,0);
        if (option.stage==Stage.CONTACT_RECRUITER) rewardSedge(mission,row);
        if (option==Choice.RELEASE_AGNOSTIC) trait(row,"$luddicAttitudeAgnostic",0);
        if (option==Choice.RELEASE_FAITHFUL) trait(row,"$luddicAttitudeFaithful",0);
        if (option==Choice.INTEL) trait(row,"$ethosLiar",0);
        if (option==Choice.ADMIN) transfers.queue(new CareerTransfers.Effect(tx+".knight.contact",actor,CONTACT,"$gotVirensContactFromDardan","",1));
        if (option==Choice.BRIBE) standing(row,null,"persean",-.02f,RepLevel.SUSPICIOUS,0);
        if (!option.ending()) return;
        if (option!=Choice.THREAT) transfers.queue(new CareerTransfers.Effect(tx+".knight.payment",actor,"CREDITS","","",50000));
        if (option==Choice.RETURN_ALIVE || option==Choice.RETURN_GOODBYE) {
            standing(row,person(JASPIS,mission),null,.15f,RepLevel.FRIENDLY,0);
            if (option==Choice.RETURN_GOODBYE) standing(row,person(BORNANEW,mission),null,.04f,RepLevel.FRIENDLY,1);
        } else if (option!=Choice.RETURN_BODY) {
            trait(row,"$ethosTruth",0);
            if (option==Choice.FREED) trait(row,"$ethosFreedom",1);
            float loss=switch(option){case TRUTH -> -.05f;case FREED -> -.15f;case FETCH -> -.10f;default -> -.30f;};
            standing(row,person(JASPIS,mission),null,loss,RepLevel.HOSTILE,0);
        }
    }

    private void rewardSedge(LuddicKnightErrant mission,Decision row) {
        var person=sedge(sector,venue(mission,row.choice()));
        boolean alley="alley".equals(row.site());
        switch(row.choice()) {
            case SEDGE_SHOT -> {
                flag(row,"$shotSedge",0);
                flag(row,"$killedSedge",1);
                if (alley) flag(row,"$shotSedgeOutside",2);
                trait(row,"$ethosRuthless",0,alley?3:1);
                trait(row,PATH_ATTITUDE,1,-1);
                standing(row,null,Factions.LUDDIC_PATH,-.50f,RepLevel.HOSTILE,0);
            }
            case SEDGE_FAITH -> {
                flag(row,"$gotSedgeFaithSpeech",0);
                flag(row,"$agreedWithSedgeTheology",1);
                trait(row,PATH_ATTITUDE,0,1);
                if (alley) trait(row,"$ethosHumanitarian",1,1);
                if (person!=null) standing(row,person,null,.03f,RepLevel.WELCOMING,0);
                standing(row,null,Factions.LUDDIC_PATH,.01f,RepLevel.WELCOMING,1);
                flag(row,"sedge-contact-faith",3);
            }
            case SEDGE_REBUKE -> {
                flag(row,"$gotSedgeFaithSpeech",0);
                trait(row,PATH_ATTITUDE,0,-1);
                trait(row,"$ethosHumanitarian",1,1);
                if (person!=null) standing(row,person,null,-.01f,RepLevel.HOSTILE,0);
                flag(row,"sedge-contact-after-rebuke",3);
            }
            case SEDGE -> flag(row,"sedge-contact",3);
            default -> { }
        }
    }

    private void flag(Decision row,String name,int index) {
        transfers.queue(new CareerTransfers.Effect(row.tx()+".knight.sedge."+index,row.actor(),CONTACT,name,"",1));
    }
    private void standing(Decision row,PersonAPI person,String faction,float delta,RepLevel limit,int index) {
        if (person!=null && person.getFaction()!=null) faction=person.getFaction().getId();
        String payload=PersonalStoryStanding.payload(person,faction,delta,limit);
        if (payload!=null) transfers.queue(new CareerTransfers.Effect(row.tx()+".storyrep."+index,row.actor(),PersonalStoryStanding.KIND,"",payload,1));
    }
    private void trait(Decision row,String trait,int index) {
        trait(row,trait,index,1);
    }
    private void trait(Decision row,String trait,int index,int quantity) {
        transfers.queue(new CareerTransfers.Effect(row.tx()+".knight.trait."+index,row.actor(),TRAIT,trait,"",quantity));
    }
    static boolean validTrait(String id,String item,String payload,int count){
        return payload.isEmpty() && id.matches("[a-f0-9-]{36}\\.knight\\.trait\\.[01]") && (count==1 && TRAITS.contains(item)
                || PATH_ATTITUDE.equals(item) && (count==-1 || count==1) || "$ethosRuthless".equals(item) && (count==1 || count==3)
                || "$ethosHumanitarian".equals(item) && count==1);
    }
    static boolean allowsNegativeBalance(CareerTransfers.Effect effect) { return TRAIT.equals(effect.kind()) && PATH_ATTITUDE.equals(effect.item()); }
    static boolean validContact(String id,String item,String payload,int count){
        return count==1 && payload.isEmpty() && ("$gotVirensContactFromDardan".equals(item) && id.matches("[a-f0-9-]{36}\\.knight\\.contact")
                || "$heardCottonHearsSong".equals(item) && id.matches("[a-f0-9-]{36}\\.knight\\.cotton")
                || SEDGE_FLAGS.contains(item) && id.matches("[a-f0-9-]{36}\\.knight\\.sedge\\.[0-3]"));
    }
    static boolean storyEligible(SectorAPI sector) {
        return sector!=null && sector.getPlayerMemoryWithoutUpdate()!=null && sector.getPlayerMemoryWithoutUpdate().getBoolean("$metSiyavong");
    }
    static String applyContact(CareerTransfers.Effect effect,String hash,CampaignFleetAPI fleet,Map<String,String> receipts){
        var sector=Global.getSector();
        if (sector==null || sector.getPlayerFleet()!=fleet || sector.getPlayerMemoryWithoutUpdate()==null) return "WAIT";
        String recorded=receipts.get(effect.id());
        if (recorded!=null) return recorded.equals(hash)?"APPLIED":"REVIEW";
        var memory=sector.getPlayerMemoryWithoutUpdate();
        if (effect.item().startsWith("sedge-contact")) {
            String prefix=effect.id().substring(0,effect.id().indexOf('.'));
            if ("sedge-contact-faith".equals(effect.item()) && !receipts.containsKey(prefix+".knight.sedge.1")) return "WAIT";
            if ("sedge-contact-after-rebuke".equals(effect.item())) {
                String trait=receipts.get(prefix+".knight.trait.0");
                if (trait==null) return "WAIT";
                if (!"APPLIED".equals(CoopJson.parseObject(trait).get("state"))) return "REVIEW";
            }
            if (!memory.getBoolean("$shotSedge") && (memory.getBoolean("$agreedWithSedgeTheology") || KnightPatherPatrol.patherFaith(sector))) {
                var market=sector.getEconomy()==null?null:sector.getEconomy().getMarket("chalcedon");
                var person=sedge(sector,market);
                if (person==null || sector.getIntelManager()==null) return "WAIT";
                market.getCommDirectory().getEntryForPerson(person.getId()).setHidden(false);
                if (ContactIntel.getContactIntel(person)==null) ContactIntel.addPotentialContact(person,market,null);
            }
        } else memory.set(effect.item(),true);
        receipts.put(effect.id(),hash);
        return "APPLIED";
    }
}
