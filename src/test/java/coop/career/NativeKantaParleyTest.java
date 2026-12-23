package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StoryPointActionDelegate;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI.EncounterOption;
import com.fs.starfarer.api.campaign.ai.FleetAssignmentDataAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.rules.RuleAPI;
import com.fs.starfarer.api.campaign.rules.RulesAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.rulecmd.AddRemoveCommodity;
import com.fs.starfarer.api.impl.campaign.rulecmd.AddStoryPoints;
import com.fs.starfarer.api.impl.campaign.rulecmd.AdjustRepActivePerson;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopKantaParley;
import com.fs.starfarer.api.impl.campaign.rulecmd.MakeOtherFleetGoAway;
import com.fs.starfarer.api.impl.campaign.rulecmd.MakeOtherFleetNonHostile;
import com.fs.starfarer.api.impl.campaign.rulecmd.SetStoryOption;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import coop.compat.CoopFleetInteractionDialogWrapper;
import coop.compat.CoopNexCommandLedger;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopConnectionRole;
import coop.net.CoopJson;
import coop.net.CoopMessageTransport;
import coop.net.CoopMessages;
import coop.seed.CoopSeedSync;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class NativeKantaParleyTest {
    private static final String SCHEDULE = "original-vip";
    private static final String FLEET = "original-kanta-pursuer";
    private static final String IGNORED = "$ignorePlayerCommRequests";
    private SectorAPI oldSector;
    private SettingsAPI oldSettings;
    private FactoryAPI oldFactory;

    @BeforeEach void preserve() {
        oldSector = Global.getSector();
        oldSettings = Global.getSettings();
        oldFactory = Global.getFactory();
        Global.setSettings(api(SettingsAPI.class, (name, args) -> switch (name) {
            case "getColor" -> Color.WHITE;
            case "getFloat", "getBonusXP" -> 1f;
            case "getInt" -> 1;
            default -> null;
        }));
        var empty = api(CargoAPI.class, (name, args) -> "getStacksCopy".equals(name) ? List.of() : null);
        Global.setFactory(api(FactoryAPI.class, (name, args) -> "createCargo".equals(name) ? empty : null));
    }

    @AfterEach void restore() {
        Global.setSector(oldSector);
        Global.setSettings(oldSettings);
        Global.setFactory(oldFactory);
    }

    @Test void ownerHailsExactStockPursuerAndItsActualRefusalAwaitsOneHostAcknowledgement() {
        var host = new Scene(false, EncounterOption.ENGAGE);
        var auth = new NativeKantaParley.Host(host.sector);
        assertNull(auth.offer("B", host.actor));
        var grant = auth.offer("A", host.actor);
        assertNotNull(grant);
        assertEquals(1, grant.relative());
        assertSame(host.actor, host.pickTarget);
        var guest = new Scene(true, EncounterOption.DISENGAGE);
        guest.attach();
        guest.message("B", "room|lease", "KANTA_PARLEY_GRANT", grant.wire());
        guest.message("host", "room|wrong", "KANTA_PARLEY_GRANT", grant.wire());
        assertFalse(guest.open());
        guest.message("host", "room|lease", "KANTA_PARLEY_GRANT", grant.wire());
        assertEquals("original-commander", guest.commander.getId());
        assertEquals("Dara", guest.commander.getName().getFirst());
        guest.activePerson = guest.commander;
        guest.scopes.put(MemKeys.LOCAL, guest.commander.getMemoryWithoutUpdate());
        assertTrue(guest.open());
        assertTrue(guest.options.contains("gaVIP_revWhy"));
        assertTrue(guest.options.contains("cutCommLink"));
        assertEquals(1, guest.fleetMemory.get("$relativeStrength"));
        assertEquals(4, guest.points);
        assertTrue(guest.select("gaVIP_revTrick"));
        assertEquals(4, guest.points);
        assertEquals(1, guest.bluffs);
        assertTrue(guest.select("gaVIP_revTrick3"));
        assertEquals(5, guest.points);
        assertFalse(guest.select("gaVIP_revTrick3"));
        assertEquals(1, guest.nativeFinals);
        guest.attach();
        guest.sent.clear();
        guest.pump();
        var proof = NativeKantaParley.Proof.read(guest.sent("KANTA_PARLEY_PROOF"));
        assertEquals(NativeKantaParley.Status.REBUFFED, proof.status());
        for (String wrong : List.of("B", "C", "D")) assertFalse(auth.prove(wrong, proof));
        assertFalse(host.fleetMemory.getBoolean(IGNORED));
        assertTrue(auth.prove("A", proof));
        assertTrue(host.fleetMemory.getBoolean(IGNORED));
        assertTrue(auth.prove("A", proof));
        assertEquals(4, host.points);
        guest.message("host", "room|lease", "KANTA_PARLEY_CONFIRMED", proof.wire());
        guest.attach();
        guest.sent.clear();
        guest.pump();
        assertNull(guest.sent("KANTA_PARLEY_PROOF"));
    }

    @Test void originalConversationKeepsCleanExitWithoutOfferingAnUnsupportedPaidBluff() {
        var host = new Scene(false, EncounterOption.DISENGAGE);
        var authority = new NativeKantaParley.Host(host.sector);
        var grant = authority.offer("A", host.actor);
        assertNotNull(grant);
        assertEquals(-1, grant.relative());
        var guest = new Scene(true, EncounterOption.ENGAGE);
        guest.attach();
        guest.message("host", "room|lease", "KANTA_PARLEY_GRANT", grant.wire());
        guest.activePerson = guest.commander;
        guest.scopes.put(MemKeys.LOCAL, guest.commander.getMemoryWithoutUpdate());
        assertTrue(guest.open());
        assertTrue(guest.options.contains("gaVIP_revWhy"));
        assertTrue(guest.options.contains("cutCommLink"));
        assertFalse(guest.options.contains("gaVIP_revTrick"));
        assertFalse(guest.select("gaVIP_revTrick3"));
        guest.activePerson = null;
        assertFalse(guest.open());
        guest.pump();
        var proof = NativeKantaParley.Proof.read(guest.sent("KANTA_PARLEY_PROOF"));
        assertEquals(NativeKantaParley.Status.OPENED, proof.status());
        assertTrue(authority.prove("A", proof));
        assertFalse(authority.prove("A", new NativeKantaParley.Proof(grant, NativeKantaParley.Status.REBUFFED)));
        assertTrue(host.fleetMemory.getBoolean(IGNORED));
        assertEquals(4, guest.points);
    }

    @Test void actualPaidStockRuleGivesOnlyTheGuestAssetsAndReturnsTheExactHostFleetOnce() {
        var host = new Scene(false, EncounterOption.DISENGAGE);
        var authority = new NativeKantaParley.Host(host.sector);
        var grant = authority.offer("A", host.actor);
        var guest = new Scene(true, EncounterOption.ENGAGE, true);
        guest.supplies = 23.1f;
        guest.fuel = 50.2f;
        guest.attach();
        guest.message("host", "room|lease", "KANTA_PARLEY_GRANT", grant.wire());
        guest.activePerson = guest.commander;
        guest.scopes.put(MemKeys.LOCAL, guest.commander.getMemoryWithoutUpdate());
        guest.commander.getRelToPlayer().setRel(0.85f);
        assertTrue(guest.open());
        assertTrue(guest.options.contains("gaVIP_revTrick"));
        var confirmation = assertInstanceOf(SetStoryOption.BaseOptionStoryPointActionDelegate.class, guest.confirmation);
        assertEquals(1, confirmation.getRequiredStoryPoints());
        assertFalse(guest.select("gaVIP_revTrick"));
        guest.points -= confirmation.getRequiredStoryPoints();
        assertTrue(guest.select("gaVIP_revTrick"));
        assertTrue(guest.select("gaVIP_revTrick3"));
        assertEquals(3, guest.points);
        assertEquals(73.1f, guest.supplies);
        assertEquals(150.2f, guest.fuel);
        assertEquals(20_000f, guest.wallet.get());
        assertEquals(RepLevel.COOPERATIVE.getMax(), guest.commander.getRelToPlayer().getRel());
        assertTrue(NativeKantaDeparture.departing(guest.fleet));
        assertFalse(guest.select("gaVIP_revTrick3"));
        guest.attach();
        guest.sent.clear();
        guest.pump();
        var proof = NativeKantaParley.Proof.read(guest.sent("KANTA_PARLEY_PROOF"));
        assertEquals(NativeKantaParley.Status.DEPARTED, proof.status());
        assertFalse(NativeKantaDeparture.departing(host.fleet));
        Global.setSector(host.sector);
        host.heldBattle = api(BattleAPI.class, (name, args) -> null);
        for (String wrong : List.of("B", "C", "D")) assertFalse(authority.prove(wrong, proof));
        assertFalse(authority.prove("A", proof));
        assertEquals(0, host.assignmentWrites);
        host.heldBattle = null;
        var restored = new NativeKantaParley.Host(host.sector);
        assertTrue(restored.prove("A", proof));
        assertTrue(NativeKantaDeparture.departing(host.fleet));
        assertTrue(restored.prove("A", proof));
        assertEquals(1, host.assignmentWrites);
        assertEquals(4, host.points);
        assertEquals(23f, host.supplies);
        assertEquals(50f, host.fuel);
        assertEquals(0f, host.commander.getRelToPlayer().getRel());
    }

    private static final class Scene {
        final Map<String, Object> saved = new LinkedHashMap<>();
        final MemoryAPI global = memory(), player = memory(), fleetMemory = memory();
        final Set<String> options = new LinkedHashSet<>();
        final Map<String, MemoryAPI> scopes = new LinkedHashMap<>();
        final List<Object> intel = new ArrayList<>();
        final List<CoopMessages.Message> sent = new ArrayList<>();
        final CampaignFleetAPI fleet, actor;
        final SectorAPI sector;
        final InteractionDialogAPI dialog, callback;
        final CoopKantaParley rule = new CoopKantaParley();
        CampaignFleetAPI pickTarget;
        PersonAPI commander, activePerson;
        CareerChannel channel;
        String selection = "";
        int points = 4, nativeFinals, bluffs;
        int assignmentWrites;
        long time = 1000L;
        float supplies = 23f, fuel = 50f;
        final MutableValue wallet = new MutableValue(20_000f);
        StoryPointActionDelegate confirmation;
        FleetAssignment assignment;
        BattleAPI heldBattle;
        final boolean eligibleCargo;

        Scene(boolean guest, EncounterOption decision) {
            this(guest, decision, false);
        }

        Scene(boolean guest, EncounterOption decision, boolean eligibleCargo) {
            this.eligibleCargo = eligibleCargo;
            saved.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "campaign");
            var near = new ArrayList<CampaignFleetAPI>();
            var hyperspaceExit = api(SectorEntityToken.class, (name, args) -> null);
            var location = api(LocationAPI.class, (name, args) -> switch (name) {
                case "getFleets" -> near;
                case "getEntitiesWithTag" -> List.of();
                case "createToken" -> hyperspaceExit;
                default -> null;
            });
            var fleetData = api(FleetDataAPI.class, (name, args) -> "getMembersListCopy".equals(name) ? List.of() : null);
            var cargo = api(CargoAPI.class, (name, args) -> switch (name) {
                case "getCredits" -> wallet;
                case "getCommodityQuantity" -> Commodities.SUPPLIES.equals(args[0]) ? supplies : fuel;
                case "addCommodity" -> {
                    if (Commodities.SUPPLIES.equals(args[0])) supplies += (Float) args[1];
                    if (Commodities.FUEL.equals(args[0])) fuel += (Float) args[1];
                    yield null;
                }
                default -> null;
            });
            actor = api(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getContainingLocation" -> location;
                case "isAlive" -> true;
                case "getLocation" -> new Vector2f();
                case "getFleetData" -> fleetData;
                case "getCargo" -> eligibleCargo ? cargo : null;
                default -> null;
            });
            var ai = api(CampaignFleetAIAPI.class, (name, args) -> {
                if (!"pickEncounterOption".equals(name)) return null;
                pickTarget = (CampaignFleetAPI) args[1];
                return decision;
            });
            commander = person(guest ? "mirror-original" : "original-commander");
            fleet = api(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f(75f, 0f);
                case "getId" -> guest ? "mirror-local" : FLEET;
                case "getMemoryWithoutUpdate" -> fleetMemory;
                case "getCommander" -> commander;
                case "getActivePerson" -> activePerson;
                case "setCommander" -> { commander = (PersonAPI) args[0]; yield null; }
                case "getAI" -> ai;
                case "getBattle" -> heldBattle;
                case "getCurrentAssignment" -> assignment == null ? null : api(FleetAssignmentDataAPI.class,
                        (key, values) -> "getAssignment".equals(key) ? assignment : null);
                case "addAssignment" -> { assignment = (FleetAssignment) args[0]; assignmentWrites++; yield null; }
                case "clearAssignments" -> { assignment = null; yield null; }
                default -> null;
            });
            near.add(fleet);
            if (guest) fleetMemory.set(CoopMirrorTags.NPC_MIRROR_TAG, FLEET);
            else {
                fleetMemory.set(NativeKantaRetaliation.RETALIATION, true);
                fleetMemory.set(NativeKantaRetaliation.SCHEDULE, SCHEDULE);
                fleetMemory.set(CoopAcademyVipAmbush.OWNER, "A");
                CareerBoard.table(saved, "vipKantaRetaliations").put(SCHEDULE, "A");
            }
            var installedCallback = new InteractionDialogAPI[1];
            Global.setSector(api(SectorAPI.class, (name, args) -> "getPlayerFleet".equals(name) ? actor : null));
            var empty = api(CargoAPI.class, (name, args) -> "getStacksCopy".equals(name) ? List.of() : null);
            Global.setFactory(api(FactoryAPI.class, (name, args) -> "createCargo".equals(name) ? empty : null));
            var plugin = new FleetInteractionDialogPluginImpl() {
                @Override public Map<String, MemoryAPI> getMemoryMap() { return scopes; }
                @Override public void init(InteractionDialogAPI bound) { installedCallback[0] = bound; }
            };
            var wrapper = new CoopFleetInteractionDialogWrapper(plugin, null);
            var panel = api(OptionPanelAPI.class, (name, args) -> switch (name) {
                case "hasOption" -> options.contains(args[0]);
                case "removeOption" -> { options.remove(args[0]); yield null; }
                case "addOptionConfirmation" -> { confirmation = (StoryPointActionDelegate) args[1]; yield null; }
                case "optionHasConfirmDelegate" -> confirmation != null && "gaVIP_revTrick".equals(args[0]);
                default -> null;
            });
            var text = api(TextPanelAPI.class, (name, args) -> null);
            dialog = api(InteractionDialogAPI.class, (name, args) -> switch (name) {
                case "getInteractionTarget" -> fleet;
                case "getPlugin" -> wrapper;
                case "getTextPanel" -> text;
                case "getOptionPanel" -> panel;
                default -> null;
            });
            scopes.put(MemKeys.ENTITY, fleetMemory);
            scopes.put(MemKeys.PLAYER, player);
            scopes.put(MemKeys.LOCAL, commander.getMemoryWithoutUpdate());
            var rules = api(RulesAPI.class, (name, args) -> "getBestMatching".equals(name) ? stock((String) args[1]) : null);
            var ui = api(CampaignUIAPI.class, (name, args) -> "getCurrentInteractionDialog".equals(name) ? dialog : null);
            var stats = api(MutableCharacterStatsAPI.class, (name, args) -> switch (name) {
                case "getStoryPoints" -> points;
                case "addStoryPoints" -> { points += (Integer) args[0]; yield null; }
                default -> null;
            });
            var character = api(CharacterDataAPI.class, (name, args) -> "getMemoryWithoutUpdate".equals(name) ? player : null);
            var manager = api(IntelManagerAPI.class, (name, args) -> switch (name) {
                case "addIntel" -> { intel.add(args[0]); yield null; }
                case "getIntel" -> intel.stream().filter(((Class<?>) args[0])::isInstance).toList();
                default -> null;
            });
            sector = api(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> saved;
                case "getMemoryWithoutUpdate" -> global;
                case "getPlayerMemoryWithoutUpdate" -> player;
                case "getPlayerFleet" -> actor;
                case "getHyperspace" -> location;
                case "getScripts" -> List.of();
                case "getCharacterData" -> character;
                case "getPlayerStats" -> stats;
                case "getCampaignUI" -> ui;
                case "getIntelManager" -> manager;
                case "getRules" -> rules;
                case "getEntityById" -> FLEET.equals(args[0]) && !guest ? fleet : null;
                case "adjustPlayerReputation" -> {
                    var action = (RepActionEnvelope) args[0];
                    var impact = (CustomRepImpact) action.param;
                    var contact = (PersonAPI) args[1];
                    assertSame(commander, contact);
                    assertEquals(RepLevel.COOPERATIVE, impact.limit);
                    var relation = contact.getRelToPlayer();
                    float before = relation.getRel();
                    relation.setRel(Math.min(impact.limit.getMax(), before + impact.delta));
                    yield new ReputationAdjustmentResult(relation.getRel() - before);
                }
                default -> null;
            });
            Global.setSector(sector);
            Global.setFactory(api(FactoryAPI.class, (name, args) -> "createPerson".equals(name) ? person("") : null));
            wrapper.init(dialog);
            callback = installedCallback[0];
            assertNotNull(callback);
            assertNotSame(dialog, callback);
        }

        boolean open() { return rule.execute("coopGuestKantaRetaliationOpen", callback, Misc.tokenize("open"), scopes); }

        boolean select(String option) {
            selection = option;
            scopes.get(MemKeys.LOCAL).set("$option", option);
            return rule.execute("coopGuestKantaRetaliationBluff", callback, Misc.tokenize("select " + option), scopes);
        }

        private RuleAPI stock(String trigger) {
            if ("OpenCommLink".equals(trigger)) {
                return stock("gaVIPRevengeOpenComm", () -> {
                    fleetMemory.set(IGNORED, true);
                    options.add("gaVIP_revWhy");
                    options.add("gaVIP_revTrick");
                    options.add("cutCommLink");
                    if (fleetMemory.getFloat("$relativeStrength") <= 0f) {
                        assertTrue(SetStoryOption.set("gaVIPRevengeOpenComm", dialog, scopes, "gaVIP_revTrick 1 gaVIP_revTrick general"));
                    }
                });
            }
            if ("gaVIP_revTrick".equals(selection)) return stock("gaVIPRevengeTrick", () -> {
                bluffs++;
                options.add("gaVIP_revTrick3");
            });
            if (fleetMemory.getFloat("$relativeStrength") <= 0f) return stock("gaVIPRevengeTrick3b", () -> {
                nativeFinals++;
                assertTrue(new MakeOtherFleetNonHostile().execute(selection, dialog, Misc.tokenize("gaVIP true"), scopes));
                assertTrue(new MakeOtherFleetGoAway().execute(selection, dialog, Misc.tokenize("true"), scopes));
                assertTrue(new AddRemoveCommodity().execute(selection, dialog, Misc.tokenize("supplies 50 false"), scopes));
                assertTrue(new AddRemoveCommodity().execute(selection, dialog, Misc.tokenize("fuel 100 false"), scopes));
                assertTrue(new AdjustRepActivePerson().execute(selection, dialog, Misc.tokenize("COOPERATIVE 30"), scopes));
            });
            return stock("gaVIPRevengeTrick3a", () -> {
                nativeFinals++;
                new AddStoryPoints().execute(selection, dialog, Misc.tokenize("1"), scopes);
            });
        }

        private RuleAPI stock(String id, Runnable run) {
            return api(RuleAPI.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "getOptions", "getScriptCopy" -> List.of();
                case "runScript" -> { run.run(); yield null; }
                default -> null;
            });
        }

        void attach() {
            var session = new CoopSessionState();
            session.startGuest("A");
            session.adoptLocalPlayerId("A");
            session.guestAcceptLobby("lobby", new CoopPlayerInfo("host", "Host"));
            session.guestAcceptHandshake("room", "lease");
            session.recordSeedLock(1L, "seed", "world");
            session.releaseLobby();
            var transport = api(CoopMessageTransport.class, (name, args) -> switch (name) {
                case "role" -> CoopConnectionRole.GUEST;
                case "isPeerConnected" -> true;
                case "nextSeq" -> (long) sent.size() + 1;
                case "sendToPeerIfConnected" -> { sent.add((CoopMessages.Message) args[1]); yield true; }
                default -> null;
            });
            channel = new CareerChannel(transport, session, () -> time, () -> true, () -> sector);
            CoopCareerIntel.attach(sector, channel);
            channel.tick();
        }

        void pump() { time += 1500; channel.tick(); }

        void message(String sender, String lease, String kind, Map<String, Object> payload) {
            var data = new LinkedHashMap<>(payload);
            data.put("kind", kind);
            data.put("lease", lease);
            channel.handle(CoopMessages.career("room", 1L, time, CoopNexCommandLedger.json(data)).withSenderId(sender));
        }

        Map<String, Object> sent(String kind) {
            return sent.stream().map(CoopMessages.Message::payloadJson).map(CoopJson::parseObject)
                    .filter(body -> kind.equals(body.get("kind"))).findFirst().orElse(null);
        }
    }

    private static PersonAPI person(String initialId) {
        String[] id = {initialId};
        FullName[] fullName = {new FullName("Dara", "Krell", FullName.Gender.FEMALE)};
        var memory = memory();
        float[] standing = {0f};
        var rep = api(RelationshipAPI.class, (name, args) -> switch (name) {
            case "getRel" -> standing[0];
            case "setRel" -> { standing[0] = (Float) args[0]; yield null; }
            default -> null;
        });
        var faction = api(FactionAPI.class, (name, args) -> "getId".equals(name) ? Factions.INDEPENDENT : null);
        return api(PersonAPI.class, (name, args) -> switch (name) {
            case "getId" -> id[0];
            case "setId" -> { id[0] = (String) args[0]; yield null; }
            case "getName" -> fullName[0];
            case "setName" -> { fullName[0] = (FullName) args[0]; yield null; }
            case "getGender" -> FullName.Gender.FEMALE;
            case "getFaction" -> faction;
            case "getRankId" -> "spaceCaptain";
            case "getPostId" -> "fleetCommander";
            case "getMemoryWithoutUpdate" -> memory;
            case "getRelToPlayer" -> rep;
            default -> null;
        });
    }

    private static MemoryAPI memory() {
        var fields = new LinkedHashMap<String, Object>();
        return api(MemoryAPI.class, (name, args) -> switch (name) {
            case "contains" -> fields.containsKey(args[0]);
            case "get" -> fields.get(args[0]);
            case "getString" -> fields.get(args[0]) == null ? null : String.valueOf(fields.get(args[0]));
            case "getBoolean" -> Boolean.TRUE.equals(fields.get(args[0]));
            case "getFloat" -> fields.get(args[0]) instanceof Number number ? number.floatValue() : 0f;
            case "set" -> { fields.put((String) args[0], args[1]); yield null; }
            case "unset" -> { fields.remove(args[0]); yield null; }
            default -> null;
        });
    }

    private static <T> T api(Class<T> type, BiFunction<String, Object[], Object> result) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            if ("equals".equals(method.getName())) return self == args[0];
            if ("hashCode".equals(method.getName())) return System.identityHashCode(self);
            var value = result.apply(method.getName(), args);
            if (value != null) return value;
            var typeOfResult = method.getReturnType();
            if (typeOfResult == int.class) return 0;
            if (typeOfResult == long.class) return 0L;
            if (typeOfResult == float.class) return 0f;
            if (typeOfResult == boolean.class) return false;
            return null;
        }));
    }
}
