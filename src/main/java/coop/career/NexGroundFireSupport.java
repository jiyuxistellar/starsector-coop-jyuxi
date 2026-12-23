package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;

import static coop.compat.CoopNexPublicAccess.invoke;

/** Resolves native ground abilities for the commander of the guest-owned, deployed unit. */
final class NexGroundFireSupport {
    private static final String PLUGINS = "exerelin.campaign.intel.groundbattle.plugins.";
    private enum Mode {
        FIRE("fireSupport", "FireSupportAbilityPlugin", "轨道火力支援", "燃料"),
        EW("electronicwarfare", "EWAbilityPlugin", "电子战", "补给"),
        IGNIS("ignisPluvia", "IgnisPluviaAbilityPlugin", "火雨天降", "舰船整备度"),
        INSPIRE("inspire", "InspireAbilityPlugin", "激励演说", "故事点");

        final String id, type, label, cost;
        Mode(String id, String type, String label, String cost) {
            this.id = id; this.type = PLUGINS + type; this.label = label; this.cost = cost;
        }
    }
    private static final String CHOICE = "ORBITAL.";
    private final CareerTransfers transfers;
    private final Access access;
    private final Map<String, String> journal, reviewPhases, completedNative;
    static final String RECEIPT = NexGroundDeployment.CARD_PREFIX + "support.";
    private final Map<String,String> sieges, siegeRounds;
    private final Map<String,com.fs.starfarer.api.campaign.econ.MarketAPI> siegeMarkets=new java.util.HashMap<>();
    private static final String SIEGE_ON="ORBITAL.SIEGE_ON", SIEGE_OFF="ORBITAL.SIEGE_OFF";
    static final String BATTLE_KEY = "orbit.";
    static final String KEEP_SIEGE_RUNNING = "$nex_gbNoAttackerDefeat";

    record Position(IntelInfoPlugin battle, Object unit, CampaignFleetAPI fleet, boolean attacker, String battleId) {}

    @FunctionalInterface
    interface Access {
        Position position(String actor, String deployment) throws ReflectiveOperationException;
    }

    private record Target(String industry, String name, int turn, int price, String fleet, Mode mode,
                          Object ability, Object side, Object site, PersonAPI commander) {
        String revision() {
            String old = CareerBoard.hash(CoopNexCommandLedger.json(List.of(industry, turn, price, fleet)));
            return mode == Mode.FIRE ? old : CareerBoard.hash(mode.id + "|" + old);
        }
    }

    private record Request(String id, String actor, String deployment, String industry, String revision, int price, Mode mode, String state) {
        static Request read(String raw) {
            var m = CoopJson.parseObject(raw);
            return new Request((String) m.get("id"), (String) m.get("actor"), (String) m.get("deployment"),
                    (String) m.get("industry"), (String) m.get("revision"),
                    Math.toIntExact(((Number) m.get("fuel")).longValue()), Mode.valueOf((String)m.getOrDefault("mode", "FIRE")), (String) m.get("state"));
        }

        Request as(String next) { return new Request(id, actor, deployment, industry, revision, price, mode, next); }

        String write() {
            return CoopNexCommandLedger.json(Map.of("id", id, "actor", actor, "deployment", deployment,
                    "industry", industry, "revision", revision, "fuel", price, "mode", mode.name(), "state", state));
        }
    }

    NexGroundFireSupport(SectorAPI sector, CareerTransfers transfers, Access access) {
        this.transfers = transfers;
        this.access = access;
        journal = CareerBoard.table(sector.getPersistentData(), "nexGroundFireSupport");
        reviewPhases = CareerBoard.table(sector.getPersistentData(), "nexGroundFireSupportReview");
        completedNative = CareerBoard.table(sector.getPersistentData(), "nexGroundFireSupportNativeCompletions");
        sieges=CareerBoard.table(sector.getPersistentData(),"nexPersonalSieges");
        siegeRounds=CareerBoard.table(sector.getPersistentData(),"nexPersonalSiegeRounds");
    }

