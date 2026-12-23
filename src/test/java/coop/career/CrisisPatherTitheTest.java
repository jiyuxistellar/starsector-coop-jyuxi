package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.rulecmd.HA_CMD;
import coop.fleet.CoopGuestMirrorHandle;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CrisisPatherTitheTest {
    @Test void titheUsesThePayersFleetAndSurvivesReloadWithoutShieldingOtherSeats() {
        var originalSector = Global.getSector();
        var originalSettings = Global.getSettings();
        var save = new HashMap<String,Object>();
        var persistence = memory(new HashMap<>());
        var days = new AtomicLong(400);
        var clock = proxy(CampaignClockAPI.class,(name,args) -> switch (name) {
            case "getTimestamp" -> days.get();
            case "getElapsedDaysSince" -> (float)(days.get() - (Long)args[0]);
            default -> null;
        });
        var fleets = new ArrayList<CampaignFleetAPI>();
        var location = proxy(LocationAPI.class,(name,args) -> name.equals("getFleets") ? fleets : null);
        var target = fleet("original",Factions.LUDDIC_PATH,20,location);
        var host = fleet("host",Factions.PLAYER,16,location);
        var sector = proxy(SectorAPI.class,(name,args) -> switch (name) {
            case "getClock" -> clock;
            case "getPlayerFleet" -> host;
            case "getMemoryWithoutUpdate", "getPlayerMemoryWithoutUpdate" -> persistence;
            case "getPersistentData" -> save;
            default -> null;
        });
        try {
            CoopGuestMirrorHandle.clear();
            Global.setSector(sector);
            Global.setSettings(proxy(SettingsAPI.class,(name,args) -> null));
            fleets.add(target);
            CoopGuestMirrorHandle.publish("A",fleet("a-mirror",Factions.PLAYER,11,location));
            CoopGuestMirrorHandle.publish("B",fleet("b-mirror",Factions.PLAYER,83,location));
            CoopGuestMirrorHandle.publish("C",fleet("c-mirror",Factions.PLAYER,29,location));
            var book = new CareerTransfers(save,"H");
            var tithes = new CrisisPatherTithe(sector,"H",book);
            for (String guest : List.of("A","B","C")) tithes.observe(guest,Map.of("patherTitheFleet",List.of("original",1)));
            assertTrue(tithes.cards("H").isEmpty());
            var card = tithes.cards("B").get(0);
            assertEquals("regular.16600.30",card.choices().get(0).id());
            assertEquals("regular.2200.30",tithes.cards("A").get(0).choices().get(0).id());
            assertEquals("regular.5800.30",tithes.cards("C").get(0).choices().get(0).id());
            assertEquals("贡金的对象、金额或现场已变化",tithes.execute("C",card,card.choices().get(0).id()));
            assertEquals("已登记本人付款，等待原舰确认",tithes.execute("B",card,card.choices().get(0).id()));
            tithes.advance();
            var debit = book.pending("B").get(0);
            assertEquals(-16_600,debit.quantity());
            book.acknowledge("C",debit.id(),"APPLIED");
            tithes.advance();
            assertFalse(CrisisPatherTithe.protectedFrom(sector,"B","original"));
            book.acknowledge("B",debit.id(),"APPLIED");
            tithes = new CrisisPatherTithe(sector,"H",book);
            tithes.advance();
            assertTrue(CrisisPatherTithe.protectedFrom(sector,"B","original"));
            for (String other : List.of("H","A","C")) {
                assertFalse(CrisisPatherTithe.protectedFrom(sector,other,"original"));
                assertEquals(Map.of("agreement",0,"passes",Map.of()),tithes.snapshots(other).get(0));
                assertTrue(book.pending(other).isEmpty());
            }
            assertFalse(CrisisPatherTithe.protectedFrom(sector,"B","replacement"));
            days.set(429);
            tithes.advance();
            var snapshot = tithes.snapshots("B").get(0);
            assertEquals(Map.of("passes",Map.of("original",100),"agreement",0),snapshot);
            assertEquals(0,((Number)coop.net.CoopJson.parseObject(coop.compat.CoopNexCommandLedger.json(snapshot)).get("agreement")).intValue());
            days.set(430);
            assertEquals(Map.of("agreement",0,"passes",Map.of()),tithes.snapshots("B").get(0));
            assertTrue(book.pending("B").isEmpty());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(originalSector);
            Global.setSettings(originalSettings);
        }
    }

    @Test void onlyTheRecordedPayerCanCancelAndReplicasRemoveOnlyTheRoomAgreement() {
        var old=Global.getSector();
        var save=new HashMap<String,Object>();
        var local=memory(new HashMap<>());
        var raw=new HashMap<String,Object>();
        var global=proxy(MemoryAPI.class,(name,args)->switch(name) {
            case "set" -> {raw.put((String)args[0],args[1]);yield null;}
            case "unset" -> {raw.remove(args[0]);yield null;}
            case "getBoolean" -> Boolean.TRUE.equals(raw.get(args[0]));
            case "getString" -> raw.get(args[0]);
            default -> null;
        });
        var sector=proxy(SectorAPI.class,(name,args)->switch(name) {
            case "getMemoryWithoutUpdate" -> global;
            case "getPlayerMemoryWithoutUpdate" -> local;
            case "getPersistentData" -> save;
            default -> null;
        });
        try {
            Global.setSector(sector);
            String id="original-deal";
            raw.put("$coopPatherTitheAgreement",id);
            local.set(HA_CMD.PATHER_AGREEMENT,true,30f);
            CareerBoard.table(save,"patherTithes").put(id,coop.compat.CoopNexCommandLedger.json(
                    List.of(id,"C","native-fleet",25000,30,1,"DONE")));
            var tithes=new CrisisPatherTithe(sector,"H",new CareerTransfers(save,"H"));
            var deal=tithes.cards("C").get(0);
            for (String actor:List.of("H","A","B")) {
                assertTrue(tithes.cards(actor).isEmpty());
                assertEquals("停袭协议已变化或不属于本人",tithes.execute(actor,deal,"CANCEL"));
            }
            local.set(HA_CMD.PATHER_AGREEMENT_PERMANENT,true);
            assertEquals("停袭协议已变化或不属于本人",tithes.execute("C",deal,"CANCEL"));
            local.unset(HA_CMD.PATHER_AGREEMENT_PERMANENT);
            assertEquals("已解除本人出资的殖民地停袭协议",tithes.execute("C",deal,"CANCEL"));
            assertFalse(HA_CMD.playerHasPatherAgreement());
            assertEquals("停袭协议已变化或不属于本人",tithes.execute("C",deal,"CANCEL"));

            tithes.mirror(5,Map.of("agreement",1900,"passes",Map.of()));
            assertTrue(HA_CMD.playerHasPatherAgreement());
            assertFalse(local.getBoolean(HA_CMD.PATHER_AGREEMENT));
            tithes.mirror(7,Map.of("agreement",0,"passes",Map.of()));
            tithes.mirror(6,Map.of("agreement",1900,"passes",Map.of()));
            assertFalse(HA_CMD.playerHasPatherAgreement());
            tithes.mirror(8,Map.of("agreement",-1,"passes",Map.of()));
            assertTrue(HA_CMD.playerPatherAgreementIsPermanent());
            local.set(HA_CMD.PATHER_AGREEMENT,true);
            local.set(HA_CMD.PATHER_AGREEMENT_PERMANENT,true);
            tithes.releaseMirror();
            assertFalse(global.getBoolean(HA_CMD.PATHER_AGREEMENT));
            assertTrue(HA_CMD.playerHasPatherAgreement());
            assertTrue(HA_CMD.playerPatherAgreementIsPermanent());
        } finally {
            Global.setSector(old);
        }
    }

    private static CampaignFleetAPI fleet(String id,String factionId,int points,LocationAPI location) {
        var faction = proxy(FactionAPI.class,(name,args) -> name.equals("getId") ? factionId : null);
        var state = memory(new HashMap<>());
        return proxy(CampaignFleetAPI.class,(name,args) -> switch (name) {
            case "getId" -> id;
            case "getFaction" -> faction;
            case "getFleetPoints" -> points;
            case "isAlive" -> true;
            case "getContainingLocation" -> location;
            case "getLocation" -> new Vector2f(10,10);
            case "getMemoryWithoutUpdate" -> state;
            default -> null;
        });
    }
}
