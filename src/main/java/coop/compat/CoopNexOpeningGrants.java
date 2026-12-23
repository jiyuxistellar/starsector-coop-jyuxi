package coop.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.Script;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoAPI.CargoItemType;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.characters.CharacterCreationData;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec.DropData;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.SalvageEntity;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.config.CoopNexVersions;
import coop.config.CoopNexWorldgenData;
import coop.net.CoopConnectionRole;
import coop.util.CoopLog;
import exerelin.utilities.NexUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Supplier;

/** D runs the same world skip on each client. Unique physical startup grants have one authority. */
public final class CoopNexOpeningGrants {
    private static final String BASELINE = "coop.nex.initialGrantsBefore.v1";
    private static final String SETTLED = "coop.nex.initialGrantsSettled.v1";
    private static final CargoGrant JANUS = new CargoGrant(CargoItemType.SPECIAL, Items.JANUS);
    private static final CargoGrant PLANETKILLER = new CargoGrant(CargoItemType.SPECIAL, Items.PLANETKILLER);
    private static final CargoGrant GIGACANNON = new CargoGrant(CargoItemType.WEAPONS, "gigacannon");
    private static final CargoGrant KINETIC_BLASTER = new CargoGrant(CargoItemType.WEAPONS, "kineticblaster");
    private static final List<CargoGrant> CARGO = List.of(JANUS, PLANETKILLER, GIGACANNON, KINETIC_BLASTER);

    private record CargoGrant(CargoItemType type,String item) {
        Object data() { return type==CargoItemType.SPECIAL?new SpecialItemData(item,null):item; }
        float quantity(CargoAPI cargo) { return cargo.getQuantity(type,data()); }
    }
    private enum Hull {
        EXECUTOR("executor", "executor_Hull", false),
        ONSLAUGHT("onslaught_mk1", "onslaught_mk1_Ancient", true),
        SILVERLIGHT("nex_silverlight", "nex_silverlight_Ascendant", true);

        final String hull,variant;
        final boolean unique;
        Hull(String hull,String variant,boolean unique) {
            this.hull=hull;this.variant=variant;this.unique=unique;
        }
        boolean matches(FleetMemberAPI member) {
            var loadout=member.getVariant();
            if (loadout==null || member.getHullSpec()==null || !hull.equals(member.getHullSpec().getHullId())) return false;
            // The Remnant start installs a cloned Ascendant variant on the exact native reward hull.
            return unique ? loadout.hasTag(Tags.SHIP_UNIQUE_SIGNATURE) : variant.equals(loadout.getHullVariantId());
        }
    }

    private record Grants(Map<CargoGrant,Integer> quantities,Set<Hull> hulls) {}