    List<CareerBoard.Card> cards(String actor) {
        var cards = new ArrayList<CareerBoard.Card>();
        var recent = new ArrayList<>(rows());
        java.util.Collections.reverse(recent);
        for (var row : recent) {
            if (!actor.equals(row.actor())) continue;
            String state = switch (row.state()) {
                case "PAYING" -> "等待扣除" + row.mode().cost;
                case "ACTIVE" -> "原生行动已执行";
                case "REVERSING" -> "等待退还" + row.mode().cost;
                case "CANCELLED" -> "行动已取消";
                default -> "行动待核对";
            };
            var choices = "REVIEW".equals(row.state())
                    ? List.of(new CareerBoard.Choice("RECHECK", "复核本人的原支援和费用")) : List.<CareerBoard.Choice>of();
            cards.add(CareerBoard.Card.of(RECEIPT + row.id(), 10,
                    row.mode().label + (row.mode() == Mode.FIRE ? " · " + row.industry() : ""), row.mode().cost + " " + priceLabel(row.mode(),row.price()), actor, row.industry(),
                    state, row.revision() + "|" + row.state(), choices));
        }
        return cards;
    }

    String recheck(String actor, CareerBoard.Card card, String action) {
        if (!"RECHECK".equals(action) || !cards(actor).contains(card)) return "支援回执已变化";
        var request = Request.read(journal.get(card.id().substring(RECEIPT.length())));
        if (readNativeCompletion(request)) return "已核验原支援的原生结算";
        var phase = reviewPhases.get(request.id());
        var debit = request.price()>0 ? effect(request,false) : null;
        var refund = request.price()>0 ? effect(request,true) : null;
        if (refund!=null && transfers.isQueued(refund.id())) phase="REVERSING";
        if (phase==null && debit!=null && Set.of("REVIEW","REFUSED").contains(transfers.status(debit.id()))) phase="PAYING";
        if (!Set.of("PAYING","REVERSING").contains(java.util.Objects.toString(phase,"")))
            return "缺少原生支援的执行结果，当前保留原费用和支援凭据";
        if (debit!=null) {
            transfers.recheck(debit);
            transfers.recheck(refund);
        }
        save(request.as(phase));
        return "已提交原支援的费用回执复核";
    }

    List<CareerBoard.Choice> choices(String actor, String deployment) throws ReflectiveOperationException {
        List<CareerBoard.Choice> choices = new ArrayList<>(siegeControls(actor, deployment, access.position(actor, deployment)));
        if (pending(actor, deployment)) return choices;
        for (var target : targets(actor, deployment)) {
            choices.add(new CareerBoard.Choice(CHOICE + target.revision(),
                    target.mode().label + " · " + target.name() + " · " + target.mode().cost + " " + priceLabel(target.mode(),target.price())));
        }
        return choices;
    }

    List<CareerBoard.Choice> siegeControls(String actor, String key, Position position) throws ReflectiveOperationException {
        if (key.equals(sieges.get(actor))) return List.of(new CareerBoard.Choice(SIEGE_OFF, "关闭本人围攻轰炸模式"));
        if (siegeSite(position) == null || !fuelReady(actor, position)) return List.of();
        return List.of(new CareerBoard.Choice(SIEGE_ON, "开启本人围攻轰炸模式，每回合按本人燃料结算"));
    }

    void retainOrbitalBattles(Set<String> retained) {
        for (String key : sieges.values()) if (key.startsWith(BATTLE_KEY)) retained.add(key.substring(BATTLE_KEY.length()));
        for (var row : rows()) if (!terminal(row) && !"REVIEW".equals(row.state()) && row.deployment().startsWith(BATTLE_KEY))
            retained.add(row.deployment().substring(BATTLE_KEY.length()));
    }

    private static String priceLabel(Mode mode,int amount) {
        return mode == Mode.IGNIS ? (amount * 100f / NexShipReadiness.SCALE) + "%" : Integer.toString(amount);
    }

    static boolean owns(String action) { return action.startsWith(CHOICE); }

    String request(String actor, String deployment, String action) throws ReflectiveOperationException {
        if(SIEGE_OFF.equals(action) && deployment.equals(sieges.get(actor))){stopSiege(actor);return "已关闭本人围攻轰炸模式";}
        if(SIEGE_ON.equals(action)){
            Position position = access.position(actor, deployment);
            if (siegeSite(position) == null || !fuelReady(actor, position)) return "参战方、燃料或轨道支援范围已变化";
            stopSiege(actor);sieges.put(actor,deployment);return "已开启本人围攻轰炸模式";
        }
        if (pending(actor, deployment)) return "已有本人支援等待结算";
        var target = targets(actor, deployment).stream().filter(t -> action.equals(CHOICE + t.revision())).findFirst().orElse(null);
        if (target == null) return "支援目标、舰队或费用已变化";
        var request = new Request(UUID.randomUUID().toString(), actor, deployment, target.industry(),
                target.revision(), target.price(), target.mode(), "PAYING");
        save(request);
        return "等待本人" + target.mode().cost + "扣除回执";
    }

