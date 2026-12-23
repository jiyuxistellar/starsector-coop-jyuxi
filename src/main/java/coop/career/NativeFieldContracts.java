package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.missions.CheapCommodityMission;
import com.fs.starfarer.api.impl.campaign.missions.DeadDropMission;
import com.fs.starfarer.api.impl.campaign.missions.SpySatDeployment;
import com.fs.starfarer.api.impl.campaign.missions.academy.GABuyArtifact;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAOutpost;
import com.fs.starfarer.api.impl.campaign.missions.academy.GARansomResearcher;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import coop.net.CoopJson;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Function;
import static coop.compat.CoopNexCommandLedger.json;

/** Actor-bound mission-node interactions and Academy commerce negotiated at the native contact's market. */
final class NativeFieldContracts {
    private static final String ACTION = "MISSION_FIELD.";
    private static final String REMOTE_PICKUP_RECEIPT = "$coop_cheapCom_pickupReceipt";
    private static final VarHandle ARTIFACT = field(GABuyArtifact.class, "costNormal", int.class);
    private static final VarHandle RANSOM = field(GARansomResearcher.class, "costNormal", int.class);
    private static final VarHandle ARTIFACT_LOW=field(GABuyArtifact.class,"costVeryLow",int.class);
    private static final VarHandle RANSOM_LOW=field(GARansomResearcher.class,"costVeryLow",int.class);
    private static final VarHandle ARTIFACT_VARIANT=field(GABuyArtifact.class,"variation",GABuyArtifact.Variation.class);
    private static final VarHandle RANSOM_VARIANT=field(GARansomResearcher.class,"variation",GARansomResearcher.Variation.class);
    private static final VarHandle PIRATE_PRICE = field(GADerelictArtifact.class,"piratePayment",int.class);
    private static final VarHandle SCAV_PRICE = field(GADerelictArtifact.class,"scavPayment",int.class);
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Function<String,CampaignFleetAPI> fleets;
    private final BiPredicate<String,String> docked;
    private final Map<String,String> payments;
    private final Map<String,String> outpostRewards;
    private final Map<String,String> raids;
    private final Map<String,SpySatMissionSites.Visit> spySatVisits=new java.util.HashMap<>();
    private final AcademyOutpostParley outpostParley;

    private record Action(String key, String text, String flag, String next, BaseHubMission.ImportanceData marker,
                          boolean local, int fee) {
        String choice() { return ACTION + key + "." + fee; }
        Action quote(String option, String label, int cost) {
            return new Action(key + "." + option, label, flag, next, marker, local, cost);
        }
    }

    NativeFieldContracts(SectorAPI sector, String host, CareerTransfers transfers, Function<String,CampaignFleetAPI> fleets,
                         BiPredicate<String,String> docked) {
        this.sector = sector;
        this.host = host;
        this.transfers = transfers;
        this.fleets = fleets;
        this.docked = docked;
        payments = CareerBoard.table(sector.getPersistentData(), "fieldContractPayments");
        raids = CareerBoard.table(sector.getPersistentData(), "academyContactRaids");
        outpostRewards=CareerBoard.table(sector.getPersistentData(),"outpostReturnRewards");
        outpostParley = new AcademyOutpostParley(sector, transfers);
    }

    private static VarHandle field(Class<?> type, String name, Class<?> value) {
        try { return MethodHandles.privateLookupIn(type, MethodHandles.lookup()).findVarHandle(type, name, value); }
        catch (ReflectiveOperationException ex) { return null; }
    }

    static int advanceAmount(Object mission) {
        var getter = "gaBA".equals(AcademyAdvances.family(mission)) ? ARTIFACT : "gaRR".equals(AcademyAdvances.family(mission)) ? RANSOM : null;
        if (getter == null) return 0;
        int value = (int)getter.get(mission);
        return value > 0 && value <= 100_000_000 ? value : 0;
    }
    private void pickedUp(String id, BaseHubMission mission, String actor) {
        if (mission instanceof GADerelictArtifact && mission.getCurrentStage() == GADerelictArtifact.Stage.RETURN_TO_ACADEMY) {
            var global = sector.getMemoryWithoutUpdate();
            if (global.get("$gaDA_ref") == mission && global.getBoolean("$gaDA_gotWidget"))
                new ResearchCustody(sector.getPersistentData()).confirmAcquisition(id, "RETURN_TO_ACADEMY", actor);
        } else if (!AcademyAdvances.family(mission).isEmpty() && "RETURN_TO_ACADEMY".equals(String.valueOf(mission.getCurrentStage()))) {
            new ResearchCustody(sector.getPersistentData()).observe(id,"RETURN_TO_ACADEMY",true,true,actor);
        }
    }
    boolean pending(String id) {
        return payments.containsKey(id) || raids.containsKey(id) || outpostParley.pending(id) || NativeSpySatDeployment.pending(sector,id);
    }

    void observeSpySat(String actor,Map<String,Object> report) {
        var visit=SpySatMissionSites.readVisit(report);
        if (visit==null) spySatVisits.remove(actor);
        else spySatVisits.put(actor,visit);
    }

    static boolean fieldDialogInUse(IntelInfoPlugin intel, InteractionDialogAPI dialog) {
        if (!(intel instanceof GAOutpost || intel instanceof GADerelictArtifact || !AcademyAdvances.family(intel).isEmpty())
                || dialog == null || dialog.getInteractionTarget() == null)
            return false;
        var mission = (BaseHubMission) intel;
        if (mission.getCurrentStage() == null) return false;
        var data = mission.getData(mission.getCurrentStage());
        if (data == null || data.important == null) return false;
        var target = dialog.getInteractionTarget();
        return data.important.stream().anyMatch(mark -> mark != null && (mark.entity == target
                || mark.person != null && mark.person.getMarket() != null && mark.person.getMarket() == target.getMarket()));
    }

