package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.ids.*;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopSharedDebris;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.*;
import coop.save.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.career.DebrisTcpHarness.channel;
import static coop.career.DebrisHostJournalTest.with;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class DebrisFirstVisitTest {
    final DebrisFleetBindingTest setup=new DebrisFleetBindingTest();
    final DebrisNativeTcpTest t=setup.t;
    final DebrisHostJournalTest f=t.f;
    final Map<String,SectorEntityToken> nativeTargets=new HashMap<>();
    final Map<String,List<String>> lines=new HashMap<>();
    final Map<String,InteractionDialogAPI> dialogs=new HashMap<>();
    @BeforeEach void open() throws Exception {
        setup.open();
        for (String k:List.of("coop.career.debrisOperations.v1","coop.career.debrisNativeResults.v1",
                "coop.career.debrisJournalPins.v1",DebrisHostRecovery.BRANCH))
            f.host.remove(k);
        f.host.keySet().removeIf(k->k.startsWith("coop.guestSnapshots"));
        CoopGuestSnapshotStore.clear();
        assertNull(CoopGuestSnapshotStore.lastComplete(f.host,"A"));
        assertNull(CoopGuestSnapshotStore.lastComplete(f.host,"B"));
    }
    @AfterEach void close() throws Exception { setup.close(); }
    DebrisFleetBindingTest.Endpoint endpoint(MissionTcpRoom312.End e) { return e.id().equals("A")?setup.a:setup.b; }
    MissionTcpRoom312.End connect(int seats) throws Exception {
        var a=t.connect(seats);
        for (var end:t.room.ends.subList(1,seats)) {
            var src=endpoint(end);
            var ui=proxy(CampaignUIAPI.class,(name,args)->"getCurrentInteractionDialog".equals(name)?dialogs.get(end.id()):null);
            var sector=with(SectorAPI.class,src.sector,Map.of("getCampaignUI",ui,"getScripts",List.of()));
            t.worlds.put(end,sector);
            Global.setSector(sector);
            channel(end).accepted(null);
            assertTrue(CoopCareerIntel.attach(sector,channel(end))!=null);
        }
        return a;
    }
    @Test void v304UseApplicantBonusOnlyAndKeepOtherFactors() {
        var s=new com.fs.starfarer.api.combat.MutableStat(1f);
        s.modifyPercentAlways("0",10f,"Salvaging skill");
        assertThrows(IllegalStateException.class,()->NativeDebrisRoll.forApplicant(s,.49f,.54f));
        s.modifyPercentAlways("1",49f,"Fleetwide salvaging capability");
        assertEquals(1.64f,NativeDebrisRoll.forApplicant(s,.49f,.54f),.001f);
        assertEquals(1.59f,NativeDebrisRoll.forApplicant(s,.54f,.49f),.001f);
        s.modifyPercentAlways("2",49f,"Fleetwide salvaging capability");
        assertThrows(IllegalStateException.class,()->NativeDebrisRoll.forApplicant(s,.49f,.54f));
    }
    @Test void localXpAndDepletedExplainBeforeAnyHostRequest() throws Exception {
        var a=connect(3);
        var field=endpoint(a).map.field;
        field.getParams().baseSalvageXP=2;
        assertTrue(click(a,"salSalvage").contains("经验"));
        field.getParams().baseSalvageXP=0;
        field.setScavenged(true);
        assertTrue(click(a,"salSalvage").contains("耗尽"));
        assertTrue(frames(t.room.host,DebrisFirstVisit.ASK).isEmpty());
        assertEquals(1000f,f.a.hold.resources());
    }
    @Test void disabledNativeTrapReplicatesBeforeTheFirstVisit() throws Exception {
        var a=connect(2);
        for(var f1:List.of(f.world.field,setup.a.map.field)) {
            var trap=new com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.TransmitterTrapSpecial.TransmitterTrapSpecialData();
            trap.prob=0f;trap.nearbyFleetFaction="remnant";trap.useAllFleetsInRange=true;
            trap.minRange=2500;trap.maxRange=5000;
            trap.params=new com.fs.starfarer.api.impl.campaign.fleets.FleetParamsV3();
            trap.params.combatPts=40;trap.params.factionId="remnant";trap.params.fleetType="patrolSmall";
            f1.getEntity().getMemoryWithoutUpdate().set(MemFlags.SALVAGE_SPECIAL_DATA,trap);
        }
        assertTrue(click(a,"coopDebrisTransmitter").contains("发射器"));
        t.waitFor(()->!frames(a,DebrisTransmitter.DONE).isEmpty());
        assertFalse(f.world.field.getEntity().getMemoryWithoutUpdate().contains(MemFlags.SALVAGE_SPECIAL_DATA));
        assertFalse(setup.a.map.field.getEntity().getMemoryWithoutUpdate().contains(MemFlags.SALVAGE_SPECIAL_DATA));
        assertEquals("OFFERED",request(a).get("state"));
        assertEquals(1000f,f.a.hold.resources());
    }
    String click(MissionTcpRoom312.End end,String option) throws Exception {
        var sector=t.worlds.get(end);
        Global.setSector(sector);
        SectorEntityToken target;
        if (nativeTargets.containsKey(end.id())) target=nativeTargets.get(end.id());
        else {
            var field=endpoint(end).map.field;
            var mem=field.getEntity().getMemoryWithoutUpdate();
            mem.set(MemFlags.SALVAGE_DEBRIS_FIELD,field);
            target=proxy(SectorEntityToken.class,(name,args)->switch(name) {
                case "getCustomEntityType" -> Entities.DEBRIS_FIELD_SHARED;
                case "getMemoryWithoutUpdate","getMemory" -> mem;
                default -> null;
            });
        }
        var menu=proxy(OptionPanelAPI.class,(name,args)->null);
        List<String> output=lines.computeIfAbsent(end.id(),unused->new ArrayList<>());
        var text=proxy(TextPanelAPI.class,(name,args)-> {
            if ("addPara".equals(name)) output.add((String)args[0]);
            return null;
        });
        var dialog=dialogs.computeIfAbsent(end.id(),unused->proxy(InteractionDialogAPI.class,(name,args)->switch(name) {
            case "getInteractionTarget" -> target;
            case "getOptionPanel" -> menu;
            case "getTextPanel" -> text;
            default -> null;
        }));
        channel(end).accepted(null);
        assertNotNull(CoopCareerIntel.attach(sector,channel(end)));
        if ("coopDebrisTransmitter".equals(option)) {
            var event=new com.fs.starfarer.api.impl.campaign.rulecmd.CoopDebrisTransmitter();
            var n=output.size();
            assertFalse(event.execute("coopSharedDebrisSalvage",dialog,Misc.tokenize("run"),Map.of()));
            assertTrue(event.execute("coopDebrisTransmitter33",dialog,Misc.tokenize("matches"),Map.of()));
            assertEquals(n,output.size());
            assertTrue(event.execute("coopDebrisTransmitter33",dialog,Misc.tokenize("run"),Map.of()));
            return String.join(" ",output.subList(n,output.size()));
        }
        var cmd=new CoopSharedDebris();
        var n=output.size();
        assertTrue(cmd.execute("coopSharedDebrisSalvage",dialog,Misc.tokenize("matches "+option),Map.of()));
        assertEquals(n,output.size());
        assertTrue(cmd.execute("coopSharedDebrisSalvage",dialog,Misc.tokenize("run "+option),Map.of()));
        return String.join(" ",output.subList(n,output.size()));
    }
    List<Map<String,Object>> frames(MissionTcpRoom312.End end,String kind) {
        return end.net.received.stream().filter(m->m.type()==CoopMessages.Type.CAREER)
                .map(m->CoopJson.parseObject(m.payloadJson())).filter(r->kind.equals(r.get("kind"))).toList();
    }
    Map<String,Object> request(MissionTcpRoom312.End end) throws Exception {
        int n=frames(end,DebrisFirstVisit.REPLY).size();
        String msg=click(end,"salSalvage");
        assertTrue(msg.contains("正在向房主登记"),msg);
        t.waitFor(()->frames(end,DebrisFirstVisit.REPLY).size()>n);
        return frames(end,DebrisFirstVisit.REPLY).get(n);
    }
    Map<String,Object> visit(String owner) {
        String raw=CareerBoard.table(f.host,DebrisFirstVisit.TABLE).get(owner);
        assertNotNull(raw);
        return CoopDebrisFence.checked(raw);
    }
    @ParameterizedTest @ValueSource(ints={2,3})
    void stockSalvageClickShipsCompleteLiveImageAndCreatesExclusiveUnchargedOffer(int seats) throws Exception {
        var a=connect(seats);
        var answer=request(a);
        var shot=CoopGuestSnapshotStore.lastComplete(f.host,"A");
        assertNotNull(shot,"H missing current complete archive");
        assertEquals("OFFERED",answer.get("state"),lines.toString());
        var row=visit("A");
        assertEquals("A",row.get("owner"));
        assertEquals(answer.get("id"),row.get("id"));
        assertEquals("NOT_STARTED",row.get("native"));
        assertEquals(CoopDebrisArchive.fingerprint(shot),row.get("before"));
        assertEquals(a.session.sessionId(),shot.getSessionId());
        assertEquals(new CoopDebrisArchive.Materials(500,500),CoopDebrisArchive.materials(shot));
        assertTrue(lines.get("A").stream().anyMatch(x->x.contains("房主已登记")));
        var sent=frames(t.room.host,DebrisFirstVisit.ASK).get(0);
        assertEquals(Set.of("kind","lease","nonce","image","location","field","effects"),sent.keySet());
        assertNotEquals(sent.get("nonce"),row.get("id"));
        assertTrue(t.room.host.net.received.stream().anyMatch(m->m.type()==CoopMessages.Type.GUEST_SNAPSHOT));
        assertFalse(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
        assertTrue(CoopDebrisFence.busy(f.host,"A"));
        assertFalse(f.world.field.isScavenged());
        assertEquals(Map.of("crew",12f),setup.a.simulation.goods);
        assertEquals(1000f,f.a.hold.resources());
        if (seats==3) {
            var b=t.room.ends.get(2);
            assertTrue(frames(b,DebrisFirstVisit.REPLY).isEmpty());
            assertEquals("REFUSED",request(b).get("state"));
            assertNotEquals(row.get("id"),visit("B").get("id"));
            assertEquals(row,visit("A"));
        }
        assertEquals(Set.of(row.get("id")),CareerBoard.table(f.host,"debrisOperations").keySet());
        System.out.println("B16 FIRST seats="+seats+" id="+row.get("id")+" digest="+row.get("before")+
                " state="+row.get("state")+" crew=500 machinery=500 mirrorCrew=12 debit=0");
    }
    @ParameterizedTest @ValueSource(ints={0,1,2,3,4,5})
    void cannotUseStaleOrForeignOrUnsupportedHostInputs(int fault) throws Exception {
        var a=connect(3);
        switch(fault) {
            case 0 -> setup.a.ids.clear();
            case 1 -> CoopGuestMirrorHandle.clearIfSame("A",setup.a.mirror);
            case 2 -> f.world.field.getParams().baseSalvageXP=2;
            case 3 -> f.world.field.setScavenged(true);
            case 4 -> setup.a.overrides.put(Stats.NON_COMBAT_CREW_LOSS_MULT,.5f);
            case 5 -> CareerBoard.table(f.host,"sharedDebris").put(f.ticket.site(),"{}");
        }
        assertEquals("REFUSED",request(a).get("state"));
        assertTrue(CareerBoard.table(f.host,DebrisFirstVisit.TABLE).isEmpty());
        assertTrue(CareerBoard.table(f.host,"debrisOperations").isEmpty());
        assertFalse(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
        assertEquals(1000f,f.a.hold.resources());
    }

    @ParameterizedTest @ValueSource(ints={0,1,2,3})
    void newAdmissionNeedsOwnRecentSnapshotNotAnOldOrAmendedCareerRequest(int fault) throws Exception {
        var a=connect(3);
        request(a);
        var original=visit("A");
        var sent=new LinkedHashMap<>(frames(t.room.host,DebrisFirstVisit.ASK).get(0));
        var e=fault==1?t.room.ends.get(2):a;
        if (fault==1) sent.put("lease",e.session.sessionId()+"|"+e.session.peerSessionId());
        if (fault==2) sent.put("crew",9999);
        if (fault==3) sent.put("nonce",UUID.randomUUID().toString());
        int before=frames(e,DebrisFirstVisit.REPLY).size();
        assertTrue(e.net.sendToPeerIfConnected(t.room.host.id(),CoopMessages.career(e.session.sessionId(),
                e.net.nextSeq(),t.room.now.get(),coop.compat.CoopNexCommandLedger.json(sent))));
        t.waitFor(()->frames(e,DebrisFirstVisit.REPLY).size()>before);
        assertEquals("REFUSED",frames(e,DebrisFirstVisit.REPLY).get(before).get("state"));
        assertEquals(original,visit("A"));
        assertFalse(CareerBoard.table(f.host,DebrisFirstVisit.TABLE).containsKey("B"));
        assertEquals(Set.of(original.get("id")),CareerBoard.table(f.host,"debrisOperations").keySet());
        assertTrue(f.proofs().isEmpty());
    }
}
