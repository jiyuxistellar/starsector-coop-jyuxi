package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.impl.campaign.fleets.FleetFactoryV3;
import com.fs.starfarer.api.impl.campaign.fleets.FleetParamsV3;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.FleetTypes;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_DebtBackgroundKantaCMD;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;
import exerelin.campaign.backgrounds.CharacterBackgroundIntel;
import exerelin.campaign.backgrounds.CharacterBackgroundUtils;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** The room runs the collector encounter without attaching the native host-only debt callback. */
final class NexPersonalDebt {
    static final String CARD = "nex-debt-collector";
    static final String DISCUSS = "coopNexDebtDiscuss";
    static final String KIND = "NEX_BACKGROUND_COLLECTOR";
    private static final String KANTA = "kantas_den";
    private static final String PROOF = "nexBackgroundDebtAudience";
    private static final String BACKGROUND = "$nex_selected_background";
    private static final String SETTLED = "$nex_defeatedDebtBackgroundTarget";
    private static final String COLLECTOR = "$coopNexDebtCollector";
    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final String host;
    private final Map<String,Long> audience = new HashMap<>();
    private final Map<String,String> orders;

    private record Order(String id,String owner,String phase,String target,String system,long launched) {
        static Order read(String raw) {
            var row=(List<?>)CoopJson.parse(raw);
            return new Order((String)row.get(0),(String)row.get(1),(String)row.get(2),(String)row.get(3),(String)row.get(4),((Number)row.get(5)).longValue());
        }
        String saved() { return json(List.of(id,owner,phase,target,system,launched)); }
        Order at(String phase) { return new Order(id,owner,phase,target,system,launched); }
        CareerTransfers.Effect effect(String step) {
            return new CareerTransfers.Effect("nex-debt."+id+"."+step,owner,KIND,system,target,"story".equals(step)?-1:1);
        }
    }

    NexPersonalDebt(SectorAPI sector,String host,CareerTransfers transfers) {
        this.sector=sector;
        this.host=host;
        this.transfers=transfers;
        orders=CareerBoard.table(sector.getPersistentData(),"nexKantaDebtOrders");
    }

    private static boolean owe(SectorAPI sector) {
        var mem=sector.getMemoryWithoutUpdate();
        return mem!=null && "nex_unpaid_debt".equals(mem.getString(BACKGROUND)) && !mem.getBoolean(SETTLED);
    }
    private static boolean eligibleAudience(SectorAPI sector,InteractionDialogAPI dialog) {
        if (dialog==null || dialog.getInteractionTarget()==null || !owe(sector) || sector.getEconomy()==null) return false;
        var market=sector.getEconomy().getMarket(KANTA);
        return market!=null && market==dialog.getInteractionTarget().getMarket() && market.isInEconomy()
                && market.getFaction()!=null && Factions.PIRATES.equals(market.getFactionId()) && dialog.getOptionPanel()!=null;
    }
    static boolean stock(SectorAPI sector,InteractionDialogAPI dialog,String option) {
        return ("kpLeaveProt".equals(option) || DISCUSS.equals(option)) && eligibleAudience(sector,dialog)
                && dialog.getOptionPanel().hasOption(option);
    }
    static void menu(SectorAPI sector,InteractionDialogAPI dialog) {
        var options=dialog.getOptionPanel();
        options.clearOptions();
        if (sector.getMemoryWithoutUpdate().get("$nex_debtBackgroundTarget")==null)
            options.addOption("向坎塔打听追债者（1 故事点）",DISCUSS);
        options.addOption("离开","kpLeaveProt2");
    }
    static void write(SectorAPI sector,Map<String,Object> body) {
        var ui=sector.getCampaignUI();
        var dialog=ui==null?null:ui.getCurrentInteractionDialog();
        if (stock(sector,dialog,DISCUSS) && sector.getMemoryWithoutUpdate().get("$nex_debtBackgroundTarget")==null) body.put(PROOF,1);
    }
    void observe(String actor,Map<String,Object> packet) {
        if (packet.get(PROOF) instanceof Number value && value.longValue()==1) audience.put(actor,System.nanoTime());
        else audience.remove(actor);
    }

