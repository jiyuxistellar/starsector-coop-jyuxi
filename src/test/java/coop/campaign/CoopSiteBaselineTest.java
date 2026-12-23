package coop.campaign;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import coop.testing.ApiProxies;
import coop.testing.GraphWorld299;
import coop.seed.CoopWorldIdentity;
import java.nio.file.*;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static coop.testing.GraphWorld299.api;
import static org.junit.jupiter.api.Assertions.*;

/** Captured slot inventories. Object life-cycle below uses the API test double, not a running campaign. */
class CoopSiteBaselineTest {
    static FactionAPI faction(String id){return api(FactionAPI.class,(m,a)->"getId".equals(m)?id:null);}
    static final class Place {
        final String id;final Map<String,SectorEntityToken> entities=new LinkedHashMap<>();
        LocationAPI loc;int seq;
        Place(String id){
            this.id=id;
            loc=api(LocationAPI.class,(m,a)->switch(m){
                case "getId"->id; case "getAllEntities"->List.copyOf(entities.values());
                case "getEntitiesWithTag"->entities.values().stream().filter(e->e.hasTag((String)a[0])).toList();
                case "getEntityById"->entities.get(a[0]);
                case "addCustomEntity"->add(entity("local-"+ ++seq,(String)a[2],(String)a[3]));
                case "addEntity"->add((SectorEntityToken)a[0]);
                case "removeEntity"->entities.remove(((SectorEntityToken)a[0]).getId());
                default->null;
            });
        }
        SectorEntityToken add(SectorEntityToken o){assertNull(entities.put(o.getId(),o));return o;}
        SectorEntityToken entity(String name,String type,String owner){
            var mem=ApiProxies.memory(new HashMap<>());String[] f={owner};
            return api(CustomCampaignEntityAPI.class,(m,a)->switch(m){
                case "getId"->name;case "getCustomEntityType"->type;
                case "getContainingLocation"->loc;case "getMemoryWithoutUpdate"->mem;
                case "getLocation"->new Vector2f(20,40);
                case "isAlive"->entities.containsKey(name);
                case "getFaction"->faction(f[0]);
                case "setFaction"->{f[0]=(String)a[0];yield null;}
                case "hasTag"->(Tags.MAKESHIFT.equals(a[0]) && type.endsWith("_makeshift")) || a[0].equals(type.equals("stable_location")?Tags.STABLE_LOCATION:Tags.OBJECTIVE);
                default->null;
            });
        }
    }
    static SectorAPI restore(String file) throws Exception { return restore(file,java.util.function.UnaryOperator.identity()); }
    static SectorAPI restore(String file,java.util.function.UnaryOperator<String> change) throws Exception {
        Map<String,Place> places=new TreeMap<>();
        for(String line:Files.readAllLines(Path.of("src/test/resources/room33",file+".tsv"))){
            line=change.apply(line);if(line==null)continue;
            String[] r=line.split("\t");
            var p=places.computeIfAbsent(r[0],Place::new);
            var t=p.add(p.entity(r[2],r[1],r[4]));
            if(!r[3].equals("-"))t.getMemoryWithoutUpdate().set("$originalStableLocation",p.entity(r[3],"stable_location","neutral"));
        }
        var locations=places.values().stream().map(p->p.loc).toList();
        var econ=api(EconomyAPI.class,(m,a)->"getMarketsCopy".equals(m)?List.of():null);
        return api(SectorAPI.class,(m,a)->switch(m){
            case "getAllLocations"->locations;case "getEconomy"->econ;
            case "getFaction"->faction((String)a[0]);case "getPlayerFaction"->faction("player");
            default->null;
        });
    }
    @ParameterizedTest @CsvSource({"V02-baseline-H,V02-baseline-A","V02-paused-H,V02-paused-A","D02-baseline-H,D02-baseline-A","D02-paused-H,D02-paused-A","V03-baseline-H,V03-baseline-A","V03-paused-H,V03-paused-A","D06-diplomacy-H,D06-diplomacy-A","c9b4dc,a02852","c9b4dc,025a4099","7915d3,ec812a","7915d3,aea585","7718e,7301cc","7718e,ad8a94"})
    void sampledSlotClosure(String h,String g) throws Exception {
        var first=restore(h);var other=restore(g);
        var index=CoopWorldIdentity.capture(new GraphWorld299.World().sector);
        String local=CoopAppliedWorld.events(first,index);
        boolean converged=h.contains("-paused-");
        assertEquals(converged,local.equals(CoopAppliedWorld.events(other,index)));
        var image=CoopSiteBaseline.image(first,index);
        assertEquals(h.equals("c9b4dc")||h.startsWith("V")?257:262,image.size());
        int count=CoopSiteBaseline.apply(other,index,image);
        assertEquals(converged,count==0);assertEquals(local,CoopAppliedWorld.events(other,index));
        assertEquals(0,CoopSiteBaseline.apply(other,index,image));
        var conflict=new ArrayList<>(image);conflict.add(image.get(0));
        assertThrows(IllegalArgumentException.class,()->CoopSiteBaseline.apply(other,index,conflict));
        var one=other.getAllLocations().stream().flatMap(l->l.getEntitiesWithTag(Tags.OBJECTIVE).stream()).findFirst().orElseThrow();
        one.setFaction("player");CoopSiteBaseline.apply(other,index,image);
        assertNotEquals(local,CoopAppliedWorld.events(other,index));
        System.out.printf("RC8-SLOTS H=%s peer=%s slots=%d changed=%d convergence=verified repeated=0 personal-conflict=held%n",h,g,image.size(),count);
    }

