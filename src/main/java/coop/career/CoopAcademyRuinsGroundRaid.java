package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.listeners.GroundRaidObjectivesListener.RaidResultData;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins.Stage;
import com.fs.starfarer.api.impl.campaign.rulecmd.BaseCommandPlugin;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.AddRaidObjective.CustomRaidObjective;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.AddRaidObjective.CustomRaidObjectiveAdder;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.HostileFleetNearbyAndAware;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopStoryChainGate;
import coop.net.CoopJson;
import coop.seed.CoopSeedSync;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Executes the stock DECIV non-market raid locally and hands the resulting data to the authorized executor. */
public final class CoopAcademyRuinsGroundRaid {
    static final String KIND = "ACADEMY_DECIV_GROUND_RAID";
    static final String CHOICE = "OPEN_DECIV_NATIVE_GROUND_RAID";
    static final String DATA_SWAP = "RUINS_DATA_SWAP_RAID", DATA_SWAP_REVOKE = "RUINS_DATA_SWAP_RAID_REVOKE";
    static final String OUTPOST = "SECRET_OUTPOST_RAID", OUTPOST_REVOKE = "SECRET_OUTPOST_RAID_REVOKE";
    static final String NEX_SETTLEMENT = "NEX_SETTLEMENT_RAID", NEX_SETTLEMENT_REVOKE = "NEX_SETTLEMENT_RAID_REVOKE";
    private static final String SWAP_TARGET = "rdsm.";
    private static final String SETTLEMENT_TARGET = "deciv.";
    private static final String GOT_DATA = "$gaData_gotData";
    private static final String GAVE_COORDINATES = "$gaData_gaveCoordsToPirates";
    private static final String OBJECTIVE = "gaData";
    private static final int XP = 5000;
    private static final String RETURN_MENU = "CoopDecivGroundRaidMenu";
    private static final String SUCCESS_TRIGGER = "CoopDecivGroundRaidFinished";
    private static final String NATIVE_RESULT = "coop.career.decivGroundNativeResult.";
    private static final String NATIVE_TEMP = "$MarketCMD_temp";
    private static final Set<String> TARGETS = Set.of("library", "datavault", "archive", "laboratory");

    private enum State { PERMITTED, RESOLVING, READY, APPLIED, REFUSED }

    private record Attempt(String owner, String planet, String target, String token, boolean received) {
        Attempt receivedData() { return new Attempt(owner, planet, target, token, true); }
        CareerTransfers.Effect effect() { return new CareerTransfers.Effect(token, owner, KIND, target, planet, 1); }
        String wire() { return json(Map.of("owner", owner, "planet", planet, "target", target, "token", token, "received", received ? 1 : 0)); }
        static Attempt read(String raw) {
            if (raw == null) return null;
            var row = CoopJson.parseObject(raw);
            return new Attempt((String) row.get("owner"), (String) row.get("planet"), (String) row.get("target"),
                    (String) row.get("token"), ((Number) row.get("received")).intValue() == 1);
        }
    }

    private record Permit(String token, String owner, String planet, String target, String hash, State state, int losses) {
        Permit next(State state, int losses) { return new Permit(token, owner, planet, target, hash, state, losses); }
        AcademyContactRaid contact() { return AcademyContactRaid.named(target); }
        boolean dataSwap() { return target.startsWith(SWAP_TARGET); }
        boolean outpost() { return "rsom".equals(target); }
        boolean settlement() { return target.startsWith(SETTLEMENT_TARGET); }
        int experience() { return settlement() ? Integer.parseInt(target.substring(SETTLEMENT_TARGET.length())) : contact() == null ? XP : contact().experience(); }
        MarketCMD.RaidDangerLevel danger() {
            return settlement() ? MarketCMD.RaidDangerLevel.MINIMAL : contact() == null ? MarketCMD.RaidDangerLevel.LOW : contact().danger();
        }
        String icon() { return settlement() ? "genericIcon" : outpost() ? "smuggledPlunder" : dataSwap() ? "rdsm" : contact() == null ? OBJECTIVE : "genericIcon"; }
        String successTrigger() {
            if(settlement())return "CoopNexSettlementRaidFinished";
            if(outpost())return "CoopSecretOutpostRaidFinished";
            if(contact()==AcademyContactRaid.VIRENS_COMPOUND)return "CoopKnightCompoundRaidFinished";
            return dataSwap() ? "CoopRuinsDataSwapFinished" : contact() == null ? SUCCESS_TRIGGER : "CoopAcademyContactRaidFinished";
        }
        String objective() {
            if (settlement()) return "追回幸存者被夺走的物品";
            if (outpost()) return "突袭原委托指定的秘密前哨";
            if (dataSwap()) return "取回原版交易委托指定的数据";
            return contact() == null ? "Retrieve the data from the " + target : contact().label;
        }
        String wire() { return json(Map.of("token", token, "owner", owner, "planet", planet, "target", target,
                "hash", hash, "state", state.name(), "losses", losses)); }
        static Permit read(String raw) {
            if (raw == null) return null;
            var row = CoopJson.parseObject(raw);
            return new Permit((String) row.get("token"), (String) row.get("owner"), (String) row.get("planet"), (String) row.get("target"),
                    (String) row.get("hash"), State.valueOf((String) row.get("state")), ((Number) row.get("losses")).intValue());
        }
    }

