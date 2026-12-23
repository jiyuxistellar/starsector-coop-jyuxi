package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty.DifficultyChoice;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMissionCreator;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import coop.campaign.CoopBarSync;
import coop.fleet.CoopGuestMirrorHandle;
import coop.util.CoopLog;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.LongSupplier;

/** Guest previews refer to a real bar event or a military contact. The accepted mission is created in the host's world. */
final class CoopMilitaryBountyOffers {
    static final String PREFIX = "military-bounty.";
    private static final String PREVIEW = "coop.career.guestMilitaryBountyPreview.v1";
    static final String PREVIEW_FLEET = "$coopMilitaryBountyPreview";
    private static final String ACCEPT = "ACCEPT_MCB";
    private static final String DECLINE = "DECLINE_MCB";
    private static final long MAX_AGE = 120_000;

    record Query(String id, String market, String person, String missionType, String creator, DifficultyChoice difficulty, long seed) {
        Query {
            UUID.fromString(id);
            CareerBoard.word(market, 200);
            CareerBoard.bounded(person, 200);
            if (!CoopVanillaRemnantBounty.knownCreatorId(missionType,creator) || difficulty == null)
                throw new IllegalArgumentException("invalid military bounty request");
        }

        boolean bar() { return person.isEmpty(); }

        String reservation() { return PREVIEW + "." + CareerBoard.hash(coop.compat.CoopNexCommandLedger.json(List.of(market, person, missionType))); }

        String ref() { return "$" + missionType + "_ref"; }
        String difficultyKey() { return "$" + missionType + "_difficulty"; }

        Map<String, Object> wire() {
            return Map.of("id", id, "market", market, "person", person, "missionType", missionType, "creator", creator,
                    "difficulty", difficulty.name(), "seed", Long.toString(seed));
        }

        static Query read(Map<String, Object> body) {
            return new Query((String) body.get("id"), (String) body.get("market"), (String) body.get("person"),
                    (String) body.getOrDefault("missionType","mcb"), (String) body.get("creator"), DifficultyChoice.valueOf((String) body.get("difficulty")),
                    Long.parseLong((String) body.get("seed")));
        }
    }

    private record Preview(String player, Query query, CampaignFleetAPI actor, MarketAPI market, long time,
                           BaseCustomBounty mission, CoopVanillaRemnantBounty.Quote quote,
                           HubMissionBarEventWrapper bar, BaseMissionHub hub) {}

    private final SectorAPI sector;
    private final String host;
    private final LongSupplier now;
    private final BiPredicate<String, String> docked;
    private final Map<String, Preview> previews = new HashMap<>();
    private final HashSet<String> reportedCleanup = new HashSet<>();

    CoopMilitaryBountyOffers(SectorAPI sector, String host, LongSupplier now, BiPredicate<String, String> docked) {
        this.sector = sector;
        this.host = host;
        this.now = now;
        this.docked = docked;
    }

    static Query nativeSelection(InteractionDialogAPI dialog, Map<String, MemoryAPI> memory, boolean bar) {
        var site = dialog == null ? null : dialog.getInteractionTarget();
        var giver = site == null ? null : site.getActivePerson();
        var local = memory == null ? null : memory.get(MemKeys.LOCAL);
        if (giver == null || site.getMarket() == null || local == null || local != giver.getMemoryWithoutUpdate()
                || memory.get(MemKeys.ENTITY) != site.getMemoryWithoutUpdate()) return null;
        String missionType = local.getString("$missionId");
        if (missionType == null || !Set.of("mcb","ucb").contains(missionType)
                || !(local.get("$" + missionType + "_ref") instanceof BaseCustomBounty mission)
                || mission.getPerson() != giver || mission.isBarEvent() != bar) return null;
        DifficultyChoice difficulty;
        try {
            difficulty = DifficultyChoice.valueOf(local.getString("$" + missionType + "_difficulty"));
        } catch (RuntimeException unreadable) {
            return null;
        }
        var quote = CoopVanillaRemnantBounty.quote(mission, difficulty);
        if (quote == null) return null;
        String market = site.getMarket().getId();
        if (bar) {
            if (!(site.getMemoryWithoutUpdate().get("$BarCMD") instanceof BarCMD command)) return null;
            var wrapper = command.getWrapperFor(missionType);
            if (wrapper == null || wrapper.getMission() != mission) return null;
            Long seed = CoopBarSync.readEventSeed(wrapper);
            return seed == null ? null : new Query(UUID.randomUUID().toString(), market, "", missionType, quote.creator(), difficulty, seed);
        }
        var hub = BaseMissionHub.get(giver);
        if (!(hub instanceof BaseMissionHub base) || mission.getHub() != hub) return null;
        var offers = base.getOfferedMissions();
        if (offers == null || !offers.contains(mission)) return null;
        return new Query(UUID.randomUUID().toString(), market, giver.getId(), missionType, quote.creator(), difficulty, 0);
    }

