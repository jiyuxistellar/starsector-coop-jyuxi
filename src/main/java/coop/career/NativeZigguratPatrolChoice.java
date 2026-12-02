package coop.career;

import com.fs.starfarer.api.campaign.rules.MemoryAPI;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopPersonalReputation;
import coop.combat.CoopBattleBridge;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopJson;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static coop.career.NativeZigguratPostPatrol.Branch;
import static coop.compat.CoopNexCommandLedger.json;

/** Career Intel adapter for the native Ziggurat patrols scheduled for the ship's actual guest owner. */
public final class NativeZigguratPatrolChoice {
    static final String PREFIX = "ziggurat-patrol.";
    static final String KIND = "ZIGGURAT_PATROL_STORY";
    static final String RESIGNATION_REPUTATION = "ZIGGURAT_PATROL_RESIGN_REPUTATION";
    static final String PATROL_REPUTATION = "ZIGGURAT_PATROL_CHOICE_REPUTATION";
    private static final String OFFICER_SUFFIX = ".officer-standing";
    private static final String FACTION_SUFFIX = ".faction-standing";
    private static final String HAIL = "HAIL";
    private static final String LEAVE = "LEAVE";
    private static final String DECLINE = "DECLINE";
    private static final String HEG_HIDE = "gaPZ_hegHubVanish";
    private static final String DIKTAT_HIDE = "gaPZ_diktatVanish";
    static final String DIKTAT_RESIGN_REFUSE = "gaPZ_diktatComRefuseAgain";
    private static final String DIKTAT_QUERY_REFUSAL = "gaPZ_diktatIfRefuse";
    private static final String DIKTAT_ASKED_REFUSAL = "$gaPZ_diktatIfRefuse";
    private static final String HEG_APPEAL = "gaPZ_hegHub1b";
    private static final String HEG_SCAN = "gaPZ_hegHub2a";
    private static final String HEG_REFUSE = "gaPZ_hegHub3";
    private static final String DECLINED = "$coopZigguratPatrolDeclined";
    private static final String HAIL_COMMANDER = "$coopZigguratHailedCommander";
    private static final String ENCOUNTERED = "$gaPZ_encounteredAlready";
    private static final String RESOLVED = "$coopZigguratPatrolResolved";
    private static final String TABLE = "zigguratPatrolPaidChoices";
    private static final String REASON = "gaPZ";
    private static final int CAPACITY = 128;

    private enum Phase { FEE, PERSON, FACTION, RETREAT, BONUS, REFUND, RESIGN, PENALTY, DONE, REVIEW }

    private enum Outcome {
        HIDE(Phase.FEE), SCAN(Phase.RETREAT), REFUSE(Phase.FACTION), APPEAL(Phase.PERSON),
        RESIGN_REFUSE(Phase.RESIGN), RESIGN_ULTIMATUM(Phase.RESIGN);
        final Phase start;
        Outcome(Phase start) { this.start = start; }
    }

    private record Contact(String fleet, String captain, String member, Branch branch) {
        String encode() { return json(List.of(fleet, captain, member, branch.name())); }
        String option() { return branch == Branch.HEGEMONY ? HEG_HIDE : DIKTAT_HIDE; }
        float nativeBonus() { return branch == Branch.HEGEMONY ? 1f : 0f; }

        static Contact decode(String value) {
            if (!(CoopJson.parse(value) instanceof List<?> fields) || fields.size() != 4)
                throw new IllegalArgumentException("Ziggurat patrol identity");
            String fleet = CareerBoard.word((String) fields.get(0), 150);
            String captain = CareerBoard.word((String) fields.get(1), 160);
            String member = CareerBoard.word((String) fields.get(2), 160);
            return new Contact(fleet, captain, member, Branch.valueOf((String) fields.get(3)));
        }
    }

    private record Standing(String name, float delta, float result) {
        List<String> encode() { return List.of(name, Float.toString(delta), Float.toString(result)); }

        static Standing decode(Object raw) {
            if (!(raw instanceof List<?> fields) || fields.isEmpty()) return null;
            return new Standing((String) fields.get(0), Float.parseFloat((String) fields.get(1)),
                    Float.parseFloat((String) fields.get(2)));
        }

        String display() { return String.format(Locale.ROOT, "%s 声望 %+.0f，当前 %.0f", name, delta * 100f, result * 100f); }
    }

    private record Resignation(String contract, float penalty) {
        Resignation {
            CareerBoard.word(contract, 160);
            if (!Float.isFinite(penalty) || penalty < 0f) throw new IllegalArgumentException("commission penalty");
        }

        List<String> encode() { return List.of(contract, Float.toString(penalty)); }

        static Resignation decode(List<?> fields) {
            if (fields.size() != 2) throw new IllegalArgumentException("commission resignation");
            return new Resignation((String) fields.get(0), Float.parseFloat((String) fields.get(1)));
        }
    }

    private record Officer(NativeKantaParley.Contact profile, float initialStanding) {
        Officer {
            if (!Float.isFinite(initialStanding) || Math.abs(initialStanding) > 1f)
                throw new IllegalArgumentException("patrol officer standing");
        }

        static Officer capture(PersonAPI person) {
            var profile = NativeKantaParley.Contact.capture(person);
            if (profile == null) return null;
            float standing = person.getRelToPlayer().getRel();
            return Float.isFinite(standing) && Math.abs(standing) <= 1f ? new Officer(profile, standing) : null;
        }

        List<Object> encode() { return List.of(profile.wire(), Float.toString(initialStanding)); }

        static Officer decode(List<?> fields) {
            if (fields.size() != 2) throw new IllegalArgumentException("patrol officer profile");
            return new Officer(NativeKantaParley.Contact.read((List<?>) fields.get(0)), Float.parseFloat((String) fields.get(1)));
        }
    }

