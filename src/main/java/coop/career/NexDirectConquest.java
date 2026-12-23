package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_TransferMarket;
import com.fs.starfarer.api.util.Misc;
import coop.colony.CoopColonyProvenance;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import exerelin.campaign.DiplomacyManager;
import exerelin.campaign.InvasionRound;
import exerelin.campaign.SectorManager;
import exerelin.campaign.intel.groundbattle.GroundBattleIntel;
import exerelin.campaign.intel.missions.ConquestMissionContact;
import exerelin.utilities.NexConfig;
import exerelin.utilities.NexUtilsMarket;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static coop.compat.CoopNexCommandLedger.json;

/** The original contact's market can be won by a guest's own terrestrial forces and transferred by that guest. */
final class NexDirectConquest {
    static final String PROOF="NEX_DIRECT_INVASION_MARINES";
    static final String START="conquest.assault";
    static final String CANCEL_LANDING="conquest.cancelLanding";
    static final String TRANSFER="conquest.transfer";
    static final String RETAIN="conquest.retain";
    static final String TYPE="coop.career.NexDirectConquest$Battle";
    private static final String BATTLES="coop.career.nexDirectConquestBattles.v1";
    private static final String WON="$coopDirectConquestOccupation";

    private enum Phase { MUSTER, STARTING, FIGHTING, OCCUPIED, TRANSFERRING, COMPLETE, RETAINED, REVIEW }
    private record Order(String actor,String market,String defender,String attacker,String sponsor,String tx,Phase phase,int size,
                         boolean concealed) {
        Order at(Phase next) { return new Order(actor,market,defender,attacker,sponsor,tx,next,size,concealed); }
        Order landingMode(boolean hidden) { return new Order(actor,market,defender,attacker,sponsor,tx,phase,size,hidden); }
        String encode() { return json(List.of(actor,market,defender,attacker,sponsor,tx,phase.name(),size,concealed ? 1 : 0)); }
        static Order read(String value) {
            var row=(List<?>)CoopJson.parse(value);
            return new Order((String)row.get(0),(String)row.get(1),(String)row.get(2),(String)row.get(3),
                    (String)row.get(4),(String)row.get(5),Phase.valueOf((String)row.get(6)),((Number)row.get(7)).intValue(),
                    row.size() > 8 && row.get(8) instanceof Number landing && landing.intValue() == 1);
        }
    }
    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Map<String,String> journal, transferStanding, marketResults;
    private final Map<String,Battle> battles;
    private final Consumer<Battle> startBattle;

    NexDirectConquest(SectorAPI sector,CareerTransfers transfers) {
        this(sector, transfers, Battle::startNative);
    }

    @SuppressWarnings("unchecked")
    NexDirectConquest(SectorAPI sector,CareerTransfers transfers,Consumer<Battle> startBattle) {
        this.sector=sector;this.transfers=transfers;
        this.startBattle=startBattle;
        journal=CareerBoard.table(sector.getPersistentData(),"nexDirectConquestOrders");
        transferStanding=CareerBoard.table(sector.getPersistentData(),"nexDirectConquestTransferStanding");
        marketResults=CareerBoard.table(sector.getPersistentData(),"nexDirectConquestMarketResults");
        battles=(Map<String,Battle>)sector.getPersistentData().computeIfAbsent(BATTLES,ignored -> new java.util.LinkedHashMap<>());
    }

    private Order get(String id) { String raw=journal.get(id); return raw==null?null:Order.read(raw); }
    private void put(String id,Order order) { journal.put(id,order.encode()); }
    private static MarketAPI market(ConquestMissionContact mission) { return (MarketAPI)NexMissionSite.CONQUEST.get(mission); }
    private static FactionAPI sponsor(ConquestMissionContact mission) { return (FactionAPI)NexMissionSite.SPONSOR.get(mission); }
    private static boolean pending(ConquestMissionContact mission) {
        return mission.getCurrentStage()==ConquestMissionContact.Stage.CAPTURE && mission.getResult()==null
                && !mission.isEnding() && !mission.isEnded() && NativePassengerContracts.beforeDeadline(mission);
    }
    private static boolean usable(CampaignFleetAPI fleet,MarketAPI market) {
        return market!=null && fleet!=null && fleet.isAlive() && !fleet.isDespawning() && !fleet.isStationMode() && !fleet.isInHyperspaceTransition()
                && fleet.getBattle()==null && NativeCareerMissions.near(fleet,market.getPrimaryEntity());
    }

