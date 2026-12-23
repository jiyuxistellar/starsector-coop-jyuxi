package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator;
import com.fs.starfarer.api.util.Misc;
import coop.colony.CoopColonyProvenance;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;
import exerelin.campaign.MiningHelperLegacy;
import exerelin.campaign.intel.PlayerOutpostIntel;
import exerelin.utilities.CrewReplacerUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

final class NexPersonalOutposts {
    static final String PREFIX = "nex-outpost.";
    static final String MATERIAL = "NEX_OUTPOST_MATERIAL";
    static final String CREW_PROOF = "NEX_OUTPOST_CREW_PROOF";
    static final String UPKEEP = "NEX_OUTPOST_UPKEEP";
    static final String DISPOSAL = "NEX_OUTPOST_DISPOSAL";
    static final String STATE = "NEX_PERSONAL_OUTPOSTS";
    static final String BUILD_OPTION = "nex_outpostBuildStart";
    private static final String PROOF = "outpostBuildSite";
    private static final List<String> SUPPLIES = List.of(Commodities.METALS,Commodities.HEAVY_MACHINERY,Commodities.SUPPLIES,Commodities.GAMMA_CORE);
    private static final int PAGE_SIZE = 12;
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Map<String,String> orders;
    private final Map<String,Proof> visits = new HashMap<>();
    private final Map<String,Integer> page = new HashMap<>();

    private record Proof(String site,String station,long time) { }
    private record Quote(int crew,List<Integer> materials) {
        static Quote nativePrice() {
            return new Quote(PlayerOutpostIntel.getCrewRequired(),List.of(PlayerOutpostIntel.getMetalsRequired(),
                    PlayerOutpostIntel.getMachineryRequired(),PlayerOutpostIntel.getSuppliesRequired(),PlayerOutpostIntel.getGammaCoresRequired()));
        }
        boolean valid() {
            return crew >= 0 && crew <= 1_000_000 && materials.size() == SUPPLIES.size()
                    && materials.stream().allMatch(amount -> amount != null && amount >= 0 && amount <= 1_000_000);
        }
    }
    private record Order(String id,String owner,String site,Quote quote,String phase,String station) {
        Order at(String next,String outpost) { return new Order(id,owner,site,quote,next,outpost); }
        String saved() { return json(List.of(id,owner,site,quote.crew(),quote.materials(),phase,station)); }
        static Order read(String data) {
            var row = (List<?>) CoopJson.parse(data);
            var costs = ((List<?>) row.get(4)).stream().map(Number.class::cast).map(Number::intValue).toList();
            return new Order((String)row.get(0),(String)row.get(1),(String)row.get(2),new Quote(((Number)row.get(3)).intValue(),costs),
                    (String)row.get(5),(String)row.get(6));
        }
        List<CareerTransfers.Effect> debits() {
            var result = new ArrayList<CareerTransfers.Effect>();
            result.add(new CareerTransfers.Effect("outpost."+id+".crew",owner,CREW_PROOF,site,Integer.toString(quote.crew()),1));
            for (int i=0;i<SUPPLIES.size();i++) {
                int count = quote.materials().get(i);
                if (count > 0) result.add(new CareerTransfers.Effect("outpost." + id + ".mat." + i,owner,MATERIAL,SUPPLIES.get(i),
                        json(List.of(site,quote.crew(),count)),-count));
            }
            return result;
        }
    }

    NexPersonalOutposts(SectorAPI sector,String host,CareerTransfers transfers) {
        this.sector = sector;
        this.host = host;
        this.transfers = transfers;
        orders = CareerBoard.table(sector.getPersistentData(),"nexPersonalOutposts");
    }