    private record Attempt(String token, String owner, Contact contact, Phase phase, Standing officer, Standing faction,
                           Outcome outcome, Resignation resignation, Officer profile) {
        Attempt(String token, String owner, Contact contact, Phase phase, Standing officer, Standing faction, Outcome outcome) {
            this(token, owner, contact, phase, officer, faction, outcome, null, null);
        }

        Attempt at(Phase next) { return new Attempt(token, owner, contact, next, officer, faction, outcome, resignation, profile); }
        Attempt withProfile(Officer captured) { return new Attempt(token, owner, contact, phase, officer, faction, outcome, resignation, captured); }
        String encode() {
            var fields = new ArrayList<>(List.of(token, owner, contact.encode(), phase.name(),
                    officer == null ? List.of() : officer.encode(), faction == null ? List.of() : faction.encode(), outcome.name()));
            if (resignation != null || profile != null) fields.add(resignation == null ? List.of() : resignation.encode());
            if (profile != null) fields.add(profile.encode());
            return json(fields);
        }
        CareerTransfers.Effect fee() { return new CareerTransfers.Effect(token + ".fee", owner, KIND, contact.option(), contact.encode(), -1); }
        CareerTransfers.Effect bonus() { return new CareerTransfers.Effect(token + ".bonus", owner, KIND, contact.option(), contact.encode(), 1); }
        CareerTransfers.Effect refund() { return new CareerTransfers.Effect(token + ".refund", owner, "STORY", "", "", 1); }
        CareerTransfers.Effect penalty() {
            return new CareerTransfers.Effect(token + ".resignation", owner, RESIGNATION_REPUTATION, Factions.DIKTAT,
                    json(List.of(contact.encode(), resignation.encode())), 1);
        }

        CareerTransfers.Effect standingEffect() {
            boolean person = phase == Phase.PERSON;
            return new CareerTransfers.Effect(token + (person ? OFFICER_SUFFIX : FACTION_SUFFIX), owner, PATROL_REPUTATION,
                    person ? contact.captain() : contact.branch().faction,
                    json(List.of(contact.encode(), outcome.name(), person ? profile.encode() : List.of())), 1);
        }

        static Attempt decode(String value) {
            if (!(CoopJson.parse(value) instanceof List<?> fields) || fields.size() < 6 || fields.size() > 9)
                throw new IllegalArgumentException("Ziggurat patrol receipt");
            var outcome = fields.size() == 6 ? Outcome.HIDE : Outcome.valueOf((String) fields.get(6));
            var resignFields = fields.size() >= 8 ? (List<?>) fields.get(7) : List.of();
            var resignation = resignFields.isEmpty() ? null : Resignation.decode(resignFields);
            var profile = fields.size() == 9 ? Officer.decode((List<?>) fields.get(8)) : null;
            return new Attempt((String) fields.get(0), (String) fields.get(1), Contact.decode((String) fields.get(2)),
                    Phase.valueOf((String) fields.get(3)), Standing.decode(fields.get(4)), Standing.decode(fields.get(5)),
                    outcome, resignation, profile);
        }
    }

    private NativeZigguratPatrolChoice() {}

