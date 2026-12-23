package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.missions.SecurityCodes;
import com.fs.starfarer.api.impl.campaign.missions.SpySatDeployment;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.loading.PersonMissionSpec;
import exerelin.campaign.intel.missions.Nex_CBHegInspector;
import exerelin.campaign.intel.missions.remnant.RemnantCustomBounty;
import exerelin.campaign.intel.missions.remnant.RemnantQuestUtils;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexExpandedContactFlowTest {
    @Test void nativeDissonantRegistrationMakesTheTwoStockMissionsEligibleAndBothSettleForTheirOwner() throws Exception {
        var oldSector = Global.getSector();
        var oldSettings = Global.getSettings();
        var oldFactory = Global.getFactory();
        try {
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
            var codes = spec("seco","underworld",SecurityCodes.class);
            var satellite = spec("ssat","military, underworld",SpySatDeployment.class);
            var bounty = spec("nex_remcb","remnant",RemnantCustomBounty.class);
            var specs = Map.of("seco",codes,"ssat",satellite,"nex_remcb",bounty);
            Global.setSettings(proxy(SettingsAPI.class,(name,args) -> switch (name) {
                case "getString" -> "Midnight Dissonant";
                case "getColor" -> Color.WHITE;
                case "getInt" -> "contactMaxMissionsWithBonus".equals(args[0]) ? 3 : 1;
                case "getMissionSpec" -> specs.get(args[0]);
                case "getAllMissionSpecs" -> List.copyOf(specs.values());
                default -> null;
            }));
            var people = new HashMap<String,PersonAPI>();
            var directory = proxy(ImportantPeopleAPI.class,(name,args) -> switch (name) {
                case "getPerson" -> people.get(args[0]);
                case "addPerson" -> { var person = (PersonAPI)args[0];people.put(person.getId(),person);yield null; }
                default -> null;
            });
            var tags = new LinkedHashSet<String>();
            var personId = new String[]{"random-remnant"};
            var fullName = new FullName("Random","Remnant",FullName.Gender.FEMALE);
            var factionRef = new FactionAPI[1];
            var volunteer = proxy(PersonAPI.class,(name,args) -> switch (name) {
                case "getId" -> personId[0];
                case "setId" -> { personId[0] = (String)args[0];yield null; }
                case "getName" -> fullName;
                case "getFaction" -> factionRef[0];
                case "addTag" -> { tags.add((String)args[0]);yield null; }
                case "getTags" -> tags;
                default -> null;
            });
            factionRef[0] = proxy(FactionAPI.class,(name,args) -> switch (name) {
                case "getId" -> Factions.REMNANTS;
                case "createRandomPerson" -> volunteer;
                default -> null;
            });
            var sector = proxy(SectorAPI.class,(name,args) -> switch (name) {
                case "getImportantPeople" -> directory;
                case "getFaction" -> Factions.REMNANTS.equals(args[0]) ? factionRef[0] : null;
                default -> null;
            });
            Global.setSector(sector);
            var onPort = new LinkedHashSet<PersonAPI>();
            var port = proxy(MarketAPI.class,(name,args) -> {
                if ("addPerson".equals(name)) onPort.add((PersonAPI)args[0]);
                return null;
            });

            var contact = RemnantQuestUtils.createDissonant(port);
            assertSame(contact,RemnantQuestUtils.getDissonant());
            assertEquals(Set.of(contact),onPort);
            assertEquals(List.of(bounty),BaseMissionHub.getMissionsForPerson(contact));
            RemnantQuestUtils.setupRemnantContactMissions();
            assertEquals(Set.copyOf(specs.values()),Set.copyOf(BaseMissionHub.getMissionsForPerson(contact)));
            assertTrue(new RemnantCustomBounty().getCreators().stream().anyMatch(Nex_CBHegInspector.class::isInstance));

            PersonalSecurityCodeTest.verifyActualContactCode(false,contact.getId(),contact.getFaction().getId());
            NativeSpySatDeploymentTest.verifyDeployment(false,false,contact.getId(),contact.getFaction().getId());
        } finally {
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
            Global.setFactory(oldFactory);
        }
    }

    private static PersonMissionSpec spec(String id,String tags,Class<?> implementation) throws Exception {
        return new PersonMissionSpec(new JSONObject().put("mission id",id).put("tagsAny",tags)
                .put("plugin",implementation.getName()));
    }
}
