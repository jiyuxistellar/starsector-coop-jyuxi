package coop.rewards;

import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import coop.rewards.CoopRewardJson.ObjectValue;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Proposed .73 acceptance tests. Compiled against the unchanged delivered .72 JAR. */
class CoopRepairReadiness273Test {
    static final class Hull {
        float hull = .4f, raw = .01f, cap = .7f, crew = 1f;
        Float override;
        boolean armor = true, crWriteWorks = true, crThrowsAfterPartialWrite, mothballed;
        String memberId, shipName;
        int crWrites, overrideWrites, repairs, statUpdates;
        final FleetMemberAPI member;
        final RepairTrackerAPI tracker;
        Hull(String id) {
            memberId=id; shipName=id;
            var template = ship();
            var status = api(FleetMemberStatusAPI.class, (method, a) -> switch (method) {
                case "getNumStatuses" -> 1;
                case "getHullFraction" -> hull;
                case "needsRepairs" -> hull < .9999f || armor;
                case "getArmorDamageTaken" -> armor ? 20f : 0f;
                case "repairFully" -> { hull = 1; armor = false; repairs++; yield null; }
                default -> null;
            });
            tracker = api(RepairTrackerAPI.class, (method, a) -> switch (method) {
                case "getBaseCR" -> raw;
                case "getMaxCR" -> cap;
                case "getCR" -> override == null ? raw * crew : override;
                case "setCR" -> { crWrites++; if(crThrowsAfterPartialWrite){raw=.3f;throw new IllegalStateException("native CR mutation then throw");} if (crWriteWorks) raw = (float) a[0]; yield null; }
                case "setCROverride" -> { overrideWrites++; override = (Float) a[0]; yield null; }
                case "isMothballed", "isCrashMothballed" -> mothballed;
                default -> null;
            });
            member = api(FleetMemberAPI.class, (method, a) -> switch (method) {
                case "getId" -> memberId;
                case "getShipName" -> shipName;
                case "setId" -> {memberId=(String)a[0];yield null;}
                case "setShipName" -> {shipName=(String)a[0];yield null;}
                case "getStatus" -> status;
                case "getRepairTracker" -> tracker;
                case "getHullSpec" -> template.getHullSpec();
                case "getVariant" -> template.getVariant();
                case "isMothballed", "isCrashMothballed" -> mothballed;
                case "getCrewFraction" -> crew;
                case "setStatUpdateNeeded" -> { statUpdates++; yield null; }
                default -> null;
            });
        }
    }

    static List<ObjectValue> pools(Rig r) {
        var stored = r.host.saved.get("coop.sharedRewardPools.v1");
        if (!(stored instanceof Map<?,?> map)) return List.of();
        return map.values().stream().map(value -> new ObjectValue(value.toString())).toList();
    }

    @Test void selectedRepairRestoresActualRawCapAndHullArmor() {
        var h = new Hull("selected");
        var result = CoopSelectedShipRepair.restore(h.member);
        assertTrue(result.complete(), result.reason());
        assertEquals(1f, h.hull);
        assertFalse(h.armor);
        assertEquals(.7f, h.raw, "repair must include readiness, with this hull's .70 native cap");
        assertTrue(h.statUpdates > 0);
    }

    @Test void crewAndTemporaryOverrideArePreservedWhileRawCrRecovers() {
        var h = new Hull("undercrew");
        h.cap = .55f; h.crew = .5f; h.override = .12f;
        assertTrue(CoopSelectedShipRepair.restore(h.member).complete());
        assertEquals(.55f, h.raw);
        assertEquals(.12f, h.tracker.getCR());
        assertEquals(0, h.overrideWrites);
        h.override = null;
        assertEquals(.275f, h.tracker.getCR());
        h.crew = 1;
        assertEquals(.55f, h.tracker.getCR());
    }

