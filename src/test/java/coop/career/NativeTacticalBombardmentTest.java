package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.campaign.listeners.ColonyPlayerHostileActListener;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.MutableMarketStatsAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.econ.RecentUnrest;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Industries;
import com.fs.starfarer.api.impl.campaign.missions.TacticallyBombardColony;
import com.fs.starfarer.api.impl.campaign.population.PopulationComposition;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD;
import com.fs.starfarer.api.loading.IndustrySpecAPI;
import coop.career.fixtures.CareerEngineFixture;
import coop.colony.CoopRaidOutcomeSync;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.BiConsumer;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativeTacticalBombardmentTest {
    @Test void stockTacticalBombardmentChargesTheRaiderAndCompletesOnlyTheAssignedContract() throws Exception {
        try (var world = new World()) {
            var contract = world.contract(new TacticallyBombardColony());
            var board = world.board();
            var stable = NativeCareerMissions.savedIdentity(world.sector, contract);
            var originalForA = world.card(board, "A", stable);
            var originalForB = world.card(board, "B", stable);
            assertEquals("已处理", board.execute("A", originalForA, "TAKE"));
            assertFalse(board.execute("B", originalForB, "TAKE").equals("已处理"));

            var unrelated = world.bombard("B", world.otherPort);
            board.observeRaid("B", unrelated);
            assertEquals(TacticallyBombardColony.Stage.BOMBARD, contract.getCurrentStage());
            assertTrue(world.transfers().pending("B").isEmpty());
            assertEquals(100f, world.fuel.get("A"));

            var witness = world.bombard("A", world.target);
            assertEquals(55f, world.fuel.get("A"));
            assertEquals(55f, world.fuel.get("B"));
            assertEquals(100f, world.fuel.get("H"));
            assertEquals(List.of("B/victim", "A/victim"), world.standing.stream().map(hit -> hit.seat() + "/" + hit.faction()).toList());
            for (var hit : world.standing) assertEquals(-.05f, hit.delta(), .0001f);
            assertEquals(List.of("militarybase"), witness.industries().stream().map(CoopRaidOutcomeSync.IndustryState::industryId).toList());
            assertTrue(world.target.days >= 60f && world.target.days <= 75f);
            assertEquals(world.target.days, witness.industries().get(0).disruptedDays());
            assertEquals(0, world.target.civilian.getDisruptedDays());

            board = world.board();
            board.observeRaid("B", witness);
            board.observeRaid("B", new CoopRaidOutcomeSync.Outcome("B:2", witness.kind(), witness.marketId(), "B",
                    witness.marketSize(), witness.unrestPenalty(), witness.unrestReason(), witness.pollutionAdded(),
                    witness.solarArrayRemoved(), witness.decivilized(), witness.industries(), witness.deficits()));
            assertEquals(TacticallyBombardColony.Stage.BOMBARD, contract.getCurrentStage());
            board.observeRaid("A", witness);
            assertEquals(TacticallyBombardColony.Stage.COMPLETED, contract.getCurrentStage());
            assertTrue(contract.getResult().success);
            var payout = world.transfers().pending("A").stream().filter(effect -> effect.kind().equals("CREDITS")).toList();
            assertEquals(1, payout.size());
            assertEquals(80_000, payout.get(0).quantity());
            assertTrue(world.transfers().pending("B").isEmpty());
            assertTrue(world.transfers().pending("H").isEmpty());

            board = world.board();
            board.observeRaid("A", witness);
            assertEquals(payout, world.transfers().pending("A").stream().filter(effect -> effect.kind().equals("CREDITS")).toList());
            world.applyPayoutOnce(payout.get(0));
        }
    }

    @Test void nativeTacticalAndSaturationStrikesChargeOnlyTheActiveSeat() {
        for (String saturationActor : List.of("H", "A")) {
            String tacticalActor = saturationActor.equals("H") ? "A" : "H";
            try (var world = new World()) {
                var tactical = world.bombard(tacticalActor, world.otherPort);
                world.target.allowCivilianRaid = true;
                var saturation = world.bombard(saturationActor, world.target,
                        new StockStrike(MarketCMD.BombardType.SATURATION)::run);
                assertBombardmentResults(world, tacticalActor, saturationActor, tactical, saturation);
            }
        }
    }

    static void assertBombardmentResults(World world, String tacticalActor, String saturationActor,
                                         CoopRaidOutcomeSync.Outcome tactical, CoopRaidOutcomeSync.Outcome saturation) {
        assertEquals(CoopRaidOutcomeSync.Kind.BOMBARD_TACTICAL, tactical.kind());
        assertEquals(CoopRaidOutcomeSync.Kind.BOMBARD_SATURATION, saturation.kind());
        assertEquals(5, tactical.marketSize());
        assertEquals(4, saturation.marketSize());
        assertEquals(1, tactical.unrestPenalty());
        assertEquals(10, saturation.unrestPenalty());
        assertFalse(saturation.decivilized());
        assertTrue(saturation.pollutionAdded());
        assertEquals(List.of("militarybase"), tactical.industries().stream().map(CoopRaidOutcomeSync.IndustryState::industryId).toList());
        assertEquals(List.of("militarybase", "farming"), saturation.industries().stream().map(CoopRaidOutcomeSync.IndustryState::industryId).toList());
        assertEquals(0f, world.otherPort.civilianDays);
        assertTrue(world.target.civilianDays >= 60f);
        assertEquals(55f, world.fuel.get(tacticalActor));
        assertEquals(55f, world.fuel.get(saturationActor));
        assertEquals(100f, world.fuel.get("B"));
    }

    static final class World implements AutoCloseable {
        private final SectorAPI oldSector = Global.getSector();
        private final SettingsAPI oldSettings = Global.getSettings();
        private final com.fs.starfarer.api.FactoryAPI oldFactory = Global.getFactory();
        private final CampaignFleetAPI oldA = CoopGuestMirrorHandle.current("A");
        private final CampaignFleetAPI oldB = CoopGuestMirrorHandle.current("B");
        final Map<String, Object> save = new LinkedHashMap<>();
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final List<Object> listeners = new ArrayList<>();
        final Map<String, Float> fuel = new HashMap<>(Map.of("H", 100f, "A", 100f, "B", 100f));
        final List<StandingHit> standing = new ArrayList<>();
        final LocationAPI system;
        final FactionAPI victim;
        final FactionAPI issuer;
        final FactionAPI player;
        final Target target;
        final Target otherPort;
        final CampaignFleetAPI a;
        final CampaignFleetAPI b;
        final CampaignFleetAPI h;
        final SectorAPI sector;
        String actor = "H";

        World() {
            var settings = ApiProxies.whiteSettings();
            Global.setSettings(settings);
            var engine = CareerEngineFixture.sector(save, intel);
            var commodity = proxy(CommoditySpecAPI.class, (name, args) -> name.equals("getLowerCaseName") ? "fuel" : null);
            var diplomacyConfig = new JSONObject(Map.of("events", new JSONArray()));
            Global.setSettings((SettingsAPI) Proxy.newProxyInstance(SettingsAPI.class.getClassLoader(), new Class<?>[]{SettingsAPI.class},
                    (self, method, args) -> switch (method.getName()) {
                        case "getCommoditySpec" -> commodity;
                        case "getMergedJSONForMod" -> diplomacyConfig;
                        case "getString" -> args[args.length - 1];
                        case "getFloat" -> switch ((String) args[0]) {
                            case "bombardFuelFraction" -> .05f;
                            case "bombardDisruptDuration" -> 60f;
                            case "bombardTacticalStability" -> 1f;
                            case "bombardSaturationStability" -> 10f;
                            case "raidDefenderIncreasePerRaid" -> 1f;
                            default -> 0f;
                        };
                        case "getInt" -> "bombardSaturationDestroySize".equals(args[0]) ? 4 : method.invoke(settings, args);
                        default -> method.invoke(settings, args);
                    }));
            Global.setFactory(CareerEngineFixture.factory());
            system = proxy(LocationAPI.class, (name, args) -> name.equals("getFleets") ? List.of() : null);
            victim = faction("victim");
            issuer = faction("issuer");
            player = faction("player");
            target = new Target("colony", victim, system);
            otherPort = new Target("other-colony", victim, system);
            a = fleet("A");
            b = fleet("B");
            h = fleet("H");
            var economy = proxy(EconomyAPI.class, (name, args) -> switch (name) {
                case "getMarket" -> "colony".equals(args[0]) ? target.market : "other-colony".equals(args[0]) ? otherPort.market : null;
                case "getMarketsCopy", "getMarkets" -> List.of(target.market, otherPort.market);
                default -> null;
            });
            var listenerManager = proxy(ListenerManagerAPI.class, (name, args) -> switch (name) {
                case "hasListener" -> listeners.contains(args[0]);
                case "addListener" -> { listeners.add(args[0]); yield null; }
                case "removeListener" -> { listeners.remove(args[0]); yield null; }
                case "getListeners" -> listeners.stream().filter(((Class<?>) args[0])::isInstance).toList();
                default -> null;
            });
            var characterMemory = ApiProxies.memory(new HashMap<>());
            var character = proxy(CharacterDataAPI.class, (name, args) -> name.startsWith("getMemory") ? characterMemory : null);
            sector = (SectorAPI) Proxy.newProxyInstance(SectorAPI.class.getClassLoader(), new Class<?>[]{SectorAPI.class},
                    (self, method, args) -> switch (method.getName()) {
                        case "getPlayerFleet" -> Map.of("A", a, "B", b, "H", h).get(actor);
                        case "getPlayerFaction" -> player;
                        case "getAllFactions" -> List.of();
                        case "getFaction" -> List.of(player, victim, issuer).stream()
                                .filter(faction -> faction.getId().equals(args[0])).findFirst().orElse(null);
                        case "getCharacterData" -> character;
                        case "getListenerManager" -> listenerManager;
                        case "getEconomy" -> economy;
                        case "getScripts" -> List.of();
                        case "adjustPlayerReputation" -> {
                            var impact = (CustomRepImpact) ((RepActionEnvelope) args[0]).param;
                            assertTrue(impact.ensureAtBest == RepLevel.HOSTILE || impact.ensureAtBest == RepLevel.VENGEFUL);
                            standing.add(new StandingHit(actor, (String) args[1], impact.delta));
                            yield null;
                        }
                        default -> method.invoke(engine, args);
                    });
            Global.setSector(sector);
            CoopGuestMirrorHandle.publish("A", a);
            CoopGuestMirrorHandle.publish("B", b);
        }

        PersonAPI originalContact() {
            var issuerPort = proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "getId" -> "issuer-port";
                case "getFaction" -> issuer;
                default -> null;
            });
            return proxy(PersonAPI.class, (name, args) -> switch (name) {
                case "getId", "getNameString" -> "original-contact";
                case "getName" -> new FullName("Original", "Contact", FullName.Gender.FEMALE);
                case "getGender" -> FullName.Gender.FEMALE;
                case "getFaction" -> issuer;
                case "getMarket" -> issuerPort;
                default -> null;
            });
        }

        TacticallyBombardColony contract(TacticallyBombardColony mission) throws Exception {
            mission.setMissionId("tabo");
            mission.setPersonOverride(originalContact());
            mission.setSuccessStage(TacticallyBombardColony.Stage.COMPLETED);
            mission.setFailureStage(TacticallyBombardColony.Stage.FAILED);
            mission.setGenRandom(new Random(0));
            mission.setCreditReward(80_000);
            mission.setXPReward(0);
            mission.setRepPersonChangesVeryLow();
            mission.setRepFactionChangesTiny();
            NativeContactProductionLifecycleTest.field(TacticallyBombardColony.class, mission, "market", target.market);
            FourPlayerFieldReviewTest.field(mission, "currentStage", TacticallyBombardColony.Stage.BOMBARD);
            mission.setTimeLimit(TacticallyBombardColony.Stage.FAILED, 120, null);
            intel.add(mission);
            listeners.add(mission);
            return mission;
        }

        NativeCareerMissions board() {
            var transfers = transfers();
            var board = new NativeCareerMissions(sector, "H", seat -> true, () -> 10_000, () -> 4_000,
                    transfers, new CareerEntitlements(save, transfers, null), (seat, market) -> false);
            board.scan();
            return board;
        }

        CareerBoard.Card card(NativeCareerMissions board, String seat, String id) {
            board.scan();
            return board.cards(seat).stream().filter(card -> card.id().equals(id)).findFirst().orElseThrow();
        }

        CareerTransfers transfers() { return new CareerTransfers(save, "H"); }

        CoopRaidOutcomeSync.Outcome bombard(String seat, Target port) {
            return bombard(seat, port, new StockStrike(MarketCMD.BombardType.TACTICAL)::run);
        }

        CoopRaidOutcomeSync.Outcome bombard(String seat, Target port, BiConsumer<CampaignFleetAPI, Target> strike) {
            var observed = new ArrayList<CoopRaidOutcomeSync.Outcome>();
            var capture = proxy(ColonyPlayerHostileActListener.class, (name, args) -> {
                var kind = switch (name) {
                    case "reportTacticalBombardmentFinished" -> CoopRaidOutcomeSync.Kind.BOMBARD_TACTICAL;
                    case "reportSaturationBombardmentFinished" -> CoopRaidOutcomeSync.Kind.BOMBARD_SATURATION;
                    default -> null;
                };
                if (kind != null) observed.add(CoopRaidOutcomeSync.captureOutcome(seat + ":1", seat, kind,
                        (MarketAPI) args[1], (MarketCMD.TempData) args[2], null));
                return null;
            });
            listeners.add(capture);
            try {
                actor = seat;
                strike.accept(sector.getPlayerFleet(), port);
                assertEquals(1, observed.size());
                return CoopRaidOutcomeSync.decode(observed.get(0).encode());
            } finally {
                listeners.remove(capture);
                actor = "H";
            }
        }

        void applyPayoutOnce(CareerTransfers.Effect effect) {
            var winner = new CareerAssetCheckpointTest.Assets("A", 1000);
            assertEquals("REFUSED", winner.transfers.apply("B", effect, winner.fleet));
            assertEquals("APPLIED", winner.transfers.apply("A", effect, winner.fleet));
            assertEquals("APPLIED", new CareerTransfers(winner.save, "local").apply("A", effect, winner.fleet));
            assertEquals(81_000f, winner.wallet.get());
        }

        private CampaignFleetAPI fleet(String seat) {
            var cargo = proxy(CargoAPI.class, (name, args) -> {
                if (name.equals("removeFuel")) fuel.compute(seat, (key, value) -> value - ((Number) args[0]).floatValue());
                return null;
            });
            return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId" -> seat;
                case "getCargo" -> cargo;
                case "getContainingLocation" -> system;
                case "getLocation" -> new Vector2f();
                case "isAlive" -> true;
                default -> null;
            });
        }

        @Override public void close() {
            CoopGuestMirrorHandle.clearIfSame("A", a);
            CoopGuestMirrorHandle.clearIfSame("B", b);
            if (oldA != null) CoopGuestMirrorHandle.publish("A", oldA);
            if (oldB != null) CoopGuestMirrorHandle.publish("B", oldB);
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
            Global.setFactory(oldFactory);
        }
    }

    record StandingHit(String seat, String faction, float delta) {}

    private static FactionAPI faction(String id) {
        var memory = ApiProxies.memory(new HashMap<>());
        return proxy(FactionAPI.class, (name, args) -> switch (name) {
            case "getId", "getDisplayName" -> id;
            case "isHostileTo" -> "issuer".equals(id);
            case "isPlayerFaction" -> "player".equals(id);
            case "getMemoryWithoutUpdate" -> memory;
            default -> null;
        });
    }

    static final class Target {
        final MarketAPI market;
        final SectorEntityToken site;
        final Industry base;
        final Industry civilian;
        final FactionAPI faction;
        float days;
        float civilianDays;
        boolean allowCivilianRaid;
        int size = 5;

        Target(String id, FactionAPI faction, LocationAPI system) {
            this.faction = faction;
            var defenses = new StatBonus();
            defenses.modifyFlat("ground-defenses", 900);
            var dynamic = proxy(com.fs.starfarer.api.util.DynamicStatsAPI.class, (name, args) -> name.equals("getMod") ? defenses : null);
            var stats = proxy(MutableMarketStatsAPI.class, (name, args) -> name.equals("getDynamic") ? dynamic : null);
            MemoryAPI memory = ApiProxies.memory(new HashMap<>());
            var population = new PopulationComposition();
            var conditions = new HashSet<>(Set.of(Conditions.HABITABLE, "population_5"));
            var unrest = new RecentUnrest();
            var unrestCondition = proxy(MarketConditionAPI.class, (name, args) -> name.equals("getPlugin") ? unrest : null);
            site = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getId", "getName" -> id + "-orbit";
                case "getContainingLocation" -> system;
                case "getLocation" -> new Vector2f();
                case "isAlive" -> true;
                default -> null;
            });
            var military = proxy(IndustrySpecAPI.class, (name, args) -> switch (name) {
                case "hasTag" -> com.fs.starfarer.api.impl.campaign.ids.Industries.TAG_TACTICAL_BOMBARDMENT.equals(args[0]);
                case "getDisruptDanger" -> MarketCMD.RaidDangerLevel.HIGH;
                default -> null;
            });
            base = proxy(Industry.class, (name, args) -> switch (name) {
                case "getId", "getCurrentName" -> "militarybase";
                case "getSpec" -> military;
                case "getDisruptedDays" -> days;
                case "setDisrupted" -> { days = ((Number) args[0]).floatValue(); yield null; }
                default -> null;
            });
            var civilianSpec = proxy(IndustrySpecAPI.class, (name, args) -> name.equals("getDisruptDanger") ? MarketCMD.RaidDangerLevel.HIGH : null);
            civilian = proxy(Industry.class, (name, args) -> switch (name) {
                case "getId", "getCurrentName" -> "farming";
                case "getDisruptedDays" -> civilianDays;
                case "getSpec" -> civilianSpec;
                case "setDisrupted" -> {
                    assertTrue(allowCivilianRaid, "the original tactical selection included civilian farming");
                    civilianDays = ((Number) args[0]).floatValue();
                    yield null;
                }
                default -> null;
            });
            market = proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> id;
                case "getSize" -> size;
                case "setSize" -> { size = ((Number) args[0]).intValue(); yield null; }
                case "getPopulation" -> population;
                case "hasCondition" -> conditions.contains(args[0]);
                case "addCondition" -> { conditions.add((String) args[0]); yield args[0]; }
                case "removeCondition" -> { conditions.remove(args[0]); yield null; }
                case "getCondition", "getSpecificCondition" -> Conditions.RECENT_UNREST.equals(args[0])
                        && conditions.contains(args[0]) ? unrestCondition : null;
                case "isInEconomy" -> true;
                case "getFaction" -> faction;
                case "getFactionId" -> faction.getId();
                case "getContainingLocation" -> system;
                case "getMemoryWithoutUpdate" -> memory;
                case "getPrimaryEntity" -> site;
                case "getIndustries" -> List.of(base, civilian);
                case "getIndustry" -> "militarybase".equals(args[0]) ? base : "farming".equals(args[0]) ? civilian : null;
                case "getStats" -> stats;
                default -> null;
            });
        }
    }

    private static final class StockStrike extends MarketCMD {
        private final BombardType type;

        private StockStrike(BombardType type) { this.type = type; }

        void run(CampaignFleetAPI raider, Target port) {
            playerFleet = raider;
            market = port.market;
            faction = port.faction;
            text = proxy(TextPanelAPI.class, (name, args) -> null);
            dialog = strikeDialog();
            configure(temp, port, type);
            bombardConfirm();
        }

        @Override protected Random getRandom() { return new Random(0); }
        @Override protected void addMilitaryResponse() { }
        @Override protected void addBombardContinueOption() { }
    }

    static InteractionDialogAPI strikeDialog() {
        var visual = proxy(VisualPanelAPI.class, (name, args) -> null);
        return proxy(InteractionDialogAPI.class, (name, args) -> name.equals("getVisualPanel") ? visual : null);
    }

    static void configure(MarketCMD.TempData confirmation, Target port, MarketCMD.BombardType type) {
        confirmation.bombardType = type;
        confirmation.bombardCost = MarketCMD.getBombardmentCost(port.market, null);
        if (type == MarketCMD.BombardType.TACTICAL) {
            confirmation.bombardmentTargets.addAll(MarketCMD.getTacticalBombardmentTargets(port.market));
        } else {
            int duration = MarketCMD.getBombardDisruptDuration();
            port.market.getIndustries().stream()
                    .filter(industry -> !industry.getSpec().hasTag(Industries.TAG_NO_SATURATION_BOMBARDMENT))
                    .filter(industry -> industry.getDisruptedDays() < duration * 0.8f)
                    .forEach(confirmation.bombardmentTargets::add);
        }
        confirmation.willBecomeHostile.add(port.faction);
    }
}
