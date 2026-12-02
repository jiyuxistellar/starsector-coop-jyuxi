package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty;
import com.fs.starfarer.api.impl.campaign.missions.cb.CustomBountyCreator.CustomBountyData;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import coop.net.CoopJson;
import coop.testing.ProxyDefaults;
import exerelin.campaign.intel.missions.remnant.RemnantCustomBounty;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

final class NexGuestMobileReviewTest {
    private final SettingsAPI previousSettings = Global.getSettings();
    private final SectorAPI previousSector = Global.getSector();
    private final FactoryAPI previousFactory = Global.getFactory();

    @AfterEach void restoreGlobals() {
        Global.setSettings(previousSettings);
        Global.setSector(previousSector);
        Global.setFactory(previousFactory);
    }

    @Test
    void verifiedVisibleQuoteSurvivesIntelligenceAndRegistrationDelaysAcrossReload() throws Exception {
        var f = new Fixture();
        f.acceptVisibleQuote();
        var review = f.row();
        assertEquals("REVIEW", review.get("state"));
        assertEquals(0, f.bounty.getCreditsReward());
        var preview = CoopJson.parseObject((String) review.get("preview"));
        assertEquals("captain", preview.get("commander"));
        assertEquals("flagship", preview.get("flagship"));
        assertEquals(10L, preview.get("at"));
        assertEquals(1L, preview.get("quoteConfirmed"));
        assertFalse(((String) review.get("binding")).isEmpty(), "persist acceptance before reading Intel visibility");
        assertEquals(1, f.hub.accepts);
        assertNull(NativeCareerMissions.savedIdentity(f.sector, f.bounty));

        f.intelVisible = true;
        var references = new LinkedHashMap<String, Object>();
        for (int i = 0; i < 4096; ++i) references.put("filler-" + i, new Object());
        f.save.put(NativeCareerMissions.REFERENCES, references);
        f.reloadAndReconcile();
        assertEquals("REVIEW", f.row().get("state"));
        assertNull(NativeCareerMissions.savedIdentity(f.sector, f.bounty));
        references.remove("filler-0");

        f.reloadAndReconcile();
        assertEquals("ACTIVE", f.row().get("state"));
        String registered = NativeCareerMissions.savedIdentity(f.sector, f.bounty);
        assertNotNull(registered);
        assertEquals("owner", CareerBoard.table(f.save, "owners").get(registered));
        f.reloadAndReconcile();
        assertEquals(registered, NativeCareerMissions.savedIdentity(f.sector, f.bounty));
        assertEquals(1, f.hub.accepts, "recovery never replays the native accept");
    }

    @Test
    void temporaryTargetReadbackRecoversOriginalTimestampAndTransfersOnlyToTheOriginalOwner() throws Exception {
        var f = new Fixture();
        f.hideFlagshipOnAccept = true;
        f.acceptVisibleQuote();
        assertEquals("", f.row().get("binding"));
        f.flagshipVisible = true;
        f.intelVisible = true;
        f.reloadAndReconcile();
        assertEquals("ACTIVE", f.row().get("state"));
        var observed = NexRemnantBountyTarget.Target.parse((String) f.row().get("binding"));
        assertEquals(10L, observed.observedAt());

        String round = "settled-round";
        CoopEncounterRounds.seal(f.save, round, "", "owner", "owner", Set.of("owner", "ally"), Set.of("native-fleet"));
        CoopEncounterRounds.confirmCasualties(f.save, round, "owner", "native-fleet", 10L, Set.of("flagship"));
        CoopEncounterRounds.settleCasualtyReturn(f.save, round, "owner", "native-fleet");
        var result = new BaseHubMission.HubMissionResult();
        result.success = true;
        setField(BaseHubMission.class, f.bounty, "result", result);
        setField(BaseHubMission.class, f.bounty, "currentStage", BaseCustomBounty.Stage.COMPLETED);
        f.reloadAndReconcile();
        assertEquals("SUCCESS", f.row().get("state"));
        var effects = CareerBoard.table(f.save, "effects");
        assertEquals(4, effects.size());
        var receipts = effects.values().stream().map(CoopJson::parseObject).map(CareerTransfers.Effect::parse).toList();
        assertTrue(receipts.stream().allMatch(receipt -> receipt.player().equals("owner")));
        assertTrue(receipts.stream().anyMatch(receipt -> receipt.kind().equals("CREDITS") && receipt.quantity() == 8000));
        f.reloadAndReconcile();
        assertEquals(4, effects.size());
    }

    @Test
    void wrongNativePriceAndLegacyReviewNeverBecomeAnOwnerAssignment() throws Exception {
        var f = new Fixture();
        f.actualPrice = 9999;
        f.acceptVisibleQuote();
        f.intelVisible = true;
        f.reloadAndReconcile();
        var row = f.row();
        assertEquals("REVIEW", row.get("state"));
        assertEquals(0L, CoopJson.parseObject((String) row.get("preview")).get("quoteConfirmed"));
        assertNull(NativeCareerMissions.savedIdentity(f.sector, f.bounty));
        var legacy = new LinkedHashMap<>(row);
        legacy.remove("preview");
        f.claims().replaceAll((id, prior) -> coop.compat.CoopNexCommandLedger.json(legacy));
        f.reloadAndReconcile();
        assertEquals("REVIEW", f.row().get("state"));
        assertNull(NativeCareerMissions.savedIdentity(f.sector, f.bounty));
    }

