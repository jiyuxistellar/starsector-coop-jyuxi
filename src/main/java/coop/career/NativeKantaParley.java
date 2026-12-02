package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI.EncounterOption;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import coop.campaign.CoopPersonalReputation;
import coop.combat.CoopBattleBridge;
import coop.compat.CoopFleetInteractionDialogWrapper;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static coop.compat.CoopNexCommandLedger.json;

/** Binds the original retaliation conversation and its outcomes to the pursued player. */
final class NativeKantaParley {
    private static final String IGNORED = "$ignorePlayerCommRequests";
    private static final String ENCOUNTERED = "$gaVIP_encounteredAlready";
    private static final String RELATIVE = "$relativeStrength";
    private static final String BLUFF = "gaVIP_revTrick";
    private static final String FINAL = "gaVIP_revTrick3";
    enum Status { OFFERED, OPENED, BLUFFING, FINISHING, REBUFFED, DEPARTURE_PENDING, DEPARTING, DEPARTED, REVIEW }

    record Contact(String id, String first, String last, String gender, String faction, String rank, String post, String portrait) {
        Contact {
            CareerBoard.word(id, 160);
            CareerBoard.bounded(first, 200);
            CareerBoard.bounded(last, 200);
            FullName.Gender.valueOf(gender);
            CareerBoard.word(faction, 100);
            CareerBoard.bounded(rank, 100);
            CareerBoard.bounded(post, 100);
            CareerBoard.bounded(portrait, 300);
        }

        static Contact capture(PersonAPI person) {
            if (person == null || person.getName() == null || person.getGender() == null || person.getFaction() == null
                    || person.getId() == null || person.getId().isBlank()) return null;
            var name = person.getName();
            return new Contact(person.getId(), value(name.getFirst()), value(name.getLast()), person.getGender().name(),
                    person.getFaction().getId(), value(person.getRankId()), value(person.getPostId()), value(person.getPortraitSprite()));
        }

        List<Object> wire() { return List.of(id, first, last, gender, faction, rank, post, portrait); }

        static Contact read(List<?> data) {
            if (data.size() != 8) throw new IllegalArgumentException("Kanta contact");
            return new Contact((String) data.get(0), (String) data.get(1), (String) data.get(2), (String) data.get(3),
                    (String) data.get(4), (String) data.get(5), (String) data.get(6), (String) data.get(7));
        }

        PersonAPI mirror() {
            var person = Global.getFactory().createPerson();
            var sex = FullName.Gender.valueOf(gender);
            person.setName(new FullName(first, last, sex));
            person.setGender(sex);
            person.setId(id);
            person.setFaction(faction);
            if (!rank.isEmpty()) person.setRankId(rank);
            if (!post.isEmpty()) person.setPostId(post);
            if (!portrait.isEmpty()) person.setPortraitSprite(portrait);
            return person;
        }

        private static String value(String text) { return text == null ? "" : text; }
    }

    record Grant(String schedule, String fleet, String owner, String token, int relative, Contact contact) {
        Grant {
            CareerBoard.word(schedule, 210);
            CareerBoard.word(fleet, 180);
            CareerBoard.word(owner, 160);
            if (!UUID.fromString(token).toString().equals(token) || relative < -1 || relative > 1)
                throw new IllegalArgumentException("Kanta retaliation grant");
        }

        Map<String, Object> wire() {
            return Map.of("schedule", schedule, "fleet", fleet, "owner", owner, "token", token,
                    "relative", relative, "contact", contact.wire());
        }

        static Grant read(Map<String, Object> row) {
            return new Grant((String) row.get("schedule"), (String) row.get("fleet"), (String) row.get("owner"),
                    (String) row.get("token"), Math.toIntExact(((Number) row.get("relative")).longValue()),
                    Contact.read((List<?>) row.get("contact")));
        }
    }

    record Proof(Grant grant, Status status) {
        Proof {
            if (status != Status.OPENED && status != Status.REBUFFED && status != Status.DEPARTED)
                throw new IllegalArgumentException("Kanta parley proof");
        }
        Map<String, Object> wire() {
            var data = new LinkedHashMap<>(grant.wire());
            data.put("status", status.name());
            return data;
        }
        static Proof read(Map<String, Object> raw) { return new Proof(Grant.read(raw), Status.valueOf((String) raw.get("status"))); }
    }

    private record Row(Grant grant, Status status, String acknowledged) {
        String saved() { return json(Map.of("grant", grant.wire(), "status", status.name(), "acknowledged", acknowledged)); }
        static Row read(String raw) {
            var data = CoopJson.parseObject(raw);
            return new Row(Grant.read(CoopJson.parseObject(json(data.get("grant")))), Status.valueOf((String) data.get("status")),
                    (String) data.get("acknowledged"));
        }
    }

