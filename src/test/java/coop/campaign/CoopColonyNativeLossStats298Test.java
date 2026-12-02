package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.listeners.PlayerColonizationListener;
import coop.colony.CoopColonySync;
import coop.net.CoopMessages;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.campaign.ColonyRecoveryFixtures298.*;
import static org.junit.jupiter.api.Assertions.*;

/** ANALYSIS-ONLY actual Replicator/listener/statistics follow-up; not compiled or run.
 * Reuses the exact Room/End/Market engine API boundary used by modern-colony-fixtures' listener
 * regressions. Native founding/loss observations are supplied as fixture inputs. This does not
 * claim DecivTracker, actual sockets/Pump, four graphical clients or native building timers ran. */
class CoopColonyNativeLossStats298Test {
    static final String PLANET="planet_eos";
    SettingsAPI oldSettings;SectorAPI oldSector;
    @BeforeEach void before(){oldSettings=Global.getSettings();oldSector=Global.getSector();Global.setSettings(ApiProxies.whiteSettings());}
    @AfterEach void after(){Global.setSector(oldSector);Global.setSettings(oldSettings);}

    static Room room(){
        var r=new Room(4);for(var end:r.ends){end.world.add(PLANET);end.use();CoopSeedSync.storeCampaignId("campaign298");}return r;
    }
    static Market market(End end){return end.world.planets.get(PLANET);}
    static PlayerColonizationListener listener(End end){
        return end.world.listeners.stream().filter(PlayerColonizationListener.class::isInstance).map(PlayerColonizationListener.class::cast).findFirst().orElseThrow();
    }
    static void nativeFounded(End end,String name){
        end.use();var m=market(end);m.nativeFounded(name);m.addIndustry("population");m.queue.getItems().clear();m.queue.addToEnd("spaceport",50_000);
    }
    static void nativeVacant(End end){
        end.use();var m=market(end);m.owned=false;m.inEconomy=false;m.conditionOnly=true;m.size=1;m.industries.clear();m.industryData.clear();m.queue.getItems().clear();
    }
    static void captureFounded(End end,String name){nativeFounded(end,name);listener(end).reportPlayerColonizedPlanet(market(end).planet);end.tick();}
    static String action(CoopMessages.Message m){return CoopMessages.payload(m).optionalString("colonyRecovery","");}
    static CoopMessages.Message latestState(End host,End target,CoopMessages.Type type){
        return host.net.wire.stream().filter(w->w.to().equals(target.id())&&w.message().type()==type&&action(w.message()).equals("STATE"))
                .map(Wire::message).reduce((a,b)->b).orElseThrow();
    }
    static void deliver(End target,CoopMessages.Message m){target.use();assertTrue(target.replicator.handle(m));}
    static final class Stats implements CoopCampaignReplicator.StatsSink {
        final List<String> founded=new ArrayList<>();
        public void onTrade(String player,String market,long credits){}public void onMissionClaimed(String player){}public void onSalvageConsumed(){}
        public void onColonyFounded(String player){founded.add(player);}
    }

