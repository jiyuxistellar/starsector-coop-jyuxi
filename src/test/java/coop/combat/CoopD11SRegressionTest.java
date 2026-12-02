package coop.combat;

import com.fs.starfarer.api.combat.*;
import coop.net.CoopMessages;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import java.net.URLClassLoader;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;

class CoopD11SRegressionTest {
    @Test void assemblerCompletesUnderGameStreamRestrictions() throws Exception {
        var location=CoopCombatAuthorityFrameAssembler.class.getProtectionDomain().getCodeSource().getLocation();
        try(var loader=new URLClassLoader(new java.net.URL[]{location},getClass().getClassLoader()) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.equals("java.io.ByteArrayOutputStream")) throw new SecurityException("game sandbox");
                if((name.startsWith("coop.combat.CoopCombatAuthorityFrameAssembler") || name.startsWith("coop.combat.CoopCombatAuthorityFrameTransfer"))) {
                    Class<?> result=findLoadedClass(name); if(result==null)result=findClass(name);
                    if(resolve)resolveClass(result); return result;
                }
                return super.loadClass(name,resolve);
            }
        }) {
            Class<?> type=loader.loadClass(CoopCombatAuthorityFrameAssembler.class.getName());
            var assembler=type.getConstructor(String.class,String.class,String.class).newInstance("s","b","host");
            var accept=type.getMethod("accept",String.class,String.class,int.class,long.class,long.class);
            var frame=CoopCombatEngineReplicaTest.frame();
            var packets=new ArrayList<>(CoopCombatAuthorityFrameTransfer.encodeDatagrams(frame,"s","host",1000));
            Collections.reverse(packets);
            Optional<?> result=Optional.empty();
            for (String packet:packets) {
                var section=CoopMessages.parseDatagram(packet).sections().get(0);
                result=(Optional<?>)accept.invoke(assembler,"host",section.body(),section.chunk(),section.epoch(),1001L);
            }
            assertEquals(frame,result.orElseThrow());
        }
    }
    @Test void pendingSceneNeverHidesTheOnlyPlayerShip() {
        var f=new CoopCombatEngineReplicaTest.Fixture();f.ships.add(f.ship);
        var replica=new CoopCombatEngineReplica(f.engine,"guest",r->{});
        replica.advance(0);assertEquals(1f,f.alpha);assertNull(f.currentAi);
        replica.cleanup();assertSame(f.ai,f.currentAi);
    }
    @Test void inputCursorRoundTripsAndV2StillDecodesWithoutCursor() {
        var old=new CoopCombatInputCommand("s","b","guest",1,1,"e",0,0,0,1,-1,false,false,"");
        var aimed=old.withAim(new Vector2f(421,-67));
        assertEquals(aimed,CoopCombatInputCommand.decodeBody(aimed.encodeBody()));
        var fields=old.encodeBody().split("\\|",-1);fields[1]="2";
        var v2=CoopCombatInputCommand.decodeBody(String.join("|",Arrays.copyOf(fields,17)));
        assertFalse(v2.hasAim());assertEquals(old,v2);
        assertSame(old,old.withAim(new Vector2f(Float.NaN,1)));
    }
    @Test void hostFireUsesGuestAimAndNeverPassesNullPoint() {
        List<Vector2f> points=new ArrayList<>();
        ShipAPI ship=api(ShipAPI.class,(m,a)->switch(m) {
            case "isAlive"->true; case "getLocation"->new Vector2f();
            case "giveCommand"->{points.add((Vector2f)a[1]);yield null;}default->null;
        });
        var adapter=new CoopCombatPilotShipAI(ship,null);
        var command=new CoopCombatInputCommand("s","b","guest",1,1,"e",0,0,0,1,-1,false,false,"");
        adapter.setInput(command.withAim(new Vector2f(30,40)));adapter.advance(.1f);
        assertEquals(new Vector2f(30,40),points.get(0));points.clear();
        adapter.setInput(command);adapter.advance(.1f);
        assertNotNull(points.get(0));assertEquals(1000f,points.get(0).x);
    }
    @Test void spawnAvoidsLargeHullAndRejectsTooSmallArena() {
        ShipAPI obstacle=api(ShipAPI.class,(m,a)->switch(m) {
            case "getLocation"->new Vector2f();case "getCollisionRadius"->1000f;default->null;
        });
        CombatEngineAPI engine=api(CombatEngineAPI.class,(m,a)->switch(m) {
            case "getShips"->List.of(obstacle);case "isEntityInPlay"->true;
            case "getMapWidth","getMapHeight"->20000f;default->null;
        });
        var at=CoopCombatSpawnPlacement.find(engine,new Vector2f(),1000f);
        assertNotNull(at);assertTrue(at.length()>=2150f);
        CombatEngineAPI tiny=api(CombatEngineAPI.class,(m,a)->100f);
        assertNull(CoopCombatSpawnPlacement.find(tiny,new Vector2f(),1000f));
    }
    @Test void phasePresentationSurvivesCodecAndIsAppliedToEngine() {
        var f=new CoopCombatEngineReplicaTest.Fixture();f.ships.add(f.ship);
        var base=CoopCombatEngineReplicaTest.frame();var d=base.shipStates().get(0);
        var detail=new CoopCombatAuthorityFrame.ShipState(d.entityId(),d.variantId(),d.hitpoints(),d.currentFlux(),
            d.hardFlux(),d.combatReadiness(),d.armorWidth(),d.armorHeight(),d.armor(),d.vents(),d.capacitors(),
            d.hullMods(),d.wings(),true,.25f);
        var frame=new CoopCombatAuthorityFrame("s","b","host",8,800,base.entities(),base.weapons(),List.of(),List.of(detail),List.of());
        var decoded=CoopCombatAuthorityFrame.decodeBody(frame.encodeBody());assertEquals(frame,decoded);
        var replica=new CoopCombatEngineReplica(f.engine,"guest",r->{});replica.offer(decoded);replica.advance(0);
        assertEquals(.25f,f.alpha);replica.cleanup();assertEquals(1f,f.alpha);
    }
    @Test void nexDelegateUsesGameScriptFactoryEvenWithUnusableContextLoader() {
        var previous=com.fs.starfarer.api.Global.getSettings();
        ClassLoader oldLoader=Thread.currentThread().getContextClassLoader();
        var delegate=api(com.fs.starfarer.api.campaign.InteractionDialogPlugin.class,(m,a)->null);
        List<String> requested=new ArrayList<>();
        try {
            Thread.currentThread().setContextClassLoader(new ClassLoader(null){});
            com.fs.starfarer.api.Global.setSettings(api(com.fs.starfarer.api.SettingsAPI.class,(m,a)-> {
                if(m.equals("getInstanceOfScript")){requested.add((String)a[0]);return delegate;}return null;
            }));
            var manager=api(com.fs.starfarer.api.ModManagerAPI.class,(m,a)->m.equals("isModEnabled")?true:null);
            assertSame(delegate,coop.compat.CoopNexerelinCompat.createNativeFleetInteractionPlugin(manager));
            assertEquals(List.of(coop.compat.CoopNexerelinCompat.NEX_FLEET_DIALOG_CLASS),requested);
        } finally {com.fs.starfarer.api.Global.setSettings(previous);Thread.currentThread().setContextClassLoader(oldLoader);}
    }

}
