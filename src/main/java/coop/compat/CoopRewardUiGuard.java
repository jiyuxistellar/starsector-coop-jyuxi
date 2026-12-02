package coop.compat;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import java.util.*;
/** Campaign-thread only. Vanilla selection must not be interrupted by a new invitation. */
public final class CoopRewardUiGuard {
 public interface ProtectedRewardDialog {}
 /** UI-only identity: these tokens belong to their reward overlay, never to a native FID. */
 public interface ProtectedRewardOption {}
 private static final Map<InteractionDialogAPI,Integer> open=new WeakHashMap<>();
 static Runnable open(InteractionDialogAPI dialog){open.merge(dialog,1,Integer::sum);return new Runnable(){boolean closed;public void run(){if(closed)return;closed=true;int n=open.getOrDefault(dialog,0)-1;if(n<=0)open.remove(dialog);else open.put(dialog,n);}};}
 public static boolean active(InteractionDialogAPI dialog){
  if(dialog==null)return false;if(open.containsKey(dialog))return true;
  var plugin=dialog.getPlugin();if(plugin instanceof ProtectedRewardDialog)return true;if(!(plugin instanceof CoopFleetInteractionDialogWrapper)&&!(plugin instanceof CoopStationMarketDialog))return false;
  var p=dialog.getOptionPanel();return p!=null&&(p.hasOption(OptionId.RECOVERY_SELECT)||p.hasOption(OptionId.RECOVERY_CONTINUE)||p.hasOption(OptionId.CONTINUE_LOOT)||p.hasOption(OptionId.LOOT_THEN_LEAVE));
 }
 private CoopRewardUiGuard(){}
}
