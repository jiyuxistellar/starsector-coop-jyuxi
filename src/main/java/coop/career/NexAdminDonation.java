package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.AdminData;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_IsBaseOfficial;
import coop.campaign.CoopPersonDetail;
import coop.colony.CoopColonyProvenance;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiPredicate;

import static coop.compat.CoopNexCommandLedger.json;

/** Moves the donor's original administrator out of their roster before installing the officer at the original autonomous market. */
final class NexAdminDonation {
    static final String PREFIX = NexMissionWork.PREFIX + "donateAdmin.";
    static final String KIND = "NEX_DONATE_ADMIN";
    static final String DONATED = "$coopNexDonatedAdmin";
    private static final String OFFER = "adminDonationOffers";
    private static final String LOCAL = "coop.nex.donationOriginals.v1";
    private static final int MAX_ROSTER = 24;
    private enum Phase { RESERVE, INSTALL, REFUND, DONE, CLOSED, REVIEW }
    private enum Operation { REMOVE, RESTORE, RELEASE }
    private record Quote(String market, String official, String origin, CoopPersonDetail admin) {
        String wire() { return json(List.of(market, official, origin, admin.encode())); }
        static Quote read(String raw) {
            var fields = (List<?>) CoopJson.parse(raw);
            if (fields.size() != 4) throw new IllegalArgumentException("administrator quote");
            String market = (String) fields.get(0), official = (String) fields.get(1), origin = (String) fields.get(2);
            var admin = CoopPersonDetail.decode((String) fields.get(3));
            if (market.isBlank() || market.length() > 160 || official.isBlank() || official.length() > 160 || origin.length() > 160
                    || !validPerson(admin)) throw new IllegalArgumentException("administrator identity");
            return new Quote(market, official, origin, admin);
        }
        private static boolean validPerson(CoopPersonDetail admin) {
            return admin.role() == CoopPersonDetail.Role.ADMIN && admin.personId().length() <= 160
                    && admin.first().length() <= 160 && admin.last().length() <= 160 && admin.level() > 0 && admin.level() <= 30
                    && admin.skills().size() <= 40 && admin.skills().entrySet().stream().allMatch(s -> s.getKey().length() <= 100
                            && Float.isFinite(s.getValue()) && s.getValue() >= 0 && s.getValue() <= 2);
        }
    }
    private record Options(long time, List<Quote> quotes) { }
    private record Ticket(String id, String donor, Quote quote, String incumbent, Phase phase) {
        Ticket at(Phase phase) { return new Ticket(id, donor, quote, incumbent, phase); }
        String wire() { return json(List.of(id, donor, quote.wire(), incumbent, phase.name())); }
        static Ticket read(String raw) {
            var f = (List<?>) CoopJson.parse(raw);
            return new Ticket((String) f.get(0), (String) f.get(1), Quote.read((String) f.get(2)), (String) f.get(3), Phase.valueOf((String) f.get(4)));
        }
        CareerTransfers.Effect effect(Operation verb) {
            return new CareerTransfers.Effect("nex.admin." + id + "." + verb.name(), donor, KIND, verb.name(), quote.wire(), 1);
        }
    }

    private final SectorAPI sector;
    private final String host;
    private final BiPredicate<String, String> dock;
    private final CareerTransfers transfers;
    private final Map<String, String> orders;
    private final Map<String, MarketAPI> venues;
    private final Map<String, Options> offers = new LinkedHashMap<>();
    @SuppressWarnings("unchecked")
    NexAdminDonation(SectorAPI sector, String host, BiPredicate<String, String> dock, CareerTransfers transfers) {
        this.sector = sector;
        this.host = host;
        this.dock = dock;
        this.transfers = transfers;
        orders = CareerBoard.table(sector.getPersistentData(), "nexDonatedAdmins");
        venues = (Map<String, MarketAPI>) sector.getPersistentData().computeIfAbsent("coop.nex.adminDonationMarkets.v1",
                unused -> new LinkedHashMap<>());
    }

