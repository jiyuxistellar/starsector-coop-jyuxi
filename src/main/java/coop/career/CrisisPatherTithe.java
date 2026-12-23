package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathBaseManager;
import com.fs.starfarer.api.impl.campaign.intel.events.HALuddicPathDealFactor;
import com.fs.starfarer.api.impl.campaign.intel.events.HostileActivityEventIntel;
import com.fs.starfarer.api.impl.campaign.intel.events.LuddicPathHostileActivityFactor;
import com.fs.starfarer.api.impl.campaign.rulecmd.HA_CMD;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopJson;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** The regular tithe protects the payer; a larger tithe also applies the native sector-wide colony agreement. */
public final class CrisisPatherTithe {
    static final String PREFIX = "pather-tithe.";
    static final String KIND = "PATHER_TITHE";
    private static final String LEASES = "patherTithePasses";
    private static final String PROOF = "patherTitheFleet";
    private static final String AGREEMENT = "$coopPatherTitheAgreement";
    private static final String AGREEMENT_COPY = "$coopPatherAgreementReplica.";
    private static final String CANCEL_AGREEMENT = PREFIX+"cancel-colony-agreement";
    private static final int PASS_DAYS = 30;
    private record Visit(String target, int offers, long observed) { }
    private record Order(String id, String owner, String target, int fee, int duration, boolean larger, String phase) {
        Order at(String next) { return new Order(id, owner, target, fee, duration, larger, next); }
        String wire() { return json(List.of(id, owner, target, fee, duration, larger ? 1 : 0, phase)); }
        static Order read(String raw) {
            var f = (List<?>) CoopJson.parse(raw);
            return new Order((String)f.get(0),(String)f.get(1),(String)f.get(2),((Number)f.get(3)).intValue(),
                    ((Number)f.get(4)).intValue(), ((Number)f.get(5)).intValue() == 1, (String) f.get(6));
        }
        CareerTransfers.Effect transfer(String phase) {
            return new CareerTransfers.Effect("tithe." + id + "." + phase, owner, KIND, target,
                    json(List.of(larger ? 1 : 0, fee, duration)), phase.equals("fee") ? -fee : fee);
        }
    }
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Map<String,String> orders;
    private final Map<String,Visit> visits = new LinkedHashMap<>();
    private long appliedReplicaSequence=Long.MIN_VALUE;

    CrisisPatherTithe(SectorAPI sector, String host, CareerTransfers transfers) {
        this.sector=sector;
        this.host=host;
        this.transfers=transfers;
        orders=CareerBoard.table(sector.getPersistentData(),"patherTithes");
    }