    CareerBoard.Choice choice(String id, IntelInfoPlugin intel, String owner, String player, InteractionDialogAPI dialog) {
        if (pending(id)) return null;
        var act = resolve(intel, owner, player, dialog);
        return act == null || !hasTurnInCustody(id, intel, player, act) ? null
                : new CareerBoard.Choice(act.choice(), act.text() + (act.fee() == 0 ? "" : " · " + act.fee() + " 信用点"));
    }

    private boolean hasTurnInCustody(String id, Object intel, String player, Action action) {
        if (AcademyAdvances.family(intel).isEmpty() || !"COMPLETED".equals(action.next())) return true;
        var custody = new ResearchCustody(sector.getPersistentData());
        var held = custody.get(id);
        return held == null || !ResearchCustody.carries(held) || custody.deliverable(held, player);
    }

    List<CareerBoard.Choice> choices(String id,IntelInfoPlugin intel,String owner,String player,InteractionDialogAPI dialog){
        var original=choice(id,intel,owner,player,dialog);
        if(original==null)return List.of();
        var base=resolve(intel,owner,player,dialog);
        var low=discount(intel,base,fleets.apply(player));
        var options = new ArrayList<CareerBoard.Choice>();
        options.add(original);
        if (rogueOutpost(intel, base))
            options.addAll(outpostParley.choices(id, (GAOutpost) intel, player, base.marker.entity));
        if (low != null) options.add(new CareerBoard.Choice(low.choice(), low.text()+" · "+low.fee()+" 信用点"));
        for (var alternate : purchaseAlternatives(intel, base))
            options.add(new CareerBoard.Choice(alternate.choice(),
                    alternate.text() + (alternate.fee() == 0 ? "" : " · " + alternate.fee() + " 信用点")));
        for (var alternate : artifactAlternatives(intel, base, fleets.apply(player)))
            options.add(new CareerBoard.Choice(alternate.choice(),
                    alternate.text() + (alternate.fee()==0 ? "" : " · " + alternate.fee() + " 信用点")));
        var raid = raidAt(intel, base, fleets.apply(player));
        if (raid != null) options.add(new CareerBoard.Choice(ACTION+"RAID."+raid.name(), raid.label));
        return options;
    }

    boolean outpostReviewable(String id, String actor) { return outpostParley.reviewable(id, actor); }
    void recheckOutpost(String id, GAOutpost mission, String owner) { outpostParley.recheck(id, mission, owner); }

    boolean purchaseReviewable(String id, String actor) {
        return disputedPurchaseEffects(id, actor).stream().anyMatch(this::purchaseRejected);
    }

    void recheckPurchase(String id, String actor) {
        disputedPurchaseEffects(id, actor).forEach(transfers::recheck);
    }

    private List<CareerTransfers.Effect> disputedPurchaseEffects(String id, String actor) {
        String raw = payments.get(id);
        if (raw == null) return List.of();
        var record = CoopJson.parseObject(raw);
        if (!record.containsKey("purchaseMarket") || !actor.equals(record.get("actor")) || !"REFUND".equals(record.get("phase")))
            return List.of();
        var debit = paymentDebit(record);
        var story = purchaseStory(record);
        var disputed = new ArrayList<CareerTransfers.Effect>(2);
        if (debit != null && "REVIEW".equals(transfers.status(debit.id()))) disputed.add(debit);
        if (debit != null && "APPLIED".equals(transfers.status(debit.id()))) disputed.add(creditRefund(debit, (String) record.get("transaction")));
        if (story != null && "REVIEW".equals(transfers.status(story.id()))) disputed.add(story);
        if (story != null && "APPLIED".equals(transfers.status(story.id()))) disputed.add(NativeStoryPointReceipt.refund(story));
        return disputed;
    }

    private static boolean rogueOutpost(IntelInfoPlugin intel, Action action) {
        return intel instanceof GAOutpost outpost && action != null && action.key.equals("gaOp.GO_TO_OUTPOST")
                && AcademyOutpostReward.doublesOnReturn(outpost);
    }

    private static List<Action> artifactAlternatives(IntelInfoPlugin intel, Action base, CampaignFleetAPI actor) {
        if (!(intel instanceof GADerelictArtifact artifact) || base==null
                || !(base.marker.entity instanceof CampaignFleetAPI target)) return List.of();
        return AcademyArtifactNegotiation.quotes(artifact,target,actor).stream()
                .map(quote -> base.quote(quote.option(), quote.text(), quote.credits()))
                .toList();
    }

    private static List<Action> purchaseAlternatives(IntelInfoPlugin intel, Action base) {
        if (AcademyAdvances.family(intel).isEmpty() || base == null || base.fee() <= 0) return List.of();
        boolean ransom = intel instanceof GARansomResearcher;
        var variant = contactVariation(intel);
        boolean church = variant == GARansomResearcher.Variation.CHURCH;
        var options = new ArrayList<Action>(3);
        int high = AcademyContactNegotiation.openingPrice((BaseHubMission) intel);
        if (variant != null && !church && high > base.fee() && high <= 100_000_000)
            options.add(base.quote("OPENING", ransom ? "接受海盗加价赎回研究员" : "接受卖家的加价", high));
        var price = ransom ? RANSOM_LOW : ARTIFACT_LOW;
        int low = price == null ? 0 : (int) price.get(intel);
        if (church) options.add(base.quote("BLUFF", "用 1 故事点说服卢德骑士免费放人", 0));
        else if (variant != null && low > 0 && low < base.fee()) {
            String text = variant == GABuyArtifact.Variation.PATHER ? "用 1 故事点说服左径以低价转让"
                    : ransom ? "用 1 故事点把海盗赎金谈到低价" : "用 1 故事点与海盗谈到低价";
            options.add(base.quote("BLUFF", text, low));
        }
        options.add(base.quote("DECLINE", "拒绝交易并结束通话", 0));
        return options;
    }