    @Test
    void aSameIdReplacementCannotRecoverTheOriginalNativeQuote() throws Exception {
        var f = new Fixture();
        f.acceptVisibleQuote();
        f.intelVisible = true;
        f.bounty.getData(BaseCustomBounty.Stage.BOUNTY).important.get(0).entity = f.enemy();
        f.reloadAndReconcile();
        assertEquals("REVIEW", f.row().get("state"));
        assertNull(NativeCareerMissions.savedIdentity(f.sector, f.bounty));
    }

    private static final class Fixture {
        final Map<String, Object> save = new LinkedHashMap<>();
        final Map<String, Object> contactValues = new LinkedHashMap<>();
        final MemoryAPI contactMemory = memory(contactValues);
        final MemoryAPI portMemory = memory(new LinkedHashMap<>());
        final LocationAPI location = mock(LocationAPI.class, (method, args) -> null);
        final FactionAPI remnant = mock(FactionAPI.class, (method, args) -> method.equals("getId") ? "remnant" : null);
        final PersonAPI commander = mock(PersonAPI.class, (method, args) -> method.equals("getId") ? "captain" : null);
        final FleetMemberAPI flagship = mock(FleetMemberAPI.class, (method, args) -> switch (method) {
            case "getId" -> "flagship";
            case "getCaptain" -> commander;
            default -> null;
        });
        final CampaignFleetAPI target = enemy();
        final CampaignFleetAPI actor = mock(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "getId" -> "guest";
            case "isAlive" -> true;
            case "getLocation" -> new Vector2f();
            case "getContainingLocation" -> location;
            default -> null;
        });
        final Map<String, MemoryAPI> scopes = Map.of(MemKeys.LOCAL, contactMemory, MemKeys.ENTITY, portMemory);

        RemnantCustomBounty bounty;
        BaseMissionHubWithNativeReadback hub;
        PersonAPI contact;
        MarketAPI market;
        SectorEntityToken port;
        SectorAPI sector;
        InteractionDialogAPI dialog;
        boolean intelVisible;
        boolean flagshipVisible = true;
        boolean hideFlagshipOnAccept;
        long campaignTime = 10L;
        int actualPrice = 8000;

        Fixture() throws Exception {
            Global.setFactory(mock(FactoryAPI.class, (method, args) -> null));
            var mods = mock(ModManagerAPI.class, (method, args) -> switch (method) {
                case "isModEnabled" -> Set.of("nexerelin", "lw_lazylib", "MagicLib").contains(args[0]);
                case "getModSpec" -> mock(ModSpecAPI.class, (key, unused) -> key.equals("getVersion")
                        ? switch ((String) args[0]) { case "nexerelin" -> "0.12.2d"; case "MagicLib" -> "1.5.6"; default -> "3.0.0"; }
                        : null);
                default -> null;
            });
            Global.setSettings(mock(SettingsAPI.class, (method, args) -> switch (method) {
                case "getModManager" -> mods;
                case "getScriptClassLoader" -> getClass().getClassLoader();
                case "getColor" -> Color.WHITE;
                default -> null;
            }));
            market = mock(MarketAPI.class, (method, args) -> switch (method) {
                case "getId" -> "port";
                case "isInEconomy" -> true;
                case "getPrimaryEntity" -> port;
                default -> null;
            });
            contact = mock(PersonAPI.class, (method, args) -> switch (method) {
                case "getId" -> "nex_dissonant";
                case "getFaction" -> remnant;
                case "getMarket" -> market;
                case "getMemoryWithoutUpdate" -> contactMemory;
                default -> null;
            });
            port = mock(SectorEntityToken.class, (method, args) -> switch (method) {
                case "getActivePerson" -> contact;
                case "getMarket" -> market;
                case "getMemoryWithoutUpdate" -> portMemory;
                case "getLocation" -> new Vector2f();
                case "getContainingLocation" -> location;
                default -> null;
            });
            var options = mock(OptionPanelAPI.class, (method, args) -> method.equals("hasOption") && "contact_accept".equals(args[0]));
            var plugin = new RuleBasedInteractionDialogPluginImpl() {
                @Override public Map<String, MemoryAPI> getMemoryMap() { return scopes; }
            };
            dialog = mock(InteractionDialogAPI.class, (method, args) -> switch (method) {
                case "getOptionPanel" -> options;
                case "getPlugin" -> plugin;
                case "getInteractionTarget" -> port;
                default -> null;
            });
            installSector();
            hub = new BaseMissionHubWithNativeReadback(contact);
            bounty = new RemnantCustomBounty();
            bounty.setHub(hub);
            bounty.setMissionId("nex_remcb");
            bounty.setCreditReward(8000);
            bounty.setXPReward(100);
            bounty.setRepRewardPerson(0.04f);
            bounty.setRepRewardFaction(0.02f);
            bounty.setRepPenaltyPerson(0.01f);
            bounty.setRepPenaltyFaction(0.01f);
            var data = new CustomBountyData();
            data.fleet = target;
            data.repPerson = 0.04f;
            data.repFaction = 0.02f;
            setField(BaseCustomBounty.class, bounty, "showData", data);
            contactValues.put("$missionId", "nex_remcb");
            contactValues.put("$nex_remcb_difficulty", "NORMAL");
            contactValues.put("$nex_remcb_ref", bounty);
            contactValues.put(BaseMissionHub.KEY, hub);
            hub.getOfferedMissions().add(bounty);
        }