    @org.junit.jupiter.api.Test void sameSlotAndOwnerDoNotProveTypeOrPresence() throws Exception {
        var index=CoopWorldIdentity.capture(new GraphWorld299.World().sector);
        var original=restore("c9b4dc");
        var otherType=restore("c9b4dc",s->s.contains("\t574f\t38f\t")?s.replace("nav_buoy_makeshift","sensor_array_makeshift"):s);
        var missing=restore("c9b4dc",s->s.contains("\tstable_location\tbb0\t")?null:s);
        String expected=CoopAppliedWorld.events(original,index);
        assertAll(()->assertNotEquals(expected,CoopAppliedWorld.events(otherType,index),"same-owner wrong type"),
                ()->assertNotEquals(expected,CoopAppliedWorld.events(missing,index),"missing stable point"));
        var image=CoopSiteBaseline.image(original,index);
        assertEquals(1,CoopSiteBaseline.apply(otherType,index,image));
        assertEquals(expected,CoopAppliedWorld.events(otherType,index));
        // Never fabricate an absent anchor to reach convergence.
        assertEquals(0,CoopSiteBaseline.apply(missing,index,image));
        assertNotEquals(expected,CoopAppliedWorld.events(missing,index));
    }

    @org.junit.jupiter.api.Test void d03RemoteBuildAndRemovalDoNotEchoOrDiscardALocalPod() throws Exception {
        var p=new Place("Delta-Pelesius");
        String empty="stable_location", relay="comm_relay_makeshift";
        var anchor=p.add(p.entity("1179",empty,"neutral"));
        p.add(p.entity("pod","cargo_pods","neutral"));
        var s=api(SectorAPI.class,(m,a)->switch(m){
            case "getAllLocations"->List.of(p.loc);
            case "getFaction"->faction((String)a[0]);case "getPlayerFaction"->faction("player");
            default->null;
        });
        var index=CoopWorldIdentity.capture(new GraphWorld299.World().sector);
        var emitted=new ArrayList<String>();
        var observer=new CoopWorldChangeWatcher(new CoopWorldChangeWatcher.Port(){
            public String consumeKey(SectorEntityToken e){return e.getId();}
            public boolean isConstruction(SectorEntityToken e){return true;}
            public String publishConstruction(SectorEntityToken e,LocationAPI l){emitted.add("SPAWN:"+e.getId());return e.getId();}
            public void publishConsumption(String id){emitted.add("CONSUME:"+id);}
            public void enteredLocation(LocationAPI l){}
        });
        observer.scan(p.loc);
        var address=CoopSiteBaseline.key(p.loc,anchor,index);
        var built=List.of(List.of(address,relay,"pirates",new CoopObjectiveCondition(0,0,0,0,0).encode()));
        var freed=List.of(List.of(address,empty,"neutral",""));
        p.entities.remove("pod");
        assertEquals(1,CoopSiteBaseline.apply(s,index,built,observer));
        observer.scan(p.loc);
        assertEquals(List.of("CONSUME:pod"),emitted);
        assertEquals(0,CoopSiteBaseline.apply(s,index,built,observer));observer.scan(p.loc);
        assertEquals(1,CoopSiteBaseline.apply(s,index,freed,observer));observer.scan(p.loc);
        assertSame(anchor,p.entities.get("1179"));
        assertEquals(List.of("CONSUME:pod"),emitted);
        p.add(p.entity("real",relay,"player"));observer.scan(p.loc);
        assertEquals(List.of("CONSUME:pod","SPAWN:real"),emitted);
    }