    void advance() {
        for(var entry : new java.util.LinkedHashMap<>(sieges).entrySet()) {
            try { advanceSiege(entry.getKey(),entry.getValue()); }
            catch(ReflectiveOperationException | RuntimeException | LinkageError error) {
                stopSiege(entry.getKey());CoopLog.warn(getClass(),"Guest siege suspended",error);
            }
        }
        for (var request : rows()) {
            try {
                if ("PAYING".equals(request.state())) payAndFire(request);
                else if ("REVERSING".equals(request.state())) reverse(request);
                else if ("APPLYING".equals(request.state()) && !readNativeCompletion(request)) review(request);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                CoopLog.warn(getClass(), "Nex ground fire support requires review: " + request.id(), ex);
                var latest = Request.read(journal.get(request.id()));
                if ("PAYING".equals(latest.state())) save(latest.as("REVERSING"));
                else review(latest);
            }
        }
    }

    private static boolean terminal(Request row) {
        return "ACTIVE".equals(row.state()) || "CANCELLED".equals(row.state());
    }

    private com.fs.starfarer.api.campaign.econ.MarketAPI siegeSite(Position p) throws ReflectiveOperationException {
        if(p==null || p.fleet()==null || p.fleet().getBattle()!=null || !p.attacker())return null;
        Object fire = orbitalAbility(p);
        if(fire==null) return null;
        int cost=((Number)invoke(fire,"getFuelCost",p.fleet())).intValue();
        if(cost<0 || p.fleet().getCargo().getMaxFuel()<cost)return null;
        return (com.fs.starfarer.api.campaign.econ.MarketAPI)invoke(p.battle(),"getMarket");
    }
    private void stopSiege(String actor) {
        sieges.remove(actor);
        var market=siegeMarkets.remove(actor);
        if(market!=null)com.fs.starfarer.api.util.Misc.setFlagWithReason(market.getMemoryWithoutUpdate(),
                KEEP_SIEGE_RUNNING,"coop.siege."+actor,false,-1f);
    }
    private void advanceSiege(String actor,String deployment) throws ReflectiveOperationException {
        Position p=access.position(actor,deployment);
        var market=siegeSite(p);
        if(market==null){stopSiege(actor);return;}
        if (!fuelReady(actor, p)) { stopSiege(actor); return; }
        siegeMarkets.put(actor,market);
        com.fs.starfarer.api.util.Misc.setFlagWithReason(market.getMemoryWithoutUpdate(),
                KEEP_SIEGE_RUNNING,"coop.siege."+actor,true,0.3f);
        int turn=NexGroundDeployment.turn(p.battle());
        String roundKey = CareerBoard.hash(actor + "|" + p.battleId());
        String round = Integer.toString(turn);
        if(round.equals(siegeRounds.get(roundKey)) || (deployment + "." + turn).equals(siegeRounds.get(actor))
                || pending(actor,deployment))return;
        var helper=Class.forName("coop.career.NexSiegeTarget",false,getClass().getClassLoader());
        String target=(String)helper.getDeclaredMethod("industry",com.fs.starfarer.api.campaign.comm.IntelInfoPlugin.class,
                CampaignFleetAPI.class).invoke(null,p.battle(),p.fleet());
        if(target==null)return;
        for(var t:targets(actor,deployment))if(t.mode()==Mode.FIRE && target.equals(t.industry())){
            var order=new Request(java.util.UUID.randomUUID().toString(),actor,deployment,target,t.revision(),t.price(),Mode.FIRE,"PAYING");
            save(order);siegeRounds.put(roundKey,round);break;
        }
    }

    private boolean fuelReady(String actor, Position position) throws ReflectiveOperationException {
        var snapshot = coop.save.CoopGuestSnapshotStore.latest(actor);
        if (snapshot == null) return false;
        Object fire = orbitalAbility(position);
        if (fire == null) return false;
        double fuel = snapshot.getCargo().stream().filter(c -> "RESOURCES".equals(c.getType()) && Commodities.FUEL.equals(c.getId()))
                .mapToDouble(coop.save.CoopGuestSnapshot.CargoStack::getQuantity).sum();
        return fuel >= ((Number)invoke(fire, "getFuelCost", position.fleet())).intValue();
    }

    private static Object orbitalAbility(Position position) throws ReflectiveOperationException {
        try {
            return invoke(invoke(position.battle(), "getSide", true), "getAbilityById", "fireSupport");
        } catch (NoSuchElementException absent) {
            return null;
        }
    }