    String prepare(String player, CampaignFleetAPI actor, Query query) {
        advance();
        var previous = previews.get(player);
        if (previous != null && previous.query().equals(query)) return "已核对原版赏金，请在生涯情报中确认";
        if (sector.getPersistentData().containsKey(query.reservation())) return "此处的原版赏金正在确认，请稍后再试";
        if (CoopGuestMilitaryBounty.contracts(sector, player).stream().anyMatch(contract -> query.id().equals(contract.id())))
            return "此原版赏金已登记";
        var market = nearbyMarket(actor, query);
        if (market == null || !docked.test(player, market.getId())
                || nativeSourceBusy(query) || !CoopGuestMilitaryBounty.hasCapacity(sector))
            return "暂无法核对当前原版赏金，请在同一市场稍后重试";
        HubMissionBarEventWrapper bar = null;
        BaseMissionHub hub = null;
        BaseCustomBounty mission = null;
        boolean retained = false;
        try {
            if (query.bar()) {
                bar = liveBar(query.missionType(),query.seed());
                if (bar == null) return "酒馆的原版赏金已变化";
                var separateOffer = new HubMissionBarEventWrapper(query.missionType());
                if (!CoopBarSync.writeEventSeed(separateOffer, query.seed()) || !separateOffer.shouldShowAtMarket(market)
                        || !(separateOffer.getMission() instanceof BaseCustomBounty nativeMission)) {
                    separateOffer.abortMission();
                    return "这一市场当前没有原版军事赏金";
                }
                mission = nativeMission;
                mission.createAndAbortIfFailed(market, true);
            } else {
                var person = contact(market, query.person());
                if (person == null || person.getMemoryWithoutUpdate().contains(query.ref())) return "原版军事联系人暂不可用";
                hub = new MilitaryHub(person,query.missionType());
                hub.updateOfferedMissions(null, Map.of(MemKeys.LOCAL, Global.getFactory().createMemory(),
                        MemKeys.ENTITY, market.getPrimaryEntity().getMemoryWithoutUpdate()));
                var offered = hub.getOfferedMissions();
                if (offered.size() != 1 || !(offered.get(0) instanceof BaseCustomBounty nativeMission))
                    return "原版联系人当前没有可接取的军事赏金";
                mission = nativeMission;
            }
            if (mission.isMissionCreationAborted() || mission.getPerson().getMarket() != market)
                return "原版委托未生成，请刷新";
            var quote = CoopVanillaRemnantBounty.quote(mission, query.difficulty());
            if (quote == null)
                return "房主当前的原版报价已变化，请重新打开赏金列表";
            var fleets = CoopVanillaRemnantBounty.offeredFleets(mission);
            if (fleets.size() != 3 || !fleets.contains(quote.data().fleet) || !reserve(query.reservation(), mission, query.id(), fleets))
                return "原版目标暂不可用";
            if (previous != null) clearOffer(previous);
            previews.put(player, new Preview(player, query, actor, market, now.getAsLong(), mission, quote, bar, hub));
            retained = true;
            return "已核对原版赏金，请在生涯情报中确认";
        } catch (RuntimeException | LinkageError unavailable) {
            if (sector.getImportantPeople() != null) sector.getImportantPeople().resetExcludeFromGetPerson();
            CoopLog.warn(getClass(), "Original military bounty is unavailable", unavailable);
            return "暂无法核对原版军事赏金";
        } finally {
            if (!retained) discardFailedPreview(query, mission, hub);
        }
    }