    public static void schedule(CharacterCreationData data,CoopConnectionRole role) {
        try {
            if (enabled()) addStartingScript(data,role);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNexOpeningGrants.class,"Could not register the initial Nex D fleet capture",ex);
        }
    }

    static void addStartingScript(CharacterCreationData data,CoopConnectionRole role) {
        if (data==null || (role!=CoopConnectionRole.HOST && role!=CoopConnectionRole.GUEST)
                || data.getScripts().stream().anyMatch(CaptureBaseline.class::isInstance)) return;
        data.addScript(new CaptureBaseline(role));
    }

    /** RC8 runs these scripts after installing the actual starting fleet, before Nex post-time-pass grants. */
    private record CaptureBaseline(CoopConnectionRole role) implements Script {
        @Override public void run() {
            var sector=Global.getSector();
            if (sector==null) return;
            try {
                mark(sector,role);
            } catch (RuntimeException ex) {
                CoopLog.warn(CoopNexOpeningGrants.class,"Could not record the initial Nex D fleet",ex);
            }
        }
    }

    static void mark(SectorAPI sector,CoopConnectionRole role) {
        if (role!=CoopConnectionRole.HOST && role!=CoopConnectionRole.GUEST) return;
        var fleet=sector.getPlayerFleet();
        if (fleet==null || fleet.getId()==null || fleet.getCargo()==null || fleet.getFleetData()==null) return;
        var baseline=new LinkedHashMap<String,Float>();
        for (CargoGrant row:CARGO) baseline.put(row.item(),row.quantity(fleet.getCargo()));
        var members=fleet.getFleetData().getMembersListCopy().stream().map(FleetMemberAPI::getId).distinct().toList();
        sector.getPersistentData().putIfAbsent(BASELINE,Map.of("role",role.name(),"fleet",fleet.getId(),"members",new ArrayList<>(members),
                "cargo",baseline,"omega",omegaWeapons(fleet.getCargo())));
    }

    /** Runs only at the final new-game load, after all native post-time-pass callbacks. */
    public static void afterTimePass(SectorAPI sector) {
        try {
            if (sector==null || !enabled()) return;
            Object profile=sector.getPersistentData().get(CoopNexWorldgenProfile.PROFILE_KEY);
            if (profile instanceof String raw && !raw.startsWith("UNAVAILABLE:"))
                settle(sector,CoopNexWorldgenData.parse(raw));
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNexOpeningGrants.class,"Could not settle the proven Nex D quest skip grants",ex);
        }
    }

    /** A campaign can first become a host well after its original D story skip. */
    public static void publishHostGateAccess(SectorAPI sector) {
        try {
            if (sector==null || !enabled() || sector.getMemoryWithoutUpdate()==null || sector.getPlayerFleet()==null
                    || sector.getPlayerFleet().getCargo()==null || JANUS.quantity(sector.getPlayerFleet().getCargo())<1) return;
            Object profile=sector.getPersistentData().get(CoopNexWorldgenProfile.PROFILE_KEY);
            if (!(profile instanceof String raw) || raw.startsWith("UNAVAILABLE:")) return;
            if (grants(CoopNexWorldgenData.parse(raw)).quantities().containsKey(JANUS)) unlockGates(sector);
        } catch (RuntimeException | LinkageError malformed) {
            CoopLog.warn(CoopNexOpeningGrants.class,"Cannot verify the host's original Nex D gate grant",malformed);
        }
    }

    static void settle(SectorAPI sector,CoopNexWorldgenData profile) {
        settle(sector,profile,CoopNexOpeningGrants::nativeFragmentsWeapons);
    }

    static void settle(SectorAPI sector,CoopNexWorldgenData profile,Supplier<Map<String,Float>> fragmentsWeapons) {
        var save=sector.getPersistentData();
        if (save.containsKey(SETTLED) || !(save.get(BASELINE) instanceof Map<?,?> before)) return;
        var fleet=sector.getPlayerFleet();
        if (fleet==null || !fleet.getId().equals(before.get("fleet")) || fleet.getCargo()==null || fleet.getFleetData()==null) return;
        boolean host=CoopConnectionRole.HOST.name().equals(before.get("role"));
        if (!host && !CoopConnectionRole.GUEST.name().equals(before.get("role"))) return;
        var grants=grants(profile);
        var original=(Map<?,?>)before.get("cargo");
        var debit=new LinkedHashMap<CargoGrant,Integer>();
        boolean gates=false;
        for (var grant:grants.quantities().entrySet()) {
            float quantity=grant.getKey().quantity(fleet.getCargo());
            float base=((Number)original.get(grant.getKey().item())).floatValue();
            float difference=quantity-base;
            if (!Float.isFinite(difference) || difference<1 || difference>grant.getValue() || difference!=(int)difference) continue;
            if (host) {
                if (grant.getKey().equals(JANUS)) {
                    gates=true;
                    if (quantity>1 && difference>1) debit.put(JANUS,(int)difference-1);
                }
            } else debit.put(grant.getKey(),(int)difference);
        }
        if (!host && chosen(profile,"nex_remnant","nex_fragments") && before.get("omega") instanceof Map<?,?> originalOmega
                && sector.getMemoryWithoutUpdate()!=null && sector.getMemoryWithoutUpdate().getBoolean("$nex_remFragments_missionCompleted")) {
            for (var reward:fragmentsWeapons.get().entrySet()) {
                var item=new CargoGrant(CargoItemType.WEAPONS,reward.getKey());
                float initial=originalOmega.get(item.item()) instanceof Number number ? number.floatValue() : 0f;
                float added=item.quantity(fleet.getCargo())-initial;
                // A fixed seed also captures the native easy-mode salvage multiplier and exact weapon IDs.
                if (added>0 && added==reward.getValue() && added==(int)added) debit.put(item,(int)added);
            }
        }

        var duplicateShips=host?List.<FleetMemberAPI>of():copies(fleet,grants.hulls(),(List<?>)before.get("members"));
        if (fleet.getFleetData().getMembersListCopy().size()==duplicateShips.size() && !duplicateShips.isEmpty()) return;
        transact(fleet,debit,duplicateShips);
        if (host && gates && sector.getMemoryWithoutUpdate()!=null) unlockGates(sector);
        save.put(SETTLED,Map.of("role",before.get("role"),"gates",gates,
                "ships",new ArrayList<>(duplicateShips.stream().map(FleetMemberAPI::getId).toList()),
                "cargo",new ArrayList<>(debit.keySet().stream().map(CargoGrant::item).toList())));
        save.remove(BASELINE);
    }

    private static void unlockGates(SectorAPI sector) {
        // Native gate permissions recognize the Janus device. Co-op replicates the resulting flags.
        var memory=sector.getMemoryWithoutUpdate();
        memory.set(GateEntityPlugin.GATES_ACTIVE,true);
        memory.set(GateEntityPlugin.PLAYER_CAN_USE_GATES,true);
    }

    private static boolean enabled() {
        if (Global.getSettings()==null || Global.getSettings().getModManager()==null) return false;
        var runtime=CoopNexerelinCompat.inspect(Global.getSettings().getModManager());
        return runtime.enabled() && runtime.dependenciesPresent()
                && "0.12.2d".equals(CoopNexVersions.identity(runtime.nexerelin().version()));
    }

    private static Grants grants(CoopNexWorldgenData profile) {
        var cargo=new LinkedHashMap<CargoGrant,Integer>();
        var hulls=new HashSet<Hull>();
        boolean corvus=Long.valueOf(1L).equals(profile.fields().get("corvusMode"));
        int janus=(!corvus || Long.valueOf(1L).equals(profile.fields().get("skipStory"))?1:0)
                +(chosen(profile,"galatiaAcademy","atTheGates")?1:0);
        if (janus>0) cargo.put(JANUS,janus);
        int planetkillers=(chosen(profile,"misc","scytheOfOrion")?1:0)
                +(chosen(profile,"nex_remnant","nex_salvation")?1:0);
        if (planetkillers>0) cargo.put(PLANETKILLER,planetkillers);
        if (corvus && chosen(profile,"sindrianDiktat","usurpers")) {
            hulls.add(Hull.EXECUTOR);
            cargo.put(GIGACANNON,1);
            cargo.put(KINETIC_BLASTER,3);
        }
        if (chosen(profile,"galatiaAcademy","abyssalSpaceOddity")) hulls.add(Hull.ONSLAUGHT);
        if (chosen(profile,"nex_remnant","nex_salvation")) hulls.add(Hull.SILVERLIGHT);
        return new Grants(cargo,hulls);
    }

    private static boolean chosen(CoopNexWorldgenData profile,String chain,String quest) {
        return profile.questsRecorded() && profile.quests().get(chain) instanceof Map<?,?> flags
                && Long.valueOf(1L).equals(flags.get(quest));
    }

    private static Map<String,Float> omegaWeapons(CargoAPI cargo) {
        var result=new LinkedHashMap<String,Float>();
        var stacks=cargo.getStacksCopy();
        if (stacks==null) return result;
        for (var stack:stacks) {
            if (stack==null || !stack.isWeaponStack() || !Float.isFinite(stack.getSize()) || stack.getSize()<=0) continue;
            var spec=stack.getWeaponSpecIfWeapon();
            if (spec!=null && spec.getWeaponId()!=null && spec.hasTag(Tags.OMEGA)) result.merge(spec.getWeaponId(),stack.getSize(),Float::sum);
        }
        return result;
    }

    private static Map<String,Float> nativeFragmentsWeapons() {
        var small=new DropData();
        small.group="omega_weapons_small";
        small.chances=3;
        var medium=new DropData();
        medium.group="omega_weapons_medium";
        medium.chances=1;
        var awarded=SalvageEntity.generateSalvage(new Random(NexUtils.getStartingSeed()),1f,1f,1f,null,List.of(small,medium));
        return omegaWeapons(awarded);
    }

    private static List<FleetMemberAPI> copies(CampaignFleetAPI fleet,Set<Hull> allowed,List<?> original) {
        var result=new ArrayList<FleetMemberAPI>();
        var added=fleet.getFleetData().getMembersListCopy().stream().filter(member->!original.contains(member.getId())).toList();
        for (var hull:allowed) {
            var matches=added.stream().filter(hull::matches).toList();
            if (matches.size()==1) result.add(matches.get(0));
        }
        return result;
    }

    private static void transact(CampaignFleetAPI fleet,Map<CargoGrant,Integer> debit,List<FleetMemberAPI> ships) {
        var cargo=fleet.getCargo();
        var data=fleet.getFleetData();
        var flagship=fleet.getFlagship();
        var prior=new LinkedHashMap<CargoGrant,Float>();
        for (var row:debit.entrySet()) prior.put(row.getKey(),row.getKey().quantity(cargo));
        try {
            for (var row:debit.entrySet()) {
                var item=row.getKey();
                if (!cargo.removeItems(item.type(),item.data(),row.getValue()) || item.quantity(cargo)!=prior.get(item)-row.getValue())
                    throw new IllegalStateException("Nex D opening cargo changed");
            }
            for (var ship:ships) {
                data.removeFleetMember(ship);
                if (data.getMembersListCopy().contains(ship)) throw new IllegalStateException("Nex D opening hull remained in fleet");
            }
            if (!ships.isEmpty()) data.ensureHasFlagship();
        } catch (RuntimeException failure) {
            for (var row:prior.entrySet()) {
                var item=row.getKey();
                float missing=row.getValue()-item.quantity(cargo);
                if (missing>0) cargo.addItems(item.type(),item.data(),missing);
            }
            for (var ship:ships) if (!data.getMembersListCopy().contains(ship)) data.addFleetMember(ship);
            if (flagship!=null) data.setFlagship(flagship);
            throw failure;
        }
    }

    private CoopNexOpeningGrants() { }
}