    static boolean orderId(String id) { return id != null && id.matches("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}"); }
    static boolean nativeBuild(InteractionDialogAPI dialog) {
        return dialog != null && dialog.getOptionPanel() != null && dialog.getOptionPanel().hasOption(BUILD_OPTION)
                && viableSite(dialog.getInteractionTarget());
    }
    static boolean managedDialog(InteractionDialogAPI dialog) {
        return dialog != null && NexLinkedOutpostIntel.at(dialog.getInteractionTarget()) != null;
    }
    static boolean ownsDialog(InteractionDialogAPI dialog,String owner) {
        var station = NexLinkedOutpostIntel.at(dialog.getInteractionTarget());
        return station != null && owner != null && owner.equals(station.owner());
    }
    static void write(SectorAPI sector,Map<String,Object> wire) {
        wire.put("nexOutpostsVersion",1);
        var ui = sector.getCampaignUI();
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        if (managedDialog(dialog)) wire.put("nexOutpostDock",NexLinkedOutpostIntel.at(dialog.getInteractionTarget()).order());
        if (!nativeBuild(dialog)) return;
        var site = CoopWorldIdentityRegistry.entityKey(dialog.getInteractionTarget());
        if (site != null && !site.isBlank() && site.length() <= 160) wire.put(PROOF,site);
    }
    void observe(String actor,Map<String,Object> wire) {
        visits.remove(actor);
        String site = wire.get(PROOF) instanceof String address && !address.isBlank() && address.length() <= 160 ? address : "";
        String station = wire.get("nexOutpostDock") instanceof String id && orderId(id) ? id : "";
        if (!site.isEmpty() || !station.isEmpty()) visits.put(actor,new Proof(site,station,System.nanoTime()));
    }
    private static boolean viableSite(SectorEntityToken site) {
        return site != null && site.isAlive() && site.getStarSystem() != null
                && !site.getStarSystem().hasTag("temporary_location")
                && site.getStarSystem().getType() != StarSystemGenerator.StarSystemType.DEEP_SPACE && MiningHelperLegacy.canMine(site);
    }

    private SectorEntityToken site(String actor,String address) {
        var target = CoopWorldIdentityRegistry.resolveEntity(sector,address);
        var fleet = CoopGuestMirrorHandle.current(actor);
        if (!viableSite(target) || fleet == null || !fleet.isAlive() || fleet.getBattle() != null
                || !NativeCareerMissions.near(fleet,target)) return null;
        for (var hostile : fleet.getContainingLocation().getFleets()) {
            if (hostile == fleet || hostile.getAI() == null || hostile.isStationMode() || hostile.getBattle() != null
                    || hostile.getFaction() == null || hostile.getFaction().isPlayerFaction() || !hostile.isHostileTo(fleet)
                    || Misc.isInsignificant(hostile) || fleet.getVisibilityLevelTo(hostile) == SectorEntityToken.VisibilityLevel.NONE
                    || hostile.getFleetData().getMembersListCopy().isEmpty() || Misc.getDistance(fleet,hostile) > 1500) continue;
            if (hostile.getAI() instanceof ModularFleetAIAPI ai && ai.getTacticalModule() != null
                    && (ai.getTacticalModule().isFleeing() || ai.getTacticalModule().isMaintainingContact() || ai.getTacticalModule().isStandingDown())) continue;
            return null;
        }
        return target;
    }