    static final class Host {
        private final SectorAPI sector;
        private final Map<String, String> rows;
        private final Map<String, Object> save;

        Host(SectorAPI sector) {
            this.sector = sector;
            save = sector.getPersistentData();
            rows = CareerBoard.table(save, "vipKantaNativeParleys");
        }

        Grant offer(String owner, CampaignFleetAPI actor) {
            if (actor == null || !actor.isAlive() || actor.getContainingLocation() == null || actor.getBattle() != null) return null;
            for (var fleet : actor.getContainingLocation().getFleets()) {
                String schedule = exactSchedule(sector, owner, fleet);
                if (schedule == null || !NativeCareerMissions.near(actor, fleet) || fleet.getBattle() != null) continue;
                var prior = find(rows, schedule);
                if (prior != null) {
                    if (owner.equals(prior.grant().owner()) && fleet.getId().equals(prior.grant().fleet())) {
                        if (prior.grant().relative() <= 0 && prior.status() != Status.DEPARTED)
                            save.put(fleetKey(schedule), fleet);
                        return prior.grant();
                    }
                    continue;
                }
                var memory = fleet.getMemoryWithoutUpdate();
                if (memory.getBoolean(IGNORED) || fleet.getAI() == null || rows.size() >= 4096) continue;
                var decision = fleet.getAI().pickEncounterOption(null, actor, true);
                var contact = Contact.capture(fleet.getCommander());
                if (decision == null || contact == null) continue;
                int relative = decision == EncounterOption.ENGAGE ? 1 : decision == EncounterOption.HOLD ? 0 : -1;
                var grant = new Grant(schedule, fleet.getId(), owner, UUID.randomUUID().toString(), relative, contact);
                rows.put(schedule, new Row(grant, Status.OFFERED, "").saved());
                if (relative <= 0) save.put(fleetKey(schedule), fleet);
                return grant;
            }
            return null;
        }

        boolean prove(String sender, Proof proof) {
            var grant = proof.grant();
            var prior = find(rows, grant.schedule());
            if (!sender.equals(grant.owner()) || prior == null || !prior.grant().equals(grant)
                    || proof.status() == Status.REBUFFED && grant.relative() <= 0
                    || proof.status() == Status.DEPARTED && grant.relative() > 0) return false;
            if (prior.status() == Status.REBUFFED || prior.status() == Status.DEPARTED || prior.status() == proof.status()) return true;
            var fleet = nativeFleet(grant);
            if (fleet != null && fleet.isAlive()) closeStockComm(fleet);
            if (proof.status() == Status.OPENED && prior.status() != Status.OFFERED) return true;
            if (proof.status() == Status.DEPARTED) return commitDeparture(grant, prior, fleet);
            rows.put(grant.schedule(), new Row(grant, proof.status(), "").saved());
            return true;
        }

        private boolean commitDeparture(Grant grant, Row prior, CampaignFleetAPI fleet) {
            if (prior.status() == Status.REVIEW || Global.getSector() != sector) return false;
            if (fleet == null) return false;
            if (!fleet.isAlive() || fleet.isDespawning() || NativeKantaDeparture.departing(fleet)) {
                rows.put(grant.schedule(), new Row(grant, Status.DEPARTED, "").saved());
                save.remove(fleetKey(grant.schedule()));
                return true;
            }
            if (prior.status() == Status.DEPARTING) {
                rows.put(grant.schedule(), new Row(grant, Status.REVIEW, "").saved());
                return false;
            }
            rows.put(grant.schedule(), new Row(grant, Status.DEPARTURE_PENDING, "").saved());
            var bridge = CoopBattleBridge.active();
            if (fleet.getBattle() != null || bridge != null && bridge.holdsEncounterTarget(fleet)) return false;
            rows.put(grant.schedule(), new Row(grant, Status.DEPARTING, "").saved());
            try {
                NativeKantaDeparture.sendHome(fleet);
                if (NativeKantaDeparture.departing(fleet)) {
                    rows.put(grant.schedule(), new Row(grant, Status.DEPARTED, "").saved());
                    save.remove(fleetKey(grant.schedule()));
                    return true;
                }
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(getClass(), "Could not verify the stock Kanta retaliation departure", ex);
            }
            rows.put(grant.schedule(), new Row(grant, Status.REVIEW, "").saved());
            return false;
        }

        private CampaignFleetAPI nativeFleet(Grant grant) {
            if (save.get(fleetKey(grant.schedule())) instanceof CampaignFleetAPI saved
                    && matches(grant, saved)) return saved;
            if (sector.getEntityById(grant.fleet()) instanceof CampaignFleetAPI fleet && matches(grant, fleet)) return fleet;
            var actor = CoopGuestMirrorHandle.current(grant.owner());
            if (actor == null || actor.getContainingLocation() == null) return null;
            for (var fleet : actor.getContainingLocation().getFleets()) {
                if (matches(grant, fleet)) return fleet;
            }
            return null;
        }