        CampaignFleetAPI enemy() {
            return mock(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getId" -> "native-fleet";
                case "getCommander" -> commander;
                case "getFlagship" -> flagshipVisible ? flagship : null;
                default -> null;
            });
        }

        void acceptVisibleQuote() {
            var mobile = new NexGuestMobileBounties(sector);
            var candidates = mobile.cards("owner", actor);
            assertEquals(1, candidates.size());
            assertEquals(NexGuestMobileBounties.PREFIX + "offer", candidates.get(0).id());
            assertEquals("原生报价已提交，等待目标核对", mobile.accept("owner", actor, candidates.get(0), "ACCEPT"));
        }

        void reloadAndReconcile() {
            campaignTime++;
            installSector();
            NexGuestMobileBounties.reconcile(sector, null);
        }

        Map<String, String> claims() { return CareerBoard.table(save, "nexGuestMobileBounties"); }
        Map<String, Object> row() { return CoopJson.parseObject(claims().values().iterator().next()); }

        private void installSector() {
            var clock = mock(CampaignClockAPI.class, (method, args) -> method.equals("getTimestamp") ? campaignTime : null);
            var intel = mock(IntelManagerAPI.class, (method, args) -> method.equals("hasIntel") && intelVisible && args[0] == bounty);
            var ui = mock(CampaignUIAPI.class, (method, args) -> method.equals("getCurrentInteractionDialog") ? dialog : null);
            var people = mock(ImportantPeopleAPI.class, (method, args) -> method.equals("getPerson") ? contact : null);
            var economy = mock(EconomyAPI.class, (method, args) -> method.equals("getMarket") ? market : null);
            sector = mock(SectorAPI.class, (method, args) -> switch (method) {
                case "getPersistentData" -> save;
                case "getClock" -> clock;
                case "getIntelManager" -> intel;
                case "getCampaignUI" -> ui;
                case "getImportantPeople" -> people;
                case "getEconomy" -> economy;
                default -> null;
            });
            Global.setSector(sector);
        }

        private final class BaseMissionHubWithNativeReadback extends BaseMissionHub {
            int accepts;
            BaseMissionHubWithNativeReadback(PersonAPI person) { super(person); }

            @Override public void accept(InteractionDialogAPI original, Map<String, MemoryAPI> memoryMap, String missionId) {
                assertSame(dialog, original);
                assertSame(scopes, memoryMap);
                assertEquals("nex_remcb", missionId);
                assertEquals(1, claims().size(), "the original quote must be pinned before acceptance");
                accepts++;
                bounty.setCreditReward(actualPrice);
                if (hideFlagshipOnAccept) flagshipVisible = false;
                setField(BaseHubMission.class, bounty, "currentStage", BaseCustomBounty.Stage.BOUNTY);
                setField(BaseCustomBounty.class, bounty, "target", commander);
                var important = new BaseHubMission.ImportanceData();
                important.flag = "$nex_remcb_target";
                important.entity = target;
                bounty.getData(BaseCustomBounty.Stage.BOUNTY).important.add(important);
                getOfferedMissions().clear();
            }
        }
    }

    private static MemoryAPI memory(Map<String, Object> values) {
        return mock(MemoryAPI.class, (method, args) -> switch (method) {
            case "contains" -> values.containsKey(args[0]);
            case "get", "getString" -> values.get(args[0]);
            case "getBoolean" -> Boolean.TRUE.equals(values.get(args[0]));
            default -> null;
        });
    }

    private static void setField(Class<?> type, Object instance, String name, Object value) {
        try {
            var field = type.getDeclaredField(name);
            field.setAccessible(true);
            field.set(instance, value);
        } catch (ReflectiveOperationException problem) {
            throw new AssertionError(problem);
        }
    }

    private static <T> T mock(Class<T> type, BiFunction<String, Object[], Object> answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            return switch (method.getName()) {
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                default -> {
                    Object value = answer.apply(method.getName(), args);
                    yield value == null ? ProxyDefaults.defaultValue(method.getReturnType()) : value;
                }
            };
        }));
    }
}
