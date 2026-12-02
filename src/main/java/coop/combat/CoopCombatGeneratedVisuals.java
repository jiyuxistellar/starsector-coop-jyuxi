package coop.combat;

import java.util.*;

/** Exact RC8 null-slot spawners, derived from the shipped weapon/projectile definitions. */
final class CoopCombatGeneratedVisuals {
    private static final Map<String,List<String>> SPAWNERS=Map.ofEntries(
        Map.entry("minelayer_mine",List.of("minelayer1")),
        Map.entry("minelayer_mine_heavy",List.of("minelayer2")),
        Map.entry("riftbeam_minelayer_mine",List.of("riftbeam_minelayer")),
        Map.entry("riftcascade_minelayer_mine",List.of("riftcascade_minelayer")),
        Map.entry("riftlance_minelayer_mine",List.of("riftlance_minelayer")),
        Map.entry("rift_lightning_minelayer_mine",List.of("rift_lightning_minelayer")),
        Map.entry("flare_standard",List.of("flarelauncher1")),
        Map.entry("flare_fighter",List.of("flarelauncher2","flarelauncher21")),
        Map.entry("flare_seeker",List.of("flarelauncher3")),
        Map.entry("mote",List.of("motelauncher")),Map.entry("mote_hf",List.of("motelauncher_hf")),
        Map.entry("orion_device_bomb",List.of("od_bomblauncher")),
        Map.entry("nova_burst_bomb",List.of("nb_bomblauncher")),
        Map.entry("canister_flak_proj",List.of("canister_flak"))
    );
    static String sourceWeapon(CoopCombatAuthorityFrame.EntityState state){
        if(!CoopCombatEntityStream.transientKind(state.kind())||!state.sourceSlotId().isEmpty())return null;
        var matches=SPAWNERS.get(state.specId());if(matches==null)return null;
        if(!state.sourceWeaponId().isEmpty())return matches.contains(state.sourceWeaponId())?state.sourceWeaponId():null;
        // An ambiguous spec requires the captured source weapon, never a guessed alias.
        return matches.size()==1?matches.get(0):null;
    }
    private CoopCombatGeneratedVisuals(){}
}
