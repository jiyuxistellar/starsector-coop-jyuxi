package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_IsBaseOfficial;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD.RaidDangerLevel;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import exerelin.campaign.intel.SpecialContactIntel;
import exerelin.campaign.intel.missions.remnant.RemnantM1;
import exerelin.campaign.intel.missions.remnant.RemnantQuestUtils;

import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Supplier;

import static coop.compat.CoopNexCommandLedger.json;
import static exerelin.campaign.intel.missions.remnant.RemnantM1.Stage.*;

/** The two native cores stay in custody until the assigned traveller physically reaches a recipient. */
final class NexCaptiveCores {
    static final String PREFIX = NexMissionWork.PREFIX + "captive-cores.";
    static final String TABLE = "nexCaptiveCores";
    static final String ETHOS = "CAPTIVE_CORE_ETHOS";
    static final String CONTACT = "CAPTIVE_CORE_CONTACT";
    private static final String REF = "$nex_remM1_ref";
    private static final String RETURN = "$nex_remM1_needToReturn";
    private static final String CORE = Commodities.BETA_CORE;
    private static final VarHandle TARGET = NexMissionSite.field(RemnantM1.class, "market", MarketAPI.class);
    private static final VarHandle SOURCE = NexMissionSite.field(RemnantM1.class, "sourceMarket", MarketAPI.class);
    private static final List<String> RIVALS = List.of(Factions.HEGEMONY, Factions.PERSEAN);

    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final BiPredicate<String,String> dock;
    private final Supplier<Map<String,String>> participants;
    private final Map<String,String> owners, rows;
    private final Map<String,IntelInfoPlugin> nativeIds;

    NexCaptiveCores(SectorAPI sector, String host, CareerTransfers transfers, BiPredicate<String,String> dock,
                    Supplier<Map<String,String>> participants, Map<String,String> owners, Map<String,IntelInfoPlugin> nativeIds) {
        this.sector = sector;
        this.host = host;
        this.transfers = transfers;
        this.dock = dock;
        this.participants = participants;
        this.owners = owners;
        this.nativeIds = nativeIds;
        rows = CareerBoard.table(sector.getPersistentData(), TABLE);
    }

    private boolean live(RemnantM1 mission) {
        return mission != null && mission.getResult() == null && !mission.isEnded() && !mission.isEnding()
                && sector.getMemoryWithoutUpdate().get(REF) == mission;
    }

    boolean managed(Object candidate) {
        if (!(candidate instanceof RemnantM1 mission)) return false;
        String id = NativeCareerMissions.savedIdentity(sector, mission);
        return id != null && (rows.containsKey(id) || !host.equals(owners.getOrDefault(id,host)));
    }

    private Map<String,Object> row(String id) {
        String raw = rows.get(id);
        return raw == null ? null : CoopJson.parseObject(raw);
    }

    private void store(String id, Map<String,Object> row, String state) {
        row.put("state", state);
        rows.put(id, json(row));
    }

    private CampaignFleetAPI actorFleet(String actor) {
        var fleet = host.equals(actor) ? sector.getPlayerFleet() : CoopGuestMirrorHandle.current(actor);
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && fleet.getBattle() == null
                && !fleet.isInHyperspaceTransition() ? fleet : null;
    }

    private boolean at(String actor, MarketAPI port, boolean docked) {
        return NexMissionSite.current(port,sector) && NativeCareerMissions.near(actorFleet(actor),port.getPrimaryEntity())
                && (!docked || dock.test(actor,port.getId()));
    }

    private PersonAPI official(MarketAPI market, String role) {
        if (market.getCommDirectory() == null) return null;
        return market.getPeopleCopy().stream().filter(person -> person.getId() != null && person.getFaction() == market.getFaction()
                        && person.getMarket() == market && Nex_IsBaseOfficial.isOfficial(person.getPostId(),role))
                .filter(person -> {
                    var entry = market.getCommDirectory().getEntryForPerson(person);
                    return entry != null && !entry.isHidden() && entry.getEntryData() == person;
                }).findFirst().orElse(null);
    }