    private static Object contactVariation(IntelInfoPlugin mission) {
        var variant = mission instanceof GABuyArtifact ? ARTIFACT_VARIANT : RANSOM_VARIANT;
        return variant == null ? null : variant.get(mission);
    }
    private AcademyContactRaid raidAt(IntelInfoPlugin intel, Action base, CampaignFleetAPI fleet) {
        if (base == null || base.fee() <= 0 || base.marker.person == null || fleet == null
                || !(intel instanceof GABuyArtifact || intel instanceof GARansomResearcher)) return null;
        var variant = intel instanceof GABuyArtifact ? ARTIFACT_VARIANT : RANSOM_VARIANT;
        var site = base.marker.person.getMarket().getPrimaryEntity();
        if (variant == null || !AcademyContactRaid.validSite(sector, site) || CoopAcademyRuinsMission.adjacentThreat(fleet)) return null;
        return AcademyContactRaid.forMission((BaseHubMission)intel, variant.get(intel));
    }
    private NativeMissionChoice.NativeReply beginRaid(String id, IntelInfoPlugin intel, String owner, String actor,
                                                      String choice, InteractionDialogAPI dialog) {
        var base = resolve(intel, owner, actor, dialog);
        var raid = raidAt(intel, base, fleets.apply(actor));
        if (pending(id) || raid == null || !(ACTION+"RAID."+raid.name()).equals(choice))
            return new NativeMissionChoice.NativeReply("原生目标、现场或任务执行权已变化");
        String site = base.marker.person.getMarket().getPrimaryEntity().getId();
        String token = "academy.raid."+UUID.randomUUID();
        var effect = new CareerTransfers.Effect(token, actor, AcademyContactRaid.KIND, raid.name(), site, 1);
        raids.put(id, json(effect.wire()));
        transfers.queue(effect);
        return new NativeMissionChoice.NativeReply("已授权本人舰队，请在该港打开地面行动");
    }
    private void finishRaids(Map<String,IntelInfoPlugin> missions, Map<String,String> owners) {
        for (String id : List.copyOf(raids.keySet())) {
            var effect = CareerTransfers.Effect.parse(CoopJson.parseObject(raids.get(id)));
            var raid = AcademyContactRaid.named(effect.item());
            var mission = missions.get(id);
            // A temporarily incomplete Intel scan is not evidence that a live mission expired.
            if (!(mission instanceof BaseHubMission hub)) continue;
            if (!(hub.getCurrentStage() instanceof Enum<?> stage)) continue;
            var world = sector.getMemoryWithoutUpdate();
            String recordedOwner=owners.get(id);
            if (hub.isEnded() || hub.isEnding() || hub.getResult()!=null || recordedOwner!=null && !effect.player().equals(recordedOwner)
                    || !Set.of("GO_TO_MARKET","RETURN_TO_ACADEMY").contains(stage.name())
                    || world.get("$"+raid.mission+"_ref")!=null && world.get("$"+raid.mission+"_ref")!=hub
                    || stage.name().equals("RETURN_TO_ACADEMY") && !"APPLIED".equals(transfers.status(effect.id()))) {
                transfers.queue(AcademyContactRaid.revocation(effect));
                transfers.acknowledge(effect.player(),effect.id(),"REFUSED");
                raids.remove(id);
                continue;
            }
            if (recordedOwner==null || world.get("$"+raid.mission+"_ref")!=hub)continue;
            String state = transfers.status(effect.id());
            if ("REFUSED".equals(state)) { raids.remove(id); continue; }
            if (!"APPLIED".equals(state)) { transfers.queue(effect); continue; }
            String flag = "$"+raid.mission+"_needToReturn";
            if ("GO_TO_MARKET".equals(stage.name())) {
                var site = sector.getEntityById(effect.payload());
                if (!AcademyContactRaid.validSite(sector,site)) continue;
                var data = hub.getData(stage);
                if (data == null || data.important == null || data.important.stream().noneMatch(mark ->
                    mark != null && ("$"+raid.mission+"_contact").equals(mark.flag) && mark.person != null &&
                    mark.person.getMarket() != null && mark.person.getMarket().getPrimaryEntity() == site
                    && mark.person.getMarket().getPeopleCopy().contains(mark.person))) continue;
                world.set(flag, true);
                hub.checkStageChangesAndTriggers(null, null);
            }
            if (hub.getCurrentStage() instanceof Enum<?> now && now.name().equals("RETURN_TO_ACADEMY") && world.getBoolean(flag)) {pickedUp(id,hub,effect.player());raids.remove(id);}
        }
    }
    static boolean combatCapital(CampaignFleetAPI fleet){
        return fleet!=null && fleet.getFleetData()!=null && fleet.getFleetData().getMembersListCopy().stream()
                .anyMatch(m->m!=null && !m.isFighterWing() && !m.isCivilian() && m.getHullSpec()!=null
                    && m.getHullSpec().getHullSize()==com.fs.starfarer.api.combat.ShipAPI.HullSize.CAPITAL_SHIP);
    }
    private static Action discount(IntelInfoPlugin m,Action base,CampaignFleetAPI fleet){
        if(base==null || base.fee<=0 || !combatCapital(fleet))return null;
        boolean ransom=m instanceof GARansomResearcher;
        var var=ransom?RANSOM_VARIANT:ARTIFACT_VARIANT;var price=ransom?RANSOM_LOW:ARTIFACT_LOW;
        if(var==null || price==null || !(m instanceof GABuyArtifact || ransom))return null;
        Object variation=var.get(m);
        if(variation==null || ransom && !"PIRATE".equals(variation.toString()))return null;
        int low=(int)price.get(m);if(low<=0 || low>base.fee)return null;
        boolean penalty="PIRATE".equals(variation.toString());
        return new Action(base.key+(penalty?".PIRATE_THREAT":".PATHER_THREAT"),penalty?"以本人主力舰压低报价（海盗关系 −3）":"以本人主力舰压低左径报价",
                base.flag,base.next,base.marker,base.local,low);
    }
    private Action chosen(IntelInfoPlugin intel,String owner,String player,InteractionDialogAPI dialog,String command){
        var base=resolve(intel,owner,player,dialog);
        if(base==null || base.choice().equals(command))return base;
        var actor=fleets.apply(player);
        for (var alternate : artifactAlternatives(intel,base,actor)) if (alternate.choice().equals(command)) return alternate;
        for (var alternate : purchaseAlternatives(intel,base)) if (alternate.choice().equals(command)) return alternate;
        return discount(intel,base,actor);
    }