    private void discardFailedPreview(Query query, BaseCustomBounty mission, BaseMissionHub hub) {
        if (mission == null && hub != null && hub.getPerson().getMemoryWithoutUpdate().get(query.ref()) instanceof BaseCustomBounty orphan
                && orphan.getHub() == hub) mission = orphan;
        if (mission == null) return;
        if (sector.getPersistentData().get(query.reservation()) instanceof List<?> row && row.size() == 3
                && row.get(0) == mission && query.id().equals(row.get(1))) {
            clearReservation(query.reservation());
        } else {
            abortUnaccepted(mission);
        }
    }

    boolean reserve(String reservation, BaseCustomBounty mission, String query, List<CampaignFleetAPI> fleets) {
        if (fleets.stream().anyMatch(fleet -> (!fleet.isStationMode() && fleet.hasTag(Tags.NON_CLICKABLE))
                || fleet.getMemoryWithoutUpdate().contains(PREVIEW_FLEET))) return false;
        var data = sector.getPersistentData();
        if (data.putIfAbsent(reservation, List.of(mission, query, new ArrayList<>(fleets))) != null) return false;
        // Record the ownership before touching the native fleet so rollback can be repeated.
        for (var fleet : fleets) {
            // Native station bounties point to existing world entities. A preview must not disable docking or combat.
            if (fleet.isStationMode()) continue;
            fleet.getMemoryWithoutUpdate().set(PREVIEW_FLEET, query);
            fleet.addTag(Tags.NON_CLICKABLE);
        }
        return true;
    }

    List<CareerBoard.Card> cards(String player) {
        var cards = new ArrayList<CareerBoard.Card>();
        var offer = previews.get(player);
        if (offer != null && valid(offer)) cards.add(card(offer));
        for (var contract : CoopGuestMilitaryBounty.contracts(sector, player)) {
            String state = switch (contract.state()) {
                case "ACTIVE" -> "已接取";
                case "VICTORY" -> "已确认击毁，等待战后结算";
                case "PAID" -> "原版任务已完成，报酬已登记";
                default -> "委托结束";
            };
            cards.add(CareerBoard.Card.of(PREFIX + contract.id(), 5, "原版军事赏金",
                    "目标 " + contract.target() + " · " + contract.credits() + " 星币",
                    player, contract.target(), state, contract.state(), List.of()));
        }
        return cards;
    }

    private static CareerBoard.Card card(Preview offer) {
        var fleet = offer.quote().data().fleet;
        String description = fleet.getName() + " · " + offer.quote().data().system.getName() + " · "
                + offer.quote().credits() + " 星币";
        return CareerBoard.Card.of(PREFIX + offer.query().id(), 5, "ucb".equals(offer.query().missionType()) ? "原版地下赏金" : "原版军事赏金", description, offer.player(),
                fleet.getId(), "待本人确认", offer.query().id(), List.of(
                        new CareerBoard.Choice(ACCEPT, "接取这份赏金"), new CareerBoard.Choice(DECLINE, "拒绝")));
    }

