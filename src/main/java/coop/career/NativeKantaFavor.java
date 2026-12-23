package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.AFavorForKanta;
import com.fs.starfarer.api.impl.campaign.rulecmd.KantaCMD;
import com.fs.starfarer.api.impl.campaign.rulecmd.KantaCMD.KantaFavorTrigger;
import com.fs.starfarer.api.util.IntervalUtil;
import com.fs.starfarer.api.util.Misc;
import coop.colony.CoopRaidOutcomeSync;
import coop.compat.CoopFleetInteractionDialogWrapper;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopJson;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.function.BiPredicate;

import static coop.compat.CoopNexCommandLedger.json;

/** The court's protection promise and its courier order belong to one captain. */
final class NativeKantaFavor {
    static final String REQUEST = "KANTA_FAVOR_ACTION";
    static final String STATE = "KANTA_FAVOR_STATE";
    static final String DEN = "kantas_den";
    static final String PLEDGE_OPTION = "kpGiftFavor";
    static final String COURIER_OPTION = "coopKantaFavor.";
    private static final String PLEDGES = "coop.career.kantaFavorPledges.v1";
    private static final String GUEST_HAIL = "CoopKantaFavorCourierHail";

    enum Phase {
        WAITING, OFFERED, ACTIVE, COMPLETED, DECLINED, EXPIRED, ABORTED;
        boolean lost() { return this == DECLINED || this == EXPIRED; }
    }

    enum Choice { PLEDGE, OPEN, ACCEPT, DECLINE, LEAVE }

    record Action(String id, Choice choice, String pledge, String courier) {
        Action {
            if (!UUID.fromString(id).toString().equals(id)) throw new IllegalArgumentException("Invalid Kanta request");
            if (!pledge.isEmpty() && !UUID.fromString(pledge).toString().equals(pledge))
                throw new IllegalArgumentException("Invalid Kanta pledge");
            if (choice == Choice.PLEDGE ? !pledge.isEmpty() || !courier.isEmpty() : pledge.isEmpty() || courier.isBlank() || courier.length() > 160)
                throw new IllegalArgumentException("Invalid Kanta action context");
        }
        Map<String, Object> wire() { return Map.of("request", id, "choice", choice.name(), "pledge", pledge, "courier", courier); }
        static Action read(Map<String, Object> row) {
            return new Action((String) row.get("request"), Choice.valueOf((String) row.get("choice")),
                    (String) row.get("pledge"), (String) row.get("courier"));
        }
    }

    record View(String pledge, String owner, Phase phase, String courier, String market, String location, String settledRaid) {
        Map<String, Object> wire() {
            return Map.of("pledge", pledge, "owner", owner, "phase", phase.name(), "courier", courier,
                    "market", market, "location", location, "settledRaid", settledRaid);
        }
        static View read(Map<String, Object> row) {
            return new View((String) row.get("pledge"), (String) row.get("owner"), Phase.valueOf((String) row.get("phase")),
                    (String) row.get("courier"), (String) row.get("market"), (String) row.get("location"), (String) row.get("settledRaid"));
        }
    }

    private NativeKantaFavor() { }

    static boolean available(CampaignFleetAPI fleet) {
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && fleet.getBattle() == null
                && !fleet.isInHyperspaceTransition() && fleet.getContainingLocation() != null && fleet.getLocation() != null;
    }