    private Action resolve(IntelInfoPlugin intel, String owner, String player, InteractionDialogAPI dialog) {
        if (!(intel instanceof BaseHubMission mission) || !player.equals(owner) || host.equals(player)
                || mission.isEnded() || mission.isEnding() || !(mission.getCurrentStage() instanceof Enum<?> stage)) return null;
        var fleet = fleets.apply(player);
        if (fleet == null || !fleet.isAlive() || fleet.getBattle() != null) return null;
        String prefix, marker, next, text, flag;
        boolean local = false;
        int fee = 0;
        boolean deadDrop = NativeDeadDrops.exact(mission);
        if (mission.getClass() == SpySatDeployment.class || deadDrop) {
            boolean spy = mission instanceof SpySatDeployment;
            if (spy) {
                var visit=spySatVisits.get(player);
                if (visit==null || !visit.quest().equals(NativeCareerMissions.savedIdentity(sector,mission))
                        || !NativeSpySatDeployment.ready(sector,(SpySatDeployment)mission,fleet,visit.source())) return null;
            }
            if (deadDrop && !NativeDeadDrops.deadlineAndCover((DeadDropMission) mission, fleet)) return null;
            if (!stage.name().equals(spy ? "DEPLOY" : "DROP_OFF")) return null;
            prefix = spy ? "ssat" : "ddro";
            text = spy ? "部署间谍卫星" : "在指定轨道投递死信";
            marker = "$" + prefix + "_target";
            flag = "$" + prefix + "_completed";
            local = true;
            next = "COMPLETED";
        } else if (mission.getClass()==GADerelictArtifact.class) {
            boolean pirate=stage==GADerelictArtifact.Stage.GET_IT_FROM_PIRATES;
            if (!pirate && stage!=GADerelictArtifact.Stage.GET_IT_FROM_SCAVENGER) return null;
            if (sector.getMemoryWithoutUpdate().get("$gaDA_ref")!=mission) return null;
            var price=pirate?PIRATE_PRICE:SCAV_PRICE;
            if(price==null || (fee=(int)price.get(mission))<=0 || fee>100_000_000)return null;
            prefix="gaDA"; marker=pirate?"$gaDA_pirate":"$gaDA_scavenger"; flag="$gaDA_gotWidget"; next="RETURN_TO_ACADEMY";
            text=pirate?"按海盗开价取回学院物品":"向先行抵达的拾荒者买回学院物品";
        } else if(mission.getClass()==CheapCommodityMission.class){
            var remote=CheapCommodityTrade.remoteQuote(mission);
            if(remote==null || !stage.name().equals("TALK_TO_PERSON"))return null;
            var q=remote.goods();
            prefix="cheapCom";marker="$cheapCom_hasCommodity";flag="$cheapCom_completed";
            next="COMPLETED";text="按原生单价提取 "+q.count()+" 单位 "+q.goods();fee=q.cost();local=true;
        } else {
            if (mission.getClass() == GABuyArtifact.class) prefix = "gaBA";
            else if (mission.getClass() == GARansomResearcher.class) prefix = "gaRR";
            else if (mission.getClass() == GAOutpost.class) prefix = "gaOp";
            else return null;
            if (sector.getMemoryWithoutUpdate().get("$" + prefix + "_ref") != mission) return null;
            if (stage.name().equals("GO_TO_MARKET") && !prefix.equals("gaOp")) {
                var cost = prefix.equals("gaBA") ? ARTIFACT : RANSOM;
                if (cost == null) return null;
                fee = (int)cost.get(mission);
                if (fee < 1 || fee > 100_000_000) return null;
                marker = "$" + prefix + "_contact"; flag = "$" + prefix + "_needToReturn";
                text = prefix.equals("gaBA") ? "质问卖家并按原价购买研究物品" : "按本人报价赎回研究员";
                next = "RETURN_TO_ACADEMY";
            } else if (stage.name().equals("GO_TO_OUTPOST") && mission instanceof GAOutpost outpost) {
                var variant=AcademyOutpostReward.variation(outpost);
                if(variant==null)return null;
                marker="$gaOp_targetPlanet";
                boolean finish=variant==GAOutpost.Variation.BASIC;
                flag=finish?"$gaOp_completed":"$gaOp_needToReturn";
                next=finish?"COMPLETED":"RETURN_TO_ACADEMY";
                text=finish?"送科研队抵达前哨":variant==GAOutpost.Variation.ROGUE_AI?"暂离失控 AI 前哨，带科研队返院":"调查被毁前哨，带科研队返院";
            } else if (stage.name().equals("RETURN_TO_ACADEMY")) {
                if(mission instanceof GAOutpost outpost && AcademyOutpostReward.variation(outpost) == null) return null;
                marker = "$" + prefix + "_returnHere"; flag = "$" + prefix + "_completed"; next = "COMPLETED";
                text = "向学院委托人交接";
            } else return null;
        }
        var data = mission.getData(stage);
        if (data == null || data.important == null) return null;
        for (var mark : data.important) {
            if (mark == null || !marker.equals(mark.flag) || mark.memory == null || !mark.memory.getBoolean(marker)) continue;
            if (mission instanceof CheapCommodityMission cheap && (mark.person == null
                    || mark.memory != mark.person.getMemoryWithoutUpdate()
                    || !CheapCommodityTrade.atOriginalSeller(cheap, mark.person, mark.person.getMarket()))) continue;
            var site = mark.entity;
            if (mark.person != null) {
                var market = mark.person.getMarket();
                if (market == null || !market.isInEconomy() || !docked.test(player, market.getId())
                        || !market.getPeopleCopy().contains(mark.person)) continue;
                site = market.getPrimaryEntity();
            }
            if (site == null || !site.isAlive() || !NativeCareerMissions.near(fleet, site)) continue;
            if (deadDrop && !NativeDeadDrops.originalTarget((DeadDropMission) mission, site)) continue;
            if (!(mission instanceof CheapCommodityMission) && dialog != null && dialog.getInteractionTarget() != null && (dialog.getInteractionTarget() == site
                    || mark.person != null && dialog.getInteractionTarget().getMarket() == mark.person.getMarket())) continue;
            if ("gaDA".equals(prefix) && (!(site instanceof CampaignFleetAPI target) || target==fleet || target.isDespawning()
                    || target.getBattle()!=null || target.getId()==null || sector.getEntityById(target.getId())!=target))continue;
            if (local && mark.memory.get("$" + prefix + "_ref") != mission) continue;
            if ((local ? mark.memory : sector.getMemoryWithoutUpdate()).getBoolean(flag)) continue;
            return new Action(prefix + "." + stage.name(), text, flag, next, mark, local, fee);
        }
        return null;
    }

