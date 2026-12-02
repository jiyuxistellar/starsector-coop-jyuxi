package coop.fleet;

import com.fs.graphics.util.Fader;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/** RC8 presentation adapter for remote players; never used for NPC mirrors or sensor math. */
final class CoopPlayerPresenceVisuals {
    private boolean nativeIndicatorAvailable = true;
    private Class<?> boundFleetClass;
    private MethodHandle indicatorGetter;
    private MethodHandle circleGetter;
    private MethodHandle pulseGetter;
    private MethodHandle noCombatPulseGetter;

    void apply(CampaignFleetAPI mirror) {
        if (mirror == null) return;
        try {
            // Native sensor/contact faders also multiply the displayed fleet and its direction arrow.
            mirror.forceSensorFaderBrightness(1f);
            mirror.forceSensorContactFaderBrightness(1f);
            mirror.setAlwaysUseSensorFaderBrightness(Boolean.TRUE);
            if (nativeIndicatorAvailable
                    && mirror.getClass().getName().equals("com.fs.starfarer.campaign.fleet.CampaignFleet")) {
                if (boundFleetClass != mirror.getClass()) {
                    bind(mirror.getClass());
                }
                Object indicator=read(indicatorGetter,mirror);
                stabilize((Fader)read(circleGetter,indicator),(Fader)read(pulseGetter,indicator));
                // setNoEngaging refreshes a separate 0.1 s bouncing fader. BaseLocation multiplies
                // the circle alpha by 0.75 + 0.25 * (1 - its brightness), independently of both
                // indicator faders above. Stop only this cosmetic pulse, never the noCombat guard.
                stabilizeEngagementPulse((Fader)read(noCombatPulseGetter,mirror));
            }
        } catch (ReflectiveOperationException | LinkageError | SecurityException ex) {
            // Other engine revisions keep the public-API fallback without repeated linkage attempts.
            nativeIndicatorAvailable = false;
        } catch (RuntimeException ignored) {
            // Cosmetic failures cannot interrupt campaign replication.
        }
    }

    private void bind(Class<?> fleetClass) throws ReflectiveOperationException {
        // RC8's real script loader forbids java.lang.reflect.Method. Public MethodHandles keep
        // the same audited descriptors without loading a blocked reflection class. The native
        // indicator type differs across the supported Windows/Linux/macOS RC8 JARs.
        MethodHandle getter=null;Class<?> indicatorType=null;
        for(String name:new String[]{"com.fs.starfarer.campaign.util.A",
                "com.fs.starfarer.campaign.util.super","com.fs.starfarer.campaign.util.oOOO"}) {
            try {
                Class<?> candidate=Class.forName(name,false,fleetClass.getClassLoader());
                getter=MethodHandles.publicLookup().findVirtual(fleetClass,"getIndicator",
                        MethodType.methodType(candidate)).asType(OBJECT_GETTER);
                indicatorType=candidate;break;
            } catch(ClassNotFoundException | NoSuchMethodException ignored) { }
        }
        if(getter==null)throw new NoSuchMethodException("Unsupported RC8 indicator");
        MethodHandle main=circleFaderMethod(indicatorType);
        MethodHandle pulse=faderGetter(indicatorType,"ô00000");
        MethodHandle noCombatPulse=faderGetter(fleetClass,"getNoCombatPulse");
        indicatorGetter=getter;circleGetter=main;pulseGetter=pulse;
        noCombatPulseGetter=noCombatPulse;boundFleetClass=fleetClass;
    }

    private static final MethodType OBJECT_GETTER=MethodType.methodType(Object.class,Object.class);
    private static MethodHandle faderGetter(Class<?> type,String name) throws ReflectiveOperationException {
        return MethodHandles.publicLookup().findVirtual(type,name,MethodType.methodType(Fader.class))
                .asType(OBJECT_GETTER);
    }

    static MethodHandle circleFaderMethod(Class<?> type) throws ReflectiveOperationException {
        // macOS uses Object(); Windows/Linux use Ó00000(), with identical Fader semantics.
        for(String name:new String[]{"Ó00000","Object"}) {
            try {return faderGetter(type,name);}
            catch(NoSuchMethodException ignored) { }
        }
        throw new NoSuchMethodException("RC8 circle fader");
    }

    private static Object read(MethodHandle getter,Object receiver) throws ReflectiveOperationException {
        try {return getter.invokeExact(receiver);}
        catch(RuntimeException | Error ex) {throw ex;}
        catch(Throwable ex) {throw new ReflectiveOperationException("RC8 public visual getter failed",ex);}
    }

    static void stabilize(Fader circle, Fader selectionPulse) {
        circle.setBounce(false, false);
        circle.forceIn();
        selectionPulse.setBounce(false, false);
        selectionPulse.forceOut();
    }

    static void stabilizeEngagementPulse(Fader noCombatPulse) {
        noCombatPulse.setBounce(false, false);
        noCombatPulse.forceOut();
    }
}
