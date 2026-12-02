package coop.time;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.missions.cb.*;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty.DifficultyChoice;
import com.fs.starfarer.api.impl.campaign.missions.cb.CustomBountyCreator.CustomBountyData;
import java.awt.Color;
import java.lang.reflect.*;
import java.util.*;

/**
 * Real API-JAR BaseCustomBounty.accept -> BaseHubMission.accept, with generated fleet/content
 * and native registration boundaries supplied by composition fakes. No accept override.
 * Generation, rules.csv rendering, graphics and a complete campaign are outside this fixture.
 */
public final class NativeBountyAcceptFixture implements AutoCloseable {
    public final List<String> effects = new ArrayList<>();
    public final List<Object> intel = new ArrayList<>();
    public final List<Object> scripts = new ArrayList<>();
    public final Map<DifficultyChoice, CustomBountyData> alternatives = new EnumMap<>(DifficultyChoice.class);
    public final Map<DifficultyChoice, Map<String,Object>> fleetMemory = new EnumMap<>(DifficultyChoice.class);
    public final MemoryAPI local;
    public final Map<String, MemoryAPI> memoryMap;
    public final InteractionDialogAPI dialog;
    public final BaseCustomBounty bounty;
    public final String missionId;
    public CustomBountyData notifiedData;
    private final Map<DifficultyChoice, CustomBountyCreator> creators = new EnumMap<>(DifficultyChoice.class);
    private final SettingsAPI priorSettings;
    private final FactoryAPI priorFactory;
    private final SectorAPI priorSector;
    private final PersonAPI giver;

    public NativeBountyAcceptFixture(String missionId, MemoryAPI local) {
        if (!Set.of("ucb", "mcb").contains(missionId)) throw new IllegalArgumentException(missionId);
        this.missionId=missionId;this.local=Objects.requireNonNull(local);
        priorSettings=Global.getSettings();priorSector=Global.getSector();priorFactory=Global.getFactory();
        Global.setSettings(api(SettingsAPI.class,(m,a)->switch(m){case "getColor"->Color.WHITE;default->null;}));
        CargoAPI emptyCargo=api(CargoAPI.class,(m,a)->switch(m){case "getStacksCopy"->List.of();default->null;});
        Global.setFactory(api(FactoryAPI.class,(m,a)->switch(m){case "createCargo"->emptyCargo;default->null;}));
        MarketAPI market=api(MarketAPI.class,(m,a)->switch(m){case "getId"->"fixture-market";default->null;});
        giver=api(PersonAPI.class,(m,a)->switch(m){case "getMarket"->market;case "getId"->"fixture-giver";default->null;});
        FactionAPI neutral=api(FactionAPI.class,(m,a)->switch(m){case "isNeutralFaction"->true;case "getId"->"neutral";default->null;});
        SectorEntityToken target=api(SectorEntityToken.class,(m,a)->switch(m){case "getMarket"->market;default->null;});
        dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getInteractionTarget"->target;default->null;});
        IntelManagerAPI manager=api(IntelManagerAPI.class,(m,a)->{
            if(m.equals("addIntel")){intel.add(a[0]);effects.add("intel.add");}
            return null;
        });
        Global.setSector(api(SectorAPI.class,(m,a)->{
            if(m.equals("getIntelManager"))return manager;
            if(m.equals("addScript")){scripts.add(a[0]);effects.add("script.add");}
            return null;
        }));
        for (var choice:DifficultyChoice.values()) {
            Map<String,Object> values=new LinkedHashMap<>();fleetMemory.put(choice,values);
            MemoryAPI mem=memory(values);
            PersonAPI commander=api(PersonAPI.class,(m,a)->switch(m){case "getId"->"target-"+choice;default->null;});
            CampaignFleetAPI fleet=api(CampaignFleetAPI.class,(m,a)->{
                if(m.equals("getCommander"))return commander;
                if(m.equals("getFaction"))return neutral;
                if(m.equals("getMemoryWithoutUpdate"))return mem;
                if(m.equals("addEventListener"))effects.add("fleet.listener:"+choice);
                return null;
            });
            CustomBountyData data=new CustomBountyData();data.fleet=fleet;
            data.baseReward=10000*(choice.ordinal()+1);data.difficulty=choice.ordinal()+1;
            data.abortWhenOtherVersionAccepted.add((mission,accepted)->effects.add("abort:"+choice+":"+accepted));
            alternatives.put(choice,data);
            creators.put(choice,api(CustomBountyCreator.class,(m,a)->{
                if(m.equals("getId"))return "fixture-"+choice;
                if(m.equals("notifyAccepted")){notifiedData=(CustomBountyData)a[2];effects.add("creator.accepted:"+choice);}
                return null;
            }));
        }
        memoryMap=new LinkedHashMap<>();memoryMap.put("local",local);
        bounty=missionId.equals("ucb")?new Underworld(this):new Military(this);
    }