    private boolean visit(String actor) {
        var previous=audience.get(actor);
        var market=sector.getEconomy()==null?null:sector.getEconomy().getMarket(KANTA);
        var fleet=CoopGuestMirrorHandle.current(actor);
        return previous!=null && System.nanoTime()-previous<=5_000_000_000L && market!=null && market.isInEconomy()
                && Factions.PIRATES.equals(market.getFactionId()) && fleet!=null && fleet.getBattle()==null && !fleet.isDespawning()
                && !fleet.isInHyperspaceTransition() && NativeCareerMissions.near(fleet,market.getPrimaryEntity());
    }

    List<CareerBoard.Card> cards(String actor) {
        if (host.equals(actor)) return List.of();
        var saved=orders.get(actor);
        if (saved==null || "REFUSED".equals(Order.read(saved).phase())) {
            return visit(actor) ? List.of(CareerBoard.Card.of(CARD,8,"向坎塔打听追债者","消耗本人 1 故事点。",actor,KANTA,"等待本人确认",
                    saved==null?"available":saved,List.of(new CareerBoard.Choice("buy","确认支付并追查本人债务")))) : List.of();
        }
        var order=Order.read(saved);
        if ("DONE".equals(order.phase())) return List.of();
        if ("REASSIGN".equals(order.phase()) && visit(actor)) return List.of(CareerBoard.Card.of(CARD,8,"重新查找追债者",
                "本人已付过故事点。",actor,KANTA,"等待本人确认",order.saved(),List.of(new CareerBoard.Choice("retry","请坎塔重新指认追债者"))));
        String state=switch(order.phase()) {case "FIELD"->"追债舰队已出现";case "REVIEW"->"费用或舰队回执待核";default->"等待同步";};
        var choices="REVIEW".equals(order.phase()) ? List.of(new CareerBoard.Choice("recheck","复核本人的故事点和追债舰队")) : List.<CareerBoard.Choice>of();
        return List.of(CareerBoard.Card.of(CARD,8,"本人的重债背景",order.system(),actor,order.target(),state,order.saved(),choices));
    }

    String execute(String actor,CareerBoard.Card card,String action) {
        if (!cards(actor).contains(card) || card.choices().stream().noneMatch(choice->action.equals(choice.id()))) return "本人债务、坎塔会面或费用已变化";
        if ("recheck".equals(action)) {
            var order=Order.read(orders.get(actor));
            var debit=order.effect("story");
            var refund=order.effect("refund");
            if (transfers.isQueued(refund.id()) || order.launched()==0 && "APPLIED".equals(transfers.status(debit.id()))
                    && candidates(sector).isEmpty()) {
                transfers.recheck(refund);save(order.at("REFUND"));
            } else if (order.launched()>0) save(order.at("START"));
            else if (transfers.isQueued(debit.id())) {
                transfers.recheck(debit);save(order.at("PAY"));
            } else return "原故事点或追债舰队凭据暂不完整";
            return "已提交原追债委托复核";
        }
        if ("retry".equals(action)) save(Order.read(orders.get(actor)).at("REPLACE"));
        else save(new Order(UUID.randomUUID().toString(),actor,"PAY","","",0));
        return "已登记本人追债委托";
    }