    private static Map<String, String> attempts(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), TABLE);
    }

    public static boolean holds(SectorAPI sector, String target) {
        if (sector == null || target == null || sector.getPersistentData() == null
                || !(sector.getPersistentData().get("coop.career." + TABLE + ".v1") instanceof Map<?, ?> rows)
                || !(rows.get(target) instanceof String row)) return false;
        return switch (Attempt.decode(row).phase()) {
            case FEE, PERSON, FACTION, RETREAT, RESIGN -> true;
            default -> false;
        };
    }

    /**
     * A stock Ziggurat hail takes precedence over the generic automatic customs/combat handoff.
     * The patrol keeps moving toward the marked guest while the guest chooses.
     */
    public static boolean awaitingHail(CampaignFleetAPI patrol, CampaignFleetAPI actor) {
        if (NativeZigguratPostPatrol.branch(patrol) == null || !intercepting(patrol) || actor == null
                || commander(patrol) == null || patrol.getCurrentAssignment().getTarget() != actor) return false;
        var memory = patrol.getMemoryWithoutUpdate();
        return !memory.getBoolean(DECLINED)
                && CoopGuestMirrorHandle.current(memory.getString(NativeZigguratPostPatrol.OWNER)) == actor;
    }

    static List<CareerBoard.Card> cards(SectorAPI sector, String owner, CampaignFleetAPI actor) {
        return cards(sector, owner, actor, null);
    }

    static List<CareerBoard.Card> cards(SectorAPI sector, String owner, CampaignFleetAPI actor,
                                        NativeDiktatSurrender surrender) {
        var rows = new ArrayList<CareerBoard.Card>();
        var attempts = attempts(sector);
        for (var saved : attempts.values()) {
            Attempt attempt = Attempt.decode(saved);
            if (owner.equals(attempt.owner())) rows.add(receiptCard(attempt));
        }
        if (!usable(actor) || actor == sector.getPlayerFleet() || actor.getContainingLocation() == null) return rows;
        for (CampaignFleetAPI patrol : actor.getContainingLocation().getFleets()) {
            var card = contactCard(sector, owner, actor, patrol, surrender, attempts);
            if (card != null) rows.add(card);
        }
        return rows;
    }

    private static CareerBoard.Card contactCard(SectorAPI sector, String owner, CampaignFleetAPI actor,
                                                CampaignFleetAPI patrol, NativeDiktatSurrender surrender,
                                                Map<String, String> attempts) {
        Contact contact = liveContact(patrol, owner, actor);
        if (contact == null || attempts.containsKey(contact.fleet()) || attempts.size() >= CAPACITY
                || surrender != null && surrender.ownsDialogue(owner, patrol.getId())) return null;
        var bridge = CoopBattleBridge.active();
        if (bridge != null && bridge.holdsEncounterTarget(patrol)) return null;
        var memory = patrol.getMemoryWithoutUpdate();
        String detail = patrol.getCommander().getNameString();
        String identity = contact.encode();
        List<CareerBoard.Choice> choices;
        if (contact.branch() == Branch.DIKTAT_SECOND || !CoopZigguratRecovery.owns(actor, contact.member()) || !mixed(actor)) {
            choices = List.of(new CareerBoard.Choice(LEAVE, "回应巡逻队并继续航行"));
        } else if (!contact.captain().equals(memory.get(HAIL_COMMANDER))) {
            choices = List.of(new CareerBoard.Choice(HAIL, "回应巡逻指挥官"));
        } else {
            return negotiationCard(sector, owner, contact, memory, surrender, detail, identity);
        }
        return patrolCard(owner, contact, detail, identity, choices);
    }

    private static CareerBoard.Card negotiationCard(SectorAPI sector, String owner, Contact contact, MemoryAPI memory,
                                                    NativeDiktatSurrender surrender, String detail, String identity) {
        String diktatContract = contact.branch() == Branch.DIKTAT
                ? PersonalCommissions.activeContract(sector, owner, Factions.DIKTAT) : "";
        boolean asked = contact.branch() == Branch.DIKTAT && memory.getBoolean(DIKTAT_ASKED_REFUSAL);
        var choices = hub(sector, owner, contact, diktatContract, asked);
        if (contact.branch() == Branch.DIKTAT && surrender != null) {
            var scene = NativeDiktatDialogue.read(memory, dialogueContact(owner, contact));
            if (scene == null) return null;
            var dialogueChoices = new ArrayList<CareerBoard.Choice>();
            if (scene.phase() == NativeDiktatDialogue.Phase.HUB) dialogueChoices.addAll(choices);
            dialogueChoices.addAll(scene.options(diktatContract, true));
            choices = List.copyOf(dialogueChoices);
            identity += ':' + scene.revision();
            detail += scene.detail();
        }
        if (asked) detail += " · 狮卫坚持接收舰体，并威胁在遭到拒绝时开火。";
        if (!diktatContract.isEmpty()) identity += ":" + diktatContract;
        return patrolCard(owner, contact, detail, identity, choices);
    }

    private static CareerBoard.Card patrolCard(String owner, Contact contact, String detail, String identity,
                                              List<CareerBoard.Choice> choices) {
        return CareerBoard.Card.of(PREFIX + contact.fleet(), 1, title(contact.branch()),
                detail, owner, contact.fleet(), "原生巡逻队已接近", identity, choices);
    }

    private static List<CareerBoard.Choice> hub(SectorAPI sector, String owner, Contact contact,
                                                String diktatContract, boolean askedRefusal) {
        var choices = new ArrayList<CareerBoard.Choice>();
        if (contact.branch() == Branch.HEGEMONY) {
            choices.add(new CareerBoard.Choice(HEG_HIDE, "藏起泽古拉特（1 剧情点，原版 100% 奖励经验）"));
            choices.add(new CareerBoard.Choice(HEG_SCAN, "允许霸主检查泽古拉特"));
            choices.add(new CareerBoard.Choice(HEG_REFUSE, "拒绝霸主登舰检查"));
            if (Factions.HEGEMONY.equals(PersonalCommissions.forPlayer(sector, owner)))
                choices.add(new CareerBoard.Choice(HEG_APPEAL, "凭霸主委任接受模拟检查"));
        } else {
            choices.add(new CareerBoard.Choice(DIKTAT_HIDE, "藏起泽古拉特（1 剧情点）"));
            choices.add(new CareerBoard.Choice(DECLINE, "拒绝交舰并应对巡逻队"));
            if (!askedRefusal)
                choices.add(new CareerBoard.Choice(DIKTAT_QUERY_REFUSAL, "询问拒绝交舰的后果"));
            if (!diktatContract.isEmpty())
                choices.add(new CareerBoard.Choice(DIKTAT_RESIGN_REFUSE, "辞去辛达委任并拒绝交舰"));
        }
        return choices;
    }

    private static CareerBoard.Card receiptCard(Attempt attempt) {
        String state = switch (attempt.phase()) {
            case REFUND -> "等待剧情点退回";
            case REVIEW -> "巡逻队交涉待核对";
            case BONUS -> "等待原版奖励经验回执";
            case PENALTY -> "已辞去委任，等待本人声望回执";
            case DONE -> attempt.outcome() == Outcome.RESIGN_REFUSE ? "已辞去委任并拒绝交舰" : "原版巡逻队已离开";
            default -> attempt.outcome() == Outcome.HIDE ? "等待本人剧情点和巡逻队回执" : "等待巡逻队回执";
        };
        var contact = attempt.contact();
        String detail = attempt.officer() == null ? "" : attempt.officer().display();
        if (attempt.faction() != null) detail += (detail.isEmpty() ? "" : " · ") + attempt.faction().display();
        if (attempt.resignation() != null && attempt.phase() == Phase.DONE) detail = "原版当面辞任声望已由本人确认";
        if (detail.isEmpty() && attempt.phase() == Phase.DONE && (attempt.outcome() == Outcome.HIDE
                || attempt.outcome() == Outcome.REFUSE || attempt.outcome() == Outcome.APPEAL)) detail = "原版交涉声望已由本人确认";
        return CareerBoard.Card.of(PREFIX + contact.fleet(), 1, title(contact.branch()), detail, attempt.owner(),
                contact.fleet(), state, attempt.token(), List.of());
    }

    private static String title(Branch branch) {
        return switch (branch) {
            case HEGEMONY -> "泽古拉特 · 霸主巡逻队";
            case DIKTAT -> "泽古拉特 · 狮卫巡逻队";
            case DIKTAT_SECOND -> "泽古拉特 · 辛达检查舰队";
        };
    }

    static String execute(SectorAPI sector, CareerBoard.Card card, String owner, CampaignFleetAPI actor,
                          String option, CareerTransfers transfers, PersonalCommissions commissions) {
        return execute(sector, card, owner, actor, option, transfers, commissions, null);
    }

    static String execute(SectorAPI sector, CareerBoard.Card card, String owner, CampaignFleetAPI actor,
                          String option, CareerTransfers transfers, PersonalCommissions commissions,
                          NativeDiktatSurrender surrender) {
        var current = cards(sector, owner, actor, surrender).stream().filter(row -> row.id().equals(card.id())
                && row.revision().equals(card.revision()) && row.choices().stream().anyMatch(choice -> choice.id().equals(option)))
                .findFirst().orElse(null);
        if (current == null) return "该巡逻队交涉条件已变化";
        var patrol = exact(actor.getContainingLocation().getFleets(), card.target());
        Contact contact = liveContact(patrol, owner, actor);
        if (contact == null) return "该巡逻队已离开";
        if (HAIL.equals(option) || LEAVE.equals(option)) return acknowledgePatrol(sector, patrol, contact, owner, option);
        if (DIKTAT_QUERY_REFUSAL.equals(option)) {
            patrol.getMemoryWithoutUpdate().set(DIKTAT_ASKED_REFUSAL, true, 0f);
            return "狮卫坚持接收舰体";
        }
        if (DIKTAT_RESIGN_REFUSE.equals(option) && surrender == null)
            return resign(sector, contact, owner, transfers, commissions, Outcome.RESIGN_REFUSE);
        if (DECLINE.equals(option)) {
            refuseDiktat(patrol);
            return "已结束巡逻队交涉";
        }
        if (contact.branch() == Branch.DIKTAT && surrender != null && !DIKTAT_HIDE.equals(option))
            return negotiateDiktat(sector, patrol, contact, owner, option, transfers, commissions, surrender);
        return startOutcome(sector, contact, owner, option, transfers);
    }

    private static String acknowledgePatrol(SectorAPI sector, CampaignFleetAPI patrol, Contact contact, String owner, String option) {
        if (contact.branch() == Branch.DIKTAT
                && !NativeZigguratPostPatrol.scheduleSecond(sector, patrol, owner, contact.member()))
            return "辛达后续巡查尚未登记";
        var memory = patrol.getMemoryWithoutUpdate();
        memory.set(ENCOUNTERED, true);
        memory.set(MemFlags.MEMORY_KEY_IGNORE_PLAYER_COMMS, true);
        memory.set(HAIL_COMMANDER, contact.captain());
        if (LEAVE.equals(option)) retire(patrol, true);
        return HAIL.equals(option) ? "已收到原巡逻指挥官的交涉" : "原巡逻队已离开";
    }

    private static String negotiateDiktat(SectorAPI sector, CampaignFleetAPI patrol, Contact contact, String owner,
                                         String option, CareerTransfers transfers, PersonalCommissions commissions,
                                         NativeDiktatSurrender surrender) {
        var memory = patrol.getMemoryWithoutUpdate();
        var scene = NativeDiktatDialogue.read(memory, dialogueContact(owner, contact));
        if (scene == null) return "原版交涉阶段已变化";
        String contract = PersonalCommissions.activeContract(sector, owner, Factions.DIKTAT);
        if (DIKTAT_RESIGN_REFUSE.equals(option) && scene.phase() == NativeDiktatDialogue.Phase.HUB)
            return resign(sector, contact, owner, transfers, commissions, Outcome.RESIGN_REFUSE);
        var acceptance = scene.acceptance(option, contract, true);
        if (acceptance != null) {
            var offer = surrender.offer(owner, patrol, contact.member(),
                    NativeDiktatHandoverLedger.Choice.valueOf(acceptance.name()), scene, contract);
            return offer == null ? "原版交舰条件已变化" : "正在核对两端舰体原件";
        }
        if (scene.finalRefusal(option)) {
            if (!NativeDiktatDialogue.close(memory, scene)) return "原版交涉阶段已变化";
            refuseDiktat(patrol);
            return "已拒绝交舰";
        }
        var chosen = NativeDiktatDialogue.select(memory, scene, option, contract);
        if (chosen == null) return "原版交涉阶段已变化";
        if (chosen.phase() == NativeDiktatDialogue.Phase.RESIGNING)
            return resign(sector, contact, owner, transfers, commissions, Outcome.RESIGN_ULTIMATUM);
        return "已向狮卫提出交涉";
    }

    private static String startOutcome(SectorAPI sector, Contact contact, String owner, String option, CareerTransfers transfers) {
        Outcome outcome = switch (option) {
            case HEG_SCAN -> Outcome.SCAN;
            case HEG_REFUSE -> Outcome.REFUSE;
            case HEG_APPEAL -> Outcome.APPEAL;
            default -> Outcome.HIDE;
        };
        var attempt = new Attempt(PREFIX + UUID.randomUUID(), owner, contact, outcome.start, null, null, outcome);
        attempts(sector).put(contact.fleet(), attempt.encode());
        if (outcome != Outcome.HIDE) return "已提交巡逻队交涉";
        transfers.queue(attempt.fee());
        return "已向舰主请求原版剧情点";
    }

    private static NativeDiktatDialogue.Contact dialogueContact(String owner, Contact contact) {
        return new NativeDiktatDialogue.Contact(owner, contact.fleet(), contact.captain(), contact.member());
    }

    private static String resign(SectorAPI sector, Contact contact, String owner, CareerTransfers transfers,
                                 PersonalCommissions commissions, Outcome outcome) {
        var settings = Global.getSettings();
        var contract = PersonalCommissions.activeContract(sector, owner, Factions.DIKTAT);
        if (contact.branch() != Branch.DIKTAT || sector.getFaction(Factions.DIKTAT) == null
                || settings == null || contract.isEmpty() || commissions == null) return "辛达委任或巡逻状态已变化";
        float inPersonPenalty = settings.getFloat("factionCommissionResignPenaltyInPerson");
        if (!Float.isFinite(inPersonPenalty) || inPersonPenalty < 0f) return "原版委任罚则待核对";
        var rows = attempts(sector);
        var attempt = new Attempt(PREFIX + UUID.randomUUID(), owner, contact, outcome.start,
                null, null, outcome, new Resignation(contract, inPersonPenalty), null);
        rows.put(contact.fleet(), attempt.encode());
        attempt = commitResignation(sector, rows, attempt, commissions);
        if (attempt.phase() == Phase.PENALTY) {
            transfers.queue(attempt.penalty());
            return outcome == Outcome.RESIGN_REFUSE ? "已辞去委任并拒绝交舰，等待本人声望回执" : "已撤销委任，等待本人声望回执";
        }
        return "辛达委任待核对";
    }

    private static Attempt commitResignation(SectorAPI sector, Map<String, String> rows, Attempt attempt,
                                             PersonalCommissions commissions) {
        var contact = attempt.contact();
        var resignation = attempt.resignation();
        var patrol = findInCampaign(sector, contact.fleet());
        boolean original = matches(patrol, commander(patrol), attempt);
        var raw = CareerBoard.table(sector.getPersistentData(), "commissionHistory").get(resignation.contract());
        var ended = raw == null ? Map.of() : CoopJson.parseObject(raw);
        boolean archived = resignation.contract().equals(ended.get("id")) && attempt.owner().equals(ended.get("player"))
                && Factions.DIKTAT.equals(ended.get("faction")) && contact.fleet().equals(ended.get("patrol"))
                && ended.get("ended") instanceof Number;
        if (!archived && (!original || commissions == null || !commissions.endAtPatrol(attempt.owner(),
                Factions.DIKTAT, resignation.contract(), contact.fleet()))) return save(rows, attempt, Phase.REVIEW);
        if (original && attempt.outcome() == Outcome.RESIGN_REFUSE) refuseDiktat(patrol);
        return save(rows, attempt, Phase.PENALTY);
    }

    private static void refuseDiktat(CampaignFleetAPI patrol) {
        Misc.makeUnimportant(patrol, REASON);
        patrol.getMemoryWithoutUpdate().set(DECLINED, true);
    }

    static void advance(SectorAPI sector, CareerTransfers transfers, PersonalCommissions commissions) {
        var rows = attempts(sector);
        for (var raw : List.copyOf(rows.values())) {
            var attempt = Attempt.decode(raw);
            if (attempt.phase() == Phase.FEE) {
                String status = transfers.status(attempt.fee().id());
                if ("PENDING".equals(status)) {
                    transfers.queue(attempt.fee());
                    continue;
                }
                if ("REFUSED".equals(status)) {
                    rows.remove(attempt.contact().fleet());
                    continue;
                }
                attempt = save(rows, attempt, "APPLIED".equals(status) ? Phase.PERSON : Phase.REVIEW);
            }
            if (attempt.phase() == Phase.PERSON || attempt.phase() == Phase.FACTION || attempt.phase() == Phase.RETREAT)
                attempt = applyNativeOutcome(sector, rows, attempt, transfers);
            if (attempt.phase() == Phase.RESIGN) attempt = commitResignation(sector, rows, attempt, commissions);
            if (attempt.phase() == Phase.PENALTY) {
                if (attempt.outcome() != Outcome.RESIGN_ULTIMATUM) finish(rows, attempt, attempt.penalty(), transfers);
                else finishUltimatum(sector, rows, attempt, transfers);
            }
            if (attempt.phase() == Phase.BONUS) finish(rows, attempt, attempt.bonus(), transfers);
            if (attempt.phase() == Phase.REFUND) finish(rows, attempt, attempt.refund(), transfers);
        }
    }

    private static void finishUltimatum(SectorAPI sector, Map<String, String> rows, Attempt attempt, CareerTransfers transfers) {
        var effect = attempt.penalty();
        switch (transfers.status(effect.id())) {
            case "PENDING" -> transfers.queue(effect);
            case "APPLIED" -> {
                var patrol = findInCampaign(sector, attempt.contact().fleet());
                if (matches(patrol, commander(patrol), attempt)) {
                    var memory = patrol.getMemoryWithoutUpdate();
                    var scene = NativeDiktatDialogue.read(memory, dialogueContact(attempt.owner(), attempt.contact()));
                    if (NativeDiktatDialogue.confirmResignation(memory, scene, attempt.resignation().contract(), true) != null) {
                        rows.remove(attempt.contact().fleet());
                        return;
                    }
                }
                save(rows, attempt, Phase.REVIEW);
            }
            default -> save(rows, attempt, Phase.REVIEW);
        }
    }

    private static Attempt applyNativeOutcome(SectorAPI sector, Map<String, String> rows, Attempt attempt,
                                               CareerTransfers transfers) {
        var contact = attempt.contact();
        var patrol = findInCampaign(sector, contact.fleet());
        var commander = commander(patrol);
        if (attempt.phase() == Phase.PERSON && (!matches(patrol, commander, attempt) || !intercepting(patrol))) {
            return save(rows, attempt, attempt.outcome() == Outcome.HIDE && !transfers.isQueued(attempt.token() + OFFICER_SUFFIX)
                    ? Phase.REFUND : Phase.REVIEW);
        }
        if (!matches(patrol, commander, attempt)) return save(rows, attempt, Phase.REVIEW);
        if (attempt.phase() == Phase.PERSON) attempt = applyOfficerStanding(sector, rows, attempt, commander, transfers);
        if (attempt.phase() == Phase.FACTION) {
            var faction = sector.getFaction(contact.branch().faction);
            if (faction == null || faction.getRelToPlayer() == null) return save(rows, attempt, Phase.REVIEW);
            attempt = advanceStanding(rows, attempt, transfers, Phase.RETREAT);
        }
        if (attempt.phase() != Phase.RETREAT) return attempt;
        return finishPatrolRetreat(rows, attempt, patrol);
    }

    private static Attempt applyOfficerStanding(SectorAPI sector, Map<String, String> rows, Attempt attempt,
                                               PersonAPI commander, CareerTransfers transfers) {
        var contact = attempt.contact();
        if (contact.branch() == Branch.DIKTAT) {
            var faction = sector.getFaction(Factions.DIKTAT);
            if (faction == null || faction.getRelToPlayer() == null) return save(rows, attempt, Phase.REFUND);
        }
        if (attempt.profile() == null) {
            var captured = Officer.capture(commander);
            if (captured == null) return save(rows, attempt, attempt.outcome() == Outcome.HIDE ? Phase.REFUND : Phase.REVIEW);
            attempt = save(rows, attempt.withProfile(captured), Phase.PERSON);
        }
        return advanceStanding(rows, attempt, transfers, contact.branch() == Branch.DIKTAT ? Phase.FACTION : Phase.RETREAT);
    }

    private static Attempt finishPatrolRetreat(Map<String, String> rows, Attempt attempt, CampaignFleetAPI patrol) {
        var contact = attempt.contact();
        if (!attempt.token().equals(patrol.getMemoryWithoutUpdate().get(RESOLVED))) {
            retire(patrol, attempt.outcome() != Outcome.HIDE || contact.branch() != Branch.HEGEMONY);
            if (!Misc.isFleetReturningToDespawn(patrol)) return attempt;
            patrol.getMemoryWithoutUpdate().set(RESOLVED, attempt.token());
        }
        boolean bonus = attempt.outcome() == Outcome.HIDE && contact.nativeBonus() > 0f;
        return save(rows, attempt, bonus ? Phase.BONUS : Phase.DONE);
    }

    private static Attempt advanceStanding(Map<String, String> rows, Attempt attempt, CareerTransfers transfers, Phase next) {
        var effect = attempt.standingEffect();
        return switch (transfers.status(effect.id())) {
            case "PENDING" -> { transfers.queue(effect); yield attempt; }
            case "APPLIED" -> save(rows, attempt, next);
            default -> save(rows, attempt, Phase.REVIEW);
        };
    }

    private static boolean matches(CampaignFleetAPI patrol, PersonAPI commander, Attempt attempt) {
        var contact = attempt.contact();
        if (!usable(patrol) || NativeZigguratPostPatrol.branch(patrol) != contact.branch() || commander == null
                || !contact.captain().equals(commander.getId())) return false;
        var memory = patrol.getMemoryWithoutUpdate();
        return contact.member().equals(memory.get(NativeZigguratPostPatrol.MEMBER))
                && attempt.owner().equals(memory.get(NativeZigguratPostPatrol.OWNER))
                && contact.captain().equals(memory.get(HAIL_COMMANDER));
    }

    private static void retire(CampaignFleetAPI fleet, boolean clearImportance) {
        var memory = fleet.getMemoryWithoutUpdate();
        Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, REASON, false, -1f);
        Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_HOSTILE_WHILE_TOFF, REASON, false, -1f);
        Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE, REASON, true, -1f);
        if (clearImportance) Misc.makeUnimportant(fleet, REASON);
        if (fleet.getAI() != null) fleet.getAI().setActionTextOverride(null);
        if (fleet.getAI() instanceof ModularFleetAIAPI ai && ai.getTacticalModule() != null)
            ai.getTacticalModule().forceTargetReEval();
        Misc.giveStandardReturnToSourceAssignments(fleet, true);
    }

    private static Attempt save(Map<String, String> rows, Attempt attempt, Phase phase) {
        var next = attempt.at(phase);
        rows.put(next.contact().fleet(), next.encode());
        return next;
    }

    private static void finish(Map<String, String> rows, Attempt attempt, CareerTransfers.Effect effect, CareerTransfers transfers) {
        switch (transfers.status(effect.id())) {
            case "PENDING" -> transfers.queue(effect);
            case "APPLIED" -> {
                if (attempt.phase() == Phase.REFUND) rows.remove(attempt.contact().fleet());
                else save(rows, attempt, Phase.DONE);
            }
            default -> save(rows, attempt, Phase.REVIEW);
        }
    }

    private static CampaignFleetAPI exact(List<CampaignFleetAPI> fleets, String id) {
        CampaignFleetAPI match = null;
        for (CampaignFleetAPI fleet : fleets) {
            if (!id.equals(fleet.getId())) continue;
            if (match != null && match != fleet) return null;
            match = fleet;
        }
        return match;
    }

    private static CampaignFleetAPI findInCampaign(SectorAPI sector, String id) {
        var fleet = sector.getEntityById(id);
        return fleet instanceof CampaignFleetAPI patrol ? patrol : null;
    }

    private static PersonAPI commander(CampaignFleetAPI patrol) {
        var officer = patrol == null ? null : patrol.getCommander();
        return officer == null || officer.getFaction() == null || officer.getRelToPlayer() == null
                || officer.getId() == null || officer.getId().isBlank() || officer.getId().length() > 160 ? null : officer;
    }

    private static Contact liveContact(CampaignFleetAPI patrol, String owner, CampaignFleetAPI actor) {
        Branch branch = NativeZigguratPostPatrol.branch(patrol);
        if (branch == null || !intercepting(patrol) || patrol.getCurrentAssignment().getTarget() != actor) return null;
        var memory = patrol.getMemoryWithoutUpdate();
        if (!owner.equals(memory.get(NativeZigguratPostPatrol.OWNER))) return null;
        // Migrate already-spawned patrols from pre-adapter saves without touching ordinary missions.
        NativeZigguratPostPatrol.bindCleanup(patrol);
        if (!NativeCareerMissions.near(actor, patrol)) return null;
        var officer = commander(patrol);
        String id = patrol.getId();
        if (officer == null || memory.getBoolean(DECLINED)
                || id == null || id.isBlank() || id.length() > 150
                || !(memory.get(NativeZigguratPostPatrol.MEMBER) instanceof String member) || member.length() > 160) return null;
        return new Contact(id, officer.getId(), member, branch);
    }

    private static boolean usable(CampaignFleetAPI fleet) {
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && !fleet.isInHyperspaceTransition()
                && fleet.getBattle() == null && fleet.getMemoryWithoutUpdate() != null;
    }

    private static boolean intercepting(CampaignFleetAPI fleet) {
        if (!usable(fleet) || Misc.isFleetReturningToDespawn(fleet)) return false;
        var assignment = fleet.getCurrentAssignment();
        return assignment != null && assignment.getAssignment() == FleetAssignment.INTERCEPT;
    }

    private static boolean mixed(CampaignFleetAPI actor) {
        return actor.getFleetData() != null && actor.getFleetData().getMembersListCopy().stream()
                .anyMatch(ship -> ship.getHullSpec() != null && !"ziggurat".equals(ship.getHullSpec().getBaseHullId()));
    }

    static boolean valid(String item, String payload, int quantity) {
        try {
            Contact contact = Contact.decode(payload);
            return contact.branch() != Branch.DIKTAT_SECOND && item.equals(contact.option())
                    && (quantity == -1 || quantity == 1 && contact.nativeBonus() > 0f);
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    static boolean validResignation(String id, String faction, String payload, int quantity) {
        if (!Factions.DIKTAT.equals(faction) || quantity != 1 || !id.startsWith(PREFIX) || !id.endsWith(".resignation")) return false;
        try {
            resignation(payload);
            String token = id.substring(PREFIX.length(), id.length() - ".resignation".length());
            return UUID.fromString(token).toString().equals(token);
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private static Resignation resignation(String payload) {
        if (!(CoopJson.parse(payload) instanceof List<?> fields) || fields.size() != 2
                || Contact.decode((String) fields.get(0)).branch() != Branch.DIKTAT)
            throw new IllegalArgumentException("Ziggurat patrol resignation");
        return Resignation.decode((List<?>) fields.get(1));
    }

    static String applyResignation(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || fleet != sector.getPlayerFleet() || !fleet.isAlive() || fleet.getBattle() != null)
            return "WAIT";
        return CoopPersonalReputation.applyFaction(sector, effect.player(), effect.id(), hash, effect.item(),
                -resignation(effect.payload()).penalty(), null);
    }

    private record PatrolStanding(Contact contact, Outcome outcome, Officer officer) {
        static PatrolStanding decode(String payload) {
            if (!(CoopJson.parse(payload) instanceof List<?> fields) || fields.size() != 3)
                throw new IllegalArgumentException("Ziggurat patrol standing");
            var profile = (List<?>) fields.get(2);
            return new PatrolStanding(Contact.decode((String) fields.get(0)), Outcome.valueOf((String) fields.get(1)),
                    profile.isEmpty() ? null : Officer.decode(profile));
        }

        boolean valid(String item) {
            if (officer != null) {
                return (outcome == Outcome.HIDE && contact.branch() != Branch.DIKTAT_SECOND
                        || outcome == Outcome.APPEAL && contact.branch() == Branch.HEGEMONY)
                        && contact.captain().equals(item) && item.equals(officer.profile().id())
                        && contact.branch().faction.equals(officer.profile().faction());
            }
            return contact.branch().faction.equals(item) && (outcome == Outcome.REFUSE && contact.branch() == Branch.HEGEMONY
                    || outcome == Outcome.HIDE && contact.branch() == Branch.DIKTAT);
        }
    }

    static boolean validStanding(String id, String item, String payload, int quantity) {
        if (quantity != 1 || !id.startsWith(PREFIX)) return false;
        try {
            var standing = PatrolStanding.decode(payload);
            String suffix = standing.officer() == null ? FACTION_SUFFIX : OFFICER_SUFFIX;
            if (!id.endsWith(suffix) || !standing.valid(item)) return false;
            String token = id.substring(PREFIX.length(), id.length() - suffix.length());
            return UUID.fromString(token).toString().equals(token);
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    static String applyStanding(CareerTransfers.Effect effect, String hash, CampaignFleetAPI actor) {
        var sector = Global.getSector();
        if (sector == null || actor != sector.getPlayerFleet() || !usable(actor)) return "WAIT";
        var standing = PatrolStanding.decode(effect.payload());
        if (standing.officer() == null) {
            return CoopPersonalReputation.applyFaction(sector, effect.player(), effect.id(), hash,
                    effect.item(), -.10f, RepLevel.SUSPICIOUS);
        }
        var officer = localOfficer(sector, actor, effect.player(), standing);
        if (officer == null) return "WAIT";
        boolean appeal = standing.outcome() == Outcome.APPEAL;
        float delta = appeal ? .10f : standing.contact().branch() == Branch.HEGEMONY ? -.20f : -.50f;
        return CoopPersonalReputation.applyPerson(sector, effect.player(), effect.id(), hash, officer, delta,
                appeal ? RepLevel.COOPERATIVE : RepLevel.VENGEFUL);
    }

    private static PersonAPI localOfficer(SectorAPI sector, CampaignFleetAPI actor, String player, PatrolStanding standing) {
        var contact = standing.contact();
        var save = sector.getPersistentData();
        if (save == null || actor.getContainingLocation() == null) return null;
        String key = "coop.career.zigguratPatrolOfficer.v1." + CareerBoard.hash(json(List.of(player, contact.fleet(), contact.captain())));
        PersonAPI retained = save.get(key) instanceof PersonAPI person && sameOfficer(person, contact) ? person : null;
        var candidates = actor.getContainingLocation().getFleets().stream().filter(fleet -> fleet != actor && usable(fleet)
                && contact.fleet().equals(fleet.getMemoryWithoutUpdate().get(CoopMirrorTags.NPC_MIRROR_TAG))
                && fleet.getFaction() != null && contact.branch().faction.equals(fleet.getFaction().getId())).limit(2).toList();
        if (candidates.size() > 1) return null;
        if (candidates.isEmpty()) return retained;
        var fleet = candidates.get(0);
        if (retained == null) {
            var officer = fleet.getCommander();
            if (!sameOfficer(officer, contact)) {
                if (Global.getFactory() == null) return null;
                officer = standing.officer().profile().mirror();
                if (!sameOfficer(officer, contact)) return null;
                officer.getRelToPlayer().setRel(standing.officer().initialStanding());
            }
            retained = officer;
        }
        if (fleet.getCommander() != retained) {
            var ui = sector.getCampaignUI();
            var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
            if (dialog != null && dialog.getInteractionTarget() == fleet) return null;
            fleet.setCommander(retained);
            if (fleet.getCommander() != retained) return null;
        }
        save.put(key, retained);
        return retained;
    }

    private static boolean sameOfficer(PersonAPI person, Contact contact) {
        return person != null && contact.captain().equals(person.getId()) && person.getRelToPlayer() != null
                && person.getFaction() != null && contact.branch().faction.equals(person.getFaction().getId());
    }

    static String apply(CareerTransfers.Effect effect, String hash, CampaignFleetAPI actor, Map<String, String> receipts) {
        var sector = Global.getSector();
        if (sector == null || actor == null || actor != sector.getPlayerFleet()) return "WAIT";
        var stats = sector.getPlayerStats();
        if (stats == null || !stats.isPlayerStats()) return "WAIT";
        String saved = receipts.get(effect.id());
        if (saved != null) {
            var row = CoopJson.parseObject(saved);
            if (!hash.equals(row.get("hash"))) return "REVIEW";
            if (!"APPLYING".equals(row.get("state"))) return (String) row.get("state");
            return CoopZigguratBlackmail.expected(stats, row) ? receipt(receipts, effect.id(), hash, "APPLIED") : "REVIEW";
        }
        Contact contact = Contact.decode(effect.payload());
        var settings = Global.getSettings();
        if (settings == null) return "WAIT";
        float bonus = settings.getBonusXP(contact.option());
        if (Float.compare(bonus, contact.nativeBonus()) != 0) return receipt(receipts, effect.id(), hash, "REFUSED");
        boolean fee = effect.quantity() < 0;
        if (fee && (stats.getStoryPoints() < 1 || !localContact(actor, contact)))
            return receipt(receipts, effect.id(), hash, "REFUSED");
        Map<String, Object> expected;
        if (fee) {
            // Reserve only the point. A failed world operation can return it before any XP is granted.
            expected = Map.of("points", stats.getStoryPoints() - 1, "bonus", stats.getBonusXp(), "deferred", stats.getDeferredBonusXp());
        } else {
            if (settings.getLevelupPlugin() == null) return "WAIT";
            var stock = CoopZigguratBlackmail.expectedStorySpend(stats, settings, bonus);
            if (stock == null) return "REVIEW";
            expected = Map.of("points", stats.getStoryPoints(), "bonus", stock.get("bonus"), "deferred", stock.get("deferred"));
        }
        var applying = new java.util.HashMap<>(expected);
        applying.put("hash", hash);
        applying.put("state", "APPLYING");
        receipts.put(effect.id(), json(applying));
        if (fee) {
            stats.spendStoryPoints(1, false, null, false, 0f, title(contact.branch()) + "藏舰");
        } else {
            stats.setOnlyAddBonusXPDoNotSpendStoryPoints(true);
            try {
                stats.spendStoryPoints(1, false, null, false, bonus, null);
            } finally {
                stats.setOnlyAddBonusXPDoNotSpendStoryPoints(false);
            }
        }
        return CoopZigguratBlackmail.expected(stats, expected) ? receipt(receipts, effect.id(), hash, "APPLIED") : "REVIEW";
    }

    private static boolean localContact(CampaignFleetAPI actor, Contact contact) {
        if (!usable(actor) || !CoopZigguratRecovery.owns(actor, contact.member()) || !mixed(actor)
                || actor.getContainingLocation() == null) return false;
        return actor.getContainingLocation().getFleets().stream().filter(fleet -> usable(fleet) && fleet != actor
                && fleet.isVisibleToPlayerFleet() && NativeCareerMissions.near(actor, fleet)
                && contact.fleet().equals(fleet.getMemoryWithoutUpdate().get(CoopMirrorTags.NPC_MIRROR_TAG))
                && fleet.getFaction() != null && contact.branch().faction.equals(fleet.getFaction().getId()))
                .limit(2).count() == 1;
    }

    private static String receipt(Map<String, String> receipts, String id, String hash, String state) {
        receipts.put(id, json(Map.of("hash", hash, "state", state)));
        return state;
    }
}