    private static Map<String, String> attempts(SectorAPI sector) { return CareerBoard.table(sector.getPersistentData(), "academyRuinsGroundRaids"); }
    private static Map<String, String> permits(SectorAPI sector) { return CareerBoard.table(sector.getPersistentData(), "academyRuinsGroundPermits"); }
    private static Map<String, String> sites(SectorAPI sector) { return CareerBoard.table(sector.getPersistentData(), "academyRuinsGroundPermitSites"); }

    static boolean pending(SectorAPI sector, String missionId) { return attempts(sector).containsKey(missionId); }

    private static boolean owns(SectorAPI sector, String id, String owner) {
        return owner.equals(CareerBoard.table(sector.getPersistentData(), "owners").get(id));
    }

    private static PlanetAPI target(SectorAPI sector, GADataFromRuins mission) {
        var world = sector.getMemoryWithoutUpdate();
        var site = LegacyRuinsRelay.distractionTarget(mission);
        if (world == null || world.get(CoopAcademyRuinsMission.REFERENCE) != mission || world.getBoolean(GOT_DATA)
                || world.getBoolean(GAVE_COORDINATES) || mission.isEnding() || mission.isEnded()
                || !validPlanet(sector, site)) return null;
        return (PlanetAPI) site;
    }

    static boolean available(SectorAPI sector, GADataFromRuins mission, String id, String owner,
                             CampaignFleetAPI actor, ResearchCustody.Entry entry) {
        return entry != null && "BEFORE".equals(entry.state()) && owns(sector, id, owner)
                && id.equals(NativeCareerMissions.savedIdentity(sector, mission)) && !pending(sector, id)
                && !CoopAcademyRuinsDistraction.pending(sector, id) && !CoopAcademyRuinsParley.pending(sector, id)
                && actor != null && actor != sector.getPlayerFleet() && actor.isAlive() && !actor.isDespawning() && actor.getBattle() == null
                && NativeCareerMissions.near(actor, target(sector, mission)) && !CoopAcademyRuinsMission.adjacentThreat(actor);
    }

    static boolean begin(SectorAPI sector, GADataFromRuins mission, String id, String owner, CampaignFleetAPI actor,
                         ResearchCustody custody, CareerTransfers transfers) {
        if (!available(sector, mission, id, owner, actor, custody.get(id)) || Global.getFactory() == null) return false;
        var context = Global.getFactory().createMemory();
        var site = target(sector, mission);
        if (site == null || context == null || Float.compare(GADataFromRuins.RAID_DIFFICULTY, 100f) != 0) return false;
        mission.updateInteractionData(null, Map.of(MemKeys.LOCAL, context));
        String value = context.getString("$gaData_target");
        if (!valid(value, site.getId(), 1) || !"DECIV".equals(context.getString("$gaData_variation"))) return false;
        var row = new Attempt(owner, site.getId(), value, "deciv-ground." + UUID.randomUUID(), false);
        attempts(sector).put(id, row.wire());
        transfers.queue(row.effect());
        return true;
    }