    private void save(Order row) { orders.put(row.owner(),row.saved()); }
    void advance() {
        if (sector!=Global.getSector() || sector.getClock()==null) return;
        for(var raw:List.copyOf(orders.values())) {
            var order=Order.read(raw);
            switch (order.phase()) {
                case "PAY" -> {
                    var charge=order.effect("story");
                    if(!transfers.isQueued(charge.id()) && (!visit(order.owner()) || candidates(sector).isEmpty())) {
                        save(order.at("REFUSED"));continue;
                    }
                    transfers.queue(charge);
                    if("REFUSED".equals(transfers.status(charge.id()))) {save(order.at("REFUSED"));continue;}
                    if("REVIEW".equals(transfers.status(charge.id()))) {save(order.at("REVIEW"));continue;}
                    if(!"APPLIED".equals(transfers.status(charge.id())))continue;
                    if(candidates(sector).isEmpty()) {save(order.at("REFUND"));continue;}
                    start(order,false);
                }
                case "REPLACE" -> {if(visit(order.owner())) start(order,true);}
                case "START" -> {
                    var fleets=sector.getStarSystems().stream().flatMap(system->system.getFleets().stream()).filter(fleet->fleet.isAlive()
                            && fleet.getMemoryWithoutUpdate()!=null && order.id().equals(fleet.getMemoryWithoutUpdate().getString(COLLECTOR))).limit(2).toList();
                    if(fleets.size()==1 && fleets.get(0).getStarSystem()!=null) save(field(order,fleets.get(0)));
                    else save(order.at("REVIEW"));
                }
                case "FIELD" -> {
                    transfers.queue(order.effect("location"));
                    if (won(sector.getPersistentData(),order.target(),order.owner(),order.launched())) save(order.at("SETTLE"));
                    else if (CoopEncounterRounds.settledDefeats(sector.getPersistentData(),order.target()).stream()
                            .anyMatch(proof->proof.campaignTimestamp()>=order.launched())) save(order.at("REASSIGN"));
                }
                case "SETTLE" -> {
                    var clear=order.effect("settle");
                    transfers.queue(clear);
                    if("APPLIED".equals(transfers.status(clear.id())))save(order.at("DONE"));
                }
                case "REFUND" -> {
                    var credit=order.effect("refund");
                    transfers.queue(credit);
                    if("APPLIED".equals(transfers.status(credit.id())))save(order.at("REFUSED"));
                    else if(java.util.Set.of("REFUSED","REVIEW").contains(transfers.status(credit.id())))save(order.at("REVIEW"));
                }
            }
        }
    }

    private void start(Order order,boolean replacement) {
        var next=new Order(replacement?UUID.randomUUID().toString():order.id(),order.owner(),"START","","",sector.getClock().getTimestamp());
        save(next);
        var fleet=create(next);
        if (fleet==null) save(replacement?order.at("REASSIGN"):order.at("REFUND"));
        else if (fleet.getId()==null || fleet.getStarSystem()==null) save(next.at("REVIEW"));
        else save(field(next,fleet));
    }

    private static Order field(Order row,CampaignFleetAPI fleet) {
        return new Order(row.id(),row.owner(),"FIELD",fleet.getId(),CoopWorldIdentityRegistry.locationKey(fleet.getStarSystem()),row.launched());
    }

    private static List<StarSystemAPI> candidates(SectorAPI sector) {
        return sector.getStarSystems().stream().filter(sys->!sys.hasTag(Tags.THEME_UNSAFE) && !sys.hasTag(Tags.THEME_HIDDEN)
                && !sys.hasTag(Tags.CORONAL_TAP) && !sys.hasTag(Tags.THEME_CORE_POPULATED)
                && sys.getPlanets().stream().anyMatch(p->!p.isStar())).toList();
    }