    private static boolean autonomous(MarketAPI market) {
        return market != null && market.isInEconomy() && !market.isPlayerOwned() && Factions.PLAYER.equals(market.getFactionId())
                && market.getCommDirectory() != null && market.getPrimaryEntity() != null && market.getPrimaryEntity().isAlive();
    }
    private static boolean official(MarketAPI market, PersonAPI person) {
        if (!autonomous(market) || person == null || person.getMarket() != market || person.getId() == null || person.getPostId() == null
                || !Nex_IsBaseOfficial.isOfficial(person.getPostId(), "admin") || !market.getPeopleCopy().contains(person)) return false;
        var entry = market.getCommDirectory().getEntryForPerson(person);
        return entry != null && !entry.isHidden() && entry.getEntryData() == person;
    }
    static boolean nativeDialog(InteractionDialogAPI dialog, String option) {
        var target = dialog == null ? null : dialog.getInteractionTarget();
        return ("nex_donateAdmin".equals(option) || option != null && option.startsWith("nex_donateAdmin_select_"))
                && target != null && official(target.getMarket(), target.getActivePerson());
    }
    private static List<Quote> localOptions(SectorAPI sector, String actor, InteractionDialogAPI dialog) {
        if (!nativeDialog(dialog, "nex_donateAdmin") || sector.getCharacterData() == null) return List.of();
        var target = dialog.getInteractionTarget();
        var port = target.getMarket();
        var localDock = CoopAcademyVipDelivery.localDock(sector);
        if (localDock == null || !port.getId().equals(localDock.market())) return List.of();
        var choices = new ArrayList<Quote>();
        for (var admin : sector.getCharacterData().getAdmins()) {
            var person = admin.getPerson();
            var origin = admin.getMarket();
            if (person == null || person.getId() == null || person.getId().isBlank() || person.getStats() == null
                    || person.isAICore() || person.isPlayer() || person.isDefault()
                    || origin != null && (origin.getAdmin() != person || !origin.isPlayerOwned()
                            || !actor.equals(CoopColonyProvenance.owner(origin)) && CoopCareerIntel.replicaSector(sector))) continue;
            var description = CoopPersonDetail.administrator(person);
            if (Quote.validPerson(description)) {
                var quote = new Quote(port.getId(), target.getActivePerson().getId(), origin == null ? "" : origin.getId(), description);
                if (quote.wire().length() <= 2048) choices.add(quote);
            }
            if (choices.size() == MAX_ROSTER) break;
        }
        return choices;
    }
    static void write(SectorAPI sector, String actor, Map<String, Object> body) {
        var ui = sector.getCampaignUI();
        var options = localOptions(sector, actor, ui == null ? null : ui.getCurrentInteractionDialog());
        if (!options.isEmpty()) body.put(OFFER, options.stream().map(Quote::wire).toList());
    }
    void receive(String actor, Map<String, Object> body) {
        offers.remove(actor);
        if (!(body.get(OFFER) instanceof List<?> rows) || rows.isEmpty() || rows.size() > MAX_ROSTER
                || !(body.get("dockMarket") instanceof String market)) return;
        var valid = new ArrayList<Quote>();
        for (var value : rows) {
            if (!(value instanceof String raw) || raw.length() > 2048) return;
            try {
                var quote = Quote.read(raw);
                if (!market.equals(quote.market()) || valid.stream().anyMatch(old -> old.admin().personId().equals(quote.admin().personId()))) return;
                valid.add(quote);
            } catch (RuntimeException invalid) { return; }
        }
        offers.put(actor, new Options(System.nanoTime(), List.copyOf(valid)));
    }

