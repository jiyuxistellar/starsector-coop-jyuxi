package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.util.MutableValue;
import coop.testing.ApiProxies;
import exerelin.campaign.intel.InsuranceIntelV2;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexReplicatedInsuranceTest {
    @Test void identicalShipIdsAcrossSeatsOnlyPayForAnActualLocalLossOnce() {
        var old = Global.getSector();
        var settings = Global.getSettings();
        try {
            Global.setSettings(proxy(SettingsAPI.class, (name, args) -> "getString".equals(name) ? "Lost ship" : null));
            for (String owner : List.of("H","A","B","C")) {
                var f = new Fixture();
                Global.setSector(f.sector);
                var insurer = new InsuranceIntelV2();
                insurer.getPolicies().put("same-id", new InsuranceIntelV2.InsurancePolicy(f.member, 17000, 1700));
                var observed = new NexReplicatedInsurance.Claims(f.sector, owner, "return", Set.of("same-id", "unknown-id"), insurer, 0);
                observed.run();
                assertEquals(700f, f.balance.get());
                f.fleet.clear();
                observed.run();
                observed.run();
                new NexReplicatedInsurance.Claims(f.sector, owner, "return", Set.of("same-id"), insurer, 0).run();
                assertEquals(17700f, f.balance.get());
                assertEquals(17000, insurer.getLifetimeClaims());
                assertEquals(17000, insurer.getPremiumMultNumerator());
                assertFalse(insurer.getPolicies().containsKey("same-id"));
                assertSame(f.member, insurer.getClaimsHistory().get(0).member);
                assertEquals(1, insurer.getClaimsHistory().size());
            }
        } finally {
            Global.setSector(old);
            Global.setSettings(settings);
        }
    }

    private static final class Fixture {
        final FleetMemberAPI member = proxy(FleetMemberAPI.class, (name, args) -> "getId".equals(name) ? "same-id" : null);
        final List<FleetMemberAPI> fleet = new ArrayList<>(List.of(member));
        final MutableValue balance = new MutableValue() {
            float value = 700f;
            @Override public float get() { return value; }
            @Override public void set(float amount) { value = amount; }
            @Override public void add(float amount) { value += amount; }
            @Override public void subtract(float amount) { value -= amount; }
        };
        final SectorAPI sector;

        Fixture() {
            var manager = proxy(IntelManagerAPI.class, (name, args) -> null);
            var clock = proxy(CampaignClockAPI.class, (name, args) -> null);
            var cargo = proxy(CargoAPI.class, (name, args) -> "getCredits".equals(name) ? balance : null);
            var members = proxy(FleetDataAPI.class, (name, args) -> "getMembersListCopy".equals(name) ? List.copyOf(fleet) : null);
            var player = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getCargo" -> cargo;
                case "getFleetData" -> members;
                default -> null;
            });
            var save = new HashMap<String,Object>();
            var listeners = ApiProxies.listenerManager(new ArrayList<>());
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPlayerFleet" -> player;
                case "getIntelManager" -> manager;
                case "getListenerManager" -> listeners;
                case "getClock" -> clock;
                case "getPersistentData" -> save;
                default -> null;
            });
        }
    }
}
