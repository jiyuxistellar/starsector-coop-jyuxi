package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.fleets.EconomyFleetAssignmentAI.EconomyRouteData;
import com.fs.starfarer.api.impl.campaign.fleets.EconomyFleetRouteManager;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAReturnHamatsu;
import com.fs.starfarer.api.impl.campaign.rulecmd.KantaCMD;
import com.fs.starfarer.api.impl.campaign.world.TTBlackSite;
import coop.colony.CoopColonyProvenance;
import coop.fleet.CoopGuestMirrorHandle;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import static coop.career.HamatsuEscrowTest.ship;
import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

final class HamatsuKantaTest {
    @Test
    void actualOwnerPaysMeetsGiftsAndContinuesAfterSeparateReloads() throws Exception {
        var oldSector = Global.getSector();
        var oldFactory = Global.getFactory();
        var oldSettings = Global.getSettings();
        Global.setFactory(AcademyMainStoryTest.bairdFactory());
        try {
            var f = new AcademyMainStoryTest.Fixture(true);
            f.enableNativeChapterStarts();
            var den = f.sites.port(HamatsuKanta.DEN);
            var callisto = f.sector.getImportantPeople().getPerson(People.IBRAHIM).getMarket();
            f.sites.postholders.put(callisto.getId(), List.of(f.sector.getImportantPeople().getPerson(People.IBRAHIM)));
            var a = new HamatsuEscrowTest.Guest(f, den.getPrimaryEntity());
            var escort = ship("escort", "wolf");
            var original = ship(TTBlackSite.HAMATSU_ID, "venture");
            var fake = ship(TTBlackSite.HAMATSU_ID, "wolf");
            var variant = original.getVariant();
            a.ships.addAll(List.of(escort, original));
            dock(f, a, den);
            f.position("B", den.getPrimaryEntity(), den.getId());
            var transfers = f.transfers;
            var authority = f.authority(transfers);
            authority.scan();
            var mission = assertInstanceOf(GAReturnHamatsu.class, f.global.get("$gaRH_ref"));
            String id = NativeCareerMissions.savedIdentity(f.sector, mission);
            String cardId = HamatsuKanta.CARD + id;
            assertFalse(hasCard(authority, "A", cardId));
            var home = colony(f, "owner-home", "A");
            var other = colony(f, "guest-two-home", "B");
            var host = colony(f, "host-home", "H");
            home.addCondition(Conditions.PIRATE_ACTIVITY);
            other.addCondition(Conditions.PIRATE_ACTIVITY);
            host.addCondition(Conditions.PIRATE_ACTIVITY);
            var quote = f.card(authority, "A", cardId);
            assertFalse(hasCard(authority, "B", cardId));
            assertFalse(hasCard(authority, "H", cardId));
            assertTrue(f.board(authority).apply("B", "spoof", quote.id(), quote.revision(), "ASK").contains("变化"));
            f.berths.put("A", callisto.getId());
            assertTrue(f.board(authority).apply("A", "outside", quote.id(), quote.revision(), "ASK").contains("变化"));
            dock(f, a, den);

            f.perform(authority, "A", f.card(authority, "A", cardId), "ASK", "10,000");
            f.perform(authority, "A", f.card(authority, "A", cardId), "PAY", "付款");
            authority.scan();
            var noFunds = only(transfers, "fee");
            assertEquals("REFUSED", a.apply("A", noFunds));
            transfers.acknowledge("A", noFunds.id(), "REFUSED");
            authority.scan();
            a.credits.set(36_000f);
            f.perform(authority, "A", f.card(authority, "A", cardId), "PAY", "付款");
            authority.scan();
            var payment = only(transfers, "fee");
            assertEquals("APPLIED", a.apply("A", payment));
            assertEquals(26_000f, a.credits.get());
            CoopGuestMirrorHandle.clearIfSame("A", a.fleet);
            transfers = new CareerTransfers(f.save, "room");
            authority = f.authority(transfers);
            acknowledge(transfers, a, payment);
            authority.scan();
            assertFalse(hasCard(authority, "A", cardId));
            f.campaignDay.set(2);
            dock(f, a, den);
            f.perform(authority, "A", f.card(authority, "A", cardId), "MEET", "面见");
            authority.scan();
            acknowledge(transfers, a, only(transfers, "meet"));
            authority.scan();
            assertTrue(a.characterMemory.getBoolean("$metKanta"));
            assertFalse(f.characterMemory.getBoolean("$metKanta"));
            var giftCard = f.card(authority, "A", cardId);
            a.ships.set(1, fake);
            assertTrue(f.board(authority).apply("A", "wrong-hull", giftCard.id(), giftCard.revision(), "GIVE").contains("变化"));
            a.ships.set(1, original);
            a.ships.remove(escort);
            assertTrue(f.card(authority, "A", cardId).choices().isEmpty());
            a.ships.add(0, escort);
            f.perform(authority, "A", f.card(authority, "A", cardId), "GIVE", "原舰");
            authority.scan();
            var hold = only(transfers, "hold");
            assertEquals("APPLIED", a.apply("A", hold));
            CoopGuestMirrorHandle.clearIfSame("A", a.fleet);
            transfers = new CareerTransfers(f.save, "room");
            authority = f.authority(transfers);
            transfers.acknowledge("A", hold.id(), "APPLIED");
            authority.scan();
            authority.scan();
            acknowledge(transfers, a, only(transfers, "return"));
            authority.scan();
            assertSame(original, a.ships.get(1));
            assertSame(variant, a.ships.get(1).getVariant());
            assertEquals(26_000f, a.credits.get());
            assertEquals(GAReturnHamatsu.Stage.RETURN_HAMATSU, mission.getCurrentStage());

            dock(f, a, den);
            f.perform(authority, "A", f.card(authority, "A", cardId), "GIVE", "原舰");
            Global.setSector(a.sector);
            ContactIntel.addPotentialContact(1f, a.ibrahim, callisto, null);
            var contact = ContactIntel.getContactIntel(a.ibrahim);
            assertNotNull(contact);
            Global.setSector(f.sector);
            authority.scan();
            acknowledge(transfers, a, only(transfers, "hold"));
            authority.scan();
            authority.scan();
            acknowledge(transfers, a, only(transfers, "gift"));
            authority.scan();
            assertEquals(GAReturnHamatsu.Stage.FAILED, mission.getCurrentStage());
            assertFalse(mission.getResult().success);
            assertFalse(f.global.getBoolean("$gaRH_missionCompleted"));
            assertTrue(a.global.getBoolean("$gaveHamatsuToKanta"));
            assertFalse(f.global.getBoolean("$gaveHamatsuToKanta"));
            assertEquals(-1f, a.reputation.get(People.IBRAHIM));
            assertEquals(ContactIntel.ContactState.LOST_CONTACT, contact.getState());
            assertFalse(a.characterMemory.getBoolean(KantaCMD.KANTA_PROTECTION));
            assertTrue(CareerBoard.table(f.save, "hamatsuRetaliations").isEmpty());
            authority.scan();
            acknowledge(transfers, a, only(transfers, "commit"));
            authority.scan();
            f.visible.remove(mission);
            CoopGuestMirrorHandle.clearIfSame("A", a.fleet);
            transfers = new CareerTransfers(f.save, "room");
            authority = f.authority(transfers);
            authority.scan();
            assertTrue(f.card(authority, "A", cardId).choices().isEmpty());
            dock(f, a, den);
            f.perform(authority, "A", f.card(authority, "A", cardId), "PROTECT", "保护");
            authority.scan();
            acknowledge(transfers, a, only(transfers, "protection"));
            authority.scan();
            assertTrue(a.characterMemory.getBoolean(KantaCMD.KANTA_PROTECTION));
            assertTrue(a.characterMemory.getBoolean(KantaCMD.EVER_HAD_KANTA_PROTECTION));
            assertFalse(f.characterMemory.getBoolean(KantaCMD.KANTA_PROTECTION));
            assertEquals(List.of(escort), a.ships);
            assertEquals(26_000f, a.credits.get());
            assertTrue(transfers.pending("H").isEmpty());
            assertTrue(transfers.pending("B").isEmpty());
            assertFalse(hasCard(authority, "A", cardId));
            assertTrue(home.hasCondition(HamatsuKantaProtection.CONDITION));
            assertFalse(home.hasCondition(Conditions.PIRATE_ACTIVITY));
            assertTrue(other.hasCondition(Conditions.PIRATE_ACTIVITY));
            assertTrue(host.hasCondition(Conditions.PIRATE_ACTIVITY));
            var addedLater = colony(f, "second-home", "A");
            CoopColonyProvenance.record(home, "B");
            HamatsuKantaProtection.reconcile(f.sector);
            assertFalse(home.hasCondition(HamatsuKantaProtection.CONDITION));
            assertTrue(addedLater.hasCondition(HamatsuKantaProtection.CONDITION));
            assertEquals(1, f.scripts.stream().filter(HamatsuKantaProtection.class::isInstance).count());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(oldSector);
            Global.setFactory(oldFactory);
            Global.setSettings(oldSettings);
        }
    }