    List<CareerBoard.Card> cards(String actor) {
        if (actor.equals(host) || sector != Global.getSector() || sector.getEconomy() == null || Global.getSettings() == null) return List.of();
        var proof = visits.get(actor);
        var cards = new ArrayList<CareerBoard.Card>();
        boolean constructing = false;
        for (var value : orders.values()) {
            var order = Order.read(value);
            if (!actor.equals(order.owner())) continue;
            if ("BUILT".equals(order.phase())) {
                var linked = nativeStation(order);
                if (linked != null) {
                    var choices = new ArrayList<CareerBoard.Choice>();
                    if (verifiedDock(actor,order,linked)) choices.add(new CareerBoard.Choice("dismantle","拆除并取回仓库和可回收材料"));
                    choices.add(new CareerBoard.Choice("scuttle","自毁并放弃仓库及设备"));
                    cards.add(CareerBoard.Card.of(PREFIX+"active."+order.id(),8,linked.getMarket().getName(),"个人前哨站",
                            actor,order.station(),"已建造",order.saved(),choices));
                }
            }
            if (List.of("DISMANTLE","SCUTTLE","DISPOSAL_REVIEW").contains(order.phase())) {
                cards.add(CareerBoard.Card.of(PREFIX+"removal."+order.id(),8,"前哨站处置",order.station(),actor,order.station(),
                        "DISPOSAL_REVIEW".equals(order.phase()) ? "仓库和设备回执待核" : "等待本人确认处置回执",order.saved(),
                        "DISPOSAL_REVIEW".equals(order.phase())?List.of(new CareerBoard.Choice("recheck","复核原仓库及设备交接")):List.of()));
            }
            if (List.of("PAY","REFUND","CREATE","REVIEW","CONSTRUCTION_CLOSED").contains(order.phase())) {
                constructing |= !"CONSTRUCTION_CLOSED".equals(order.phase());
                var actions=new ArrayList<CareerBoard.Choice>();
                if (List.of("REVIEW","CONSTRUCTION_CLOSED").contains(order.phase()))
                    actions.add(new CareerBoard.Choice("recheck","复核本人的原料和原站"));
                if ("REVIEW".equals(order.phase()) && !order.station().isEmpty())
                    actions.add(new CareerBoard.Choice("archive","保留原账，继续在其他地点施工"));
                cards.add(CareerBoard.Card.of(PREFIX + "progress." + order.id(),8,"个人前哨施工",order.site(),actor,order.site(),
                        progressLabel(order.phase()),order.saved(),actions));
            }
        }
        if (constructing || proof == null || proof.site().isEmpty() || System.nanoTime() - proof.time() > 5_000_000_000L
                || site(actor,proof.site()) == null || orders.values().stream().map(Order::read)
                .anyMatch(order->actor.equals(order.owner()) && proof.site().equals(order.site()) && "CONSTRUCTION_CLOSED".equals(order.phase()))) return cards;
        var quote = Quote.nativePrice();
        if (!quote.valid()) return cards;
        cards.add(CareerBoard.Card.of(PREFIX + "build." + CareerBoard.hash(proof.site()),8,"建造个人前哨站",
                "金属 " + quote.materials().get(0) + "、重型机械 " + quote.materials().get(1) + "、补给 " + quote.materials().get(2)
                        + "、伽马核心 " + quote.materials().get(3) + "。需舰上有 " + quote.crew() + " 名可用船员。",
                actor,proof.site(),"等待本人确认",json(List.of(quote.crew(),quote.materials())),
                List.of(new CareerBoard.Choice("build","确认使用本人的物资建造"))));
        return cards;
    }

    private static String progressLabel(String phase) {
        return switch (phase) {
            case "PAY" -> "等待原建造点材料回执";
            case "REFUND" -> "正在退回已扣材料";
            case "CREATE" -> "正在核对原生前哨站";
            default -> "原生建造记录待核";
        };
    }

    String execute(String actor,CareerBoard.Card card,String choice) {
        if (!cards(actor).contains(card) || card.choices().stream().noneMatch(button -> choice.equals(button.id())))
            return "前哨站、材料或现场状态已变化";
        if ("recheck".equals(choice) || "archive".equals(choice)) {
            String id=card.id().substring(card.id().lastIndexOf('.')+1);
            return recover(Order.read(orders.get(id)),choice);
        }
        if (card.id().startsWith(PREFIX+"active.")) {
            var order = Order.read(orders.get(card.id().substring((PREFIX+"active.").length())));
            save(order.at("dismantle".equals(choice) ? "DISMANTLE" : "SCUTTLE",order.station()));
            return "已登记本人对前哨站的处置";
        }
        if (!"build".equals(choice)) return "前哨站请求已变化";
        var order = new Order(UUID.randomUUID().toString(),actor,card.target(),Quote.nativePrice(),"PAY", "");
        save(order);
        return "已登记个人前哨施工";
    }