    private Order marketQuote(String actor, MarketAPI target) {
        if (NexConfig.legacyInvasions || !marketAvailable(sector, actor, target)) return null;
        String attacker = marketAttacker(sector, actor);
        if (attacker.equals(target.getFactionId()) || sector.getFaction(attacker) == null) return null;
        boolean concealed = NexMarketLandingSightings.concealed(sector, actor, target);
        return new Order(actor, target.getId(), target.getFactionId(), attacker, "", "", Phase.MUSTER, target.getSize(), concealed);
    }

    static String marketAttacker(SectorAPI sector, String actor) {
        String commission = PersonalCommissions.forPlayer(sector, actor);
        return commission.isEmpty() ? Factions.PLAYER : commission;
    }

    static boolean marketAvailable(SectorAPI sector, String actor, MarketAPI target) {
        if (!NexConfig.enableInvasions || !usable(CoopGuestMirrorHandle.current(actor), target)
                || !NexMissionSite.current(target, sector) || target.getFaction() == null
                || target.isPlayerOwned() || target.getFaction().isPlayerFaction()
                || !NexUtilsMarket.canBeInvaded(target, false) || GroundBattleIntel.getOngoing(target) != null) return false;
        var station = Misc.getStationFleet(target);
        return station == null || station.getFleetData().getMembersListCopy().isEmpty();
    }

    List<CareerBoard.Card> marketCards(String actor) {
        var fleet = CoopGuestMirrorHandle.current(actor);
        var cards = marketReceipts(actor);
        if (fleet == null || sector.getEconomy() == null || NexConfig.legacyInvasions) return cards;
        for (var market : sector.getEconomy().getMarketsCopy()) {
            if (!usable(fleet, market)) continue;
            String id = marketId(market);
            var order = get(id);
            if (order == null) {
                var quote = marketQuote(actor, market);
                if (quote != null) cards.add(CareerBoard.Card.of(id, 10, "市场入侵 · " + market.getName(),
                        landingDescription(quote) + "在原市场军事菜单确认，陆战队与补给由本人舰队承担。", actor, market.getId(), "待确认",
                        quote.encode(), List.of(new CareerBoard.Choice(START, "确认由本人发起地面战"))));
            } else if (actor.equals(order.actor())) {
                var battle = battles.get(id);
                var choices = order.phase() == Phase.MUSTER || battle != null && battle.waitingForLanding()
                        && order.phase() == Phase.FIGHTING ? List.of(new CareerBoard.Choice(CANCEL_LANDING, "取消尚未登陆的入侵")) : List.<CareerBoard.Choice>of();
                String note = order.phase() == Phase.FIGHTING ? landingDescription(order) + "原地面战已建立，可在本人地面战卡片部署。"
                        : "核对本人陆战队与原市场战役。";
                cards.add(CareerBoard.Card.of(id, 10, "市场入侵 · " + market.getName(), note, actor, market.getId(),
                        order.phase().name(), order.tx(), choices));
            }
        }
        return cards;
    }

    private java.util.ArrayList<CareerBoard.Card> marketReceipts(String actor) {
        var cards = new java.util.ArrayList<CareerBoard.Card>();
        for (var entry : marketResults.entrySet()) {
            var record = CoopJson.parseObject(entry.getValue());
            if (!actor.equals(record.get("actor"))) continue;
            String target = (String) record.get("market");
            String outcome = (String) record.get("outcome");
            String display = switch (outcome) {
                case "ATTACKER_VICTORY" -> "攻方获胜";
                case "DEFENDER_VICTORY" -> "防守方获胜";
                case "CANCELLED" -> "入侵已撤销";
                case "PEACE" -> "原战役停战";
                default -> outcome;
            };
            String owner = (String) record.get("occupier");
            cards.add(CareerBoard.Card.of(NexMissionWork.MARKET_INVASION + "receipt." + entry.getKey(), 10,
                    "地面战结果 · " + record.get("name"), owner.isEmpty() ? "幸存者和费用见本人部队回执。"
                            : "市场已由 " + owner + " 占领。幸存者和费用见本人部队回执。",
                    actor, target, display, entry.getKey(), List.of()));
        }
        return cards;
    }

    private static String marketId(MarketAPI market) { return NexMissionWork.MARKET_INVASION + CareerBoard.hash(market.getId()); }

    private static String landingDescription(Order order) {
        return order.concealed() ? "守军尚未发现本人舰队，可隐秘登陆。" : "按常规登陆。";
    }