    @Test
    void nativeRaidTargetsAndTradeIgnoreFlagsKeepTheSameSystemNeighboursExposed() throws Exception {
        var oldSector = Global.getSector();
        var oldSettings = Global.getSettings();
        try {
            var f = new AcademyMainStoryTest.Fixture(true);
            f.enableNativeChapterStarts();
            var protectedMarket = colony(f, "owner-home", "A");
            var neighbour = colony(f, "guest-two-home", "B");
            var piratePort = f.sites.port(HamatsuKanta.DEN);
            var manager = new EconomyFleetRouteManager();
            f.scripts.add(manager);
            HamatsuKantaProtection.grant(f.sector, "A", "trade-test");
            var adapted = f.scripts.stream().filter(EconomyFleetRouteManager.class::isInstance).findFirst().orElseThrow();
            assertNotSame(manager, adapted);
            HamatsuKantaProtection.reconcile(f.sector);
            assertEquals(1, f.scripts.stream().filter(EconomyFleetRouteManager.class::isInstance).count());
            var targets = new ArrayList<>(List.of(protectedMarket, neighbour, piratePort));
            assertFalse(HamatsuKantaProtection.restrictRaid(f.sector, targets));
            assertEquals(List.of(neighbour, piratePort), targets);
            assertTrue(HamatsuKantaProtection.restrictRaid(f.sector, new ArrayList<>(List.of(protectedMarket, piratePort))));
            var route = new EconomyRouteData();
            route.from = piratePort;
            route.to = protectedMarket;
            assertTrue(HamatsuKantaProtection.protectsTrade(f.sector, route));
            route.to = neighbour;
            assertFalse(HamatsuKantaProtection.protectsTrade(f.sector, route));
            var mem = memory(new HashMap<>());
            var fleet = proxy(CampaignFleetAPI.class, (method, args) -> "getMemoryWithoutUpdate".equals(method) ? mem : null);
            HamatsuKantaProtection.updateTradeFleet(fleet, true);
            assertEquals(Factions.PIRATES, mem.getString(MemFlags.FLEET_IGNORED_BY_FACTION));
            HamatsuKantaProtection.updateTradeFleet(fleet, false);
            assertFalse(mem.contains(MemFlags.FLEET_IGNORED_BY_FACTION));
            mem.set(MemFlags.FLEET_IGNORED_BY_FACTION, Factions.LUDDIC_PATH);
            HamatsuKantaProtection.updateTradeFleet(fleet, true);
            HamatsuKantaProtection.updateTradeFleet(fleet, false);
            assertEquals(Factions.LUDDIC_PATH, mem.getString(MemFlags.FLEET_IGNORED_BY_FACTION));
        } finally {
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
        }
    }

