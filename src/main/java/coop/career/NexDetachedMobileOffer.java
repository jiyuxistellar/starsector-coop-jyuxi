package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMissionCreator;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMission;
import coop.fleet.CoopGuestMirrorHandle;
import coop.util.CoopLog;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/** Opens the stock hub for a present guest while the authority is outside a native interaction. */
final class NexDetachedMobileOffer {
    static final String REQUEST = "REQUEST";
    static final String MISSION = "nex_remcb";
    static final String REF = "$" + MISSION + "_ref";
    static final String DIFFICULTY = "$" + MISSION + "_difficulty";
    private static final String SAVED = "coop.nex.guestMobileBountyPreview.v1";
    private static final String HUBS = "coop.nex.guestMobileBountyHubs.v1";
    private static final long WINDOW = TimeUnit.SECONDS.toNanos(60);
    private final SectorAPI sector;
    private final Function<CampaignFleetAPI, Context> contact;
    private final Function<PersonAPI, BaseMissionHub> createHub;
    private final Map<String, Request> requests = new HashMap<>();
    private Prepared prepared;

    record Context(PersonAPI person, SectorEntityToken port, BaseMissionHub hub) { }
    private record Request(CampaignFleetAPI actor, Context context, String revision) { }
    record Prepared(String owner, CampaignFleetAPI actor, Context context, BaseMissionHub hub, BaseCustomBounty bounty,
                    List<HubMission> batch, long at, String revision) { }

    NexDetachedMobileOffer(SectorAPI sector) {
        this.sector = sector;
        this.contact = this::context;
        this.createHub = GuestHub::new;
    }

    NexDetachedMobileOffer(SectorAPI sector, Function<CampaignFleetAPI, Context> contact,
                           Function<PersonAPI, BaseMissionHub> createHub) {
        this.sector = sector;
        this.contact = contact;
        this.createHub = createHub;
    }

    CareerBoard.Card requestCard(String player, CampaignFleetAPI actor, String prefix) {
        if (prepared != null) return null;
        Context live = contact.apply(actor);
        if (live == null || live.person().getMemoryWithoutUpdate().contains(REF)) {
            requests.remove(player);
            return null;
        }
        var request = requests.get(player);
        if (request == null || actor != request.actor() || !live.equals(request.context())) {
            if (requests.size() >= 32) requests.clear();
            request = new Request(actor, live, UUID.randomUUID().toString());
            requests.put(player, request);
        }
        return new CareerBoard.Card(prefix + "request", 11, "异响 · 查询移动舰队赏金", "向同一市场的原生联系人查询委托",
                player, live.port().getId(), "可查询", request.revision(), List.of(new CareerBoard.Choice(REQUEST, "查询原生赏金")));
    }

    String open(String player, CampaignFleetAPI actor, CareerBoard.Card card) {
        var live = contact.apply(actor);
        var request = requests.get(player);
        if (prepared != null || request == null || actor != request.actor()
                || live == null || !live.equals(request.context()) || !request.revision().equals(card.revision())
                || live.person().getMemoryWithoutUpdate().contains(REF)) {
            return "联系人或原生委托状态已变化，请刷新";
        }
        var memory = live.person().getMemoryWithoutUpdate();
        if (Global.getFactory() == null) return "当前无法打开个人委托";
        Map<String, MemoryAPI> scope = Map.of(MemKeys.LOCAL, Global.getFactory().createMemory(),
                MemKeys.ENTITY, live.port().getMemoryWithoutUpdate());
        requests.clear();
        BaseMissionHub hub = guestHub(player, live.person());
        if (hub == null || hub == live.hub() || hasOffers(hub)) return "当前无法打开个人委托";
        try {
            hub.updateOfferedMissions(null, scope);
            var batch = List.copyOf(hub.getOfferedMissions());
            var eligible = batch.stream().filter(mission -> MISSION.equals(mission.getMissionId())).toList();
            if (eligible.size() == 1 && eligible.get(0) instanceof BaseCustomBounty bounty
                    && CoopGuestRemnantBounty.nativeContract(bounty) && bounty.getHub() == hub
                    && bounty.getPerson() == live.person() && memory.get(REF) == bounty) {
                sector.getPersistentData().put(SAVED, new ArrayList<>(batch));
                // Keep speculative fleets in the guest hub. Stock contact interactions can still open.
                memory.unset(REF);
                prepared = new Prepared(player, actor, live, hub, bounty, batch, System.nanoTime(), UUID.randomUUID().toString());
                return "已查询原生赏金，可以选择舰队目标";
            }
        } catch (RuntimeException | LinkageError ex) {
            if (sector.getImportantPeople() != null) sector.getImportantPeople().resetExcludeFromGetPerson();
            CoopLog.warn(getClass(), "Dissonant's native contact offered no usable guest contract", ex);
        }
        var failed = new ArrayList<HubMission>();
        if (hasOffers(hub)) failed.addAll(hub.getOfferedMissions());
        // The creator can set the reference before a later generation step throws and before the hub lists it.
        if (memory.get(REF) instanceof BaseCustomBounty orphan && CoopGuestRemnantBounty.nativeContract(orphan)
                && orphan.getHub() == hub && failed.stream().noneMatch(item -> item == orphan)) failed.add(orphan);
        abort(hub, failed);
        sector.getPersistentData().remove(SAVED);
        return "异响当前没有可接取的原生移动赏金";
    }

