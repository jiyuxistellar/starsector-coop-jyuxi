package coop.rewards;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.*;
import com.fs.starfarer.api.characters.*;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.*;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.AICores;
import com.fs.starfarer.api.util.MutableValue;
import coop.campaign.CoopCampaignReplicator;
import coop.campaign.CoopStoryChainGate;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopAICoreTurnIn;
import com.fs.starfarer.api.util.Misc;
import coop.seed.CoopSeedSync;
import coop.net.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.nio.file.*;
import static coop.rewards.CoopD11AHRewardAuthorityTest.*;
import static coop.rewards.CoopSharedRewardServiceTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Runs supplied native AICores.selectCores and its actual pickedCargo callback against independent
 * API worlds and real Coop reputation/reward handlers. Not a running Windows game. Test prices and
 * faction multipliers are deliberate fixture values, not claims about vanilla faction defaults. */
class CoopD11DNNativeCoreTradeTest {
    static final Map<String,Float> PRICES=Map.of("gamma_core",1000f,"beta_core",3000f,"alpha_core",10000f,"supplies",100f);
    static CargoStackAPI stack(String id,float size){var spec=api(CommoditySpecAPI.class,(m,a)->switch(m){case "getDemandClass"->id.endsWith("_core")?"ai_cores":"supplies";case "getBasePrice"->PRICES.getOrDefault(id,100f);case "getId","getName"->id;default->null;});
        return api(CargoStackAPI.class,(m,a)->switch(m){case "getResourceIfResource"->spec;case "getSize"->size;case "getCommodityId","getData","getDisplayName"->id;case "isCommodityStack"->true;case "getType"->CargoAPI.CargoItemType.RESOURCES;default->null;});}
    static class Stock {
        final Map<String,Float> goods=new LinkedHashMap<>();MutableValue credits;int removals;
        final CargoAPI cargo=api(CargoAPI.class,(m,a)->switch(m){
            case "getCredits"->credits;case "getCommodityQuantity"->goods.getOrDefault((String)a[0],0f);case "getStacksCopy"->goods.entrySet().stream().filter(e->e.getValue()>0).map(e->stack(e.getKey(),e.getValue())).toList();
            case "isEmpty"->goods.values().stream().noneMatch(v->v>0);
            case "addFromStack"->{var s=(CargoStackAPI)a[0];goods.merge(s.getCommodityId(),s.getSize(),Float::sum);yield null;}
            case "removeItems"->{String id=(String)a[1];float n=(float)a[2];assertTrue(goods.getOrDefault(id,0f)>=n);goods.merge(id,-n,Float::sum);removals++;yield true;}
            default->null;});
        Stock(){this(new MutableValue(0));}Stock(MutableValue credits){this.credits=credits;}
    }
    static class NativeCommand extends AICores {
        NativeCommand(World world,float creditMult,float reputationMult){playerCargo=world.stock.cargo;faction=world.authority;person=world.person;dialog=world.dialog;text=world.text;memoryMap=Map.of();valueMult=creditMult;repMult=reputationMult;}
        void open(){super.selectCores();}
        float quote(CargoAPI cargo){return super.computeCoreCreditValue(cargo);}
    }
    static class World {
        End endpoint;Stock stock;final Map<String,Float> relations=new HashMap<>();final Map<String,Object> factionMemory=new HashMap<>();float personRep,coreValueMultiplier,coreReputationMultiplier;String pickerTitle;CargoPickerListener picker;Stock offered;
        final TextPanelAPI text=api(TextPanelAPI.class,(m,a)->null);
        final MemoryAPI global = coop.testing.ApiProxies.memory(new HashMap<>());
        InteractionDialogAPI displayed;
        final InteractionDialogAPI dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getTextPanel"->text;case "getInteractionTarget"->this.target;case "showCargoPickerDialog"->{pickerTitle=(String)a[0];offered=(Stock)factoryStocks.get(a[5]);picker=(CargoPickerListener)a[6];yield null;}default->null;});
        final MemoryAPI factionLedger = api(MemoryAPI.class, (method, args) -> switch (method) {
            case "getInt" -> ((Number) factionMemory.getOrDefault(args[0], 0)).intValue();
            case "set" -> { factionMemory.put((String) args[0], args[1]); yield null; }
            default -> null;
        });
        final FactionAPI authority=api(FactionAPI.class,(m,a)->switch(m){case "getId"->"hegemony";case "getCustomFloat"->switch ((String)a[0]){case "AICoreValueMult"->coreValueMultiplier;case "AICoreRepMult"->coreReputationMultiplier;default->0f;};case "getMemoryWithoutUpdate"->factionLedger;default->null;});
        final FactionAPI player=api(FactionAPI.class,(m,a)->switch(m){case "getId"->"player";case "getRelationship"->relations.getOrDefault((String)a[0],0f);case "setRelationship"->{relations.put((String)a[0],(float)a[1]);yield null;}default->null;});
        final PersonAPI person=api(PersonAPI.class,(m,a)->switch(m){case "getId"->"core-accepting-contact";case "getFaction"->authority;case "getRelToPlayer"->api(RelationshipAPI.class,(n,b)->switch(n){case "getRel"->personRep;case "setRel"->{personRep=(float)b[0];yield null;}default->null;});default->null;});
        final MarketAPI market = api(MarketAPI.class, (m, a) -> "getId".equals(m) ? "market-" + endpoint.id() : null);
        final SectorEntityToken target = api(SectorEntityToken.class, (m, a) -> switch (m) {
            case "getActivePerson" -> person;
            case "getMarket" -> market;
            default -> null;
        });
        CoopCampaignReplicator rep;
        final CoopReliableRelayFixture reliableRelay = new CoopReliableRelayFixture();
        final SectorAPI sector=api(SectorAPI.class,(m,a)->switch(m){
            case "getPersistentData"->endpoint.world.saved;case "getPlayerFleet"->api(CampaignFleetAPI.class,(n,b)->n.equals("getCargo")?stock.cargo:n.equals("getFleetData")?endpoint.world.fleetData:null);
            case "getPlayerFaction"->player;case "getAllFactions"->List.of(authority,player);case "getImportantPeople"->api(ImportantPeopleAPI.class,(n,b)->n.equals("getPerson")?person:null);
            case "getFaction" -> "hegemony".equals(a[0]) ? authority : player;
            case "getCampaignUI" -> api(CampaignUIAPI.class, (n, b) -> "getCurrentInteractionDialog".equals(n) ? displayed : null);
            case "getMemoryWithoutUpdate" -> global;
            case "getIntelManager"->api(com.fs.starfarer.api.campaign.comm.IntelManagerAPI.class,(n,b)->n.equals("getIntel")?List.of():null);
            case "getRules"->api(RulesAPI.class,(n,b)->null);
            case "getCharacterData"->api(CharacterDataAPI.class,(n,b)->n.equals("getMemoryWithoutUpdate")?coop.testing.ApiProxies.memory(new HashMap<>()):null);
            case "adjustPlayerReputation"->{var envelope=(RepActionEnvelope)a[0];float delta=((CustomRepImpact)envelope.param).delta;
                if(a[1] instanceof String faction){float old=relations.getOrDefault(faction,0f);float result=Math.max(-1,Math.min(1,old+delta));relations.put(faction,result);rep.onPlayerReputationChange(faction,result-old);}
                else {float old=personRep;personRep=Math.max(-1,Math.min(1,old+delta));rep.onPlayerReputationChange(person,personRep-old);}
                yield null;}
            default->null;});
        World(End e){endpoint=e;displayed=dialog;stock=new Stock(e.world.credits);stock.goods.putAll(Map.of("gamma_core",3f,"beta_core",3f,"alpha_core",3f,"supplies",20f));rep=new CoopCampaignReplicator(e.net,e.session,()->100000L);}
        void use(){Global.setSector(sector);}
    }
    static final Map<CargoAPI,Stock> factoryStocks=new IdentityHashMap<>();
    static class Rig implements AutoCloseable {
        final SectorAPI beforeSector=Global.getSector();final FactoryAPI beforeFactory=Global.getFactory();final SettingsAPI beforeSettings=Global.getSettings();final Party party=new Party();final List<End> ends;final Map<End,World> worlds=new IdentityHashMap<>();
        Rig(int count){ends=List.of(party.host,party.a,party.b,party.c).subList(0,count);for(End e:ends){e.session.recordSeedLock(123,"seed","fp");if(e!=party.host)party.host.session.peerRegistry().recordSeedLock(e.id(),123,"seed","fp");worlds.put(e,new World(e));}
            worlds.forEach((end, world) -> { if (end != party.host) world.global.set(CoopStoryChainGate.GUEST_MEMORY_FLAG, true); });
            Global.setFactory(api(FactoryAPI.class,(m,a)->{if(m.equals("createCargo")){var stock=new Stock();factoryStocks.put(stock.cargo,stock);return stock.cargo;}return null;}));
            Global.setSettings(api(SettingsAPI.class,(m,a)->switch(m){case "getColor"->java.awt.Color.WHITE;case "getCurrentState"->GameState.CAMPAIGN;case "getCommoditySpec"->stack((String)a[0],1).getResourceIfResource();default->null;}));}
        void deliver() { deliver(false); }
        void deliver(boolean duplicate) {
            for (int loop = 0; loop < 10; loop++) {
                boolean any = false;
                for (End from : ends) {
                    var packets = new ArrayList<>(from.net.queue);
                    from.net.queue.clear();
                    for (var wire : packets) {
                        any = true;
                        var recipients = from == party.host
                                ? ends.stream().filter(end -> end != from && (wire.to().isBlank() || wire.to().equals(end.id()))).toList()
                                : List.of(party.host);
                        for (End to : recipients) {
                            var world = worlds.get(to);
                            world.use();
                            if (wire.message().type() == CoopMessages.Type.REWARD_POOL) {
                                to.rewards.handle(wire.message());
                            } else if (!duplicate) {
                                world.rep.handle(wire.message());
                            } else {
                                for (int copy = 0; copy < 2; copy++) {
                                    if (world.reliableRelay.accepts(wire.message())) world.rep.handle(wire.message());
                                }
                            }
                        }
                    }
                }
                if (!any) return;
            }
            fail("network feedback loop");
        }
        public void close(){Global.setSector(beforeSector);Global.setFactory(beforeFactory);Global.setSettings(beforeSettings);factoryStocks.clear();}
    }
    @Test void nativeCoreSalePaysOnlyActorAndKeepsSharedReputationInEveryTwoThreeFourPlayerRole()throws Exception{
        var lines=new ArrayList<String>();lines.add("players,actor,testValueMultiplier,actorCredits,otherCredits,sharedFactionRep,result");
        for(int count=2;count<=4;count++)for(int actor=0;actor<count;actor++)for(float mult:new float[]{0f,.5f,3f})try(var r=new Rig(count)){
            End seller=r.ends.get(actor);var w=r.worlds.get(seller);w.use();var command=new NativeCommand(w,mult,1);command.open();assertNotNull(w.picker);assertEquals(Set.of("gamma_core","beta_core","alpha_core"),w.offered.goods.keySet());
            var chosen=new Stock();chosen.goods.put("gamma_core",2f);chosen.goods.put("beta_core",1f);chosen.goods.put("alpha_core",1f);float expected=15000*mult;assertEquals(expected,command.quote(chosen.cargo));w.picker.pickedCargo(chosen.cargo);r.deliver();
            for(End e:r.ends){var own=r.worlds.get(e);own.use();e.rewards.tick();assertEquals(e==seller?expected:0,e.world.credits.get());assertEquals(e==seller?1f:3f,own.stock.goods.get("gamma_core"));assertEquals(e==seller?2f:3f,own.stock.goods.get("beta_core"));assertEquals(e==seller?2f:3f,own.stock.goods.get("alpha_core"));assertEquals(20f,own.stock.goods.get("supplies"));assertEquals(.09f,own.relations.get("hegemony"),.0001f);assertEquals(.0225f,own.personRep,.0001f);assertTrue(!e.world.saved.containsKey("coop.sharedRewardPools.v1")||((Map<?,?>)e.world.saved.get("coop.sharedRewardPools.v1")).isEmpty(),"AI core sale must not create a shared reward pool");}
            r.deliver();lines.add(count+","+actor+","+mult+","+expected+",0,0.09,PASS");
        }
        var file=Path.of("reports/D11DN/ai-core-native-matrix.csv");Files.createDirectories(file.getParent());Files.write(file,lines);
    }
    @Test void cancelAndEmptySelectionDoNotConsumeCoresOrCreateAwards(){try(var r=new Rig(4)){
        var w=r.worlds.get(r.party.b);w.use();var command=new NativeCommand(w,3,1);command.open();w.picker.cancelledCargoSelection();w.picker.pickedCargo(new Stock().cargo);r.deliver();for(End e:r.ends){assertEquals(0,e.world.credits.get());assertEquals(3f,r.worlds.get(e).stock.goods.get("alpha_core"));assertTrue(r.worlds.get(e).relations.isEmpty());}
    }}
    @Test void trackedNativeTurnInDebitsAndJournalsOnlyTheActivePlayerOnce(){try(var r=new Rig(4)){
        var world=r.worlds.get(r.party.b);world.use();
        CoopSeedSync.storeLocalPlayerId(r.party.b.id());
        world.coreValueMultiplier=3f;
        var command=new CoopAICoreTurnIn();
        assertTrue(command.execute("coopNativeAiCoreReceipt",world.dialog,
                List.of(new Misc.Token("selectCores",Misc.TokenType.LITERAL)),Map.of()));
        var selection=new Stock();
        selection.goods.put("alpha_core",2f);
        world.picker.pickedCargo(selection.cargo);
        world.picker.pickedCargo(selection.cargo);
        assertEquals(1f,world.stock.goods.get("alpha_core"));
        assertEquals(60_000f,world.stock.credits.get());
        assertEquals(1,world.stock.removals);
        var receipts=world.endpoint.world.saved.entrySet().stream()
                .filter(entry->entry.getKey().startsWith("coop.career.commerce.")).findFirst().orElseThrow().getValue();
        var journal=(Map<?,?>)receipts;
        assertEquals(1,journal.size());
        var row=CoopJson.parseObject((String)journal.values().iterator().next());
        assertEquals(r.party.b.id(),row.get("player"));
        assertEquals("AI_CORE_TURN_IN",row.get("source"));
        assertEquals("hegemony",row.get("target"));
        assertEquals("60000.0",row.get("creditDelta"));
        assertEquals(List.of(Map.of("action","REDEEM","kind","COMMODITY","id","alpha_core","quantity","2.0")),row.get("items"));
        for(var other:r.ends)if(other!=r.party.b){
            assertEquals(0f,other.world.credits.get());
            assertTrue(other.world.saved.keySet().stream().noneMatch(key->key.startsWith("coop.career.commerce.")));
        }
    }}