    String chooseMarket(String actor, CareerBoard.Card card, String action) {
        var market = sector.getEconomy().getMarket(card.target());
        if (market == null || !card.id().equals(marketId(market)) || !marketCards(actor).contains(card)
                || card.choices().stream().noneMatch(choice -> choice.id().equals(action))) return "原市场或入侵资格已变化";
        if (CANCEL_LANDING.equals(action)) {
            var battle = battles.get(card.id());
            if (battle == null) {
                var order = get(card.id());
                transfers.acknowledge(actor, muster(order).id(), "REFUSED");
                finishMarket(card.id(), market, order, GroundBattleIntel.BattleOutcome.CANCELLED, "");
            } else battle.endBattle(GroundBattleIntel.BattleOutcome.CANCELLED);
            return "已取消未登陆的入侵";
        }
        var terms = marketQuote(actor, market);
        if (terms == null) return "原市场或入侵资格已变化";
        var order = new Order(actor, terms.market(), terms.defender(), terms.attacker(), "",
                UUID.randomUUID().toString(), Phase.MUSTER, terms.size(), terms.concealed());
        put(card.id(), order);
        advanceMarket(card.id(), order);
        return "已登记本人入侵，核对陆战队后将在原市场建立地面战";
    }

    void advanceMarketOrders() {
        if (NexConfig.enableInvasions && !NexConfig.legacyInvasions) NexMarketLandingSightings.sample(sector);
        for (var id : List.copyOf(journal.keySet())) {
            if (!id.startsWith(NexMissionWork.MARKET_INVASION)) continue;
            var order = get(id);
            try {
                advanceMarket(id, order);
            } catch (RuntimeException | LinkageError problem) {
                var latest = get(id);
                if (latest != null && latest.phase() != Phase.STARTING) put(id, latest.at(Phase.REVIEW));
                coop.util.CoopLog.warn(getClass(), "Could not reconcile the original market invasion " + id, problem);
            }
        }
    }

    private void advanceMarket(String id, Order order) {
        if (sector.getEconomy() == null) return;
        var target = sector.getEconomy().getMarket(order.market());
        var battle = battles.get(id);
        switch (order.phase()) {
            case MUSTER -> {
                if (target == null || !order.defender().equals(target.getFactionId())) { journal.remove(id); return; }
                if (!usable(CoopGuestMirrorHandle.current(order.actor()), target)) return;
                var terms = marketQuote(order.actor(), target);
                if (terms == null || !order.attacker().equals(terms.attacker()) || order.size() != terms.size()) {
                    journal.remove(id);
                    return;
                }
                var proof = muster(order);
                transfers.queue(proof);
                if ("APPLIED".equals(transfers.status(proof.id()))) start(id, target, order.landingMode(terms.concealed()));
                else if ("REFUSED".equals(transfers.status(proof.id()))) journal.remove(id);
            }
            case STARTING -> {
                if (NexMissionSite.registeredBattle(sector, battle) && battle.getMarket() == target) finishStart(id, battle, order);
                else put(id, order.at(Phase.REVIEW));
            }
            case FIGHTING -> {
                if (battle == null) put(id, order.at(Phase.REVIEW));
                else if (battle.getOutcome() == null) standing(order);
                else finishMarket(id, target, order, battle);
            }
            case REVIEW -> {
                if (battle != null && battle.getOutcome() != null) finishMarket(id, target, order, battle);
            }
            default -> { }
        }
    }

    private void finishMarket(String id, MarketAPI target, Order order, Battle battle) {
        String occupier = "";
        if (battle.victory()) {
            if (target == null || target != battle.getMarket() || !battle.reconcileOccupation()) {
                put(id, order.at(Phase.REVIEW));
                return;
            }
            occupier = target.getFactionId();
        }
        finishMarket(id, target, order, battle.getOutcome(), occupier);
    }

    private void finishMarket(String id, MarketAPI target, Order order, GroundBattleIntel.BattleOutcome outcome, String occupier) {
        marketResults.putIfAbsent(order.tx(), json(Map.of("actor", order.actor(), "market", order.market(),
                "name", target == null || target.getName() == null ? order.market() : target.getName(),
                "outcome", outcome.name(), "occupier", occupier)));
        journal.remove(id);
        battles.remove(id);
    }

