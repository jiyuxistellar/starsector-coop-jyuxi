package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerUtil;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.input.InputEventAPI;
import coop.ui.CoopRemoteControlCanvas;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.input.Keyboard;
import java.awt.Color;
import java.util.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Real campaign-listener dispatch/overlay/input, an in-memory drawing surface, synthetic
 * SDK events and data. No window, engine transition, native callback or player asset write. */
class CoopRemoteControlView56Test {
    static class Surface extends CoopRemoteControlCanvas {
        final List<String> displayed=new ArrayList<>();
        int renders,lines;
        boolean fail;
        @Override public float width(){return 1280;}
        @Override public float height(){return 800;}
        @Override public boolean chinese(){return false;}
        @Override public void begin(){displayed.clear();lines=0;}
        @Override public void end(){renders++;}
        @Override public void line(float x,float y,float xx,float yy,Color c) {lines++;}
        @Override public void fill(float x,float y,float w,float h,Color c) {}
        @Override public void text(float x,float y,float width,String text,Color c) {
            if (fail) throw new IllegalStateException("paint interrupted");
            displayed.add(text);
        }
    }

    static FleetMemberAPI ship(String id) {
        return api(FleetMemberAPI.class,(m,a)->switch(m){
            case "getId" -> id;
            case "getShipName" -> "Ship "+id;
            case "canBeDeployedForCombat" -> true;
            case "getDeploymentPointsCost" -> "two".equals(id)?20f:15f;
            default -> null;
        });
    }

    final SectorAPI old=Global.getSector();
    final List<Object> entries=new ArrayList<>();
    final List<FleetMemberAPI> roster=new ArrayList<>(List.of(ship("one"),ship("two")));
    final Surface surface=new Surface();
    final List<CoopCombatInputCommand> intents=new ArrayList<>();
    final List<String> commands=new ArrayList<>();
    boolean connected=true,removeFailure,reject,sendFailure,linkFailure;
    InteractionDialogAPI original;
    InteractionDialogPlugin plugin=api(InteractionDialogPlugin.class,(m,a)->null);
    SectorEntityToken contact=api(SectorEntityToken.class,(m,a)->null);
    SectorAPI sector;