    static MarketAPI target(RemnantM1 mission) { return (MarketAPI)TARGET.get(mission); }
    static MarketAPI source(RemnantM1 mission) { return (MarketAPI)SOURCE.get(mission); }

    private int price() {
        return Math.round(Global.getSettings().getCommoditySpec(CORE).getBasePrice() * 2 * RemnantM1.CORE_PRICE_MULT);
    }

    private boolean retrieval(RemnantM1 mission, String actor, boolean buy) {
        var port = target(mission);
        return live(mission) && mission.getCurrentStage() == RETRIEVE_CORES && at(actor,port,buy)
                && port.getMemoryWithoutUpdate().get(REF) == mission && port.getMemoryWithoutUpdate().getBoolean("$nex_remM1_target")
                && (!buy || official(port,"admin") != null);
    }

    private boolean atDissonant(RemnantM1 mission, String actor) {
        var port = source(mission);
        return at(actor,port,true) && mission.getPerson() != null && mission.getPerson().getMarket() == port
                && RemnantQuestUtils.PERSON_DISSONANT.equals(mission.getPerson().getId())
                && port.getCommDirectory() != null && port.getCommDirectory().getEntryForPerson(mission.getPerson()) != null;
    }

    private MarketAPI rivalPort(String actor, String faction) {
        return sector.getEconomy().getMarketsCopy().stream()
                .filter(port -> faction.equals(port.getFactionId()) && at(actor,port,true) && official(port,"any") != null)
                .findFirst().orElse(null);
    }

    List<CareerBoard.Card> cards(String player) {
        var cards = new ArrayList<CareerBoard.Card>();
        for (var entry : nativeIds.entrySet()) {
            if (!(entry.getValue() instanceof RemnantM1 mission) || !live(mission)) continue;
            String id = entry.getKey(), assigned = owners.getOrDefault(id,host);
            var row = row(id);
            var choices = new ArrayList<CareerBoard.Choice>();
            String state = row == null ? "NEW" : (String) row.get("state");
            if (player.equals(assigned)) {
                if ("NEW".equals(state) && !host.equals(player)) {
                    if (retrieval(mission,player,true)) choices.add(new CareerBoard.Choice("BUY","向原港购买两台贝塔核心，支付 " + price()));
                    if (retrieval(mission,player,false)) choices.add(new CareerBoard.Choice("RAID","授权本人在原港选择核心提取目标"));
                } else if ("NEW".equals(state) && host.equals(player) && mission.getCurrentStage() == RETURN_CORES
                        && target(mission) != null && target(mission).getMemoryWithoutUpdate().getBoolean(RETURN)) {
                    choices.add(new CareerBoard.Choice("ADOPT","将旧档中的两台核心交房间托管"));
                } else if ("HELD".equals(state) && mission.getCurrentStage() == RETURN_CORES) {
                    if (atDissonant(mission,player)) {
                        choices.add(new CareerBoard.Choice("RETURN","将两台核心交给异响"));
                        choices.add(new CareerBoard.Choice("KEEP","拒绝交付，由本人保留两台核心"));
                    }
                    for (String faction : RIVALS) if (rivalPort(player, faction) != null)
                        choices.add(new CareerBoard.Choice("GIVE." + faction, "将两台核心交给 " + sector.getFaction(faction).getDisplayName()));
                    if (participants.get().keySet().stream().anyMatch(seat -> !player.equals(seat)))
                        choices.add(new CareerBoard.Choice("OFFER","开放队友接手托管核心"));
                } else if ("OFFER".equals(state)) choices.add(new CareerBoard.Choice("CANCEL","收回转交申请"));
            } else if (row != null && ("OFFER".equals(state) || "HELD".equals(state) && graceEnded(row))
                    && actorFleet(player) != null && participants.get().containsKey(player)) {
                choices.add(new CareerBoard.Choice("TAKE","接过同一组托管核心"));
            }
            if (!choices.isEmpty() || player.equals(assigned) && row != null)
                cards.add(CareerBoard.Card.of(PREFIX+id,11,"被俘核心 · 联机交接",mission.getCurrentStage() == RETURN_CORES
                        ? "两台原任务核心已封存，交付或者取出时结算。" : "从原市场购买或在陆战中提取两台核心。",
                        assigned, "", state, row == null ? id : row.toString(), choices));
        }
        return cards;
    }