    @Test void aiCoreCommandIsAnExplicitPersonalTransactionAndNotASharedTask(){assertTrue(CoopMissionPolicy.isPersonalCommand(AICores.class.getName()));assertNull(CoopMissionPolicy.forClass(AICores.class.getName()));}

    @Test void twoVanillaGuestsKeepTheirOwnTurnInsAcrossInterleavedConfirmations() {
        verifyInterleavedTurnIns(() -> {});
    }

    static void verifyInterleavedTurnIns(Runnable configureProfile) {
        try (var rig = new Rig(4)) {
            configureProfile.run();
            var a = rig.worlds.get(rig.party.a);
            var b = rig.worlds.get(rig.party.b);
            var host = rig.worlds.get(rig.party.host);
            var spectator = rig.worlds.get(rig.party.c);
            assertNotEquals(a.market.getId(), b.market.getId());
            a.coreValueMultiplier = 3f;
            a.coreReputationMultiplier = 1f;
            b.coreValueMultiplier = .5f;
            b.coreReputationMultiplier = 1f;

            var tooOld = openNativePicker(a);
            a.displayed = api(InteractionDialogAPI.class, (method, args) -> null);
            var firstCargo = new Stock();
            firstCargo.goods.put("alpha_core", 2f);
            tooOld.pickedCargo(firstCargo.cargo);
            a.displayed = a.dialog;
            tooOld.pickedCargo(firstCargo.cargo);
            assertEquals(0, a.stock.removals);

            var overdrawn = openNativePicker(a);
            a.stock.goods.put("alpha_core", 1f);
            overdrawn.pickedCargo(firstCargo.cargo);
            assertEquals(0, a.stock.removals);
            a.stock.goods.put("alpha_core", 3f);

            var first = openNativePicker(a);
            var second = openNativePicker(b);
            var secondCargo = new Stock();
            secondCargo.goods.put("beta_core", 2f);
            second.pickedCargo(secondCargo.cargo);
            second.pickedCargo(secondCargo.cargo);
            a.use();
            CoopSeedSync.storeLocalPlayerId(a.endpoint.id());
            first.pickedCargo(firstCargo.cargo);
            first.pickedCargo(firstCargo.cargo);
            var third = openNativePicker(b);
            var thirdCargo = new Stock();
            thirdCargo.goods.put("gamma_core", 2f);
            third.pickedCargo(thirdCargo.cargo);
            third.pickedCargo(thirdCargo.cargo);
            assertEquals(60_000f, a.stock.credits.get());
            assertEquals(4_000f, b.stock.credits.get());
            assertEquals(1f, a.stock.goods.get("alpha_core"));
            assertEquals(1f, b.stock.goods.get("beta_core"));
            assertEquals(1f, b.stock.goods.get("gamma_core"));
            assertEquals(1, a.stock.removals);
            assertEquals(2, b.stock.removals);
            assertEquals(.10f, a.relations.get("hegemony"), .0001f);
            assertEquals(.025f, a.personRep, .0001f);
            assertEquals(.06f, b.relations.get("hegemony"), .0001f);
            assertEquals(.01f, b.personRep, .0001f);
            assertEquals(1, turnInReceipts(a));
            assertEquals(2, turnInReceipts(b));
            assertTrue(a.endpoint.net.queue.stream().noneMatch(wire -> wire.message().type() == CoopMessages.Type.GUEST_REP_DELTA));
            assertTrue(b.endpoint.net.queue.stream().noneMatch(wire -> wire.message().type() == CoopMessages.Type.GUEST_REP_DELTA));
            rig.deliver(true);
            for (var other : List.of(host, spectator)) {
                assertTrue(other.relations.isEmpty());
                assertEquals(0f, other.personRep);
                assertEquals(0f, other.stock.credits.get());
                assertEquals(0, other.stock.removals);
                assertEquals(0, turnInReceipts(other));
            }

            host.use();
            host.relations.put("hegemony", .20f);
            host.rep.onPlayerReputationChange("hegemony", .20f);
            rig.deliver(true);
            assertEquals(.30f, a.relations.get("hegemony"), .0001f);
            assertEquals(.26f, b.relations.get("hegemony"), .0001f);
            assertEquals(.20f, spectator.relations.get("hegemony"), .0001f);
        }
    }

    private static CargoPickerListener openNativePicker(World client) {
        client.use();
        CoopSeedSync.storeLocalPlayerId(client.endpoint.id());
        var command = new CoopAICoreTurnIn();
        assertTrue(command.execute("coopNativeAiCoreReceipt", client.dialog,
                List.of(new Misc.Token("selectCores", Misc.TokenType.LITERAL)), Map.of()));
        assertNotNull(client.picker);
        return client.picker;
    }

    private static int turnInReceipts(World client) {
        return client.endpoint.world.saved.entrySet().stream().filter(entry -> entry.getKey().startsWith("coop.career.commerce."))
                .mapToInt(entry -> ((Map<?, ?>) entry.getValue()).size()).sum();
    }
}