    private static CareerTransfers.Effect muster(Order order) {
        return new CareerTransfers.Effect(order.tx()+".conquest.muster",order.actor(),PROOF,"",order.market(),1);
    }
    private Order quote(ConquestMissionContact mission,String actor) {
        var target=market(mission);
        var sponsor=sponsor(mission);
        if (!pending(mission) || !NexConfig.enableInvasions || !NexConfig.enableHostileFleetEvents
                || !NexMissionSite.current(target,sector) || sponsor==null || target.isPlayerOwned()
                || target.getFaction().isPlayerFaction() || target.getFaction()==sponsor
                || !NexUtilsMarket.canBeInvaded(target,false) || !usable(CoopGuestMirrorHandle.current(actor),target)
                || GroundBattleIntel.getOngoing(target)!=null) return null;
        var station=Misc.getStationFleet(target);
        if (station!=null && !station.getFleetData().getMembersListCopy().isEmpty()) return null;
        String commission=PersonalCommissions.forPlayer(sector,actor);
        if (!commission.isEmpty() && !commission.equals(sponsor.getId())) return null;
        var attacker=sector.getFaction(commission.isEmpty()?Factions.PLAYER:commission);
        return attacker==null?null:new Order(actor,target.getId(),target.getFactionId(),attacker.getId(),sponsor.getId(),"",Phase.MUSTER,target.getSize(),false);
    }

    List<CareerBoard.Choice> choices(String id,ConquestMissionContact mission,String actor) {
        var order=get(id);
        if (!pending(mission)) return List.of();
        if (order==null) return quote(mission,actor)==null?List.of():List.of(
                new CareerBoard.Choice(START,"以本人的陆战队发起入侵，并承担对目标势力的敌对后果"));
        if (!actor.equals(order.actor())) return List.of();
        if (order.phase()==Phase.OCCUPIED && occupation(id,order,market(mission)))
            return List.of(new CareerBoard.Choice(TRANSFER,"将本人占领的市场移交原委托势力"),
                    new CareerBoard.Choice(RETAIN,"保留本人占领的市场并放弃此委托的报酬"));
        return List.of();
    }

    String choose(String id,ConquestMissionContact mission,String actor,String action) {
        if (choices(id,mission,actor).stream().noneMatch(choice -> action.equals(choice.id()))) return "原委托市场或本人占领凭据已变化";
        if (START.equals(action)) {
            var signed=quote(mission,actor);
            var order=new Order(actor,signed.market(),signed.defender(),signed.attacker(),signed.sponsor(),
                    UUID.randomUUID().toString(),Phase.MUSTER,signed.size(),false);
            put(id,order);
            advance(id,mission,actor);
            return "已登记本人进攻，等待原市场附近的陆战队回执";
        }
        var order=get(id);
        if (RETAIN.equals(action)) {
            put(id,order.at(Phase.RETAINED));
            mission.setCurrentStage(exerelin.campaign.intel.EventCancelReason.ALREADY_CAPTURED,null,null);
            return "已保留市场，原征服委托结束";
        }
        put(id,order.at(Phase.TRANSFERRING));
        transfer(id,mission,order);
        return "已提交原市场移交，等原委托确认";
    }

    void advance(String id,ConquestMissionContact mission,String actor) {
        var order=get(id);
        if (order==null || !actor.equals(order.actor())) return;
        switch (order.phase()) {
            case MUSTER -> {
                var current=quote(mission,actor);
                if (current==null || !order.market().equals(current.market()) || !order.defender().equals(current.defender())
                        || !order.attacker().equals(current.attacker()) || !order.sponsor().equals(current.sponsor())) {
                    journal.remove(id); return;
                }
                var proof=muster(order);
                transfers.queue(proof);
                if ("APPLIED".equals(transfers.status(proof.id()))) start(id,market(mission),order);
                else if ("REFUSED".equals(transfers.status(proof.id()))) journal.remove(id);
            }
            case STARTING -> {
                var battle=battles.get(id);
                if (NexMissionSite.registeredBattle(sector, battle) && battle.getMarket() == market(mission)) finishStart(id, battle, order);
                else put(id,order.at(Phase.REVIEW));
            }
            case FIGHTING -> {
                var battle=battles.get(id);
                if (battle==null) { put(id,order.at(Phase.REVIEW)); return; }
                if (battle.getOutcome()==null) { standing(order); return; }
                if (battle.victory()) battle.reconcileOccupation();
                if (occupation(id,order,market(mission)))
                    put(id,order.at(order.attacker().equals(order.sponsor())?Phase.COMPLETE:Phase.OCCUPIED));
                else { journal.remove(id); battles.remove(id); }
            }
            case TRANSFERRING -> transfer(id,mission,order);
            default -> { }
        }
    }

