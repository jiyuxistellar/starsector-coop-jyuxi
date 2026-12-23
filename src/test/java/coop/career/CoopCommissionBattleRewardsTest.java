package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.combat.ShipAPI.HullSize;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.util.MutableValue;
import coop.combat.CoopBattleEntityId;
import coop.compat.CoopNexCommandLedger;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class CoopCommissionBattleRewardsTest {
    @SuppressWarnings("unchecked")
    private static Map<String,Object> reload(Map<String,Object> data) {
        var xs=new com.thoughtworks.xstream.XStream(new com.thoughtworks.xstream.io.xml.DomDriver());
        return (Map<String,Object>)xs.fromXML(xs.toXML(data));
    }
    private static Map<String,Object> sealAndConfirm() {
        var r=new Rig();
        CoopEncounterRounds.seal(r.save,"guest-round","","A","A",Set.of("A","B"),Set.of("target"));
        var rewards=new CoopCommissionBattleRewards.DelegatedRewards(
                new CoopCommissionBattleRewards.DelegatedTarget("pirates",Map.of("ship",HullSize.FRIGATE)),
                Map.of("ship",new CoopRegionalBounties.Loss(1f,4.5f)),
                List.of(new CoopRegionalBounties.Quote("ended","navy","CONTACT",190f,List.of("a","b","c"))),
                CoopCommerceRetaliation.Kind.OTHER);
        CoopDelegatedRewardBasis.freeze(r.save,"guest-round","target","A","H","permit",rewards,500f);
        assertThrows(IllegalStateException.class,()->CoopDelegatedRewardBasis.freeze(r.save,"guest-round","target","A","H","permit",rewards,750f));
        CoopEncounterRounds.confirmCasualties(r.save,"guest-round","A","target",20L,Set.of("ship"));
        CoopDelegatedRewardBasis.witness(r.save,"guest-round","target","A","H","permit","navy"::equals);
        r.contract("A","replacement","neutral",30);
        CoopDelegatedRewardBasis.witness(r.save,"guest-round","target","A","H","permit",id->fail("repriced"));
        return reload(r.save);
    }
    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(booleans={true,false})
    void restoredPriceSettlesOneOriginalEffectAcrossTwoColdReads(boolean earlyReturn) {
        var previous=com.fs.starfarer.api.Global.getSettings();
        try {
            com.fs.starfarer.api.Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            verifyPersonalPayment(earlyReturn);
        } finally {com.fs.starfarer.api.Global.setSettings(previous);}
    }
    private static void verifyPersonalPayment(boolean earlyReturn) {
        var data=sealAndConfirm();
        if (earlyReturn) CoopEncounterRounds.settleCasualtyReturn(data,"guest-round","A","target");
        var wallet=new MutableValue(10f);
        var receiver=receiver(wallet);
        var guest=new LinkedHashMap<String,Object>();
        String effectId=null;
        for(int repeat=0;repeat<2;repeat++) {
            var copy=reload(data);
            var sector=api(com.fs.starfarer.api.campaign.SectorAPI.class,k->k.equals("getPersistentData")?copy:null);
            assertTrue(CoopDelegatedRewardBasis.ready(copy,"guest-round","target","A","H","permit"));
            CoopDelegatedRewardBasis.record(sector,"guest-round","target","A","H","permit",Map.of("ship",source("A")));
            var transfers=new CareerTransfers(copy,"new-host");
            if (!earlyReturn && repeat==0) assertTrue(transfers.pending("A").isEmpty());
            CoopEncounterRounds.settleCasualtyReturn(copy,"guest-round","A","target");
            var pending=transfers.pending("A");
            assertEquals(1,pending.size());
            var effect=pending.get(0);
            if (repeat==0) effectId=effect.id();else assertEquals(effectId,effect.id());
            assertEquals(500,effect.quantity());
            assertTrue(transfers.pending("B").isEmpty());
            var local=new CareerTransfers(guest,"scope");
            assertEquals("REFUSED",local.apply("C",effect,receiver));
            assertEquals("APPLIED",local.apply("A",effect,receiver));
            assertEquals(510f,wallet.get());
            if (repeat==1) {
                transfers.acknowledge("A",effect.id(),"APPLIED");assertTrue(transfers.pending("A").isEmpty());
            }
            data=copy;guest=new LinkedHashMap<>(reload(guest));
        }
        System.out.println("R03 CREDIT earlyReturn="+earlyReturn+" wallet=10->510 deliveries=2 credits=1");
    }
    @Test void wrongTargetHostOrContractAndMissingOrConflictingRecordsAreNotRepriced() {
        var data=sealAndConfirm();
        assertFalse(CoopDelegatedRewardBasis.ready(data,"guest-round","other","A","H","permit"));
        assertFalse(CoopDelegatedRewardBasis.ready(data,"guest-round","target","A","C","permit"));
        assertFalse(CoopDelegatedRewardBasis.ready(data,"guest-round","target","A","H","other"));
        for (var key:List.of(CoopDelegatedRewardBasis.TERMS,CoopDelegatedRewardBasis.ELIGIBLE)) {
            var rows=CareerBoard.table(data,key);
            var old=rows.remove("guest-round");
            assertFalse(CoopDelegatedRewardBasis.ready(data,"guest-round","target","A","H","permit"));
            rows.put("guest-round",old+"x");
            assertFalse(CoopDelegatedRewardBasis.ready(data,"guest-round","target","A","H","permit"));
            rows.put("guest-round",old);
            assertTrue(CoopDelegatedRewardBasis.ready(data,"guest-round","target","A","H","permit"));
        }
        CareerBoard.table(data,"commissionVictoryContracts").clear();
        assertFalse(CoopDelegatedRewardBasis.ready(data,"guest-round","target","A","H","permit"));
        assertTrue(new CareerTransfers(data,"new-host").pending("A").isEmpty());
    }
    @Test void delegatedAuthorityIsAnIndependentGuestAndUsesOnlyTheFrozenNativeTargetRoster() {
        var r = new Rig();
        CoopEncounterRounds.seal(r.save, "guest-round", "", "A", "A", Set.of("A", "B"), Set.of("target"));
        var confirmation = CoopEncounterRounds.confirmCasualties(r.save, "guest-round", "A", "target", 20L,
                Set.of("pinned", "new-victim", "wrong-owner"));
        var frozen = Map.of("pinned", HullSize.CAPITAL_SHIP, "wrong-owner", HullSize.CRUISER);
        CoopCommissionBattleRewards.recordConfirmed(r.save, confirmation, r.enemy, frozen,
                Map.of("pinned", source("A"), "new-victim", source("A"), "wrong-owner", source("H")),
                "H", faction -> "navy".equals(faction) ? r.hostile : r.neutral, size -> 2500f);
        assertTrue(r.hostTransfers.pending("A").isEmpty());
        CoopEncounterRounds.settleCasualtyReturn(r.save, "guest-round", "A", "target");
        assertEquals(List.of(2500), r.hostTransfers.pending("A").stream().map(CareerTransfers.Effect::quantity).toList());
        assertTrue(r.hostTransfers.pending("H").isEmpty());
    }
    @Test void onlyTheActualOwnerWithTheFrozenContractGetsCreditsOnceAfterAnAuthenticatedReturn() {
        var r = new Rig();
        var one = member("frigate", HullSize.FRIGATE);
        var two = member("capital", HullSize.CAPITAL_SHIP);
        var other = member("other", HullSize.FRIGATE);
        var unproven = member("unproven", HullSize.FRIGATE);
        var nativeHost = member("host-native", HullSize.FRIGATE);
        var proof = r.confirm(Set.of(one.getId(), two.getId(), other.getId(), unproven.getId(), nativeHost.getId()));
        r.contract("A", "replacement", "neutral", 20);
        r.contract("C", "late-signer", "navy", 21);
        var members = List.of(one, two, other, unproven, nativeHost);
        r.record(proof, members, Map.of(one, source("A"), two, source("A"), other, source("B"), nativeHost, source("H"),
                member("unproven", HullSize.FRIGATE), source("C")));
        assertTrue(r.hostTransfers.pending("A").isEmpty());
        assertNull(CoopEncounterRounds.settleCasualtyReturn(r.save, "round", "B", "target"));
        assertTrue(r.hostTransfers.pending("A").isEmpty());

        var reloaded = new LinkedHashMap<>(r.save);
        var transfers = new CareerTransfers(reloaded, "host-reopened");
        assertTrue(CoopEncounterRounds.settleCasualtyReturn(reloaded, "round", "H", "target").returnSettled());
        CoopEncounterRounds.settleCasualtyReturn(reloaded, "round", "H", "target");
        assertEquals(1, transfers.pending("A").size());
        assertTrue(transfers.pending("B").isEmpty());
        assertTrue(transfers.pending("C").isEmpty());
        assertTrue(transfers.pending("H").isEmpty());
        var effect = transfers.pending("A").get(0);
        assertEquals(3000, effect.quantity());

        var guestSave = new LinkedHashMap<String, Object>();
        var ownerWallet = new MutableValue(10f);
        CampaignFleetAPI receiver = receiver(ownerWallet);
        assertEquals("REFUSED", new CareerTransfers(guestSave, "scope").apply("B", effect, receiver));
        assertEquals("APPLIED", new CareerTransfers(guestSave, "scope").apply("A", effect, receiver));
        assertEquals("APPLIED", new CareerTransfers(new LinkedHashMap<>(guestSave), "scope").apply("A", effect, receiver));
        assertEquals(3010f, ownerWallet.get());
        transfers.acknowledge("B", effect.id(), "APPLIED");
        assertEquals("PENDING", transfers.status(effect.id()));
        transfers.acknowledge("A", effect.id(), "APPLIED");
        assertTrue(transfers.pending("A").isEmpty());
    }

    @Test void anOutsiderCannotClaimARealLossAndDuplicateNativeMemberIdsFailClosed() {
        var r = new Rig();
        var enemy = member("enemy", HullSize.FRIGATE);
        var duplicate = member("enemy", HullSize.CAPITAL_SHIP);
        var other = member("other", HullSize.CAPITAL_SHIP);
        var proof = r.confirm(Set.of(enemy.getId(), other.getId()));
        r.record(proof, List.of(enemy, duplicate, other), Map.of(enemy, source("A"), other, source("outside")));
        CoopEncounterRounds.settleCasualtyReturn(r.save, "round", "H", "target");
        assertTrue(r.hostTransfers.pending("A").isEmpty());
        assertTrue(r.hostTransfers.pending("outside").isEmpty());
    }

    static CoopBattleEntityId source(String player) { return new CoopBattleEntityId(player, "verified-member"); }

    static FleetMemberAPI member(String id, HullSize size) {
        var hull = api(ShipHullSpecAPI.class, method -> method.equals("getHullSize") ? size : null);
        return api(FleetMemberAPI.class, method -> switch (method) {
            case "getId" -> id;
            case "getHullSpec" -> hull;
            default -> null;
        });
    }

    private static CampaignFleetAPI receiver(MutableValue credits) {
        var cargo = api(CargoAPI.class, method -> method.equals("getCredits") ? credits : null);
        var fleet = api(FleetDataAPI.class, method -> null);
        return api(CampaignFleetAPI.class, method -> switch (method) {
            case "getCargo" -> cargo;
            case "getFleetData" -> fleet;
            default -> null;
        });
    }

    static final class Rig {
        final Map<String, Object> save = new LinkedHashMap<>();
        final CareerTransfers hostTransfers = new CareerTransfers(save, "host");
        final FactionAPI enemy = api(FactionAPI.class, method -> method.equals("isPlayerFaction") ? false : null);
        final FactionAPI hostile = api(FactionAPI.class, method -> method.equals("isHostileTo") ? true : null);
        final FactionAPI neutral = api(FactionAPI.class, method -> method.equals("isHostileTo") ? false : null);

        Rig() {
            contract("A", "original", "navy", 10);
            contract("B", "neutral", "neutral", 12);
            contract("H", "host", "navy", 3);
            contract("outside", "third", "navy", 5);
            CoopEncounterRounds.seal(save, "round", "", "A", "H", Set.of("H", "A", "B", "C"), Set.of("target"));
        }

        void contract(String player, String id, String faction, long started) {
            CareerBoard.table(save, "commissions").put(player,
                    CoopNexCommandLedger.json(Map.of("id", id, "faction", faction, "started", started)));
        }

        CoopEncounterRounds.Casualties confirm(Set<String> members) {
            return CoopEncounterRounds.confirmCasualties(save, "round", "H", "target", 20L, members);
        }

        void record(CoopEncounterRounds.Casualties proof, List<FleetMemberAPI> members,
                    Map<FleetMemberAPI, CoopBattleEntityId> observations) {
            CoopCommissionBattleRewards.record(save, proof, enemy, members, observations,
                    faction -> "navy".equals(faction) ? hostile : neutral,
                    size -> size == HullSize.CAPITAL_SHIP ? 2500f : 500f);
        }
    }

    private static <T> T api(Class<T> type, Function<String, Object> methods) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type },
                (target, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(target);
                    case "equals" -> target == args[0];
                    case "toString" -> type.getSimpleName();
                    default -> methods.apply(method.getName());
                }));
    }
}