    String select(String player, CareerBoard.Card card, String choice) {
        var offer = previews.get(player);
        if (offer == null || !valid(offer) || !card(offer).equals(card)
                || !List.of(ACCEPT, DECLINE).contains(choice)) return "原版报价已变化，请刷新";
        if (DECLINE.equals(choice)) {
            clearOffer(offer);
            return "已拒绝报价";
        }
        var selectedTarget = offer.quote().data().fleet;
        if ((selectedTarget.isStationMode() && !selectedTarget.isAlive()) || selectedTarget.getFlagship() == null
                || CoopGuestMilitaryBounty.authoredTarget(sector, host, selectedTarget.getId())) {
            clearOffer(offer);
            return "目标已被接取或失效，请刷新";
        }
        var mission = offer.mission();
        var person = mission.getPerson();
        if (nativeSourceBusy(offer.query()) || Global.getFactory() == null || person.getMarket() != offer.market()
                || !CoopGuestMilitaryBounty.hasCapacity(sector)) return "原版赏金暂不可接取，请稍后重试";
        var local = Global.getFactory().createMemory();
        local.set(offer.query().difficultyKey(), offer.query().difficulty().name());
        var memory = Map.of(MemKeys.LOCAL, local, MemKeys.ENTITY, offer.market().getPrimaryEntity().getMemoryWithoutUpdate());
        boolean registered = false;
        try {
            if (offer.bar() != null) mission.accept(null, memory);
            else offer.hub().accept(null, memory, offer.query().missionType());
            registered = CoopGuestMilitaryBounty.register(sector, offer.query().id(), host, player, mission, offer.quote());
            if (registered && offer.bar() != null && liveBar(offer.query().missionType(),offer.query().seed()) == offer.bar())
                BarEventManager.getInstance().notifyWasInteractedWith(offer.bar());
        } catch (RuntimeException | LinkageError unreadable) {
            CoopLog.warn(getClass(), "Original military bounty acceptance requires readback", unreadable);
        } finally {
            if (mission.getCurrentStage() != null && !registered) CoopGuestMilitaryBounty.disableHostAwards(mission);
            clearOffer(offer);
        }
        return registered ? "已接取原版军事赏金" : "原版接取状态待核对";
    }

    void advance() {
        for (var offer : List.copyOf(previews.values())) {
            if (!valid(offer)) clearOffer(offer);
        }
        var active = new HashSet<String>();
        previews.values().forEach(offer -> active.add(offer.query().reservation()));
        for (String reservation : List.copyOf(sector.getPersistentData().keySet())) {
            if (isReservation(reservation) && !active.contains(reservation)) clearReservation(reservation);
        }
    }

    void clear() {
        previews.clear();
        for (String reservation : List.copyOf(sector.getPersistentData().keySet())) {
            if (isReservation(reservation)) clearReservation(reservation);
        }
    }

    private static boolean isReservation(String key) {
        return PREVIEW.equals(key) || key.startsWith(PREVIEW + ".");
    }

    private void clearOffer(Preview offer) {
        previews.remove(offer.player(), offer);
        clearReservation(offer.query().reservation());
    }

    private void clearReservation(String reservation) {
        if (Global.getSector() != sector) return;
        var data = sector.getPersistentData();
        var saved = data.get(reservation);
        if (!(saved instanceof List<?> row) || row.size() != 3
                || !(row.get(0) instanceof BaseCustomBounty mission) || !(row.get(1) instanceof String query)
                || !(row.get(2) instanceof List<?> fleets)) {
            data.remove(reservation, saved);
            reportedCleanup.remove(reservation);
            return;
        }
        try {
            for (var item : fleets) {
                if (!(item instanceof CampaignFleetAPI fleet)) continue;
                var memory = fleet.getMemoryWithoutUpdate();
                if (memory != null && query.equals(memory.get(PREVIEW_FLEET))) {
                    fleet.removeTag(Tags.NON_CLICKABLE);
                    memory.unset(PREVIEW_FLEET);
                }
            }
            abortUnaccepted(mission);
            data.remove(reservation, saved);
            reportedCleanup.remove(reservation);
        } catch (RuntimeException | LinkageError unavailable) {
            if (reportedCleanup.add(reservation))
                CoopLog.warn(getClass(), "Original military bounty preview cleanup will retry", unavailable);
        }
    }