    private void start(String id,MarketAPI target,Order order) {
        var battle=new Battle(target,sector.getFaction(order.attacker()),target.getFaction(),order.actor(),order.tx());
        battle.waitForGuestDeployment = order.sponsor().isEmpty();
        put(id,order.at(Phase.STARTING));
        battles.put(id,battle);
        startBattle.accept(battle);
        finishStart(id, battle, order);
    }

    private void finishStart(String id, Battle battle, Order order) {
        if (battle.getOutcome() == null) {
            NexMissionSite.restoreGroundRegistration(sector, battle);
            if (order.concealed()) battle.applyFirstLanding();
            battle.recordHostility(order.attacker());
        }
        standing(order);
        put(id, order.at(Phase.FIGHTING));
    }

    private void standing(Order order) {
        var terms=new AgentStandingReceipt.Terms(order.tx(),order.defender(),-.01f*order.size(),false,RepLevel.HOSTILE,null,null);
        transfers.queue(new CareerTransfers.Effect(AgentStandingReceipt.key(order.tx(),order.actor(),order.defender()),
                order.actor(),AgentStandingReceipt.KIND,"",terms.wire(),1));
    }

    private boolean occupation(String id,Order order,MarketAPI target) {
        var battle=battles.get(id);
        return battle!=null && battle.getMarket()==target && battle.victory() && target!=null
                && order.attacker().equals(target.getFactionId()) && order.tx().equals(target.getMemoryWithoutUpdate().get(WON))
                && order.actor().equals(CoopColonyProvenance.owner(target));
    }

    private void transfer(String id,ConquestMissionContact mission,Order order) {
        var target=market(mission);
        var originalSponsor=sponsor(mission);
        if (target!=null && originalSponsor!=null && target.getFaction()==originalSponsor) {
            if (mission.getCurrentStage()==ConquestMissionContact.Stage.COMPLETED) finishTransfer(id,order);
            else put(id,order.at(Phase.REVIEW));
            return;
        }
        if (!pending(mission) || originalSponsor==null || !order.sponsor().equals(originalSponsor.getId()) || !occupation(id,order,target)) {
            put(id,order.at(Phase.REVIEW)); return;
        }
        var previous=target.getFaction();
        float change=Nex_TransferMarket.getRepChange(target,originalSponsor.getId()).getModifiedValue()*.01f;
        if (!Float.isFinite(change) || Math.abs(change)>2) { put(id,order.at(Phase.REVIEW)); return; }
        transferStanding.put(id,Float.toHexString(change));
        SectorManager.transferMarket(target,originalSponsor,previous,false,false,List.of(),0);
        if (target.getFaction()==originalSponsor && mission.getCurrentStage()==ConquestMissionContact.Stage.COMPLETED) {
            DiplomacyManager.getManager().getDiplomacyBrain(originalSponsor.getId()).reportDiplomacyEvent(previous.getId(),change);
            finishTransfer(id,order);
        } else put(id,order.at(Phase.REVIEW));
    }

    private void finishTransfer(String id,Order order) {
        var raw=transferStanding.get(id);
        if (raw==null) { put(id,order.at(Phase.REVIEW)); return; }
        float change=Float.parseFloat(raw);
        if (change!=0) {
            var terms=new AgentStandingReceipt.Terms(order.tx()+"-transfer",order.sponsor(),change,false,null,null,null);
            transfers.queue(new CareerTransfers.Effect(AgentStandingReceipt.key(terms.order(),order.actor(),order.sponsor()),
                    order.actor(),AgentStandingReceipt.KIND,"",terms.wire(),1));
        }
        put(id,order.at(Phase.COMPLETE));
        transferStanding.remove(id);
    }

    boolean delivered(String id,String actor,MarketAPI target,FactionAPI next,FactionAPI old,boolean capture) {
        var order=get(id);
        var battle=battles.get(id);
        if (order==null || battle==null || !actor.equals(order.actor()) || battle.getMarket()!=target || !battle.victory()
                || next!=target.getFaction() || !order.sponsor().equals(next.getId())
                || !order.tx().equals(target.getMemoryWithoutUpdate().get(WON))) return false;
        return capture ? order.phase()==Phase.FIGHTING && order.attacker().equals(next.getId()) && order.defender().equals(old.getId())
                : order.phase()==Phase.TRANSFERRING && order.attacker().equals(old.getId());
    }

