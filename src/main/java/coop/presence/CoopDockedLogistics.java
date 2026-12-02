package coop.presence;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.campaign.fleet.LogisticsModule;
import java.lang.reflect.Field;
import java.util.function.BooleanSupplier;

/** Trusted system-loader helper, like the other presence helpers. Never place in the mod JAR.
 * Uses the supplied 0.98a native logistics module without changing any engine class bytes.
 * The handle MUST be closed before save, disconnect or player-fleet replacement.
 */
public final class CoopDockedLogistics {
    public static AutoCloseable install(CampaignFleetAPI fleet,BooleanSupplier held) throws Exception {
        if(!(fleet instanceof CampaignFleet nativeFleet))throw new IllegalArgumentException("native player fleet required");
        Field field=CampaignFleet.class.getDeclaredField("logistics");field.setAccessible(true);
        Object current=field.get(nativeFleet);
        // A third-party subclass may have private state or bespoke lifecycle. Never replace it.
        if(current==null||current.getClass()!=LogisticsModule.class)throw new IllegalStateException("non-stock logistics module");
        var original=(LogisticsModule)current;var gate=new Gate(nativeFleet,original,held);
        field.set(nativeFleet,gate);
        return ()->{gate.closed=true;if(field.get(nativeFleet)==gate)field.set(nativeFleet,original);};
    }
    /** API getters retain native calculations; only the actual consumption step is gated. */
    public static final class Gate extends LogisticsModule {
        private final LogisticsModule original;private final transient BooleanSupplier held;private boolean closed;
        Gate(CampaignFleet fleet,LogisticsModule original,BooleanSupplier held){super(fleet);this.original=original;this.held=held;}
        public Object readResolve(){return original;}
        @Override public void advance(float days){
            boolean stop=false;
            if(!closed)try{stop=held.getAsBoolean();}catch(RuntimeException|LinkageError ignored){}
            if(!stop)original.advance(days);
        }
    }
    private CoopDockedLogistics(){}
}
