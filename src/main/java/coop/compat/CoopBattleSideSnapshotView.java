package coop.compat;
/** Typed API delegation: safe under the game script class loader. */
final class CoopBattleSideSnapshotView implements com.fs.starfarer.api.campaign.BattleAPI {
 private final com.fs.starfarer.api.campaign.BattleAPI raw;
 com.fs.starfarer.api.campaign.BattleAPI original(){return raw;}
 private final java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> player,other;
 CoopBattleSideSnapshotView(com.fs.starfarer.api.campaign.BattleAPI raw,java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> player,java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> other){this.raw=raw;this.player=player;this.other=other;}

 @Override public void genCombined(){raw.genCombined();}
 @Override public void genCombinedDoNotRemoveEmpty(){raw.genCombinedDoNotRemoveEmpty();}
 @Override public void uncombine(){raw.uncombine();}
 @Override public com.fs.starfarer.api.campaign.CampaignFleetAPI getCombinedOne(){return raw.getCombinedOne();}
 @Override public com.fs.starfarer.api.campaign.CampaignFleetAPI getCombinedTwo(){return raw.getCombinedTwo();}
 @Override public boolean canJoin(com.fs.starfarer.api.campaign.CampaignFleetAPI a0){return raw.canJoin(a0);}
 @Override public com.fs.starfarer.api.campaign.BattleAPI.BattleSide pickSide(com.fs.starfarer.api.campaign.CampaignFleetAPI a0){return raw.pickSide(a0);}
 @Override public boolean join(com.fs.starfarer.api.campaign.CampaignFleetAPI a0){return raw.join(a0);}
 @Override public boolean isPlayerInvolved(){return raw.isPlayerInvolved();}
 @Override public java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> getFleetsFor(com.fs.starfarer.api.campaign.EngagementResultForFleetAPI a0){if(a0==null)return null;var live=raw.getFleetsFor(a0);return live==null?getSideFor(a0.getFleet()):live;}
 @Override public boolean isPlayerSide(com.fs.starfarer.api.campaign.EngagementResultForFleetAPI a0){return a0!=null&&isPlayerSide(getFleetsFor(a0));}
 @Override public com.fs.starfarer.api.campaign.CampaignFleetAPI getCombinedFor(com.fs.starfarer.api.campaign.CampaignFleetAPI a0){return raw.getCombinedFor(a0);}
 @Override public com.fs.starfarer.api.campaign.CampaignFleetAPI getSourceFleet(com.fs.starfarer.api.fleet.FleetMemberAPI a0){return raw.getSourceFleet(a0);}
 @Override public java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> getSideFor(com.fs.starfarer.api.campaign.CampaignFleetAPI a0){var live=raw.getSideFor(a0);if(live!=null)return live;if(player.stream().anyMatch(f->f==a0))return player;if(other!=null&&other.stream().anyMatch(f->f==a0))return other;return java.util.List.of();}
 @Override public com.fs.starfarer.api.campaign.CampaignFleetAPI getPrimary(java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> a0){return raw.getPrimary(a0);}
 @Override public boolean isPlayerSide(java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> a0){
  if(a0==null)return false;
  var sector=com.fs.starfarer.api.Global.getSector();var actual=sector==null?null:sector.getPlayerFleet();
  if(actual==null)return false;
  for(var fleet:a0)if(fleet==actual)return true;
  var snapshot=getSnapshotFor(a0);if(snapshot!=null)for(var fleet:snapshot)if(fleet==actual)return true;
  return false;
 }
 @Override public java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> getPlayerSide(){var live=raw.getPlayerSide();return live==null?player:live;}
 @Override public void removeEmptyFleets(){raw.removeEmptyFleets();}
 @Override public boolean isPlayerPrimary(){return raw.isPlayerPrimary();}
 @Override public boolean isDone(){return raw.isDone();}
 @Override public java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> getSideOne(){return raw.getSideOne();}
 @Override public java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> getSideTwo(){return raw.getSideTwo();}
 @Override public java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> getNonPlayerSide(){var live=raw.getNonPlayerSide();return live==null?other:live;}
 @Override public com.fs.starfarer.api.campaign.CampaignFleetAPI getPlayerCombined(){return raw.getPlayerCombined();}
 @Override public com.fs.starfarer.api.campaign.CampaignFleetAPI getNonPlayerCombined(){return raw.getNonPlayerCombined();}
 @Override public com.fs.starfarer.api.campaign.CampaignFleetAPI getCombined(com.fs.starfarer.api.campaign.BattleAPI.BattleSide a0){return raw.getCombined(a0);}
 @Override public com.fs.starfarer.api.campaign.CampaignFleetAPI getOtherSideCombined(com.fs.starfarer.api.campaign.BattleAPI.BattleSide a0){return raw.getOtherSideCombined(a0);}
 @Override public void leave(com.fs.starfarer.api.campaign.CampaignFleetAPI a0, boolean a1){raw.leave(a0, a1);}
 @Override public java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> getSide(com.fs.starfarer.api.campaign.BattleAPI.BattleSide a0){return raw.getSide(a0);}
 @Override public java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> getOtherSide(com.fs.starfarer.api.campaign.BattleAPI.BattleSide a0){return raw.getOtherSide(a0);}
 @Override public boolean knowsWhoPlayerIs(java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> a0){return raw.knowsWhoPlayerIs(a0);}
 @Override public com.fs.starfarer.api.campaign.BattleAPI.BattleSide pickSide(com.fs.starfarer.api.campaign.CampaignFleetAPI a0, boolean a1){return raw.pickSide(a0, a1);}
 @Override public void takeSnapshots(){raw.takeSnapshots();}
 @Override public java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> getSnapshotSideOne(){return raw.getSnapshotSideOne();}
 @Override public java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> getSnapshotSideTwo(){return raw.getSnapshotSideTwo();}
 @Override public java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> getSnapshotSideFor(com.fs.starfarer.api.campaign.CampaignFleetAPI a0){return raw.getSnapshotSideFor(a0);}
 @Override public java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> getSnapshotFor(java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> a0){
  if(a0==null)return null;var live=raw.getSnapshotFor(a0);if(live!=null)return live;
  if(sameSide(a0,player))return player;if(sameSide(a0,other))return other;return null;
 }
 private static boolean sameSide(java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> a,java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> b){
  if(a==b)return true;if(b==null||a.isEmpty()||a.size()!=b.size())return false;
  return a.stream().allMatch(f->b.stream().anyMatch(known->known==f));
 }
 @Override public java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> getBothSides(){return raw.getBothSides();}
 @Override public java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> getSnapshotBothSides(){return raw.getSnapshotBothSides();}
 @Override public java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> getOtherSideFor(com.fs.starfarer.api.campaign.CampaignFleetAPI a0){return raw.getOtherSideFor(a0);}
 @Override public boolean isOnPlayerSide(com.fs.starfarer.api.campaign.CampaignFleetAPI a0){return raw.isOnPlayerSide(a0);}
 @Override public java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> getOtherSideSnapshotFor(com.fs.starfarer.api.campaign.CampaignFleetAPI a0){return raw.getOtherSideSnapshotFor(a0);}
 @Override public java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> getPlayerSideSnapshot(){var live=raw.getPlayerSideSnapshot();return live==null?player:live;}
 @Override public java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> getNonPlayerSideSnapshot(){var live=raw.getNonPlayerSideSnapshot();return live==null?other:live;}
 @Override public boolean isInvolved(com.fs.starfarer.api.campaign.CampaignFleetAPI a0){return raw.isInvolved(a0);}
 @Override public float getPlayerInvolvementFraction(){return raw.getPlayerInvolvementFraction();}
 @Override public boolean hasSnapshots(){return raw.hasSnapshots();}
 @Override public void applyVisibilityMod(com.fs.starfarer.api.campaign.CampaignFleetAPI a0){raw.applyVisibilityMod(a0);}
 @Override public boolean onSameSide(com.fs.starfarer.api.campaign.CampaignFleetAPI a0, com.fs.starfarer.api.campaign.CampaignFleetAPI a1){return raw.onSameSide(a0, a1);}
 @Override public boolean onPlayerSide(com.fs.starfarer.api.campaign.CampaignFleetAPI a0){return raw.onPlayerSide(a0);}
 @Override public com.fs.starfarer.api.campaign.CampaignFleetAPI getClosestInvolvedFleetTo(com.fs.starfarer.api.campaign.CampaignFleetAPI a0){return raw.getClosestInvolvedFleetTo(a0);}
 @Override public void finish(com.fs.starfarer.api.campaign.BattleAPI.BattleSide a0){raw.finish(a0);}
 @Override public void finish(com.fs.starfarer.api.campaign.BattleAPI.BattleSide a0, boolean a1){raw.finish(a0, a1);}
 @Override public boolean isPlayerInvolvedAtStart(){return raw.isPlayerInvolvedAtStart();}
 @Override public void setPlayerInvolvedAtStart(boolean a0){raw.setPlayerInvolvedAtStart(a0);}
 @Override public void setPlayerInvolvementFraction(float a0){raw.setPlayerInvolvementFraction(a0);}
 @Override public com.fs.starfarer.api.campaign.CampaignFleetAPI getPrimary(java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> a0, boolean a1){return raw.getPrimary(a0, a1);}
 @Override public java.util.Map<com.fs.starfarer.api.fleet.FleetMemberAPI, com.fs.starfarer.api.campaign.CampaignFleetAPI> getMemberSourceMap(){return raw.getMemberSourceMap();}
 @Override public long getSeed(){return raw.getSeed();}
 @Override public org.lwjgl.util.vector.Vector2f computeCenterOfMass(){return raw.computeCenterOfMass();}
 @Override public boolean isStationInvolved(){return raw.isStationInvolved();}
 @Override public boolean isStationInvolvedOnPlayerSide(){return raw.isStationInvolvedOnPlayerSide();}
 @Override public boolean isStationInvolved(java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> a0){return raw.isStationInvolved(a0);}
 @Override public java.util.List<com.fs.starfarer.api.campaign.CampaignFleetAPI> getStationSide(){return raw.getStationSide();}
 @Override public void genCombined(boolean a0){raw.genCombined(a0);}
 @Override public boolean join(com.fs.starfarer.api.campaign.CampaignFleetAPI a0, com.fs.starfarer.api.campaign.BattleAPI.BattleSide a1){return raw.join(a0, a1);}
 @Override public boolean wasFleetDefeated(com.fs.starfarer.api.campaign.CampaignFleetAPI a0, com.fs.starfarer.api.campaign.CampaignFleetAPI a1){return raw.wasFleetDefeated(a0, a1);}
 @Override public boolean wasFleetVictorious(com.fs.starfarer.api.campaign.CampaignFleetAPI a0, com.fs.starfarer.api.campaign.CampaignFleetAPI a1){return raw.wasFleetVictorious(a0, a1);}
}