    static void advance(SectorAPI sector, GADataFromRuins mission, String id, ResearchCustody custody, CareerTransfers transfers) {
        var journal = attempts(sector);
        var row = Attempt.read(journal.get(id));
        if (row == null || !id.equals(NativeCareerMissions.savedIdentity(sector, mission)) || !owns(sector, id, row.owner())) return;
        if (!row.received()) {
            switch (transfers.status(row.effect().id())) {
                case "PENDING" -> { transfers.queue(row.effect()); return; }
                case "REFUSED" -> { journal.remove(id); return; }
                case "APPLIED" -> {
                    var site = target(sector, mission);
                    if (site == null || !row.planet().equals(site.getId())) return;
                    row = row.receivedData();
                    journal.put(id, row.wire());
                }
                default -> { return; }
            }
        }
        var world = sector.getMemoryWithoutUpdate();
        var site = LegacyRuinsRelay.originalPlanet(mission);
        if (world == null || world.get(CoopAcademyRuinsMission.REFERENCE) != mission || site == null
                || !row.planet().equals(site.getId()) || sector.getEntityById(row.planet()) != site || !site.isAlive()) return;
        if (mission.getCurrentStage() == Stage.GO_TO_RUINS) {
            world.set(GOT_DATA, true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        if (mission.getCurrentStage() != Stage.GET_IN_COMMS_RANGE || !world.getBoolean(GOT_DATA)) return;
        var entry = custody.observe(id, Stage.GET_IN_COMMS_RANGE.name(), true, true, row.owner());
        if (row.owner().equals(entry.holder())) journal.remove(id);
    }

    static boolean valid(String item, String planet, int quantity) {
        return item != null && TARGETS.contains(item) && validSiteId(planet,quantity);
    }

    static boolean validDataSwap(String item, String planet, int quantity) {
        return item != null && item.startsWith(SWAP_TARGET) && valid(item.substring(SWAP_TARGET.length()),planet,quantity);
    }

    static CareerTransfers.Effect dataSwapPermit(String attempt,String actor,String target,String planet) {
        return new CareerTransfers.Effect(attempt+".raid",actor,DATA_SWAP,SWAP_TARGET+target,planet,1);
    }

    static CareerTransfers.Effect dataSwapRevocation(CareerTransfers.Effect e) {
        return new CareerTransfers.Effect(e.id()+".cancel",e.player(),OUTPOST.equals(e.kind())?OUTPOST_REVOKE:DATA_SWAP_REVOKE,e.item(),e.payload(),1);
    }

    static boolean validOutpost(String item,String site,int qty) {
        return "rsom".equals(item) && validSiteId(site,qty);
    }

    static boolean validSettlement(String id,String item,String site,int qty,boolean revoke) {
        return validSiteId(site,qty) && item.matches("deciv\\.(30|40|50)")
                && id.matches("nex\\.deciv\\.[a-f0-9-]{36}\\.raid"+(revoke ? "\\.cancel" : ""));
    }

    static CareerTransfers.Effect settlementPermit(String id,String owner,String site,int difficulty) {
        return new CareerTransfers.Effect("nex.deciv."+id+".raid",owner,NEX_SETTLEMENT,SETTLEMENT_TARGET+difficulty,site,1);
    }

    static CareerTransfers.Effect settlementRevocation(CareerTransfers.Effect root) {
        return new CareerTransfers.Effect(root.id()+".cancel",root.player(),NEX_SETTLEMENT_REVOKE,root.item(),root.payload(),1);
    }

    private static boolean validSiteId(String site,int count) {
        return site!=null && !site.isBlank() && site.length()<=160 && count==1;
    }

    static String apply(CareerTransfers.Effect effect, String hash, CampaignFleetAPI actor) {
        var sector = Global.getSector();
        if (!guest(sector) || actor == null || sector.getPlayerFleet() != actor || !localOwner(sector, effect.player())) return "WAIT";
        var row = Permit.read(permits(sector).get(effect.id()));
        if (row != null) return hash.equals(row.hash()) ? switch (row.state()) {
            case APPLIED -> "APPLIED";
            case REFUSED -> "REFUSED";
            default -> "WAIT";
        } : "REVIEW";
        var contact = AcademyContactRaid.KIND.equals(effect.kind()) ? AcademyContactRaid.named(effect.item()) : null;
        boolean settlement = NEX_SETTLEMENT.equals(effect.kind());
        var planet = settlement ? coop.seed.CoopWorldIdentityRegistry.resolveEntity(sector,effect.payload())
                : contact == null ? sector.getEntityById(effect.payload()) : contact.resolve(sector, effect.payload());
        if (!(settlement ? NexDecivView.eligibleSite(planet) : contact == null ? validPlanet(sector,planet,OUTPOST.equals(effect.kind())) : contact.validTarget(sector, planet))
               ) return "WAIT";
        var active = localPermit(sector, planet);
        if (active != null && active.state() != State.APPLIED && active.state() != State.REFUSED) return "WAIT";
        row = new Permit(effect.id(), effect.player(), effect.payload(), effect.item(), hash, State.PERMITTED, 0);
        save(sector, row);
        sites(sector).put(row.planet(), row.token());
        return "WAIT";
    }

    static String revoke(CareerTransfers.Effect cancellation, CampaignFleetAPI fleet) {
        var sector=Global.getSector();
        if (!guest(sector) || fleet==null || fleet!=sector.getPlayerFleet() || !localOwner(sector,cancellation.player())) return "WAIT";
        String token=cancellation.id().substring(0,cancellation.id().length()-".cancel".length());
        String kind=switch(cancellation.kind()) {
            case DATA_SWAP_REVOKE -> DATA_SWAP;
            case OUTPOST_REVOKE -> OUTPOST;
            case NEX_SETTLEMENT_REVOKE -> NEX_SETTLEMENT;
            default -> AcademyContactRaid.KIND;
        };
        var original=new CareerTransfers.Effect(token,cancellation.player(),kind,
                cancellation.item(),cancellation.payload(),1);
        String hash=CareerBoard.hash(json(original.wire()));
        var row=Permit.read(permits(sector).get(token));
        if (row==null) {
            // The withdrawal can arrive before its original authorization after a reconnect.
            save(sector,new Permit(token,original.player(),original.payload(),original.item(),hash,State.REFUSED,0));
            return "APPLIED";
        }
        if (!hash.equals(row.hash())) return "REVIEW";
        if (row.state()==State.APPLIED || row.state()==State.REFUSED) return "APPLIED";
        var site=row.settlement() ? coop.seed.CoopWorldIdentityRegistry.resolveEntity(sector,row.planet())
                : row.contact()==null?sector.getEntityById(row.planet()):row.contact().resolve(sector,row.planet());
        var listeners=sector.getListenerManager();
        if(site!=null && listeners!=null) {
            for (var adder:List.copyOf(listeners.getListeners(ScopedObjective.class)))
                if (adder.matches(row,site)) adder.retire(sector);
            if(site.getMarket()!=null && objective(tempFor(site),row,site)!=null)
                site.getMarket().getMemoryWithoutUpdate().unset(NATIVE_TEMP);
        }
        sector.getPersistentData().remove(NATIVE_RESULT+token);
        save(sector,row.next(State.REFUSED,row.losses()));
        return "APPLIED";
    }

    private static boolean localOwner(SectorAPI sector, String owner) {
        return owner.equals(sector.getPersistentData().get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID));
    }

    private static boolean guest(SectorAPI sector) {
        return sector != null && sector.getPersistentData() != null && sector.getMemoryWithoutUpdate() != null
                && sector.getMemoryWithoutUpdate().getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG);
    }