    @Test void hostNativeLossMustAdvanceTheActualLedgerSoTheNextRealHostListenerCaptureIsNotSwallowed(){
        try(var r=room()){
            var h=r.host;var peer=r.ends.get(3);var stats=new Stats();h.replicator.setStatsSink(stats);h.register();h.tick();
            captureFounded(h,"H第一次真实原生殖民");assertEquals(List.of(h.id()),stats.founded);assertEquals(CoopColonySync.Kind.FOUNDED,h.replicator.colonyLedger().latestKind(PLANET));
            assertEquals(1,CoopMessages.payload(latestState(h,peer,CoopMessages.Type.COLONY_FOUNDED)).optionalLong("revision",0));
            nativeVacant(h); // No listener/onLocal: H only discovers the native loss during rejoin.
            h.replicator.rearmSessionBaselines();h.tick();var tombstone=latestState(h,peer,CoopMessages.Type.COLONY_ABANDONED);
            assertEquals(2,CoopMessages.payload(tombstone).optionalLong("revision",0));assertEquals(CoopColonySync.Kind.ABANDONED,h.replicator.colonyLedger().latestKind(PLANET),"the native-loss commit must update the actual diagnostic/dedup ledger");
            assertEquals(List.of(h.id()),stats.founded,"discovering native loss is not another founding statistic");
            captureFounded(h,"H之后再次真实原生殖民");var refounded=latestState(h,peer,CoopMessages.Type.COLONY_FOUNDED);
            assertEquals(3,CoopMessages.payload(refounded).optionalLong("revision",0));assertEquals("H之后再次真实原生殖民",CoopColonySync.decode(CoopMessages.payload(refounded).requiredString("colony")).name());
            assertEquals(CoopColonySync.Kind.FOUNDED,h.replicator.colonyLedger().latestKind(PLANET));assertEquals(List.of(h.id(),h.id()),stats.founded,"a new real listener action must reach recovery and count exactly once");
            h.tick();assertEquals(2,stats.founded.size());
        }
    }

    @Test void aRealGuestLiveAfterHostNativeLossCountsOnTheHostBeforeItsDiagnosticCommitHook(){
        try(var r=room()){
            var h=r.host;var g=r.ends.get(3);var hostStats=new Stats();var guestStats=new Stats();h.replicator.setStatsSink(hostStats);g.replicator.setStatsSink(guestStats);
            h.register();g.register();h.tick();g.tick();captureFounded(h,"H原先真实殖民");deliver(g,latestState(h,g,CoopMessages.Type.COLONY_FOUNDED));
            assertEquals(List.of(h.id()),hostStats.founded);assertEquals(CoopColonySync.Kind.FOUNDED,h.replicator.colonyLedger().latestKind(PLANET));
            nativeVacant(h);h.replicator.rearmSessionBaselines();h.tick();var tombstone=latestState(h,g,CoopMessages.Type.COLONY_ABANDONED);
            assertEquals(CoopColonySync.Kind.ABANDONED,h.replicator.colonyLedger().latestKind(PLANET));
            // Supply an already-observed native vacant G, so the actual receiving adapter can record
            // the H tombstone without fabricating a second DecivTracker algorithm in this stat test.
            // The independent modern oscillation regression exercises real remote native teardown.
            nativeVacant(g);deliver(g,tombstone);assertEquals(CoopColonySync.Kind.ABANDONED,g.replicator.colonyLedger().latestKind(PLANET));
            captureFounded(g,"G之后重新原生殖民");assertEquals(List.of(g.id()),guestStats.founded);
            var live=g.net.wire.stream().map(Wire::message).filter(m->m.type()==CoopMessages.Type.COLONY_FOUNDED&&action(m).equals("LIVE")).reduce((a,b)->b).orElseThrow();
            assertEquals(CoopMessages.payload(tombstone).optionalLong("revision",0),CoopMessages.payload(live).optionalLong("baseRevision",-1));
            deliver(h,live);assertEquals(List.of(h.id(),g.id()),hostStats.founded,"remote LIVE must tally before an H diagnostic stateCommitted marks its event applied");
            assertTrue(market(h).owned);assertEquals("G之后重新原生殖民",market(h).name);assertEquals(CoopColonySync.Kind.FOUNDED,h.replicator.colonyLedger().latestKind(PLANET));
            var confirmed=latestState(h,g,CoopMessages.Type.COLONY_FOUNDED);assertEquals(3,CoopMessages.payload(confirmed).optionalLong("revision",0));deliver(g,confirmed);
            deliver(h,live);deliver(g,confirmed);h.tick();g.tick();assertEquals(List.of(h.id(),g.id()),hostStats.founded);assertEquals(List.of(g.id()),guestStats.founded);
        }
    }