    @Test void fullHullWithOnlyCrDamageIsOfferedAndSelectedThroughProductionService() {
        try (var r = new Rig()) {
            var h = new Hull("readiness-only"); h.hull = 1; h.armor = false;
            r.host.ships.add(h.member);
            r.h.captureDamagedFleetRepairs(Set.of(r.hs.localPlayerId()), "cr-only-encounter");
            assertEquals(1, pools(r).size(), "CR-only survivors must not disappear from the form");
            var pool = pools(r).get(0);
            String item = pool.getJSONArray("items").getJSONObject(0).getString("id");
            assertEquals(.01f, h.raw, "offering cannot heal before owner choice");
            r.claim(r.hs.localPlayerId(), pool.getString("id"), Set.of(item));
            assertEquals(.7f, h.raw);
        }
    }

    @Test void noOpCrSetterCannotSealRepairAsCompleted() {
        var h = new Hull("native-no-op"); h.crWriteWorks = false;
        assertFalse(CoopSelectedShipRepair.restore(h.member).complete(),
                "read back raw CR before the service may seal APPLIED");
    }

    @Test void aboveCapRawCrIsNeverReducedAndZeroNativeCapIsLegitimate() {
        var h = new Hull("above-cap"); h.raw = .8f; h.cap = .5f;
        assertTrue(CoopSelectedShipRepair.restore(h.member).complete());
        assertEquals(.8f, h.raw);
        var zero = new Hull("zero-cap"); zero.raw = 0; zero.cap = 0;
        assertTrue(CoopSelectedShipRepair.restore(zero.member).complete());
        assertEquals(0f, zero.raw);
    }

    @Test void explicitDeclineCannotRepairOrCreateAnyMember() {
        try (var r = new Rig()) {
            var h = new Hull("declined"); r.host.ships.add(h.member);
            r.h.captureDamagedFleetRepairs(Set.of(r.hs.localPlayerId()), "decline-encounter");
            var pool = pools(r).get(0);
            r.claim(r.hs.localPlayerId(), pool.getString("id"), Set.of());
            r.h.tick();
            assertEquals(.4f, h.hull);
            assertEquals(.01f, h.raw);
            assertEquals(0, h.repairs);
            assertEquals(List.of(h.member), r.host.ships);
        }
    }

    @Test void selectedHostAndGuestRepairsStayOwnerScopedAndCompletedReceiptNeverHealsLaterDamage() {
        try (var r = new Rig()) {
            var host = new Hull("host-original"); var guest = new Hull("guest-original");
            r.host.ships.addAll(List.of(host.member, guest.member)); r.guest.ships.add(guest.member);
            r.h.setRecoveryOwner(member -> member == guest.member
                    ? new CoopSharedRewardService.RecoveryOwner(r.gs.localPlayerId(), "guest-original")
                    : new CoopSharedRewardService.RecoveryOwner(r.hs.localPlayerId(), "host-original"));
            var players = Set.of(r.hs.localPlayerId(), r.gs.localPlayerId());
            r.h.captureDamagedFleetRepairs(players, "owner-isolation"); var pool=pools(r).get(0);
            var rows=pool.getJSONArray("items"); String hostItem="",guestItem="";
            for(int i=0;i<rows.length();i++){var row=rows.getJSONObject(i);if(row.getString("fixedOwner").equals(r.hs.localPlayerId()))hostItem=row.getString("id");else guestItem=row.getString("id");}
            String chosenHost=hostItem,chosenGuest=guestItem;
            assertThrows(IllegalArgumentException.class,()->r.h.submitChoice(pool.getString("id"),Set.of(chosenGuest)));
            r.claim(r.hs.localPlayerId(),pool.getString("id"),Set.of(chosenHost));
            assertEquals(.01f,host.raw,"shared form remains pending until each participant decides");
            r.claim(r.gs.localPlayerId(),pool.getString("id"),Set.of());
            assertEquals(.7f,host.raw);assertEquals(.01f,guest.raw);
            host.raw=.02f;host.hull=.5f;
            new CoopSharedRewardService(r.hn,r.hs).tick();
            assertEquals(.02f,host.raw);assertEquals(.5f,host.hull);
            assertEquals(.4f,guest.hull);
        }
    }