    private String recover(Order order,String choice) {
        if ("archive".equals(choice)) {
            save(order.at("CONSTRUCTION_CLOSED",order.station()));
            return "原施工凭据已留存，可另选地点";
        }
        if ("DISPOSAL_REVIEW".equals(order.phase())) {
            var removal=disposal(order,true);
            var scuttle=disposal(order,false);
            if (!transfers.isQueued(removal.id())) return "暂缺原站处置编号";
            boolean dismantle=transfers.canQueue(removal);
            var effect=dismantle?removal:scuttle;
            if (!transfers.canQueue(effect)) return "暂缺原仓设备回执";
            transfers.recheck(effect);
            save(order.at(dismantle?"DISMANTLE":"SCUTTLE",order.station()));
        } else if (!order.station().isEmpty()) {
            var station=nativeStation(order);
            if (station==null) return "等待原站实体、归属或建造结果";
            CoopColonyProvenance.record(station.getMarket(),order.owner());
            save(order.at("BUILT",order.station()));
        } else {
            var debits=order.debits();
            boolean returning=debits.stream().filter(effect->MATERIAL.equals(effect.kind()))
                    .anyMatch(effect->transfers.isQueued(materialRefund(order,effect).id()));
            for (var effect:debits) {
                transfers.recheck(effect);
                if (MATERIAL.equals(effect.kind())) transfers.recheck(materialRefund(order,effect));
            }
            save(order.at(returning?"REFUND":"PAY",""));
        }
        return "已提交原前哨和本人材料回执复核";
    }

    void advance() {
        if (sector != Global.getSector() || sector.getClock() == null || sector.getEconomy() == null) return;
        for (var value : List.copyOf(orders.values())) {
            var order = Order.read(value);
            if ("DISMANTLE".equals(order.phase()) || "SCUTTLE".equals(order.phase())) {
                settleDisposal(order);
                continue;
            }
            if ("CREATE".equals(order.phase())) {
                var station = nativeStation(order);
                if (station!=null) CoopColonyProvenance.record(station.getMarket(),order.owner());
                save(order.at(station == null ? "REVIEW" : "BUILT",order.station()));
                continue;
            }
            if (!List.of("PAY","REFUND").contains(order.phase())) continue;
            var debits = order.debits();
            var fleet = CoopGuestMirrorHandle.current(order.owner());
            if ("PAY".equals(order.phase()) && (fleet == null || !fleet.isAlive())
                    && viableSite(CoopWorldIdentityRegistry.resolveEntity(sector,order.site()))) continue;
            var target = site(order.owner(),order.site());
            if ("PAY".equals(order.phase())) {
                if (target == null && debits.stream().noneMatch(effect -> transfers.isQueued(effect.id()))) {
                    save(order.at("CLOSED",""));
                    continue;
                }
                debits.forEach(transfers::queue);
            }
            if (debits.stream().anyMatch(effect -> "PENDING".equals(transfers.status(effect.id())))) continue;
            if (debits.stream().anyMatch(effect -> "REVIEW".equals(transfers.status(effect.id())))) {
                save(order.at("REVIEW",""));
                continue;
            }
            if ("REFUND".equals(order.phase()) || target == null || debits.stream().anyMatch(effect -> "REFUSED".equals(transfers.status(effect.id())))) {
                refund(order,debits);
                continue;
            }
            var linked = new NexLinkedOutpostIntel(order.id(),order.owner(),false);
            String expected = "nex_outpost_" + (linked.getLifetimeOutpostCount() + 1);
            if (sector.getEntityById(expected) != null || sector.getEconomy().getMarket(expected) != null) {
                refund(order,debits);
                continue;
            }
            save(order.at("CREATE",expected));
            var outpost = linked.createOutpost(fleet,target);
            if (outpost == null || !expected.equals(outpost.getId()) || NexLinkedOutpostIntel.at(outpost) != linked) {
                save(order.at("REVIEW",expected));
                continue;
            }
            CoopColonyProvenance.record(linked.getMarket(),order.owner());
            save(order.at("BUILT",expected));
        }
    }

