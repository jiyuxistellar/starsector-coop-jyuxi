package coop.rewards;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty;
import com.fs.starfarer.api.impl.campaign.missions.cb.CBDerelict;
import com.fs.starfarer.api.impl.campaign.missions.cb.CBRemnant;
import com.fs.starfarer.api.impl.campaign.missions.cb.CBRemnantPlus;
import com.fs.starfarer.api.impl.campaign.missions.cb.CustomBountyCreator;
import com.fs.starfarer.api.impl.campaign.missions.cb.MilitaryCustomBounty;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.util.MutableValue;
import coop.career.CoopEncounterRounds;
import coop.career.CoopVanillaRemnantBounty;
import coop.testing.ApiProxies;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.vector.Vector2f;

import java.lang.invoke.MethodHandles;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static coop.testing.CoopD11CMFixtures.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopVanillaRemnantBountyPayoutTest {
    @ParameterizedTest
    @ValueSource(strings = {"CBRemnant", "CBRemnantPlus", "CBDerelict"})
    void actualNativeMilitaryBountyPaysAccepterAndOnlyTheSealedBattleAttendeesOnce(String creatorName) throws Throwable {
        var oldSettings = Global.getSettings();
        var oldFactory = Global.getFactory();
        try (var rig = new CoopD11DMMissionRewardsTest.Rig(4)) {
            var host = rig.party.host;
            var actor = rig.party.a;
            var helper = rig.party.b;
            var observer = rig.party.c;
            var credits = new MutableValue(0);
            var xp = new AtomicLong();
            var save = new HashMap<String, Object>();
            MemoryAPI giverMemory = ApiProxies.memory(new HashMap<>());
            MemoryAPI sectorMemory = ApiProxies.memory(new HashMap<>());
            Global.setSettings(ApiProxies.whiteSettings());
            var cargo = api(CargoAPI.class, (name, args) -> switch (name) {
                case "getCredits" -> credits;
                case "getStacksCopy" -> List.of();
                default -> null;
            });
            Global.setFactory(api(FactoryAPI.class, (name, args) -> name.equals("createCargo") ? cargo : null));
            var mission = new MilitaryCustomBounty();
            mission.setMissionId("mcb");
            var giver = api(PersonAPI.class, (name, args) -> switch (name) {
                case "getMemory", "getMemoryWithoutUpdate" -> giverMemory;
                case "getId" -> "original-giver";
                default -> null;
            });
            var captain = api(PersonAPI.class, (name, args) -> null);
            var member = api(FleetMemberAPI.class, (name, args) -> switch (name) {
                case "getId" -> "original-flagship";
                case "getCaptain" -> captain;
                default -> null;
            });
            var location = api(LocationAPI.class, (name, args) -> null);
            var fleet = api(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId" -> "remnant-target";
                case "getEventListeners" -> List.of(mission);
                case "getFlagship" -> member;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f(100f, 0f);
                case "isInCurrentLocation" -> true;
                default -> null;
            });
            var player = api(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getCargo" -> cargo;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                default -> null;
            });
            var stats = api(MutableCharacterStatsAPI.class, (name, args) -> {
                if (name.equals("addXP")) xp.addAndGet((long) args[0]);
                return null;
            });
            var clock = api(CampaignClockAPI.class, (name, args) -> name.equals("getTimestamp") ? 10L : null);
            var intel = api(IntelManagerAPI.class, (name, args) ->
                    name.equals("hasIntel") && args[0] == mission);
            var sector = api(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> save;
                case "getMemory", "getMemoryWithoutUpdate" -> sectorMemory;
                case "getPlayerStats" -> stats;
                case "getPlayerFleet" -> player;
                case "getClock" -> clock;
                case "getEntityById" -> fleet;
                case "getIntelManager" -> intel;
                default -> null;
            });
            Global.setSector(sector);
            mission.setPersonOverride(giver);
            mission.setCreditReward(9000);
            mission.setXPReward(1500);
            mission.setRepRewardPerson(0f);
            mission.setRepRewardFaction(0f);
            mission.setSuccessStage(BaseCustomBounty.Stage.COMPLETED);
            var descriptor = new CustomBountyCreator.CustomBountyData();
            descriptor.fleet = fleet;
            CustomBountyCreator creator = switch (creatorName) {
                case "CBRemnant" -> new CBRemnant();
                case "CBRemnantPlus" -> new CBRemnantPlus();
                case "CBDerelict" -> new CBDerelict();
                default -> throw new AssertionError(creatorName);
            };
            set(BaseCustomBounty.class, mission, "creator", CustomBountyCreator.class, creator);
            set(BaseCustomBounty.class, mission, "target", PersonAPI.class, captain);
            set(BaseCustomBounty.class, mission, "data", CustomBountyCreator.CustomBountyData.class, descriptor);
            set(BaseHubMission.class, mission, "currentStage", Object.class, BaseCustomBounty.Stage.BOUNTY);
            giverMemory.set("$mcb_ref", mission);
            mission.connectWithMemoryFlag(BaseCustomBounty.Stage.BOUNTY, BaseCustomBounty.Stage.COMPLETED, giver, "$mcb_completed");

            var scenario = new CoopD11DMMissionRewardsTest.Fake() {
                @Override public CoopSharedMissionRewards.Observation read(Object item) {
                    var result = mission.getResult();
                    return new CoopSharedMissionRewards.Observation(MilitaryCustomBounty.class.getName(), "Stock military bounty",
                            result == null, result != null, result != null && result.success, true, 9000, 1500,
                            result == null ? 0 : result.reward, result == null ? 0 : result.xp,
                            fleet.getId(), "Remnants", "system", "");
                }
            };
            rig.game.put(host, scenario);
            rig.recreate(host);
            scenario.intel.add(mission);
            rig.managers.get(host).accepted(mission);
            rig.tick();
            CoopVanillaRemnantBounty.accepted(sector, host.id(), mission);
            CoopEncounterRounds.seal(save, "round", "", actor.id(), actor.id(),
                    Set.of(actor.id(), helper.id()), Set.of(fleet.getId()));
            CoopEncounterRounds.confirmCasualties(save, "round", actor.id(), fleet.getId(), 11L, Set.of(member.getId()));
            CoopVanillaRemnantBounty.witnessCasualty(sector, host.id(), "round", actor.id(), fleet.getId());
            CoopEncounterRounds.settleCasualtyReturn(save, "round", actor.id(), fleet.getId());
            for (int retry = 0; retry < 2; retry++)
                CoopVanillaRemnantBounty.completeWinningReturn(sector, host.id(), "round", actor.id(), fleet.getId(),
                        (original, roster) -> rig.managers.get(host).pinRegisteredMilitaryBounty(original, "round", roster));

            assertEquals(BaseCustomBounty.Stage.COMPLETED, mission.getCurrentStage());
            assertTrue(mission.getResult().success);
            assertEquals(9000f, credits.get());
            assertEquals(1500L, xp.get());
            rig.recreate(host);
            for (int attempt = 0; attempt < 4; attempt++) rig.tick();
            assertEquals(9000, rig.game.get(actor).credits);
            assertEquals(9000, rig.game.get(helper).credits);
            assertEquals(0, rig.game.get(observer).credits);
            assertEquals(0, rig.game.get(observer).xp);
            assertEquals(0, scenario.awards);
            assertEquals("PAID", rig.hostRow().getString("phase"));
        } finally {
            Global.setSettings(oldSettings);
            Global.setFactory(oldFactory);
        }
    }

    private static void set(Class<?> owner, Object instance, String field, Class<?> type, Object value) throws Throwable {
        MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).findSetter(owner, field, type).invoke(instance, value);
    }
}
