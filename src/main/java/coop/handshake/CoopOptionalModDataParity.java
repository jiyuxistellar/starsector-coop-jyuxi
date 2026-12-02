package coop.handshake;

import com.fs.starfarer.api.Global;
import java.util.*;
import java.util.function.BiFunction;

/** Version-specific text-data parity for the three uploaded optional mods; no gameplay mutations. */
public final class CoopOptionalModDataParity {
 public static final String KEY = "coop-optional-text-data-v1";
 private static final Map<String,List<String>> PATHS=Map.of(
  "nexerelin",List.of(
   "data/campaign/UNGP_rules.csv",
   "data/campaign/abilities.csv",
   "data/campaign/bar_events.csv",
   "data/campaign/commodities.csv",
   "data/campaign/events.json",
   "data/campaign/market_conditions.csv",
   "data/campaign/person_missions.csv",
   "data/campaign/pings.json",
   "data/campaign/procgen/name_gen_data.csv",
   "data/campaign/reports.csv",
   "data/campaign/rules.csv",
   "data/campaign/special_items.csv",
   "data/campaign/submarkets.csv",
   "data/characters/skills/skill_data.csv",
   "data/config/LunaSettingsConfig.json",
   "data/config/chatter/boss_ships.csv",
   "data/config/contact_tag_data.json",
   "data/config/custom_entities.json",
   "data/config/exerelin/agentConfig.json",
   "data/config/exerelin/agent_steal_ship_config.csv",
   "data/config/exerelin/allianceNames.json",
   "data/config/exerelin/captured_planet_descs.csv",
   "data/config/exerelin/character_backgrounds.csv",
   "data/config/exerelin/conditions_to_commodities.csv",
   "data/config/exerelin/corvus_spawnpoints.csv",
   "data/config/exerelin/customScenarios.json",
   "data/config/exerelin/customStarts.json",
   "data/config/exerelin/diplomacyConfig.json",
   "data/config/exerelin/factionSetupDefs.json",
   "data/config/exerelin/factionTraits.json",
   "data/config/exerelin/groundBattleDefs.json",
   "data/config/exerelin/industryClassDefs.csv",
   "data/config/exerelin/industry_bonuses.csv",
   "data/config/exerelin/landmarks.csv",
   "data/config/exerelin/mercConfig.json",
   "data/config/exerelin/milestoneDefs.json",
   "data/config/exerelin/miningConfig.json",
   "data/config/exerelin/mining_resources.csv",
   "data/config/exerelin/mining_ships.csv",
   "data/config/exerelin/mining_weapons.csv",
   "data/config/exerelin/planetNames.json",
   "data/config/exerelin/questSkip.json",
   "data/config/exerelin/raid_bp_blacklist.csv",
   "data/config/exerelin/specialForcesNames.json",
   "data/config/exerelin/strategicAIConfig.json",
   "data/config/exerelinFactionConfig/ML_bounty.json",
   "data/config/exerelinFactionConfig/cabal.json",
   "data/config/exerelinFactionConfig/citadeldefenders.json",
   "data/config/exerelinFactionConfig/corvus_scavengers.json",
   "data/config/exerelinFactionConfig/darkspire.json",
   "data/config/exerelinFactionConfig/derelict.json",
   "data/config/exerelinFactionConfig/dweller.json",
   "data/config/exerelinFactionConfig/exigency.json",
   "data/config/exerelinFactionConfig/exipirated.json",
   "data/config/exerelinFactionConfig/famous_bounty.json",
   "data/config/exerelinFactionConfig/hegemony.json",
   "data/config/exerelinFactionConfig/immortallight.json",
   "data/config/exerelinFactionConfig/independent.json",
   "data/config/exerelinFactionConfig/junk_pirates.json",
   "data/config/exerelinFactionConfig/knights_of_ludd.json",
   "data/config/exerelinFactionConfig/lions_guard.json",
   "data/config/exerelinFactionConfig/luddic_church.json",
   "data/config/exerelinFactionConfig/luddic_path.json",
   "data/config/exerelinFactionConfig/metelson.json",
   "data/config/exerelinFactionConfig/mod_factions.csv",
   "data/config/exerelinFactionConfig/mysterious_contact.json",
   "data/config/exerelinFactionConfig/neutral.json",
   "data/config/exerelinFactionConfig/nex_derelict.json",
   "data/config/exerelinFactionConfig/nomads.json",
   "data/config/exerelinFactionConfig/omega.json",
   "data/config/exerelinFactionConfig/omicron_faction.json",
   "data/config/exerelinFactionConfig/pack.json",
   "data/config/exerelinFactionConfig/pbc.json",
   "data/config/exerelinFactionConfig/persean.json",
   "data/config/exerelinFactionConfig/pirates.json",
   "data/config/exerelinFactionConfig/player.json",
   "data/config/exerelinFactionConfig/poor.json",
   "data/config/exerelinFactionConfig/remnant.json",
   "data/config/exerelinFactionConfig/scavengers.json",
   "data/config/exerelinFactionConfig/shippackfaction.json",
   "data/config/exerelinFactionConfig/sindrian_diktat.json",
   "data/config/exerelinFactionConfig/sleeper.json",
   "data/config/exerelinFactionConfig/spire.json",
   "data/config/exerelinFactionConfig/syndicate_asp.json",
   "data/config/exerelinFactionConfig/templars.json",
   "data/config/exerelinFactionConfig/threat.json",
   "data/config/exerelinFactionConfig/tritachyon.json",
   "data/config/exerelinFactionConfig/unknown.json",
   "data/config/exerelinFactionConfig/wanted.json",
   "data/config/magic_achievements.csv",
   "data/config/modFiles/magicTrail_data.csv",
   "data/config/modSettings.json",
   "data/config/planets.json",
   "data/config/prism/prism_blueprints_blacklist.csv",
   "data/config/prism/prism_blueprints_values.csv",
   "data/config/prism/prism_boss_ships.csv",
   "data/config/prism/prism_factions_whitelist.csv",
   "data/config/prism/prism_ships_blacklist.csv",
   "data/config/prism/prism_weapons_blacklist.csv",
   "data/config/settings.json",
   "data/config/sounds.json",
   "data/config/version/version_checker_nex.json",
   "data/config/version/version_files.csv",
   "data/console/aliases.csv",
   "data/console/command_listeners.csv",
   "data/console/commands.csv",
   "data/hullmods/hull_mods.csv",
   "data/hulls/ship_data.csv",
   "data/lights/nex_light_data.csv",
   "data/lights/nex_tex_data.csv",
   "data/shipsystems/ship_systems.csv",
   "data/strings/descriptions.csv",
   "data/strings/strings.json",
   "data/strings/tips.json",
   "data/weapons/weapon_data.csv",
   "data/world/factions/default_fleet_type_names.json",
   "data/world/factions/default_ranks.json",
   "data/world/factions/factions.csv",
   "exerelin_config.json"
  ),
  "lw_lazylib",List.of(
   "data/config/version/version_files.csv",
   "data/console/commands.csv",
   "lazylib_settings.json"
  ),
  "MagicLib",List.of(
   "data/campaign/rules.csv",
   "data/campaign/terrain.json",
   "data/config/LunaSettings.csv",
   "data/config/LunaSettingsConfig.json",
   "data/config/custom_entities.json",
   "data/config/magic_achievements.csv",
   "data/config/modFiles/magicBounty_data.json",
   "data/config/modFiles/magicBounty_data_BLANK.json",
   "data/config/modFiles/magicBounty_data_example.json",
   "data/config/modFiles/magicBounty_data_testing.json",
   "data/config/modFiles/magicTrail_data.csv",
   "data/config/modSettings.json",
   "data/config/paintjobs/magic_paintjobs.csv",
   "data/config/paintjobs/magic_weapon_paintjobs.csv",
   "data/config/sample_modSettings.json",
   "data/config/settings.json",
   "data/config/sounds.json",
   "data/config/vayraBounties/unique_bounty_data.csv",
   "data/config/version/version_files.csv",
   "data/console/commands.csv",
   "data/hullmods/hull_mods.csv",
   "data/strings/strings.json",
   "data/world/factions/factions.csv"
  )
 );
 private CoopOptionalModDataParity(){}
 public static List<String> paths(String modId){return PATHS.getOrDefault(modId,List.of());}
 public static void capture(String modId,Map<String,String> checksums){
  if(paths(modId).isEmpty())return;
  long started=System.nanoTime();
  capture(modId,checksums,(path,id)->{
   try{return Global.getSettings().loadText(path,id);}catch(Throwable unavailable){return null;}
  });
  String digest=checksums.get(KEY);
  coop.util.CoopLog.info(CoopOptionalModDataParity.class,"Coop optional mod data parity mod="+modId
   +" files="+paths(modId).size()+" result="
   +(digest.startsWith("UNAVAILABLE:")?digest:"captured")
   +" elapsedMillis="+((System.nanoTime()-started)/1_000_000L));
 }
 static void capture(String modId,Map<String,String> checksums,BiFunction<String,String,String> loader){
  if(paths(modId).isEmpty())return;
  StringBuilder body=new StringBuilder("optional-mod-text-data-v1\n");
  for(String path:paths(modId)){
   String text=loader.apply(path,modId);
   // Keep the exact file name for unavailable resources: two unreadable sides are not verified.
   if(text==null){checksums.put(KEY,CoopChecksum.unavailable("optional-data:"+path));return;}
   body.append(path).append('\n').append(CoopChecksum.sha256Text(text.replace("\r\n","\n").replace('\r','\n'))).append('\n');
  }
  checksums.put(KEY,CoopChecksum.sha256Text(body.toString()));
 }
}