    private static MarketAPI den(SectorAPI sector) {
        var station = sector.getEntityById(DEN);
        var market = station == null ? null : station.getMarket();
        return market != null && DEN.equals(market.getId()) && Factions.PIRATES.equals(market.getFactionId())
                && market.getPrimaryEntity() == station && market.isInEconomy() && sector.getEconomy().getMarket(DEN) == market ? market : null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Pledge> pledges(SectorAPI sector) {
        return (Map<String, Pledge>) sector.getPersistentData().computeIfAbsent(PLEDGES, key -> new LinkedHashMap<String, Pledge>());
    }

    private static Pledge savedPledge(SectorAPI sector, String owner) {
        if (sector == null || sector.getPersistentData() == null || !(sector.getPersistentData().get(PLEDGES) instanceof Map<?, ?> rows))
            return null;
        return rows.get(owner) instanceof Pledge pledge ? pledge : null;
    }

    static boolean confirmedBombardment(SectorAPI sector, String owner, CoopRaidOutcomeSync.Outcome raid) {
        var pledge = savedPledge(sector, owner);
        if (pledge == null || pledge.mission == null || (pledge.phase() != Phase.ACTIVE && pledge.phase() != Phase.COMPLETED))
            return false;
        var mission = pledge.mission;
        if (raid.outcomeId().equals(mission.confirmedOutcome())) {
            mission.resume();
            return true;
        }
        var market = mission.target();
        var actor = CoopGuestMirrorHandle.current(owner);
        if (pledge.phase() != Phase.ACTIVE || market == null || !market.getId().equals(raid.marketId())
                || sector.getEconomy().getMarket(raid.marketId()) != market || !available(actor)
                || !NativeCareerMissions.near(actor, market.getPrimaryEntity()) || !mission.confirm(raid.outcomeId())) return false;
        mission.resume();
        return true;
    }

    static final class Host {
        private final SectorAPI sector;
        private final CareerTransfers transfers;
        private final BiPredicate<String, String> docked;

        Host(SectorAPI sector, CareerTransfers transfers, BiPredicate<String, String> docked) {
            this.sector = sector;
            this.transfers = transfers;
            this.docked = docked;
        }

        Map<String, Object> act(String owner, Action action) {
            var pledge = savedPledge(sector, owner);
            var savedAction = json(action.wire());
            if (pledge != null && savedAction.equals(pledge.lastAction)) return reply(owner, action);
            var actor = CoopGuestMirrorHandle.current(owner);
            if (action.choice() == Choice.PLEDGE) {
                if (pledge != null) return reply(owner, action);
                var market = den(sector);
                if (market == null || !available(actor) || !docked.test(owner, DEN)
                        || !NativeCareerMissions.near(actor, market.getPrimaryEntity())) return Map.of();
                if (HamatsuKantaProtection.granted(sector, owner)) return reply(owner, action);
                pledge = new Pledge(owner, action.id(), new Random());
                pledges(sector).put(owner, pledge);
                pledge.lastAction = savedAction;
                resume(pledge);
                return reply(owner, action);
            }
            var fleet = pledge == null || pledge.courier == null ? null : pledge.courier.fleet();
            if (pledge == null || !pledge.id.equals(action.pledge()) || fleet == null || !action.courier().equals(fleet.getId())
                    || !owner.equals(fleet.getMemoryWithoutUpdate().get(KantaFavorCourier.OWNER))) return reply(owner, action);
            if (!available(actor) || fleet.getBattle() != null || !NativeCareerMissions.near(actor, fleet)) return Map.of();
            switch (action.choice()) {
                case OPEN -> {
                    if (pledge.phase != Phase.WAITING) return reply(owner, action);
                    var offer = new GuestKantaFavorMission(pledge.id, owner);
                    offer.setGenRandom(pledge.random);
                    try {
                        offer.createAndAbortIfFailed(den(sector), false);
                    } catch (RuntimeException | LinkageError failure) {
                        offer.abort();
                        throw failure;
                    }
                    if (offer.isMissionCreationAborted()) {
                        pledge.phase = Phase.ABORTED;
                        pledge.withdraw();
                    } else {
                        pledge.mission = offer;
                        pledge.phase = Phase.OFFERED;
                    }
                }
                case ACCEPT -> {
                    if (pledge.phase != Phase.OFFERED) return reply(owner, action);
                    pledge.phase = Phase.ACTIVE;
                }
                case DECLINE, LEAVE -> {
                    if (pledge.phase != Phase.OFFERED) return reply(owner, action);
                    pledge.mission.abort();
                    pledge.mission = null;
                    pledge.phase = action.choice() == Choice.DECLINE ? Phase.DECLINED : Phase.WAITING;
                    pledge.withdraw();
                }
                default -> throw new IllegalArgumentException("Unexpected Kanta choice");
            }
            pledge.lastAction = savedAction;
            resume(pledge);
            return reply(owner, action);
        }

        private Map<String, Object> reply(String owner, Action action) {
            var reply = new LinkedHashMap<>(snapshot(owner));
            reply.put("ack", action.id());
            return reply;
        }

        Map<String, Object> snapshot(String owner) {
            var pledge = savedPledge(sector, owner);
            return pledge == null ? Map.of() : pledge.view().wire();
        }

        void advance() {
            if (sector.getPersistentData().get(PLEDGES) instanceof Map<?, ?>)
                for (var pledge : List.copyOf(pledges(sector).values())) resume(pledge);
        }

        private void resume(Pledge pledge) {
            if (!pledge.isDone() && !sector.getScripts().contains(pledge)) sector.addScript(pledge);
            if (pledge.phase == Phase.ACTIVE) {
                pledge.mission.ensureAccepted(sector);
                pledge.mission.resume();
                pledge.withdraw();
            }
            if (pledge.phase().lost()) {
                HamatsuKantaProtection.revokeFavor(sector, pledge.owner);
                var kanta = sector.getImportantPeople().getPerson(People.KANTA);
                if (kanta != null) PersonalStoryStanding.queue(transfers, pledge.id, pledge.owner, kanta, Factions.PIRATES, -.5f, null, 0);
            } else if (!HamatsuKantaProtection.favorGranted(sector, pledge.owner)) {
                HamatsuKantaProtection.grantFavor(sector, pledge.owner, pledge.id);
            }
            if (pledge.phase() == Phase.COMPLETED) {
                var mission = pledge.mission;
                var kanta = mission.getPerson();
                if (kanta != null) PersonalStoryStanding.queue(transfers, pledge.id, pledge.owner, kanta, Factions.PIRATES,
                        mission.personReward(), mission.getRewardLimitPerson(), 0);
                PersonalStoryStanding.queue(transfers, pledge.id, pledge.owner, null, Factions.PIRATES,
                        mission.factionReward(), mission.getRewardLimitFaction(), 1);
            }
        }
    }

    private static final class Pledge implements EveryFrameScript {
        private final String owner;
        private final String id;
        private final Random random;
        private final IntervalUtil roll = new IntervalUtil(20f, 40f);
        private Phase phase = Phase.WAITING;
        private String lastAction;
        private KantaFavorCourier courier;
        private GuestKantaFavorMission mission;
        private float elapsed;
        private float resendAfter;
        private int attempts;

        Pledge(String owner, String id, Random random) {
            this.owner = owner;
            this.id = id;
            this.random = random;
        }

        Phase phase() {
            if (phase != Phase.ACTIVE || !(mission.getCurrentStage() instanceof AFavorForKanta.Stage stage)) return phase;
            return switch (stage) {
                case BOMBARD -> Phase.ACTIVE;
                case COMPLETED -> Phase.COMPLETED;
                case FAILED -> Phase.EXPIRED;
                case FAILED_NO_PENALTY -> Phase.ABORTED;
            };
        }

        View view() {
            var fleet = courier == null ? null : courier.fleet();
            var market = mission == null ? null : mission.target();
            var location = market == null || market.getStarSystem() == null ? "" : market.getStarSystem().getName();
            return new View(id, owner, phase(), fleet == null ? "" : fleet.getId(), market == null ? "" : market.getId(),
                    market == null ? "" : location.isEmpty() ? market.getName() : market.getName() + " · " + location,
                    mission == null || mission.confirmedOutcome() == null ? "" : mission.confirmedOutcome());
        }

        void withdraw() {
            if (courier == null) return;
            courier.withdraw();
            courier = null;
        }

        @Override public boolean isDone() { return phase != Phase.WAITING && phase != Phase.OFFERED; }
        @Override public boolean runWhilePaused() { return false; }

        @Override public void advance(float amount) {
            var sector = Global.getSector();
            if (isDone() || !available(CoopGuestMirrorHandle.current(owner))) return;
            float days = sector.getClock().convertToDays(amount);
            elapsed += days;
            roll.advance(days);
            boolean due = roll.intervalElapsed() && random.nextFloat() < KantaFavorTrigger.PROB_PER_MONTH;
            if (attempts == 0 ? elapsed < KantaFavorTrigger.MIN_ELAPSED || !due : elapsed < resendAfter) return;
            if (courier != null && !courier.isEnding() && !courier.isEnded()) return;
            withdraw();
            if (mission != null) {
                mission.abort();
                mission = null;
            }
            if (attempts >= KantaFavorTrigger.MAX_ATTEMPTS) {
                phase = Phase.EXPIRED;
                return;
            }
            courier = new KantaFavorCourier(sector, owner, random);
            courier.schedule();
            attempts++;
            phase = Phase.WAITING;
            elapsed = 0f;
            resendAfter = KantaFavorTrigger.MIN_DELAY_BETWEEN_COURIERS
                    + random.nextFloat() * (KantaFavorTrigger.MAX_DELAY_BETWEEN_COURIERS - KantaFavorTrigger.MIN_DELAY_BETWEEN_COURIERS);
        }
    }

    static final class Guest {
        private final SectorAPI sector;
        private final String owner;
        private final Map<String, String> local;
        private View view;
        private CampaignFleetAPI projected;
        private InteractionDialogAPI waitingDialog;

        Guest(SectorAPI sector, String owner, String scope) {
            this.sector = sector;
            this.owner = owner;
            local = CareerBoard.table(sector.getPersistentData(), "kantaFavorGuest." + CareerBoard.hash(scope));
            if (local.containsKey("state")) view = View.read(CoopJson.parseObject(local.get("state")));
        }

        Action pending() {
            String stored = local.get("request");
            return stored == null ? null : Action.read(CoopJson.parseObject(stored));
        }

        private boolean current(InteractionDialogAPI dialog) {
            var ui = sector.getCampaignUI();
            return dialog != null && ui != null && CoopFleetInteractionDialogWrapper.matchesNativeCallback(ui.getCurrentInteractionDialog(), dialog);
        }

        Action pledge(InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
            var market = den(sector);
            var localRules = scopes.get(MemKeys.LOCAL);
            var player = scopes.get(MemKeys.PLAYER);
            var target = dialog.getInteractionTarget();
            if (!current(dialog) || market == null || market.getPrimaryEntity() != target
                    || !(dialog.getPlugin() instanceof RuleBasedDialog rules) || rules.getMemoryMap() != scopes
                    || target.getActivePerson() == null || !People.KANTA.equals(target.getActivePerson().getId())
                    || player == null || player.getBoolean(KantaCMD.KANTA_PROTECTION) || player.getBoolean(KantaCMD.EVER_HAD_KANTA_PROTECTION)
                    || localRules == null || localRules.getInt("$kpNumGifts") <= 0 || !dialog.getOptionPanel().hasOption(PLEDGE_OPTION)
                    || !PLEDGE_OPTION.equals(localRules.getString("$option")) || view != null || pending() != null) return null;
            var dock = CoopAcademyVipDelivery.localDock(sector);
            if (dock == null || !DEN.equals(dock.market())) return null;
            var action = queue(Choice.PLEDGE, "", "");
            dialog.getOptionPanel().clearOptions();
            dialog.getTextPanel().addPara("你答应在坎塔提出要求时偿还这份人情。");
            dialog.getOptionPanel().addOption("离开议事厅", "kpLeaveProt2");
            waitingDialog = dialog;
            return action;
        }

        boolean courier(InteractionDialogAPI dialog) {
            return current(dialog) && view != null && !view.courier().isEmpty()
                    && dialog.getInteractionTarget() instanceof CampaignFleetAPI fleet && fleet == projected
                    && view.courier().equals(fleet.getMemoryWithoutUpdate().get(CoopMirrorTags.NPC_MIRROR_TAG));
        }

        Action select(InteractionDialogAPI dialog, String command) {
            if (!courier(dialog)) return null;
            if ("open".equals(command) && view.phase() == Phase.OFFERED) {
                showOffer(dialog);
                return null;
            }
            if ("refuse".equals(command) && view.phase() == Phase.OFFERED) {
                dialog.getOptionPanel().clearOptions();
                dialog.getTextPanel().addPara("信使提醒你，回绝请求将失去坎塔的保护。");
                option(dialog, "确认拒绝", "DECLINE");
                option(dialog, "接受请求", "ACCEPT");
                option(dialog, "结束通讯，暂不表态", "LEAVE");
                return null;
            }
            var next = "open".equals(command) ? Choice.OPEN : Choice.valueOf(command);
            if (pending() != null || (next == Choice.OPEN ? view.phase() != Phase.WAITING
                    : view.phase() != Phase.OFFERED || next == Choice.PLEDGE)) return null;
            var action = queue(next, view.pledge(), view.courier());
            waitingDialog = dialog;
            dialog.getOptionPanel().clearOptions();
            dialog.getTextPanel().addPara("正在登记你与信使的通讯。");
            dialog.getOptionPanel().addOption("结束通讯", "cutCommLinkNoText");
            return action;
        }

        private Action queue(Choice choice, String pledge, String courier) {
            var action = new Action(UUID.randomUUID().toString(), choice, pledge, courier);
            local.put("request", json(action.wire()));
            return action;
        }

        void receive(Map<String, Object> body) {
            var request = pending();
            boolean acknowledged = request != null && request.id().equals(body.get("ack"));
            if (body.containsKey("pledge")) {
                var next = View.read(body);
                if (!owner.equals(next.owner()) || view != null && !view.pledge().equals(next.pledge())) return;
                view = next;
                local.put("state", json(next.wire()));
                if (local.containsKey("raid") && next.phase() != Phase.ACTIVE) local.remove("raid");
                install();
            }
            if (!acknowledged) return;
            local.remove("request");
            if (!current(waitingDialog)) return;
            if (request.choice() == Choice.OPEN && view != null && view.phase() == Phase.OFFERED) showOffer(waitingDialog);
            if (request.choice() == Choice.PLEDGE && view != null)
                waitingDialog.getTextPanel().addPara("坎塔的保护已登记。信使会来找你。");
            waitingDialog = null;
        }

        private void showOffer(InteractionDialogAPI dialog) {
            dialog.getOptionPanel().clearOptions();
            dialog.getTextPanel().addPara("坎塔的信使要求你对 " + view.location() + " 进行战术轰炸。");
            option(dialog, "接受请求", "ACCEPT");
            option(dialog, "询问能否拒绝", "refuse");
            option(dialog, "结束通讯，暂不表态", "LEAVE");
        }

        private static void option(InteractionDialogAPI dialog, String label, String option) {
            dialog.getOptionPanel().addOption(label, COURIER_OPTION + option);
        }

        void install() {
            if (view == null) return;
            var player = sector.getPlayerFleet();
            var place = player == null ? null : player.getContainingLocation();
            if (projected != null && (!projected.isAlive() || projected.getContainingLocation() != place
                    || !view.courier().equals(projected.getMemoryWithoutUpdate().get(CoopMirrorTags.NPC_MIRROR_TAG)))) {
                var memory = projected.getMemoryWithoutUpdate();
                if (GUEST_HAIL.equals(memory.get("$genericHail_openComms"))) {
                    memory.unset("$genericHail");
                    memory.unset("$genericHail_openComms");
                    memory.unset("$genericHail_isHailing");
                }
                projected = null;
            }
            if (projected == null && place != null && !view.courier().isEmpty()) {
                for (var fleet : place.getFleets()) {
                    var memory = fleet.getMemoryWithoutUpdate();
                    if (memory == null || !view.courier().equals(memory.get(CoopMirrorTags.NPC_MIRROR_TAG))) continue;
                    projected = fleet;
                    memory.set("$genericHail", true);
                    memory.set("$genericHail_openComms", GUEST_HAIL);
                    break;
                }
            }
            var character = sector.getCharacterData();
            if (character == null) return;
            var memory = character.getMemoryWithoutUpdate();
            if (!view.phase().lost() && !view.pledge().equals(local.get("protected"))) {
                memory.set(KantaCMD.KANTA_PROTECTION, true);
                memory.set(KantaCMD.EVER_HAD_KANTA_PROTECTION, true);
                local.put("protected", view.pledge());
            }
            if (view.phase().lost() && !view.pledge().equals(local.get("revoked"))) {
                memory.unset(KantaCMD.KANTA_PROTECTION);
                memory.set(KantaCMD.EVER_HAD_KANTA_PROTECTION, true);
                Misc.incrUntrustwortyCount();
                local.put("revoked", view.pledge());
            }
        }

        CareerBoard.Card card() {
            if (view == null) return null;
            String description = switch (view.phase()) {
                case WAITING -> "已答应偿还人情，等待坎塔派出信使。";
                case OFFERED -> "信使在等你的答复。目标为 " + view.location() + "。";
                case ACTIVE -> "在 " + view.location() + " 完成战术轰炸。原时限为一年。";
                case COMPLETED -> "战术轰炸已登记，坎塔的保护继续有效。";
                case DECLINED -> "已回绝信使，失去坎塔的保护。";
                case EXPIRED -> "请求已超期，失去坎塔的保护。";
                case ABORTED -> "原任务已取消，坎塔的保护继续有效。";
            };
            return CareerBoard.Card.of("kantaFavor." + view.pledge(), 4, "坎塔的请求", description, owner,
                    view.market(), view.phase().name(), json(view.wire()), List.of());
        }

        void recordRaid(CoopRaidOutcomeSync.Outcome outcome) {
            if (view != null && view.phase() == Phase.ACTIVE && view.market().equals(outcome.marketId()) && owner.equals(outcome.actingPlayerId())
                    && outcome.kind() == CoopRaidOutcomeSync.Kind.BOMBARD_TACTICAL && !outcome.decivilized())
                local.putIfAbsent("raid", outcome.encode());
        }

        CoopRaidOutcomeSync.Outcome pendingRaid() {
            return view == null || view.phase() != Phase.ACTIVE || !local.containsKey("raid")
                    ? null : CoopRaidOutcomeSync.decode(local.get("raid"));
        }
    }
}