    @Test void aRepeatedBaselineEventIdStillObservesTheNewAuthorityKindOnEveryRoomLedger(){
        try(var r=room()){
            var h=r.host;var peer=r.ends.get(3);var stats=new Stats();h.replicator.setStatsSink(stats);nativeFounded(h,"首次入场前已存在的H殖民");
            for(var end:r.ends){end.register();end.tick();}r.settle();
            var first=latestState(h,peer,CoopMessages.Type.COLONY_FOUNDED);String firstId=CoopColonySync.decode(CoopMessages.payload(first).requiredString("colony")).eventId();
            for(var end:r.ends)assertEquals(CoopColonySync.Kind.FOUNDED,end.replicator.colonyLedger().latestKind(PLANET));
            nativeVacant(h);h.replicator.rearmSessionBaselines();h.tick();
            // Each G has already observed native absence. Real receiving adapter/ledger commit is
            // still used; this follow-up targets baseline identity, not the independent native teardown.
            for(var end:r.ends)if(end!=h)nativeVacant(end);r.settle();
            for(var end:r.ends)assertEquals(CoopColonySync.Kind.ABANDONED,end.replicator.colonyLedger().latestKind(PLANET));
            nativeFounded(h,"H离线重建后复用同基线事件ID");h.replicator.rearmSessionBaselines();h.tick();r.settle();
            var rebuilt=latestState(h,peer,CoopMessages.Type.COLONY_FOUNDED);var event=CoopColonySync.decode(CoopMessages.payload(rebuilt).requiredString("colony"));
            assertEquals(firstId,event.eventId(),"the native baseline capture really reuses its per-planet event id");assertEquals(3,CoopMessages.payload(rebuilt).optionalLong("revision",0));
            for(var end:r.ends){assertTrue(market(end).owned);assertEquals("H离线重建后复用同基线事件ID",market(end).name);assertEquals(CoopColonySync.Kind.FOUNDED,end.replicator.colonyLedger().latestKind(PLANET),"authoritative observation must update latest kind even when its diagnostic event id was already recorded");}
            assertTrue(stats.founded.isEmpty(),"baseline/loss/baseline observations do not become new founding statistics");
        }
    }
    @Test void reloadingOneGuestMayRestartItsNativeCounterWithoutLosingTheNextNewColonyStatistic(){
        try(var r=room()){
            var h=r.host;var g=r.ends.get(3);var stats=new Stats();h.replicator.setStatsSink(stats);
            h.register();g.register();h.tick();g.tick();captureFounded(g,"重载前的第一处殖民");
            var first=g.net.wire.stream().map(Wire::message).filter(m->action(m).equals("LIVE")).reduce((a,b)->b).orElseThrow();
            deliver(h,first);deliver(g,latestState(h,g,CoopMessages.Type.COLONY_FOUNDED));
            assertEquals(List.of(g.id()),stats.founded);
            g.use();g.replicator.dispose(g.world.sector);g.replicator.registerOn(g.world.sector);
            var second=g.world.add("planet_second");h.world.add("planet_second");
            g.use();second.nativeFounded("重载后的第二处殖民");second.addIndustry("population");
            listener(g).reportPlayerColonizedPlanet(second.planet);g.tick();
            var next=g.net.wire.stream().map(Wire::message).filter(m->action(m).equals("LIVE")).reduce((a,b)->b).orElseThrow();
            assertEquals(CoopColonySync.decode(CoopMessages.payload(first).requiredString("colony")).eventId(),CoopColonySync.decode(CoopMessages.payload(next).requiredString("colony")).eventId(),"the actual native listener counter restarts after reload");
            deliver(h,next);deliver(h,next);h.tick();
            assertTrue(h.world.planets.get("planet_second").owned);assertTrue(market(h).owned);
            assertEquals(List.of(g.id(),g.id()),stats.founded,"a new durable LIVE operation counts once even if a guest's old session-local event id is reused");
        }
    }

}
