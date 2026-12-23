package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.MonthlyReport;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.SindrianDiktatFuelDeal;
import com.fs.starfarer.api.impl.campaign.intel.events.HostileActivityCause2;
import com.fs.starfarer.api.impl.campaign.intel.events.HostileActivityEventIntel;
import com.fs.starfarer.api.impl.campaign.intel.events.SindrianDiktatHostileActivityFactor;
import com.fs.starfarer.api.impl.campaign.intel.events.SindrianDiktatStandardActivityCause;
import com.fs.starfarer.api.impl.campaign.intel.group.SindrianDiktatPunitiveExpedition;
import com.fs.starfarer.api.impl.campaign.shared.SharedData;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativeDiktatFuelAccordTest {
    @Test void c11RefusalAndSilenceDoNotStartExportsOrChargeEitherColony() throws Exception {
        try (var f = new NativeColonyAccordFixture("sindria",Factions.DIKTAT,"sindria-officer")) {
            var warning=allocate(ProductionWarning.class);
            warning.cause=new SindrianDiktatStandardActivityCause(warning) {
                @Override public int getProgress() { return 9; }
            };
            f.worldData.put(HostileActivityEventIntel.KEY,warning);
            f.rejectAfterReload("FUEL","propose");
            assertNull(SindrianDiktatFuelDeal.get());
            assertFalse(SindrianDiktatHostileActivityFactor.isMadeDeal());
            assertTrue(f.listeners.isEmpty());
            assertFalse(SharedData.getData().getCurrentReport().getNode(MonthlyReport.OUTPOSTS)
                    .getChildren().containsKey("diktat_fuel_fees"));
        }
    }

    @Test void remoteApprovalUsesTheCurrentWarningAndNativeFuelExportsAcrossBothColonies() throws Exception {
        try (var fixture = new NativeColonyAccordFixture("sindria", Factions.DIKTAT, "sindria-officer")) {
            var warning = allocate(ProductionWarning.class);
            warning.cause = new SindrianDiktatStandardActivityCause(warning) {
                @Override public int getProgress() { return warning.level; }
            };
            fixture.worldData.put(HostileActivityEventIntel.KEY, warning);
            fixture.offerBoth("FUEL");
            assertTrue(fixture.board.view("A").isEmpty());

            warning.level = 7;
            var first = fixture.card("A", "propose");
            assertEquals("提议已送交房主", fixture.choose("A", "fuel-stale", first, "propose"));
            warning.level = 0;
            assertEquals("现场条件已变化", fixture.choose("host", "approve-stale",
                    fixture.card("host", "approve"), "approve"));
            assertNull(SindrianDiktatFuelDeal.get());
            assertTrue(fixture.board.view("A").stream().anyMatch(card -> card.state().contains("已失效")));

            warning.level = 9;
            var expedition = allocate(Expedition.class);
            expedition.fleet = fleet(fixture.location, "diktat-leading-fleet", 90);
            fixture.worldData.put(SindrianDiktatPunitiveExpedition.KEY, expedition);
            var live = Map.<String, IntelInfoPlugin>of("diktat-warning-expedition", expedition);
            var nearby = CrisisInterceptions.cards(fixture.sector, fixture.shipA, "A", live);
            assertEquals(List.of("diktat-leading-fleet"), nearby.stream().map(CareerBoard.Card::target).toList());
            var otherSystem = proxy(LocationAPI.class, (name, args) -> null);
            assertTrue(CrisisInterceptions.cards(fixture.sector, fleet(otherSystem, "distant", 0), "B", live).isEmpty());

            fixture.offerBoth("FUEL");
            assertEquals("提议已送交房主", fixture.choose("A", "fuel-proposal", fixture.card("A", "propose"), "propose"));
            assertEquals("原生协议结果已确认", fixture.choose("host", "approve-fuel",
                    fixture.card("host", "approve"), "approve"));
            var agreement = SindrianDiktatFuelDeal.get();
            assertNotNull(agreement);
            assertTrue(SindrianDiktatHostileActivityFactor.isMadeDeal());
            assertEquals(1, expedition.finishCount);
            assertTrue(CrisisInterceptions.cards(fixture.sector, fixture.shipA, "A", live).isEmpty());
            fixture.assertReceipt("A", "FUEL");
            assertEquals(List.of(agreement), fixture.listeners);

            var report = SharedData.getData().getCurrentReport();
            export(report, "colony-one", "fuel", 32_000, true);
            export(report, "colony-two", "fuel", 48_000, true);
            export(report, "colony-two", "ore", 16_000, false);
            assertEquals(80_000f, agreement.computeFuelExportIncome(report.getNode(MonthlyReport.OUTPOSTS)));
            for (int iter = 0; iter < 3; iter++) agreement.reportEconomyTick(iter);
            assertEquals(0f, agreement.getMonthlyReportNode().upkeep);
            agreement.reportEconomyTick(3);
            assertEquals(20_000f, agreement.getMonthlyReportNode().upkeep);
            fixture.reload();
            fixture.assertReceipt("A", "FUEL");
            assertSame(agreement, SindrianDiktatFuelDeal.get());
            var shared = SharedData.getData();
            shared.setPreviousReport(report);
            var nextMonth = new MonthlyReport();
            shared.setCurrentReport(nextMonth);
            export(nextMonth, "colony-one", "fuel", 40_000, true);
            export(nextMonth, "colony-two", "fuel", 60_000, true);
            agreement.reportEconomyTick(3);
            assertEquals(25_000f, agreement.getMonthlyReportNode().upkeep);

            fixture.offerBoth("END_FUEL");
            assertEquals("提议已送交房主", fixture.choose("A", "end-proposal", fixture.card("A", "propose"), "propose"));
            assertEquals("原生协议结果已确认", fixture.choose("host", "end-fuel",
                    fixture.card("host", "approve"), "approve"));
            assertNull(SindrianDiktatFuelDeal.get());
            assertTrue(SindrianDiktatHostileActivityFactor.brokeDeal());
            assertFalse(SindrianDiktatHostileActivityFactor.isMadeDeal());
            assertTrue(fixture.listeners.isEmpty());
            assertEquals(List.of(-.5f), fixture.factionReputationChanges);
            assertEquals(20_000f, shared.getPreviousReport().getNode(MonthlyReport.OUTPOSTS, "diktat_fuel_fees").upkeep);
            var afterTermination = new MonthlyReport();
            shared.setCurrentReport(afterTermination);
            export(afterTermination, "colony-one", "fuel", 40_000, true);
            export(afterTermination, "colony-two", "fuel", 60_000, true);
            for (Object listener : fixture.listeners) {
                if (listener instanceof SindrianDiktatFuelDeal deal) deal.reportEconomyTick(3);
            }
            assertFalse(afterTermination.getNode(MonthlyReport.OUTPOSTS).getChildren().containsKey("diktat_fuel_fees"));
            fixture.reload();
            fixture.assertReceipt("A", "END_FUEL");
            assertEquals(List.of(-.5f), fixture.factionReputationChanges);
            fixture.offerBoth("FUEL");
            assertTrue(fixture.board.view("A").stream().flatMap(card -> card.choices().stream())
                    .noneMatch(choice -> choice.id().equals("propose")));
        }
    }

    private static void export(MonthlyReport report, String colony, String resource, float income, boolean fuel) {
        var port = report.getNode(MonthlyReport.OUTPOSTS, colony);
        var exports = report.getNode(port, resource);
        exports.custom = proxy(CommodityOnMarketAPI.class, (name, args) -> name.equals("isFuel") ? fuel : null);
        exports.income = income;
    }

    private static CampaignFleetAPI fleet(LocationAPI location, String id, float position) {
        return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "getId", "getName" -> id;
            case "getContainingLocation" -> location;
            case "isAlive" -> true;
            case "getVisibilityLevelTo" -> VisibilityLevel.COMPOSITION_DETAILS;
            case "getLocation" -> new Vector2f(position, 0);
            case "getRadius" -> 25f;
            default -> null;
        });
    }

    private static <T> T allocate(Class<T> type) throws Exception {
        var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return type.cast(((sun.misc.Unsafe) field.get(null)).allocateInstance(type));
    }

    private static final class ProductionWarning extends HostileActivityEventIntel {
        int level;
        HostileActivityCause2 cause;
        @Override public HostileActivityCause2 getActivityCause(Class factor, Class type) {
            return type == SindrianDiktatStandardActivityCause.class ? cause : null;
        }
        @Override public HAERandomEventData getRollDataForEvent() { return null; }
    }

    private static final class Expedition extends SindrianDiktatPunitiveExpedition {
        int finishCount;
        CampaignFleetAPI fleet;
        private Expedition(GenericRaidParams params) { super(params); }
        @Override public GenericRaidParams getParams() { return new GenericRaidParams(new Random(1), true); }
        @Override public List<CampaignFleetAPI> getFleets() { return List.of(fleet); }
        @Override public boolean isFailed() { return false; }
        @Override public boolean isSucceeded() { return false; }
        @Override public boolean isEnding() { return finishCount > 0; }
        @Override public void finish(boolean abort) {
            assertFalse(abort);
            finishCount++;
            Global.getSector().getMemoryWithoutUpdate().unset(KEY);
        }
    }
}