    private static boolean validPlanet(SectorAPI sector, SectorEntityToken target) {
        return validPlanet(sector,target,false);
    }

    private static boolean validPlanet(SectorAPI sector, SectorEntityToken target, boolean outpost) {
        return target instanceof PlanetAPI planet && planet.isAlive() && outpost!=planet.hasCondition(Conditions.DECIVILIZED)
                && planet.getMarket() != null && !planet.getMarket().isInEconomy()
                && planet.getId() != null && sector.getEntityById(planet.getId()) == planet;
    }

    private static Permit localPermit(SectorAPI sector, SectorEntityToken site) {
        if (!guest(sector) || site == null || site.getId() == null) return null;
        var token = sites(sector).get(site.getId());
        if (token == null && NexDecivView.eligibleSite(site)) token = sites(sector).get(NexDecivView.key(site));
        if (token == null && site.getMarket() != null)
            token = sites(sector).get(AcademyContactRaid.FALSE_IDOLS_STATION.address(site));
        var row = token == null ? null : Permit.read(permits(sector).get(token));
        return row != null && row.planet().equals(row.settlement() ? NexDecivView.key(site) : row.contact() == null ? site.getId() : row.contact().address(site))
                && localOwner(sector, row.owner()) && (row.settlement() ? NexDecivView.eligibleSite(site)
                : row.contact() == null ? validPlanet(sector,site,row.outpost()) : row.contact().validTarget(sector, site)) ? row : null;
    }