    private static boolean hasCard(NativeCareerMissions authority, String actor, String id) {
        return authority.cards(actor).stream().anyMatch(row -> id.equals(row.id()));
    }

    private static MarketAPI colony(AcademyMainStoryTest.Fixture fixture, String id, String owner) {
        fixture.sites.playerColonies.add(id);
        var market = fixture.sites.port(id);
        CoopColonyProvenance.record(market, owner);
        return market;
    }

    private static void dock(AcademyMainStoryTest.Fixture f, HamatsuEscrowTest.Guest seat, MarketAPI port) {
        seat.location = port.getPrimaryEntity();
        f.position("A", seat.location, port.getId());
        CoopGuestMirrorHandle.publish("A", seat.fleet);
    }

    private static CareerTransfers.Effect only(CareerTransfers ledger, String operation) {
        var pending = ledger.pending("A");
        assertEquals(1, pending.size(), pending.toString());
        assertTrue(pending.get(0).id().endsWith("." + operation), pending.toString());
        return pending.get(0);
    }

    private static void acknowledge(CareerTransfers ledger, HamatsuEscrowTest.Guest seat, CareerTransfers.Effect effect) {
        assertEquals("REFUSED", seat.apply("H", effect));
        assertEquals("REFUSED", seat.apply("B", effect));
        assertEquals("APPLIED", seat.apply("A", effect), effect.id());
        assertEquals("APPLIED", seat.apply("A", effect), effect.id());
        ledger.acknowledge("A", effect.id(), "APPLIED");
    }
}
