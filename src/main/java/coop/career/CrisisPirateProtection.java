package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepRewards;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.intel.bases.PirateBaseIntel;
import com.fs.starfarer.api.impl.campaign.intel.events.HAPirateKingDealFactor;
import com.fs.starfarer.api.impl.campaign.intel.events.HostileActivityEventIntel;
import com.fs.starfarer.api.impl.campaign.rulecmd.HA_CMD;
import com.fs.starfarer.api.impl.campaign.shared.SharedData;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopMarketIds;
import coop.campaign.CoopPersonalReputation;
import coop.colony.CoopRaidOutcomeSync;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import static coop.compat.CoopNexCommandLedger.json;

/** A base-wide protection agreement whose dues and standing belong to its actual signer. */
final class CrisisPirateProtection {
    static final String PREFIX = "pirate-protection.";
    static final String FEE = "PIRATE_PROTECTION_DUES";
    static final String STANDING = "PIRATE_PROTECTION_STANDING";
    static final String ACCEPT = "psk_accept", CANCEL = "psk_cancelDealConfirm";
    private static final String PROOF = "pirateProtectionAudience";
    private static final String LINK = "$coopPirateProtectionOrder";
    private static final String OPEN = "OPEN", AMICABLE = "ENDED", BROKEN = "BROKEN", LOST = "BASE_LOST";
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Map<String,String> contracts;
    private final Function<String,CampaignFleetAPI> fleet;
    private final PirateProtectionMercenaries mercenaries;
    private final Map<String,Visit> visitors = new HashMap<>();

    private record Visit(String base,String option,long time) { }
    private record Penalty(String action,NativeKantaParley.Contact commander) {
        static Penalty read(String raw) {
            if (List.of("sign","cancel","break").contains(raw)) return new Penalty(raw,null);
            if (!(CoopJson.parse(raw) instanceof List<?> parts) || parts.size()!=2 || !(parts.get(0) instanceof String action)
                    || !(parts.get(1) instanceof List<?> identity)) throw new IllegalArgumentException("保护协议回执无效");
            return new Penalty(action,NativeKantaParley.Contact.read(identity));
        }
        String save() {return commander==null?action:json(List.of(action,commander.wire()));}
    }
    private record BattleAttack(String actor,String base,String order,String target,String penalty) {
        static BattleAttack read(List<?> raw) {
            return new BattleAttack((String)raw.get(0),(String)raw.get(1),(String)raw.get(2),(String)raw.get(3),(String)raw.get(4));
        }
        List<String> wire() {return List.of(actor,base,order,target,penalty);}
    }
    private record Deal(String nonce,String player,String base,String status) {
        static Deal read(String raw) {
            if (raw == null) return null;
            var row=(List<?>)CoopJson.parse(raw);
            return new Deal((String)row.get(0),(String)row.get(1),(String)row.get(2),(String)row.get(3));
        }
        String saved() { return json(List.of(nonce,player,base,status)); }
        Deal ended(String state) { return new Deal(nonce,player,base,state); }
        CareerTransfers.Effect standing(String actor,Penalty penalty) {
            return new CareerTransfers.Effect("pirate-deal."+nonce+"."+penalty.action(),actor,STANDING,base,penalty.save(),1);
        }
    }

    CrisisPirateProtection(SectorAPI sector,String host,CareerTransfers transfers) {
        this(sector,host,transfers,CoopGuestMirrorHandle::current);
    }

    CrisisPirateProtection(SectorAPI sector,String host,CareerTransfers transfers,Function<String,CampaignFleetAPI> fleet) {
        this.sector=sector;
        this.host=host;
        this.transfers=transfers;
        this.fleet=fleet;
        contracts=contracts(sector);
        mercenaries = new PirateProtectionMercenaries(sector,transfers,fleet,this::openPact);
    }

