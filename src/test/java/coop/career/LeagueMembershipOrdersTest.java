package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.intel.GensHannanMachinations;
import com.fs.starfarer.api.impl.campaign.intel.PerseanLeagueMembership;
import com.fs.starfarer.api.impl.campaign.intel.group.FGBlockadeAction.FGBlockadeParams;
import com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI;
import com.fs.starfarer.api.impl.campaign.intel.group.PerseanLeagueBlockade;
import coop.fleet.CoopMirrorTags;
import coop.testing.ApiProxies;
import org.lwjgl.util.vector.Vector2f;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class LeagueMembershipOrdersTest {
    @Test void c10RefusalAndSilenceDoNotStartFeesOrEndBlockade() throws Exception {
        try (var f = new NativeColonyAccordFixture("kazeron",Factions.PERSEAN,People.REYNARD_HANNAN)) {
            var blockade=blockade(f);
            PerseanLeagueMembership.setDefeatedBlockade(true);
            f.rejectAfterReload("LEAGUE","HANNAN");
            assertNull(PerseanLeagueMembership.get());
            assertFalse(PerseanLeagueMembership.isPayingHouseHannan());
            assertEquals(0,blockade.endings);
        }
    }

    @Test void firstGuestProposalEndsThePinnedBlockadeAndPreservesNativeFeesThroughReload() throws Exception {
        try (var f = new NativeColonyAccordFixture("kazeron", Factions.PERSEAN, People.REYNARD_HANNAN)) {
            var blockade = blockade(f);
            var live = Map.<String, IntelInfoPlugin>of("native-blockade", blockade);
            for (String actor : List.of("A", "B")) {
                var visitor = actor.equals("A") ? f.shipA : f.shipB;
                var intercept = CrisisInterceptions.cards(f.sector, visitor, actor, live);
                assertEquals(1, intercept.size());
                assertEquals("blockade-lead", intercept.get(0).target());
                assertEquals(actor, intercept.get(0).owner());
            }
            PerseanLeagueMembership.setDefeatedBlockade(true);
            f.offerBoth("LEAGUE");
            var a = f.card("A", "HANNAN");
            var b = f.card("B", "HANNAN");
            assertEquals("提议已送交房主", f.choose("A", "join", a, "HANNAN"));
            assertEquals("可用操作已变化，请刷新", f.choose("B", "other-join", b, "HANNAN"));
            var approval = f.card("host", "approve");
            assertEquals("可用操作已变化，请刷新", f.choose("B", "other-approve", approval, "approve"));
            assertEquals("已提交联盟决定，等待原生结果与本人付款回执",
                    f.choose("host", "approve-join", approval, "approve"));
            var membership = PerseanLeagueMembership.get();
            assertNotNull(membership);
            assertTrue(PerseanLeagueMembership.isGoodDeal());
            assertTrue(PerseanLeagueMembership.isPayingHouseHannan());
            assertEquals(-8_000, membership.computeCreditsPerMonth());
            for (int iter = 0; iter < 4; iter++) membership.reportEconomyTick(iter);
            assertEquals(8_000f, membership.getMonthlyReportNode().upkeep);
            assertEquals(1, blockade.endings);
            assertNull(PerseanLeagueBlockade.get());
            assertTrue(CrisisInterceptions.cards(f.sector, f.shipA, "A", live).isEmpty());
            f.assertReceipt("A", "LEAGUE");
            assertTrue(f.board.view("B").stream().noneMatch(c -> c.id().endsWith(".receipt")));

            f.reload();
            assertSame(membership, PerseanLeagueMembership.get());
            assertEquals("已提交联盟决定，等待原生结果与本人付款回执",
                    f.choose("host", "approve-join", approval, "approve"));
            assertEquals(1, blockade.endings);
            f.assertReceipt("A", "LEAGUE");

            f.approve("STOP_HANNAN");
            assertFalse(PerseanLeagueMembership.isPayingHouseHannan());
            assertNotNull(GensHannanMachinations.get());
            assertEquals(0, membership.computeCreditsPerMonth());
            membership.reportEconomyTick(0);
            assertEquals(8_000f, membership.getMonthlyReportNode().upkeep);
            assertEquals(1, f.playerData.get(MemFlags.PLAYER_UNTRUSTWORTHY));
            f.approve("RESUME_HANNAN");
            assertTrue(PerseanLeagueMembership.isPayingHouseHannan());
            assertTrue(GensHannanMachinations.isAgreedToPayHouseHannanAgain());
            assertEquals(-8_000, membership.computeCreditsPerMonth());
            f.approve("LEAVE_LEAGUE");
            assertFalse(PerseanLeagueMembership.isLeagueMember());
            assertEquals(1, PerseanLeagueMembership.getNumTimesLeftLeague());
            assertNull(PerseanLeagueMembership.get());
            assertEquals(1, blockade.endings);
            assertFalse(f.board.view("A").stream().anyMatch(card -> card.choices().stream().anyMatch(c -> c.id().equals("STANDARD"))));
        }
    }

    private static ObservedBlockade blockade(NativeColonyAccordFixture fixture) throws Exception {
        var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        var nativeBlockade = (ObservedBlockade) ((sun.misc.Unsafe) field.get(null)).allocateInstance(ObservedBlockade.class);
        var memory = ApiProxies.memory(new HashMap<>(Map.of(CoopMirrorTags.NPC_MIRROR_TAG, "blockade-lead")));
        nativeBlockade.fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "isAlive", "isVisibleToPlayerFleet" -> true;
            case "getId", "getName" -> "blockade-lead";
            case "getVisibilityLevelTo" -> SectorEntityToken.VisibilityLevel.COMPOSITION_DETAILS;
            case "getMemoryWithoutUpdate" -> memory;
            case "getContainingLocation" -> fixture.location;
            case "getLocation" -> new Vector2f(90, 0);
            case "getRadius" -> 20f;
            default -> null;
        });
        fixture.worldData.put(PerseanLeagueBlockade.KEY, nativeBlockade);
        return nativeBlockade;
    }


    private static final class ObservedBlockade extends PerseanLeagueBlockade {
        int endings;
        CampaignFleetAPI fleet;
        private ObservedBlockade(GenericRaidFGI.GenericRaidParams raid, FGBlockadeParams block) {
            super(raid, block);
        }
        @Override public GenericRaidFGI.GenericRaidParams getParams() {
            return new GenericRaidFGI.GenericRaidParams(new java.util.Random(17), true);
        }
        @Override public List<CampaignFleetAPI> getFleets() { return List.of(fleet); }
        @Override public boolean isEnding() { return endings > 0; }
        @Override public boolean isFailed() { return false; }
        @Override public boolean isSucceeded() { return false; }
        @Override public void finish(boolean abort) {
            assertFalse(abort);
            endings++;
            Global.getSector().getMemoryWithoutUpdate().unset(KEY);
        }
    }

    @Test void stockArgumentsAndPhysicalForgePledgesKeepTheSameOfferAcrossFourSeats() {
        assertEquals(List.of("STANDARD"), options(0,false,false));
        assertEquals(List.of("STANDARD","BOTH"), options(0,true,true));
        assertEquals(List.of("STANDARD","FORGE"), options(1,false,true));
        assertEquals(List.of("STANDARD","VICTORIES","HANNAN"), options(2,true,false));
        var transfers = new CareerTransfers(new HashMap<>(),"H");
        for (String player : List.of("H","A","B","C")) {
            String id = "league." + UUID.randomUUID() + ".forge";
            assertFalse(LeagueMembershipOrders.forgeDebit(id, Items.CORRUPTED_NANOFORGE, "", -1));
            assertFalse(LeagueMembershipOrders.forgeDebit(id, Items.PRISTINE_NANOFORGE, "different recipient", -1));
            var fee = new CareerTransfers.Effect(id,player,LeagueMembershipOrders.FORGE_DEBIT,Items.PRISTINE_NANOFORGE,"",-1);
            transfers.queue(fee);
            transfers.queue(fee);
            for (String other : List.of("H","A","B","C")) if (!player.equals(other)) {
                transfers.acknowledge(other,id,"APPLIED");
                assertTrue(transfers.pending(other).isEmpty());
            }
            assertEquals(List.of(fee),transfers.pending(player));
            transfers.acknowledge(player,id,"APPLIED");
            assertTrue(transfers.pending(player).isEmpty());
        }
    }

    private static List<String> options(int wins, boolean trusted, boolean forge) {
        return LeagueMembershipOrders.choices(wins,trusted,forge).stream().map(CareerBoard.Choice::id).toList();
    }

    @Test void remoteDirectoryRejectsForeignSeatsAndLetsTheHostOpenLegacyColonies() {
        for (String owner : List.of("H","A","B","C")) for (String actor : List.of("H","A","B","C")) {
            assertEquals(owner.equals(actor), NexRemoteContacts.mayOpen(actor, !"H".equals(actor), owner));
            assertEquals("H".equals(actor), NexRemoteContacts.mayOpen(actor, !"H".equals(actor), null));
        }
    }
}