    NativeMissionChoice.NativeReply execute(String id, IntelInfoPlugin intel, String owner, String player, String choice,
                                           InteractionDialogAPI dialog) {
        if (!choice.startsWith(ACTION)) return null;
        if (choice.startsWith(ACTION+"RAID.")) return beginRaid(id, intel, owner, player, choice, dialog);
        if (AcademyOutpostParley.isChoice(choice)) {
            var base = resolve(intel, owner, player, dialog);
            boolean accepted = !pending(id) && rogueOutpost(intel, base)
                    && outpostParley.start(id, (GAOutpost) intel, player, base.marker.entity, choice);
            return new NativeMissionChoice.NativeReply(accepted ? "已登记前哨处置并核对原生回执" : "前哨、执行人或原生选项已变化");
        }
        var act=chosen(intel,owner,player,dialog,choice);
        if (pending(id) || act == null || !choice.equals(act.choice())) return new NativeMissionChoice.NativeReply("执行者、目标或报价已变化");
        if (intel instanceof SpySatDeployment spy && NativeSpySatDeployment.exact(spy)) {
            var visit=spySatVisits.get(player);
            boolean accepted=visit!=null && visit.quest().equals(id)
                    && NativeSpySatDeployment.deploy(sector,transfers,id,spy,player,fleets.apply(player),visit.source());
            return new NativeMissionChoice.NativeReply(accepted?"已登记间谍卫星部署":"部署点、附近巡逻或执行人已变化");
        }
        boolean contact = !AcademyAdvances.family(intel).isEmpty();
        if (contact && act.key().endsWith(".DECLINE"))
            return new NativeMissionChoice.NativeReply("已拒绝当前报价，可再向原卖家询价");
        boolean contactStory = contact && act.key().endsWith(".BLUFF");
        if (act.fee() == 0 && !contactStory && !(intel instanceof GADerelictArtifact)) {
            var hub=(BaseHubMission)intel;
            var custody=new ResearchCustody(sector.getPersistentData());
            var record=custody.get(id);
            boolean handIn=!AcademyAdvances.family(hub).isEmpty() && "COMPLETED".equals(act.next()) && record!=null && ResearchCustody.carries(record);
            if (handIn) {
                if (!AcademyAdvances.beginTurnIn(sector, id, player, hub, custody))
                    return new NativeMissionChoice.NativeReply("任务物品或乘客的交付权已变化");
                AcademyAdvances.resumeTurnIn(sector, id, host, hub, custody);
                return new NativeMissionChoice.NativeReply(custody.get(id).deliveryPending() ? "等待原生任务确认" : "原生任务阶段已确认");
            }
            boolean confirmed=apply(hub,act);
            if (hub instanceof GAOutpost outpost) AcademyResearchStanding.finish(sector, id, outpost);
            return new NativeMissionChoice.NativeReply(confirmed?"原生任务阶段已确认":"等待原生任务确认");
        }
        String transaction = UUID.randomUUID().toString();
        var entry=new java.util.LinkedHashMap<String,Object>(Map.of("actor",player,"transaction",transaction,"choice",choice,"fee",act.fee(),"phase","PAY"));
        if (contact) {
            var seller = act.marker().person;
            entry.put("purchaseMarket", seller.getMarket().getId());
            entry.put("purchaseSeller", seller.getId());
            if (contactStory) entry.put("purchaseStory", AcademyContactNegotiation.storyFor(contactVariation(intel)));
        }
        if(intel instanceof GADerelictArtifact && act.marker.entity instanceof CampaignFleetAPI target) {
            entry.put("fleet",target.getId());entry.put("pirate",act.key.contains("GET_IT_FROM_PIRATES") ? 1 : 0);
            String story=AcademyArtifactNegotiation.story(act.key);
            if (!story.isEmpty()) entry.put("artifactStory",story);
            if (act.key.endsWith(".STANDOFF")) {
                if (target.getCommander()==null || target.getFaction()==null) return new NativeMissionChoice.NativeReply("无法核对原拾荒者指挥官");
                String standing=PersonalStoryStanding.payload(target.getCommander(),target.getFaction().getId(),
                        -.45f,com.fs.starfarer.api.campaign.RepLevel.VENGEFUL);
                if (standing==null) return new NativeMissionChoice.NativeReply("无法核对原拾荒者关系");
                entry.put("artifactStanding",standing);
            }
        }
        if(act.key.endsWith(".PIRATE_THREAT")){
            if(act.marker.person==null || act.marker.person.getFaction()==null)return new NativeMissionChoice.NativeReply("无法确认卖家势力");
            entry.put("penalty",act.marker.person.getFaction().getId());
        }
        if(intel instanceof CheapCommodityMission cheap){
            var remote=CheapCommodityTrade.remoteQuote(cheap);
            var rep=CheapCommodityTrade.standing(sector, cheap, id);
            if(remote==null || rep==null || act.fee!=remote.goods().cost())return new NativeMissionChoice.NativeReply("原生交货条款已变化");
            var q=remote.goods();
            entry.put("goods",q.goods());entry.put("quantity",q.count());entry.put("standing",rep);
            entry.put("remote", remote.wire());
        }
        payments.put(id,json(entry));
        return new NativeMissionChoice.NativeReply(act.fee()==0?"已登记本人交涉，等待原生回执":"已登记本人付款，等待回执");
    }

