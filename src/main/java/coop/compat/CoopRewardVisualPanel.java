package coop.compat;
/** Typed API delegation: safe under the game script class loader. */
final class CoopRewardVisualPanel implements com.fs.starfarer.api.campaign.VisualPanelAPI {
 private final com.fs.starfarer.api.campaign.VisualPanelAPI real;
 private final CoopRewardDialog dialog;
 CoopRewardVisualPanel(com.fs.starfarer.api.campaign.VisualPanelAPI real,CoopRewardDialog dialog){this.real=real;this.dialog=dialog;}
 @Override public void setVisualFade(float a0, float a1){real.setVisualFade(a0, a1);}
 @Override public void showFleetInfo(java.lang.String a0, com.fs.starfarer.api.campaign.CampaignFleetAPI a1, java.lang.String a2, com.fs.starfarer.api.campaign.CampaignFleetAPI a3){real.showFleetInfo(a0, a1, a2, a3);}
 @Override public void showFleetInfo(java.lang.String a0, com.fs.starfarer.api.campaign.CampaignFleetAPI a1, java.lang.String a2, com.fs.starfarer.api.campaign.CampaignFleetAPI a3, com.fs.starfarer.api.campaign.FleetEncounterContextPlugin a4){real.showFleetInfo(a0, a1, a2, a3, a4);}
 @Override public void showPersonInfo(com.fs.starfarer.api.characters.PersonAPI a0){real.showPersonInfo(a0);}
 @Override public void showSecondPerson(com.fs.starfarer.api.characters.PersonAPI a0){real.showSecondPerson(a0);}
 @Override public void hideSecondPerson(){real.hideSecondPerson();}
 @Override public void hideRankNamePost(){real.hideRankNamePost();}
 @Override public void showPlanetInfo(com.fs.starfarer.api.campaign.SectorEntityToken a0){real.showPlanetInfo(a0);}
 @Override public void showFleetMemberInfo(com.fs.starfarer.api.fleet.FleetMemberAPI a0){real.showFleetMemberInfo(a0);}
 @Override public void showImagePortion(java.lang.String a0, java.lang.String a1, float a2, float a3, float a4, float a5, float a6, float a7, float a8, float a9){real.showImagePortion(a0, a1, a2, a3, a4, a5, a6, a7, a8, a9);}
 @Override public void showImagePortion(java.lang.String a0, java.lang.String a1, float a2, float a3, float a4, float a5, float a6, float a7){real.showImagePortion(a0, a1, a2, a3, a4, a5, a6, a7);}
 @Override public void showImageVisual(com.fs.starfarer.api.InteractionDialogImageVisual a0){real.showImageVisual(a0);}
 @Override public com.fs.starfarer.api.ui.CustomPanelAPI showCustomPanel(float a0, float a1, com.fs.starfarer.api.campaign.CustomUIPanelPlugin a2){return real.showCustomPanel(a0, a1, a2);}
 @Override public void fadeVisualOut(){real.fadeVisualOut();}
 @Override public void showLoot(java.lang.String a0, com.fs.starfarer.api.campaign.CargoAPI a1, boolean a2, com.fs.starfarer.api.campaign.CoreInteractionListener a3){if(dialog.captureCargo(a1,a3))return;real.showLoot(a0, a1, a2, dialog.cargoCallback(a3));}
 @Override public void showLoot(java.lang.String a0, com.fs.starfarer.api.campaign.CargoAPI a1, boolean a2, boolean a3, boolean a4, com.fs.starfarer.api.campaign.CoreInteractionListener a5){if(dialog.captureCargo(a1,a5))return;real.showLoot(a0, a1, a2, a3, a4, dialog.cargoCallback(a5));}
 @Override public void showCore(com.fs.starfarer.api.campaign.CoreUITabId a0, com.fs.starfarer.api.campaign.SectorEntityToken a1, boolean a2, com.fs.starfarer.api.campaign.CoreInteractionListener a3){real.showCore(a0, a1, a2, a3);}
 @Override public void showCore(com.fs.starfarer.api.campaign.CoreUITabId a0, com.fs.starfarer.api.campaign.SectorEntityToken a1, com.fs.starfarer.api.campaign.CoreInteractionListener a2){real.showCore(a0, a1, a2);}
 @Override public void showCore(com.fs.starfarer.api.campaign.CoreUITabId a0, com.fs.starfarer.api.campaign.SectorEntityToken a1, com.fs.starfarer.api.campaign.CampaignUIAPI.CoreUITradeMode a2, com.fs.starfarer.api.campaign.CoreInteractionListener a3){real.showCore(a0, a1, a2, a3);}
 @Override public void hideCore(){real.hideCore();}
 @Override public void showNewGameOptionsPanel(com.fs.starfarer.api.characters.CharacterCreationData a0){real.showNewGameOptionsPanel(a0);}
 @Override public void showPersonInfo(com.fs.starfarer.api.characters.PersonAPI a0, boolean a1){real.showPersonInfo(a0, a1);}
 @Override public void showPreBattleJoinInfo(java.lang.String a0, com.fs.starfarer.api.campaign.CampaignFleetAPI a1, java.lang.String a2, java.lang.String a3, com.fs.starfarer.api.campaign.FleetEncounterContextPlugin a4){real.showPreBattleJoinInfo(a0, a1, a2, a3, a4);}
 @Override public void showFleetMemberInfo(com.fs.starfarer.api.fleet.FleetMemberAPI a0, boolean a1){real.showFleetMemberInfo(a0, a1);}
 @Override public void showFleetInfo(java.lang.String a0, com.fs.starfarer.api.campaign.CampaignFleetAPI a1, java.lang.String a2, com.fs.starfarer.api.campaign.CampaignFleetAPI a3, com.fs.starfarer.api.campaign.FleetEncounterContextPlugin a4, boolean a5){real.showFleetInfo(a0, a1, a2, a3, a4, a5);}
 @Override public void finishFadeFast(){real.finishFadeFast();}
 @Override public void saveCurrentVisual(){real.saveCurrentVisual();}
 @Override public void restoreSavedVisual(){real.restoreSavedVisual();}
 @Override public void closeCoreUI(){real.closeCoreUI();}
 @Override public void showPersonInfo(com.fs.starfarer.api.characters.PersonAPI a0, boolean a1, boolean a2){real.showPersonInfo(a0, a1, a2);}
 @Override public void showThirdPerson(com.fs.starfarer.api.characters.PersonAPI a0){real.showThirdPerson(a0);}
 @Override public void hideThirdPerson(){real.hideThirdPerson();}
 @Override public void showCore(com.fs.starfarer.api.campaign.CoreUITabId a0, com.fs.starfarer.api.campaign.SectorEntityToken a1, java.lang.Object a2, com.fs.starfarer.api.campaign.CoreInteractionListener a3){real.showCore(a0, a1, a2, a3);}
 @Override public void showCore(com.fs.starfarer.api.campaign.CoreUITabId a0, com.fs.starfarer.api.campaign.SectorEntityToken a1, java.lang.Object a2, com.fs.starfarer.api.campaign.CampaignUIAPI.CoreUITradeMode a3, com.fs.starfarer.api.campaign.CoreInteractionListener a4){real.showCore(a0, a1, a2, a3, a4);}
 @Override public void showMapMarker(com.fs.starfarer.api.campaign.SectorEntityToken a0, java.lang.String a1, java.awt.Color a2, boolean a3, java.lang.String a4, java.lang.String a5, java.util.Set<java.lang.String> a6){real.showMapMarker(a0, a1, a2, a3, a4, a5, a6);}
 @Override public void removeMapMarkerFromPersonInfo(){real.removeMapMarkerFromPersonInfo();}
 @Override public void showFirstPerson(){real.showFirstPerson();}
 @Override public void hideFirstPerson(){real.hideFirstPerson();}
 @Override public void showLargePlanet(com.fs.starfarer.api.campaign.SectorEntityToken a0){real.showLargePlanet(a0);}
 @Override public boolean isShowingPersonInfo(com.fs.starfarer.api.characters.PersonAPI a0){return real.isShowingPersonInfo(a0);}
}
