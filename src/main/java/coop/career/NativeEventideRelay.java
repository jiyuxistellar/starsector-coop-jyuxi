package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.missions.SwordOfEventide;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Authenticated owner grant and the readback of one exact guest stock ending. */
final class NativeEventideRelay {
    static final String START = "START_EVENTIDE_GUEST";
    static final String IN_PROGRESS = "$soe_inProgress";

    enum Ending {
        INVITATION_DECLINED("拒绝舞会邀请", 0),
        DANCE_ESCAPE("提前离开舞会", 0),
        DUEL_DECLINED("拒绝原生决斗", 0),
        WIN("原生决斗胜利", 1),
        LOSS("原生决斗落败", 1);

        final String label;
        final int points;
        Ending(String label, int points) {
            this.label = label;
            this.points = points;
        }
    }

    record Grant(String quest, String actor, String token) {
        Grant {
            CareerBoard.word(quest, 192);
            CareerBoard.word(actor, 160);
            if (!UUID.fromString(token).toString().equals(token)) throw new IllegalArgumentException("Eventide grant id");
        }

        Map<String, Object> wire() { return Map.of("quest", quest, "actor", actor, "token", token); }
        static Grant read(Map<String, Object> row) {
            return new Grant((String) row.get("quest"), (String) row.get("actor"), (String) row.get("token"));
        }
    }

    record Proof(Grant grant, Ending ending) {
        Map<String, Object> wire() {
            return Map.of("quest", grant.quest(), "actor", grant.actor(), "token", grant.token(), "ending", ending.name());
        }
        static Proof read(Map<String, Object> row) { return new Proof(Grant.read(row), Ending.valueOf((String) row.get("ending"))); }
    }

    static boolean awaitingInvitation(SectorAPI sector, SwordOfEventide mission) {
        var global = sector.getMemoryWithoutUpdate();
        return mission.getClass() == SwordOfEventide.class && global != null
                && global.get(NativeEventideInvitation.REF) == mission && global.getBoolean(IN_PROGRESS)
                && !global.getBoolean(NativeEventideInvitation.COMPLETE) && !global.contains(SwordOfEventide.SOE_MUSIC_STATE)
                && mission.getCurrentStage() == SwordOfEventide.Stage.GO_TO_EVENTIDE && !mission.isEnding()
                && !mission.isEnded() && NativeEventideInvitation.destination(sector, mission) != null;
    }

    static final class Host {
        private enum State { ISSUED, APPLYING, COMPLETE, REVIEW }
        private record Row(Grant grant, State state, String ending) {
            String saved() {
                return json(Map.of("grant", grant.wire(), "state", state.name(), "ending", ending));
            }

            static Row read(String raw) {
                var row = CoopJson.parseObject(raw);
                return new Row(Grant.read(CoopJson.parseObject(json(row.get("grant")))),
                        State.valueOf((String) row.get("state")), (String) row.get("ending"));
            }
        }

        private final SectorAPI sector;
        private final Map<String, String> receipts;

        Host(SectorAPI sector) {
            this.sector = sector;
            receipts = CareerBoard.table(sector.getPersistentData(), "guestEventideAuthority");
        }

        boolean available(String id, SwordOfEventide mission) {
            return Global.getSector() == sector && id.equals(NativeCareerMissions.savedIdentity(sector, mission)) && !receipts.containsKey(id)
                    && receipts.size() < 4096 && awaitingInvitation(sector, mission)
                    && mission.getCreditsReward() == 0 && mission.getXPReward() == 0;
        }

        boolean issue(String id, SwordOfEventide mission, String actor) {
            if (!available(id, mission)) return false;
            save(new Row(new Grant(id, actor, UUID.randomUUID().toString()), State.ISSUED, ""));
            return true;
        }

        Grant grant(String id, SwordOfEventide mission, String owner) {
            var row = find(id);
            return row != null && row.state() == State.ISSUED && row.grant().actor().equals(owner)
                    && id.equals(NativeCareerMissions.savedIdentity(sector, mission)) && awaitingInvitation(sector, mission)
                    ? row.grant() : null;
        }

        boolean pending(String id) {
            var row = find(id);
            return row != null && row.state() != State.COMPLETE;
        }

        String note(String id) {
            var row = find(id);
            if (row == null) return "";
            return switch (row.state()) {
                case ISSUED -> "等待执行人的原版舞会结果";
                case APPLYING -> "房主正在核对原版舞会结果";
                case COMPLETE -> Ending.valueOf(row.ending()).label;
                case REVIEW -> "原版舞会结果待核对";
            };
        }

        boolean complete(String sender, Proof proof, SwordOfEventide mission, String owner) {
            var grant = proof.grant();
            var row = find(grant.quest());
            if (row == null || !row.grant().equals(grant) || !grant.actor().equals(sender)) return false;
            if (row.state() == State.COMPLETE) return row.ending().equals(proof.ending().name());
            if (Global.getSector() != sector || !sender.equals(owner) || mission == null) return false;
            if (row.state() == State.ISSUED) {
                if (grant(grant.quest(), mission, owner) == null || mission.getCreditsReward() != 0 || mission.getXPReward() != 0) return false;
                save(new Row(grant, State.APPLYING, proof.ending().name()));
            } else if (row.state() != State.APPLYING || !row.ending().equals(proof.ending().name())) return false;
            try {
                reconcile(grant.quest(), mission);
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(getClass(), "Original Eventide completion is awaiting a native readback", ex);
            }
            return find(grant.quest()).state() == State.COMPLETE;
        }

        void reconcile(String id, SwordOfEventide mission) {
            var row = find(id);
            if (row == null || row.state() != State.APPLYING) return;
            if (Global.getSector() != sector || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))) return;
            var global = sector.getMemoryWithoutUpdate();
            if (global.get(NativeEventideInvitation.REF) == mission && !global.contains(SwordOfEventide.SOE_MUSIC_STATE)
                    && mission.getCurrentStage() == SwordOfEventide.Stage.GO_TO_EVENTIDE && !mission.isEnding() && !mission.isEnded()) {
                global.set(NativeEventideInvitation.COMPLETE, true);
                mission.checkStageChangesAndTriggers(null, null);
            }
            boolean completed = NativeEventideInvitation.completed(mission)
                    && mission.getResult().reward == 0 && mission.getResult().xp == 0;
            save(new Row(row.grant(), completed ? State.COMPLETE : State.REVIEW, row.ending()));
        }

        private Row find(String id) {
            var raw = receipts.get(id);
            return raw == null ? null : Row.read(raw);
        }

        private void save(Row row) { receipts.put(row.grant().quest(), row.saved()); }
    }
}