    private static boolean graceEnded(Map<String,Object> row) {
        long lostAt = ((Number)row.getOrDefault("lostAt",0)).longValue();
        return ResearchCustody.graceElapsed(lostAt,System.currentTimeMillis(),
                coop.net.CoopNetStartupConfig.fromSystemProperties().reconnectGraceMillis());
    }

    String execute(String actor, CareerBoard.Card card, String action) {
        if (!cards(actor).contains(card) || card.choices().stream().noneMatch(choice -> action.equals(choice.id()))) return "托管或现场已变化";
        String id = card.id().substring(PREFIX.length());
        var mission = (RemnantM1) nativeIds.get(id);
        var row = row(id);
        if (row == null) {
            String reputation = CoopGuestMilitaryBountyStanding.nativeTerms(mission);
            if (reputation == null || !live(mission)) return "原任务奖励资料无法核对";
            String tx = UUID.randomUUID().toString();
            var effect = switch (action) {
                case "BUY" -> new CareerTransfers.Effect(tx+".corepay",actor,"CREDITS","","",-price());
                case "ADOPT" -> new CareerTransfers.Effect(tx+".legacycores",actor,"COMMODITY",CORE,"",-2);
                case "RAID" -> new CareerTransfers.Effect("port.raid."+tx,actor,MarketRaidObjective.GRANT,"nex_remM1",
                        new MarketRaidObjective.Terms(target(mission).getId(),target(mission).getFactionId(), RaidDangerLevel.HIGH,3000).wire(),1);
                default -> throw new IllegalStateException("Unknown core acquisition");
            };
            row = new LinkedHashMap<>(Map.of("actor",actor,"path",action,"cost",effect.wire(),"credits",mission.getCreditsReward(),
                    "xp",mission.getXPReward(),"rep",reputation,"rival",List.of(
                            Float.toHexString(mission.getRepRewardSuccessPerson()), mission.getRewardLimitPerson().name(),
                            Float.toHexString(mission.getRepRewardSuccessFaction()), mission.getRewardLimitFaction().name())));
            store(id,row,"ACQUIRE");
            owners.put(id,actor);
            transfers.queue(effect);
            return "已记录本人取得两台核心的原生凭据";
        }
        switch (action) {
            case "TAKE" -> {
                owners.put(id,actor);
                row.put("actor",actor);
                row.remove("lostAt");
                store(id,row,"HELD");
                return "已登记为同一组核心的新托管人";
            }
            case "OFFER","CANCEL" -> {
                store(id,row,"OFFER".equals(action) ? "OFFER" : "HELD");
                return "已更新队友接手许可";
            }
            default -> { }
        }
        var port = action.startsWith("GIVE.") ? rivalPort(actor,action.substring(5)) : null;
        if (action.startsWith("GIVE.") && port == null || !action.startsWith("GIVE.") && !atDissonant(mission,actor))
            return "尚未抵达原接收人";
        if (port != null) {
            var person = official(port,"any");
            String faction = port.getFactionId();
            float mult = port.getFaction().getCustomFloat("AICoreRepMult");
            var terms = (List<?>)row.get("rival");
            var personal = PersonalStoryStanding.payload(person,faction,mult*Float.parseFloat((String)terms.get(0)),
                    RepLevel.valueOf((String) terms.get(1)));
            var treaty = PersonalStoryStanding.payload(null,faction,mult*Float.parseFloat((String)terms.get(2)),
                    RepLevel.valueOf((String) terms.get(3)));
            if (personal == null || treaty == null) return "接收方声望条款已变化";
            row.put("foreign", List.of(personal,treaty));
            row.put("bounty", (int)(2 * Global.getSettings().getCommoditySpec(CORE).getBasePrice()
                    * port.getFaction().getCustomFloat("AICoreValueMult")));
        }
        row.put("ending",action);
        store(id,row,"COMMIT");
        finish(id,mission,row);
        return "已确认互斥任务结局，结算归实际交付人";
    }