    private static void save(SectorAPI sector, Permit row) { permits(sector).put(row.token(), row.wire()); }

    /** The companion rule only opens the original non-market menu for the physically present permit owner. */
    public static boolean rule(String action, InteractionDialogAPI dialog, Map<String, MemoryAPI> memoryMap) {
        var sector = Global.getSector();
        if (dialog == null || sector == null) return false;
        var site = dialog.getInteractionTarget();
        if ("isolated".equals(action)) {
            var row = localPermit(sector, site);
            if (row != null && row.state() == State.READY) return true;
            var temp = !guest(sector) || site == null ? null : tempFor(site);
            return temp != null && temp.objectives != null && temp.objectives.stream().anyMatch(
                    candidate -> candidate instanceof CustomRaidObjective objective && objective.adder instanceof ScopedObjective);
        }
        var row = localPermit(sector, site);
        if (row == null) return false;
        var player = sector.getPlayerFleet();
        boolean nearby = player != null && player.isAlive() && !player.isDespawning() && player.getBattle() == null
                && NativeCareerMissions.near(player, site);
        return switch (action) {
            case "open" -> nearby && (row.state() != State.REFUSED && row.state() != State.APPLIED);
            case "menu" -> show(sector, dialog, memoryMap, row, nearby);
            case "prepare" -> nearby && row.state() == State.PERMITTED && prepare(sector, dialog, memoryMap, row);
            case "confirm" -> nearby && localRaidReady(sector,row) && row.state() == State.PERMITTED
                    && new NativeMarketRaid(sector, row).execute(null, dialog, Misc.tokenize("raidConfirm"), memoryMap);
            case "continue" -> nearby && row.state() == State.READY && restoreObjective(sector, site, row)
                    && new NativeMarketRaid(sector, row).execute(null, dialog, Misc.tokenize("raidConfirmContinue"), memoryMap);
            case "cancel" -> nearby && cancel(sector, dialog, row);
            default -> false;
        };
    }

    private static boolean show(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> memoryMap, Permit row, boolean nearby) {
        if (!nearby) return false;
        var options = dialog.getOptionPanel();
        options.clearOptions();
        if (row.state() == State.PERMITTED) {
            options.addOption(row.outpost() || row.settlement() ? row.objective() : row.dataSwap() ? "派遣陆战队回收交易数据" : row.contact() == null ? "考虑派遣陆战队回收学院资料" : row.contact().label,
                    "coopDecivNativeRaidPrepare");
            if (hostile(dialog, memoryMap) || !localRaidReady(sector,row)) options.setEnabled("coopDecivNativeRaidPrepare", false);
            if (!localRaidReady(sector,row)) dialog.getTextPanel().addPara("欧利纳杜的原行动需要关闭应答器并携带至少 100 名陆战队员。");
            options.addOption("撤回本机突袭授权", "coopDecivNativeRaidCancel");
        } else if (row.state() == State.READY && restoreObjective(sector, dialog.getInteractionTarget(), row)) {
            options.addOption("查看原版地面行动结果", MarketCMD.RAID_CONFIRM_CONTINUE);
        } else {
            dialog.getTextPanel().addPara("地面行动结果待核对。");
        }
        options.addOption("离开", "defaultLeave");
        return true;
    }