        private static boolean matches(Grant grant, CampaignFleetAPI fleet) {
            var memory = fleet.getMemoryWithoutUpdate();
            return grant.fleet().equals(fleet.getId()) && memory != null && memory.getBoolean(NativeKantaRetaliation.RETALIATION)
                    && grant.schedule().equals(memory.get(NativeKantaRetaliation.SCHEDULE))
                    && grant.owner().equals(memory.get(CoopAcademyVipAmbush.OWNER))
                    && (!fleet.isAlive() || fleet.getCommander() != null && grant.contact().id().equals(fleet.getCommander().getId()));
        }

        private static String fleetKey(String id) { return "coop.career.vipKantaParleyFleet.v1." + CareerBoard.hash(id); }

        private static void closeStockComm(CampaignFleetAPI fleet) {
            var memory = fleet.getMemoryWithoutUpdate();
            if (!memory.getBoolean(IGNORED)) memory.set(IGNORED, true);
            if (!memory.getBoolean(ENCOUNTERED)) memory.set(ENCOUNTERED, true);
        }
    }

    static final class Guest {
        private final SectorAPI sector;
        private final Map<String, String> rows;
        private final Map<String, Object> save;
        private final String contactScope;
        private Grant grant;
        private CampaignFleetAPI target;
        private InteractionDialogAPI window;
        private int openingPoints;

        Guest(SectorAPI sector, String scope) {
            this.sector = sector;
            save = sector.getPersistentData();
            rows = CareerBoard.table(save, "vipKantaGuestParley." + CareerBoard.hash(scope));
            contactScope = "coop.career.vipKantaParleyContact.v1." + CareerBoard.hash(scope) + ".";
        }

        void receive(String actor, Grant next) {
            var ui = sector.getCampaignUI();
            if (window != null && (ui == null || !CoopFleetInteractionDialogWrapper.matchesNativeCallback(ui.getCurrentInteractionDialog(), window) || target == null
                    || target.getActivePerson() == null)) window = null;
            var saved = find(rows, next.schedule());
            if (actor.equals(next.owner()) && (saved == null || saved.grant().equals(next))
                    && (window == null || next.equals(grant))) {
                grant = next;
                install();
            }
        }

        void install() {
            if (grant == null || sector != Global.getSector()) return;
            var player = sector.getPlayerFleet();
            var location = player == null ? null : player.getContainingLocation();
            if (location == null) return;
            for (var fleet : location.getFleets()) {
                var memory = fleet.getMemoryWithoutUpdate();
                if (memory == null || !grant.fleet().equals(memory.get(CoopMirrorTags.NPC_MIRROR_TAG))) continue;
                if (target != fleet && fleet.getBattle() == null) {
                    String key = contactScope + CareerBoard.hash(grant.schedule());
                    var retained = save.get(key);
                    var commander = retained instanceof PersonAPI person && grant.contact().id().equals(person.getId())
                            ? person : grant.contact().mirror();
                    if (fleet.getCommander() != commander) fleet.setCommander(commander);
                    if (fleet.getCommander() != commander) return;
                    save.put(key, commander);
                    target = fleet;
                    target.getMemoryWithoutUpdate().set(NativeKantaRetaliation.RETALIATION, true);
                    if (find(rows, grant.schedule()) != null) {
                        target.getMemoryWithoutUpdate().set(IGNORED, true);
                        target.getMemoryWithoutUpdate().set(ENCOUNTERED, true);
                    }
                }
                return;
            }
        }

        boolean open(InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes, BooleanSupplier stock) {
            if (!scene(dialog, scopes) || find(rows, grant.schedule()) != null || target.getMemoryWithoutUpdate().getBoolean(IGNORED)) return false;
            var stats = sector.getPlayerStats();
            if (stats == null) return false;
            openingPoints = stats.getStoryPoints();
            setRelative();
            if (!stock.getAsBoolean() || !target.getMemoryWithoutUpdate().getBoolean(IGNORED)) return false;
            boolean priced = dialog.getOptionPanel().optionHasConfirmDelegate(BLUFF);
            if (priced != (grant.relative() <= 0) || priced && NativeKantaDeparture.expected(sector, target) == null)
                dialog.getOptionPanel().removeOption(BLUFF);
            window = dialog;
            write(Status.OPENED);
            return true;
        }

