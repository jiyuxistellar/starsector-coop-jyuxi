package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.listeners.FleetEventListener;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.BaseIntelPlugin;
import com.fs.starfarer.api.impl.campaign.intel.SystemBountyIntel;
import com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathBaseIntel;
import com.fs.starfarer.api.ui.SectorMapAPI;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import coop.campaign.CoopMarketIds;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;
import coop.util.CoopLog;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static coop.compat.CoopNexCommandLedger.json;

/** Public descriptions of the original area bounty listeners. The guest Intel cannot pay a wallet. */
public final class CoopRegionalBountyIntel extends BaseIntelPlugin {
    private static final int MAX_OFFERS = 128;
    enum Kind { SYSTEM, COMMERCE, FACTION, PATHER_BASE }

    record Offer(String id, Kind kind, String title, String issuer, String body, float rate, float days) {
        Offer {
            if (id == null || id.isBlank() || id.length() > 64 || title == null || title.length() > 512
                    || issuer == null || issuer.isBlank() || issuer.length() > 180 || body == null || body.length() > 512
                    || !Float.isFinite(rate) || rate <= 0f || rate > (kind == Kind.PATHER_BASE ? 100_000_000f : 1_000_000f)
                    || !Float.isFinite(days) || days > 1_000_000f || (kind == Kind.COMMERCE ? days != -1f : days < 0f)) {
                throw new IllegalArgumentException("regional bounty description");
            }
        }

        List<String> wire() {
            return List.of(id, kind.name(), title, issuer, body, Float.toHexString(rate), Float.toHexString(days));
        }

        static Offer parse(Object raw) {
            if (!(raw instanceof List<?> row) || row.size() != 7 || row.stream().anyMatch(value -> !(value instanceof String)))
                throw new IllegalArgumentException("regional bounty fields");
            return new Offer((String) row.get(0), Kind.valueOf((String) row.get(1)), (String) row.get(2), (String) row.get(3),
                    (String) row.get(4), Float.valueOf((String) row.get(5)), Float.valueOf((String) row.get(6)));
        }
    }

    private String description;
    private transient Offer cached;

    private CoopRegionalBountyIntel(Offer offer) { update(offer); }

    private void update(Offer offer) {
        cached = offer;
        description = json(offer.wire());
    }

    private Offer offer() {
        if (cached == null) cached = Offer.parse(CoopJson.parse(description));
        return cached;
    }

    public static String snapshot(SectorAPI sector) {
        var offers = new ArrayList<List<String>>();
        var entries = sector.getIntelManager().getIntel();
        if (entries == null) return "[]";
        for (var intel : entries) {
            try {
                Offer offer;
                if (intel instanceof LuddicPathBaseIntel base) offer = CoopPatherBaseBounty.describe(sector, base);
                else if (!CoopRegionalBounties.isPublicBounty(intel)) continue;
                else if (intel instanceof SystemBountyIntel bounty) offer = systemOffer(sector, bounty);
                else offer = CoopRegionalBounties.factionOffer(sector, intel);
                if (offer != null) offers.add(offer.wire());
            } catch (IllegalArgumentException unavailable) {
                CoopLog.warn(CoopRegionalBountyIntel.class, "Could not describe one public regional bounty", unavailable);
            }
            if (offers.size() == MAX_OFFERS) break;
        }
        return json(offers);
    }

    private static Offer systemOffer(SectorAPI sector, SystemBountyIntel bounty) {
        var market = CoopRegionalBounties.activeSystemMarket(bounty);
        if (market == null || !bounty.isPlayerVisible() || bounty.getFactionForUIColors() == null) return null;
        String id = CoopRegionalBounties.id(sector, bounty);
        if (id.isEmpty()) return null;
        var kind = bounty.isCommerceMode() ? Kind.COMMERCE : Kind.SYSTEM;
        String body = "";
        var primary = market.getPrimaryEntity();
        if (primary != null) {
            var world = CoopWorldIdentityRegistry.currentOrNull(sector);
            try { body = world == null ? primary.getId() : world.entityKey(primary); }
            catch (IllegalArgumentException unavailable) { /* The source can still be listed by its native name. */ }
        }
        float days = kind == Kind.COMMERCE ? -1f : Math.max(0f, bounty.getDuration() - bounty.getElapsedDays());
        String title = (kind == Kind.COMMERCE ? "商业赏金 · " : "系统赏金 · ") + market.getName();
        return new Offer(id, kind, title, bounty.getFactionForUIColors().getId(), body == null ? "" : body,
                bounty.getBaseBounty(), days);
    }

