package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopPersonalReputation;
import coop.net.CoopJson;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Local consequences of Daud's credential check and the shipyard audience. */
record AcademyDaudAudience(String actor, String tx, String port, Step step) {
    static final String KIND = "ACADEMY_DAUD_AUDIENCE";
    static final String SHIPYARD = "chicomoztoc";
    static final String PREFIX = "ACADEMY_GATE.";
    static final String RECHECK = PREFIX + "DAUD_RECHECK";

    enum Step {
        REQUEST_DAUD("提交雅里贝凭据，请达乌德安排船坞会面"),
        MEET_DAUD("在船坞确认共同研究协议，直接告辞"),
        MEET_DAUD_WITH_KEY("在船坞确认协议，并交付本人收到的雅里贝密钥");

        final String label;
        Step(String label) { this.label = label; }
        CareerBoard.Choice choice() { return new CareerBoard.Choice(PREFIX + name(), label); }
    }

    static AcademyDaudAudience begin(String actor, Step step) {
        return new AcademyDaudAudience(actor, UUID.randomUUID().toString(), SHIPYARD, step);
    }

    static Map<String, String> orders(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "academyDaudAudience");
    }

    String encode() { return json(List.of(actor, tx, port, step.name())); }

    static AcademyDaudAudience read(String encoded) {
        var fields = (List<?>) CoopJson.parse(encoded);
        return new AcademyDaudAudience((String) fields.get(0), (String) fields.get(1), (String) fields.get(2),
                Step.valueOf((String) fields.get(3)));
    }

    CareerTransfers.Effect effect() {
        return new CareerTransfers.Effect(tx + ".daud", actor, KIND, port, step.name(), 1);
    }

    static boolean valid(String id, String port, String payload, int quantity) {
        return quantity == 1 && SHIPYARD.equals(port) && id.matches("[a-f0-9-]{36}\\.daud")
                && List.of(Step.REQUEST_DAUD.name(), Step.MEET_DAUD.name(), Step.MEET_DAUD_WITH_KEY.name()).contains(payload);
    }

    static String apply(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet, Map<String, String> receipts) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || fleet != sector.getPlayerFleet() || sector.getCharacterData() == null
                || sector.getImportantPeople() == null || sector.getEconomy() == null) return "WAIT";
        var memory = sector.getCharacterData().getMemoryWithoutUpdate();
        var daud = sector.getImportantPeople().getPerson(People.DAUD);
        var shipyard = sector.getEconomy().getMarket(SHIPYARD);
        if (memory == null || daud == null || shipyard == null || daud.getMarket() != shipyard
                || !shipyard.getPeopleCopy().contains(daud) || !Factions.HEGEMONY.equals(shipyard.getFactionId())) return "WAIT";
        String branch = null;
        String previous = receipts.get(effect.id());
        if (previous != null) {
            var receipt = CoopJson.parseObject(previous);
            if (!hash.equals(receipt.get("hash"))) return "REVIEW";
            if ("APPLIED".equals(receipt.get("state"))) return "APPLIED";
            branch = (String) receipt.get("branch");
        }
        var step = Step.valueOf(effect.payload());
        if (branch == null) {
            if (!fleet.isAlive() || fleet.getBattle() != null || fleet.isInHyperspaceTransition()
                    || !NativeCareerMissions.near(fleet, shipyard.getPrimaryEntity())) return "REFUSED";
            if (step == Step.MEET_DAUD_WITH_KEY && !memory.getBoolean("$gotYaribayCredentials")) return "REFUSED";
            branch = step == Step.REQUEST_DAUD ? requestBranch(sector) : step.name();
            if (branch == null) return "WAIT";
            receipts.put(effect.id(), json(Map.of("hash", hash, "state", "APPLYING", "branch", branch)));
        }
        if ("UNWELCOME".equals(branch)) {
            String applied = CoopPersonalReputation.applyFaction(sector, effect.player(), effect.id(), hash,
                    Factions.HEGEMONY, 1f, RepLevel.SUSPICIOUS);
            if (!"APPLIED".equals(applied)) return applied;
        }
        if (step != Step.REQUEST_DAUD) {
            if (step == Step.MEET_DAUD_WITH_KEY) memory.set("$gaveDaudYaribayContact", true);
            else {
                String applied = CoopPersonalReputation.applyPerson(sector, effect.player(), effect.id(), hash, daud, .01f, RepLevel.COOPERATIVE);
                if (!"APPLIED".equals(applied)) return applied;
            }
            memory.set("$metDaud", true);
        }
        receipts.put(effect.id(), json(Map.of("hash", hash, "state", "APPLIED", "branch", branch)));
        return "APPLIED";
    }

    private static String requestBranch(SectorAPI sector) {
        if (Factions.HEGEMONY.equals(Misc.getCommissionFactionId())) return "COMMISSIONED";
        var faction = sector.getPlayerFaction();
        if (faction == null || sector.getFaction(Factions.HEGEMONY) == null) return null;
        float relation = faction.getRelationship(Factions.HEGEMONY);
        if (!Float.isFinite(relation)) return null;
        return RepLevel.getLevelFor(relation).isAtWorst(RepLevel.SUSPICIOUS) ? "NEUTRAL" : "UNWELCOME";
    }
}
