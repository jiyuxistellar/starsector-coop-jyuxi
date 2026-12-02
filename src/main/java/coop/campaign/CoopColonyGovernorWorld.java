package coop.campaign;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.AdminData;
import com.fs.starfarer.api.characters.PersonAPI;
import coop.campaign.CoopColonyGovernanceState.Governor;
import coop.seed.CoopWorldIdentityRegistry;
import coop.util.CoopLog;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** Projects human assignments into native Market/AdminData objects. */
final class CoopColonyGovernorWorld {
    private static final String MIRROR_OWNER = "$coop_colony_governor_owner";
    private static final String MIRROR_DETAIL = "$coop_colony_governor_detail";

    private record Colony(MarketAPI market, PersonAPI admin, Governor governor, boolean protectedAdmin) {}
    private record Write(Colony colony, PersonAPI person, AdminData staff) {}

    private final Map<String, Colony> colonies = new LinkedHashMap<>();
    private final Map<MarketAPI, String> addresses = new IdentityHashMap<>();
    private final Map<String, AdminData> staff = new HashMap<>();
    private final String localId;

    CoopColonyGovernorWorld(SectorAPI sector, String localId, Predicate<String> blocked) {
        this.localId = localId;
        for (AdminData admin : sector.getCharacterData().getAdmins()) {
            PersonAPI person = admin.getPerson();
            if (person != null && person.getId() != null) staff.put(person.getId(), admin);
        }
        var index = CoopWorldIdentityRegistry.currentOrNull(sector);
        for (MarketAPI market : sector.getEconomy().getMarketsCopy()) {
            if (!market.isPlayerOwned() || !market.isInEconomy() || market.isPlanetConditionMarketOnly()
                    || blocked.test(market.getId())) continue;
            String address;
            try {
                address = index == null ? market.getId() : index.toWireMarket(market.getId());
            } catch (IllegalArgumentException unavailable) {
                continue;
            }
            if (address == null || address.isBlank()) continue;
            PersonAPI admin = market.getAdmin();
            Governor governor = governor(admin);
            boolean protectedAdmin = admin != null && !admin.isPlayer() && !admin.isDefault() && governor == null;
            colonies.put(address, new Colony(market, admin, governor, protectedAdmin));
            addresses.put(market, address);
        }
    }

    private Governor governor(PersonAPI person) {
        if (person == null || person.isPlayer() || person.isDefault() || person.isAICore()) return null;
        if (localStaff(person) != null) {
            return new Governor(localId, CoopMarketPeople.describePerson(person,
                    CoopPersonDetail.Role.ADMIN, 0, 0, 0, 0f));
        }
        var memory = person.getMemoryWithoutUpdate();
        if (memory == null || !(memory.get(MIRROR_OWNER) instanceof String owner) || owner.isBlank()
                || !(memory.get(MIRROR_DETAIL) instanceof String detail)) return null;
        try {
            return new Governor(owner, CoopColonyGovernanceState.person(detail));
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private AdminData localStaff(PersonAPI person) {
        if (person == null) return null;
        AdminData data = staff.get(person.getId());
        return data != null && data.getPerson() == person ? data : null;
    }

    Set<String> markets() {
        return colonies.keySet();
    }

    Set<String> editableMarkets() {
        Set<String> editable = new java.util.LinkedHashSet<>();
        colonies.forEach((address, colony) -> {
            if (!colony.protectedAdmin()) editable.add(address);
        });
        return editable;
    }

    Map<String, Governor> governors() {
        Map<String, Governor> result = new LinkedHashMap<>();
        colonies.forEach((id, colony) -> {
            if (colony.governor() != null) result.put(id, colony.governor());
        });
        return result;
    }

    Map<String, Governor> localGovernors() {
        Map<String, Governor> result = new LinkedHashMap<>();
        colonies.forEach((id, colony) -> {
            if (colony.governor() != null && localStaff(colony.admin()) != null) result.put(id, colony.governor());
        });
        return result;
    }

    private boolean isLocallyStaffed(Governor governor) {
        return governor != null && localId.equals(governor.owner()) && staff.containsKey(governor.person().personId());
    }

    Map<String, Governor> readLocalGovernors(Set<String> scope) {
        Map<String, Governor> result = new LinkedHashMap<>();
        for (String market : scope) {
            PersonAPI person = colonies.get(market).market().getAdmin();
            if (localStaff(person) != null) result.put(market, governor(person));
        }
        return result;
    }

    /** Prepare all target persons first, then clear every source before assigning any destination. */
    boolean apply(Map<String, Governor> placements, Set<String> scope) {
        List<Write> writes = new ArrayList<>();
        try {
            for (var entry : colonies.entrySet()) {
                Colony colony = entry.getValue();
                Governor desired = placements.get(entry.getKey());
                if (!scope.contains(entry.getKey()) || colony.protectedAdmin()) continue;
                AdminData own = isLocallyStaffed(desired) ? staff.get(desired.person().personId()) : null;
                if (own != null && outsideScope(own.getMarket(), colony.market(), scope)) continue;
                if (java.util.Objects.equals(colony.governor(), desired)
                        && (own == null || own.getPerson() == colony.admin() && own.getMarket() == colony.market())) continue;
                PersonAPI admin = desired == null ? null : own == null ? mirror(desired) : own.getPerson();
                writes.add(new Write(colony, admin, own));
            }
            return applyWrites(writes);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopColonyGovernorWorld.class, "Failed to prepare or apply colony governors", ex);
            return false;
        }
    }

    private boolean outsideScope(MarketAPI origin, MarketAPI target, Set<String> scope) {
        if (origin == null || origin == target) return false;
        String address = addresses.get(origin);
        return address == null || !scope.contains(address);
    }

    private static PersonAPI mirror(Governor governor) {
        PersonAPI person = CoopMarketPeople.createPerson(governor.person());
        var memory = person.getMemoryWithoutUpdate();
        memory.set(MIRROR_OWNER, governor.owner());
        memory.set(MIRROR_DETAIL, governor.person().encode());
        return person;
    }

    private boolean applyWrites(List<Write> writes) {
        if (writes.isEmpty()) return true;
        Map<AdminData, MarketAPI> pointers = new LinkedHashMap<>();
        for (Write write : writes) {
            rememberPointer(pointers, localStaff(write.colony().admin()));
            rememberPointer(pointers, write.staff());
        }
        try {
            for (Write write : writes) write.colony().market().setAdmin(null);
            for (Write write : writes) {
                MarketAPI market = write.colony().market();
                if (write.person() != null) market.setAdmin(write.person());
                else market.getAdmin(); // Let vanilla restore the player and their colony skills.
                if (write.staff() != null) write.staff().setMarket(market);
            }
            return true;
        } catch (RuntimeException | LinkageError failure) {
            for (Write write : writes) {
                try { write.colony().market().setAdmin(write.colony().admin()); }
                catch (RuntimeException | LinkageError rollback) {
                    if (failure != rollback) failure.addSuppressed(rollback);
                }
            }
            pointers.forEach(AdminData::setMarket);
            throw failure;
        }
    }

    private static void rememberPointer(Map<AdminData, MarketAPI> pointers, AdminData admin) {
        if (admin != null) pointers.put(admin, admin.getMarket());
    }
}
