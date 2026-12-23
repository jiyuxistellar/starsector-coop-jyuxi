package coop.career;

import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty.DifficultyChoice;
import com.fs.starfarer.api.impl.campaign.missions.cb.CBDeserter;
import com.fs.starfarer.api.impl.campaign.missions.cb.CBPirate;
import exerelin.campaign.intel.missions.Nex_CBHegInspector;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class NexMilitaryContactBountyLifecycleTest {
    @Test
    void militaryContactRegistersTheNexerelinInspectorWithItsOwnOriginalDeadline() {
        var inspector = new Nex_CBHegInspector();
        try (var world = new MilitaryContactBountyLifecycleTest.World(List.of(new CBPirate(), new CBDeserter(), inspector))) {
            var military = world.east.request(DifficultyChoice.HIGH);
            var ordinary = world.west.request(DifficultyChoice.NORMAL);
            assertEquals("Nex_CBHegInspector", military.creator());
            assertEquals("CBDeserter", ordinary.creator());
            var inspection = world.prepare(world.east, military);
            var other = world.prepare(world.west, ordinary);
            world.accept(world.east, military, inspection);
            world.accept(world.west, ordinary, other);
            var mission = (BaseCustomBounty) world.east.personMemory.get(military.ref());
            var limit = CoopVanillaRemnantBounty.timeLimit(mission);
            assertEquals(inspector.getBountyDays(), limit.days);
            assertSame(world.east.system, limit.noLimitWhileInSystem);
            assertEquals(inspection.target(), CoopVanillaRemnantBounty.originalTarget(mission).fleet().getId());

            String target = inspection.target();
            String flagship = target + "-flag";
            long wonAt = world.sector.getClock().getTimestamp() + 1;
            CoopEncounterRounds.seal(world.save,"outsider","","B","B",Set.of("B"),Set.of(target));
            CoopEncounterRounds.confirmCasualties(world.save,"outsider","B",target,wonAt,Set.of("other-flagship"));
            CoopGuestMilitaryBounty.recordWinningCasualty(world.sector,"host","outsider","B",target);
            assertEquals("ACTIVE",CoopGuestMilitaryBounty.contracts(world.sector,"A").get(0).state());

            CoopEncounterRounds.seal(world.save,"original","","A","A",Set.of("A"),Set.of(target));
            CoopEncounterRounds.confirmCasualties(world.save,"original","A",target,wonAt,Set.of(flagship));
            CoopGuestMilitaryBounty.recordWinningCasualty(world.sector,"host","original","A",target);
            CoopEncounterRounds.settleCasualtyReturn(world.save,"original","A",target);
            CoopGuestMilitaryBounty.confirmWinningReturn(world.sector,"host","original","A",target);
            CoopGuestMilitaryBounty.reconcile(world.sector,"host");
            assertEquals(BaseCustomBounty.Stage.COMPLETED,mission.getCurrentStage());
            var effects = new CareerTransfers(world.save,"host");
            assertEquals(List.of(30_000),effects.pending("A").stream().filter(e->"CREDITS".equals(e.kind()))
                    .map(CareerTransfers.Effect::quantity).toList());
            assertTrue(effects.pending("B").isEmpty());
            CoopGuestMilitaryBounty.reconcile(world.sector,"host");
            assertEquals(1,effects.pending("A").stream().filter(e->"CREDITS".equals(e.kind())).count());
        }
    }
}
