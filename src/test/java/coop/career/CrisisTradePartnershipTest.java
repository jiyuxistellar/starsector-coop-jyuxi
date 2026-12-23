package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.PersonImportance;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.campaign.ai.FleetAssignmentDataAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.TriTachyonDeal;
import com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel;
import com.fs.starfarer.api.impl.campaign.intel.events.TriTachyonHostileActivityFactor;
import com.fs.starfarer.api.impl.campaign.intel.events.ttcr.TriTachyonCommerceRaiding;
import coop.net.CoopJson;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class CrisisTradePartnershipTest {
    private SectorAPI originalSector;
    private SettingsAPI originalSettings;

    @BeforeEach void rememberGlobals() { originalSector = Global.getSector(); originalSettings = Global.getSettings(); }
    @AfterEach void restoreGlobals() { Global.setSector(originalSector); Global.setSettings(originalSettings); }

    @Test void c15RefusalAndSilenceKeepTradeEffectsOffAndRejectOldAuthority() {
        var f=new Fixture();
        assertEquals("签约提议已记录",f.choose("A","proposal",f.withChoice("A","PROPOSE"),"PROPOSE"));
        var first=f.withChoice("host","APPROVE");
        assertEquals("可用操作已变化，请刷新",f.choose("A","self",first,"APPROVE"));
        assertEquals("可用操作已变化，请刷新",f.choose("B","foreign",first,"APPROVE"));
        f.reload();
        f.negotiation.advance();
        assertEquals(first,f.withChoice("host","REJECT"));
        assertNull(TriTachyonDeal.get());
        assertEquals("房主已驳回",f.choose("host","reject",first,"REJECT"));
        assertEquals("房主已驳回",f.choose("host","reject",first,"REJECT"));
        assertEquals("签约提议已记录",f.choose("A","new",f.withChoice("A","PROPOSE"),"PROPOSE"));
        assertNotEquals(first.revision(),f.withChoice("host","APPROVE").revision());
        assertEquals("可用操作已变化，请刷新",f.choose("host","stale",first,"APPROVE"));
        assertNull(TriTachyonDeal.get());
        assertTrue(f.updateListeners.isEmpty());
        for (String id : List.of("host","A","B"))
            assertTrue(new CareerTransfers(f.saved,"campaign").pending(id).isEmpty());
    }

    @Test void allThreeGuestsRestoreTheNativeTradeEffectFromTheHostAndRemoveItOnDissolution() {
        var host=new Fixture();
        host.choose("A","offer",host.withChoice("A","PROPOSE"),"PROPOSE");
        host.choose("host","approve",host.withChoice("host","APPROVE"),"APPROVE");
        var accords=new CareerColonyAccords(host.sector,"host",(actor,market)->false,new CareerTransfers(host.saved,"host"));
        var offer=accords.state();
        assertEquals(List.of(4,6),offer.get("triSizes"));
        host.corporateSize=8;
        var enlarged=accords.state();
        assertEquals(List.of(4,8),enlarged.get("triSizes"));
        assertTrue(((Number)enlarged.get("version")).longValue()>((Number)offer.get("version")).longValue());
        TriTachyonDeal.setHasDeal(false);
        TriTachyonDeal.setBrokeDeal(true);
        var dissolved=accords.state();

        for (String guest:List.of("A","B","C")) {
            var client=new Fixture();
            String lease="lease-"+guest;
            client.corporateSize=5;
            if ("B".equals(guest)) new TriTachyonDeal(null);
            CareerColonyAccords.mirror(client.sector,lease,offer);
            client.assertNativeEffects();
            assertTrue(client.updateListeners.isEmpty());
            CareerColonyAccords.mirror(client.sector,lease,enlarged);
            CareerColonyAccords.mirror(client.sector,lease,offer);
            assertEquals(.08f,client.playerAccess.getFlatBonus(TriTachyonDeal.ACCESS_MOD_ID).value,.0001f);
            client.playerAccess.unmodifyFlat(TriTachyonDeal.ACCESS_MOD_ID);
            client.corporateAccess.unmodifyFlat(TriTachyonDeal.ACCESS_MOD_ID);
            CareerColonyAccords.mirror(client.sector,lease+"-return",enlarged);
            assertEquals(.08f,client.playerAccess.getFlatBonus(TriTachyonDeal.ACCESS_MOD_ID).value,.0001f);
            assertEquals(.04f,client.corporateAccess.getFlatBonus(TriTachyonDeal.ACCESS_MOD_ID).value,.0001f);
            CareerColonyAccords.mirror(client.sector,lease+"-return",dissolved);
            CareerColonyAccords.mirror(client.sector,lease+"-return",enlarged);
            assertNull(client.playerAccess.getFlatBonus(TriTachyonDeal.ACCESS_MOD_ID));
            assertNull(client.corporateAccess.getFlatBonus(TriTachyonDeal.ACCESS_MOD_ID));
            assertTrue(TriTachyonDeal.brokeDeal());
        }
    }

    @Test void nearGuestProposesAndOnlyHostAuthorizesOneStockContractWithReciprocalEffects() {
        var f = new Fixture();
        assertTrue(f.board.view("B").isEmpty());
        var offer = f.withChoice("A", "PROPOSE");
        assertEquals("签约提议已记录", f.choose("A", "offer", offer, "PROPOSE"));
        assertTrue(f.board.view("A").get(0).choices().isEmpty());
        var approval = f.withChoice("host", "APPROVE");
        assertEquals("可用操作已变化，请刷新", f.choose("A", "fake-approval", approval, "APPROVE"));
        assertNull(TriTachyonDeal.get());
        assertEquals("原生协议已生效", f.choose("host", "approve", approval, "APPROVE"));
        var nativeDeal = TriTachyonDeal.get();
        assertNotNull(nativeDeal);
        assertTrue(TriTachyonDeal.hasDeal());
        assertEquals(List.of(nativeDeal), f.updateListeners);
        f.assertNativeEffects();
        f.reload();
        f.negotiation.advance();
        assertEquals("原生协议已生效", f.choose("host", "approve", approval, "APPROVE"));
        assertSame(nativeDeal, TriTachyonDeal.get());
        assertEquals(1, f.intel.stream().filter(TriTachyonDeal.class::isInstance).count());
        assertTrue(new CareerTransfers(f.saved, "campaign").pending("A").isEmpty());
        assertTrue(new CareerTransfers(f.saved, "campaign").pending("host").isEmpty());
        TriTachyonDeal.setBrokeDeal(true);
        assertEquals("原生协议已解除", f.board.view("A").get(0).state());
        assertTrue(f.board.view("A").get(0).choices().isEmpty());
    }

    @Test void refusesInvalidNativeEligibilityAndStalesTheProposalIfTheAuthenticatedActorLeaves() {
        var f = new Fixture();
        f.playerMemory.put(TriTachyonHostileActivityFactor.COUNTER_RAIDED_TRITACH, false);
        assertTrue(f.board.view("A").isEmpty());
        f.playerMemory.put(TriTachyonHostileActivityFactor.COUNTER_RAIDED_TRITACH, true);
        f.hostile = true;
        assertTrue(f.board.view("A").isEmpty());
        f.hostile = false;
        f.contact.setState(ContactIntel.ContactState.POTENTIAL);
        assertTrue(f.board.view("A").isEmpty());
        f.contact.setState(ContactIntel.ContactState.NON_PRIORITY);
        f.importance = PersonImportance.LOW;
        assertTrue(f.board.view("A").isEmpty());
        f.importance = PersonImportance.HIGH;
        f.entryVisible = false;
        assertTrue(f.board.view("A").isEmpty());
        f.entryVisible = true;
        f.playerMemory.put(TriTachyonDeal.BROKE_TRI_TACH_DEAL, true);
        assertTrue(f.board.view("A").isEmpty());
        f.playerMemory.put(TriTachyonDeal.BROKE_TRI_TACH_DEAL, false);
        f.choose("A", "offer", f.withChoice("A", "PROPOSE"), "PROPOSE");
        var approval = f.withChoice("host", "APPROVE");
        f.actorPosition = 1500f;
        f.negotiation.advance();
        assertEquals("可用操作已变化，请刷新", f.choose("host", "late-approval", approval, "APPROVE"));
        assertEquals("原生签约条件已变化", f.board.view("host").get(0).state());
        assertNull(TriTachyonDeal.get());
    }

    @Test void activatedNativeAgreementRecoversItsInterruptedEconomyUpdateExactlyOnce() {
        var f = new Fixture();
        f.choose("A", "offer", f.withChoice("A", "PROPOSE"), "PROPOSE");
        f.interruptEconomy = true;
        assertEquals("正在确认原生协议", f.choose("host", "approve", f.withChoice("host", "APPROVE"), "APPROVE"));
        var nativeDeal = TriTachyonDeal.get();
        assertNotNull(nativeDeal);
        assertNull(f.playerAccess.getFlatBonus(TriTachyonDeal.ACCESS_MOD_ID));
        f.reload();
        f.negotiation.advance();
        f.negotiation.advance();
        assertSame(nativeDeal, TriTachyonDeal.get());
        assertEquals(List.of(nativeDeal), f.updateListeners);
        assertEquals("原生协议已生效", f.board.view("A").get(0).state());
        f.assertNativeEffects();
    }

    @Test void onlyTheCurrentCommerceRaidersAreOfferedBeforeTheStockTradeAgreement() throws Exception {
        var f = new Fixture();
        f.playerMemory.remove(TriTachyonHostileActivityFactor.COUNTER_RAIDED_TRITACH);
        var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        var event = (TriTachyonCommerceRaiding) ((sun.misc.Unsafe) field.get(null)).allocateInstance(TriTachyonCommerceRaiding.class);
        f.worldMemory.put(TriTachyonCommerceRaiding.KEY, event);
        var target = f.contact.getMapLocation(null);
        var assignment = proxy(FleetAssignmentDataAPI.class, (name, args) -> name.equals("getTarget") ? target : null);
        var local = f.guest.getContainingLocation();
        var original = commerceFleet(local, "commerce-raider", true, 90, assignment);
        f.fleets.addAll(List.of(original, commerceFleet(local, "ordinary-pirate", false, 80, assignment),
                commerceFleet(local, "remote-raider", true, 1_700, assignment)));
        var otherLocation = proxy(LocationAPI.class, (name, args) -> name.equals("getFleets") ? List.of() : null);
        var distantGuest = commerceFleet(otherLocation, "guest-b", false, 0, null);
        var live = Map.<String, IntelInfoPlugin>of("commerce", event);

        assertTrue(f.board.view("A").isEmpty(), "trade requires the native counter-raid milestone");
        assertEquals(List.of("commerce-raider"), CrisisInterceptions.cards(f.sector, f.guest, "A", live)
                .stream().map(CareerBoard.Card::target).toList());
        assertTrue(CrisisInterceptions.cards(f.sector, distantGuest, "B", live).isEmpty());
        assertSame(target, original.getCurrentAssignment().getTarget());

        TriTachyonHostileActivityFactor.setPlayerCounterRaidedTriTach();
        assertTrue(CrisisInterceptions.cards(f.sector, f.guest, "A", live).isEmpty());
        assertEquals("签约提议已记录", f.choose("A", "one-proposal", f.withChoice("A", "PROPOSE"), "PROPOSE"));
        assertEquals("房主已驳回", f.choose("host", "reject-one", f.withChoice("host", "REJECT"), "REJECT"));
        assertNull(TriTachyonDeal.get());
        assertEquals("签约提议已记录", f.choose("A", "other-proposal", f.withChoice("A", "PROPOSE"), "PROPOSE"));
        assertEquals("原生协议已生效", f.choose("host", "approve-other", f.withChoice("host", "APPROVE"), "APPROVE"));
        var deal = TriTachyonDeal.get();
        assertNotNull(deal);
        f.assertNativeEffects();
        f.reload();
        f.negotiation.advance();
        assertSame(deal, TriTachyonDeal.get());
        assertSame(assignment, original.getCurrentAssignment());
    }

    private static CampaignFleetAPI commerceFleet(LocationAPI location, String id, boolean raider, float x,
                                                  FleetAssignmentDataAPI assignment) {
        var flags = Map.<String, Object>of(TriTachyonHostileActivityFactor.COMMERCE_RAIDER_FLEET, raider);
        var memory = memory(flags);
        return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "getId", "getName" -> id;
            case "getContainingLocation" -> location;
            case "getLocation" -> new Vector2f(x, 0);
            case "getRadius" -> 40f;
            case "getVisibilityLevelTo" -> VisibilityLevel.COMPOSITION_DETAILS;
            case "getMemoryWithoutUpdate" -> memory;
            case "getCurrentAssignment" -> assignment;
            case "isAlive" -> true;
            case "isDespawning", "isInHyperspaceTransition", "isPlayerFleet", "isStationMode" -> false;
            default -> null;
        });
    }

    private static final class Fixture {
        final Map<String, Object> saved = new LinkedHashMap<>();
        final Map<String, Object> playerMemory = new LinkedHashMap<>();
        final Map<String, Object> worldMemory = new LinkedHashMap<>();
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final List<Object> updateListeners = new ArrayList<>();
        final List<CampaignFleetAPI> fleets = new ArrayList<>();
        final StatBonus playerAccess = new StatBonus();
        final StatBonus corporateAccess = new StatBonus();
        final ContactIntel contact;
        final SectorAPI sector;
        PersonImportance importance = PersonImportance.HIGH;
        boolean hostile, interruptEconomy;
        int corporateSize=6;
        boolean entryVisible = true;
        float actorPosition;
        CrisisTradePartnership negotiation;
        CareerBoard board;
        final CampaignFleetAPI guest;

        Fixture() {
            Global.setSettings(proxy(SettingsAPI.class, (m, a) -> m.equals("getFloat") ? 1f : null));
            var location = proxy(LocationAPI.class, (m, a) -> m.equals("getFleets") ? fleets : null);
            var entity = proxy(SectorEntityToken.class, (m, a) -> switch (m) {
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                case "getRadius" -> 60f;
                default -> null;
            });
            guest = proxy(CampaignFleetAPI.class, (m, a) -> switch (m) {
                case "isAlive" -> true;
                case "isDespawning", "isInHyperspaceTransition" -> false;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f(actorPosition, 0f);
                case "getRadius" -> 40f;
                default -> null;
            });
            var playerFaction = faction(Factions.PLAYER);
            var corporation = faction(Factions.TRITACHYON);
            var commDirectory = proxy(CommDirectoryAPI.class, (m, a) -> !m.equals("getEntryForPerson") ? null
                    : proxy(CommDirectoryEntryAPI.class, (method, args) -> switch (method) {
                        case "isHidden" -> !entryVisible;
                        case "getEntryData" -> a[0];
                        default -> null;
                    }));
            var corporateMarket = market("corporate", corporation, ()->corporateSize, corporateAccess, entity, commDirectory);
            var playerMarket = market("colony", playerFaction, ()->4, playerAccess, null, null);
            var economy = proxy(EconomyAPI.class, (m, a) -> switch (m) {
                case "getMarket" -> "corporate".equals(a[0]) ? corporateMarket : playerMarket;
                case "getMarketsCopy" -> {
                    if (interruptEconomy) { interruptEconomy = false; throw new IllegalStateException("fixture reload point"); }
                    yield List.of(playerMarket, corporateMarket);
                }
                case "addUpdateListener" -> { updateListeners.add(a[0]); yield null; }
                case "removeUpdateListener" -> { updateListeners.remove(a[0]); yield null; }
                default -> null;
            });
            var manager = proxy(IntelManagerAPI.class, (m, a) -> switch (m) {
                case "getIntel" -> intel.stream().filter(((Class<?>) a[0])::isInstance).toList();
                case "addIntel" -> { intel.add((IntelInfoPlugin) a[0]); yield null; }
                default -> null;
            });
            var world = memory(worldMemory);
            var player = memory(playerMemory);
            sector = proxy(SectorAPI.class, (m, a) -> switch (m) {
                case "getPersistentData" -> saved;
                case "getPlayerMemoryWithoutUpdate" -> player;
                case "getMemoryWithoutUpdate" -> world;
                case "getEconomy" -> economy;
                case "getIntelManager" -> manager;
                case "getFaction" -> Factions.PLAYER.equals(a[0]) ? playerFaction : corporation;
                case "getPlayerFaction" -> playerFaction;
                case "getScripts" -> List.of();
                default -> null;
            });
            Global.setSector(sector);
            TriTachyonHostileActivityFactor.setPlayerCounterRaidedTriTach();
            var person = proxy(PersonAPI.class, (m, a) -> switch (m) {
                case "getId" -> "trusted-contact";
                case "getFaction" -> corporation;
                case "getImportance" -> importance;
                case "getNameString" -> "Trusted Contact";
                case "getMarket" -> corporateMarket;
                default -> null;
            });
            contact = new ContactIntel(person, corporateMarket);
            contact.setState(ContactIntel.ContactState.NON_PRIORITY);
            intel.add(contact);
            reload();
        }

        void reload() {
            negotiation = new CrisisTradePartnership(sector, "host", player -> "A".equals(player) ? guest : null);
            board = new CareerBoard(saved, new CareerBoard.Actions() {
                @Override public List<CareerBoard.Card> view(String player) { return negotiation.cards(player); }
                @Override public String execute(String player, CareerBoard.Card card, String option) {
                    return negotiation.execute(player, card.id(), option);
                }
            });
        }
        String choose(String player, String id, CareerBoard.Card card, String choice) {
            return board.apply(player, id, card.id(), card.revision(), choice);
        }
        CareerBoard.Card withChoice(String player, String choice) {
            return board.view(player).stream().filter(card -> card.choices().stream().anyMatch(c -> c.id().equals(choice)))
                    .findFirst().orElseThrow();
        }
        FactionAPI faction(String id) {
            return proxy(FactionAPI.class, (m, a) -> switch (m) {
                case "getId", "getDisplayName" -> id;
                case "isAtBest" -> hostile;
                default -> null;
            });
        }
        void assertNativeEffects() {
            assertEquals(0.06f, playerAccess.getFlatBonus(TriTachyonDeal.ACCESS_MOD_ID).value, 0.0001f);
            assertEquals(0.04f, corporateAccess.getFlatBonus(TriTachyonDeal.ACCESS_MOD_ID).value, 0.0001f);
        }
    }

    private static MemoryAPI memory(Map<String, Object> data) {
        return proxy(MemoryAPI.class, (m, a) -> switch (m) {
            case "get" -> data.get(a[0]);
            case "getInt" -> data.get(a[0]) instanceof Number value ? value.intValue() : 0;
            case "getBoolean" -> Boolean.TRUE.equals(data.get(a[0]));
            case "set" -> { data.put((String) a[0], a[1]); yield null; }
            case "contains" -> data.containsKey(a[0]);
            default -> null;
        });
    }

    private static MarketAPI market(String id, FactionAPI faction, java.util.function.IntSupplier size, StatBonus access,
                                    SectorEntityToken entity, CommDirectoryAPI comms) {
        return proxy(MarketAPI.class, (m, a) -> switch (m) {
            case "getId" -> id;
            case "getFaction" -> faction;
            case "getFactionId" -> faction.getId();
            case "getSize" -> size.getAsInt();
            case "getAccessibilityMod" -> access;
            case "isInEconomy" -> true;
            case "hasCondition" -> false;
            case "getPrimaryEntity" -> entity;
            case "getCommDirectory" -> comms;
            default -> null;
        });
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> switch (method.getName()) {
                    case "equals" -> args[0] == proxy;
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> answer.apply(method.getName(), args);
                }));
    }
}
