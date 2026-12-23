package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.impl.campaign.missions.TacticallyBombardColony;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD.BombardType;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.Nex_MarketCMD;
import exerelin.campaign.DiplomacyManager;
import exerelin.campaign.diplomacy.DiplomacyBrain;
import exerelin.campaign.intel.missions.Nex_TacticallyBombardColony;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.Random;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexTacticalBombardmentTest {
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void theDContractChecksARealTacticalStrikeAgainstItsOwnDeadline(boolean expired) throws Exception {
        try (var world = new NativeTacticalBombardmentTest.World()) {
            var actual = world.contract(new Nex_TacticallyBombardColony());
            assertFalse(NativeRaidAssignments.supported(actual));
            assertTrue(NexMilitaryContract.supported(actual));
            world.board();
            String id = NativeCareerMissions.savedIdentity(world.sector, actual);
            assertNotNull(id);
            var nex = reopen(world);
            var quote = nex.cards("H").stream().filter(card -> card.id().equals(NexMissionWork.PREFIX + id)).findFirst().orElseThrow();
            assertEquals("执行权与报酬已交给该玩家", nex.execute("H", quote, "give." + CareerBoard.hash("A")));
            if (expired) FourPlayerFieldReviewTest.field(actual, "elapsed", 121f);

            var strike = world.bombard("A", world.target, new NexStrike(BombardType.TACTICAL)::run);
            assertEquals(55f, world.fuel.get("A"));
            assertEquals(100f, world.fuel.get("H"));
            assertEquals(List.of("militarybase"), strike.industries().stream().map(row -> row.industryId()).toList());
            assertTrue(world.target.days >= 60f && world.target.days <= 75f);
            assertEquals(world.target.days, strike.industries().get(0).disruptedDays());
            assertEquals(0, world.target.civilian.getDisruptedDays());
            assertEquals(1, world.standing.size());
            assertEquals("A", world.standing.get(0).seat());
            assertEquals("victim", world.standing.get(0).faction());
            assertEquals(-.05f, world.standing.get(0).delta(), .0001f);

            nex = reopen(world);
            nex.raid("B", strike);
            assertEquals(TacticallyBombardColony.Stage.BOMBARD, actual.getCurrentStage());
            nex.raid("A", strike);
            nex.raid("A", strike);
            var payment = world.transfers().pending("A").stream().filter(effect -> "CREDITS".equals(effect.kind())).toList();
            if (expired) {
                assertEquals(TacticallyBombardColony.Stage.BOMBARD, actual.getCurrentStage());
                assertTrue(payment.isEmpty());
            } else {
                assertEquals(TacticallyBombardColony.Stage.COMPLETED, actual.getCurrentStage());
                assertTrue(actual.getResult().success);
                assertEquals(1, payment.size());
                assertEquals(80_000, payment.get(0).quantity());
                reopen(world).raid("A", strike);
                assertEquals(payment, world.transfers().pending("A").stream().filter(effect -> "CREDITS".equals(effect.kind())).toList());
                world.applyPayoutOnce(payment.get(0));
            }
            assertTrue(world.transfers().pending("H").isEmpty());
            assertTrue(world.transfers().pending("B").isEmpty());
        }
    }

    @Test void theDCombatMenuKeepsFuelAndSaturationEffectsOnTheRightSeat() {
        for (String saturationActor : List.of("H", "A")) {
            String tacticalActor = saturationActor.equals("H") ? "A" : "H";
            try (var world = new NativeTacticalBombardmentTest.World()) {
                new BombardmentDiplomacy(world.save);
                var tactical = world.bombard(tacticalActor, world.otherPort, new NexStrike(BombardType.TACTICAL)::run);
                world.target.allowCivilianRaid = true;
                var saturation = world.bombard(saturationActor, world.target, new NexStrike(BombardType.SATURATION)::run);
                NativeTacticalBombardmentTest.assertBombardmentResults(world, tacticalActor, saturationActor, tactical, saturation);
            }
        }
    }

    static NexPrivateMissions reopen(NativeTacticalBombardmentTest.World world) {
        var transfers = world.transfers();
        return new NexPrivateMissions(world.sector, "H", transfers, (seat, market) -> false,
                () -> Map.of("A", "A", "B", "B"), new NexGuestInvasions(world.sector, "H", transfers),
                seat -> true, () -> 10_000L, () -> 4_000L);
    }

    private static final class BombardmentDiplomacy extends DiplomacyManager {
        private BombardmentDiplomacy(Map<String, Object> save) { save.put(MANAGER_MAP_KEY, this); }

        @Override protected float getDiplomacyInterval() { return getBaseInterval(); }

        @Override public DiplomacyBrain getDiplomacyBrain(String faction) {
            return getDiplomacyBrains().computeIfAbsent(faction, BombardmentDisposition::new);
        }
    }

    private static final class BombardmentDisposition extends DiplomacyBrain {
        private final Map<String, DispositionEntry> entries = new java.util.HashMap<>();

        private BombardmentDisposition(String faction) { super(faction); }

        @Override public DispositionEntry getDisposition(String faction) {
            return entries.computeIfAbsent(faction, DispositionEntry::new);
        }
    }

    private static final class NexStrike extends Nex_MarketCMD {
        private final BombardType type;

        private NexStrike(BombardType type) { this.type = type; }

        void run(CampaignFleetAPI raider, NativeTacticalBombardmentTest.Target port) {
            playerFleet = raider;
            market = port.market;
            faction = port.faction;
            text = proxy(TextPanelAPI.class, (name, args) -> null);
            dialog = NativeTacticalBombardmentTest.strikeDialog();
            var nativeConfirmation = new NexTempData(null);
            nativeConfirmation.attackerFaction = Global.getSector().getPlayerFaction();
            nativeConfirmation.targetFaction = port.faction;
            nativeConfirmation.sizeBeforeBombardment = port.market.getSize();
            temp = nativeConfirmation;
            NativeTacticalBombardmentTest.configure(temp, port, type);
            bombardConfirm();
        }

        @Override protected Random getRandom() { return new Random(0); }
        @Override protected void addMilitaryResponse() { }
        @Override protected void addBombardContinueOption() { }
    }
}