    private static Map<String,String> contracts(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(),"pirateProtectionContracts");
    }

    private static void recordBaseLoss(Map<String,String> contracts, String address, String order) {
        var saved = Deal.read(contracts.get(address));
        if (saved != null && OPEN.equals(saved.status()) && saved.nonce().equals(order)) {
            contracts.put(address,saved.ended(LOST).saved());
        }
    }

    private static PirateBaseIntel base(SectorAPI sector,MarketAPI market) {
        if (sector == null || sector != Global.getSector() || market==null || sector.getIntelManager()==null || market.getPrimaryEntity()==null
                || market.getFaction()==null) return null;
        var intel=PirateBaseIntel.getIntelFor(market);
        return intel!=null && !intel.isEnded() && !intel.isEnding() && intel.getEntity()==market.getPrimaryEntity()
                && intel.getSystem()!=null && intel.getBaseCommander()!=null && intel.getBaseCommander().getFaction()!=null ? intel : null;
    }

    private static PirateBaseIntel local(SectorAPI sector,InteractionDialogAPI dialog) {
        var target=dialog==null?null:dialog.getInteractionTarget();
        var base=base(sector,target==null?null:target.getMarket());
        return base!=null && target.getActivePerson()==base.getBaseCommander() && dialog.getOptionPanel()!=null ? base : null;
    }

    static String nativeOption(SectorAPI sector,InteractionDialogAPI dialog) {
        if(local(sector,dialog)==null)return "";
        var panel=dialog.getOptionPanel();
        if(panel.hasOption(CANCEL))return CANCEL;
        return panel.hasOption(ACCEPT)?ACCEPT:"";
    }

    static boolean managed(SectorAPI sector,InteractionDialogAPI dialog) {
        var base=local(sector,dialog);
        return base!=null && base.playerHasDealWithBaseCommander() && base.getBaseCommander().getMemoryWithoutUpdate().contains(LINK);
    }

    static String protectionOrder(SectorAPI sector,MarketAPI market) {
        var base=base(sector,market);
        if (base==null || !base.playerHasDealWithBaseCommander()) return "";
        var order=base.getBaseCommander().getMemoryWithoutUpdate().get(LINK);
        return order instanceof String token && token.matches("[a-f0-9-]{36}") ? token : "";
    }

    static void write(SectorAPI sector,Map<String,Object> body) {
        body.put("pirateProtectionVersion",1);
        var ui=sector.getCampaignUI();
        var dialog=ui==null?null:ui.getCurrentInteractionDialog();
        var option=nativeOption(sector,dialog);
        if(!option.isEmpty())body.put(PROOF,List.of(CoopMarketIds.address(dialog.getInteractionTarget().getMarket()),option));
    }

    void observe(String actor,Map<String,Object> message) {
        visitors.remove(actor);
        if (!(message.get(PROOF) instanceof List<?> row) || row.size()!=2 || !(row.get(0) instanceof String id) || !address(id)
                || !ACCEPT.equals(row.get(1)) && !CANCEL.equals(row.get(1))) return;
        visitors.put(actor,new Visit(id,(String)row.get(1),System.nanoTime()));
    }

    private Visit visit(String actor) {
        var proof=visitors.get(actor);
        if(proof==null || System.nanoTime()-proof.time()>5_000_000_000L)return null;
        var market=CoopMarketIds.market(sector,proof.base());
        var visitor=fleet.apply(actor);
        return market!=null && visitor!=null && visitor.getBattle()==null && !visitor.isInHyperspaceTransition()
                && NativeCareerMissions.near(visitor,market.getPrimaryEntity()) ? proof : null;
    }

    List<CareerBoard.Card> cards(String actor) {
        if (host.equals(actor) || sector != Global.getSector()) return List.of();
        var rows = new ArrayList<>(agreementCards(actor));
        rows.addAll(mercenaries.cards(actor));
        return rows;
    }

    private List<CareerBoard.Card> agreementCards(String actor) {
        if(host.equals(actor) || sector!=Global.getSector() || Global.getSettings()==null)return List.of();
        var proof=visit(actor);
        if(proof==null)return List.of();
        var base=base(sector,CoopMarketIds.market(sector,proof.base()));
        if(base==null)return List.of();
        String id=PREFIX+CareerBoard.hash(proof.base());
        var existing=Deal.read(contracts.get(proof.base()));
        if(ACCEPT.equals(proof.option()) && !base.playerHasDealWithBaseCommander() && (existing==null || !OPEN.equals(existing.status()))) {
            int monthly=HA_CMD.computePirateProtectionPaymentPerMonth(base);
            if(monthly<0 || !HA_CMD.baseInvolved(base.getSystem(),base))return List.of();
            return List.of(CareerBoard.Card.of(id,8,"与当前海盗基地签订保护协议",
                    "由签署人承担整份协议。当月按现有殖民地收入估算为 "+monthly+" 信用点。",actor,proof.base(),"等待签署",Integer.toString(monthly),
                    List.of(new CareerBoard.Choice("accept","确认签订并承担保护费"))));
        }
        if(CANCEL.equals(proof.option()) && existing!=null && OPEN.equals(existing.status()) && actor.equals(existing.player())
                && base.playerHasDealWithBaseCommander())
            return List.of(CareerBoard.Card.of(id,8,"本人解除海盗保护协议","解除将影响本人与基地指挥官及其势力的关系。",actor,proof.base(),
                    "保护协议有效",existing.saved(),List.of(new CareerBoard.Choice("cancel","确认解除本人协议"))));
        return List.of();
    }

    String execute(String actor,CareerBoard.Card card,String action) {
        if (card.id().startsWith(PirateProtectionMercenaries.PREFIX)) return mercenaries.execute(actor,card,action);
        if (!cards(actor).contains(card) || card.choices().stream().noneMatch(option->action.equals(option.id())))return "原基地、报价或签署人已变化";
        var base=base(sector,CoopMarketIds.market(sector,card.target()));
        if(base==null)return "原基地已经失效";
        if("cancel".equals(action)) {
            var active=Deal.read(contracts.get(card.target()));
            var script=activeScript(base,active);
            if(script==null)return "原生保护协议待核";
            script.endDeal(true,null);
            return "已解除本人的原海盗保护协议";
        }
        var deal=new Deal(UUID.randomUUID().toString(),actor,card.target(),OPEN);
        contracts.put(deal.base(),deal.saved());
        base.getBaseCommander().getMemoryWithoutUpdate().set(LINK,deal.nonce());
        base.setPlayerHasDealWithBaseCommander(true);
        base.getSystem().addScript(new PersonalStationDeal(base,deal,host));
        var activity=HostileActivityEventIntel.get();
        if(activity!=null) {
            int tier=Math.max(0,Math.min(4,base.getTier().ordinal()));
            activity.addFactor(new HAPirateKingDealFactor(-Global.getSettings().getIntFromArray("HA_pirateBase",tier)),null);
        }
        transfers.queue(deal.standing(actor,new Penalty("sign",NativeKantaParley.Contact.capture(base.getBaseCommander()))));
        return "已按实际签署人登记保护协议和费用";
    }

    private boolean openPact(String address,String order) {
        var deal = Deal.read(contracts.get(address));
        return deal != null && OPEN.equals(deal.status()) && order.equals(deal.nonce())
                && order.equals(protectionOrder(sector,CoopMarketIds.market(sector,address)));
    }

    void advance() { mercenaries.advance(); }

    private static PersonalStationDeal activeScript(PirateBaseIntel base,Deal active) {
        var scripts=base.getSystem().getScripts().stream().filter(PersonalStationDeal.class::isInstance)
                .map(PersonalStationDeal.class::cast).filter(script->script.intelIs(base)
                        && script.agreement().nonce().equals(active.nonce()) && !script.isDone()).toList();
        return scripts.size()==1?scripts.get(0):null;
    }

    void observeRaid(String actor,CoopRaidOutcomeSync.Outcome outcome) {
        if (host.equals(actor) || !actor.equals(outcome.actingPlayerId()) || outcome.protectionOrder().isEmpty()) return;
        var market=CoopMarketIds.market(sector,outcome.marketId());
        var base=base(sector,market);
        var attacker=fleet.apply(actor);
        if (base==null || attacker==null || !attacker.isAlive() || !NativeCareerMissions.near(attacker,base.getEntity())) return;
        var active=Deal.read(contracts.get(CoopMarketIds.address(market)));
        if (active==null || !active.nonce().equals(outcome.protectionOrder()) || !OPEN.equals(active.status())) return;
        var script=activeScript(base,active);
        if (script!=null) script.close(false,null,actor);
    }

    private Map<String,String> battleAttacks() {
        return CareerBoard.table(sector.getPersistentData(),"pirateProtectionBattleAttacks");
    }

    void observeBattle(String round,String actor,Map<String,CampaignFleetAPI> targets) {
        var bound=CoopEncounterRounds.get(sector.getPersistentData(),round);
        if (bound==null || host.equals(actor) || !actor.equals(bound.authority()) || !bound.players().contains(actor)
                || battleAttacks().containsKey(round)) return;
        var matches=new ArrayList<List<String>>();
        var visitor=fleet.apply(actor);
        boolean identified=visitor!=null && visitor.isTransponderOn();
        for (var saved:contracts.values()) {
            var deal=Deal.read(saved);
            if (!OPEN.equals(deal.status())) continue;
            var base=base(sector,CoopMarketIds.market(sector,deal.base()));
            if (base==null || !base.playerHasDealWithBaseCommander() || activeScript(base,deal)==null) continue;
            var station=Misc.getStationFleet(base.getEntity());
            if (station==null) continue;
            var target=targets.entrySet().stream().filter(e->bound.targets().contains(e.getKey()) && e.getValue()!=null
                    && e.getValue().getContainingLocation()==base.getEntity().getContainingLocation()
                    && (e.getValue()==station || identified && Misc.getSourceMarket(e.getValue())==base.getMarket())).findFirst();
            if (target.isEmpty()) continue;
            var penalty=new Penalty("break",NativeKantaParley.Contact.capture(base.getBaseCommander()));
            matches.add(new BattleAttack(actor,deal.base(),deal.nonce(),target.get().getKey(),penalty.save()).wire());
        }
        if (!matches.isEmpty()) battleAttacks().put(round,json(matches));
    }

    void settleBattle(String round,String actor) {
        String raw=battleAttacks().get(round);
        if (raw==null) return;
        var bound=CoopEncounterRounds.get(sector.getPersistentData(),round);
        if (bound==null || !actor.equals(bound.authority())) return;
        for (Object value:(List<?>)CoopJson.parse(raw)) {
            var attack=BattleAttack.read((List<?>)value);
            if (!actor.equals(attack.actor()) || !bound.targets().contains(attack.target())) continue;
            var deal=Deal.read(contracts.get(attack.base()));
            if (deal==null || !attack.order().equals(deal.nonce()) || !List.of(OPEN,LOST).contains(deal.status())) continue;
            var base=base(sector,CoopMarketIds.market(sector,deal.base()));
            var script=base==null?null:activeScript(base,deal);
            if (script!=null) script.close(false,null,actor);
            else if (base==null) {
                transfers.queue(deal.standing(actor,Penalty.read(attack.penalty())));
                contracts.put(deal.base(),deal.ended(BROKEN).saved());
            }
        }
        battleAttacks().remove(round);
    }

    void releaseEncounter(String encounter) {
        battleAttacks().keySet().removeIf(id->{
            var round=CoopEncounterRounds.get(sector.getPersistentData(),id);
            return round==null || encounter.equals(round.encounter());
        });
    }

    private static final class PersonalStationDeal extends HA_CMD.StationKingScript {
        private final String saved;
        private final String nativePlayer;
        private transient Deal parsed;
        private PirateProtectionMercenaries.Arrival signerArrival;
        PersonalStationDeal(PirateBaseIntel intel,Deal agreement,String nativePlayer) {
            super(intel);saved=agreement.saved();this.nativePlayer=nativePlayer;
        }
        private Deal agreement() { if (parsed == null) parsed = Deal.read(saved); return parsed; }
        private boolean intelIs(PirateBaseIntel base) {return intel==base;}

        @Override public void reportCurrentLocationChanged(LocationAPI previous,LocationAPI next) {
            if (nativePlayer.equals(agreement().player())) super.reportCurrentLocationChanged(previous,next);
        }

        @Override public void advance(float amount) {
            if (isDone()) return;
            if (intel.isEnding() || intel.isEnded()) {
                var deal = agreement();
                recordBaseLoss(contracts(Global.getSector()),deal.base(),deal.nonce());
                super.advance(amount);
                return;
            }
            var signer = CoopGuestMirrorHandle.current(agreement().player());
            if (!nativePlayer.equals(agreement().player()) && intel.playerHasDealWithBaseCommander()) {
                if (signerArrival == null) signerArrival = new PirateProtectionMercenaries.Arrival();
                if (signerArrival.entered(signer,intel.getSystem())) super.reportCurrentLocationChanged(null,intel.getSystem());
                if (signer != null && signer.getContainingLocation() == intel.getSystem() && !intel.getSystem().isCurrentLocation())
                    extendLocalProtection();
            }
            super.advance(amount);
        }

        private void extendLocalProtection() {
            var station = Misc.getStationFleet(intel.getEntity());
            var fleets = new ArrayList<>(intel.getSystem().getFleets());
            if (station != null) fleets.add(station);
            for (var fleet : fleets) if (fleet != null && (fleet == station || Misc.getSourceMarket(fleet) == intel.getMarket())) {
                var memory = fleet.getMemoryWithoutUpdate();
                Misc.setFlagWithReason(memory,MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE,"psk_deal",true,.1f);
                memory.set(MemFlags.MEMORY_KEY_ALLOW_PLAYER_BATTLE_JOIN_TOFF,true,.1f);
            }
        }

        @Override public void spawnMerc() {
            var deal = agreement();
            if (nativePlayer.equals(deal.player())) { super.spawnMerc(); return; }
            var sector = Global.getSector();
            if (sector == null || !intel.playerHasDealWithBaseCommander() || !deal.nonce().equals(protectionOrder(sector,intel.getMarket()))) return;
            PirateProtectionMercenaries.spawn(sector,intel,CoopGuestMirrorHandle.current(deal.player()),random,deal.nonce(),deal.player(),deal.base());
        }

        @Override public void reportEconomyTick(int index) {
            if(isDone() || intel.isEnded() || intel.isEnding() || !intel.playerHasDealWithBaseCommander())return;
            var sector=Global.getSector();var clock=sector.getClock();
            if(clock==null || clock.getCycle()<=0 || clock.getMonth()<1 || clock.getMonth()>12 || index<0 || index>999)return;
            var agreement=agreement();
            var current=Deal.read(contracts(sector).get(agreement.base()));
            if (current==null || !OPEN.equals(current.status()) || !agreement.nonce().equals(current.nonce())
                    || !agreement.nonce().equals(intel.getBaseCommander().getMemoryWithoutUpdate().get(LINK))) return;
            int fee=HA_CMD.computePirateProtectionPaymentPerTick(intel);
            if(fee<=0)return;
            String id="pirate-deal."+agreement.nonce()+".fee."+clock.getCycle()+"-"+clock.getMonth()+"-"+index;
            var billed=CareerBoard.table(sector.getPersistentData(),"pirateProtectionBilled");
            int saved=Integer.parseInt(billed.computeIfAbsent(id,key->Integer.toString(fee)));
            CareerTransfers.queue(sector.getPersistentData(),new CareerTransfers.Effect(id,agreement.player(),FEE,agreement.base(),"",saved));
        }

        @Override public void endDeal(boolean amicable,InteractionDialogAPI dialog) {
            close(amicable,dialog,amicable?agreement().player():nativePlayer);
        }

        void close(boolean amicable,InteractionDialogAPI dialog,String responsible) {
            if (isDone() || !intel.playerHasDealWithBaseCommander())return;
            var sector=Global.getSector();
            var agreement=agreement();
            var current=Deal.read(contracts(sector).get(agreement.base()));
            if (current==null || !current.nonce().equals(agreement.nonce()) || !OPEN.equals(current.status())) return;
            intel.setPlayerHasDealWithBaseCommander(false);
            intel.getBaseCommander().getMemoryWithoutUpdate().unset(LINK);
            var ended=agreement.ended(amicable?AMICABLE:BROKEN);
            contracts(sector).put(ended.base(),ended.saved());
            var penalty=new Penalty(amicable?"cancel":"break",NativeKantaParley.Contact.capture(intel.getBaseCommander()));
            CareerTransfers.queue(sector.getPersistentData(),agreement.standing(responsible,penalty));
            var station=Misc.getStationFleet(intel.getEntity());
            var fleets=new ArrayList<>(intel.getSystem().getFleets());
            if(station!=null)fleets.add(station);
            for(var fleet:fleets)if(fleet!=null && (fleet==station || Misc.getSourceMarket(fleet)==intel.getMarket())) {
                var memory=fleet.getMemoryWithoutUpdate();
                Misc.setFlagWithReason(memory,MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE,"psk_deal",false,0f);
                memory.unset(MemFlags.MEMORY_KEY_ALLOW_PLAYER_BATTLE_JOIN_TOFF);
            }
            setDone();
            intel.sendUpdateIfPlayerHasIntel(amicable?PirateBaseIntel.DEAL_CANCELLED_PARAM:PirateBaseIntel.DEAL_BROKEN_PARAM,
                    dialog==null?null:dialog.getTextPanel());
        }
    }

    Map<String,Object> snapshot() {
        if(contracts.isEmpty())return Map.of();
        var intel = sector.getIntelManager()==null ? null : sector.getIntelManager().getIntel(PirateBaseIntel.class);
        if (intel!=null) for (var entry:intel) {
            if (!(entry instanceof PirateBaseIntel original) || !original.isEnding() && !original.isEnded()) continue;
            var commander = original.getBaseCommander();
            var memory = commander==null ? null : commander.getMemoryWithoutUpdate();
            if (memory!=null && memory.get(LINK) instanceof String order) {
                recordBaseLoss(contracts,CoopMarketIds.address(original.getMarket()),order);
            }
        }
        return Map.of("deals",contracts.values().stream().map(Deal::read)
                .map(d->List.of(d.base(),d.nonce(),d.status())).toList());
    }

    static void mirror(SectorAPI sector,Map<String,Object> status) {
        if(!(status.get("deals") instanceof List<?> rows) || rows.size()>128)return;
        for(var entry:rows) {
            if(!(entry instanceof List<?> data) || data.size()!=3 || !(data.get(0) instanceof String address) || !address(address)
                    || !(data.get(1) instanceof String token) || !token.matches("[a-f0-9-]{36}")
                    || !(data.get(2) instanceof String state) || !List.of(OPEN,AMICABLE,BROKEN,LOST).contains(state))continue;
            var base=base(sector,CoopMarketIds.market(sector,address));
            if(base==null)continue;
            var memory=base.getBaseCommander().getMemoryWithoutUpdate();
            if(OPEN.equals(state)) {
                memory.set(LINK,token);
                base.setPlayerHasDealWithBaseCommander(true);
            } else if(token.equals(memory.get(LINK))) {
                memory.unset(LINK);
                base.setPlayerHasDealWithBaseCommander(false);
            }
        }
    }

    private static boolean address(String key) {return key!=null&&!key.isBlank()&&key.length()<=160;}
    static boolean valid(String kind,String id,String base,String payload,int amount) {
        if(!address(base))return false;
        if (FEE.equals(kind)) return id.matches("pirate-deal\\.[a-f0-9-]{36}\\.fee\\.[0-9]{1,8}-(?:[1-9]|1[0-2])-[0-9]{1,3}")
                && payload.isEmpty() && amount>0;
        try {
            var verb=Penalty.read(payload).action();
            return List.of("sign","cancel","break").contains(verb) && id.matches("pirate-deal\\.[a-f0-9-]{36}\\."+verb) && amount==1;
        } catch (RuntimeException invalid) {return false;}
    }

    static String apply(CareerTransfers.Effect effect,String hash,Map<String,String> receipts) {
        var sector=Global.getSector();
        if(sector==null || sector.getPlayerFaction()==null)return "WAIT";
        String previous=receipts.get(effect.id());
        if(previous!=null)return hash.equals(previous)?"APPLIED":"REVIEW";
        var base=base(sector,CoopMarketIds.market(sector,effect.item()));
        if(FEE.equals(effect.kind())) {
            var shared=SharedData.getData();
            if(shared==null || shared.getCurrentReport()==null)return "WAIT";
            var report=shared.getCurrentReport();var node=report.getNode(report.getColoniesNode(),effect.id());
            node.name="海盗保护费";
            node.upkeep=effect.quantity();
            if(base!=null)node.mapEntity=base.getEntity();
        } else {
            var penalty=Penalty.read(effect.payload());
            var person=base==null ? null : base.getBaseCommander();
            var commander=penalty.commander();
            if (commander!=null && (person==null || !commander.id().equals(person.getId()))) {
                person=PersonalStoryStanding.resolvePerson(sector,effect.player(),commander);
            }
            if (person==null || person.getFaction()==null) return "WAIT";
            if (commander!=null && (!commander.id().equals(person.getId())
                    || !commander.faction().equals(person.getFaction().getId()))) return "REVIEW";
            boolean sign="sign".equals(penalty.action()), cancel="cancel".equals(penalty.action());
            float faction=sign?RepRewards.MEDIUM:cancel?-(RepRewards.MEDIUM+0.01f):-2f*RepRewards.MEDIUM;
            float contact=sign?RepRewards.HIGH:cancel?-(RepRewards.HIGH+0.01f):-2f*RepRewards.HIGH;
            String affiliation=person.getFaction().getId();
            String result=CoopPersonalReputation.applyFaction(sector,effect.player(),effect.id()+".faction",hash,affiliation,faction,null);
            if(!"APPLIED".equals(result))return result;
            result=CoopPersonalReputation.applyPerson(sector,effect.player(),effect.id()+".person",hash,person,contact,null);
            if(!"APPLIED".equals(result))return result;
            if(!sign && !cancel)Misc.incrUntrustwortyCount();
        }
        receipts.put(effect.id(),hash);
        return "APPLIED";
    }
}