    boolean delivered(String actor,MarketAPI target,FactionAPI next,FactionAPI old,boolean capture) {
        return battles.keySet().stream().anyMatch(id -> delivered(id,actor,target,next,old,capture));
    }

    /** Avoids native host auto-deployment while retaining the ordinary invasion rounds and defender generation. */
    public static final class Battle extends GroundBattleIntel {
        private final String actor;
        private final String occupation;
        private boolean contributed;
        private boolean waitForGuestDeployment;
        private Float startingHostility;
        private boolean hostilityRecorded;
        private boolean landingApplied;

        Battle(MarketAPI market,FactionAPI attacker,FactionAPI defender,String actor,String occupation) {
            super(market,attacker,defender);
            this.actor=actor; this.occupation=occupation;
        }
        private void startNative() {
            setEndIfPeace(false);
            init();
            start();
        }

        private void applyFirstLanding() {
            if (landingApplied || getTurnNum() > 1) return;
            applySneakAttack();
            landingApplied = true;
        }

        void recordHostility(String attacker) {
            if (hostilityRecorded) return;
            var memory = getMarket().getMemoryWithoutUpdate();
            String flag = MemFlags.MEMORY_KEY_PLAYER_HOSTILE_ACTIVITY_NEAR_MARKET;
            float prior = memory.contains(flag) ? memory.getExpire(flag) : 0;
            if (startingHostility == null) startingHostility = Math.min(180f, 60f + prior);
            if (prior < startingHostility) memory.set(flag, true, startingHostility);
            Misc.setFlagWithReason(memory, "$nex_recentlyInvaded", attacker, true, 60f);
            hostilityRecorded = true;
        }
        void observe(Map<Object,NexGroundDeployment.LootSource> deployed) {
            contributed|=getSide(true).getUnits().stream().anyMatch(unit -> unit.isDeployed() && !unit.isWithdrawing()
                    && unit.getSize()>0 && deployed.containsKey(unit) && actor.equals(deployed.get(unit).actor()));
        }
        boolean victory() { return getOutcome()==BattleOutcome.ATTACKER_VICTORY && contributed && !isNoTransfer(); }

        boolean waitingForLanding() {
            return getOutcome() == null && getTurnNum() <= 1 && !contributed && !hasAnyDeployedUnits(true);
        }

        @Override public void advanceTurn(boolean force) {
            if (!waitForGuestDeployment || !waitingForLanding()
                    || getMarket().getMemoryWithoutUpdate().getBoolean(NexGroundFireSupport.KEEP_SIEGE_RUNNING))
                super.advanceTurn(force);
        }

        @Override public void handleTransfer() {
            if (!victory()) return;
            var target=getMarket();
            var occupier=getSide(true).getFaction();
            if (target==null || !target.isInEconomy() || target.getFaction()!=getSide(false).getFaction() || occupier==target.getFaction()
                    || occupation.equals(target.getMemoryWithoutUpdate().get(WON))) return;
            target.getMemoryWithoutUpdate().set(WON,occupation);
            try {
                InvasionRound.conquerMarket(target,occupier,false);
            } finally {
                reconcileOccupation();
            }
        }

        boolean reconcileOccupation() {
            var target = getMarket();
            if (!victory() || target == null || !target.isInEconomy() || target.getFaction() != getSide(true).getFaction()
                    || !occupation.equals(target.getMemoryWithoutUpdate().get(WON))) return false;
            CoopColonyProvenance.record(target, actor);
            target.getMemoryWithoutUpdate().unset(MemFlags.MEMORY_KEY_PLAYER_HOSTILE_ACTIVITY_NEAR_MARKET);
            target.getMemoryWithoutUpdate().set("$tradeMode", "OPEN", 0);
            return true;
        }
    }

    static boolean validProof(String id,String item,String market,int count) {
        return count==1 && item.isBlank() && market.matches("[A-Za-z0-9_.-]{1,180}") && id.matches("[a-f0-9-]{36}\\.conquest\\.muster");
    }
    static String localProof(CareerTransfers.Effect proof,CampaignFleetAPI fleet) {
        var sector=Global.getSector();
        if (sector==null || fleet==null || sector.getPlayerFleet()!=fleet || sector.getEconomy()==null) return "WAIT";
        var target=sector.getEconomy().getMarket(proof.payload());
        return NexMissionSite.current(target,sector) && usable(fleet,target) && fleet.getCargo()!=null && fleet.getCargo().getMarines()>0
                ? "APPLIED" : "REFUSED";
    }
}
