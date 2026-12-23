package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepRewards;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAReturnHamatsu;
import com.fs.starfarer.api.impl.campaign.world.TTBlackSite;
import com.fs.starfarer.api.util.MutableValue;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static coop.testing.ApiProxies.proxy;
import static coop.testing.ApiProxies.memory;
import static org.junit.jupiter.api.Assertions.*;

class HamatsuEscrowTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theSamePortRemainsUsableAndOnlyTheOriginalFittedHullMayEnterAndLeaveEscrow(boolean pursuit) throws Exception {
        var previous = Global.getSector();
        var factory = Global.getFactory();
        var settings = Global.getSettings();
        Global.setFactory(AcademyMainStoryTest.bairdFactory());
        try {
            var f = new AcademyMainStoryTest.Fixture(true);
            f.enableNativeChapterStarts();
            var ibrahim = f.sector.getImportantPeople().getPerson(People.IBRAHIM);
            var market = ibrahim.getMarket();
            f.sites.postholders.put(market.getId(), List.of(ibrahim));
            var contact = proxy(SectorEntityToken.class, (name, args) -> "getMarket".equals(name) ? market : null);
            f.hostView = proxy(InteractionDialogAPI.class, (name, args) -> "getInteractionTarget".equals(name) ? contact : null);
            var guest = new Guest(f, market.getPrimaryEntity());
            f.position("A", market.getPrimaryEntity(), market.getId());
            var fake = ship(TTBlackSite.HAMATSU_ID, "wolf");
            var original = ship(TTBlackSite.HAMATSU_ID, "venture");
            var fittedVariant = original.getVariant();
            guest.ships.add(ship("escort", "venture"));
            guest.ships.add(original);
            CoopGuestMirrorHandle.publish("A", guest.fleet);
            var authority = f.authority(f.transfers);
            authority.scan();
            var mission = assertInstanceOf(GAReturnHamatsu.class, f.global.get("$gaRH_ref"));
            String id = NativeCareerMissions.savedIdentity(f.sector, mission);
            assertEquals("A", CareerBoard.table(f.save, "owners").get(id));
            var offered = f.card(authority, "A", id);
            String returnShip = "HAND_IN_HAMATSU";
            f.withoutChoice(authority, "B", id, returnShip);

            guest.ships.set(1, fake);
            f.withoutChoice(authority, "A", id, returnShip);
            assertTrue(f.board(authority).apply("A", "old-prompt", id, offered.revision(), returnShip).contains("变化"));
            guest.ships.set(1, original);
            guest.ships.add(fake);
            f.withoutChoice(authority, "A", id, returnShip);
            guest.ships.remove(fake);
            f.perform(authority, "A", f.card(authority, "A", id), returnShip, "等待");
            authority.scan();

            var hold = f.transfers.pending("A").get(0);
            assertEquals("REFUSED", guest.apply("B", hold));
            assertEquals("APPLIED", guest.apply("A", hold));
            assertEquals("APPLIED", guest.apply("A", hold));
            assertFalse(guest.ships.contains(original));

            CoopGuestMirrorHandle.clearIfSame("A", guest.fleet);
            var recoveredTransfers = new CareerTransfers(f.save, "room");
            var recovered = f.authority(recoveredTransfers);
            recoveredTransfers.acknowledge("A", hold.id(), "APPLIED");
            recovered.scan();
            assertEquals(GAReturnHamatsu.Stage.RETURN_HAMATSU, mission.getCurrentStage());
            assertEquals(1, recoveredTransfers.pending("A").size());
            var returned = recoveredTransfers.pending("A").get(0);
            guest.ships.add(fake);
            assertEquals("REVIEW", guest.apply("A", returned));
            assertFalse(guest.ships.contains(original));
            guest.ships.remove(fake);
            assertEquals("APPLIED", guest.apply("A", returned));
            assertEquals("APPLIED", guest.apply("A", returned));
            assertEquals(List.of(guest.ships.get(0), original), guest.ships);
            assertSame(fittedVariant, guest.ships.get(1).getVariant());
            recoveredTransfers.acknowledge("A", returned.id(), "APPLIED");
            CoopGuestMirrorHandle.publish("A", guest.fleet);
            recovered.scan();
            assertTrue(recoveredTransfers.pending("A").isEmpty());

            f.perform(recovered, "A", f.card(recovered, "A", id), "KEEP_HAMATSU", "重新考虑");
            f.perform(recovered, "A", f.card(recovered, "A", id), "RECONSIDER_HAMATSU", "已返回");
            f.perform(recovered, "A", f.card(recovered, "A", id), "KEEP_HAMATSU", "重新考虑");
            f.perform(recovered, "A", f.card(recovered, "A", id), "CONFIRM_KEEP_HAMATSU", "拒绝交还");
            mission.setGenRandom(new Random(1) {
                @Override public float nextFloat() { return pursuit ? .2f : .8f; }
            });
            recovered.scan();
            var verify = recoveredTransfers.pending("A").get(0);
            assertEquals("APPLIED", guest.apply("A", verify));
            recoveredTransfers.acknowledge("A", verify.id(), "APPLIED");
            recovered.scan();
            assertEquals(GAReturnHamatsu.Stage.FAILED, mission.getCurrentStage());
            assertFalse(mission.getResult().success);
            assertFalse(f.global.getBoolean("$gaRH_missionCompleted"));
            assertSame(original, guest.ships.get(1));
            assertEquals(pursuit ? List.of("A") : List.of(),
                    List.copyOf(CareerBoard.table(f.save, "hamatsuRetaliations").values()));
            assertEquals(pursuit ? 1 : 0, f.scripts.stream().filter(NativeKantaRetaliation.class::isInstance).count());
            var standing = recoveredTransfers.pending("A").get(0);
            assertTrue(standing.id().endsWith(".standing"));
            assertEquals("APPLIED", guest.apply("A", standing));
            assertEquals("APPLIED", guest.apply("A", standing));
            assertEquals(-.4f, guest.reputation.get(People.IBRAHIM));
            recoveredTransfers.acknowledge("A", standing.id(), "APPLIED");
            recovered.scan();
            assertTrue(recoveredTransfers.pending("A").isEmpty());
            assertTrue(recoveredTransfers.pending("H").isEmpty());
            assertTrue(recoveredTransfers.pending("B").isEmpty());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previous);
            Global.setFactory(factory);
            Global.setSettings(settings);
        }
    }

    @Test
    void callistoCompletesTheStockMissionAndTheOwnerSettlesAfterTheOriginalIntelExpires() throws Exception {
        var previous = Global.getSector();
        var factory = Global.getFactory();
        var settings = Global.getSettings();
        Global.setFactory(AcademyMainStoryTest.bairdFactory());
        try {
            var f = new AcademyMainStoryTest.Fixture(true);
            f.enableNativeChapterStarts();
            var ibrahim = f.sector.getImportantPeople().getPerson(People.IBRAHIM);
            var market = ibrahim.getMarket();
            f.sites.postholders.put(market.getId(), List.of(ibrahim));
            var guest = new Guest(f, market.getPrimaryEntity());
            var escort = ship("escort", "wolf");
            var original = ship(TTBlackSite.HAMATSU_ID, "venture");
            guest.ships.addAll(List.of(escort, original));
            f.position("A", market.getPrimaryEntity(), market.getId());
            CoopGuestMirrorHandle.publish("A", guest.fleet);
            var authority = f.authority(f.transfers);
            authority.scan();
            var mission = assertInstanceOf(GAReturnHamatsu.class, f.global.get("$gaRH_ref"));
            String id = NativeCareerMissions.savedIdentity(f.sector, mission);
            f.perform(authority, "A", f.card(authority, "A", id), "HAND_IN_HAMATSU", "等待");
            authority.scan();
            var hold = f.transfers.pending("A").get(0);
            assertEquals("APPLIED", guest.apply("A", hold));
            f.transfers.acknowledge("A", hold.id(), "APPLIED");
            authority.scan();
            assertEquals(GAReturnHamatsu.Stage.COMPLETED, mission.getCurrentStage());
            assertTrue(f.global.getBoolean("$gaRH_missionCompleted"));
            assertTrue(mission.getResult().success);
            assertEquals(0, mission.getResult().reward);
            assertNull(mission.getResult().repPerson);
            assertNull(mission.getResult().repFaction);
            assertNull(ContactIntel.getContactIntel(ibrahim));

            f.visible.remove(mission);
            CoopGuestMirrorHandle.clearIfSame("A", guest.fleet);
            var transfers = new CareerTransfers(f.save, "room");
            var recovered = f.authority(transfers);
            recovered.scan();
            recovered.scan();
            var payments = transfers.pending("A");
            assertEquals(3, payments.size());
            for (var payment : payments) acknowledgeGuest(transfers, guest, payment);
            assertEquals(100_000f, guest.credits.get());
            assertEquals(Map.of(People.IBRAHIM, RepRewards.EXTREME, Factions.INDEPENDENT, RepRewards.HIGH), guest.reputation);
            recovered.scan();
            var contact = transfers.pending("A").get(0);
            assertEquals(HamatsuCallisto.KIND, contact.kind());
            acknowledgeGuest(transfers, guest, contact);
            assertEquals(1, guest.intel.size());
            assertSame(guest.ibrahim, assertInstanceOf(ContactIntel.class, guest.intel.get(0)).getPerson());
            recovered.scan();
            var commit = transfers.pending("A").get(0);
            assertTrue(commit.id().endsWith(".commit"));
            acknowledgeGuest(transfers, guest, commit);
            recovered.scan();
            recovered.scan();
            assertEquals(List.of(escort), guest.ships);
            assertTrue(transfers.pending("A").isEmpty());
            assertTrue(transfers.pending("B").isEmpty());
            assertTrue(transfers.pending("H").isEmpty());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previous);
            Global.setFactory(factory);
            Global.setSettings(settings);
        }
    }

    private static void acknowledgeGuest(CareerTransfers transfers, Guest guest, CareerTransfers.Effect effect) {
        for (String unauthorised : List.of("H", "B")) assertEquals("REFUSED", guest.apply(unauthorised, effect));
        assertEquals("APPLIED", guest.apply("A", effect), effect.kind());
        assertEquals("APPLIED", guest.apply("A", effect), effect.kind());
        transfers.acknowledge("A", effect.id(), "APPLIED");
    }

    static FleetMemberAPI ship(String id, String hullId) {
        var hull = proxy(ShipHullSpecAPI.class, (name, args) -> "getBaseHullId".equals(name) ? hullId : null);
        var variant = proxy(ShipVariantAPI.class, (name, args) -> "getHullSpec".equals(name) ? hull : null);
        return proxy(FleetMemberAPI.class, (name, args) -> switch (name) {
            case "getId" -> id;
            case "getHullSpec" -> hull;
            case "getVariant" -> variant;
            default -> null;
        });
    }

    static final class Guest {
        final List<FleetMemberAPI> ships = new ArrayList<>();
        final CampaignFleetAPI fleet;
        final SectorAPI sector;
        final AcademyMainStoryTest.Fixture host;
        final HashMap<String, Object> save = new HashMap<>();
        final HashMap<String, Float> reputation = new HashMap<>();
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final List<EveryFrameScript> scripts = new ArrayList<>();
        final MutableValue credits = new MutableValue(0);
        final PersonAPI ibrahim;
        final MemoryAPI global;
        final MemoryAPI characterMemory = memory(new HashMap<>());
        SectorEntityToken location;

        Guest(AcademyMainStoryTest.Fixture host, SectorEntityToken location) {
            this.host = host;
            this.location = location;
            var local = CareerEngineFixture.sector(save, intel);
            global = local.getMemoryWithoutUpdate();
            var basePerson = host.sector.getImportantPeople().getPerson(People.IBRAHIM);
            var faction = basePerson.getFaction();
            var playerFaction = proxy(FactionAPI.class, (name, args) -> "getRelationship".equals(name)
                    ? reputation.getOrDefault((String) args[0], 0f) : null);
            var personStanding = proxy(RelationshipAPI.class, (name, args) -> "getRel".equals(name)
                    ? reputation.getOrDefault(People.IBRAHIM, 0f) : null);
            var contactMemory = memory(new HashMap<>());
            ibrahim = proxy(PersonAPI.class, (name, args) -> switch (name) {
                case "getId" -> basePerson.getId();
                case "getMarket" -> basePerson.getMarket();
                case "getFaction" -> faction;
                case "getRelToPlayer" -> personStanding;
                case "getMemoryWithoutUpdate", "getMemory" -> contactMemory;
                default -> null;
            });
            var people = proxy(ImportantPeopleAPI.class, (name, args) -> "getPerson".equals(name)
                    ? People.IBRAHIM.equals(args[0]) ? ibrahim : host.sector.getImportantPeople().getPerson((String) args[0]) : null);
            var character = proxy(CharacterDataAPI.class, (name, args) -> name.startsWith("getMemory") ? characterMemory : null);
            var cargo = proxy(CargoAPI.class, (name, args) -> "getCredits".equals(name) ? credits : null);
            var roster = proxy(FleetDataAPI.class, (name, args) -> switch (name) {
                case "getMembersListCopy" -> List.copyOf(ships);
                case "removeFleetMember" -> { ships.remove(args[0]); yield null; }
                case "addFleetMember" -> { ships.add((FleetMemberAPI) args[0]); yield null; }
                default -> null;
            });
            fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getFleetData" -> roster;
                case "isAlive" -> true;
                case "getCargo" -> cargo;
                case "getContainingLocation" -> this.location.getContainingLocation();
                case "getLocation" -> this.location.getLocation();
                default -> null;
            });
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> save;
                case "getEconomy" -> host.sector.getEconomy();
                case "getEntityById" -> host.sector.getEntityById((String) args[0]);
                case "getPlayerFleet" -> fleet;
                case "getCharacterData" -> character;
                case "getImportantPeople" -> people;
                case "getMemoryWithoutUpdate" -> global;
                case "getIntelManager" -> local.getIntelManager();
                case "getScripts" -> scripts;
                case "addScript" -> { scripts.add((EveryFrameScript) args[0]); yield null; }
                case "getPlayerFaction" -> playerFaction;
                case "getFaction" -> faction;
                case "adjustPlayerReputation" -> {
                    var impact = (CustomRepImpact) ((RepActionEnvelope) args[0]).param;
                    String subject = args[1] instanceof PersonAPI person ? person.getId() : (String) args[1];
                    reputation.merge(subject, Math.max(-1f, Math.min(1f, impact.delta)),
                            (left, right) -> Math.max(-1f, Math.min(1f, left + impact.delta)));
                    yield new ReputationAdjustmentResult(impact.delta);
                }
                default -> null;
            });
        }

        String apply(String actor, CareerTransfers.Effect effect) {
            Global.setSector(sector);
            try {
                return new CareerTransfers(save, "room").apply(actor, effect, fleet);
            } finally {
                Global.setSector(host.sector);
            }
        }
    }
}