    private static void abortUnaccepted(BaseCustomBounty mission) {
        if (mission.getCurrentStage() != null || mission.isMissionCreationAborted()) return;
        var giver = mission.getPerson();
        var memory = giver == null ? null : giver.getMemoryWithoutUpdate();
        String ref = "$" + mission.getMissionId() + "_ref";
        Object newer = memory == null ? null : memory.get(ref);
        if (newer == null || newer == mission) {
            mission.abort();
            return;
        }
        float expires = memory.getExpire(ref);
        try {
            mission.abort();
        } finally {
            if (!memory.contains(ref)) {
                if (expires > 0) memory.set(ref, newer, expires);
                else memory.set(ref, newer);
            }
        }
    }

    private boolean valid(Preview offer) {
        long elapsed = now.getAsLong() - offer.time();
        return elapsed >= 0 && elapsed < MAX_AGE && CoopGuestMirrorHandle.current(offer.player()) == offer.actor()
                && nearbyMarket(offer.actor(), offer.query()) == offer.market()
                && sourceStillAvailable(offer)
                && offer.quote().equals(CoopVanillaRemnantBounty.quote(offer.mission(), offer.query().difficulty()));
    }

    private boolean sourceStillAvailable(Preview offer) {
        var query = offer.query();
        return query.bar() ? liveBar(query.missionType(), query.seed()) == offer.bar()
                : contact(offer.market(), query.person()) == offer.mission().getPerson();
    }

    private MarketAPI nearbyMarket(CampaignFleetAPI actor, Query query) {
        if (actor == null || !actor.isAlive() || actor.getBattle() != null || sector.getEconomy() == null) return null;
        var port = sector.getEconomy().getMarket(query.market());
        return port != null && port.isInEconomy() && NativeCareerMissions.near(actor, port.getPrimaryEntity()) ? port : null;
    }

    private HubMissionBarEventWrapper liveBar(String missionType,long seed) {
        var pool = PortsideBarData.getInstance();
        if (pool == null) return null;
        for (var event : pool.getEvents()) {
            if (event.getClass() == HubMissionBarEventWrapper.class && event instanceof HubMissionBarEventWrapper bar
                    && missionType.equals(bar.getSpecId())
                    && Objects.equals(CoopBarSync.readEventSeed(bar), seed)) return bar;
        }
        return null;
    }

    private PersonAPI contact(MarketAPI market, String id) {
        if (sector.getImportantPeople() == null) return null;
        var person = sector.getImportantPeople().getPerson(id);
        if (person == null || !id.equals(person.getId()) || person.getMarket() != market
                || person.getMemoryWithoutUpdate().getBoolean(BaseMissionHub.CONTACT_SUSPENDED)) return null;
        var contact = ContactIntel.getContactIntel(person);
        return contact != null && !contact.isEnding() && !contact.isEnded()
                && List.of(ContactIntel.ContactState.PRIORITY, ContactIntel.ContactState.NON_PRIORITY).contains(contact.getState())
                ? person : null;
    }

    private boolean nativeSourceBusy(Query query) {
        var ui = sector.getCampaignUI();
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        var target = dialog == null ? null : dialog.getInteractionTarget();
        var market = target == null ? null : target.getMarket();
        if (market == null || !query.market().equals(market.getId())) return false;
        if (query.bar()) return target.getMemoryWithoutUpdate().get("$BarCMD") instanceof BarCMD;
        var person = target.getActivePerson();
        return person != null && query.person().equals(person.getId());
    }

    private static final class MilitaryHub extends BaseMissionHub {
        private final String missionType;
        private MilitaryHub(PersonAPI person, String missionType) {
            super(person);
            this.missionType = missionType;
        }

        @Override public void updateMissionCreatorsFromSpecs() {
            var spec = getMissionsForPerson(getPerson()).stream().filter(item -> missionType.equals(item.getMissionId())).findFirst();
            if (spec.isEmpty()) {
                creators.forEach(creator -> creator.setActive(false));
            } else if (creators.isEmpty()) {
                creators.add(new BaseHubMissionCreator(spec.get()));
            }
        }
    }
}