    private void save(Order order) { orders.put(order.id(),order.saved()); }
    private void refund(Order order,List<CareerTransfers.Effect> debits) {
        save(order.at("REFUND",""));
        var refunds = debits.stream().filter(effect -> MATERIAL.equals(effect.kind()) && "APPLIED".equals(transfers.status(effect.id())))
                .map(effect -> materialRefund(order,effect)).toList();
        refunds.forEach(transfers::queue);
        if (refunds.stream().allMatch(effect -> "APPLIED".equals(transfers.status(effect.id())))) save(order.at("CLOSED",""));
        else if (refunds.stream().anyMatch(effect->java.util.Set.of("REFUSED","REVIEW").contains(transfers.status(effect.id()))))
            save(order.at("REVIEW",""));
    }

    private static CareerTransfers.Effect materialRefund(Order order,CareerTransfers.Effect effect) {
        return new CareerTransfers.Effect(effect.id()+".refund",order.owner(),MATERIAL,effect.item(),effect.payload(),-effect.quantity());
    }

    private NexLinkedOutpostIntel nativeStation(Order order) {
        var linked = NexLinkedOutpostIntel.at(sector.getEntityById(order.station()));
        return linked != null && !linked.replica() && order.id().equals(linked.order()) && order.owner().equals(linked.owner()) && linked.isAlive()
                && sector.getEconomy().getMarket(order.station()) == linked.getMarket() ? linked : null;
    }

    private boolean verifiedDock(String actor,Order order,NexLinkedOutpostIntel station) {
        Proof proof = visits.get(actor);
        return proof != null && order.id().equals(proof.station()) && System.nanoTime() - proof.time() <= 5_000_000_000L
                && NativeCareerMissions.near(CoopGuestMirrorHandle.current(actor),station.getMarket().getPrimaryEntity());
    }

    private void settleDisposal(Order order) {
        var linked = nativeStation(order);
        boolean dismantle = "DISMANTLE".equals(order.phase());
        // The operation number lets a refused dock attempt be retried without reviving a paid receipt.
        var counters = CareerBoard.table(sector.getPersistentData(),"outpostDisposalAttempts");
        int attempt = Integer.parseInt(counters.getOrDefault(order.id(),"0"));
        var effect = disposal(order,dismantle);
        if (!transfers.isQueued(effect.id()) && (linked == null || dismantle && !verifiedDock(order.owner(),order,linked))) {
            save(order.at("BUILT",order.station()));
            return;
        }
        transfers.queue(effect);
        switch (transfers.status(effect.id())) {
            case "APPLIED" -> {
                if (linked != null) linked.dismantleOutpost();
                save(order.at("DISPOSED",order.station()));
            }
            case "REFUSED" -> {
                counters.put(order.id(),Integer.toString(attempt+1));
                save(order.at("BUILT",order.station()));
            }
            case "REVIEW" -> save(order.at("DISPOSAL_REVIEW",order.station()));
        }
    }

    private CareerTransfers.Effect disposal(Order order,boolean dismantle) {
        String attempt=CareerBoard.table(sector.getPersistentData(),"outpostDisposalAttempts").getOrDefault(order.id(),"0");
        return new CareerTransfers.Effect("outpost."+order.id()+".dispose."+attempt,order.owner(),DISPOSAL,order.id(),
                dismantle ? json(order.quote().materials()) : "",1);
    }

    Map<String,Object> snapshot(String actor) {
        if (sector.getEconomy() == null) return Map.of();
        var own = orders.values().stream().map(Order::read).filter(order -> actor.equals(order.owner())
                && List.of("BUILT","DISMANTLE","SCUTTLE","DISPOSED").contains(order.phase())).toList();
        if (own.isEmpty()) return Map.of();
        int start = Math.floorMod(page.getOrDefault(actor,0),own.size());
        var stations = new ArrayList<List<?>>();
        var lost = new ArrayList<String>();
        var lostProof = CareerBoard.table(sector.getPersistentData(),"nexPersonalOutpostsEnded");
        for (int i=0;i<Math.min(PAGE_SIZE,own.size());i++) {
            var order = own.get((start + i) % own.size());
            var station = "DISPOSED".equals(order.phase()) ? null : nativeStation(order);
            if (station == null && ("DISPOSED".equals(order.phase()) || order.owner().equals(lostProof.get(order.id())))) lost.add(order.id());
            else if (station != null) {
                var row = station.snapshot();
                if (!row.isEmpty()) stations.add(row);
            }
        }
        page.put(actor,start + PAGE_SIZE);
        return Map.of("stations",stations,"lost",lost);
    }

