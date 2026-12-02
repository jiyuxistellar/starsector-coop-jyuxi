package coop.career;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMission;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import static org.junit.jupiter.api.Assertions.*;

class AcademyResearchOffersTest {
    @Test
    void anUnopenedNativeHubRestoredFromSaveOffersTheQueryAction() {
        var previousSettings = Global.getSettings();
        try {
            Global.setSettings(proxy(SettingsAPI.class, method -> null));
            var fixture = new Room();
            fixture.hub.initialized = false;
            var adapter = new AcademyResearchOffers(fixture.sector);
            var actor = fixture.actor(100f);

            var card = adapter.cards("A", actor).get(0);
            assertEquals(AcademyResearchOffers.REQUEST, card.id());
            assertEquals(List.of(AcademyResearchOffers.REFRESH), card.choices().stream()
                    .map(CareerBoard.Choice::id).toList());
            assertNull(adapter.accept(card, actor, "A"));
            assertEquals(0, fixture.hub.acceptRequests);
        } finally {
            Global.setSettings(previousSettings);
        }
    }

    @Test
    void aStaleNativeOfferCannotAcceptTheNewMissionWithTheSameSpecId() {
        var previousSettings = Global.getSettings();
        var previousFactory = Global.getFactory();
        try {
            Global.setSettings(proxy(SettingsAPI.class, method -> null));
            Global.setFactory(proxy(FactoryAPI.class, method ->
                    method.equals("createMemory") ? ApiProxies.memory(new HashMap<>()) : null));
            var fixture = new Room();
            var nativeOffer = new GADeliverVIP();
            nativeOffer.setMissionId("gaVIP");
            nativeOffer.setCreditReward(Integer.valueOf(10000));
            fixture.hub.ready.add(nativeOffer);
            var adapter = new AcademyResearchOffers(fixture.sector);
            assertTrue(adapter.cards("A", fixture.actor(1000f)).isEmpty());
            var a = adapter.cards("A", fixture.actor(100f)).get(0);
            assertTrue(a.detail().contains("10000"));
            assertEquals(a.id(), adapter.cards("B", fixture.actor(100f)).get(0).id());
            assertNull(adapter.accept(a, fixture.actor(1000f), "A"));
            assertEquals(0, fixture.hub.acceptRequests);

            var replacement = new GADeliverVIP();
            replacement.setMissionId("gaVIP");
            fixture.hub.ready.clear();
            fixture.hub.ready.add(replacement);
            assertNull(adapter.accept(a, fixture.actor(100f), "A"));
            var replacementCard = adapter.cards("B", fixture.actor(100f)).get(0);
            assertNotEquals(a.id(), replacementCard.id());
            // Our fake hub does not accept; a selected current offer still must be checked afterwards.
            assertThrows(IllegalStateException.class, () -> adapter.accept(replacementCard, fixture.actor(100f), "B"));
            assertEquals(1, fixture.hub.acceptRequests);
        } finally {
            Global.setSettings(previousSettings);
            Global.setFactory(previousFactory);
        }
    }

    private static final class Room {
        final MemoryAPI global = ApiProxies.memory(new HashMap<>());
        final MemoryAPI officerMemory = ApiProxies.memory(new HashMap<>());
        final MemoryAPI playerMemory = ApiProxies.memory(new HashMap<>(Map.of("$metBaird", true)));
        final LocationAPI system = proxy(LocationAPI.class, method -> null);
        final SectorEntityToken station = proxy(SectorEntityToken.class, method -> switch (method) {
            case "getContainingLocation" -> system;
            case "getLocation" -> new Vector2f();
            default -> null;
        });
        final CommDirectoryEntryAPI listing = proxy(CommDirectoryEntryAPI.class, method -> null);
        final CommDirectoryAPI directory = proxy(CommDirectoryAPI.class,
                method -> method.equals("getEntryForPerson") ? listing : null);
        final MarketAPI market = proxy(MarketAPI.class, method -> switch (method) {
            case "getId" -> "academy";
            case "getPrimaryEntity" -> station;
            case "getCommDirectory" -> directory;
            default -> null;
        });
        final PersonAPI officer = proxy(PersonAPI.class, method -> switch (method) {
            case "getMarket" -> market;
            case "getMemoryWithoutUpdate" -> officerMemory;
            default -> null;
        });
        final CountingHub hub = new CountingHub(officer);
        final CharacterDataAPI player = proxy(CharacterDataAPI.class,
                method -> method.equals("getMemoryWithoutUpdate") ? playerMemory : null);
        final ImportantPeopleAPI people = proxy(ImportantPeopleAPI.class,
                method -> method.equals("getPerson") ? officer : null);
        final SectorAPI sector = proxy(SectorAPI.class, method -> switch (method) {
            case "getImportantPeople" -> people;
            case "getCharacterData" -> player;
            case "getMemoryWithoutUpdate" -> global;
            default -> null;
        });

        Room() { officerMemory.set(BaseMissionHub.KEY, hub); }

        CampaignFleetAPI actor(float x) {
            return proxy(CampaignFleetAPI.class, method -> switch (method) {
                case "getContainingLocation" -> system;
                case "getLocation" -> new Vector2f(x, 0);
                default -> null;
            });
        }
    }

    private static final class CountingHub extends BaseMissionHub {
        final List<HubMission> ready = new ArrayList<>();
        boolean initialized = true;
        int acceptRequests;
        CountingHub(PersonAPI officer) { super(officer); }
        @Override public List<HubMission> getOfferedMissions() { return initialized ? ready : null; }
        @Override public void accept(InteractionDialogAPI dialog, Map<String, MemoryAPI> memory, String specId) {
            assertEquals("gaVIP", specId);
            acceptRequests++;
        }
    }

    private static <T> T proxy(Class<T> type, Function<String, Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            Object value = values.apply(method.getName());
            return value == null ? ProxyDefaults.defaultValue(method.getReturnType()) : value;
        }));
    }
}