    static boolean nativeOption(String option, InteractionDialogAPI dialog) {
        return "payTithe".equals(option) && (nativeOffers(dialog) & 1) != 0
                || "payMegaTitheConfirm".equals(option) && (nativeOffers(dialog) & 2) != 0;
    }
    private static boolean pathFleet(CampaignFleetAPI fleet) {
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && fleet.getFaction() != null
                && Factions.LUDDIC_PATH.equals(fleet.getFaction().getId()) && fleet.getMemoryWithoutUpdate() != null;
    }
    private static int nativeOffers(InteractionDialogAPI dialog) {
        if (dialog == null || !(dialog.getInteractionTarget() instanceof CampaignFleetAPI fleet)
                || !pathFleet(fleet) || dialog.getOptionPanel() == null) return 0;
        var options = dialog.getOptionPanel();
        return (options.hasOption("payTithe") ? 1 : 0) | (options.hasOption("payMegaTitheConfirm") ? 2 : 0);
    }
    static void write(SectorAPI sector, Map<String,Object> body) {
        body.put("patherTitheVersion", 1);
        var dialog = sector.getCampaignUI() == null ? null : sector.getCampaignUI().getCurrentInteractionDialog();
        int options = nativeOffers(dialog);
        if (options == 0) return;
        var target = (CampaignFleetAPI) dialog.getInteractionTarget();
        var address = target.getMemoryWithoutUpdate().getString(CoopMirrorTags.NPC_MIRROR_TAG);
        if (address != null && !address.isBlank() && address.length() <= 160) body.put(PROOF,List.of(address,options));
    }
    void observe(String actor, Map<String,Object> body) {
        visits.remove(actor);
        if (!(body.get(PROOF) instanceof List<?> row) || row.size() != 2 || !(row.get(0) instanceof String id) || id.isBlank() || id.length() > 160
                || !(row.get(1) instanceof Number flags) || flags.intValue() < 1 || flags.intValue() > 3) return;
        visits.put(actor,new Visit(id,flags.intValue(),System.nanoTime()));
    }
    private CampaignFleetAPI actor(String player) {
        return host.equals(player) ? sector.getPlayerFleet() : CoopGuestMirrorHandle.current(player);
    }
    private CampaignFleetAPI target(String player, String id) {
        var actor = actor(player);
        if (actor == null || !actor.isAlive() || actor.getContainingLocation() == null || actor.getContainingLocation().getFleets() == null) return null;
        var bridge = coop.combat.CoopBattleBridge.active();
        if (bridge != null && bridge.holdsCampaignTargetId(id)) return null;
        return actor.getContainingLocation().getFleets().stream().filter(fleet -> pathFleet(fleet) && id.equals(fleet.getId())
                && NativeCareerMissions.near(actor, fleet)).findFirst().orElse(null);
    }
    private static int regularFee(CampaignFleetAPI actor) { return 200 * actor.getFleetPoints(); }
    private static int largerFee(CampaignFleetAPI actor) {
        var settings = Global.getSettings();
        float factor = settings.getFloat("luddicPathTithePerPointOfInterestPerColonySize");
        int fee = 0;
        boolean activeCells = false;
        for (var market : Misc.getPlayerMarkets(false)) {
            float interest = LuddicPathBaseManager.getLuddicPathMarketInterest(market);
            activeCells |= market.hasCondition(Conditions.PATHER_CELLS) && interest > 0;
            fee += (interest + market.getSize()) * market.getSize() * factor;
        }
        return activeCells ? (int) Misc.getRounded(fee + regularFee(actor)) : 0;
    }
    private List<CareerBoard.Card> offers(String player) {
        if (host.equals(player) || sector != Global.getSector() || Global.getSettings() == null
                || sector.getPlayerMemoryWithoutUpdate() == null) return List.of();
        Visit visit = visits.get(player);
        if (visit == null || visit.target() == null || System.nanoTime() - visit.observed() > 5_000_000_000L) return List.of();
        var other = target(player, visit.target());
        if (other == null || protectedFrom(sector, player, other.getId())) return List.of();
        final var target = other.getId();
        var open = orders.values().stream().map(Order::read)
                .filter(row -> !"DONE".equals(row.phase()) && !"CLOSED".equals(row.phase())).toList();
        if (open.stream().anyMatch(row -> player.equals(row.owner()) && target.equals(row.target()))) return List.of();
        var fleet = actor(player);
        var result = new ArrayList<CareerBoard.Card>();
        int normal = regularFee(fleet);
        if ((visit.offers() & 1) != 0 && normal > 0)
            result.add(card(player, target, false, normal, PASS_DAYS));
        if ((visit.offers() & 2) != 0 && !HA_CMD.playerHasPatherAgreement() && open.stream().noneMatch(Order::larger)) {
            int price = largerFee(fleet);
            int days = Global.getSettings().getInt("luddicPathTitheDurationDays");
            if (price > 0 && days > 0) result.add(card(player, target, true, price, days));
        }
        return result;
    }
    private static CareerBoard.Card card(String actor, String target, boolean larger, int fee, int duration) {
        return CareerBoard.Card.of(PREFIX + CareerBoard.hash(target + larger), 8, larger ? "左径殖民地停袭协议" : "向左径舰队支付贡金",
                fee + " 信用点，有效期 " + duration + " 天。", actor, target, "可签发",
                fee + ":" + duration, List.of(new CareerBoard.Choice((larger ? "larger" : "regular") + "." + fee + "." + duration, "本人确认付款")));
    }
    List<CareerBoard.Card> cards(String actor) {
        var cards=new ArrayList<>(offers(actor));
        var agreement=canCancel(actor);
        if (agreement!=null) cards.add(CareerBoard.Card.of(CANCEL_AGREEMENT,8,"左径殖民地停袭协议",
                "停止当前的殖民地停袭协议。已支付的贡金不会退回。",actor,agreement.target(),"由出资人确认",
                agreement.id(),List.of(new CareerBoard.Choice("CANCEL","解除本人出资的殖民地停袭协议"))));
        return List.copyOf(cards);
    }