    static void mirror(SectorAPI sector,String actor,Map<String,Object> body) {
        if (sector.getEconomy() == null || sector.getListenerManager() == null || sector.getIntelManager() == null || sector.getClock() == null
                || !(body.get("stations") instanceof List<?> stations) || stations.size() > PAGE_SIZE) return;
        for (var item : stations) if (item instanceof List<?> row) NexLinkedOutpostIntel.mirror(sector,actor,row);
        if (!(body.get("lost") instanceof List<?> lost) || lost.size() > PAGE_SIZE) return;
        for (var item : lost) {
            if (!(item instanceof String id) || !orderId(id)) continue;
            CareerBoard.table(sector.getPersistentData(),"nexOutpostReplicaRetired").put(id,actor);
            var station = NexLinkedOutpostIntel.at(sector.getEntityById(NexLinkedOutpostIntel.replicaId(id)));
            if (station != null && station.replica() && actor.equals(station.owner()) && station.isAlive()) station.dismantleOutpost();
        }
    }

    static boolean validMaterial(String id,String item,String payload,int quantity) {
        String[] parts = id.split("\\.");
        if (parts.length < 4 || parts.length > 5 || !"outpost".equals(parts[0]) || !orderId(parts[1]) || !"mat".equals(parts[2])
                || !parts[3].matches("[0-3]") || !SUPPLIES.get(Integer.parseInt(parts[3])).equals(item)) return false;
        try {
            var row = (List<?>) CoopJson.parse(payload);
            return row.size() == 3 && row.get(0) instanceof String site && !site.isBlank() && site.length() <= 160
                    && row.get(1) instanceof Number crew && crew.intValue() >= 0 && crew.intValue() <= 1_000_000
                    && row.get(2) instanceof Number amount && amount.intValue() > 0 && amount.intValue() <= 1_000_000
                    && (parts.length == 4 && quantity == -amount.intValue() || parts.length == 5 && "refund".equals(parts[4]) && quantity == amount.intValue());
        } catch (RuntimeException invalid) { return false; }
    }

    static boolean validUpkeep(String id,String item,String payload,int amount) {
        var parts = id.split("\\.");
        return parts.length == 4 && "outpost".equals(parts[0]) && orderId(parts[1]) && "upkeep".equals(parts[2])
                && parts[3].matches("[1-9][0-9]{0,7}-(?:[1-9]|1[0-2])-[0-9]{1,3}") && item.isEmpty() && payload.isEmpty() && amount > 0;
    }

    static boolean validCrewProof(String id,String site,String payload,int amount) {
        var parts = id.split("\\.");
        return parts.length == 3 && "outpost".equals(parts[0]) && orderId(parts[1]) && "crew".equals(parts[2])
                && !site.isBlank() && site.length() <= 160 && amount == 1 && payload.matches("[0-9]{1,7}") && Integer.parseInt(payload) <= 1_000_000;
    }

    static boolean validDisposal(String id,String order,String payload,int amount) {
        if (!orderId(order) || !id.matches("outpost\\."+order+"\\.dispose\\.[0-9]{1,8}") || amount != 1) return false;
        if (payload.isEmpty()) return true;
        try {
            return CoopJson.parse(payload) instanceof List<?> costs && costs.size() == SUPPLIES.size()
                    && costs.stream().allMatch(cost -> cost instanceof Number count && count.intValue() >= 0 && count.intValue() <= 1_000_000);
        } catch (RuntimeException malformed) { return false; }
    }

