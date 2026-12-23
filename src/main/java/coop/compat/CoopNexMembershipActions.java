package coop.compat;

import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import coop.career.PersonalCommissions;
import coop.compat.CoopNexCommandLedger.Offer;
import coop.compat.CoopNexCommandLedger.PreconditionFailed;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.compat.CoopNexPublicAccess.invoke;

/** Performs the existing native alliance transactions using the authenticated player's faction. */
final class CoopNexMembershipActions {
    private static final String FORM = "ACTOR_ALLIANCE_FORM";
    private static final String FACTION_ASSET = "nex.faction.";
    private static final String JOIN = "ACTOR_ALLIANCE_JOIN";
    private static final String LEAVE = "ACTOR_ALLIANCE_LEAVE";
    private static final String ALLIANCE_MANAGER = "exerelin.campaign.AllianceManager";
    private static final String VASSAL_MANAGER = "exerelin.campaign.diplomacy.VassalManager";
    private static final String NEX_CONFIG = "exerelin.utilities.NexConfig";
    private final Supplier<SectorAPI> sectors;

    CoopNexMembershipActions(Supplier<SectorAPI> sectors) {
        this.sectors = sectors;
    }

    static boolean owned(Offer offer) {
        return FORM.equals(offer.action()) || JOIN.equals(offer.action()) || LEAVE.equals(offer.action());
    }

    List<Offer> catalogue(String owner) throws ReflectiveOperationException {
        SectorAPI sector = sectors.get();
        if (owner == null || owner.isBlank() || sector == null || sector.getPersistentData() == null) return List.of();
        String commission = PersonalCommissions.forPlayer(sector, owner);
        String factionId = commission.isEmpty() ? Factions.PLAYER : commission;
        FactionAPI faction = sector.getFaction(factionId);
        if (faction == null || !mayRepresent(factionId)) return List.of();
        if (!Boolean.TRUE.equals(CoopNexPublicAccess.staticField(type(NEX_CONFIG), "enableAlliances"))) return List.of();
        Class<?> manager = type(ALLIANCE_MANAGER);
        Object vassals = invoke(type(VASSAL_MANAGER), "getInstance");
        if (vassals == null || Boolean.TRUE.equals(invoke(vassals, "isVassal", factionId))) return List.of();
        Object membership = invoke(manager, "getFactionAlliance", factionId);
        if (membership != null) {
            if (Boolean.TRUE.equals(invoke(membership, "isPermaMember", factionId))) return List.of();
            return List.of(offer(owner, factionId, membership, LEAVE));
        }
        var result = new ArrayList<Offer>();
        Object alliances = invoke(manager, "getAllianceList");
        if (!(alliances instanceof Collection<?> rows) || rows.size() > 128) return List.of();
        for (Object alliance : rows) {
            if (Boolean.TRUE.equals(invoke(alliance, "canJoin", faction))) result.add(offer(owner, factionId, alliance, JOIN));
        }
        Object nativeManager = invoke(manager, "getManager");
        Class<?> sectorManager = type("exerelin.campaign.SectorManager");
        for (FactionAPI other : sector.getAllFactions()) {
            if (result.size() >= 128) break;
            String target = other.getId();
            if (factionId.equals(target) || Factions.NEUTRAL.equals(target) || Factions.PLAYER.equals(target)) continue;
            if (!Boolean.TRUE.equals(invoke(sectorManager, "isFactionAlive", target))
                    || !Boolean.TRUE.equals(invoke(nativeManager, "canAlly", factionId, target))) continue;
            String revision = hash(List.of(owner, factionId, target, Float.toString(faction.getRelationship(target))));
            result.add(new Offer(hash(List.of(FORM, revision)), FORM, FACTION_ASSET + target, factionId, revision,
                    "你的势力：与 " + other.getDisplayName() + " 创建联盟", "房主按两个势力当前的原生结盟资格执行"));
        }
        return List.copyOf(result);
    }

    private static boolean mayRepresent(String faction) throws ReflectiveOperationException {
        if (Factions.PLAYER.equals(faction)) return true;
        Class<?> config = type(NEX_CONFIG);
        if (Boolean.TRUE.equals(CoopNexPublicAccess.staticField(config, "factionRuler"))) return true;
        Object local = invoke(config, "getFactionConfig", faction);
        return local != null && Boolean.TRUE.equals(CoopNexPublicAccess.field(local, "isPlayerRuled"));
    }

    private static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, false, CoopNexerelinCompat.scriptClassLoader());
    }

    private static String hash(Object value) {
        return UUID.nameUUIDFromBytes(json(value).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static Offer offer(String owner, String faction, Object alliance, String action)
            throws ReflectiveOperationException {
        String uuid = (String) CoopNexPublicAccess.field(alliance, "uuId");
        if (uuid == null || uuid.isBlank()) throw new IllegalStateException("联盟身份缺失");
        String label = ((String) invoke(alliance, "getName")).replace('\n', ' ').replace('\r', ' ');
        label = label.substring(0, Math.min(200, label.length()));
        Object members = invoke(alliance, "getMembersSorted");
        if (!(members instanceof List<?> memberIds) || memberIds.size() > 128) throw new IllegalStateException("联盟成员记录无效");
        String revision = hash(List.of(owner, faction, uuid,
                memberIds.stream().map(String.class::cast).sorted().toList()));
        String title = JOIN.equals(action) ? "加入 " : "退出 ";
        return new Offer(hash(List.of(action, revision)), action, "nex.alliance." + uuid, faction, revision,
                "你的势力：" + title + label, "经房主确认后影响此势力的原生联盟成员资格");
    }

    String execute(String owner, Offer offer) throws Exception {
        final boolean current;
        try {
            current = catalogue(owner).contains(offer);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            throw new PreconditionFailed("无法验证本人当前联盟权限");
        }
        if (!current) throw new PreconditionFailed("本人委任、原生联盟或加入条件已变化，请刷新");
        Class<?> manager = type(ALLIANCE_MANAGER);
        String faction = offer.argument();
        if (FORM.equals(offer.action())) {
            String target = offer.asset().substring(FACTION_ASSET.length());
            Object created = invoke(manager, "createAlliance", faction, target);
            if (created == null || invoke(manager, "getFactionAlliance", faction) != created
                    || invoke(manager, "getFactionAlliance", target) != created) {
                throw new IllegalStateException("原生联盟成员与申请不符，请核对联盟情报");
            }
            return "本人势力已与目标势力创建联盟";
        }
        String allianceId = offer.asset().substring("nex.alliance.".length());
        Object alliance = invoke(manager, "getAllianceByUUID", allianceId);
        if (alliance == null) throw new PreconditionFailed("该联盟已不存在");
        if (JOIN.equals(offer.action())) {
            invoke(manager, "joinAllianceStatic", faction, alliance);
        } else {
            invoke(invoke(manager, "getManager"), "leaveAlliance", faction, alliance);
        }
        Object after = invoke(manager, "getFactionAlliance", faction);
        if (JOIN.equals(offer.action()) ? after != alliance : Objects.equals(after, alliance)) {
            throw new IllegalStateException("原生联盟未确认命令结果");
        }
        return JOIN.equals(offer.action()) ? "本人势力已加入联盟" : "本人势力已退出联盟";
    }
}