    Prepared current(String player, CampaignFleetAPI actor) {
        var offer = prepared;
        if (offer == null || !player.equals(offer.owner()) || actor != offer.actor()
                || System.nanoTime() - offer.at() >= WINDOW) return null;
        var context = contact.apply(actor);
        if (!offer.context().equals(context) || !hasOffers(offer.hub())
                || !offer.hub().getOfferedMissions().contains(offer.bounty())
                || context.person().getMemoryWithoutUpdate().contains(REF)) return null;
        return offer;
    }

    boolean arm(String player, CampaignFleetAPI actor, BaseCustomBounty bounty) {
        var offer = current(player, actor);
        if (offer == null || offer.bounty() != bounty) return false;
        var memory = offer.context().person().getMemoryWithoutUpdate();
        memory.set(REF, bounty);
        return memory.get(REF) == bounty;
    }

    void advance() {
        if (prepared == null) {
            if (!nativeDialogOpen() && sector.getPersistentData().containsKey(SAVED)) dismiss();
            return;
        }
        if (System.nanoTime() - prepared.at() >= WINDOW
                || CoopGuestMirrorHandle.current(prepared.owner()) != prepared.actor()
                || current(prepared.owner(), prepared.actor()) == null) dismiss();
    }

    void dismiss() {
        requests.clear();
        if (Global.getSector() != sector) return;
        var raw = sector.getPersistentData().remove(SAVED);
        var existing = prepared;
        prepared = null;
        if (existing != null) abort(existing.hub(), existing.batch());
        else if (raw instanceof List<?> batch) {
            for (var item : batch) {
                if (item instanceof HubMission mission && mission.getHub() instanceof BaseMissionHub hub)
                    abort(hub, List.of(mission));
            }
        }
    }

    private void abort(BaseMissionHub hub, List<HubMission> batch) {
        for (var mission : batch) {
            if (sector.getIntelManager() == null || !(mission instanceof BaseHubMission intel) || intel.getCurrentStage() != null
                    || sector.getIntelManager().hasIntel(intel) || !MISSION.equals(mission.getMissionId())) continue;
            var memory = hub.getPerson().getMemoryWithoutUpdate();
            Object prior = memory.get(REF);
            float expiration = prior == null || prior == mission ? 0 : memory.getExpire(REF);
            try {
                mission.abort();
                if (hasOffers(hub)) hub.getOfferedMissions().removeIf(offer -> offer == mission);
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(getClass(), "Could not close a discarded native contact preview", ex);
            } finally {
                // Stock abort unsets the ref unconditionally. Keep a newer native conversation's reference.
                if (prior != null && prior != mission && !memory.contains(REF)) {
                    if (expiration > 0) memory.set(REF, prior, expiration);
                    else memory.set(REF, prior);
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private BaseMissionHub guestHub(String player, PersonAPI person) {
        var data = sector.getPersistentData();
        var hubs = (Map<String, BaseMissionHub>) data.computeIfAbsent(HUBS, ignored -> new HashMap<String, BaseMissionHub>());
        var existing = hubs.get(player);
        if (existing != null && existing.getPerson() == person) return existing;
        if (existing == null && hubs.size() >= 32) return null;
        var hub = createHub.apply(person);
        hubs.put(player, hub);
        return hub;
    }

    private static final class GuestHub extends BaseMissionHub {
        private GuestHub(PersonAPI person) { super(person); }

        @Override public void updateMissionCreatorsFromSpecs() {
            var eligible = getMissionsForPerson(getPerson()).stream().filter(spec -> MISSION.equals(spec.getMissionId())).findFirst();
            if (eligible.isEmpty()) {
                for (var creator : creators) creator.setActive(false);
                return;
            }
            if (creators.isEmpty()) creators.add(new BaseHubMissionCreator(eligible.get()));
            for (var creator : creators) creator.setActive(true);
        }
    }

    private Context context(CampaignFleetAPI actor) {
        if (actor == null || !actor.isAlive() || actor.getBattle() != null || !NexInvasionReceipts.enabled(sector)
                || nativeDialogOpen() || sector.getEconomy() == null || sector.getImportantPeople() == null
                || sector.getClock() == null || sector.getIntelManager() == null) return null;
        PersonAPI person = sector.getImportantPeople().getPerson("nex_dissonant");
        if (person == null || !"nex_dissonant".equals(person.getId()) || person.getFaction() == null
                || !"remnant".equals(person.getFaction().getId()) || person.getMarket() == null
                || !person.getMarket().isInEconomy() || sector.getEconomy().getMarket(person.getMarket().getId()) != person.getMarket()
                || !NativeCareerMissions.near(actor, person.getMarket().getPrimaryEntity())
                || !(BaseMissionHub.get(person) instanceof BaseMissionHub hub) || hub.getPerson() != person
                || person.getMemoryWithoutUpdate().getBoolean(BaseMissionHub.CONTACT_SUSPENDED)) return null;
        ContactIntel contact = ContactIntel.getContactIntel(person);
        if (contact == null || contact.isEnded() || contact.isEnding()
                || !List.of(ContactIntel.ContactState.PRIORITY, ContactIntel.ContactState.NON_PRIORITY).contains(contact.getState())) return null;
        return new Context(person, person.getMarket().getPrimaryEntity(), hub);
    }

    private boolean nativeDialogOpen() {
        return sector.getCampaignUI() == null || sector.getCampaignUI().getCurrentInteractionDialog() != null;
    }

    private static boolean hasOffers(BaseMissionHub hub) {
        return hub.getOfferedMissions() != null && !hub.getOfferedMissions().isEmpty();
    }
}