    private void finish(String id, RemnantM1 mission, Map<String,Object> row) {
        String action = (String)row.get("ending");
        String actor = (String)row.get("actor");
        boolean success = "RETURN".equals(action);
        if (mission.getCurrentStage() == RETURN_CORES && live(mission)) {
            if (success) {
                var person = mission.getPerson();
                var port = source(mission);
                if (BaseMissionHub.get(person)==null) BaseMissionHub.set(person,new BaseMissionHub(person));
                if (!port.getPeopleCopy().contains(person)) port.addPerson(person);
                person.getMemoryWithoutUpdate().set(BaseMissionHub.NUM_BONUS_MISSIONS,1);
                person.getName().setFirst(RemnantQuestUtils.getString("dissonantName1"));
                person.getName().setLast(RemnantQuestUtils.getString("dissonantName2"));
                if (sector.getIntelManager().getIntel(SpecialContactIntel.class).stream()
                        .noneMatch(intel -> intel instanceof SpecialContactIntel contact && contact.getPerson() == person))
                    sector.getIntelManager().addIntel(new SpecialContactIntel(person,port));
                person.getMemoryWithoutUpdate().set("$nex_remM1_completed",true);
            } else {
                var person = mission.getPerson();
                var port = source(mission);
                port.getCommDirectory().removePerson(person);
                port.removePerson(person);
                person.getMemoryWithoutUpdate().set("$nex_remM1_failed",true);
                sector.getMemoryWithoutUpdate().set("$nex_remM1_betrayed",true);
            }
            sector.getMemoryWithoutUpdate().set("$nex_remM1_completed",true);
            sector.getMemoryWithoutUpdate().set("$nex_remM1_missionCompleted",true);
            mission.setCurrentStage(success ? COMPLETED : FAILED,null,null);
        }
        if (mission.getResult() == null || success != mission.getResult().success) { store(id,row,"REVIEW"); return; }
        String payment = CareerBoard.hash(id+".cores");
        if (success) {
            revealContact(id,mission,actor);
            CoopGuestMilitaryBountyStanding.queue(sector.getPersistentData(),payment,actor,(String)row.get("rep"),true);
            queue(payment,actor,"credits","CREDITS","",((Number)row.get("credits")).intValue());
            queue(payment,actor,"xp","XP","",((Number)row.get("xp")).intValue());
        } else {
            CoopGuestMilitaryBountyStanding.queue(sector.getPersistentData(),payment,actor,(String)row.get("rep"),false);
            if ("KEEP".equals(action)) queue(payment,actor,"keep","COMMODITY",CORE,2);
            else if (row.get("foreign") instanceof List<?> reputation && reputation.size() == 2) {
                for (int i=0; i<2; i++) transfers.queue(new CareerTransfers.Effect(payment+".storyrep."+i,actor,
                        PersonalStoryStanding.KIND,"",(String)reputation.get(i),1));
                queue(payment,actor,"credits","CREDITS","",((Number)row.get("bounty")).intValue());
            }
        }
        queue(payment,actor,"story","STORY","",1);
        var traits = success ? List.of("$ethosHonorable","$ethosProAI") : List.of("$ethosMercenary");
        for (String trait : traits) transfers.queue(new CareerTransfers.Effect(payment+".m1."+trait.substring(1),actor,ETHOS,trait,"",1));
        store(id,row,"DONE");
    }

    static boolean ethos(String id,String trait,String payload,int amount) {
        return amount == 1 && payload.isEmpty() && Set.of("$ethosHonorable","$ethosProAI","$ethosMercenary").contains(trait)
                && id.matches("[a-f0-9-]{36}\\.m1\\."+trait.substring(1));
    }

    static boolean contactEffect(String id, String market, String payload, int amount) {
        return amount == 1 && payload.isEmpty() && !market.isBlank() && market.length() <= 160
                && id.matches("[a-f0-9-]{36}\\.dissonantContact");
    }