    @Test void mothballReadinessStateIsNotChangedByHullRepair() {
        var h=new Hull("mothballed");h.raw=0;h.mothballed=true;
        assertTrue(CoopSelectedShipRepair.restore(h.member).complete());
        assertEquals(1f,h.hull);assertEquals(0f,h.raw);assertTrue(h.mothballed);
    }

    @Test void actualShippedRepairTrackerUsesNativeStatCapAndKeepsNativeOverride() throws Exception {
        var unsafeField=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");unsafeField.setAccessible(true);
        var unsafe=(sun.misc.Unsafe)unsafeField.get(null);
        var memberType=Class.forName("com.fs.starfarer.campaign.fleet.FleetMember");
        var statsField=memberType.getDeclaredField("stats");
        var statsType=statsField.getType();
        Object stats=unsafe.allocateInstance(statsType);
        // Native MaxCombatReadiness is a MutableStat. Initialize scalar stats,
        // without constructing a campaign, hull, textures or another tracker.
        for(var field:statsType.getDeclaredFields())if(field.getType()==com.fs.starfarer.api.combat.MutableStat.class){field.setAccessible(true);field.set(stats,new com.fs.starfarer.api.combat.MutableStat(.55f));}
        Object nativeMember=unsafe.allocateInstance(memberType);
        statsField.setAccessible(true);statsField.set(nativeMember,stats);
        var trackerType=Class.forName("com.fs.starfarer.campaign.fleet.RepairTracker");
        Object nativeTracker=trackerType.getConstructor(memberType).newInstance(nativeMember);
        var tracker=(RepairTrackerAPI)nativeTracker;tracker.setCR(.01f);
        trackerType.getMethod("setCROverride",Float.class).invoke(nativeTracker,.13f);
        var h=new Hull("native-tracker");
        var member=api(FleetMemberAPI.class,(m,a)->switch(m){case "getStatus"->h.member.getStatus();case "getRepairTracker"->tracker;default->null;});
        assertEquals(.55f,tracker.getMaxCR());assertEquals(.13f,tracker.getCR());
        assertTrue(CoopSelectedShipRepair.restore(member).complete());
        assertEquals(.55f,tracker.getBaseCR());assertEquals(.13f,tracker.getCR());
        assertEquals(.13f,(Float)trackerType.getMethod("getCROverride").invoke(nativeTracker));
    }

    @Test void partialNativeCrFailureIsRetriableAndDoesNotClaimAtomicRollbackOrDuplicateAssets() {
        try(var r=new Rig()){
            var h=new Hull("partial-native-cr");h.crThrowsAfterPartialWrite=true;r.host.ships.add(h.member);
            r.h.captureDamagedFleetRepairs(Set.of(r.hs.localPlayerId()),"partial-native-cr");var pool=pools(r).get(0);String item=pool.getJSONArray("items").getJSONObject(0).getString("id");
            r.claim(r.hs.localPlayerId(),pool.getString("id"),Set.of(item));
            assertEquals(1f,h.hull,"native repair already mutated hull; rollback is not promised");assertEquals(.3f,h.raw);
            var receipts=(Map<?,?>)r.host.saved.get("coop.sharedRewardReceipts.v1");assertNotEquals("APPLIED",receipts.get(pool.getString("id")+":"+item));
            h.crThrowsAfterPartialWrite=false;new CoopSharedRewardService(r.hn,r.hs).tick();
            assertEquals(.7f,h.raw);assertEquals("APPLIED",receipts.get(pool.getString("id")+":"+item));assertEquals(List.of(h.member),r.host.ships);
            assertEquals(0f,r.host.credits.get());assertTrue(r.host.cargoItems.isEmpty());
        }
    }

