package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import exerelin.campaign.intel.missions.remnant.RemnantCustomBounty;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class NexDetachedMobileOfferTest {
    private final SectorAPI previousSector = Global.getSector();
    private final com.fs.starfarer.api.SettingsAPI previousSettings = Global.getSettings();
    private final FactoryAPI previousFactory = Global.getFactory();

    @BeforeEach
    void settings() {
        Global.setSettings(ApiProxies.whiteSettings());
        Global.setFactory(mock(FactoryAPI.class, (method, args) -> method.equals("createMemory") ? memory() : null));
    }

    @AfterEach
    void restore() {
        Global.setSector(previousSector);
        Global.setSettings(previousSettings);
        Global.setFactory(previousFactory);
    }

    @Test
    void requestRevisionsRemainSeparateAndOwnerAloneCanUseRealNativeOffer() {
        var fixture = new Fixture();
        var alpha = fixture.previews.requestCard("alpha", fixture.alpha, NexGuestMobileBounties.PREFIX);
        var bravo = fixture.previews.requestCard("bravo", fixture.bravo, NexGuestMobileBounties.PREFIX);
        assertNotNull(alpha);
        assertNotNull(bravo);
        assertNotEquals(alpha.revision(), bravo.revision());
        fixture.previews.open("bravo", fixture.bravo, alpha);
        assertEquals(0, fixture.hub.opens);
        fixture.previews.open("alpha", fixture.alpha, alpha);
        assertEquals(1, fixture.hub.opens);
        assertTrue(fixture.canonical.getOfferedMissions().isEmpty());
        assertFalse(fixture.memory.contains(NexDetachedMobileOffer.REF));
        assertSame(fixture.hub.bounty, fixture.previews.current("alpha", fixture.alpha).bounty());
        assertNull(fixture.previews.current("alpha", fixture.bravo));
        assertNull(fixture.previews.current("bravo", fixture.bravo));
        fixture.previews.open("bravo", fixture.bravo, bravo);
        assertEquals(1, fixture.hub.opens);
        assertFalse(fixture.previews.arm("bravo", fixture.bravo, fixture.hub.bounty));
        assertTrue(fixture.previews.arm("alpha", fixture.alpha, fixture.hub.bounty));
        assertSame(fixture.hub.bounty, fixture.memory.get(NexDetachedMobileOffer.REF));
    }

    @Test
    void reloadedPreviewAbortsExactNativeOfferAndReleasesContact() {
        var fixture = new Fixture();
        var alpha = fixture.previews.requestCard("alpha", fixture.alpha, NexGuestMobileBounties.PREFIX);
        fixture.previews.open("alpha", fixture.alpha, alpha);
        var nativeBounty = fixture.hub.bounty;
        var restored = new NexDetachedMobileOffer(fixture.sector, actor -> fixture.context, person -> fixture.hub);
        restored.advance();
        assertTrue(nativeBounty.isMissionCreationAborted());
        assertTrue(fixture.hub.getOfferedMissions().isEmpty());
        assertFalse(fixture.memory.contains(NexDetachedMobileOffer.REF));
        assertNotNull(restored.requestCard("alpha", fixture.alpha, NexGuestMobileBounties.PREFIX));
    }

    @Test
    void retiringGuestOfferDoesNotClearNewHostNativeRef() {
        var fixture = new Fixture();
        var alpha = fixture.previews.requestCard("alpha", fixture.alpha, NexGuestMobileBounties.PREFIX);
        fixture.previews.open("alpha", fixture.alpha, alpha);
        var second = new RemnantCustomBounty();
        fixture.memory.set(NexDetachedMobileOffer.REF, second);
        fixture.previews.dismiss();
        assertSame(second, fixture.memory.get(NexDetachedMobileOffer.REF));
        assertTrue(fixture.hub.bounty.isMissionCreationAborted());
    }

    @Test
    void nativeCreationErrorAbortsTheExactOrphanBeforeTheHubListsIt() {
        var fixture = new Fixture();
        fixture.hub.failBeforeList = true;
        var alpha = fixture.previews.requestCard("alpha", fixture.alpha, NexGuestMobileBounties.PREFIX);
        fixture.previews.open("alpha", fixture.alpha, alpha);
        assertTrue(fixture.hub.bounty.isMissionCreationAborted());
        assertFalse(fixture.memory.contains(NexDetachedMobileOffer.REF));
        assertNotNull(fixture.previews.requestCard("alpha", fixture.alpha, NexGuestMobileBounties.PREFIX));
    }

    private static final class NativeHub extends BaseMissionHub {
        int opens;
        RemnantCustomBounty bounty;
        boolean failBeforeList;

        NativeHub(PersonAPI person) { super(person); }

        @Override public void updateOfferedMissions(InteractionDialogAPI dialog, Map<String, MemoryAPI> memoryMap) {
            assertNull(dialog);
            assertNotSame(getPerson().getMemoryWithoutUpdate(), memoryMap.get(MemKeys.LOCAL));
            opens++;
            bounty = new RemnantCustomBounty();
            bounty.setHub(this);
            bounty.setMissionId(NexDetachedMobileOffer.MISSION);
            assertTrue(bounty.setPersonMissionRef(getPerson(), NexDetachedMobileOffer.REF));
            if (failBeforeList) throw new IllegalStateException("native creation interrupted");
            getOfferedMissions().add(bounty);
        }
    }

    private static final class Fixture {
        final Map<String, Object> persistent = new HashMap<>();
        final MemoryAPI memory = memory();
        final CampaignFleetAPI alpha = mock(CampaignFleetAPI.class, (method, args) -> null);
        final CampaignFleetAPI bravo = mock(CampaignFleetAPI.class, (method, args) -> null);
        final PersonAPI contact = mock(PersonAPI.class, (method, args) -> method.equals("getMemoryWithoutUpdate") ? memory : null);
        final BaseMissionHub canonical = new BaseMissionHub(contact);
        final NativeHub hub = new NativeHub(contact);
        final SectorEntityToken port = mock(SectorEntityToken.class, (method, args) -> switch (method) {
            case "getId" -> "native-port";
            case "getMemoryWithoutUpdate" -> memory;
            default -> null;
        });
        final IntelManagerAPI manager = mock(IntelManagerAPI.class, (method, args) -> null);
        final CampaignUIAPI ui = mock(CampaignUIAPI.class, (method, args) -> null);
        final SectorAPI sector = mock(SectorAPI.class, (method, args) -> switch (method) {
            case "getPersistentData" -> persistent;
            case "getIntelManager" -> manager;
            case "getCampaignUI" -> ui;
            default -> null;
        });
        final NexDetachedMobileOffer.Context context = new NexDetachedMobileOffer.Context(contact, port, canonical);
        final NexDetachedMobileOffer previews = new NexDetachedMobileOffer(sector, actor -> context, person -> hub);

        Fixture() { Global.setSector(sector); }
    }

    private static MemoryAPI memory() {
        var values = new HashMap<String, Object>();
        return mock(MemoryAPI.class, (method, args) -> switch (method) {
            case "contains" -> values.containsKey(args[0]);
            case "get" -> values.get(args[0]);
            case "set" -> values.put((String) args[0], args[1]);
            case "unset" -> values.remove(args[0]);
            default -> null;
        });
    }

    private static <T> T mock(Class<T> type, BiFunction<String, Object[], Object> answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            return switch (method.getName()) {
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                default -> {
                    Object value = answer.apply(method.getName(), args);
                    yield value != null ? value : ProxyDefaults.defaultValue(method.getReturnType());
                }
            };
        }));
    }
}
