package coop.compat;
import com.fs.starfarer.api.campaign.BattleAPI;
/** Identity maps must use the native battle even inside a temporary settlement side view. */
public final class CoopEncounterBattleIdentity {
 private CoopEncounterBattleIdentity(){}
 public static BattleAPI original(BattleAPI battle){return CoopEncounterSideView.original(battle);}
}