    private void payAndFire(Request request) throws ReflectiveOperationException {
        boolean charged = request.mode() == Mode.IGNIS && "APPLIED".equals(transfers.status(effect(request,false).id()));
        var target = targets(request.actor(), request.deployment(),charged ? request.industry() : "").stream()
                .filter(t -> request.revision().equals(t.revision())).findFirst().orElse(null);
        if (target == null) {
            save(request.as("REVERSING"));
            return;
        }
        if (request.price() > 0) {
            var debit = effect(request, false);
            transfers.queue(debit);
            String status = transfers.status(debit.id());
            if ("PENDING".equals(status)) return;
            if (!"APPLIED".equals(status)) {
                if ("REFUSED".equals(status)) save(request.as("CANCELLED"));
                else review(request);
                return;
            }
        }
        save(request.as("APPLYING"));
        int priorCooldown = ((Number) invoke(target.side(), "getGlobalAbilityCooldown")).intValue();
        if (target.mode() == Mode.FIRE) invoke(target.ability(), "setTarget", target.site());
        if (target.mode() == Mode.IGNIS) {
            // The native plugin spends CR on this field. The owner has already paid it on the real ship.
            var selected = (com.fs.starfarer.api.fleet.FleetMemberAPI)target.site();
            var detached = com.fs.starfarer.api.Global.getFactory().createFleetMember(
                    com.fs.starfarer.api.fleet.FleetMemberType.SHIP, selected.getVariant().clone());
            coop.compat.CoopNexPublicAccess.setField(target.ability(),"olympus",detached);
            try { invoke(target.ability(),"activate",null,target.commander()); }
            finally { coop.compat.CoopNexPublicAccess.setField(target.ability(),"olympus",null); }
        } else invoke(target.ability(), "activate", null, target.commander());
        int cooldown = ((Number) invoke(target.side(), "getGlobalAbilityCooldown")).intValue();
        if (cooldown <= priorCooldown) throw new IllegalStateException("native fire support was not confirmed");
        completedNative.put(request.id(), CareerBoard.hash(request.as("APPLYING").write()));
        readNativeCompletion(request);
    }

    private boolean readNativeCompletion(Request request) {
        if (!CareerBoard.hash(request.as("APPLYING").write()).equals(completedNative.get(request.id()))) return false;
        save(request.as("ACTIVE"));
        completedNative.remove(request.id());
        return true;
    }

    private void reverse(Request request) {
        if (request.price() == 0) {
            save(request.as("CANCELLED"));
            return;
        }
        var debit = effect(request, false);
        if (!transfers.isQueued(debit.id())) {
            save(request.as("CANCELLED"));
            return;
        }
        switch (transfers.status(debit.id())) {
            case "PENDING" -> { return; }
            case "REFUSED" -> save(request.as("CANCELLED"));
            case "APPLIED" -> {
                var refund = effect(request, true);
                transfers.queue(refund);
                String outcome = transfers.status(refund.id());
                if ("APPLIED".equals(outcome)) save(request.as("CANCELLED"));
                else if (!"PENDING".equals(outcome)) review(request);
            }
            default -> review(request);
        }
    }

    private List<Target> targets(String actor, String deployment) throws ReflectiveOperationException {
        return targets(actor,deployment,"");
    }