    private static boolean cancel(SectorAPI sector, InteractionDialogAPI dialog, Permit row) {
        if (row.state() != State.PERMITTED) return false;
        save(sector, row.next(State.REFUSED, 0));
        if (sector.getListenerManager() != null) {
            for (var adder : List.copyOf(sector.getListenerManager().getListeners(ScopedObjective.class))) {
                if (adder.matches(row, dialog.getInteractionTarget())) adder.retire(sector);
            }
        }
        dialog.dismiss();
        return true;
    }

    private static boolean prepare(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> memoryMap, Permit row) {
        if (sector.getListenerManager() == null || hostile(dialog, memoryMap) || !localRaidReady(sector,row)) return false;
        var entity = dialog.getInteractionTarget();
        var memory = BaseCommandPlugin.getEntityMemory(memoryMap);
        if (memory == null || memory != entity.getMemoryWithoutUpdate()) return false;
        var cargo=sector.getPlayerFleet().getCargo();
        if (cargo==null || cargo.getMarines()<1) {
            dialog.getTextPanel().addPara("舰队当前没有可部署的陆战队员。");
            return false;
        }
        int marines=cargo.getMarines();
        float difficulty = row.settlement() ? row.experience() : row.outpost()?com.fs.starfarer.api.impl.campaign.missions.RaidSecretOutpostMission.RAID_DIFFICULTY
                :row.dataSwap()?com.fs.starfarer.api.impl.campaign.missions.RuinsDataSwapMission.RAID_DIFFICULTY
                :row.contact() == null ? GADataFromRuins.RAID_DIFFICULTY : row.contact().difficulty();
        memory.set("$raidDifficulty", difficulty, 0f);
        memory.set("$raidGoBackTrigger", RETURN_MENU);
        memory.set("$raidRestrictToTrigger", row.successTrigger(), 0f);
        memory.set("$raidContinueTrigger", RETURN_MENU, 0f);
        var existing = sector.getListenerManager().getListeners(ScopedObjective.class);
        if (existing != null) {
            for (var adder:List.copyOf(existing)) {
                if (adder.matches(row,entity)) adder.retire(sector);
            }
        }
        new ScopedObjective(entity, row, marines);
        return new NativeMarketRaid(sector, row).execute(null, dialog, Misc.tokenize("raidNonMarket"), memoryMap);
    }

    private static boolean localRaidReady(SectorAPI sector,Permit row) {
        if (row.contact() != AcademyContactRaid.OLINADU_RELIC) return true;
        var fleet = sector.getPlayerFleet();
        return fleet != null && !fleet.isTransponderOn() && fleet.getCargo() != null && fleet.getCargo().getMarines() >= 100;
    }

    private static boolean hostile(InteractionDialogAPI dialog, Map<String, MemoryAPI> memoryMap) {
        return new HostileFleetNearbyAndAware().execute(null, dialog, List.of(), memoryMap);
    }

    private static MarketCMD.TempData tempFor(SectorEntityToken site) {
        var memory = site.getMarket() == null ? site.getMemoryWithoutUpdate() : site.getMarket().getMemoryWithoutUpdate();
        return memory != null && memory.get(NATIVE_TEMP) instanceof MarketCMD.TempData temp ? temp : null;
    }

    private static ScopedObjective objective(MarketCMD.TempData temp, Permit row, SectorEntityToken site) {
        if (temp == null || !temp.nonMarket || temp.raidType != MarketCMD.RaidType.VALUABLE || temp.objectives == null
                || temp.objectives.size() != 1 || !(temp.objectives.get(0) instanceof CustomRaidObjective objective)
                || !(objective.adder instanceof ScopedObjective adder) || !adder.matches(row, site)) return null;
        return adder;
    }

    private static boolean restoreObjective(SectorAPI sector, SectorEntityToken site, Permit row) {
        var saved = sector.getPersistentData().get(NATIVE_RESULT + row.token());
        if (!(saved instanceof MarketCMD.TempData result) || sector.getListenerManager() == null) return false;
        var adder = objective(result, row, site);
        if (adder == null) return false;
        site.getMarket().getMemoryWithoutUpdate().set(NATIVE_TEMP, result, 0f);
        adder.restore(sector);
        return true;
    }

    private static final class NativeMarketRaid extends MarketCMD {
        private final SectorAPI sector;
        private final Permit permit;