    /** Caller deliberately invokes bounty.accept(dialog,memoryMap), not a fake or override. */
    public void choose(DifficultyChoice choice) { bounty.set("$"+missionId+"_difficulty",choice.name()); }
    public boolean generatorAlternativesReleased() {
        return bounty instanceof Underworld u?u.alternativesReleased():((Military)bounty).alternativesReleased();
    }
    @Override public void close() { Global.setSector(priorSector);Global.setSettings(priorSettings);Global.setFactory(priorFactory); }

    private static final class Underworld extends UnderworldCustomBounty {
        Underworld(NativeBountyAcceptFixture w) {
            setMissionId("ucb");personOverride=w.giver;interactionMemory=w.local;isBarEvent=true;setStartingStage(Stage.BOUNTY);
            creatorLow=w.creators.get(DifficultyChoice.LOW);creatorNormal=w.creators.get(DifficultyChoice.NORMAL);creatorHigh=w.creators.get(DifficultyChoice.HIGH);
            dataLow=w.alternatives.get(DifficultyChoice.LOW);dataNormal=w.alternatives.get(DifficultyChoice.NORMAL);dataHigh=w.alternatives.get(DifficultyChoice.HIGH);
        }
        boolean alternativesReleased(){return creatorLow==null&&creatorNormal==null&&creatorHigh==null&&dataLow==null&&dataNormal==null&&dataHigh==null;}
    }
    private static final class Military extends MilitaryCustomBounty {
        Military(NativeBountyAcceptFixture w) {
            setMissionId("mcb");personOverride=w.giver;interactionMemory=w.local;isBarEvent=true;setStartingStage(Stage.BOUNTY);
            creatorLow=w.creators.get(DifficultyChoice.LOW);creatorNormal=w.creators.get(DifficultyChoice.NORMAL);creatorHigh=w.creators.get(DifficultyChoice.HIGH);
            dataLow=w.alternatives.get(DifficultyChoice.LOW);dataNormal=w.alternatives.get(DifficultyChoice.NORMAL);dataHigh=w.alternatives.get(DifficultyChoice.HIGH);
        }
        boolean alternativesReleased(){return creatorLow==null&&creatorNormal==null&&creatorHigh==null&&dataLow==null&&dataNormal==null&&dataHigh==null;}
    }
    public static MemoryAPI memory(Map<String,Object> values) {
        return api(MemoryAPI.class,(m,a)->switch(m){
            case "set"->{values.put((String)a[0],a[1]);yield null;}
            case "unset"->{values.remove((String)a[0]);yield null;}
            case "get"->values.get((String)a[0]);
            case "getString"->{Object value=values.get((String)a[0]);yield value==null?null:String.valueOf(value);}
            case "contains"->values.containsKey((String)a[0]);
            case "getBoolean"->Boolean.TRUE.equals(values.get((String)a[0]));
            case "getKeys"->new LinkedHashSet<>(values.keySet());
            default->null;
        });
    }
    @FunctionalInterface private interface NativeCall {Object call(String name,Object[] args);}
    @SuppressWarnings("unchecked") private static <T>T api(Class<T> type,NativeCall handler) {
        return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(proxy,method,args)->{
            if(method.getDeclaringClass()==Object.class)return switch(method.getName()){
                case "equals"->proxy==args[0];case "hashCode"->System.identityHashCode(proxy);default->type.getSimpleName();};
            Object result=handler.call(method.getName(),args==null?new Object[]{}:args);
            if(result!=null||!method.getReturnType().isPrimitive()||method.getReturnType()==void.class)return result;
            return switch(method.getReturnType().getName()){
                case "boolean"->false;case "float"->0f;case "double"->0d;case "long"->0L;case "short"->(short)0;case "byte"->(byte)0;case "char"->'\0';default->0;};
        });
    }
}