    private MarketAPI market(Quote quote) {
        var market = sector.getEconomy() == null ? null : sector.getEconomy().getMarket(quote.market());
        if (!autonomous(market) || market.isHidden() || sector.getImportantPeople() == null) return null;
        return market;
    }
    private static String publicId(String actor, Quote quote) {
        return "coop-admin-" + CareerBoard.hash(json(List.of(actor, quote.admin().personId())));
    }
    private boolean eligible(String actor, Quote quote) {
        var market = market(quote);
        if (market == null || !dock.test(actor, quote.market()) || sector.getImportantPeople().getPerson(publicId(actor, quote)) != null)
            return false;
        var previous = orders.get(quote.market());
        if (previous != null && Ticket.read(previous).phase() != Phase.CLOSED) return false;
        var fleet = host.equals(actor) ? sector.getPlayerFleet() : CoopGuestMirrorHandle.current(actor);
        if (fleet == null || !fleet.isAlive() || fleet.isDespawning() || fleet.getBattle() != null
                || !NativeCareerMissions.near(fleet, market.getPrimaryEntity())
                || market.getPeopleCopy().stream().noneMatch(p -> quote.official().equals(p.getId()) && official(market,p))) return false;
        var source = quote.origin().isEmpty() ? null : sector.getEconomy().getMarket(quote.origin());
        return quote.origin().isEmpty() || source != null && source.isPlayerOwned()
                && (actor.equals(CoopColonyProvenance.owner(source)) || host.equals(actor) && CoopColonyProvenance.owner(source) == null);
    }
    private List<Quote> current(String actor) {
        var ui = sector.getCampaignUI();
        if (host.equals(actor))
            return localOptions(sector, actor, ui == null ? null : ui.getCurrentInteractionDialog()).stream().filter(q -> eligible(actor, q)).toList();
        var options = offers.get(actor);
        return options != null && System.nanoTime() - options.time() < 5_000_000_000L
                ? options.quotes().stream().filter(q -> eligible(actor, q)).toList() : List.of();
    }
    private static CareerBoard.Card card(String actor, Quote quote) {
        var person = quote.admin();
        return CareerBoard.Card.of(PREFIX + CareerBoard.hash(quote.wire()), 7, "向自治殖民地派遣管理员",
                person.first() + " " + person.last() + " 将永久离开本人名册。", actor, quote.market(), "可派遣",
                quote.wire(), List.of(new CareerBoard.Choice("donate", "确认派遣本人选中的管理员")));
    }
    List<CareerBoard.Card> cards(String actor) {
        var result = new ArrayList<CareerBoard.Card>();
        for (var quote : current(actor)) result.add(card(actor, quote));
        for (String raw : orders.values()) {
            var row = Ticket.read(raw);
            if (row.donor().equals(actor) && row.phase() == Phase.REVIEW)
                result.add(CareerBoard.Card.of(PREFIX + row.id(), 7, "自治殖民地管理员派遣", "原名册和接收市场的结果待核对。",
                        actor, row.quote().market(), "待核对", row.wire(),
                        List.of(new CareerBoard.Choice("recheck", "核对本人名册和原接收人"))));
        }
        return result;
    }
    String execute(String actor, CareerBoard.Card card, String choice) {
        if ("recheck".equals(choice)) {
            String raw=orders.get(card.target());
            if (raw==null || !cards(actor).contains(card)) return "管理员派遣回执已变化";
            var row=Ticket.read(raw);
            if (row.phase()!=Phase.REVIEW || !actor.equals(row.donor()) || !(PREFIX+row.id()).equals(card.id()))
                return "管理员派遣回执已变化";
            return recheck(row);
        }
        var quote = current(actor).stream().filter(q -> card(actor, q).equals(card)).findFirst().orElse(null);
        if (!"donate".equals(choice) || quote == null) return "原名册、接收人或殖民地状态已变化";
        var target = market(quote);
        if (target == null || target.getAdmin() == null || target.getAdmin().getId() == null) return "当前管理员无法核对";
        venues.put(quote.market(), target);
        save(new Ticket(UUID.randomUUID().toString(), actor, quote, target.getAdmin().getId(), Phase.RESERVE));
        return "已登记派遣，等待本人名册确认移出";
    }
    private String recheck(Ticket row) {
        var remove=row.effect(Operation.REMOVE);
        var restore=row.effect(Operation.RESTORE);
        var release=row.effect(Operation.RELEASE);
        Phase next;
        if (transfers.isQueued(release.id())) next=Phase.DONE;
        else if (transfers.isQueued(restore.id())) next=Phase.REFUND;
        else if (transfers.isQueued(remove.id()) && !"APPLIED".equals(transfers.status(remove.id()))) next=Phase.RESERVE;
        else if ("APPLIED".equals(transfers.status(remove.id())) && venues.get(row.quote().market())==market(row.quote())
                && market(row.quote())!=null) next=Phase.INSTALL;
        else return "原接收市场或名册凭据暂不完整";
        transfers.recheck(remove);
        transfers.recheck(restore);
        transfers.recheck(release);
        save(row.at(next));
        return "已提交原管理员派遣复核";
    }

    private void save(Ticket order) { orders.put(order.quote().market(), order.wire()); }
    private void discard(Ticket order) { orders.remove(order.quote().market()); venues.remove(order.quote().market()); }