    private boolean apply(BaseHubMission mission, Action act) {
        if(mission instanceof GAOutpost outpost && AcademyOutpostReward.doublesOnReturn(outpost) && act.next().equals("COMPLETED")){
            String id=NativeCareerMissions.savedIdentity(sector,mission);
            if(id==null)return false;
            // RC8 doubles the current quote immediately before completion. Reapplying a saved target is idempotent.
            String reward=outpostRewards.computeIfAbsent(id,key->Integer.toString(Math.multiplyExact(2,mission.getCreditsReward())));
            mission.setCreditReward(Integer.parseInt(reward));
        }
        (act.local() ? act.marker().memory : sector.getMemoryWithoutUpdate()).set(act.flag(), true);
        mission.checkStageChangesAndTriggers(null, null);
        return mission.getCurrentStage() instanceof Enum<?> stage && stage.name().equals(act.next());
    }

    private void completePaid(String id,Map<String,Object> record,BaseHubMission hub){
        if (hub instanceof GADerelictArtifact && record.get("fleet") instanceof String targetId) {
            var site=sector.getEntityById(targetId);
            if(site instanceof CampaignFleetAPI target && target.isAlive() && !target.isDespawning()){
                var mem=target.getMemoryWithoutUpdate();String stamp="$coop_gaDA_trade";
                if(!record.get("transaction").equals(mem.getString(stamp))) {
                    Object pirate=record.get("pirate");
                    if(Boolean.TRUE.equals(pirate) || pirate instanceof Number value && value.intValue()==1) {
                        Misc.setFlagWithReason(mem,MemFlags.MEMORY_KEY_MAKE_HOSTILE,"gaDA",false,-1);
                        Misc.setFlagWithReason(mem,MemFlags.MEMORY_KEY_MAKE_HOSTILE_WHILE_TOFF,"gaDA",false,-1);
                        Misc.setFlagWithReason(mem,MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE,"gaDA",true,-1);
                    } else {
                        if(target.getAI()!=null)target.getAI().setActionTextOverride(null);
                        Misc.giveStandardReturnToSourceAssignments(target,true);
                    }
                    if(target.getAI() instanceof ModularFleetAIAPI ai)ai.getTacticalModule().forceTargetReEval();
                    mem.set(stamp,record.get("transaction"));
                }
            }
        }
        pickedUp(id,hub,(String)record.get("actor"));
        if(record.get("penalty") instanceof String faction)transfers.queue(new CareerTransfers.Effect(
                record.get("transaction")+".storyrep.0",(String)record.get("actor"),PersonalStoryStanding.KIND,"",
                PersonalStoryStanding.payload(null,faction,-.03f,com.fs.starfarer.api.campaign.RepLevel.VENGEFUL),1));
        if (record.get("artifactStanding") instanceof String standing)
            transfers.queue(new CareerTransfers.Effect(record.get("transaction")+".storyrep.0",(String)record.get("actor"),
                    PersonalStoryStanding.KIND,"",standing,1));
        if (AcademyArtifactNegotiation.KANTA.equals(record.get("artifactStory")))
            transfers.queue(new CareerTransfers.Effect(record.get("transaction")+".kantaBluff",(String)record.get("actor"),
                    AcademyArtifactNegotiation.BLUFF_COUNT,"","",1));
        if(record.get("goods") instanceof String goods){
            String tx=(String)record.get("transaction"), actor=(String)record.get("actor");
            String delivery = record.containsKey("remote") ? CheapCommodityTrade.deliveryId(tx) : tx + ".goods";
            transfers.queue(new CareerTransfers.Effect(delivery,actor,"COMMODITY",goods,"",((Number)record.get("quantity")).intValue()));
            CoopGuestMilitaryBountyStanding.queue(sector.getPersistentData(),tx,actor,(String)record.get("standing"),true);
        }
        payments.remove(id);
    }
    private boolean applyPaid(BaseHubMission hub,Action act,String transaction){
        if(hub instanceof CheapCommodityMission cheap){
            CheapCommodityTrade.muteHostSettlement(cheap);
            act.marker.memory.set(REMOTE_PICKUP_RECEIPT, transaction);
        }
        return apply(hub,act);
    }
    void reconcile(Map<String,IntelInfoPlugin> intel, Map<String,String> owners, InteractionDialogAPI dialog) {
        NativeSpySatDeployment.reconcile(sector,transfers,intel);
        outpostParley.reconcile(intel, owners);
        finishRaids(intel, owners);
        for (var id : List.copyOf(payments.keySet())) {
            var record = CoopJson.parseObject(payments.get(id));
            String actor = (String)record.get("actor"), tx = (String)record.get("transaction");
            int fee = ((Number)record.get("fee")).intValue();
            var debit = fee>0 ? paymentDebit(record)
                    : record.get("artifactStory") instanceof String story
                        ? new CareerTransfers.Effect(tx+".artifactStory",actor,NativeStoryPointReceipt.KIND,story,(String)record.get("fleet"),-1)
                        : null;
            var mission = intel.get(id);
            var act=chosen(mission,owners.get(id),actor,dialog,(String)record.get("choice"));
            boolean current = act != null && act.choice().equals(record.get("choice"));
            if (record.containsKey("purchaseMarket")) {
                var contact = AcademyAdvances.family(mission).isEmpty() ? null : (BaseHubMission) mission;
                reconcilePurchase(id, record, contact, current ? act : null, debit);
                continue;
            }
            if (record.get("remote") instanceof String expected) {
                var original = mission instanceof BaseHubMission hub ? CheapCommodityTrade.remoteQuote(hub) : null;
                current &= original != null && expected.equals(original.wire());
            }
            if ("APPLY".equals(record.get("phase"))) {
                if (record.get("goods") instanceof String) {
                    reconcileRemotePickup(id, record, mission, current ? act : null, debit);
                    continue;
                }
                if (mission instanceof BaseHubMission hub && hub.getCurrentStage() instanceof Enum<?> stage) {
                    if (stage.name().equals("RETURN_TO_ACADEMY") || stage.name().equals("COMPLETED")) completePaid(id,record,hub);
                    else if (current && applyPaid(hub, act, tx)) completePaid(id,record,hub);
                    else if(hub instanceof GADerelictArtifact && sector.getMemoryWithoutUpdate().get("$gaDA_ref")==hub
                            && sector.getMemoryWithoutUpdate().getBoolean("$gaDA_gotWidget")) {
                        hub.checkStageChangesAndTriggers(null,null);
                        if(hub.getCurrentStage()==GADerelictArtifact.Stage.RETURN_TO_ACADEMY)completePaid(id,record,hub);
                    }
                    else if (stage.name().equals("GO_TO_MARKET")) {
                        String prefix = hub instanceof GABuyArtifact ? "gaBA" : hub instanceof GARansomResearcher ? "gaRR" : "";
                        var memory = sector.getMemoryWithoutUpdate();
                        if (!prefix.isEmpty() && memory.get("$" + prefix + "_ref") == hub && memory.getBoolean("$" + prefix + "_needToReturn")) {
                            hub.checkStageChangesAndTriggers(null, null);
                            if (hub.getCurrentStage() instanceof Enum<?> result && result.name().equals("RETURN_TO_ACADEMY")) completePaid(id,record,hub);
                        }
                    }
                }
                continue;
            }
            CareerTransfers.Effect refund = null;
            if (debit != null) {
                if (!transfers.isQueued(debit.id()) && !current) { payments.remove(id); continue; }
                transfers.queue(debit);
                String result = transfers.status(debit.id());
                if ("REFUSED".equals(result)) { payments.remove(id); continue; }
                if (!"APPLIED".equals(result)) continue;
                refund = fee>0 ? creditRefund(debit, tx)
                        : NativeStoryPointReceipt.refund(debit);
            }
            if (current && (refund == null || !transfers.isQueued(refund.id()))) {
                record.put("phase", "APPLY");
                payments.put(id, json(record));
                if (applyPaid((BaseHubMission)mission, act, tx)) completePaid(id,record,(BaseHubMission)mission);
            } else if (refund != null) {
                transfers.queue(refund);
                if ("APPLIED".equals(transfers.status(refund.id()))) payments.remove(id);
            } else payments.remove(id);
        }
        CheapCommodityTrade.settleStanding(sector, intel, owners);
    }

