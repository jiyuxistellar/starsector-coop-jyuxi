package coop.presence;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.fleet.FleetGoal;
import java.lang.reflect.Field;
public final class CoopPursuitAccess {
 private static Field field(String name){try{var f=FleetInteractionDialogPluginImpl.class.getDeclaredField(name);f.setAccessible(true);return f;}catch(ReflectiveOperationException e){throw new ExceptionInInitializerError(e);}}
 private static final Field PLAYER=field("playerGoal"),OTHER=field("otherGoal");
 public static void prepare(FleetInteractionDialogPluginImpl plugin){try{PLAYER.set(plugin,FleetGoal.ATTACK);OTHER.set(plugin,FleetGoal.ESCAPE);}catch(IllegalAccessException e){throw new IllegalStateException(e);}}
 private CoopPursuitAccess(){}
}