    @Test void selectedOwnerCasualtyIsAddedOnceWithNewLiveHullsOwnCapBeforeAssetCallback() {
        var oldFactory=Global.getFactory();var oldSettings=Global.getSettings();
        try(var r=new Rig()){
            var lost=new Hull("original-lost-member");r.host.snapshot.add(lost.member);var created=new ArrayList<Hull>();
            Global.setSettings(api(SettingsAPI.class,(m,a)->switch(m){case "getHullSpec"->lost.member.getHullSpec();case "createEmptyVariant"->lost.member.getVariant();default->null;}));
            Global.setFactory(api(FactoryAPI.class,(m,a)->{if(!m.equals("createFleetMember"))return null;var h=new Hull("fresh");h.cap=.55f;h.crew=.5f;created.add(h);return h.member;}));
            r.h.setAssetsChanged(()->{assertEquals(1,r.host.ships.size());assertEquals("original-lost-member",r.host.ships.get(0).getId());assertEquals(1f,created.get(0).hull);assertEquals(.55f,created.get(0).raw);});
            r.h.captureShips(List.of(lost.member),r.host.ships::addAll,Set.of(r.hs.localPlayerId()));var pool=pools(r).get(0);String item=pool.getJSONArray("items").getJSONObject(0).getString("id");
            r.claim(r.hs.localPlayerId(),pool.getString("id"),Set.of(item));
            assertEquals(1,created.size());assertEquals(.55f,created.get(0).raw);assertEquals(.275f,created.get(0).tracker.getCR());
            new CoopSharedRewardService(r.hn,r.hs).tick();assertEquals(1,created.size());assertEquals(1,r.host.ships.size());
        }finally{Global.setFactory(oldFactory);Global.setSettings(oldSettings);}
    }

    @Test void guestAOnlyCasualtyAwaitsItsOwnChoiceAndNeverGivesAbsentHostOrOtherGuestsAShip() {
        var oldFactory=Global.getFactory();var oldSettings=Global.getSettings();
        try(var party=new CoopD11AHRewardAuthorityTest.Party()){
            var lost=new Hull("guest-a-loss");party.a.world.snapshot.add(lost.member);var created=new ArrayList<Hull>();
            Global.setSettings(api(SettingsAPI.class,(m,a)->switch(m){case "getHullSpec"->lost.member.getHullSpec();case "createEmptyVariant"->lost.member.getVariant();default->null;}));
            Global.setFactory(api(FactoryAPI.class,(m,a)->{if(!m.equals("createFleetMember"))return null;var h=new Hull("new");h.cap=.55f;created.add(h);return h.member;}));
            var players=Set.of(party.a.id());String permit=party.permit(players);party.a.use();
            party.a.rewards.inBattle(permit,()->party.a.rewards.captureShips(List.of(lost.member),party.a.world.ships::addAll,players));
            assertTrue(party.a.world.ships.isEmpty());party.deliver(party.a,party.host);var pool=party.pool();
            assertFalse(pool.getBoolean("resolved"));assertEquals(players,CoopRewardCampaignLedger.strings(pool.getJSONArray("players")));
            assertFalse(pool.getJSONObject("claims").has(party.host.id()));party.deliver(party.host,party.a);
            assertTrue(party.a.world.ships.isEmpty(),"solo owner choice is not an automatic ship grant");
            String item=pool.getJSONArray("items").getJSONObject(0).getString("id");party.a.use();party.a.rewards.submitChoice(pool.getString("id"),Set.of(item));
            party.deliver(party.a,party.host);party.deliver(party.host,party.a);
            assertEquals(1,party.a.world.ships.size());assertEquals(.55f,created.get(0).raw);
            assertTrue(party.host.world.ships.isEmpty());assertTrue(party.b.world.ships.isEmpty());assertTrue(party.c.world.ships.isEmpty());
            party.a.use();new CoopSharedRewardService(party.a.net,party.a.session).tick();assertEquals(1,created.size());
        }finally{Global.setFactory(oldFactory);Global.setSettings(oldSettings);}
    }