    private CampaignFleetAPI create(Order order) {
        var systems=candidates(sector);
        if (systems.isEmpty()) return null;
        var random=new Random();
        var system=systems.get(random.nextInt(systems.size()));
        var planets=system.getPlanets().stream().filter(p->!p.isStar()).toList();
        var planet=planets.get(random.nextInt(planets.size()));
        var params=new FleetParamsV3(null,planet.getLocationInHyperspace(),Factions.PIRATES,3f,FleetTypes.SCAVENGER_LARGE,
                180f,40f,30f,0f,0f,0f,0f);
        params.random=random;
        params.withOfficers=true;
        var fleet=FleetFactoryV3.createFleet(params);
        if (fleet==null || fleet.isEmpty()) return null;
        var memory=fleet.getMemoryWithoutUpdate();
        memory.set(COLLECTOR,order.id());
        system.addEntity(fleet);
        fleet.clearAssignments();
        fleet.addAssignment(FleetAssignment.ORBIT_AGGRESSIVE,planet,9_999_999f);
        fleet.setLocation(planet.getLocation().x,planet.getLocation().y);
        fleet.setFacing(random.nextFloat()*360f);
        memory.set(MemFlags.MEMORY_KEY_NO_REP_IMPACT,true);
        memory.set(MemFlags.FLEET_IGNORED_BY_OTHER_FLEETS,true);
        memory.set(MemFlags.FLEET_IGNORES_OTHER_FLEETS,true);
        fleet.setName(CharacterBackgroundUtils.getString("bgDebt_fleetName"));
        Misc.makeImportant(fleet,"nex_debtBackgroundTarget");
        return fleet;
    }

    static boolean won(Map<String,Object> save,String fleet,String actor,long launched) {
        return CoopEncounterRounds.settledDefeats(save,fleet).stream().filter(proof->proof.campaignTimestamp()>=launched).anyMatch(proof->{
            var round=CoopEncounterRounds.get(save,proof.round());
            return round!=null && round.targets().contains(fleet) && round.authority().equals(proof.authority()) && round.players().contains(actor);
        });
    }

    static boolean valid(String id,String system,String fleet,int quantity) {
        return (id.matches("nex-debt\\.[a-f0-9-]{36}\\.story") && system.isEmpty() && fleet.isEmpty() && quantity==-1)
                || id.matches("nex-debt\\.[a-f0-9-]{36}\\.refund") && system.isEmpty() && fleet.isEmpty() && quantity==1
                || id.matches("nex-debt\\.[a-f0-9-]{36}\\.(location|settle)") && !system.isBlank() && system.length()<=160
                        && !fleet.isBlank() && fleet.length()<=160 && quantity==1;
    }

    static String apply(CareerTransfers ledger,CareerTransfers.Effect effect,CampaignFleetAPI fleet,String hash,Map<String,String> receipts) {
        var sector=Global.getSector();
        if (!NexInvasionReceipts.enabled(sector) || fleet==null || sector.getPlayerFleet()!=fleet) return "WAIT";
        String old=receipts.get(effect.id());
        if(old!=null)return old.equals(hash)?"APPLIED":"REVIEW";
        if(effect.id().endsWith(".refund") || effect.id().endsWith(".story")) {
            String local=effect.id()+".local";
            if(effect.quantity()<0 && !ledger.hasLocalReceipt(local)) {
                var ui=sector.getCampaignUI();
                if(ui==null || !stock(sector,ui.getCurrentInteractionDialog(),DISCUSS) || sector.getMemoryWithoutUpdate().get("$nex_debtBackgroundTarget")!=null)
                    return "REFUSED";
            }
            return ledger.apply(effect.player(),new CareerTransfers.Effect(local,effect.player(),"STORY","","",effect.quantity()),fleet);
        }
        var memory=sector.getMemoryWithoutUpdate();
        if (!"nex_unpaid_debt".equals(memory.getString(BACKGROUND)))return "REFUSED";
        if (effect.id().endsWith(".settle")) {
            if (!memory.getBoolean(SETTLED)) new Nex_DebtBackgroundKantaCMD.DebtCollectorFleetListener().endObligation();
        } else {
            var location=CoopWorldIdentityRegistry.resolveLocation(sector,effect.item());
            if (!(location instanceof StarSystemAPI system) || sector.getIntelManager()==null)return "WAIT";
            var intel=sector.getIntelManager().getIntel(CharacterBackgroundIntel.class).stream()
                    .filter(item->item instanceof CharacterBackgroundIntel && !item.isEnding() && !item.isEnded()).findFirst().orElse(null);
            if (!(intel instanceof CharacterBackgroundIntel background))return "WAIT";
            background.setLocation(system);
        }
        receipts.put(effect.id(),hash);
        return "APPLIED";
    }
}