    private Order canCancel(String actor) {
        var global=sector.getMemoryWithoutUpdate();
        var player=sector.getPlayerMemoryWithoutUpdate();
        if (Global.getSector()!=sector || global==null || player==null || !player.getBoolean(HA_CMD.PATHER_AGREEMENT)
                || global.getBoolean(HA_CMD.PATHER_AGREEMENT) || HA_CMD.playerPatherAgreementIsPermanent()) return null;
        String key=global.getString(AGREEMENT);
        String raw=key==null?null:orders.get(key);
        if (raw==null) return null;
        var current=Order.read(raw);
        return current.larger() && current.owner().equals(actor) && "DONE".equals(current.phase())?current:null;
    }

    String execute(String actor, CareerBoard.Card card, String option) {
        if (CANCEL_AGREEMENT.equals(card.id())) {
            var order=canCancel(actor);
            if (order==null || !"CANCEL".equals(option) || !cards(actor).contains(card)) return "停袭协议已变化或不属于本人";
            HA_CMD.setPatherAgreement(false,0);
            sector.getMemoryWithoutUpdate().unset(AGREEMENT);
            store(order.at("CLOSED"));
            return "已解除本人出资的殖民地停袭协议";
        }
        if (!offers(actor).contains(card) || card.choices().stream().noneMatch(c -> option.equals(c.id()))) return "贡金的对象、金额或现场已变化";
        var terms = option.split("\\.");
        var order = new Order(UUID.randomUUID().toString(), actor, card.target(), Integer.parseInt(terms[1]),
                Integer.parseInt(terms[2]), "larger".equals(terms[0]), "PAY");
        orders.put(order.id(), order.wire());
        return "已登记本人付款，等待原舰确认";
    }
    void advance() {
        if (sector != Global.getSector() || sector.getClock() == null || Global.getSettings() == null
                || sector.getPlayerMemoryWithoutUpdate() == null) return;
        for (String raw : List.copyOf(orders.values())) {
            var order = Order.read(raw);
            if (List.of("DONE","CLOSED","REVIEW").contains(order.phase())) continue;
            var fleet = target(order.owner(), order.target());
            if ("PAY".equals(order.phase())) {
                var fee = order.transfer("fee");
                boolean available = fleet != null && (order.larger() ? !HA_CMD.playerHasPatherAgreement()
                        && largerFee(actor(order.owner())) == order.fee() : regularFee(actor(order.owner())) == order.fee());
                if (!transfers.isQueued(fee.id()) && !available) { store(order.at("CLOSED")); continue; }
                transfers.queue(fee);
                if ("REFUSED".equals(transfers.status(fee.id()))) { store(order.at("CLOSED")); continue; }
                if ("REVIEW".equals(transfers.status(fee.id()))) { store(order.at("REVIEW")); continue; }
                if (!"APPLIED".equals(transfers.status(fee.id()))) continue;
                if (!available) { store(order.at("REFUND")); continue; }
                store(order.at("APPLYING"));
                grant(order, fleet);
            } else if ("APPLYING".equals(order.phase())) {
                if (order.larger() && !order.id().equals(sector.getMemoryWithoutUpdate().getString(AGREEMENT))) {
                    store(order.at("REVIEW"));
                    continue;
                }
                acknowledge(order);
            } else if ("REFUND".equals(order.phase())) {
                var refund = order.transfer("refund");
                transfers.queue(refund);
                if ("APPLIED".equals(transfers.status(refund.id()))) store(order.at("CLOSED"));
            }
        }
    }
    private void store(Order order) { orders.put(order.id(),order.wire()); }
    private void grant(Order row, CampaignFleetAPI fleet) {
        if (row.larger()) {
            HA_CMD.setPatherAgreement(true,row.duration());
            sector.getMemoryWithoutUpdate().set(AGREEMENT,row.id(),row.duration());
            LuddicPathHostileActivityFactor.avertOrAbortAttack();
            var activity = HostileActivityEventIntel.get();
            if (activity != null) activity.addFactor(new HALuddicPathDealFactor(-Global.getSettings().getInt("HA_megaTithe")), null);
            for (var convoy : Misc.findNearbyFleets(actor(row.owner()),100000f,CrisisPatherTithe::pathFleet)) {
                if (convoy.getAI() != null) convoy.getAI().setActionTextOverride(null);
                Misc.giveStandardReturnToSourceAssignments(convoy,true);
                peace(convoy,100);
            }
            fleet.getMemoryWithoutUpdate().set("$LP_tithePaid",true,100);
        }
        acknowledge(row);
    }
    private void acknowledge(Order row) {
        if (!protectedFrom(sector,row.owner(),row.target()))
            rememberPass(sector,row.owner(),row.target(),row.larger() ? 100 : PASS_DAYS);
        store(row.at("DONE"));
    }
    private static String pass(String owner,String fleet) { return CareerBoard.hash(json(List.of(owner,fleet))); }
    static void rememberPass(SectorAPI sector,String owner,String target,int days) {
        CareerBoard.table(sector.getPersistentData(),LEASES).put(pass(owner,target),
                json(List.of(sector.getClock().getTimestamp(),days)));
    }
    public static boolean protectedFrom(SectorAPI sector,String owner,String fleet) {
        return remaining(sector,owner,fleet) > 0;
    }
    private static float remaining(SectorAPI sector,String owner,String fleet) {
        if (sector == null || sector.getClock() == null || owner == null || fleet == null
                || !sector.getPersistentData().containsKey("coop.career." + LEASES + ".v1")) return 0;
        var raw = CareerBoard.table(sector.getPersistentData(),LEASES).get(pass(owner,fleet));
        if (raw == null) return 0;
        var fields = (List<?>) CoopJson.parse(raw);
        float elapsed = sector.getClock().getElapsedDaysSince(((Number)fields.get(0)).longValue());
        return elapsed >= 0 ? Math.max(0, ((Number)fields.get(1)).intValue() - elapsed) : 0;
    }
    List<Map<String,Object>> snapshots(String owner) {
        var payer = actor(owner);
        Map<String,Integer> passes = new LinkedHashMap<>();
        if (payer!=null && payer.getContainingLocation()!=null && payer.getContainingLocation().getFleets()!=null) {
            for (var fleet : payer.getContainingLocation().getFleets()) {
                if (!pathFleet(fleet)) continue;
                float days = remaining(sector, owner, fleet.getId());
                int centidays = Math.round(days * 100f);
                if (centidays > 0) passes.put(fleet.getId(),centidays);
            }
        }
        var entries = new ArrayList<>(passes.entrySet());
        var pages = new ArrayList<Map<String,Object>>();
        int agreement = agreementDays();
        for (int start = 0; start < Math.max(1, entries.size()); start += 32) {
            Map<String,Integer> page = new LinkedHashMap<>();
            for (var entry : entries.subList(start, Math.min(entries.size(), start + 32))) page.put(entry.getKey(), entry.getValue());
            pages.add(Map.of("passes", page, "agreement", agreement));
        }
        return pages;
    }