    @ParameterizedTest @CsvSource({"VpreH,VpreA","VrejH,VnearA"})
    void corvusNativeBuoyIsOneOccupiedAnchor(String h,String g) throws Exception {
        var first=restore("S1-"+h);var other=restore("S1-"+g);
        var index=CoopWorldIdentity.capture(new GraphWorld299.World().sector);
        var expected=CoopSiteBaseline.image(first,index);
        assertEquals(437,expected.size());
        var loc=other.getAllLocations().stream().filter(l->l.getId().equals("Corvus Star System")).findFirst().orElseThrow();
        var buoy=loc.getEntityById("8be0");
        var original=buoy.getMemoryWithoutUpdate().get("$originalStableLocation");
        assertEquals("hegemony",buoy.getFaction().getId());
        assertNotEquals(CoopAppliedWorld.events(first,index),CoopAppliedWorld.events(other,index));
        CoopSiteBaseline.apply(other,index,expected);
        assertSame(buoy,loc.getEntityById("8be0"));
        buoy.setFaction("player");
        assertEquals(0,CoopSiteBaseline.apply(other,index,expected,null,true));
        buoy.setFaction("hegemony");
        assertEquals(1,CoopSiteBaseline.apply(other,index,expected,null,true));
        assertSame(original,loc.getEntityById("1a0"));
        assertNull(loc.getEntityById("8be0"));
        assertEquals(CoopAppliedWorld.events(first,index),CoopAppliedWorld.events(other,index));
        assertEquals(0,CoopSiteBaseline.apply(other,index,expected));
    }

    @ParameterizedTest @CsvSource({"elnor,fb2,d1fa,comm_relay_makeshift,pirates",
            "delta accreter-hkere,1db0,f13e,nav_buoy_makeshift,luddic_path"})
    void driftBetweenPollAndCut(String system,String anchor,String nativeId,String kind,String owner) throws Exception {
        var host=new Place(system);var guest=new Place(system);
        var installed=host.add(host.entity(nativeId,kind,owner));
        installed.getMemoryWithoutUpdate().set("$originalStableLocation",host.entity(anchor,"stable_location","neutral"));
        var prior=guest.add(guest.entity(anchor,"stable_location","neutral"));
        java.util.function.Function<Place,SectorAPI> world=p->api(SectorAPI.class,(m,a)->switch(m){
            case "getAllLocations"->List.of(p.loc);
            case "getFaction"->faction((String)a[0]);case "getPlayerFaction"->faction("player");
            default->null;
            case "getEconomy"->api(EconomyAPI.class,(method,args)->"getMarketsCopy".equals(method)?List.of():null);
        });
        var i=CoopWorldIdentity.capture(new GraphWorld299.World().sector);
        var h=world.apply(host);var g=world.apply(guest);
        var before=CoopAppliedWorld.events(g,i);
        assertNotEquals(CoopAppliedWorld.events(h,i),before);
        var rows=CoopSiteBaseline.commissions(h,i);assertEquals(1,rows.size());
        var wrong=List.of(rows.get(0).get(0),kind,"player",rows.get(0).get(3));
        assertThrows(IllegalArgumentException.class,()->CoopSiteBaseline.applyCommissions(g,i,List.of(wrong),null));
        assertEquals(before,CoopAppliedWorld.events(g,i));
        prior.setFaction("player");assertEquals(0,CoopSiteBaseline.applyCommissions(g,i,rows,null));
        prior.setFaction("neutral");assertEquals(1,CoopSiteBaseline.applyCommissions(g,i,rows,null));
        assertEquals(CoopAppliedWorld.events(h,i),CoopAppliedWorld.events(g,i));
        assertEquals(0,CoopSiteBaseline.applyCommissions(g,i,rows,null));
        var actual=guest.entities.values().iterator().next();
        assertNotEquals(nativeId,actual.getId());
        assertSame(prior,actual.getMemoryWithoutUpdate().get("$originalStableLocation"));
        actual.setFaction("player");
        assertEquals(0,CoopSiteBaseline.applyCommissions(g,i,rows,null));
        assertNotEquals(CoopAppliedWorld.events(h,i),CoopAppliedWorld.events(g,i));
        assertEquals("player",actual.getFaction().getId());
    }
}
