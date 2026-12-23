package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty.DifficultyChoice;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty.Stage;
import com.fs.starfarer.api.impl.campaign.missions.cb.CBDerelict;
import com.fs.starfarer.api.impl.campaign.missions.cb.CBRemnant;
import com.fs.starfarer.api.impl.campaign.missions.cb.CBRemnantPlus;
import com.fs.starfarer.api.impl.campaign.missions.cb.CustomBountyCreator;
import com.fs.starfarer.api.impl.campaign.missions.cb.MilitaryCustomBounty;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.util.MutableValue;
import com.fs.starfarer.campaign.rules.Memory;
import coop.testing.ApiProxies;
import coop.combat.CoopBattleIdentity;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessageTransport;
import coop.net.CoopMessages;
import coop.net.CoopOutboundDiscardListener;
import coop.rewards.CoopSharedRewardService;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static coop.testing.CoopD11CMFixtures.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopGuestMilitaryBountyTest {
    @ParameterizedTest
    @ValueSource(strings = {"CBRemnant", "CBRemnantPlus", "CBDerelict"})
    void nativeAcceptanceThenDifferentGuestKillsTheFlagshipAndTheObserverNeverGetsPaid(String creator) throws Throwable {
        try (var stock = new Stock(creator)) {
            stock.accept();
            assertEquals(Stage.BOUNTY, stock.mission.getCurrentStage());
            assertEquals(0, stock.mission.getCreditsReward());
            assertTrue(CoopGuestMilitaryBounty.owns(stock.sector, stock.mission));

            stock.round("escaped", "B", Set.of("B"), Set.of("escort"));
            CoopGuestMilitaryBounty.recordWinningCasualty(stock.sector, "host", "escaped", "B", "fleet");
            CoopEncounterRounds.settleCasualtyReturn(stock.save, "escaped", "B", "fleet");
            CoopGuestMilitaryBounty.confirmWinningReturn(stock.sector, "host", "escaped", "B", "fleet");
            CoopGuestMilitaryBounty.reconcile(stock.sector, "host");
            assertEquals(Stage.BOUNTY, stock.mission.getCurrentStage());

            CoopEncounterRounds.seal(stock.save, "pursuit", "escaped", "B", "B", Set.of("B"), Set.of("fleet"));
            CoopEncounterRounds.confirmCasualties(stock.save, "pursuit", "B", "fleet", 12, Set.of("flag"));
            CoopGuestMilitaryBounty.recordWinningCasualty(stock.sector, "host", "pursuit", "C", "fleet");
            assertEquals("ACTIVE", stock.contract().state());
            CoopGuestMilitaryBounty.recordWinningCasualty(stock.sector, "host", "pursuit", "B", "fleet");
            CoopGuestMilitaryBounty.confirmWinningReturn(stock.sector, "host", "pursuit", "B", "fleet");
            CoopGuestMilitaryBounty.reconcile(stock.sector, "host");
            assertTrue(stock.transfers().pending("A").isEmpty());

            CoopEncounterRounds.settleCasualtyReturn(stock.save, "pursuit", "B", "fleet");
            CoopGuestMilitaryBounty.confirmWinningReturn(stock.sector, "host", "pursuit", "B", "fleet");
            // Reload the scalar journal while retaining the same native object graph.
            stock.reloadRecords();
            CoopGuestMilitaryBounty.reconcile(stock.sector, "host");
            assertEquals(Stage.COMPLETED, stock.mission.getCurrentStage());
            assertTrue(stock.mission.getResult().success);
            assertEquals(0f, stock.wallet.get());
            assertEquals("pursuit", stock.contract().round());

            var transfers = stock.transfers();
            assertEquals(2, transfers.pending("A").size());
            assertEquals(2, transfers.pending("B").size());
            assertTrue(transfers.pending("host").isEmpty());
            assertTrue(transfers.pending("C").isEmpty());
            for (String player : List.of("A", "B")) {
                var credit = transfers.pending(player).stream().filter(p -> "CREDITS".equals(p.kind())).findFirst().orElseThrow();
                assertEquals(9000, credit.quantity());
                transfers.acknowledge(player, credit.id(), "APPLIED");
            }
            CoopGuestMilitaryBounty.confirmWinningReturn(stock.sector, "host", "pursuit", "B", "fleet");
            CoopGuestMilitaryBounty.reconcile(stock.sector, "host");
            assertEquals(1, stock.transfers().pending("A").size());
            assertEquals(1, stock.transfers().pending("B").size());
        }
    }

    @Test
    void hostIncludedOnlyWhenItsOwnBattleIsInTheSealedRoster() throws Throwable {
        try (var stock = new Stock("CBDerelict")) {
            stock.accept();
            stock.round("host-round", "host", Set.of("host", "B"), Set.of("flag"));
            CoopGuestMilitaryBounty.recordWinningCasualty(stock.sector, "host", "host-round", "host", "fleet");
            CoopEncounterRounds.settleCasualtyReturn(stock.save, "host-round", "host", "fleet");
            CoopGuestMilitaryBounty.confirmWinningReturn(stock.sector, "host", "host-round", "host", "fleet");
            CoopGuestMilitaryBounty.reconcile(stock.sector, "host");
            assertEquals(0f, stock.wallet.get());
            assertEquals(2, stock.transfers().pending("A").size());
            assertEquals(2, stock.transfers().pending("B").size());
            assertEquals(2, stock.transfers().pending("host").size());
            assertTrue(stock.transfers().pending("C").isEmpty());
        }
    }

    @Test
    void lastPursuitPaysAfterTheNativeFleetPromotesAnotherFlagshipAndTheRoomReloads() throws Throwable {
        try (var stock = new Stock("CBDerelict")) {
            stock.accept();
            stock.round("opening", "B", Set.of("B", "C"), Set.of("escort"));
            CoopGuestMilitaryBounty.recordWinningCasualty(stock.sector, "host", "opening", "B", "fleet");
            assertEquals("ACTIVE", stock.contract().state());

            CoopEncounterRounds.seal(stock.save, "last-pursuit", "opening", "B", "B", Set.of("B"), Set.of("fleet"));
            stock.flagship = api(FleetMemberAPI.class, (name, args) -> name.equals("getId") ? "replacement" : null);
            CoopEncounterRounds.confirmCasualties(stock.save, "last-pursuit", "B", "fleet", 12, Set.of("flag"));
            CoopGuestMilitaryBounty.recordWinningCasualty(stock.sector, "host", "last-pursuit", "B", "fleet");
            assertEquals("VICTORY", stock.contract().state());
            assertTrue(stock.transfers().pending("A").isEmpty());

            stock.reloadRecords();
            CoopEncounterRounds.settleCasualtyReturn(stock.save, "last-pursuit", "B", "fleet");
            CoopGuestMilitaryBounty.confirmWinningReturn(stock.sector, "host", "last-pursuit", "B", "fleet");
            CoopGuestMilitaryBounty.reconcile(stock.sector, "host");
            assertEquals(Stage.COMPLETED, stock.mission.getCurrentStage());
            assertEquals("last-pursuit", stock.contract().round());
            for (String owner : List.of("A", "B")) {
                var credits = stock.transfers().pending(owner).stream().filter(effect -> effect.kind().equals("CREDITS"))
                        .findFirst().orElseThrow();
                var savedWallet = new HashMap<String, Object>();
                var balance = new MutableValue(0);
                var cargo = api(CargoAPI.class, (name, args) -> name.equals("getCredits") ? balance : null);
                var receiver = api(CampaignFleetAPI.class, (name, args) -> name.equals("getCargo") ? cargo : null);
                assertEquals("APPLIED", new CareerTransfers(savedWallet, owner).apply(owner, credits, receiver));
                assertEquals("APPLIED", new CareerTransfers(savedWallet, owner).apply(owner, credits, receiver));
                assertEquals(9000f, balance.get());
                stock.transfers().acknowledge(owner, credits.id(), "APPLIED");
            }
            stock.reloadRecords();
            CoopGuestMilitaryBounty.reconcile(stock.sector, "host");
            for (String owner : List.of("A", "B"))
                assertTrue(stock.transfers().pending(owner).stream().noneMatch(effect -> effect.kind().equals("CREDITS")));
            assertTrue(stock.transfers().pending("C").isEmpty());
            assertTrue(stock.transfers().pending("host").isEmpty());
            assertEquals(0f, stock.wallet.get());
        }
    }

    @Test
    void lateFlagshipLossCannotCompleteTheNativeContract() throws Throwable {
        try (var stock = new Stock("CBDerelict")) {
            stock.accept();
            stock.mission.setTimeLimit(Stage.FAILED, 10f, null);
            set(BaseHubMission.class, stock.mission, "elapsed", float.class, 11f);
            stock.round("expired", "B", Set.of("B"), Set.of("flag"));
            CoopGuestMilitaryBounty.recordWinningCasualty(stock.sector, "host", "expired", "B", "fleet");
            CoopEncounterRounds.settleCasualtyReturn(stock.save, "expired", "B", "fleet");
            CoopGuestMilitaryBounty.confirmWinningReturn(stock.sector, "host", "expired", "B", "fleet");
            CoopGuestMilitaryBounty.reconcile(stock.sector, "host");
            assertEquals(Stage.BOUNTY, stock.mission.getCurrentStage());
            assertTrue(stock.transfers().pending("A").isEmpty());
        }
    }

    @Test
    void aConfirmedKillBeforeTheDeadlineRemainsPayableWhileNativeRecoveryIsOpen() throws Throwable {
        try (var stock = new Stock("CBRemnantPlus")) {
            stock.accept();
            stock.mission.setTimeLimit(Stage.FAILED, 10f, null);
            var limit = CoopVanillaRemnantBounty.timeLimit(stock.mission);
            set(BaseHubMission.class, stock.mission, "elapsed", float.class, 10f);
            stock.round("on-deadline", "B", Set.of("A", "B"), Set.of("flag"));
            CoopGuestMilitaryBounty.recordWinningCasualty(stock.sector, "host", "on-deadline", "B", "fleet");
            assertEquals(Float.MAX_VALUE, limit.days);
            set(BaseHubMission.class, stock.mission, "elapsed", float.class, 11f);
            assertTrue(stock.transfers().pending("A").isEmpty());
            CoopEncounterRounds.settleCasualtyReturn(stock.save, "on-deadline", "B", "fleet");
            CoopGuestMilitaryBounty.confirmWinningReturn(stock.sector, "host", "on-deadline", "B", "fleet");
            CoopGuestMilitaryBounty.reconcile(stock.sector, "host");
            assertEquals(10f, limit.days);
            assertEquals(Stage.COMPLETED, stock.mission.getCurrentStage());
            assertEquals(2, stock.transfers().pending("A").size());
        }
    }

    @Test
    void nativeSoloGuestReportsOnlyItsOwnPermitAndCanResendReturnAfterLosingTheAck() throws Throwable {
        try (var stock = new Stock("CBRemnant")) {
            var host = new CoopSessionState();
            var guest = new CoopSessionState();
            host.startHost("Host");
            guest.startGuest("Guest");
            String hostId = host.localPlayerId();
            String guestId = guest.localPlayerId();
            host.hostAcceptGuest(new CoopPlayerInfo(guestId, "Guest"), 3);
            String session = host.hostAcceptHandshakeForPeer(guestId);
            host.peerRegistry().recordSeedLock(guestId, 1, "seed", "world");
            guest.guestAcceptLobby(host.provisionalLobbyId(), new CoopPlayerInfo(hostId, "Host"));
            guest.guestAcceptHandshake(session, "guest-lease");
            stock.accept(hostId, guestId);

            var hostWire = new Transport(CoopConnectionRole.HOST, hostId);
            var guestWire = new Transport(CoopConnectionRole.GUEST, guestId);
            var hostRewards = new CoopSharedRewardService(hostWire, host);
            var guestRewards = new CoopSharedRewardService(guestWire, guest);
            String permit = hostRewards.authorizeBattle("fleet", guestId, Set.of(guestId));
            var guestSave = new HashMap<String, Object>();
            var guestSector = api(SectorAPI.class,
                    (name, args) -> name.equals("getPersistentData") ? guestSave : null);
            Global.setSector(guestSector);
            guestRewards.handle(hostWire.take());
            String round = CoopBattleIdentity.createId(session, guestId, 42);
            guestRewards.witnessSoloMilitaryTarget(permit, round, "other", Set.of("flag"));
            assertTrue(guestWire.sent.isEmpty());
            guestRewards.witnessSoloMilitaryTarget(permit, round, "fleet", Set.of("flag"));
            var witnessed = guestWire.take();
            Global.setSector(stock.sector);
            hostRewards.handle(new CoopMessages.Message(witnessed.type(), witnessed.sessionId(), witnessed.seq(),
                    witnessed.sentAtMillis(), witnessed.payloadJson(), "observer"));
            assertEquals("ACTIVE", CoopGuestMilitaryBounty.contracts(stock.sector, guestId).get(0).state());
            hostRewards.handle(witnessed);
            assertEquals("VICTORY", CoopGuestMilitaryBounty.contracts(stock.sector, guestId).get(0).state());
            assertTrue(stock.transfers().pending(guestId).isEmpty());

            Global.setSector(guestSector);
            guestRewards.finishSoloMilitaryReturn(round, Set.of("fleet"));
            var returned = guestWire.take();
            Global.setSector(stock.sector);
            hostRewards.handle(returned);
            hostWire.take(); // drop the first ACK
            CoopGuestMilitaryBounty.reconcile(stock.sector, hostId);
            assertEquals(2, stock.transfers().pending(guestId).size());
            assertTrue(stock.transfers().pending(hostId).isEmpty());

            hostRewards = new CoopSharedRewardService(hostWire, host);
            guestRewards = new CoopSharedRewardService(guestWire, guest);
            Global.setSector(guestSector);
            guestRewards.finishSoloMilitaryReturn(round, Set.of("fleet"));
            Global.setSector(stock.sector);
            hostRewards.handle(guestWire.take());
            Global.setSector(guestSector);
            guestRewards.handle(hostWire.take());
            guestRewards.finishSoloMilitaryReturn(round, Set.of("fleet"));
            assertTrue(guestWire.sent.isEmpty());
            Global.setSector(stock.sector);
            assertEquals(2, stock.transfers().pending(guestId).size());
        }
    }

    private static final class Transport implements CoopMessageTransport {
        final List<CoopMessages.Message> sent = new ArrayList<>();
        private final CoopConnectionRole role;
        private final String actor;
        private long sequence;

        Transport(CoopConnectionRole role, String actor) {
            this.role = role;
            this.actor = actor;
        }

        CoopMessages.Message take() { return sent.remove(0); }
        @Override public CoopConnectionRole role() { return role; }
        @Override public boolean isConnected() { return true; }
        @Override public boolean isPeerConnected(String player) { return true; }
        @Override public int peerCapacity() { return 3; }
        @Override public long nextSeq() { return ++sequence; }
        @Override public void send(CoopMessages.Message message) {
            sent.add(new CoopMessages.Message(message.type(), message.sessionId(), message.seq(), message.sentAtMillis(),
                    message.payloadJson(), actor));
        }
        @Override public void sendTo(String player, CoopMessages.Message message) { send(message); }
        @Override public boolean sendToPeerIfConnected(String player, CoopMessages.Message message) { send(message); return true; }
        @Override public boolean sendDatagramToPeerIfConnected(String player, String payload) { return false; }
        @Override public void setOutboundDiscardListener(CoopOutboundDiscardListener listener) {}
    }

    @ParameterizedTest @ValueSource(ints={1,2,3,4,5})
    void resumableMilitaryReturnAndOriginalRecipients(int cut) throws Throwable {
        try(var stock=new Stock("CBRemnant")) {
            stock.accept();
            stock.round("owned","B",Set.of("B"),Set.of("flag"));
            CoopGuestMilitaryBounty.recordWinningCasualty(stock.sector,"host","owned","B","fleet");
            CoopEncounterRounds.settleCasualtyReturn(stock.save,"owned","B","fleet");
            CoopGuestMilitaryBounty.confirmWinningReturn(stock.sector,"host","owned","B","fleet");
            assertTrue(stock.transfers().pending("A").isEmpty());
            var entries=new java.util.LinkedHashMap<String,String>() {
                int index;
                @Override public String putIfAbsent(String id,String amount) {
                    String previous=super.putIfAbsent(id,amount);
                    if(previous==null && ++index==cut)throw new IllegalStateException("lost owner index");
                    return previous;
                }
            };
            stock.save.put("coop.career.effects.v1",entries);
            String id=stock.contract().id()+"."+CareerBoard.hash("B")+".xp";
            if(cut==5)entries.put(id,"conflict");
            CoopGuestMilitaryBounty.reconcile(stock.sector,"host");
            if(cut==5) {
                assertEquals(1,entries.size());
                assertEquals("conflict",entries.get(id));assertEquals("VICTORY",stock.contract().state());
                assertEquals(Stage.BOUNTY,stock.mission.getCurrentStage());return;
            }
            assertEquals(Stage.COMPLETED,stock.mission.getCurrentStage());assertEquals(cut,entries.size());
            assertEquals("VICTORY",stock.contract().state());
            for(int i=0;i<2;i++){stock.reloadRecords();CoopGuestMilitaryBounty.reconcile(stock.sector,"host");}
            var tx=stock.transfers();assertEquals("PAID",stock.contract().state());
            assertTrue(tx.pending("C").isEmpty());assertTrue(tx.pending("host").isEmpty());
            for(String actor:List.of("A","B")){
                var grants=tx.pending(actor);assertEquals(2,grants.size());
                var local=new HashMap<String,Object>();var credits=new MutableValue(20);long[] xp={5L};
                var cargo=api(CargoAPI.class,(m,a)->m.equals("getCredits")?credits:null);
                var fleetData=api(com.fs.starfarer.api.campaign.FleetDataAPI.class,(m,a)->null);
                var fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getCargo"->cargo;case "getFleetData"->fleetData;default->null;});
                var stats=api(com.fs.starfarer.api.characters.MutableCharacterStatsAPI.class,(m,a)->{
                    if(m.equals("getXP"))return xp[0];
                    if(m.equals("addXP"))xp[0]+=((Number)a[0]).longValue();
                    return null;
                });
                Global.setSector(api(SectorAPI.class,(m,a)->switch(m){
                    case "getPlayerFleet"->fleet;case "getPersistentData"->local;case "getPlayerStats"->stats;default->null;}));
                for(var effect:grants) {
                    for(int n=0;n<2;n++)assertEquals("APPLIED",new CareerTransfers(local,"campaign").apply(actor,effect,fleet));
                    tx.acknowledge(actor,effect.id(),"APPLIED");
                }
                assertEquals(9020f,credits.get());assertEquals(1505L,xp[0]);
                assertTrue(tx.pending(actor).isEmpty());Global.setSector(stock.sector);
            }
            stock.reloadRecords();CoopGuestMilitaryBounty.reconcile(stock.sector,"host");
            assertTrue(stock.transfers().pending("B").isEmpty());assertTrue(stock.transfers().pending("A").isEmpty());
            System.out.println("SPECIAL PAY cut="+cut+" A=9000+1500xp B=9000+1500xp C=0 host=0 repeats=0");
        }
    }

    private static final class Stock implements AutoCloseable {
        final Map<String, Object> save = new HashMap<>();
        final MemoryAPI giverMemory = ApiProxies.memory(new HashMap<>());
        final MemoryAPI fleetMemory = ApiProxies.memory(new HashMap<>());
        final MemoryAPI sectorMemory = ApiProxies.memory(new HashMap<>());
        final MutableValue wallet = new MutableValue(0);
        final List<Object> listeners = new ArrayList<>();
        final List<Object> entries = new ArrayList<>();
        final String id = UUID.randomUUID().toString();
        final FactoryAPI priorFactory = Global.getFactory();
        final SectorAPI priorSector = Global.getSector();
        final com.fs.starfarer.api.SettingsAPI priorSettings = Global.getSettings();
        final MilitaryCustomBounty mission;
        final SectorAPI sector;
        final MarketAPI market;
        final PersonAPI captain;
        final CampaignFleetAPI fleet;
        FleetMemberAPI flagship;
        final com.fs.starfarer.api.campaign.StarSystemAPI location;

        Stock(String type) throws Throwable {
            Global.setSettings(ApiProxies.whiteSettings());
            var cargo = api(CargoAPI.class, (name, args) -> switch (name) {
                case "getCredits" -> wallet;
                case "getStacksCopy" -> List.of();
                default -> null;
            });
            Global.setFactory(api(FactoryAPI.class, (name, args) -> name.equals("createCargo") ? cargo : null));
            mission = new MilitaryCustomBounty();
            mission.setMissionId("mcb");
            var faction = api(FactionAPI.class, (name, args) -> name.equals("getId") ? "hegemony" : null);
            market = api(MarketAPI.class, (name, args) -> name.equals("getId") ? "market" : null);
            var giver = api(PersonAPI.class, (name, args) -> switch (name) {
                case "getMemory", "getMemoryWithoutUpdate" -> giverMemory;
                case "getId" -> "giver";
                case "getFaction" -> faction;
                case "getMarket" -> market;
                case "getName" -> new FullName("Patrol", "Officer", FullName.Gender.MALE);
                case "getGender" -> FullName.Gender.MALE;
                default -> null;
            });
            captain = api(PersonAPI.class, (name, args) -> null);
            flagship = api(FleetMemberAPI.class, (name, args) -> switch (name) {
                case "getId" -> "flag";
                case "getCaptain" -> captain;
                default -> null;
            });
            location = api(com.fs.starfarer.api.campaign.StarSystemAPI.class, (name, args) -> null);
            fleet = api(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId" -> "fleet";
                case "getCommander" -> captain;
                case "getFlagship" -> flagship;
                case "getFaction" -> faction;
                case "getEventListeners" -> listeners;
                case "addEventListener" -> { listeners.add(args[0]); yield null; }
                case "getMemoryWithoutUpdate", "getMemory" -> fleetMemory;
                case "getContainingLocation" -> location;
                default -> null;
            });
            var player = api(CampaignFleetAPI.class, (name, args) -> name.equals("getCargo") ? cargo : null);
            var clock = api(CampaignClockAPI.class, (name, args) -> name.equals("getTimestamp") ? 10L : null);
            var intel = api(IntelManagerAPI.class, (name, args) -> switch (name) {
                case "hasIntel" -> entries.contains(args[0]);
                case "addIntel" -> { entries.add(args[0]); yield null; }
                default -> null;
            });
            sector = api(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> save;
                case "getMemory", "getMemoryWithoutUpdate" -> sectorMemory;
                case "getPlayerFleet" -> player;
                case "getClock" -> clock;
                case "getEntityById" -> "fleet".equals(args[0]) ? fleet : null;
                case "getIntelManager" -> intel;
                default -> null;
            });
            Global.setSector(sector);
            mission.setPersonOverride(giver);
            mission.setStartingStage(Stage.BOUNTY);
            mission.setSuccessStage(Stage.COMPLETED);
            mission.setFailureStage(Stage.FAILED);
            mission.connectWithMemoryFlag(Stage.BOUNTY, Stage.COMPLETED, giver, "$mcb_completed");
            mission.setXPReward(1500);
            mission.setRepPenaltyPerson(0f);
            mission.setRepPenaltyFaction(0f);
            giverMemory.set("$mcb_ref", mission);
            var descriptor = new CustomBountyCreator.CustomBountyData();
            descriptor.fleet = fleet;
            descriptor.system = location;
            descriptor.baseReward = 9000;
            descriptor.repPerson = 0f;
            descriptor.repFaction = 0f;
            CustomBountyCreator creator = switch (type) {
                case "CBRemnant" -> new CBRemnant();
                case "CBRemnantPlus" -> new CBRemnantPlus();
                case "CBDerelict" -> new CBDerelict();
                default -> throw new AssertionError(type);
            };
            set(BaseCustomBounty.class, mission, "creatorLow", CustomBountyCreator.class, creator);
            for (String field : List.of("dataLow", "dataNormal", "dataHigh"))
                set(BaseCustomBounty.class, mission, field, CustomBountyCreator.CustomBountyData.class, descriptor);
        }

        void accept() {
            accept("host", "A");
        }

        void accept(String host, String owner) {
            var quote = CoopVanillaRemnantBounty.quote(mission, DifficultyChoice.LOW);
            assertNotNull(quote);
            var selection = new Memory();
            selection.set("$mcb_difficulty", "LOW");
            mission.accept(null, Map.of(MemKeys.LOCAL, selection));
            assertTrue(CoopGuestMilitaryBounty.register(sector, id, host, owner, mission, quote));
        }

        void round(String id, String leader, Set<String> players, Set<String> casualties) {
            CoopEncounterRounds.seal(save, id, "", leader, leader, players, Set.of("fleet"));
            CoopEncounterRounds.confirmCasualties(save, id, leader, "fleet", 11L, casualties);
        }

        CoopGuestMilitaryBounty.Contract contract() { return CoopGuestMilitaryBounty.contracts(sector, "A").get(0); }
        CareerTransfers transfers() { return new CareerTransfers(save, "campaign"); }

        void reloadRecords() {
            for (var entry : List.copyOf(save.entrySet())) {
                if (entry.getValue() instanceof Map<?, ?> original) entry.setValue(new HashMap<>(original));
            }
        }

        @Override public void close() {
            Global.setSettings(priorSettings);
            Global.setFactory(priorFactory);
            Global.setSector(priorSector);
        }
    }

    private static void set(Class<?> owner, Object instance, String field, Class<?> type, Object value) throws Throwable {
        MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).findSetter(owner, field, type).invoke(instance, value);
    }
}