    private void reconcilePurchase(String id, Map<String, Object> record, BaseHubMission mission, Action action,
                                   CareerTransfers.Effect debit) {
        var story = purchaseStory(record);
        boolean atSeller = action != null && record.get("purchaseMarket").equals(action.marker().person.getMarket().getId())
                && java.util.Objects.equals(record.get("purchaseSeller"), action.marker().person.getId());
        String phase = (String) record.get("phase");
        if ("PAY".equals(phase)) {
            if (atSeller && !purchaseRejected(debit) && !purchaseRejected(story)) {
                if (!purchasePaid(debit) || !purchasePaid(story)) return;
                phase = purchasePhase(id, record, "APPLY");
            } else phase = purchasePhase(id, record, "REFUND");
        }
        if ("APPLY".equals(phase)) {
            if (mission == null) return;
            var memory = sector.getMemoryWithoutUpdate();
            String transaction = (String) record.get("transaction");
            boolean started = AcademyContactNegotiation.started(sector, mission, transaction);
            if ("GO_TO_MARKET".equals(String.valueOf(mission.getCurrentStage()))) {
                if (started) mission.checkStageChangesAndTriggers(null, null);
                else if (atSeller) {
                    memory.set(AcademyContactNegotiation.receiptKey(mission), transaction);
                    apply(mission, action);
                    started = AcademyContactNegotiation.started(sector, mission, transaction);
                }
            }
            if (started && "RETURN_TO_ACADEMY".equals(String.valueOf(mission.getCurrentStage()))) {
                if (AcademyContactNegotiation.PATHER_BLUFF.equals(record.get("purchaseStory"))) {
                    var market = sector.getEconomy().getMarket((String) record.get("purchaseMarket"));
                    if (market != null) AcademyContactNegotiation.protectFromPathers(market.getPrimaryEntity());
                }
                completePaid(id, record, mission);
                return;
            }
            if (started && mission.getResult() == null) return;
            phase = purchasePhase(id, record, "REFUND");
        }
        if ("REFUND".equals(phase)) {
            boolean creditsRestored = debit == null || refundPurchaseEffect(debit, creditRefund(debit, (String) record.get("transaction")));
            boolean storyRestored = story == null || refundPurchaseEffect(story, NativeStoryPointReceipt.refund(story));
            if (creditsRestored && storyRestored) payments.remove(id);
        }
    }