    @Test void nativeNoOpShipAddCannotSealAppliedOrBlindlyMintAnotherMemberOnRestart() {
        var oldFactory=Global.getFactory();var oldSettings=Global.getSettings();
        try(var r=new Rig()){
            var lost=new Hull("missing-native-add");r.host.snapshot.add(lost.member);var created=new ArrayList<Hull>();
            var data=api(FleetDataAPI.class,(m,a)->switch(m){case "getSnapshot"->new ArrayList<>(r.host.snapshot);case "getMembersListCopy"->new ArrayList<>(r.host.ships);case "removeFleetMember"->{r.host.ships.remove(a[0]);yield null;}default->null;});
            var fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getFleetData"->data;case "getCargo"->r.host.cargo;default->null;});
            Global.setSector(api(SectorAPI.class,(m,a)->switch(m){case "getPlayerFleet"->fleet;case "getPersistentData"->r.host.saved;default->null;}));
            Global.setSettings(api(SettingsAPI.class,(m,a)->switch(m){case "getHullSpec"->lost.member.getHullSpec();case "createEmptyVariant"->lost.member.getVariant();default->null;}));
            Global.setFactory(api(FactoryAPI.class,(m,a)->{if(!m.equals("createFleetMember"))return null;var h=new Hull("new");created.add(h);return h.member;}));
            r.h.captureShips(List.of(lost.member),r.host.ships::addAll,Set.of(r.hs.localPlayerId()));var pool=pools(r).get(0);String item=pool.getJSONArray("items").getJSONObject(0).getString("id");
            r.h.submitChoice(pool.getString("id"),Set.of(item));
            var receipts=(Map<?,?>)r.host.saved.get("coop.sharedRewardReceipts.v1");
            assertEquals("APPLYING",receipts.get(pool.getString("id")+":"+item));assertTrue(r.host.ships.isEmpty());assertEquals(1,created.size());
            new CoopSharedRewardService(r.hn,r.hs).tick();assertEquals(1,created.size());assertTrue(r.host.ships.isEmpty());
        }finally{Global.setFactory(oldFactory);Global.setSettings(oldSettings);}
    }

    @Test void allPagesOfCrOnlyRowsRemainVisibleSelectableAndExplainNativeCap() {
        try(var r=new Rig()){
            var hulls=new ArrayList<Hull>();for(int i=0;i<9;i++){var h=new Hull("readiness-"+i);h.hull=1;h.armor=false;hulls.add(h);r.host.ships.add(h.member);}
            r.h.captureDamagedFleetRepairs(Set.of(r.hs.localPlayerId()),"paged-readiness");
            var text=new ArrayList<String>();var labels=new LinkedHashMap<Object,String>();var keys=new HashMap<String,Object>();var plugin=new AtomicReference<InteractionDialogPlugin>();
            var textPanel=api(TextPanelAPI.class,(m,a)->{if(m.equals("addPara"))text.add((String)a[0]);return null;});
            var options=api(OptionPanelAPI.class,(m,a)->{if(m.equals("clearOptions")){labels.clear();keys.clear();}if(m.equals("addOption")){labels.put(a[1].toString(),(String)a[0]);keys.put(a[1].toString(),a[1]);}return null;});
            var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getTextPanel"->textPanel;case "getOptionPanel"->options;case "getPlugin"->plugin.get();default->null;});
            var ui=api(CampaignUIAPI.class,(m,a)->switch(m){case "getCurrentInteractionDialog"->plugin.get()==null?null:dialog;case "showInteractionDialog"->{plugin.set((InteractionDialogPlugin)a[0]);plugin.get().init(dialog);yield true;}default->null;});
            Global.setSector(api(SectorAPI.class,(m,a)->switch(m){case "getCampaignUI"->ui;case "getPlayerFleet"->r.host.fleet;case "getPersistentData"->r.host.saved;default->null;}));
            r.h.tick();assertNotNull(plugin.get());
            assertTrue(text.stream().anyMatch(s->s.contains("自身的上限")));
            String first=pools(r).get(0).getJSONArray("items").getJSONObject(0).getString("id");
            plugin.get().optionSelected("",keys.get(first));plugin.get().optionSelected("",keys.get("next"));plugin.get().optionSelected("",keys.get("prev"));
            assertTrue(labels.get(first).contains("[已选]"));
            plugin.get().optionSelected("",keys.get("selectAll"));plugin.get().optionSelected("",keys.get("submit"));
            for(var h:hulls)assertEquals(.7f,h.raw);
        }
    }
}
