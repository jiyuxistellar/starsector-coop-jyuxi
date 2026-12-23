package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.CustomVisualDialogDelegate;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.VisualPanelAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.rules.RuleAPI;
import com.fs.starfarer.api.campaign.rules.RulesAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.graphics.SpriteAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.eventide.DuelDialogDelegate;
import com.fs.starfarer.api.impl.campaign.eventide.DuelPanel;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.SwordOfEventide;
import com.fs.starfarer.api.impl.campaign.rulecmd.AddStoryPoints;
import com.fs.starfarer.api.impl.campaign.rulecmd.BeginMission;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopGuestEventide;
import com.fs.starfarer.api.impl.campaign.rulecmd.EndConversation;
import com.fs.starfarer.api.loading.PersonMissionSpec;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.campaign.rules.Memory;
import coop.campaign.CoopStoryChainGate;
import coop.compat.CoopNexCommandLedger;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopConnectionRole;
import coop.net.CoopJson;
import coop.net.CoopMessageTransport;
import coop.net.CoopMessages;
import coop.seed.CoopSeedSync;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class NativeGuestEventideTest {
    private static final String QUEST = "native-eventide";
    private static final String SELECT_RULE = "coopGuestEventideSelection";
    private static final String RESULT_RULE = "coopGuestEventideDuelResult";
    private SectorAPI previousSector;
    private SettingsAPI previousSettings;
    private FactoryAPI previousFactory;

    @BeforeEach void preserve() {
        previousSector = Global.getSector();
        previousSettings = Global.getSettings();
        previousFactory = Global.getFactory();
        Global.setSettings(api(SettingsAPI.class, (name, args) -> switch (name) {
            case "getColor" -> Color.WHITE;
            case "getFloat" -> 1f;
            case "getInt" -> 1;
            default -> null;
        }));
    }

    @AfterEach void restore() {
        CoopGuestMirrorHandle.clear();
        Global.setSector(previousSector);
        Global.setSettings(previousSettings);
        Global.setFactory(previousFactory);
    }

    @Test void actualNativeDuelDelegateAndTerminalChoiceReturnOneAwardAndOneCanonicalEnding() throws Exception {
        for (boolean win : List.of(true, false)) {
            var host = new Fixture(false);
            host.beginStock();
            var authority = host.authority();
            assertTrue(authority.issue(QUEST, host.mission, "A"));
            var grant = authority.grant(QUEST, host.mission, "A");
            assertNotNull(grant);
            assertFalse(authority.issue(QUEST, host.mission, "B"));
            assertNull(authority.grant(QUEST, host.mission, "B"));

            var guest = new Fixture(true);
            guest.attach("A");
            guest.message("B", "room|lease", "EVENTIDE_GUEST_GRANT", grant.wire());
            guest.message("host", "room|wrong", "EVENTIDE_GUEST_GRANT", grant.wire());
            assertNull(guest.global.get(NativeEventideInvitation.REF));
            assertTrue(CoopCareerIntel.blocksNativeStoryChoice(guest.sector, guest.dialog, guest.scopes, "soe_arriveAttendNow"));
            guest.message("host", "room|lease", "EVENTIDE_GUEST_GRANT", grant.wire());
            guest.mission = (SwordOfEventide) guest.global.get(NativeEventideInvitation.REF);
            assertNotNull(guest.mission);
            assertNotSame(host.mission, guest.mission);
            assertEquals(SwordOfEventide.class, guest.mission.getClass());
            assertTrue(guest.marketMemory.getBoolean(NativeEventideInvitation.INVITATION));
            assertFalse(CoopCareerIntel.blocksNativeStoryChoice(guest.sector, guest.dialog, guest.scopes, "soe_arriveAttendNow"));
            assertFalse(guest.select(win ? "soe_fightWinPrevail" : "soe_fightLoseLeave"));
            assertFalse(guest.finishRaw(guest.scopes));

            guest.global.set(SwordOfEventide.SOE_MUSIC_STATE, SwordOfEventide.SOE_STATE_PRE_DUEL);
            assertTrue(guest.select("soe_duelStart"));
            assertEquals(SwordOfEventide.SOE_STATE_DUEL, guest.global.get(SwordOfEventide.SOE_MUSIC_STATE));
            assertEquals(DuelDialogDelegate.class, guest.nativeVisual.getClass());
            assertEquals(1, guest.nativeVisuals);
            var alienScopes = new LinkedHashMap<>(guest.scopes);
            alienScopes.put(MemKeys.LOCAL, new Memory());
            assertFalse(guest.finishRaw(alienScopes));
            assertEquals(0, guest.nativeDuelResults);
            var panel = (DuelPanel) guest.nativeVisual.getCustomPanelPlugin();
            if (win) panel.getEnemy().health = 0;
            else panel.getPlayer().health = 0;
            guest.networkReady = false;
            guest.nativeVisual.reportDismissed(0);
            assertEquals(1, guest.nativeDuelResults);
            assertEquals(SwordOfEventide.SOE_STATE_POST_DUEL, guest.global.get(SwordOfEventide.SOE_MUSIC_STATE));
            assertEquals(win, guest.player.getBoolean("$soe_wonDuel"));
            assertEquals(!win, guest.player.getBoolean("$soe_lostDuel"));
            assertFalse(guest.select(win ? "soe_fightLoseLeave" : "soe_fightWinPrevail"));
            guest.target.setActivePerson(guest.neriene);
            guest.plugin.notifyActivePersonChanged();
            assertTrue(guest.select(win ? "soe_fightWinPrevail" : "soe_fightLoseLeave"));
            assertEquals(9, guest.points);
            assertTrue(NativeEventideInvitation.completed(guest.mission));
            assertEquals(1, guest.nativeFinals);
            assertFalse(guest.select(win ? "soe_fightWinPrevail" : "soe_fightLoseLeave"));

            guest.networkReady = true;
            guest.attach("A");
            guest.sent.clear();
            guest.pump();
            Map<String, Object> payload = guest.sent("EVENTIDE_GUEST_RESULT");
            assertNotNull(payload);
            var proof = NativeEventideRelay.Proof.read(payload);
            assertEquals(win ? NativeEventideRelay.Ending.WIN : NativeEventideRelay.Ending.LOSS, proof.ending());
            host.enter();
            for (String wrong : List.of("B", "C", "D")) assertFalse(authority.complete(wrong, proof, host.mission, "A"));
            var wrongGrant = new NativeEventideRelay.Grant(QUEST, "A", UUID.randomUUID().toString());
            assertFalse(authority.complete("A", new NativeEventideRelay.Proof(wrongGrant, proof.ending()), host.mission, "A"));
            assertFalse(authority.complete("A", proof, host.mission, "B"));
            assertTrue(host.authority().complete("A", proof, host.mission, "A"));
            assertTrue(NativeEventideInvitation.completed(host.mission));
            assertEquals(8, host.points);
            assertFalse(host.player.getBoolean("$soe_wonDuel"));
            assertFalse(host.player.getBoolean("$soe_lostDuel"));
            assertTrue(host.authority().complete("A", proof, null, null));
            var mismatch = new NativeEventideRelay.Proof(grant, win ? NativeEventideRelay.Ending.LOSS : NativeEventideRelay.Ending.WIN);
            assertFalse(host.authority().complete("A", mismatch, null, null));
            guest.enter();
            guest.message("host", "room|lease", "EVENTIDE_GUEST_COMPLETE", proof.wire());
            guest.attach("A");
            guest.sent.clear();
            guest.pump();
            assertNull(guest.sent("EVENTIDE_GUEST_RESULT"));
            assertEquals(9, guest.points);
        }
    }

    @Test void authenticInvitationRefusalProducesNoAwardAndCanFinishTheSameReservedInvitation() throws Exception {
        var host = new Fixture(false);
        host.beginStock();
        var authority = host.authority();
        assertTrue(authority.issue(QUEST, host.mission, "A"));
        var guest = new Fixture(true);
        guest.attach("A");
        guest.message("host", "room|lease", "EVENTIDE_GUEST_GRANT", authority.grant(QUEST, host.mission, "A").wire());
        guest.mission = (SwordOfEventide) guest.global.get(NativeEventideInvitation.REF);
        assertNotNull(guest.mission);
        assertTrue(guest.select("soe_deleteInvite"));
        assertEquals(8, guest.points);
        assertTrue(NativeEventideInvitation.completed(guest.mission));
        guest.pump();
        var proof = NativeEventideRelay.Proof.read(guest.sent("EVENTIDE_GUEST_RESULT"));
        assertEquals(NativeEventideRelay.Ending.INVITATION_DECLINED, proof.ending());
        host.enter();
        assertTrue(authority.complete("A", proof, host.mission, "A"));
        assertTrue(NativeEventideInvitation.completed(host.mission));
        assertEquals(8, host.points);
    }

    @ParameterizedTest @ValueSource(strings = {"WIN", "LOSS", "DANCE_ESCAPE", "DUEL_DECLINED", "INVITATION_DECLINED"})
    void guestTakesCaspianInvitationWithHostAwayAndTheSecondGuestReadsTheOnlyEnding(String endingCode) throws Exception {
        var ending = NativeEventideRelay.Ending.valueOf(endingCode);
        var host = new Fixture(false);
        host.showDialog = false;
        var guest = new Fixture(true);
        guest.attach("A");
        guest.activePerson = guest.caspian;
        guest.plugin.notifyActivePersonChanged();
        guest.player.set("$metCaspianSang", true);
        guest.player.set("$metDaud", true);
        guest.player.set("$fcm_faction", Factions.HEGEMONY);
        guest.local.set("$tradeMode", "OPEN");
        guest.visibleOption = NativeEventideBarInvitation.OPTION;
        guest.scopes.get(MemKeys.LOCAL).set("$option", guest.visibleOption);
        assertFalse(CoopCareerIntel.blocksNativeStoryChoice(guest.sector, guest.dialog, guest.scopes, guest.visibleOption));
        guest.activePerson = guest.neriene;
        assertNull(NativeEventideBarInvitation.fromDialog(guest.sector, guest.dialog, guest.scopes));
        guest.activePerson = guest.caspian;
        assertTrue(guest.ruleCommand.execute("coopGuestEventideAcceptance", guest.dialog, Misc.tokenize("acceptBar"), guest.scopes));
        assertNull(guest.activePerson);
        assertNull(guest.global.get(NativeEventideInvitation.REF));
        var request = guest.sent(NativeEventideBarInvitation.REQUEST);
        assertNotNull(request);
        var invitation = NativeEventideBarInvitation.read(request);
        assertEquals("eventide", request.get("dockMarket"));
        guest.attach("A");
        guest.sent.clear();
        guest.pump();
        assertEquals(invitation, NativeEventideBarInvitation.read(guest.sent(NativeEventideBarInvitation.REQUEST)));

        host.enter();
        var hosts = new HashSet<>(Set.of("A", "B"));
        CoopGuestMirrorHandle.publish("A", host.mirror("A"));
        CoopGuestMirrorHandle.publish("B", host.mirror("B"));
        var control = host.careerHost(hosts);
        assertNull(control.acceptEventideBar("H", invitation));
        assertTrue(control.acceptEventideBar("A", invitation).contains("委任"));
        CareerBoard.table(host.saved, "commissions").put("A", CoopNexCommandLedger.json(Map.of("player", "A", "faction", Factions.HEGEMONY, "id", "original-commission")));
        assertNotSame(host.sector.getPlayerFleet().getContainingLocation(), host.target.getContainingLocation());
        String acknowledgement = control.acceptEventideBar("A", invitation);
        assertTrue(acknowledgement.contains("已接取"));
        host.mission = (SwordOfEventide) host.global.get(NativeEventideInvitation.REF);
        assertNotNull(host.mission);
        assertTrue(host.global.getBoolean("$didEventideRaoBall"));
        String id = NativeCareerMissions.savedIdentity(host.sector, host.mission);
        assertNotNull(id);
        control = host.careerHost(hosts);
        assertEquals(acknowledgement, control.acceptEventideBar("A", invitation));
        assertTrue(control.acceptEventideBar("B", new NativeEventideBarInvitation(UUID.randomUUID().toString(), "eventide")).contains("已有"));
        assertEquals(1, host.intel.stream().filter(SwordOfEventide.class::isInstance).count());
        control.scan();
        var card = eventideCard(control, "A", id);
        assertEquals("A", card.owner());
        assertTrue(card.choices().stream().anyMatch(choice -> NativeEventideRelay.START.equals(choice.id())));
        assertFalse(control.execute("B", card, NativeEventideRelay.START).contains("已确认"));
        assertTrue(control.execute("A", card, NativeEventideRelay.START).contains("已确认"));
        var grant = control.guestEventideGrant("A");
        assertNotNull(grant);
        assertNull(control.guestEventideGrant("B"));

        guest.enter();
        guest.message("host", "room|lease", NativeEventideBarInvitation.REPLY, Map.of("request", invitation.id(), "result", acknowledgement));
        guest.message("host", "room|lease", "EVENTIDE_GUEST_GRANT", grant.wire());
        guest.mission = (SwordOfEventide) guest.global.get(NativeEventideInvitation.REF);
        assertNotNull(guest.mission);
        guest.networkReady = false;
        switch (ending) {
            case WIN, LOSS -> {
                guest.global.set(SwordOfEventide.SOE_MUSIC_STATE, SwordOfEventide.SOE_STATE_PRE_DUEL);
                assertTrue(guest.select("soe_duelStart"));
                var panel = (DuelPanel) guest.nativeVisual.getCustomPanelPlugin();
                if (ending == NativeEventideRelay.Ending.WIN) panel.getEnemy().health = 0;
                else panel.getPlayer().health = 0;
                guest.nativeVisual.reportDismissed(0);
                assertTrue(guest.select(ending == NativeEventideRelay.Ending.WIN ? "soe_fightWinPrevail" : "soe_fightLoseLeave"));
            }
            case DANCE_ESCAPE -> {
                guest.global.set(SwordOfEventide.SOE_MUSIC_STATE, SwordOfEventide.SOE_STATE_PARTY);
                assertTrue(guest.select("soe_danceEscapeEnd"));
            }
            case DUEL_DECLINED -> {
                guest.global.set(SwordOfEventide.SOE_MUSIC_STATE, SwordOfEventide.SOE_STATE_PRE_DUEL);
                assertTrue(guest.select("soe_duelPrepLeaveEnd"));
            }
            case INVITATION_DECLINED -> assertTrue(guest.select("soe_deleteInvite"));
        }
        assertEquals(8 + ending.points, guest.points);
        assertEquals(1, guest.nativeFinals);
        guest.networkReady = true;
        guest.attach("A");
        guest.sent.clear();
        guest.pump();
        assertNull(guest.sent(NativeEventideBarInvitation.REQUEST));
        var proof = NativeEventideRelay.Proof.read(guest.sent("EVENTIDE_GUEST_RESULT"));
        assertEquals(ending, proof.ending());

        host.enter();
        hosts.remove("B");
        control = host.careerHost(hosts);
        assertFalse(control.completeGuestEventide("B", proof));
        if (ending == NativeEventideRelay.Ending.LOSS) {
            // A save after the exact ending was accepted can precede the original stage transition.
            CareerBoard.table(host.saved, "guestEventideAuthority").put(id,
                    CoopNexCommandLedger.json(Map.of("grant", grant.wire(), "state", "APPLYING", "ending", ending.name())));
            control = host.careerHost(hosts);
            control.scan();
            assertTrue(NativeEventideInvitation.completed(host.mission));
        }
        assertTrue(control.completeGuestEventide("A", proof));
        assertTrue(control.completeGuestEventide("A", proof));
        assertEquals(8, host.points);
        hosts.add("B");
        control = host.careerHost(hosts);
        control.scan();
        var terminal = eventideCard(control, "B", id);
        assertEquals(terminal, CareerBoard.Card.parse(terminal.wire()));
        assertEquals("完成", terminal.state());
        assertTrue(terminal.detail().contains(ending.label));
        assertTrue(terminal.choices().stream().noneMatch(choice -> NativeEventideRelay.START.equals(choice.id())));
        assertNull(control.guestEventideGrant("B"));
        assertTrue(NativeEventideInvitation.completed(host.mission));
        assertEquals(1, host.intel.stream().filter(SwordOfEventide.class::isInstance).count());
    }

    private static CareerBoard.Card eventideCard(NativeCareerMissions control, String observer, String id) {
        var matching = control.cards(observer).stream().filter(card -> id.equals(card.id())).toList();
        assertEquals(1, matching.size());
        return matching.get(0);
    }

    private static final class Fixture {
        final Memory global = new Memory(), local = new Memory(), player = new Memory(), marketMemory = new Memory();
        final Memory nerieneMemory = new Memory();
        final Map<String, Object> saved = new LinkedHashMap<>();
        final Map<String, MemoryAPI> scopes = new LinkedHashMap<>();
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final List<Object> scripts = new ArrayList<>();
        final List<CoopMessages.Message> sent = new ArrayList<>();
        final CoopGuestEventide ruleCommand = new CoopGuestEventide();
        final RuleBasedInteractionDialogPluginImpl plugin;
        final SectorAPI sector;
        final SettingsAPI settings;
        final FactoryAPI factory;
        final SectorEntityToken target;
        final InteractionDialogAPI dialog;
        final PersonAPI neriene, caspian;
        final LocationAPI venue = api(LocationAPI.class, (name, args) -> name.equals("getId") ? "a-system" : null);
        final LocationAPI away = api(LocationAPI.class, (name, args) -> name.equals("getId") ? "another-system" : null);
        final Vector2f point = new Vector2f(0, 0);
        PersonAPI activePerson;
        CustomVisualDialogDelegate nativeVisual;
        SwordOfEventide mission;
        CareerChannel channel;
        String visibleOption;
        int points = 8, nativeVisuals, nativeDuelResults, nativeFinals;
        long now = 1000L;
        boolean networkReady = true;
        boolean showDialog = true;

        Fixture(boolean guest) throws Exception {
            saved.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "test-campaign");
            if (guest) global.set(CoopStoryChainGate.GUEST_MEMORY_FLAG, true);
            var holder = new SectorEntityToken[1];
            var market = api(MarketAPI.class, (name, args) -> switch (name) {
                case "getId" -> "eventide";
                case "getName" -> "Eventide";
                case "getFactionId" -> Factions.HEGEMONY;
                case "getMemoryWithoutUpdate", "getMemory" -> marketMemory;
                case "isInEconomy" -> true;
                case "getPrimaryEntity" -> holder[0];
                default -> null;
            });
            neriene = api(PersonAPI.class, (name, args) -> switch (name) {
                case "getId" -> "neriene_rao";
                case "getMarket" -> market;
                case "getMemory", "getMemoryWithoutUpdate" -> nerieneMemory;
                default -> null;
            });
            var caspianMemory = new Memory();
            caspian = api(PersonAPI.class, (name, args) -> switch (name) {
                case "getId" -> People.CASPIAN;
                case "getMarket" -> market;
                case "getMemory", "getMemoryWithoutUpdate" -> caspianMemory;
                default -> null;
            });
            var people = api(ImportantPeopleAPI.class, (name, args) -> "getData".equals(name)
                    ? api(ImportantPeopleAPI.PersonDataAPI.class, (method, values) -> "getPerson".equals(method)
                            ? People.CASPIAN.equals(args[0]) ? caspian : neriene : null) : null);
            target = api(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getName", "getId" -> "eventide";
                case "getMarket" -> market;
                case "getLocation" -> point;
                case "getContainingLocation" -> venue;
                case "isAlive" -> true;
                case "getMemory", "getMemoryWithoutUpdate" -> local;
                case "getActivePerson" -> activePerson;
                case "setActivePerson" -> { activePerson = (PersonAPI) args[0]; yield null; }
                default -> null;
            });
            holder[0] = target;
            scopes.put(MemKeys.LOCAL, local);
            scopes.put(MemKeys.PLAYER, player);
            scopes.put(MemKeys.GLOBAL, global);
            scopes.put(MemKeys.MARKET, marketMemory);
            plugin = new RuleBasedInteractionDialogPluginImpl() {
                @Override public Map<String, MemoryAPI> getMemoryMap() { return scopes; }
                @Override public void notifyActivePersonChanged() {
                    scopes.put(MemKeys.LOCAL, activePerson == null ? local : activePerson.getMemoryWithoutUpdate());
                }
            };
            var options = api(OptionPanelAPI.class, (name, args) -> "hasOption".equals(name) && args[0].equals(visibleOption));
            var text = api(TextPanelAPI.class, (name, args) -> null);
            var visual = api(VisualPanelAPI.class, (name, args) -> null);
            dialog = api(InteractionDialogAPI.class, (name, args) -> switch (name) {
                case "getInteractionTarget" -> target;
                case "getPlugin" -> plugin;
                case "getOptionPanel" -> options;
                case "getTextPanel" -> text;
                case "getVisualPanel" -> visual;
                case "showCustomVisualDialog" -> {
                    nativeVisuals++;
                    nativeVisual = (CustomVisualDialogDelegate) args[2];
                    yield null;
                }
                default -> null;
            });
            var rules = api(RulesAPI.class, (name, args) -> "getBestMatching".equals(name)
                    ? resolve((String) args[0], (String) args[1]) : null);
            var ui = api(CampaignUIAPI.class, (name, args) -> "getCurrentInteractionDialog".equals(name) && showDialog ? dialog : null);
            var economy = api(EconomyAPI.class, (name, args) -> "getMarket".equals(name) && "eventide".equals(args[0]) ? market : null);
            var clock = api(CampaignClockAPI.class, (name, args) -> "getTimestamp".equals(name) ? 10_000L : null);
            var charData = api(CharacterDataAPI.class, (name, args) -> name.startsWith("getMemory") ? player : null);
            var stats = api(MutableCharacterStatsAPI.class, (name, args) -> switch (name) {
                case "getStoryPoints" -> points;
                case "addStoryPoints" -> { points += (Integer) args[0]; yield null; }
                default -> null;
            });
            var manager = api(IntelManagerAPI.class, (name, args) -> switch (name) {
                case "addIntel" -> { intel.add((IntelInfoPlugin) args[0]); yield null; }
                case "getIntel" -> args == null ? List.copyOf(intel) : intel.stream().filter(((Class<?>) args[0])::isInstance).toList();
                default -> null;
            });
            var localFleet = api(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getContainingLocation" -> guest ? venue : away;
                case "getLocation" -> point;
                case "isAlive" -> true;
                default -> null;
            });
            sector = api(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> saved;
                case "getMemoryWithoutUpdate", "getMemory" -> global;
                case "getPlayerMemoryWithoutUpdate", "getPlayerMemory" -> player;
                case "getCharacterData" -> charData;
                case "getPlayerFleet" -> localFleet;
                case "getScripts" -> List.copyOf(scripts);
                case "addScript" -> { scripts.add(args[0]); yield null; }
                case "getCampaignUI" -> ui;
                case "getPlayerStats" -> stats;
                case "getRules" -> rules;
                case "getEconomy" -> economy;
                case "getClock" -> clock;
                case "getIntelManager" -> manager;
                case "getImportantPeople" -> people;
                default -> null;
            });
            var spec = new PersonMissionSpec[1];
            var sprite = api(SpriteAPI.class, (name, args) -> null);
            settings = api(SettingsAPI.class, (name, args) -> switch (name) {
                case "getColor" -> Color.WHITE;
                case "getFloat" -> 1f;
                case "getInt" -> 1;
                case "getSprite" -> sprite;
                case "getAllBarEventSpecs" -> List.of();
                case "getMissionSpec" -> "soe".equals(args[0]) ? spec[0] : null;
                case "getInstanceOfScript" -> SwordOfEventide.class.getName().equals(args[0]) ? new SwordOfEventide() : null;
                default -> null;
            });
            var emptyCargo = api(CargoAPI.class, (name, args) -> "getStacksCopy".equals(name) ? List.of() : null);
            factory = api(FactoryAPI.class, (name, args) -> switch (name) {
                case "createMemory" -> new Memory();
                case "createCargo" -> emptyCargo;
                default -> null;
            });
            enter();
            spec[0] = new PersonMissionSpec(new JSONObject().put("mission id", "soe").put("plugin", SwordOfEventide.class.getName()));
            new BarEventManager();
        }

        void enter() {
            Global.setSettings(settings);
            Global.setSector(sector);
            Global.setFactory(factory);
        }

        void beginStock() {
            assertTrue(new BeginMission().execute(null, dialog, Misc.tokenize("soe"), scopes));
            mission = (SwordOfEventide) global.get(NativeEventideInvitation.REF);
            saved.put(NativeCareerMissions.REFERENCES, new LinkedHashMap<>(Map.of(QUEST, mission)));
        }

        NativeEventideRelay.Host authority() { return new NativeEventideRelay.Host(sector); }

        NativeCareerMissions careerHost(Set<String> guests) {
            var transfers = new CareerTransfers(saved, "H");
            return new NativeCareerMissions(sector, "H", guests::contains, () -> now, () -> 5L,
                    transfers, new CareerEntitlements(saved, transfers, null),
                    (actor, market) -> guests.contains(actor) && NativeEventideInvitation.MARKET.equals(market));
        }

        CampaignFleetAPI mirror(String id) {
            return api(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "getContainingLocation" -> venue;
                case "getLocation" -> point;
                case "isAlive" -> true;
                default -> null;
            });
        }

        void attach(String id) {
            var session = new CoopSessionState();
            session.startGuest(id);
            session.adoptLocalPlayerId(id);
            session.guestAcceptLobby("lobby", new CoopPlayerInfo("host", "Host"));
            session.guestAcceptHandshake("room", "lease");
            session.recordSeedLock(1L, "seed", "world");
            session.releaseLobby();
            var transport = api(CoopMessageTransport.class, (name, args) -> switch (name) {
                case "role" -> CoopConnectionRole.GUEST;
                case "isPeerConnected" -> true;
                case "nextSeq" -> (long) sent.size() + 1L;
                case "sendToPeerIfConnected" -> { sent.add((CoopMessages.Message) args[1]); yield true; }
                default -> null;
            });
            channel = new CareerChannel(transport, session, () -> now, () -> networkReady, () -> sector);
            CoopCareerIntel.attach(sector, channel);
            channel.tick();
        }

        void pump() {
            now += 1500L;
            channel.tick();
        }

        boolean select(String option) {
            visibleOption = option;
            scopes.get(MemKeys.LOCAL).set("$option", option);
            return ruleCommand.execute(SELECT_RULE, dialog, Misc.tokenize("select " + option), scopes);
        }

        boolean finishRaw(Map<String, MemoryAPI> memory) {
            return ruleCommand.execute(RESULT_RULE, dialog, Misc.tokenize("result"), memory);
        }

        private RuleAPI resolve(String parent, String trigger) {
            if ("SOEDuelFinished".equals(trigger)) {
                if (parent == null) return rule(RESULT_RULE, () -> assertTrue(finishRaw(scopes)));
                assertEquals(RESULT_RULE, parent);
                boolean won = scopes.get(MemKeys.LOCAL).getBoolean("$soe_playerWonDuel");
                String original = won ? "soeFightWin" : "soeFightLose";
                return rule(original, () -> {
                    nativeDuelResults++;
                    player.set(won ? "$soe_wonDuel" : "$soe_lostDuel", true);
                    assertTrue(mission.callEvent(original, dialog, Misc.tokenize("postDuel"), scopes));
                });
            }
            if (!"DialogOptionSelected".equals(trigger)) return null;
            return switch (visibleOption) {
                case "soe_duelStart" -> rule("soeDuelStart", () -> {
                    new EndConversation().execute("soeDuelStart", dialog, Misc.tokenize("DO_NOT_FIRE"), scopes);
                    assertTrue(mission.callEvent("soeDuelStart", dialog, Misc.tokenize("beginDuel false"), scopes));
                });
                case "soe_fightWinPrevail" -> rule("soeFightWinPrevail", () -> terminal(true));
                case "soe_fightLoseLeave" -> rule("soeFightLoseLeave", () -> terminal(true));
                case "soe_deleteInvite" -> rule("soeDeleteInvite", () -> terminal(false));
                case "soe_danceEscapeEnd" -> rule("soeDanceEscapeEnd", () -> terminal(false));
                case "soe_duelPrepLeaveEnd" -> rule("soeDuelPrepLeaveEnd", () -> terminal(false));
                default -> null;
            };
        }

        private RuleAPI rule(String id, Runnable nativeScript) {
            return api(RuleAPI.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "getOptions", "getScriptCopy" -> List.of();
                case "runScript" -> { nativeScript.run(); yield null; }
                default -> null;
            });
        }

        private void terminal(boolean award) {
            nativeFinals++;
            new EndConversation().execute(visibleOption, dialog, Misc.tokenize("DO_NOT_FIRE"), scopes);
            if (award) new AddStoryPoints().execute(visibleOption, dialog, Misc.tokenize("1"), scopes);
            global.set(NativeEventideInvitation.COMPLETE, true);
            assertTrue(mission.callEvent(visibleOption, dialog, Misc.tokenize("updateStage"), scopes));
        }

        void message(String sender, String lease, String kind, Map<String, Object> payload) {
            var body = new LinkedHashMap<>(payload);
            body.put("kind", kind);
            body.put("lease", lease);
            channel.handle(CoopMessages.career("room", 1, 1000L, CoopNexCommandLedger.json(body)).withSenderId(sender));
        }

        Map<String, Object> sent(String kind) {
            return sent.stream().map(CoopMessages.Message::payloadJson).map(CoopJson::parseObject)
                    .filter(body -> kind.equals(body.get("kind"))).findFirst().orElse(null);
        }
    }

    private static <T> T api(Class<T> type, BiFunction<String, Object[], Object> result) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            if ("equals".equals(method.getName())) return self == args[0];
            if ("hashCode".equals(method.getName())) return System.identityHashCode(self);
            var value = result.apply(method.getName(), args);
            if (value != null) return value;
            var returnType = method.getReturnType();
            if (returnType == boolean.class) return false;
            if (returnType == int.class) return 0;
            if (returnType == float.class) return 0f;
            if (returnType == long.class) return 0L;
            return null;
        }));
    }
}