    @BeforeEach void install() {
        var manager=api(ListenerManagerAPI.class,(name,a)->switch(name){
            case "addListener" -> {assertEquals(Boolean.TRUE,a[1]);entries.add(a[0]);yield null;}
            case "removeListener" -> {
                if(removeFailure) throw new IllegalStateException("listener removal interrupted");
                entries.remove(a[0]);yield null;
            }
            case "hasListener" -> entries.contains(a[0]);
            case "hasListenerOfClass" -> entries.stream().anyMatch(((Class<?>)a[0])::isInstance);
            case "getListeners" -> new ArrayList<>(entries.stream().filter(((Class<?>)a[0])::isInstance).toList());
            default -> null;
        });
        original=api(InteractionDialogAPI.class,(m,a)->{
            if(m.equals("getPlugin"))return plugin;
            if(m.equals("getInteractionTarget"))return contact;
            if(m.equals("startBattle")||m.equals("dismiss"))fail("overlay must never drive a native window");
            return null;
        });
        var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?original:null);
        var data=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?new ArrayList<>(roster):null);
        var fleet=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?data:null);
        sector=api(SectorAPI.class,(m,a)->switch(m){
            case "getPlayerFleet" -> fleet;
            case "getListenerManager" -> manager;
            case "getCampaignUI" -> ui;
            default -> null;
        });
        Global.setSector(sector);
    }
    @AfterEach void restore(){Global.setSector(old);}

    private final java.util.List<String> confirmations=new java.util.ArrayList<>();
    CoopRemoteControlView create(String owner) {
        var costs=new LinkedHashMap<String,Integer>();costs.put("one",15);costs.put("two",20);
        return new CoopRemoteControlView("sid","round","host",owner,"current",costs,564,
                new CoopRemoteControlView.Output(){
                    @Override public boolean valid(){
                        if(linkFailure) throw new IllegalStateException("connection revoked in input callback");
                        return connected;
                    }
                    @Override public boolean pilot(CoopCombatInputCommand command) {
                        if(sendFailure) throw new IllegalStateException("deployment transport interrupted");
                        intents.add(CoopCombatInputCommand.decodeBody(command.encodeBody()));
                        return !reject;
                    }
                    @Override public boolean initial(CoopCombatInputCommand c){return pilot(c);}
                    @Override public boolean finish(String roster){confirmations.add(roster);return true;}
                    @Override public boolean order(CoopFleetCommand.Action action,String controlled,String target) {
                        commands.add(action+"/"+controlled+"/"+target);return !reject;
                    }
                },surface);
    }

    static InputEventAPI event(int key,String binding,boolean mouse) {
        boolean[] consumed={false};
        return api(InputEventAPI.class,(m,a)->switch(m){
            case "getEventValue" -> key;
            case "getX" -> 890;
            case "getY" -> 440;
            case "isKeyboardEvent","isKeyDownEvent" -> !mouse;
            case "isMouseEvent","isMouseDownEvent","isLMBDownEvent" -> mouse;
            case "isControlDownEvent" -> binding.equals(a[0]);
            case "isConsumed" -> consumed[0];
            case "consume" -> {consumed[0]=true;yield null;}
            default -> null;
        });
    }
    static void press(int key){
        var e=event(key,"",false);input(e);assertTrue(e.isConsumed(),"an overlay event reached the native menu");
    }
    static void input(InputEventAPI... events){ListenerUtil.processCampaignInputPreCore(List.of(events));}
    void draw(){ListenerUtil.renderInUICoordsAboveUIAndTooltips(null);}
    static String id(String owner){return new CoopBattleEntityId(owner,"two").wireKey();}
    static CoopCombatAuthorityFrame frame(String owner,long tick) {
        var me=new CoopCombatAuthorityFrame.EntityState(id(owner),owner,CoopSharedCombatFrame.EntityKind.SHIP,
                CoopSharedCombatFrame.Side.FRIENDLY,"lasher","second",0,0,0,0,45,0,.8f,.3f,1,true);
        var enemy=new CoopCombatAuthorityFrame.EntityState("target","",CoopSharedCombatFrame.EntityKind.SHIP,
                CoopSharedCombatFrame.Side.HOSTILE,"lasher","opponent",600,30,0,0,100,0,.7f,.1f,0,true);
        return new CoopCombatAuthorityFrame("sid","round","host",tick,42,List.of(me,enemy),List.of(),List.of());
    }
    CoopRemoteControlView entered(String owner) {
        var v=create(owner);
        assertTrue(v.open(sector));assertTrue(v.valid());assertFalse(v.ready());
        input();assertFalse(v.ready());assertFalse(v.commit());assertFalse(v.accept(frame(owner,1)));
        draw();assertTrue(v.ready());
        press(Keyboard.KEY_RETURN);assertTrue(intents.isEmpty());
        assertTrue(surface.displayed.contains("Shared DP left  564 / 600"));
        assertTrue(surface.displayed.stream().anyMatch(x->x.contains("Ship two")));
        assertTrue(v.commit());
        press(Keyboard.KEY_RETURN);assertTrue(intents.isEmpty(),"deployment requires host's frame");
        return v;
    }

    @ParameterizedTest @ValueSource(strings={"guestA","guestB"})
    void explicitSelectionHostReceiptOwnFrameAndPilot(String owner) {
        var v=entered(owner);
        assertTrue(v.accept(frame("ally",20)));
        draw();int first=surface.lines;
        assertFalse(v.accept(frame(owner,19)));
        assertFalse(v.accept(new CoopCombatAuthorityFrame("sid","other","host",30,0,List.of(),List.of(),List.of())));
        assertFalse(v.accept(new CoopCombatAuthorityFrame("sid","round","guest",30,0,List.of(),List.of(),List.of())));
        press(Keyboard.KEY_DOWN);
        v.budget(19);press(Keyboard.KEY_RETURN);assertTrue(intents.isEmpty());
        v.budget(20);
        reject=true;press(Keyboard.KEY_RETURN);
        reject=false;press(Keyboard.KEY_RETURN);
        assertEquals(2,intents.size());
        for(var c:intents){
            assertTrue(c.deploymentOnly());assertEquals(List.of("two"),CoopCombatStringListCodec.unpack(c.deployedMembers()));
            assertEquals("current",c.peerSessionId());assertEquals(owner,c.playerId());
        }
        v.deployed("two");
        press(Keyboard.KEY_RETURN);press(Keyboard.KEY_J);
        assertEquals(2,intents.size());assertTrue(commands.isEmpty(),"ally cannot become controlled with same local ID");
        assertTrue(v.accept(frame(owner,21)));draw();
        press(Keyboard.KEY_J);
        input(event(0,"",true));press(Keyboard.KEY_R);press(Keyboard.KEY_K);
        assertEquals(List.of("SEARCH_AND_DESTROY/"+id(owner)+"/","ENGAGE_TARGET/"+id(owner)+"/target"),commands);
        v.notice("APPLIED");draw();assertTrue(surface.displayed.contains("APPLIED"));
        press(Keyboard.KEY_RETURN);
        input(event(Keyboard.KEY_W,"SHIP_ACCELERATE",false),event(0,"",true));
        press(Keyboard.KEY_R);
        var flight=intents.get(intents.size()-1);
        assertEquals(1f,flight.throttle());assertEquals(1,flight.weaponGroupMask());
        assertEquals("target",flight.targetEntityId());assertTrue(flight.hasAim());assertTrue(flight.aimX()>0);
        assertEquals(id(owner),flight.controlledEntityId());assertTrue(flight.deployedMembers().isEmpty());
        assertTrue(flight.inputSequence()>intents.get(1).inputSequence());
        draw();assertTrue(surface.lines>first);assertTrue(surface.displayed.contains("opponent"));
        input(event(Keyboard.KEY_U,"C2_TOGGLE_AUTOPILOT",false));press(Keyboard.KEY_K);
        assertEquals(2,commands.size(),"piloted hull remains protected even with autopilot");
        assertTrue(v.accept(frame("ally",22)));
        int count=intents.size();
        input(event(Keyboard.KEY_W,"SHIP_ACCELERATE",false));assertEquals(count,intents.size());
        connected=false;
        assertFalse(v.valid());assertFalse(v.ready());assertFalse(v.commit());
        press(Keyboard.KEY_RETURN);assertEquals(count,intents.size());
        v.close();
        assertTrue(entries.isEmpty());assertFalse(v.accept(frame(owner,23)));
        System.out.println("desk "+owner+" deploy=two, frame=yes, pilot=accelerate/fire/target, commands=search/engage, old link stopped");
    }

    @ParameterizedTest @ValueSource(strings={"pre","post","interrupted"})
    void detachRestoresMenuWithoutInputOrNativeReturn(String mode) {
        var v=create("guestA");
        var fid=original;
        assertTrue(v.open(sector));draw();input();assertTrue(v.ready());
        if (!"pre".equals(mode)) {
            assertTrue(v.commit());assertTrue(v.accept(frame("host",76)));draw();input();
            press(Keyboard.KEY_J);assertTrue(commands.isEmpty());
        }
        connected=false;
        removeFailure=mode.equals("interrupted");
        v.close();
        var key=event(Keyboard.KEY_RETURN,"",false);
        input(key);assertFalse(key.isConsumed());
        assertSame(fid,original);assertFalse(v.valid());assertTrue(intents.isEmpty());
        removeFailure=false;
        assertFalse(v.open(sector));
        connected=true;
        var next=create("guestA");assertTrue(next.open(sector));assertEquals(List.of(next),entries);
        draw();input();assertTrue(next.ready());
        v.close();assertTrue(next.ready());next.close();
    }

    @ParameterizedTest @ValueSource(strings={"send","link","render"})
    void revokeWithoutLeakingQueuedKeysToOriginalDialog(String mode) {
        var v=entered("guestA");
        assertTrue(v.accept(frame("guestA",1)));
        sendFailure=mode.equals("send");
        linkFailure=mode.equals("link");
        if (mode.equals("render")) { surface.fail=true; draw(); }
        var enter=event(Keyboard.KEY_RETURN,"",false);
        var click=event(0,"",true);
        var escape=event(Keyboard.KEY_ESCAPE,"",false);
        input(enter,click,escape);
        assertTrue(enter.isConsumed() && click.isConsumed() && escape.isConsumed(),
                "all queued inputs must stop even if the desk fails during the first event");
        assertFalse(v.valid());assertTrue(intents.isEmpty());
        press(Keyboard.KEY_RETURN);
        var fid=original;
        original=api(InteractionDialogAPI.class,(m,a)->null);
        var unrelated=event(Keyboard.KEY_RETURN,"",false);input(unrelated);
        assertFalse(unrelated.isConsumed(),"do not capture inputs from another dialog");
        original=fid;
        v.close();
        var after=event(Keyboard.KEY_RETURN,"",false);input(after);assertFalse(after.isConsumed());
    }

    @ParameterizedTest @ValueSource(strings={"missing","replaced","render","differentDialog","unregistered","differentTarget","differentPlugin"})
    void staleBindingsCannotAuthorize(String mode) {
        if (mode.equals("missing")) roster.remove(0);
        var v=create("guestA");
        if (mode.equals("missing")) {assertFalse(v.open(sector));assertTrue(entries.isEmpty());return;}
        assertTrue(v.open(sector));draw();input();assertTrue(v.ready());
        if (mode.equals("render")) {surface.fail=true;draw();assertEquals(2,surface.renders);}
        if (mode.equals("differentTarget")) contact=api(SectorEntityToken.class,(m,a)->null);
        if (mode.equals("differentPlugin")) plugin=api(InteractionDialogPlugin.class,(m,a)->null);
        if (mode.equals("differentDialog")) original=api(InteractionDialogAPI.class,(m,a)->null);
        if (mode.equals("unregistered")) entries.clear();
        if (mode.equals("replaced")) {
            assertTrue(v.commit());assertTrue(v.accept(frame("host",76)));
            roster.set(0,ship("one"));press(Keyboard.KEY_RETURN);assertTrue(intents.isEmpty());
        } else {
            assertFalse(v.ready());assertFalse(v.commit());
        }
        v.close();assertTrue(entries.isEmpty());
    }
    @Test void fractionalCostIsNotRoundedOutOfTheLastSlot(){
        roster.set(1,api(FleetMemberAPI.class,(m,a)->switch(m){
            case "getId" -> "two";
            case "getShipName" -> "Ship two";
            case "canBeDeployedForCombat" -> true;
            case "getDeploymentPointsCost" -> 19.5f;
            default -> null;
        }));
        var v=entered("guestA");assertTrue(v.accept(frame("guestA",2)));
        press(Keyboard.KEY_DOWN);
        v.budget(19.49f);press(Keyboard.KEY_RETURN);assertTrue(intents.isEmpty());
        v.budget(19.5f);draw();
        assertTrue(surface.displayed.contains("Shared DP left  19.5 / 600"));
        assertTrue(surface.displayed.contains("19.5 DP"));
        press(Keyboard.KEY_RETURN);assertEquals(1,intents.size());
        assertThrows(IllegalArgumentException.class,()->v.budget(Float.NaN));
    }
    @Test void readyIsNotDeploymentAndReopenKeepsTheInputFloor(){
        var v=entered("guestA");v.resumeAfter(45);
        assertTrue(v.accept(frame("guestA",1)));v.deploymentPhase(true,false);
        press(Keyboard.KEY_F);assertTrue(confirmations.isEmpty());
        press(Keyboard.KEY_DOWN);press(Keyboard.KEY_RETURN);
        assertEquals(46,v.lastSequence());
        press(Keyboard.KEY_F);assertTrue(confirmations.isEmpty());
        v.deployed("two");press(Keyboard.KEY_F);
        assertEquals(List.of(CoopRemoteControlAuthority.manifest(List.of("two"))),confirmations);
        v.deploymentPhase(true,true);press(Keyboard.KEY_F);press(Keyboard.KEY_RETURN);
        assertEquals(1,confirmations.size());assertEquals(1,intents.size());
        v.close();
    }
    @Test void initialSelectionCannotArmAnAutomaticPilotTakeover(){
        var v=entered("guestA");
        assertTrue(v.accept(frame("guestA",1)));v.deploymentPhase(true,false);
        press(Keyboard.KEY_DOWN);press(Keyboard.KEY_RETURN);v.deployed("two");
        press(Keyboard.KEY_RETURN);draw();
        assertTrue(surface.displayed.stream().noneMatch(x->x.contains("F system")));
        press(Keyboard.KEY_F);assertEquals(1,confirmations.size());
        v.deploymentPhase(true,true);v.deploymentPhase(false,true);input();
        assertEquals(1,intents.size(),"initial selection must not take control on panel release");
        press(Keyboard.KEY_RETURN);assertEquals(2,intents.size());
        assertEquals(id("guestA"),intents.get(1).controlledEntityId());
        v.close();
    }
    @Test void railAndOffScreenMarkersCannotSupplyTargets() throws Exception {
        var f=frame("guestA",3);
        var map=new CoopRemoteTacticalMap(surface);
        var status=new CoopRemoteTacticalMap.Status(true,true,"round",f,"guestA",564,List.of("two"),
                Map.of("two",20), Map.of("two",roster.get(1)),Set.of("two"),0,f.entities().get(0),"",false,0,"");
        map.objectives(Map.of("objective:test:10000:0",0));map.paint(status);
        map.pointer(100,450);
        assertNull(map.aim());assertEquals("",map.nearest(f));assertEquals("",map.escort(f,"other"));
        map.pointer(850,450);
        assertEquals("target",map.nearest(f));assertEquals(id("guestA"),map.escort(f,"other"));
        assertEquals("objective:test:10000:0",map.nearestObjective());
        map.toggleScale();map.paint(status);
        assertEquals("",map.nearestObjective());
    }
    @Test void avoidHasItsOwnKeyAndDoesNotCaptureV(){
        String owner="guestA";
        var v=entered(owner);
        assertTrue(v.accept(frame(owner,1)));draw();
        press(Keyboard.KEY_DOWN);v.deployed("two");
        input(event(0,"",true));press(Keyboard.KEY_R);
        press(Keyboard.KEY_V);assertTrue(commands.isEmpty());
        press(Keyboard.KEY_F8);
        assertEquals(List.of("AVOID_TARGET/"+id(owner)+"/target"),commands);
    }
}
