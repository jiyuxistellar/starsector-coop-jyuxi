package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import java.util.List;
import coop.save.*;
import static org.junit.jupiter.api.Assertions.*;

/** Serialize the hull returned by the picker, not a second synthetic award. */
public final class CoopFreeRecoveryFixture {
    public static CoopGuestSnapshot snapshot(String room,String seat,long time){
        var settings=Global.getSettings();var factory=Global.getFactory();
        try {
            CareerAssetCheckpointTest.installArchiveEngine();
            var assets=new CareerAssetCheckpointTest.Assets(seat,269377);
            return CoopGuestSnapshotFactory.capture(assets.sector,room,seat,seat,"campaign","seed",time);
        } finally {Global.setFactory(factory);Global.setSettings(settings);}
    }
    public static FleetMemberAPI hull(){return CareerAssetCheckpointTest.flagship("recovered-once");}
    public static void verifyTwoReads(String sid,String owner,String other,List<FleetMemberAPI> received) throws Exception {
        var settings=Global.getSettings();var factory=Global.getFactory();
        try {
            CareerAssetCheckpointTest.installArchiveEngine();
            for(String actor:List.of(owner,other)){
                var source=new CareerAssetCheckpointTest.Assets(actor,1000);
                if(actor.equals(owner))source.ships.addAll(received);
                String image=CoopGuestSnapshotFactory.capture(source.sector,sid,actor,actor,"campaign","seed",135).encodeBody();
                for(int i=1;i<=2;i++){
                    var fresh=new CareerAssetCheckpointTest.Assets(actor,0);
                    var snapshot=CoopGuestSnapshot.decodeBody(image);
                    CoopGuestFleetImage.restore(fresh.sector,snapshot);
                    CoopGuestFleetImage.restore(fresh.sector,snapshot);
                    assertEquals(actor.equals(owner)?List.of("own-ship","recovered-once"):List.of("own-ship"),
                            fresh.ships.stream().map(FleetMemberAPI::getId).toList());
                }
            }
        }finally{Global.setFactory(factory);Global.setSettings(settings);}
    }

    /** Scripted values enter solely through the native callbacks. The product handles
     * XP receipts, the original picker and loot guards, common publication and readback. */
    public static final class Books {
        private final CareerAssetCheckpointTest.Assets a,b;
        private int losses,repairs,xpWrites;
        public Books(String owner,String other) {
            a=assets(owner,1000);b=assets(other,1700);
            a.flagship.setId("member-A");
            a.flagship.getRepairTracker().setCR(.70f);
            a.ships.add(CareerAssetCheckpointTest.flagship("lost-first"));
            a.ships.add(CareerAssetCheckpointTest.flagship("lost-second"));
        }
        private static CareerAssetCheckpointTest.Assets assets(String id,long balance) {
            var seat=new CareerAssetCheckpointTest.Assets(id,balance);
            seat.playerStats=CareerAssetCheckpointTest.archiveOfficer().getStats();
            seat.playerStats.setLevel(3);seat.playerStats.setXP(4000L);seat.playerStats.setStoryPoints(7);
            return seat;
        }
        public com.fs.starfarer.api.characters.MutableCharacterStatsAPI stats(){return a.playerStats;}
        public com.fs.starfarer.api.campaign.CargoAPI cargo(){return a.cargo;}
        public void nativeVictory(int round) {
            String id=round==1?"lost-first":"lost-second";
            assertEquals(round-1,losses);
            var original=a.ships.stream().filter(x->id.equals(x.getId())).findFirst().orElseThrow();
            a.fleet.getFleetData().removeFleetMember(original);losses++;
            a.flagship.getRepairTracker().setCR(round==1?.61f:.45f);
            stats().setXP(stats().getXP()+(round==1?137L:241L));xpWrites++;
            assertEquals(round==1?4137L:4378L,stats().getXP());
            assertEquals(round==1?.61f:.45f,a.flagship.getRepairTracker().getBaseCR());
        }
        public void recover(List<FleetMemberAPI> received) {received.forEach(a.fleet.getFleetData()::addFleetMember);}
        public void nativeLoot() {
            a.cargo.getCredits().add(639f);a.cargo.addCommodity("fuel",17);
            assertEquals(.45f,a.flagship.getRepairTracker().getBaseCR());
            a.flagship.getRepairTracker().setCR(.65f);repairs++;
        }
        public void verify(coop.session.CoopSessionState h,coop.combat.CoopBattleBridge bridge,java.util.Map<String,Object> hd,
                           long now,boolean selected) {
            var settings=Global.getSettings();var factory=Global.getFactory();
            try {
                CareerAssetCheckpointTest.installArchiveEngine();
                assertEquals(selected?1:2,losses);assertEquals(losses,xpWrites);
                assertEquals(selected?0:1,repairs);assertEquals(repairs,a.wallet.completed);assertEquals(repairs,a.fuelWrites);
                assertEquals(0,b.wallet.completed);assertEquals(0,b.fuelWrites);
                for(int generation=0;generation<2;generation++){
                    long at=now+generation;
                    var images=new java.util.TreeMap<String,CoopGuestSnapshot>();
                    for(var seat:List.of(a,b)){
                        var snapshot=CoopGuestSnapshotFactory.capture(seat.sector,h.sessionId(),seat.owner,seat.owner,"campaign","seed",at);
                        assertFalse(snapshot.getFleetImage().isBlank());
                        images.put(seat.owner,snapshot);
                    }
                    coop.net.CoopFreeCutFixture.publish(h,bridge,hd,images,at,selected,restored->{
                        for(var seat:List.of(a,b)){
                            var fresh=assets(seat.owner,0);fresh.playerStats.setLevel(1);fresh.playerStats.setXP(0L);
                            fresh.playerStats.setStoryPoints(0);
                            var snapshot=restored.get(seat.owner);
                            for(int pass=0;pass<2;pass++){
                                assertDoesNotThrow(()->CoopGuestFleetImage.restore(fresh.sector,snapshot));
                                assertEquals(seat==b?List.of("own-ship"):selected?List.of("member-A","lost-second")
                                                :List.of("member-A","recovered-once"),
                                        fresh.ships.stream().map(FleetMemberAPI::getId).toList());
                                assertEquals(seat==b?1700f:selected?1000f:1639f,fresh.wallet.get());
                                assertEquals(seat==a&&!selected?17f:0f,fresh.fuel);
                                assertEquals(seat==b?4000L:selected?4137L:4378L,fresh.playerStats.getXP());
                                assertEquals(7,fresh.playerStats.getStoryPoints());
                                if(seat==a)assertEquals(selected?.61f:.65f,fresh.flagship.getRepairTracker().getBaseCR());
                            }
                        }
                    });
                }
                System.out.println("N04 paired XML x2, independent reads x2, repeat restore x2; selected="+selected+
                        " A-XP="+stats().getXP()+" credits="+a.wallet.get()+" fuel="+a.fuel+" CR="+a.flagship.getRepairTracker().getBaseCR()+
                        " losses="+losses+" repairs="+repairs+" B-XP="+b.playerStats.getXP()+" B-credit="+b.wallet.get());
            }finally{Global.setFactory(factory);Global.setSettings(settings);}
        }
    }
}