    public static void reconcile(SectorAPI sector, String snapshot) {
        if (snapshot.length() > 240_000 || !(CoopJson.parse(snapshot) instanceof List<?> input) || input.size() > MAX_OFFERS)
            throw new IllegalArgumentException("regional bounty snapshot size");
        var desired = new ArrayList<Offer>(input.size());
        var ids = new HashSet<String>();
        for (var value : input) {
            var offer = Offer.parse(value);
            if (!ids.add(offer.id())) throw new IllegalArgumentException("duplicate regional bounty identity");
            desired.add(offer);
        }
        suppressNative(sector);
        var manager = sector.getIntelManager();
        var existing = new HashMap<String,CoopRegionalBountyIntel>();
        var live = manager.getIntel();
        for (var intel : live == null ? List.<IntelInfoPlugin>of() : new ArrayList<>(live)) {
            if (intel instanceof CoopRegionalBountyIntel mirror && existing.putIfAbsent(mirror.offer().id(), mirror) != null)
                manager.removeIntel(mirror);
        }
        for (var offer : desired) {
            var mirror = existing.remove(offer.id());
            if (mirror == null) manager.addIntel(new CoopRegionalBountyIntel(offer), true);
            else mirror.update(offer);
        }
        for (var stale : existing.values()) manager.removeIntel(stale);
    }

    public static void suppressNative(SectorAPI sector) {
        var manager = sector.getIntelManager();
        if (manager == null) return;
        var nativeIntel = new LinkedHashSet<IntelInfoPlugin>();
        var known = manager.getIntel();
        var queued = manager.getCommQueue();
        if (known != null) nativeIntel.addAll(known);
        if (queued != null) nativeIntel.addAll(queued);
        var listeners = sector.getListenerManager();
        if (listeners != null) {
            var fleetListeners = listeners.getListeners(FleetEventListener.class);
            if (fleetListeners != null) for (var listener : fleetListeners) {
                if (listener instanceof IntelInfoPlugin intel) nativeIntel.add(intel);
            }
        }
        for (var intel : nativeIntel) {
            if (!CoopRegionalBounties.isPublicBounty(intel) || !(intel instanceof BaseIntelPlugin b)) continue;
            try {
                if (!b.isEnding() && !b.isEnded()) b.endImmediately();
            } catch (RuntimeException | LinkageError failure) {
                CoopLog.warn(CoopRegionalBountyIntel.class, "Could not end a local legacy regional bounty", failure);
            }
            if (listeners != null) listeners.removeListener(b);
            sector.removeScript(b);
            sector.removeTransientScript(b);
            manager.removeIntel(b);
        }
    }

    public static void clear(SectorAPI sector) {
        if (sector == null || sector.getIntelManager() == null || sector.getIntelManager().getIntel() == null) return;
        var manager = sector.getIntelManager();
        for (var intel : new ArrayList<>(manager.getIntel())) {
            if (intel instanceof CoopRegionalBountyIntel) manager.removeIntel(intel);
        }
    }

    @Override public String getName() { return offer().title(); }

    @Override public Set<String> getIntelTags(SectorMapAPI map) {
        var tags = new HashSet<>(super.getIntelTags(map));
        tags.add(Tags.INTEL_BOUNTY);
        tags.add(offer().issuer());
        return tags;
    }

    @Override public SectorEntityToken getMapLocation(SectorMapAPI map) {
        var offer = offer();
        var sector = Global.getSector();
        if (offer.body().isEmpty()) return null;
        if (offer.kind() == Kind.PATHER_BASE) {
            var market = CoopMarketIds.market(sector, offer.body());
            return market == null ? null : market.getPrimaryEntity();
        }
        return CoopWorldIdentityRegistry.resolveEntity(sector, offer.body());
    }

    @Override public void createIntelInfo(TooltipMakerAPI info, ListInfoMode mode) { info.addPara(getName(), 0); }

    @Override public void createSmallDescription(TooltipMakerAPI info, float width, float height) {
        var offer = offer();
        if (offer.kind() == Kind.PATHER_BASE) info.addPara("悬赏 " + (int) offer.rate() + " 信用点", 10);
        else info.addPara("基准赏金 " + (int) offer.rate() + " 信用点／护卫舰", 10);
        if (offer.days() >= 0f) info.addPara("剩余 " + (long) Math.ceil(offer.days()) + " 天", 5);
    }
}