        boolean select(InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes, String option, BooleanSupplier stock) {
            if (dialog != window || !scene(dialog, scopes)
                    || dialog.getOptionPanel() == null || !dialog.getOptionPanel().hasOption(option)
                    || !option.equals(scopes.get(MemKeys.LOCAL).getString("$option"))) return false;
            var row = find(rows, grant.schedule());
            var stats = sector.getPlayerStats();
            if (row == null || stats == null) return false;
            setRelative();
            boolean paid = grant.relative() <= 0;
            int pointsAfterFee = openingPoints - (paid ? 1 : 0);
            if (pointsAfterFee < 0 || stats.getStoryPoints() != pointsAfterFee) return false;
            if (BLUFF.equals(option) && row.status() == Status.OPENED) {
                if (!stock.getAsBoolean() || stats.getStoryPoints() != pointsAfterFee) return false;
                write(Status.BLUFFING);
                return true;
            }
            if (!FINAL.equals(option) || row.status() != Status.BLUFFING) return false;
            var award = paid ? NativeKantaDeparture.expected(sector, target) : null;
            if (paid ? award == null : pointsAfterFee == Integer.MAX_VALUE) return false;
            write(Status.FINISHING);
            boolean complete = false;
            try {
                boolean executed = paid ? "APPLIED".equals(CoopPersonalReputation.capturePerson(sector, grant.owner(),
                        grant.token() + ".kantaParleyRep", CareerBoard.hash(json(grant.wire())), target.getCommander(),
                        .30f, RepLevel.COOPERATIVE, stock)) : stock.getAsBoolean();
                complete = executed && (paid ? stats.getStoryPoints() == pointsAfterFee && award.verified(target)
                        : stats.getStoryPoints() == pointsAfterFee + 1);
                return complete;
            } finally {
                write(complete ? paid ? Status.DEPARTED : Status.REBUFFED : Status.REVIEW);
                window = null;
            }
        }

        boolean scene(InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
            var ui = sector.getCampaignUI();
            if (grant == null || target == null || dialog == null || scopes == null || ui == null
                    || !CoopFleetInteractionDialogWrapper.matchesNativeCallback(ui.getCurrentInteractionDialog(), dialog)
                    || dialog.getInteractionTarget() != target
                    || !target.isAlive() || target.getBattle() != null || dialog.getOptionPanel() == null) return false;
            var plugin = dialog.getPlugin();
            if (plugin instanceof CoopFleetInteractionDialogWrapper wrap) plugin = wrap.nativeDelegate();
            var contact = target.getCommander();
            return plugin instanceof FleetInteractionDialogPluginImpl && plugin.getMemoryMap() == scopes
                    && contact != null && grant.contact().id().equals(contact.getId()) && target.getActivePerson() == contact
                    && scopes.get(MemKeys.LOCAL) == contact.getMemoryWithoutUpdate()
                    && scopes.get(MemKeys.ENTITY) == target.getMemoryWithoutUpdate()
                    && scopes.get(MemKeys.PLAYER) == sector.getPlayerMemoryWithoutUpdate();
        }

        List<Proof> pending(String owner) {
            return rows.values().stream().map(Row::read).filter(row -> owner.equals(row.grant().owner())).map(Guest::pending)
                    .filter(proof -> proof != null).limit(8).toList();
        }

        void acknowledge(Proof proof) {
            var row = find(rows, proof.grant().schedule());
            if (row != null && proof.equals(pending(row)))
                rows.put(proof.grant().schedule(), new Row(row.grant(), row.status(), proof.status().name()).saved());
        }

        private void setRelative() { target.getMemoryWithoutUpdate().set(RELATIVE, grant.relative(), 0); }

        private void write(Status state) {
            var row = find(rows, grant.schedule());
            rows.put(grant.schedule(), new Row(grant, state, row == null ? "" : row.acknowledged()).saved());
        }

        private static Proof pending(Row row) {
            Status status = row.status() == Status.REBUFFED || row.status() == Status.DEPARTED ? row.status() : Status.OPENED;
            return status.name().equals(row.acknowledged()) ? null : new Proof(row.grant(), status);
        }
    }

    static String exactSchedule(SectorAPI sector, String owner, CampaignFleetAPI fleet) {
        if (fleet == null || !fleet.isAlive() || fleet.isDespawning() || fleet.getId() == null) return null;
        var memory = fleet.getMemoryWithoutUpdate();
        if (memory == null || !memory.getBoolean(NativeKantaRetaliation.RETALIATION)
                || !owner.equals(memory.get(CoopAcademyVipAmbush.OWNER))
                || !(memory.get(NativeKantaRetaliation.SCHEDULE) instanceof String id)) return null;
        return owner.equals(CareerBoard.table(sector.getPersistentData(), "vipKantaRetaliations").get(id)) ? id : null;
    }

    private static Row find(Map<String, String> rows, String key) {
        var raw = rows.get(key);
        return raw == null ? null : Row.read(raw);
    }
}
