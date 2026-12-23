package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BaseBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BaseGetCommodityBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.TriTachLoanBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.TriTachLoanIntel;
import com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import coop.career.CareerChannel;
import coop.career.CoopCareerIntel;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessageTransport;
import coop.seed.CoopSeedSync;
import coop.session.CoopSessionState;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopPersonalLoanLifecycleTest {
    private final SectorAPI originalSector = Global.getSector();
    private final SettingsAPI originalSettings = Global.getSettings();

    @AfterEach void restore() {
        Global.setSector(originalSector);
        Global.setSettings(originalSettings);
    }

    @Test void declineDoesNotBorrowAndTheOriginalContractDefaultsOnlyForItsBorrowerAfterLeavingTheRoom() throws Exception {
        var a = new Seat("A");
        var b = new Seat("B");
        var rejected = b.offer();
        rejected.optionSelected("Decline", BaseGetCommodityBarEvent.OPTION_CANCEL);
        assertTrue(rejected.isDialogFinished());
        assertEquals(400_000, b.wallet.get());
        assertTrue(b.intel.stream().noneMatch(TriTachLoanIntel.class::isInstance));

        var accepted = a.offer();
        accepted.optionSelected("Accept", BaseGetCommodityBarEvent.OPTION_CONFIRM);
        assertEquals(600_000, a.wallet.get());
        var loan = a.activeLoan();
        assertInstanceOf(CoopPersonalBarLoan.class, loan);
        assertSame(accepted, loan.getEvent());
        assertEquals(300_000, loan.getEvent().getRepaymentAmount());
        accepted.optionSelected("Accept", BaseGetCommodityBarEvent.OPTION_CONFIRM);
        assertEquals(600_000, a.wallet.get());
        assertEquals(1, a.intel.stream().filter(TriTachLoanIntel.class::isInstance).count());
        loan.advance(30);
        loan.advance(30);
        assertEquals(TriTachLoanBarEvent.REPAYMENT_DAYS - 60, a.daysLeft(loan));

        b.use();
        loan.callEvent(null, b.dialog, Misc.tokenize("notPaying"), Map.of());
        assertEquals(0, b.defaults);
        assertFalse(loan.isEnding());
        a.use();
        CoopCareerIntel.remove(a.sector);
        assertNull(CoopCareerIntel.activeLocalPlayer(a.sector));
        assertEquals(TriTachLoanBarEvent.REPAYMENT_DAYS - 60, a.daysLeft(loan));
        loan.advance(TriTachLoanBarEvent.REPAYMENT_DAYS - 61);
        assertEquals(1, a.daysLeft(loan));
        assertFalse(loan.isEnding());
        loan.advance(1);
        assertTrue(loan.isEnding());
        assertEquals(1, a.defaults);
        assertNull(a.personMemory.get("$ttli_eventRef"));
        assertEquals(600_000, a.wallet.get());
        loan.advance(30);
        assertEquals(1, a.defaults);
        assertEquals(400_000, b.wallet.get());
        assertEquals(0, b.defaults);
    }

    @Test void originalRepaymentAfterTwoMonthsAndRejoiningDebitsExactlyTheBorrowersBalance() throws Exception {
        var seat = new Seat("B");
        var offer = seat.offer();
        offer.optionSelected("Accept", BaseGetCommodityBarEvent.OPTION_CONFIRM);
        var loan = seat.activeLoan();
        loan.advance(60);
        CoopCareerIntel.remove(seat.sector);
        assertNull(CoopCareerIntel.activeLocalPlayer(seat.sector));
        seat.bindCareer("B");
        assertSame(loan, seat.activeLoan());
        assertEquals(TriTachLoanBarEvent.REPAYMENT_DAYS - 60, seat.daysLeft(loan));
        loan.callEvent(null, seat.dialog, Misc.tokenize("payLoan"), Map.of());
        assertEquals(300_000, seat.wallet.get());
        assertEquals(.02f, seat.standing, .0001);
        assertEquals(.05f, seat.personStanding, .0001);
        assertTrue(loan.isEnding());
        loan.callEvent(null, seat.dialog, Misc.tokenize("payLoan"), Map.of());
        loan.advance(TriTachLoanBarEvent.REPAYMENT_DAYS);
        assertEquals(300_000, seat.wallet.get());
        assertEquals(0, seat.defaults);
    }

    private static final class Seat {
        private static final String LOAN = "TriTachLoanBarEvent";
        private static final long QUOTE_SEED = 93716;
        final Map<String, Object> save = new HashMap<>();
        final List<Object> intel = new ArrayList<>();
        final MutableValue wallet = new MutableValue(400_000);
        final com.fs.starfarer.api.campaign.rules.MemoryAPI personMemory = ApiProxies.memory(new HashMap<>());
        final InteractionDialogAPI dialog;
        final SectorAPI sector;
        final MarketAPI market;
        final PersonAPI lender;
        final PortsideBarData pool;
        int defaults;
        float standing;
        float personStanding;

        Seat(String id) throws Exception {
            var location = new Vector2f(20, 40);
            var memory = ApiProxies.memory(new HashMap<>());
            var marketMemory = ApiProxies.memory(new HashMap<>());
            var relationship = proxy(RelationshipAPI.class, (method, args) -> method.equals("getRel") ? personStanding : null);
            var faction = proxy(FactionAPI.class, (method, args) -> switch (method) {
                case "getId" -> Factions.TRITACHYON;
                case "getRelationship" -> standing;
                default -> null;
            });
            var directory = proxy(CommDirectoryAPI.class, (method, args) -> null);
            market = proxy(MarketAPI.class, (method, args) -> switch (method) {
                case "getId" -> "culann";
                case "getFaction" -> faction;
                case "getFactionId" -> Factions.TRITACHYON;
                case "isInEconomy" -> true;
                case "getCommDirectory" -> directory;
                case "getLocationInHyperspace" -> location;
                case "getMemoryWithoutUpdate" -> marketMemory;
                default -> null;
            });
            lender = proxy(PersonAPI.class, (method, args) -> switch (method) {
                case "getId" -> "native-lender";
                case "getMemoryWithoutUpdate" -> personMemory;
                case "getFaction" -> faction;
                case "getMarket" -> market;
                case "getRelToPlayer" -> relationship;
                default -> null;
            });
            var target = proxy(SectorEntityToken.class, (method, args) -> switch (method) {
                case "getMarket" -> market;
                case "getActivePerson" -> lender;
                default -> null;
            });
            var label = proxy(com.fs.starfarer.api.ui.LabelAPI.class, (method, args) -> null);
            var text = proxy(TextPanelAPI.class, (method, args) -> "addPara".equals(method) ? label : null);
            dialog = proxy(InteractionDialogAPI.class, (method, args) -> switch (method) {
                case "getInteractionTarget" -> target;
                case "getTextPanel" -> text;
                default -> null;
            });
            var ui = proxy(CampaignUIAPI.class, (method, args) -> "getCurrentInteractionDialog".equals(method) ? dialog : null);
            var clock = proxy(CampaignClockAPI.class, (method, args) -> "convertToDays".equals(method) ? args[0] : null);
            var cargo = proxy(CargoAPI.class, (method, args) -> "getCredits".equals(method) ? wallet : null);
            var fleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getCargo" -> cargo;
                case "getLocationInHyperspace" -> location;
                default -> null;
            });
            var manager = proxy(IntelManagerAPI.class, (method, args) -> switch (method) {
                case "getIntel" -> intel.stream().filter(((Class<?>) args[0])::isInstance).toList();
                case "hasIntel" -> intel.contains(args[0]);
                case "addIntel" -> { intel.add(args[0]); yield null; }
                case "removeIntel" -> { intel.remove(args[0]); yield null; }
                default -> null;
            });
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> memory;
                case "getCampaignUI" -> ui;
                case "getIntelManager" -> manager;
                case "getClock" -> clock;
                case "getPlayerFleet" -> fleet;
                case "getFaction", "getPlayerFaction" -> faction;
                case "adjustPlayerReputation" -> {
                    var custom = (com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact)
                            ((com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope) args[0]).param;
                    if (args[1] == lender) {
                        personStanding += custom.delta;
                    } else {
                        assertEquals(Factions.TRITACHYON, args[1]);
                        if (custom.ensureAtBest == null) standing += custom.delta;
                        else {
                            assertEquals(RepLevel.HOSTILE, custom.ensureAtBest);
                            defaults++;
                            standing = -.6f;
                        }
                    }
                    yield null;
                }
                default -> null;
            });
            use();
            marketMemory.set(ContactIntel.NO_CONTACTS_ON_MARKET, true);
            save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, id);
            save.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "rc8-open-accounts");
            new BarEventManager();
            pool = new PortsideBarData();
            bindCareer(id);
        }

        void bindCareer(String id) throws Exception {
            var session = new CoopSessionState();
            session.startHost(id);
            session.adoptLocalPlayerId(id);
            assertTrue(session.releaseLobby());
            var transport = proxy(CoopMessageTransport.class, (method, args) -> "role".equals(method) ? CoopConnectionRole.HOST : null);
            var channel = new CareerChannel(transport, session, () -> 1L, () -> true, () -> sector);
            field(CareerChannel.class, channel, "sector", sector);
            var attach = CoopCareerIntel.class.getDeclaredMethod("attach", SectorAPI.class, CareerChannel.class);
            attach.setAccessible(true);
            attach.invoke(null, sector, channel);
            assertEquals(id, CoopCareerIntel.activeLocalPlayer(sector));
        }

        void use() {
            Global.setSector(sector);
            Global.setSettings(proxy(SettingsAPI.class, (method, args) -> switch (method) {
                case "getAllBarEventSpecs" -> List.of();
                case "getColor" -> Color.WHITE;
                default -> null;
            }));
        }

        TriTachLoanBarEvent offer() throws Exception {
            use();
            var row = new CoopMissionBoardSync.Entry("culann", CoopMissionBoardSync.SourceType.BAR,
                    LOAN, "Investment", "native-lender", "200000", "", 0, QUOTE_SEED, LOAN);
            var event = (TriTachLoanBarEvent) CoopPersonalBarOffer.create(row);
            assertNotNull(event);
            field(BaseBarEvent.class, event, "dialog", dialog);
            field(BaseGetCommodityBarEvent.class, event, "market", market);
            field(BaseGetCommodityBarEvent.class, event, "person", lender);
            field(TriTachLoanBarEvent.class, event, "repaymentDays", TriTachLoanBarEvent.REPAYMENT_DAYS);
            event.setLoanAmount(200_000);
            event.setRepaymentAmount(300_000);
            assertTrue(CoopBarSync.writeEventSeed(event, QUOTE_SEED));
            pool.addEvent(event);
            return event;
        }

        float daysLeft(TriTachLoanIntel loan) {
            loan.callEvent(null, dialog, Misc.tokenize("putValuesInMemory"), Map.of());
            return personMemory.getFloat("$ttli_daysRemaining");
        }

        TriTachLoanIntel activeLoan() {
            return intel.stream().filter(TriTachLoanIntel.class::isInstance).map(TriTachLoanIntel.class::cast)
                    .filter(loan -> !loan.isEnding() && !loan.isEnded()).findFirst().orElseThrow();
        }
    }

    private static void field(Class<?> type, Object value, String name, Object written) throws Exception {
        var target = type.getDeclaredField(name);
        target.setAccessible(true);
        target.set(value, written);
    }
}