    private int agreementDays() {
        if (Global.getSector()!=sector || sector.getMemoryWithoutUpdate()==null || sector.getPlayerMemoryWithoutUpdate()==null
                || !HA_CMD.playerHasPatherAgreement()) return 0;
        if (HA_CMD.playerPatherAgreementIsPermanent()) return -1;
        var player=sector.getPlayerMemoryWithoutUpdate();
        var source=player.getBoolean(HA_CMD.PATHER_AGREEMENT)?player:sector.getMemoryWithoutUpdate();
        return Math.min(1_000_000,Math.max(0,Math.round(source.getExpire(HA_CMD.PATHER_AGREEMENT)*100f)));
    }
    void mirror(long sequence,Map<String,Object> body) {
        if (sequence<=appliedReplicaSequence) return;
        appliedReplicaSequence=sequence;
        if (body.get("agreement") instanceof Number term && term.longValue()>=-1 && term.longValue()<=1_000_000) {
            mirrorAgreement(sector,term.intValue());
        }
        if (!(body.get("passes") instanceof Map<?,?> passes) || passes.isEmpty() || passes.size() > 32) return;
        var player = sector.getPlayerFleet();
        if (player == null || player.getContainingLocation() == null || player.getContainingLocation().getFleets() == null) return;
        for (var fleet : player.getContainingLocation().getFleets()) {
            if (!pathFleet(fleet)) continue;
            var id = fleet.getMemoryWithoutUpdate().getString(CoopMirrorTags.NPC_MIRROR_TAG);
            if (passes.get(id) instanceof Number days && days.longValue() > 0 && days.longValue() <= 10000)
                peace(fleet,days.intValue()/100f);
        }
    }