    private List<Target> targets(String actor,String deployment,String paidShip) throws ReflectiveOperationException {
        Position position = access.position(actor, deployment);
        if (position == null) return List.of();
        CampaignFleetAPI fleet = position.fleet();
        PersonAPI commander = fleet.getCommander();
        if (commander == null || commander.isPlayer() || commander.getFleet() != fleet) return List.of();
        var battle = position.battle();
        var side = invoke(battle, "getSide", position.attacker());
        int turn = NexGroundDeployment.turn(battle);
        List<Target> targets = new ArrayList<>();
        for (var mode : List.of(Mode.INSPIRE, Mode.EW, Mode.IGNIS, Mode.FIRE)) {
            if (position.unit() == null && mode != Mode.FIRE) continue;
            Object ability = null;
            for (Object candidate : NexGroundDeployment.list(invoke(side, "getAbilities"))) {
                if (!candidate.getClass().getName().equals(mode.type) || !mode.id.equals(invoke(candidate, "getId"))) continue;
                if (ability != null) { ability = null; break; }
                ability = candidate;
            }
            boolean paidIgnis = mode == Mode.IGNIS && !paidShip.isEmpty();
            // Paid CR can drop the original Olympus below the native combat-ready filter.
            // Check the rest of the native gate and explicitly revalidate the real fleet.
            if (ability == null || invoke(ability,"getDisabledReason",paidIgnis ? null : commander)!=null) continue;
            if (paidIgnis && !Boolean.TRUE.equals(invoke(battle,"fleetCanSupport",fleet,position.attacker()))) continue;
            if (mode == Mode.IGNIS) {
                int cost=Math.round(((Number)coop.compat.CoopNexPublicAccess.staticField(ability.getClass(),"CR_TO_FIRE")).floatValue()*NexShipReadiness.SCALE);
                if (cost<=0 || cost>NexShipReadiness.SCALE) continue;
                var hulls = paidIgnis ? fleet.getFleetData().getMembersListCopy().stream()
                        .filter(ship -> paidShip.equals(ship.getId())).toList()
                        : NexGroundDeployment.list(invoke(ability,"getOlympi",fleet));
                if (paidIgnis && hulls.size()!=1) continue;
                for (Object value : hulls) {
                    if (!(value instanceof com.fs.starfarer.api.fleet.FleetMemberAPI ship) || ship.getId()==null
                            || paidIgnis && !Boolean.TRUE.equals(invoke(ability,"isOlympus",ship))
                            || !Boolean.TRUE.equals(invoke(ability,"isValidOlympusConfig",ship))
                            || !paidIgnis && !Boolean.TRUE.equals(invoke(ability,"haveEnoughCR",ship))) continue;
                    targets.add(new Target(ship.getId(),ship.getShipName(),turn,cost,fleet.getId(),mode,ability,side,ship,commander));
                }
                continue;
            }
            int price = switch (mode) {
                case FIRE -> ((Number) invoke(ability, "getFuelCost", fleet)).intValue();
                case EW -> ((Number) invoke(ability, "getSupplyCost")).intValue();
                case INSPIRE -> 1;
                case IGNIS -> throw new IllegalStateException("Ship-specific cost");
            };
            if (price < 0 || price > 100_000_000) continue;
            if (mode != Mode.FIRE) {
                // Nex normally tests this minimum for the human player; the guest's mirror commander is an NPC.
                if (mode == Mode.INSPIRE && commander.getStats().getLevel() < 5) continue;
                targets.add(new Target(mode.id, "当前地面战", turn, price, fleet.getId(), mode, ability, side, null, commander));
                continue;
            }
            for (Object target : NexGroundDeployment.list(invoke(ability, "getTargetIndustries"))) {
                String industry = NexGroundDeployment.industryId(target);
                if (industry != null && targets.stream().noneMatch(t -> t.mode() == mode && industry.equals(t.industry())))
                    targets.add(new Target(industry, NexGroundDeployment.label(invoke(target, "getName")),
                            turn, price, fleet.getId(), mode, ability, side, target, commander));
            }
        }
        return targets;
    }

    private boolean pending(String actor, String deployment) {
        return rows().stream().anyMatch(row -> row.actor().equals(actor) && row.deployment().equals(deployment)
                && List.of("PAYING", "APPLYING", "REVERSING").contains(row.state()));
    }

    private List<Request> rows() { return journal.values().stream().map(Request::read).toList(); }

    private void review(Request request) {
        reviewPhases.put(request.id(),request.state());
        save(request.as("REVIEW"));
    }

    private void save(Request request) {
        journal.put(request.id(), request.write());
        if (terminal(request)) reviewPhases.remove(request.id());
    }

    private static CareerTransfers.Effect effect(Request request, boolean refund) {
        if (request.mode()==Mode.IGNIS) return new CareerTransfers.Effect("nex-fire."+request.id()+(refund?".refund":".cost"),
                request.actor(),NexShipReadiness.KIND,request.industry(),Mode.IGNIS.id,refund?request.price():-request.price());
        String kind = request.mode() == Mode.INSPIRE ? "STORY" : "COMMODITY";
        String item = switch (request.mode()) {
            case INSPIRE -> "";
            case IGNIS -> throw new IllegalStateException("Ship-specific cost");
            case EW -> Commodities.SUPPLIES;
            case FIRE -> Commodities.FUEL;
        };
        String debit = request.mode() == Mode.FIRE ? ".fuel" : ".cost";
        return new CareerTransfers.Effect("nex-fire." + request.id() + (refund ? ".refund" : debit),
                request.actor(), kind, item, "", refund ? request.price() : -request.price());
    }
}