    private String purchasePhase(String id, Map<String, Object> record, String phase) {
        record.put("phase", phase);
        payments.put(id, json(record));
        return phase;
    }

    private boolean purchaseRejected(CareerTransfers.Effect effect) {
        return effect != null && Set.of("REFUSED", "REVIEW").contains(transfers.status(effect.id()));
    }

    private boolean purchasePaid(CareerTransfers.Effect debit) {
        if (debit == null) return true;
        transfers.queue(debit);
        return "APPLIED".equals(transfers.status(debit.id()));
    }

    private boolean refundPurchaseEffect(CareerTransfers.Effect debit, CareerTransfers.Effect refund) {
        if (!transfers.isQueued(debit.id()) || "REFUSED".equals(transfers.status(debit.id()))) return true;
        if (!"APPLIED".equals(transfers.status(debit.id()))) return false;
        transfers.queue(refund);
        return "APPLIED".equals(transfers.status(refund.id()));
    }

    private static CareerTransfers.Effect purchaseStory(Map<String, Object> record) {
        return record.get("purchaseStory") instanceof String option ? new CareerTransfers.Effect(
                record.get("transaction") + ".purchaseStory", (String) record.get("actor"), NativeStoryPointReceipt.KIND,
                option, (String) record.get("purchaseMarket"), -1) : null;
    }

    private static CareerTransfers.Effect paymentDebit(Map<String, Object> record) {
        int fee = ((Number) record.get("fee")).intValue();
        return fee > 0 ? new CareerTransfers.Effect("field.fee." + record.get("transaction"), (String) record.get("actor"),
                "CREDITS", "", "", -fee) : null;
    }

    private static CareerTransfers.Effect creditRefund(CareerTransfers.Effect debit, String transaction) {
        return new CareerTransfers.Effect("field.refund." + transaction, debit.player(), "CREDITS", "", "", -debit.quantity());
    }

    private void reconcileRemotePickup(String id, Map<String, Object> record, IntelInfoPlugin mission,
                                       Action action, CareerTransfers.Effect debit) {
        String transaction = (String) record.get("transaction");
        var refund = creditRefund(debit, transaction);
        if (!transfers.isQueued(refund.id()) && mission instanceof CheapCommodityMission cheap) {
            var seller = CheapCommodityTrade.remoteContact(cheap);
            var memory = seller == null ? null : seller.getMemoryWithoutUpdate();
            boolean legacy = !record.containsKey("remote");
            boolean started = memory != null && transaction.equals(memory.getString(REMOTE_PICKUP_RECEIPT));
            if ((legacy || started) && cheap.getCurrentStage() == CheapCommodityMission.Stage.COMPLETED) {
                completePaid(id, record, cheap);
                return;
            }
            // A save can contain the original seller's completion flag before the stage advances.
            if ((legacy || started) && memory != null && memory.get("$cheapCom_ref") == cheap
                    && memory.getBoolean("$cheapCom_completed")
                    && cheap.getCurrentStage() == CheapCommodityMission.Stage.TALK_TO_PERSON && !cheap.isEnding() && !cheap.isEnded()) {
                cheap.checkStageChangesAndTriggers(null, null);
                if (cheap.getCurrentStage() == CheapCommodityMission.Stage.COMPLETED) completePaid(id, record, cheap);
                return;
            }
            if (action != null) {
                if (applyPaid(cheap, action, transaction)) completePaid(id, record, cheap);
                return;
            }
        }
        transfers.queue(refund);
        if ("APPLIED".equals(transfers.status(refund.id()))) payments.remove(id);
    }
}