    void releaseMirror() {
        mirrorAgreement(sector,0);
        appliedReplicaSequence=Long.MIN_VALUE;
    }

    private static void mirrorAgreement(SectorAPI sector,int centidays) {
        var global=sector==null?null:sector.getMemoryWithoutUpdate();
        if (global==null) return;
        overlay(global,HA_CMD.PATHER_AGREEMENT,centidays);
        overlay(global,HA_CMD.PATHER_AGREEMENT_PERMANENT,centidays==-1?-1:0);
    }

    private static void overlay(com.fs.starfarer.api.campaign.rules.MemoryAPI memory,String key,int centidays) {
        String tag=AGREEMENT_COPY+key;
        boolean attached=memory.getBoolean(tag);
        if (centidays==0) {
            if (attached) {memory.unset(key);memory.unset(tag);}
        } else if (attached || !memory.getBoolean(key)) {
            // RC8 reads these legacy global flags for the world deal. Its personalized memory is untouched.
            float duration=centidays==-1?-1f:centidays/100f;
            memory.set(tag,true,duration);memory.set(key,true,duration);
        }
    }
    private static void peace(CampaignFleetAPI fleet,float days) {
        var flags = fleet.getMemoryWithoutUpdate();
        Misc.setFlagWithReason(flags, MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE,"LP_tithe",true,days);
        String priority = "$makeNonHostileTakesPriority";
        if (!flags.getBoolean(priority) || flags.getExpire(priority) >= 0 && flags.getExpire(priority) < days)
            flags.set(priority,true,days);
        flags.set("$LP_tithePaid",true,days);
        if (fleet.getAI() instanceof ModularFleetAIAPI ai) ai.getTacticalModule().forceTargetReEval();
    }
    static boolean valid(String id, String target, String raw, int amount) {
        if (target.isBlank() || target.length() > 160) return false;
        try {
            var row = (List<?>) CoopJson.parse(raw);
            int type = ((Number)row.get(0)).intValue(), fee = ((Number)row.get(1)).intValue(), days = ((Number)row.get(2)).intValue();
            return row.size() == 3 && (type == 0 || type == 1) && fee > 0 && fee <= 100_000_000 && days > 0 && days <= 10000
                    && (id.matches("tithe\\.[a-f0-9-]{36}\\.fee") && amount == -fee
                    || id.matches("tithe\\.[a-f0-9-]{36}\\.refund") && amount == fee);
        } catch (RuntimeException invalid) { return false; }
    }
    static String apply(CareerTransfers transfers, CareerTransfers.Effect order, CampaignFleetAPI fleet) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || sector.getPlayerFleet() != fleet) return "WAIT";
        boolean larger = ((Number)((List<?>)CoopJson.parse(order.payload())).get(0)).intValue() == 1;
        String cash = order.id()+".cash";
        if (order.quantity() < 0 && !transfers.hasLocalReceipt(cash)) {
            var dialog = sector.getCampaignUI() == null ? null : sector.getCampaignUI().getCurrentInteractionDialog();
            if (dialog == null || !(dialog.getInteractionTarget() instanceof CampaignFleetAPI target) || !pathFleet(target)
                    || !(order.item().equals(target.getId()) || order.item().equals(target.getMemoryWithoutUpdate().getString(CoopMirrorTags.NPC_MIRROR_TAG)))
                    || (nativeOffers(dialog) & (larger ? 2 : 1)) == 0
                    || !larger && regularFee(fleet) != -order.quantity()) return "REFUSED";
        }
        return transfers.apply(order.player(),new CareerTransfers.Effect(cash,order.player(),"CREDITS","","",order.quantity()),fleet);
    }
}
