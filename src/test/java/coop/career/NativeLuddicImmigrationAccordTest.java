package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.intel.LuddicChurchImmigrationDeal;
import com.fs.starfarer.api.impl.campaign.intel.events.HostileActivityCause2;
import com.fs.starfarer.api.impl.campaign.intel.events.HostileActivityEventIntel;
import com.fs.starfarer.api.impl.campaign.intel.events.LuddicChurchHostileActivityFactor;
import com.fs.starfarer.api.impl.campaign.intel.events.LuddicChurchStandardActivityCause;
import com.fs.starfarer.api.impl.campaign.intel.group.FGBlockadeAction.FGBlockadeParams;
import com.fs.starfarer.api.impl.campaign.intel.group.KnightsOfLuddTakeoverExpedition;
import coop.testing.ApiProxies;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativeLuddicImmigrationAccordTest {
    @Test void c12RefusalAndSilenceLeaveTheChurchActivityIntact() throws Exception {
        try (var f = new NativeColonyAccordFixture("killa",Factions.LUDDIC_CHURCH,"church-officer")) {
            var warning=allocate(ChurchWarning.class);
            var cause=new LuddicChurchStandardActivityCause(warning);
            warning.cause=cause;
            f.worldData.put(HostileActivityEventIntel.KEY,warning);
            f.conditions.put("colony-one",Set.of(Conditions.LUDDIC_MAJORITY));
            assertEquals(6,cause.getProgress());
            f.rejectAfterReload("MIGRATION","propose");
            assertEquals(6,cause.getProgress());
            assertNull(LuddicChurchImmigrationDeal.get());
            assertFalse(LuddicChurchHostileActivityFactor.isMadeDeal());
        }
    }

    @Test void churchAgreementSuspendsTheActualMajorityCauseAndSurvivesReloadAndLeaseChanges() throws Exception {
        try (var f = new NativeColonyAccordFixture("killa", Factions.LUDDIC_CHURCH, "church-officer")) {
            var warning = allocate(ChurchWarning.class);
            var nativeCause = new LuddicChurchStandardActivityCause(warning);
            warning.cause = nativeCause;
            f.worldData.put(HostileActivityEventIntel.KEY, warning);
            f.offerBoth("MIGRATION");
            assertEquals(0, nativeCause.getProgress());
            assertTrue(f.board.view("A").isEmpty());
            f.conditions.put("colony-one", Set.of(Conditions.LUDDIC_MAJORITY));
            assertEquals(6, nativeCause.getProgress());
            f.conditions.put("colony-two", Set.of(Conditions.LUDDIC_MAJORITY));
            assertEquals(11, nativeCause.getProgress());

            var expedition = allocate(Expedition.class);
            expedition.leader = fleet(f.location, "knights-expedition", 80);
            f.worldData.put(KnightsOfLuddTakeoverExpedition.KEY, expedition);
            var active = Map.<String, IntelInfoPlugin>of("knights", expedition);
            var intercepts = CrisisInterceptions.cards(f.sector, f.shipA, "A", active);
            assertEquals(List.of("knights-expedition"), intercepts.stream().map(CareerBoard.Card::target).toList());
            var distant = proxy(LocationAPI.class, (name, args) -> null);
            assertTrue(CrisisInterceptions.cards(f.sector, fleet(distant, "distant", 0), "B", active).isEmpty());

            var combatResult = allocate(LuddicChurchHostileActivityFactor.class);
            combatResult.reportFGIAborted(expedition);
            assertTrue(LuddicChurchHostileActivityFactor.isDefeatedExpedition());
            assertEquals(0, nativeCause.getProgress());
            assertTrue(f.board.view("A").isEmpty());
            // Use the still-active expedition branch for the diplomatic settlement.
            LuddicChurchHostileActivityFactor.setDefeatedExpedition(false);
            assertEquals("提议已送交房主", f.choose("A", "immigration-request", f.card("A", "propose"), "propose"));
            assertEquals("原生协议结果已确认", f.choose("host", "immigration-approve", f.card("host", "approve"), "approve"));
            var agreement = LuddicChurchImmigrationDeal.get();
            assertNotNull(agreement);
            assertTrue(LuddicChurchHostileActivityFactor.isMadeDeal());
            assertEquals(0, nativeCause.getProgress());
            assertEquals(1, expedition.finishCount);
            assertTrue(CrisisInterceptions.cards(f.sector, f.shipA, "A", active).isEmpty());
            assertTrue(f.markets.get("colony-one").hasCondition(Conditions.LUDDIC_MAJORITY));
            assertTrue(f.markets.get("colony-two").hasCondition(Conditions.LUDDIC_MAJORITY));
            f.assertReceipt("A", "MIGRATION");
            var signed = f.accords.state();
            f.reload();
            f.assertReceipt("A", "MIGRATION");
            assertSame(agreement, LuddicChurchImmigrationDeal.get());

            f.offerBoth("END_MIGRATION");
            assertEquals("提议已送交房主", f.choose("A", "church-end-request", f.card("A", "propose"), "propose"));
            assertEquals("原生协议结果已确认", f.choose("host", "church-end-approve", f.card("host", "approve"), "approve"));
            assertNull(LuddicChurchImmigrationDeal.get());
            assertTrue(LuddicChurchHostileActivityFactor.brokeDeal());
            assertEquals(11, nativeCause.getProgress());
            assertEquals(List.of(-.25f), f.factionReputationChanges);
            assertEquals(1, f.playerData.get(MemFlags.PLAYER_UNTRUSTWORTHY));
            var ended = f.accords.state();
            f.reload();
            f.assertReceipt("A", "END_MIGRATION");
            assertEquals(List.of(-.25f), f.factionReputationChanges);
            f.offerBoth("MIGRATION");
            assertTrue(f.board.view("A").stream().flatMap(card -> card.choices().stream())
                    .noneMatch(choice -> choice.id().equals("propose")));

            var guestSaved = new HashMap<String, Object>();
            var guestPlayer = ApiProxies.memory(new HashMap<>());
            var guestWorld = ApiProxies.memory(new HashMap<>());
            var guest = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> guestSaved;
                case "getPlayerMemoryWithoutUpdate" -> guestPlayer;
                case "getMemoryWithoutUpdate" -> guestWorld;
                default -> null;
            });
            Global.setSector(guest);
            CareerColonyAccords.mirror(guest, "lease-1", signed);
            assertTrue(LuddicChurchHostileActivityFactor.isMadeDeal());
            CareerColonyAccords.mirror(guest, "lease-2", ended);
            CareerColonyAccords.mirror(guest, "lease-2", signed);
            assertFalse(LuddicChurchHostileActivityFactor.isMadeDeal());
            assertTrue(LuddicChurchHostileActivityFactor.brokeDeal());
        }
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

    private static final class ChurchWarning extends HostileActivityEventIntel {
        HostileActivityCause2 cause;
        @Override public HostileActivityCause2 getActivityCause(Class factor, Class type) {
            return type == LuddicChurchStandardActivityCause.class ? cause : null;
        }
        @Override public HAERandomEventData getRollDataForEvent() { return null; }
    }

    private static final class Expedition extends KnightsOfLuddTakeoverExpedition {
        int finishCount;
        CampaignFleetAPI leader;
        private Expedition(GenericRaidParams params, FGBlockadeParams blockade) { super(params, blockade); }
        @Override public GenericRaidParams getParams() { return new GenericRaidParams(new Random(11), true); }
        @Override public List<CampaignFleetAPI> getFleets() { return List.of(leader); }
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