        NativeMarketRaid(SectorAPI sector, Permit permit) { this.sector = sector; this.permit = permit; }

        @Override protected void raidConfirm(boolean secret) {
            if (secret || permit.state() != State.PERMITTED || playerCargo == null || sector.getPlayerStats() == null
                    || hostile(dialog, memoryMap)) return;
            var objective=objective(temp,permit,entity);
            if (objective==null) return;
            int marines=playerCargo.getMarines();
            if (marines<1 || marines!=objective.preparedMarines) {
                text.addPara("舰队陆战队人数已变化，请重新准备地面行动。");
                options.removeOption(RAID_CONFIRM);
                options.addOption("重新准备地面行动", "coopDecivNativeRaidPrepare");
                return;
            }
            var selected = temp.objectives.get(0);
            if (selected.getMarinesAssigned() < selected.getMarinesRequired() || selected.getMarinesAssigned() > getNumMarineTokens()) return;
            save(sector, permit.next(State.RESOLVING, 0));
            super.raidConfirm(false);
            if (temp.xpGained == permit.experience() && temp.raidLoot != null && temp.marinesLost >= 0 && temp.marinesLost <= marines
                    && playerCargo.getMarines() == marines - temp.marinesLost) {
                sector.getPersistentData().put(NATIVE_RESULT + permit.token(), temp);
                save(sector, permit.next(State.READY, temp.marinesLost));
            }
        }

        @Override public void raidConfirmContinue() {
            var current = localPermit(sector, entity);
            if (current == null || current.state() != State.READY || temp.xpGained != current.experience() || current.losses() != temp.marinesLost
                    || sector.getPersistentData().get(NATIVE_RESULT + current.token()) != temp) return;
            var adder = objective(temp, current, entity);
            if (adder == null) return;
            adder.reporting = temp;
            try {
                super.raidConfirmContinue();
            } finally {
                adder.reporting = null;
            }
        }
    }

    private static final class ScopedObjective extends CustomRaidObjectiveAdder {
        private final String permit;
        private final int preparedMarines;
        private transient MarketCMD.TempData reporting;

        ScopedObjective(SectorEntityToken site, Permit row, int preparedMarines) {
            super(site.getMarket(), site, row.icon(), row.objective(), row.successTrigger(),
                    row.experience(), row.danger(), true, null);
            permit = row.token();
            this.preparedMarines = preparedMarines;
        }

        boolean matches(Permit row, SectorEntityToken site) {
            return site == entity && permit.equals(row.token()) && row.icon().equals(icon) && xp == row.experience()
                    && danger == row.danger() && row.successTrigger().equals(trigger) && showInCustomOnly;
        }

        void restore(SectorAPI sector) {
            var listeners = sector.getListenerManager();
            if (!listeners.hasListener(this)) {
                done = false;
                listeners.addListener(this);
            }
        }

        void retire(SectorAPI sector) {
            sector.getListenerManager().removeListener(this);
            done = true;
        }

        @Override public void reportRaidObjectivesAchieved(RaidResultData data, InteractionDialogAPI dialog, Map<String, MemoryAPI> memoryMap) {
            var sector = Global.getSector();
            if (dialog == null || !guest(sector) || sector.getCampaignUI() == null
                    || sector.getCampaignUI().getCurrentInteractionDialog() != dialog || data == null || data.entity != entity
                    || dialog.getInteractionTarget() != entity || data.market != market || data.type != MarketCMD.RaidType.VALUABLE
                    || reporting == null || data.objectives != reporting.objectives || data.objectives.size() != 1
                    || !(data.objectives.get(0) instanceof CustomRaidObjective objective) || objective.adder != this) return;
            var row = localPermit(sector, entity);
            if (row == null || row.state() != State.READY || data.xpGained != row.experience() || row.losses() != data.marinesLost || !matches(row, entity)) return;
            save(sector, row.next(State.APPLIED, data.marinesLost));
            sector.getPersistentData().remove(NATIVE_RESULT + row.token());
            super.reportRaidObjectivesAchieved(data, dialog, memoryMap);
        }
    }

    private CoopAcademyRuinsGroundRaid() {}
}
