package coop.career;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.campaign.listeners.*;
import com.fs.starfarer.api.campaign.rules.*;
import com.fs.starfarer.api.characters.*;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.MutableFleetStatsAPI;
import com.fs.starfarer.api.fleet.MutableMarketStatsAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.ids.*;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.graid.GroundRaidObjectivePlugin;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_CreateMission;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD.RaidType;
import com.fs.starfarer.api.loading.PersonMissionSpec;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import com.fs.starfarer.api.util.Misc.Token;
import com.fs.starfarer.api.util.Misc.TokenType;
import com.fs.starfarer.api.util.MutableValue;
import coop.campaign.CoopStoryChainGate;
import coop.fleet.CoopGuestMirrorHandle;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import exerelin.campaign.intel.missions.remnant.RemnantM1;
import exerelin.campaign.intel.missions.remnant.RemnantQuestUtils;
import org.json.JSONObject;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.*;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexCaptiveOpeningTest {
    @ParameterizedTest
    @CsvSource({"BUY,RETURN", "RAID,RETURN", "BUY,GIVE.hegemony", "RAID,GIVE.persean", "RAID,KEEP"})
    void theOriginalTriPadOfferProducesTheSameCoresForTheGuestAndColdHandoff(String path, String ending) throws Exception {
        try (var original = new RestoreGlobals()) {
            var guest = new World("A");
            var decision = guest.triPadChoice(true);
            assertEquals(guest.prism.id,decision.port());
            assertEquals(guest.target.id,decision.target());
            var host = new World("H");
            host.place("A",host.prism);
            host.place("H",host.rival);
            assertNull(NexCaptiveOpening.decide(host.sector,"A",decision,false));
            assertEquals("ACCEPTED",NexCaptiveOpening.decide(host.sector,"A",decision,true));
            assertEquals("ACCEPTED",NexCaptiveOpening.decide(host.sector,"A",decision,false));
            assertEquals("TAKEN",NexCaptiveOpening.decide(host.sector,"B",decision,true));
            var mission = assertInstanceOf(RemnantM1.class,host.global.get(NexCaptiveOpening.REF));
            assertTrue(host.intel.contains(mission));
            assertEquals(RemnantM1.Stage.RETRIEVE_CORES,mission.getCurrentStage());
            assertEquals(decision.reward(),mission.getCreditsReward());
            assertSame(host.target.market,NexCaptiveCores.target(mission));
            assertSame(mission,host.target.flags.get(NexCaptiveOpening.REF));
            assertTrue(host.target.flags.getBoolean("$nex_remM1_target"));
            assertEquals("A",host.owners.get(NativeCareerMissions.savedIdentity(host.sector,mission)));
            float personRep=mission.getRepRewardSuccessPerson();
            float factionRep=mission.getRepRewardSuccessFaction();

            host.place("A",host.target);
            var book = host.book();
            var authority = host.cores(mission);
            assertTrue(authority.cards("B").isEmpty());
            assertTrue(authority.execute("A",card(authority,"A"),path).startsWith("已记录"));
            var claim = book.pending("A").get(0);
            guest.install();
            guest.dialogAt = guest.target;
            guest.place("A",guest.target);
            if ("RAID".equals(path)) {
                assertEquals(MarketRaidObjective.GRANT,claim.kind());
                assertEquals("WAIT",guest.book().apply("A",claim,guest.fleet("A")));
                var handler = guest.listeners.getListeners(MarketRaidObjective.class).get(0);
                var objectives = new ArrayList<GroundRaidObjectivePlugin>();
                handler.modifyRaidObjectives(guest.target.market,guest.target.token,objectives,RaidType.VALUABLE,500,9);
                assertEquals(1,objectives.size());
                var entry = objectives.get(0);
                var raid = new GroundRaidObjectivesListener.RaidResultData();
                raid.market = guest.target.market;
                raid.entity = guest.target.token;
                raid.type = RaidType.VALUABLE;
                raid.objectives = objectives;
                entry.setMarinesAssigned(entry.getMarinesRequired()-1);
                raid.xpGained = new MarketRaidContractCrossTest.NativeOperation().resolve(guest.dialog,objectives);
                handler.reportRaidObjectivesAchieved(raid,guest.dialog,guest.scopes);
                assertEquals("WAIT",guest.book().apply("A",claim,guest.fleet("A")));
                entry.setMarinesAssigned(entry.getMarinesRequired());
                raid.xpGained = new MarketRaidContractCrossTest.NativeOperation().resolve(guest.dialog,objectives);
                assertEquals(3000,raid.xpGained);
                handler.reportRaidObjectivesAchieved(raid,guest.dialog,guest.scopes);
            } else {
                assertEquals(-50_000,claim.quantity());
            }
            assertEquals("REFUSED",guest.book().apply("B",claim,guest.fleet("A")));
            assertEquals("APPLIED",guest.book().apply("A",claim,guest.fleet("A")));
            assertEquals("APPLIED",guest.book().apply("A",claim,guest.fleet("A")));
            assertEquals("BUY".equals(path) ? 50_000f : 100_000f,guest.wallets.get("A").get());
            host.install();
            book.acknowledge("A",claim.id(),"APPLIED");
            authority = host.cores(mission);
            authority.advance();
            assertEquals(RemnantM1.Stage.RETURN_CORES,mission.getCurrentStage());
            assertTrue(authority.execute("A",card(authority,"A"),"OFFER").startsWith("已更新"));
            authority = host.cores(mission);
            assertTrue(authority.execute("B",card(authority,"B"),"TAKE").startsWith("已登记"));
            assertTrue(authority.cards("A").isEmpty());

            boolean toHegemony = ending.equals("GIVE.hegemony");
            boolean toLeague = ending.equals("GIVE.persean");
            host.place("B",toHegemony ? host.rival : toLeague ? host.league : host.prism);
            authority = host.cores(mission);
            var endingCard = card(authority,"B");
            assertTrue(authority.execute("B",endingCard,ending).startsWith("已确认"));
            assertEquals(ending.equals("RETURN"),mission.getResult().success);
            assertEquals(ending.equals("RETURN"),host.hostContact());
            var payout = book.pending("B");
            int credits = payout.stream().filter(effect->"CREDITS".equals(effect.kind())).mapToInt(CareerTransfers.Effect::quantity).sum();
            assertEquals(ending.equals("RETURN") ? decision.reward() : toHegemony ? 20_000 : toLeague ? 30_000 : 0, credits);
            assertEquals(ending.equals("KEEP") ? 2 : 0,payout.stream().filter(effect->"COMMODITY".equals(effect.kind()))
                    .mapToInt(CareerTransfers.Effect::quantity).sum());
            assertTrue(book.pending("H").isEmpty());
            assertTrue(book.pending("A").isEmpty());
            authority = host.cores(mission);
            assertFalse(authority.execute("B",endingCard,ending).startsWith("已确认"));
            authority.advance();
            assertEquals(payout,book.pending("B"));
            if (toHegemony || toLeague) {
                String faction = ending.substring("GIVE.".length());
                var standing = payout.stream().filter(effect->PersonalStoryStanding.KIND.equals(effect.kind())).toList();
                assertEquals(2,standing.size());
                for (var effect:standing) {
                    var terms=coop.net.CoopJson.parseObject(effect.payload());
                    assertEquals(faction,terms.get("faction"));
                    float nativeDelta=((List<?>)terms.get("who")).isEmpty() ? factionRep : personRep;
                    assertEquals(nativeDelta*(toHegemony ? 2f : 1.5f),Float.parseFloat((String)terms.get("delta")));
                }
                assertTrue(payout.stream().noneMatch(effect->NexCaptiveCores.CONTACT.equals(effect.kind())));
                var next=new World("B",false);
                var money=payout.stream().filter(effect->"CREDITS".equals(effect.kind())).findFirst().orElseThrow();
                assertEquals("APPLIED",next.book().apply("B",money,next.fleet("B")));
                assertEquals("APPLIED",next.book().apply("B",money,next.fleet("B")));
                assertEquals(100_000f+credits,next.wallets.get("B").get());
                assertFalse(next.hostContact());
            }
            if (ending.equals("RETURN")) {
                var contact = payout.stream().filter(effect->NexCaptiveCores.CONTACT.equals(effect.kind())).findFirst().orElseThrow();
                var next = new World("B",false);
                assertFalse(next.hasDissonant);
                assertFalse(next.hostContact());
                var reputation=payout.stream().filter(effect->CoopGuestMilitaryBountyStanding.KIND.equals(effect.kind())
                        && effect.id().endsWith(".0")).findFirst().orElseThrow();
                assertEquals("WAIT",next.book().apply("B",reputation,next.fleet("B")));
                assertEquals("REFUSED",next.book().apply("C",contact,next.fleet("B")));
                assertEquals("APPLIED",next.book().apply("B",contact,next.fleet("B")));
                assertTrue(next.hostContact());
                assertTrue(next.hasDissonant);
                assertTrue(next.prism.listed.contains(next.dissonant));
                assertTrue(next.global.getBoolean("$nex_remM1_missionCompleted"));
                assertEquals("APPLIED",next.book().apply("B",contact,next.fleet("B")));
                assertEquals(1,next.intel.size());
                assertEquals("APPLIED",next.book().apply("B",reputation,next.fleet("B")));
                float standing=next.dissonant.getRelToPlayer().getRel();
                assertTrue(standing>0);
                assertEquals("APPLIED",next.book().apply("B",reputation,next.fleet("B")));
                assertEquals(standing,next.dissonant.getRelToPlayer().getRel());
                var money=payout.stream().filter(effect->"CREDITS".equals(effect.kind())).findFirst().orElseThrow();
                assertEquals("APPLIED",next.book().apply("B",money,next.fleet("B")));
                assertEquals("APPLIED",next.book().apply("B",money,next.fleet("B")));
                assertEquals(100_000f+credits,next.wallets.get("B").get());
                assertEquals(100_000f,next.wallets.get("C").get());
            }
        }
    }

    @Test void aWrongQuoteDoesNotClaimTheOriginalOfferAndAnOriginalRefusalStaysClosed() throws Exception {
        try (var original = new RestoreGlobals()) {
            var guest = new World("A");
            var decision=guest.triPadChoice(false);
            var bad=new NexCaptiveOpening.Decision(UUID.randomUUID().toString(),decision.port(),decision.target(),
                    decision.seed(),decision.reward()+1,false);
            var host=new World("H");
            host.place("A",host.prism);
            host.global.set("$daysSinceStart",180f);
            assertEquals("UNAVAILABLE",NexCaptiveOpening.decide(host.sector,"A",decision,true));
            host.global.set("$daysSinceStart",181f);
            assertEquals("UNAVAILABLE",NexCaptiveOpening.decide(host.sector,"A",bad,true));
            assertFalse(host.global.getBoolean(NexCaptiveOpening.SEEN));
            assertEquals("DECLINED",NexCaptiveOpening.decide(host.sector,"A",decision,true));
            assertEquals("DECLINED",NexCaptiveOpening.decide(host.sector,"A",decision,false));
            assertTrue(host.global.getBoolean(NexCaptiveOpening.SEEN));
            assertNull(host.global.get(NexCaptiveOpening.REF));
            assertTrue(host.intel.isEmpty());
            assertFalse(host.prism.people.contains(host.dissonant));
            assertEquals("TAKEN",NexCaptiveOpening.decide(host.sector,"B",decision,true));
        }
    }

    private static CareerBoard.Card card(NexCaptiveCores authority,String actor) {
        return authority.cards(actor).stream().findFirst().orElseThrow();
    }

    private static Token token(String value) {
        return new Token(value,TokenType.LITERAL);
    }

    private static final class RestoreGlobals implements AutoCloseable {
        final SectorAPI sector=Global.getSector();
        final SettingsAPI settings=Global.getSettings();
        final FactoryAPI factory=Global.getFactory();
        @Override public void close() {
            CoopGuestMirrorHandle.clear();
            Global.setSector(sector);
            Global.setSettings(settings);
            Global.setFactory(factory);
        }
    }

    private static final class World {
        final String local;
        final MemoryAPI global=memory(), localRules=memory();
        final Map<String,MemoryAPI> scopes=Map.of(MemKeys.LOCAL,localRules,MemKeys.GLOBAL,global);
        final Map<String,Object> save=new HashMap<>();
        final Map<String,String> owners=CareerBoard.table(save,"owners");
        final Map<String,FactionAPI> factions=new HashMap<>();
        final Map<String,Port> locations=new HashMap<>();
        final Map<String,Port> placed=new HashMap<>();
        final Map<String,CampaignFleetAPI> fleets=new HashMap<>();
        final Map<String,MutableValue> wallets=new HashMap<>();
        final List<IntelInfoPlugin> intel=new ArrayList<>();
        final List<EveryFrameScript> scripts=new ArrayList<>();
        final List<Object> registered=new ArrayList<>();
        final ListenerManagerAPI listeners=proxy(ListenerManagerAPI.class,(name,args)->switch(name) {
            case "addListener" -> { registered.add(args[0]); yield null; }
            case "removeListener" -> { registered.remove(args[0]); yield null; }
            case "getListeners" -> registered.stream().filter(((Class<?>)args[0])::isInstance).toList();
            default -> null;
        });
        final Port prism=new Port("nex_prismFreeport",Factions.INDEPENDENT,4000f);
        final Port target=new Port("nomios",Factions.INDEPENDENT,8000f);
        final Port rival=new Port("chicomoztoc",Factions.HEGEMONY,12000f);
        final Port league=new Port("kazeron",Factions.PERSEAN,16000f);
        final PersonAPI dissonant=person(RemnantQuestUtils.PERSON_DISSONANT,Ranks.POST_CITIZEN,prism,Factions.REMNANTS);
        final PersonAPI administrator=person("office_nomios",Ranks.POST_ADMINISTRATOR,target,Factions.INDEPENDENT);
        final PersonAPI general=person("office_chico",Ranks.POST_ADMINISTRATOR,rival,Factions.HEGEMONY);
        final PersonAPI premier=person("office_kazeron",Ranks.POST_ADMINISTRATOR,league,Factions.PERSEAN);
        PersonMissionSpec spec;
        final SettingsAPI settings;
        final SectorAPI sector;
        final InteractionDialogAPI dialog;
        final FactoryAPI factory;
        final Set<String> options=new HashSet<>();
        boolean hasDissonant;
        Port dialogAt=prism;

        World(String local) throws Exception {
            this(local,true);
        }

        World(String local, boolean nativeContactKnown) throws Exception {
            this.local=local;
            hasDissonant=nativeContactKnown;
            for (Port port:List.of(prism,target,rival,league)) locations.put(port.id,port);
            if (nativeContactKnown) prism.people.add(dissonant);
            target.directory.addPerson(administrator);
            rival.directory.addPerson(general);
            league.directory.addPerson(premier);
            target.people.add(administrator);
            rival.people.add(general);
            league.people.add(premier);
            var plugin=(InteractionDialogPlugin)Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{InteractionDialogPlugin.class,RuleBasedDialog.class},
                    (ignored,method,args)->"getMemoryMap".equals(method.getName()) ? scopes : null);
            dialog=proxy(InteractionDialogAPI.class,(method,args)->switch(method) {
                case "getInteractionTarget" -> dialogAt.token;
                case "getPlugin" -> plugin;
                case "getVisualPanel" -> proxy(VisualPanelAPI.class,(name,unused)->null);
                case "getOptionPanel" -> proxy(OptionPanelAPI.class,(name,option)->"hasOption".equals(name) && options.contains(option[0]));
                default -> null;
            });
            for (String actor:List.of("A","B","C","H")) {
                wallets.put(actor,new MutableValue(100_000f));
                fleets.put(actor,makeFleet(actor));
                placed.put(actor,prism);
                if (!actor.equals(local)) CoopGuestMirrorHandle.publish(actor,fleet(actor));
            }
            var roster=proxy(ImportantPeopleAPI.PersonDataAPI.class,(name,args)->"getPerson".equals(name) ? dissonant : null);
            var important=proxy(ImportantPeopleAPI.class,(name,args)->switch(name) {
                case "getPerson" -> hasDissonant && RemnantQuestUtils.PERSON_DISSONANT.equals(args[0]) ? dissonant : null;
                case "getData" -> hasDissonant && (RemnantQuestUtils.PERSON_DISSONANT.equals(args[0]) || args[0] == dissonant) ? roster : null;
                case "addPerson" -> { if (args[0] == dissonant) hasDissonant=true; yield null; }
                default -> null;
            });
            var econ=proxy(EconomyAPI.class,(name,args)->switch(name) {
                case "getMarketsCopy" -> List.of(prism.market,target.market,rival.market,league.market);
                case "getMarket" -> locations.get(args[0]) == null ? null : locations.get(args[0]).market;
                default -> null;
            });
            var manager=proxy(IntelManagerAPI.class,(name,args)->switch(name) {
                case "getIntel" -> args == null ? List.copyOf(intel) : intel.stream().filter(((Class<?>)args[0])::isInstance).toList();
                case "addIntel" -> { intel.add((IntelInfoPlugin)args[0]); yield null; }
                case "hasIntel" -> intel.contains(args[0]);
                default -> null;
            });
            sector=proxy(SectorAPI.class,(name,args)->switch(name) {
                case "getMemoryWithoutUpdate", "getMemory" -> global;
                case "getPersistentData" -> save;
                case "getPlayerFleet" -> fleet(local);
                case "getEconomy" -> econ;
                case "getImportantPeople" -> important;
                case "getFaction" -> faction((String)args[0]);
                case "getIntelManager" -> manager;
                case "getListenerManager" -> listeners;
                case "getCampaignUI" -> proxy(CampaignUIAPI.class,(method,unused)->"getCurrentInteractionDialog".equals(method) ? dialog : null);
                case "getClock" -> proxy(CampaignClockAPI.class,(method,unused)->"getTimestamp".equals(method) ? 100L : null);
                case "getScripts" -> scripts;
                case "addScript" -> { scripts.add((EveryFrameScript)args[0]); yield null; }
                case "adjustPlayerReputation" -> {
                    if (!(args[1] instanceof PersonAPI person) || !(((RepActionEnvelope)args[0]).param instanceof CustomRepImpact impact))
                        yield new ReputationActionResponsePlugin.ReputationAdjustmentResult(0);
                    float delta=Math.round(impact.delta*100f)/100f;
                    person.getRelToPlayer().setRel(person.getRelToPlayer().getRel()+delta);
                    yield new ReputationActionResponsePlugin.ReputationAdjustmentResult(delta);
                }
                default -> null;
            });
            var versions=Map.of("nexerelin","0.12.2d","lw_lazylib","3.0.0","MagicLib","1.5.6");
            var mods=proxy(ModManagerAPI.class,(method,args)->switch(method) {
                case "isModEnabled" -> versions.containsKey(args[0]);
                case "getModSpec" -> proxy(ModSpecAPI.class,(name,unused)->"getVersion".equals(name) ? versions.get(args[0]) : null);
                default -> null;
            });
            settings=proxy(SettingsAPI.class,(name,args)->switch(name) {
                case "getMissionSpec" -> NexCaptiveOpening.ID.equals(args[0]) ? spec : null;
                case "getAllMissionSpecs" -> List.of(spec);
                case "getInstanceOfScript" -> new RemnantM1();
                case "getCommoditySpec" -> proxy(CommoditySpecAPI.class,(method,unused)->"getBasePrice".equals(method) ? 10_000f : null);
                case "getAllBarEventSpecs" -> List.of();
                case "getString" -> args[1].toString();
                case "getColor" -> Color.WHITE;
                case "getModManager" -> mods;
                default -> null;
            });
            factory=proxy(FactoryAPI.class,(name,args)->"createCargo".equals(name)
                    ? proxy(CargoAPI.class,(method,unused)->"getStacksCopy".equals(method) ? List.of() : null) : null);
            global.set("$daysSinceStart",181f);
            global.set(CoopStoryChainGate.GUEST_MEMORY_FLAG,!"H".equals(local));
            save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID,local);
            install();
            spec=new PersonMissionSpec(new JSONObject().put("mission id",NexCaptiveOpening.ID).put("plugin",RemnantM1.class.getName()));
            new BarEventManager();
        }

        void install() { Global.setSettings(settings); Global.setFactory(factory); Global.setSector(sector); }

        NexCaptiveOpening.Decision triPadChoice(boolean accept) {
            assertTrue(new Nex_CreateMission().execute("nex_remM1_begin",dialog,List.of(token(NexCaptiveOpening.ID)),scopes));
            var task=assertInstanceOf(RemnantM1.class,global.get(NexCaptiveOpening.REF));
            assertTrue(NexCaptiveOpening.rememberSeed(dialog,scopes));
            assertFalse(NexCaptiveOpening.rememberSeed(dialog,scopes));
            global.set(NexCaptiveOpening.SEEN,true);
            task.callEvent("nex_remM1_intro",dialog,List.of(token("beginIntro")),scopes);
            String choice=accept ? "nex_remM1_accept" : "nex_remM1_reject";
            options.add(choice);
            localRules.set("$option",choice);
            var decision=NexCaptiveOpening.fromDialog(sector,dialog,scopes);
            assertNotNull(decision);
            return NexCaptiveOpening.Decision.read(coop.net.CoopJson.parseObject(coop.compat.CoopNexCommandLedger.json(decision.wire())));
        }

        private FactionAPI faction(String id) {
            return factions.computeIfAbsent(id,key->proxy(FactionAPI.class,(name,args)->switch(name) {
                case "getId", "getDisplayName", "getDisplayNameLong" -> key;
                case "getCustomFloat" -> Factions.PERSEAN.equals(key) ? 1.5f
                        : Factions.HEGEMONY.equals(key) && "AICoreRepMult".equals(args[0]) ? 2f : 1f;
                case "getBaseUIColor", "getColor" -> Color.WHITE;
                case "createRandomPerson" -> dissonant;
                default -> null;
            }));
        }

        private PersonAPI person(String id,String role,Port market,String faction) {
            var memory=memory();
            var fullName=new FullName(id,"",FullName.Gender.FEMALE);
            var standing=new MutableValue(0);
            var relationship=proxy(RelationshipAPI.class,(name,args)->switch(name) {
                case "getRel" -> standing.get();
                case "setRel" -> { standing.set(((Number)args[0]).floatValue()); yield null; }
                default -> null;
            });
            return proxy(PersonAPI.class,(name,args)->switch(name) {
                case "getId" -> id;
                case "getPostId" -> role;
                case "getName" -> fullName;
                case "getGender" -> FullName.Gender.FEMALE;
                case "getImportance" -> PersonImportance.HIGH;
                case "getMemoryWithoutUpdate", "getMemory" -> memory;
                case "getMarket" -> market.market;
                case "getFaction" -> faction(faction);
                case "getRelToPlayer" -> relationship;
                default -> null;
            });
        }

        private CampaignFleetAPI makeFleet(String actor) {
            var memory=memory();
            var cargo=proxy(CargoAPI.class,(name,args)->"getCredits".equals(name) ? wallets.get(actor) : null);
            var dynamic=proxy(DynamicStatsAPI.class,(name,args)->switch(name) {
                case "getMod" -> new StatBonus();
                case "getStat" -> new MutableStat(1f);
                default -> null;
            });
            var stats=proxy(MutableFleetStatsAPI.class,(name,args)->"getDynamic".equals(name) ? dynamic : null);
            return proxy(CampaignFleetAPI.class,(name,args)->switch(name) {
                case "getId", "getName" -> actor;
                case "isAlive" -> true;
                case "getContainingLocation" -> placed.get(actor).location;
                case "getLocation" -> new Vector2f();
                case "getLocationInHyperspace" -> placed.get(actor).coordinates;
                case "getCargo" -> cargo;
                case "getStats" -> stats;
                case "getFleetData" -> proxy(FleetDataAPI.class,
                        (method,unused)->"getMembersListCopy".equals(method) ? List.of() : null);
                case "getMemoryWithoutUpdate", "getMemory" -> memory;
                case "getFaction" -> faction(Factions.PLAYER);
                default -> null;
            });
        }

        CampaignFleetAPI fleet(String id) { return fleets.get(id); }
        void place(String id,Port port) { placed.put(id,port); }
        boolean hostContact() { return intel.stream().anyMatch(exerelin.campaign.intel.SpecialContactIntel.class::isInstance); }
        CareerTransfers book() { return new CareerTransfers(save,local); }
        NexCaptiveCores cores(RemnantM1 mission) {
            return new NexCaptiveCores(sector,"H",book(),(actor,market)->placed.get(actor).id.equals(market),
                    ()->Map.of("A","A","B","B","C","C"),owners,Map.of(NativeCareerMissions.savedIdentity(sector,mission),mission));
        }

        private final class Port {
            final String id;
            final MemoryAPI flags=memory();
            final StarSystemAPI location;
            final Vector2f coordinates;
            final MarketAPI market;
            final SectorEntityToken token;
            PersonAPI speaker;
            final Set<PersonAPI> people=new LinkedHashSet<>(), listed=new LinkedHashSet<>();
            final CommDirectoryAPI directory=proxy(CommDirectoryAPI.class,(name,args)->switch(name) {
                case "addPerson" -> { listed.add((PersonAPI)args[0]); yield ((PersonAPI)args[0]).getId(); }
                case "removePerson" -> { listed.remove(args[0]); yield null; }
                case "getEntryForPerson" -> !listed.contains(args[0]) ? null
                        : proxy(CommDirectoryEntryAPI.class,(method,unused)->"getEntryData".equals(method) ? args[0] : null);
                default -> null;
            });

            Port(String id,String faction,float coordinate) {
                this.id=id;
                coordinates=new Vector2f(coordinate,0);
                location=proxy(StarSystemAPI.class,(name,args)->switch(name) {
                    case "getId", "getName", "getNameWithLowercaseTypeShort" -> id;
                    case "getLocation" -> coordinates;
                    default -> null;
                });
                var defense=new StatBonus();
                defense.modifyFlat("native",240f);
                var dynamic=proxy(DynamicStatsAPI.class,(name,args)->"getMod".equals(name) ? defense : null);
                var stats=proxy(MutableMarketStatsAPI.class,(name,args)->"getDynamic".equals(name) ? dynamic : null);
                token=proxy(SectorEntityToken.class,(name,args)->switch(name) {
                    case "getId", "getName" -> id;
                    case "getLocation" -> new Vector2f();
                    case "getLocationInHyperspace" -> coordinates;
                    case "getContainingLocation" -> location;
                    case "getStarSystem" -> location;
                    case "getMarket" -> market();
                    case "getMemoryWithoutUpdate", "getMemory" -> flags;
                    case "getActivePerson" -> speaker;
                    case "setActivePerson" -> { speaker=(PersonAPI)args[0]; yield null; }
                    case "isAlive" -> true;
                    default -> null;
                });
                market=proxy(MarketAPI.class,(name,args)->switch(name) {
                    case "getId", "getName" -> id;
                    case "getContainingLocation" -> location;
                    case "getStarSystem" -> location;
                    case "getFaction" -> faction(faction);
                    case "getFactionId" -> faction;
                    case "getPrimaryEntity" -> token;
                    case "getMemoryWithoutUpdate", "getMemory" -> flags;
                    case "isInEconomy" -> true;
                    case "getSize" -> 5;
                    case "getLocationInHyperspace" -> coordinates;
                    case "getStats" -> stats;
                    case "getCommDirectory" -> directory;
                    case "getPeopleCopy" -> List.copyOf(people);
                    case "addPerson" -> { people.add((PersonAPI)args[0]); yield null; }
                    case "removePerson" -> { people.remove(args[0]); yield null; }
                    default -> null;
                });
            }
            MarketAPI market() { return market; }
        }

        static MemoryAPI memory() { return ApiProxies.memory(new HashMap<>()); }
    }
}