    void advance() {
        for (String raw : List.copyOf(orders.values())) {
            var order = Ticket.read(raw);
            var target = market(order.quote());
            if (target != venues.get(order.quote().market())) target = null;
            if (order.phase() == Phase.RESERVE) {
                var effect = order.effect(Operation.REMOVE);
                if (!transfers.isQueued(effect.id()) && target == null) { discard(order); continue; }
                transfers.queue(effect);
                switch (transfers.status(effect.id())) {
                    case "APPLIED" -> save(order.at(target != null && target.getAdmin() != null && order.incumbent().equals(target.getAdmin().getId())
                            ? Phase.INSTALL : Phase.REFUND));
                    case "REFUSED" -> discard(order);
                    case "REVIEW" -> save(order.at(Phase.REVIEW));
                    default -> { }
                }
            } else if (order.phase() == Phase.INSTALL) install(order, target);
            else if (order.phase() == Phase.DONE || order.phase() == Phase.REFUND) {
                var effect = order.effect(order.phase() == Phase.DONE ? Operation.RELEASE : Operation.RESTORE);
                transfers.queue(effect);
                switch (transfers.status(effect.id())) {
                    case "APPLIED" -> {
                        if (order.phase() == Phase.REFUND) discard(order);
                        else { save(order.at(Phase.CLOSED)); venues.remove(order.quote().market()); }
                    }
                    case "REFUSED", "REVIEW" -> save(order.at(Phase.REVIEW));
                    default -> { }
                }
            }
        }
    }