    static String applyContact(CareerTransfers.Effect effect, CampaignFleetAPI fleet) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || sector.getPlayerFleet() != fleet || fleet.getBattle() != null) return "WAIT";
        return coop.save.NexDissonantHistory.reveal(sector,effect.item()) ? "APPLIED" : "WAIT";
    }

    private void revealContact(String id, RemnantM1 mission, String actor) {
        var port = source(mission);
        String receipt = CareerBoard.hash(id+".cores")+".dissonantContact";
        if (!host.equals(actor) && !transfers.isQueued(receipt) && NexMissionSite.current(port,sector))
            transfers.queue(new CareerTransfers.Effect(receipt,actor,CONTACT,port.getId(),"",1));
    }

    private void queue(String id,String actor,String entry,String kind,String item,int amount) {
        if (amount > 0) transfers.queue(new CareerTransfers.Effect(id+"."+entry,actor,kind,item,"",amount));
    }

    void advance() {
        for (String id : List.copyOf(rows.keySet())) {
            if (!(nativeIds.get(id) instanceof RemnantM1 mission)) continue;
            var row = row(id);
            String state = (String)row.get("state");
            if ("COMMIT".equals(state)) { finish(id,mission,row); continue; }
            if ("DONE".equals(state) && "RETURN".equals(row.get("ending"))
                    && mission.getResult() != null && mission.getResult().success) {
                revealContact(id,mission,(String)row.get("actor"));
                continue;
            }
            if ("ACQUIRE".equals(state) || "REFUND".equals(state)) advanceAcquisition(id,mission,row);
            else if ("HELD".equals(state) || "OFFER".equals(state)) {
                boolean online = host.equals(row.get("actor")) || participants.get().containsKey(row.get("actor"));
                long prior = ((Number)row.getOrDefault("lostAt",0)).longValue();
                long next = online ? 0 : prior == 0 ? System.currentTimeMillis() : prior;
                if (next != prior) { row.put("lostAt",next); store(id,row,state); }
            }
        }
    }

    private void advanceAcquisition(String id, RemnantM1 mission, Map<String,Object> row) {
        var cost = CareerTransfers.Effect.parse(coop.compat.CoopNexCommandLedger.map(row.get("cost")));
        String actor = cost.player(), path = (String)row.get("path");
        String status = transfers.status(cost.id());
        boolean ready = live(mission) && ("ADOPT".equals(path) ? mission.getCurrentStage() == RETURN_CORES
                : mission.getCurrentStage() == RETRIEVE_CORES && NexMissionSite.current(target(mission),sector)
                && target(mission).getMemoryWithoutUpdate().get(REF) == mission);
        if ("REFUND".equals(row.get("state"))) ready = false;
        if ("REFUSED".equals(status)) { rows.remove(id); return; }
        if ("REVIEW".equals(status)) { store(id,row,"REVIEW"); return; }
        if (!ready && "RAID".equals(path) && "PENDING".equals(status)) {
            var revoke = MarketRaidObjective.withdrawal(cost);
            transfers.queue(revoke);
            if ("APPLIED".equals(transfers.status(revoke.id()))) {
                transfers.acknowledge(actor,cost.id(),"REFUSED");
                rows.remove(id);
            }
            return;
        }
        if (!ready) store(id,row,"REFUND");
        if (!"APPLIED".equals(status)) return;
        if (!ready) {
            if ("RAID".equals(path)) { store(id,row,"REVIEW"); return; }
            var refund = new CareerTransfers.Effect(cost.id()+".refund",actor,cost.kind(),cost.item(),cost.payload(),-cost.quantity());
            transfers.queue(refund);
            if ("APPLIED".equals(transfers.status(refund.id()))) rows.remove(id);
            return;
        }
        if (!"ADOPT".equals(path)) {
            if (!NativeIndependentStory.call(mission,"boughtCores")) { store(id,row,"REVIEW"); return; }
            target(mission).getMemoryWithoutUpdate().set(RETURN,true);
            mission.checkStageChangesAndTriggers(null,null);
        }
        if (mission.getCurrentStage() != RETURN_CORES) { store(id,row,"REVIEW"); return; }
        mission.setCreditReward(0);
        mission.setXPReward(0);
        mission.setRepPersonChangesNone();
        mission.setRepFactionChangesNone();
        mission.setDoNotAutoAddPotentialContactsOnSuccess();
        store(id,row,"HELD");
    }
}