    static String dispose(CareerTransfers.Effect effect,String hash,CampaignFleetAPI fleet,Map<String,String> receipts) {
        var previous = receipts.get(effect.id());
        if (previous != null) return hash.equals(previous) ? "APPLIED" : "REVIEW";
        var sector = Global.getSector();
        if (!NexInvasionReceipts.enabled(sector) || fleet == null || sector.getPlayerFleet() != fleet || fleet.getCargo() == null) return "WAIT";
        var entity = sector.getEntityById(NexLinkedOutpostIntel.replicaId(effect.item()));
        var linked = NexLinkedOutpostIntel.at(entity);
        if (linked != null && (!linked.replica() || !effect.player().equals(linked.owner()))) return "REFUSED";
        if (!effect.payload().isEmpty()) {
            var ui = sector.getCampaignUI();
            var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
            if (linked == null || !linked.isAlive()) return "WAIT";
            if (dialog == null || entity != dialog.getInteractionTarget() || !NativeCareerMissions.near(fleet,entity)) return "REFUSED";
            var storage = linked.getMarket().getSubmarket(com.fs.starfarer.api.impl.campaign.ids.Submarkets.SUBMARKET_STORAGE);
            if (storage == null || storage.getCargo() == null) return "REFUSED";
            var salvage = storage.getCargo().createCopy();
            var quantities = (List<?>) CoopJson.parse(effect.payload());
            for (int i=0;i<SUPPLIES.size();i++) {
                int count = ((Number) quantities.get(i)).intValue();
                if (i != SUPPLIES.size()-1) count /= 2;
                if (count > 0) salvage.addCommodity(SUPPLIES.get(i),count);
            }
            receipts.put(effect.id(),"APPLYING");
            fleet.getCargo().addAll(salvage,true);
            storage.getCargo().clear();
        } else receipts.put(effect.id(),"APPLYING");
        CareerBoard.table(sector.getPersistentData(),"nexOutpostReplicaRetired").put(effect.item(),effect.player());
        if (linked != null && linked.isAlive()) linked.dismantleOutpost();
        receipts.put(effect.id(),hash);
        return "APPLIED";
    }

    static String payMaterial(CareerTransfers ledger,CareerTransfers.Effect effect,CampaignFleetAPI fleet) {
        var sector = Global.getSector();
        if (!NexInvasionReceipts.enabled(sector) || fleet == null || sector.getPlayerFleet() != fleet) return "WAIT";
        String local = effect.id()+".local";
        if (effect.quantity() < 0 && !ledger.hasLocalReceipt(local)) {
            var row = (List<?>) CoopJson.parse(effect.payload());
            if (!readyToBuild(sector,fleet,(String)row.get(0),((Number)row.get(1)).intValue()))
                return "REFUSED";
        }
        return ledger.apply(effect.player(),new CareerTransfers.Effect(local,effect.player(),"COMMODITY",effect.item(),"",effect.quantity()),fleet);
    }

    static String proveCrew(CareerTransfers.Effect effect,String hash,CampaignFleetAPI fleet,Map<String,String> receipts) {
        var existing = receipts.get(effect.id());
        if (existing != null) return hash.equals(existing) ? "APPLIED" : "REVIEW";
        var sector = Global.getSector();
        if (!NexInvasionReceipts.enabled(sector) || fleet == null || sector.getPlayerFleet() != fleet) return "WAIT";
        if (!readyToBuild(sector,fleet,effect.item(),Integer.parseInt(effect.payload()))) return "REFUSED";
        receipts.put(effect.id(),hash);
        return "APPLIED";
    }

    private static boolean readyToBuild(SectorAPI sector,CampaignFleetAPI fleet,String site,int crew) {
        var ui = sector.getCampaignUI();
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        return nativeBuild(dialog) && site.equals(CoopWorldIdentityRegistry.entityKey(dialog.getInteractionTarget()))
                && fleet.getCargo() != null && CrewReplacerUtils.getAvailableCommodity(fleet,Commodities.CREW,"salvage_crew") >= crew;
    }

    static String upkeep(CareerTransfers.Effect effect,String hash,Map<String,String> receipts) {
        var previous = receipts.get(effect.id());
        if (previous != null) return hash.equals(previous) ? "APPLIED" : "REVIEW";
        if (!NexInvasionReceipts.enabled(Global.getSector()) || !NexLinkedOutpostIntel.chargeReport(effect.id(),effect.quantity())) return "WAIT";
        receipts.put(effect.id(),hash);
        return "APPLIED";
    }
}