    private void install(Ticket row, MarketAPI target) {
        if (target == null || target.getAdmin() == null) { save(row.at(Phase.REFUND)); return; }
        var personId = publicId(row.donor(), row.quote());
        var former = target.getAdmin();
        if (personId.equals(former.getId()) && row.id().equals(former.getMemoryWithoutUpdate().getString(DONATED))) {
            publish(target, row, former);
            save(row.at(Phase.DONE)); return;
        }
        if (!row.incumbent().equals(former.getId())) { save(row.at(Phase.REFUND)); return; }
        var prior=sector.getImportantPeople().getPerson(personId);
        if (prior!=null && !row.id().equals(prior.getMemoryWithoutUpdate().getString(DONATED))) {
            save(row.at(Phase.REVIEW)); return;
        }
        try {
            var replacement = prior==null ? row.quote().admin().createPerson() : prior;
            replacement.setId(personId);
            replacement.getMemoryWithoutUpdate().set(DONATED, row.id());
            replacement.setFaction(target.getFactionId());
            place(sector, target, replacement);
            if (target.getAdmin() != replacement) { save(row.at(Phase.REVIEW)); return; }
            publish(target, row, replacement);
            save(row.at(Phase.DONE));
        } catch (RuntimeException | LinkageError ex) {
            save(row.at(Phase.REVIEW));
            CoopLog.warn(NexAdminDonation.class, "Administrator installation needs reconciliation", ex);
        }
    }
    private static void publish(MarketAPI target, Ticket row, PersonAPI replacement) {
        var snapshot = CoopPersonDetail.administrator(replacement);
        target.getMemoryWithoutUpdate().set(DONATED, json(List.of(row.id(), snapshot.encode())));
        NexColonyAdministration.noteHandoff(target, row.id());
    }
    private static void place(SectorAPI sector, MarketAPI market, PersonAPI admin) {
        var prior = market.getAdmin();
        var people = sector.getImportantPeople();
        String post = market.getPlanetEntity() == null ? Ranks.POST_STATION_COMMANDER : Ranks.POST_ADMINISTRATOR;
        if (prior != admin && prior != null && post.equals(prior.getPostId())) {
            market.removePerson(prior);
            market.getCommDirectory().removePerson(prior);
            people.removePerson(prior);
        }
        admin.setPostId(post);
        market.setAdmin(admin);
        market.addPerson(admin);
        market.getCommDirectory().addPerson(admin);
        people.addPerson(admin);
        people.getData(admin).getLocation().setMarket(market);
        people.checkOutPerson(admin, "permanent_staff");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, List<Object>> originals(SectorAPI sector) {
        return (Map<String, List<Object>>) sector.getPersistentData().computeIfAbsent(LOCAL, unused -> new LinkedHashMap<>());
    }
    static boolean valid(String id, String action, String payload, int amount) {
        if (amount != 1 || payload.length() > 4096 || !List.of("REMOVE", "RESTORE", "RELEASE").contains(action)
                || !id.matches("nex\\.admin\\.[a-f0-9-]{36}\\." + action)) return false;
        try { Quote.read(payload); return true; } catch (RuntimeException invalid) { return false; }
    }
    static String apply(CareerTransfers.Effect effect) {
        var sector = Global.getSector();
        if (sector == null || sector.getCharacterData() == null) return "WAIT";
        var quote = Quote.read(effect.payload());
        var verb = Operation.valueOf(effect.item());
        String key = effect.id().substring(0, effect.id().lastIndexOf('.'));
        var stored = originals(sector);
        var flags = CareerBoard.table(sector.getPersistentData(), "nexDonationLocal");
        var status = flags.get(key);
        var chars = sector.getCharacterData();
        var row = stored.get(key);
        String fingerprint = CareerBoard.hash(json(List.of(effect.player(), quote.wire())));
        if (status != null && !fingerprint.equals(flags.get(key + ".quote"))) return "REVIEW";
        if (verb == Operation.REMOVE) {
            if ("RESTORED".equals(status)) return "REFUSED";
            if ("REMOVING".equals(status)) {
                if (row == null || chars.getAdmins().stream().anyMatch(a -> a.getPerson() == row.get(0))) return "REVIEW";
                flags.put(key, "REMOVED"); return "APPLIED";
            }
            if (List.of("REMOVED", "RELEASED").contains(status == null ? "" : status)) return "APPLIED";
            var ui = sector.getCampaignUI();
            if (!localOptions(sector, effect.player(), ui == null ? null : ui.getCurrentInteractionDialog()).contains(quote)) return "REFUSED";
            AdminData staff = chars.getAdmins().stream().filter(a -> a.getPerson() != null
                    && quote.admin().personId().equals(a.getPerson().getId())).findFirst().orElse(null);
            if (staff == null) return "REFUSED";
            var origin = staff.getMarket();
            stored.put(key, origin == null ? List.of(staff.getPerson()) : List.of(staff.getPerson(), origin));
            flags.put(key + ".quote", fingerprint);
            flags.put(key, "REMOVING");
            if (origin != null) {
                origin.setAdmin(sector.getPlayerPerson());
                staff.setMarket(null);
            }
            chars.removeAdmin(staff.getPerson());
            if (chars.getAdmins().stream().anyMatch(a -> a.getPerson() == staff.getPerson())) return "REVIEW";
            flags.put(key, "REMOVED");
            return "APPLIED";
        }
        if (verb == Operation.RELEASE && ("REMOVED".equals(status) || "RELEASED".equals(status))) {
            flags.put(key, "RELEASED"); stored.remove(key); return "APPLIED";
        }
        if (verb != Operation.RESTORE) return "REVIEW";
        if ("RESTORED".equals(status)) return "APPLIED";
        if (!"REMOVED".equals(status) || row == null) return "REVIEW";
        var person = (PersonAPI) row.get(0);
        if (chars.getAdmins().stream().anyMatch(a -> a.getPerson() != null && quote.admin().personId().equals(a.getPerson().getId()))) return "REVIEW";
        chars.addAdmin(person);
        if (chars.getAdmins().stream().noneMatch(a -> a.getPerson() == person)) return "REVIEW";
        if (row.size() == 2 && row.get(1) instanceof MarketAPI origin && origin.isInEconomy() && origin.isPlayerOwned()
                && sector.getEconomy().getMarket(quote.origin()) == origin && origin.getAdmin() == sector.getPlayerPerson()
                && (effect.player().equals(CoopColonyProvenance.owner(origin)) || !CoopCareerIntel.replicaSector(sector)
                    && CoopColonyProvenance.owner(origin) == null)) {
            origin.setAdmin(person);
            chars.getAdmins().stream().filter(a -> a.getPerson() == person).findFirst().ifPresent(a -> a.setMarket(origin));
        }
        flags.put(key, "RESTORED");
        stored.remove(key);
        return "APPLIED";
    }

    static String state(MarketAPI market) {
        if (!autonomous(market) || market.getAdmin() == null || market.getAdmin().getMemoryWithoutUpdate() == null
                || !market.getAdmin().getMemoryWithoutUpdate().contains(DONATED)) return "";
        var raw = market.getMemoryWithoutUpdate().getString(DONATED);
        return raw == null ? "" : raw;
    }

    static void mirror(SectorAPI sector, MarketAPI market, Object value) {
        if (!(value instanceof String raw) || raw.isBlank() || raw.length() > 4096 || !autonomous(market)
                || sector.getImportantPeople() == null) return;
        var values = (List<?>) CoopJson.parse(raw);
        if (values.size() != 2 || !(values.get(0) instanceof String id) || !id.matches("[a-f0-9-]{36}")) return;
        var detail = CoopPersonDetail.decode((String) values.get(1));
        if (!Quote.validPerson(detail) || !detail.personId().startsWith("coop-admin-") || !Factions.PLAYER.equals(detail.factionId())) return;
        var person = sector.getImportantPeople().getPerson(detail.personId());
        if (person != null && !id.equals(person.getMemoryWithoutUpdate().getString(DONATED))) return;
        if (person == null) {
            person = detail.createPerson();
            person.getMemoryWithoutUpdate().set(DONATED, id);
        }
        if (market.getAdmin() != person) place(sector, market, person);
        market.getMemoryWithoutUpdate().set(DONATED, raw);
    }
}
