package coop.career;

import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import coop.net.CoopJson;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static coop.compat.CoopNexCommandLedger.json;

/** Guest dialogue choices for the first native Lion's Guard encounter. */
final class NativeDiktatDialogue {
    static final String COMMISSION = "gaPZ_diktatCom";
    static final String COMPENSATION = "gaPZ_diktatComp";
    static final String COMMISSION_REFUSE = "gaPZ_diktatComRefuse";
    static final String COMMISSION_COMPENSATION = "gaPZ_diktatComComp";
    static final String FINAL_REFUSE = "gaPZ_diktatComRefuseAgain";
    static final String DIRECT_ACCEPT = "gaPZ_diktatSurrender";
    static final String COMMISSION_ACCEPT = "gaPZ_diktatComAccept";
    static final String AFTER_RESIGNATION_ACCEPT = "gaPZ_diktatComAcceptAfterRefuse";
    private static final String SAVED = "$coopDiktatDialogueV1";

    enum Phase { HUB, COMMISSION, COMPENSATION, RESIGNING, ULTIMATUM, CLOSED }
    enum Acceptance { DIRECT, COMMISSIONED, AFTER_RESIGNATION }

    record Contact(String owner, String patrol, String commander, String member) {
        Contact {
            CareerBoard.word(owner, 160);
            CareerBoard.word(patrol, 150);
            CareerBoard.word(commander, 160);
            CareerBoard.word(member, 160);
        }
    }

    record Scene(Contact contact, Phase phase, String contract, String resignationOption) {
        private Scene advance(Phase next, String contract, String reason) { return new Scene(contact, next, contract, reason); }

        String revision() {
            return json(List.of(contact.owner(), contact.patrol(), contact.commander(), contact.member(),
                    phase.name(), contract, resignationOption));
        }

        String detail() {
            return switch (phase) {
                case COMMISSION -> " · 狮卫要求你以受委任者的身份交出舰体。";
                case COMPENSATION -> " · 狮卫拒绝支付补偿，并要求你作最后决定。";
                case RESIGNING -> " · 等待本人委任撤销和原版声望回执。";
                case ULTIMATUM -> " · 委任已撤销。狮卫要求你立即决定是否交舰。";
                default -> "";
            };
        }

        private boolean hasSameContract(String activeContract) {
            return !contract.isEmpty() && contract.equals(activeContract);
        }

        List<CareerBoard.Choice> options(String activeContract, boolean custodyProven) {
            var options = new ArrayList<CareerBoard.Choice>();
            switch (phase) {
                case HUB -> {
                    if (!activeContract.isEmpty()) add(options, COMMISSION, "表明辛达委任身份");
                    add(options, COMPENSATION, "询问是否有补偿");
                }
                case COMMISSION -> {
                    if (hasSameContract(activeContract)) {
                        add(options, COMMISSION_REFUSE, "拒绝交舰要求");
                        add(options, COMMISSION_COMPENSATION, "询问交舰补偿");
                    }
                }
                case COMPENSATION, ULTIMATUM -> add(options, FINAL_REFUSE, "拒绝交舰");
                default -> { }
            }
            if (acceptance(DIRECT_ACCEPT, activeContract, custodyProven) != null)
                add(options, DIRECT_ACCEPT, "同意交出泽古拉特");
            if (acceptance(COMMISSION_ACCEPT, activeContract, custodyProven) != null)
                add(options, COMMISSION_ACCEPT, "以辛达受委任者身份交舰");
            if (acceptance(AFTER_RESIGNATION_ACCEPT, activeContract, custodyProven) != null)
                add(options, AFTER_RESIGNATION_ACCEPT, "在委任被撤销后同意交舰");
            return List.copyOf(options);
        }

        Acceptance acceptance(String option, String activeContract, boolean custodyProven) {
            if (!custodyProven) return null;
            return switch (option) {
                case DIRECT_ACCEPT -> phase == Phase.HUB || phase == Phase.COMPENSATION ? Acceptance.DIRECT : null;
                case COMMISSION_ACCEPT -> phase == Phase.COMMISSION && hasSameContract(activeContract) ? Acceptance.COMMISSIONED : null;
                case AFTER_RESIGNATION_ACCEPT -> phase == Phase.ULTIMATUM && activeContract.isEmpty() ? Acceptance.AFTER_RESIGNATION : null;
                default -> null;
            };
        }

        boolean finalRefusal(String option) {
            return FINAL_REFUSE.equals(option) && (phase == Phase.COMPENSATION || phase == Phase.ULTIMATUM);
        }
    }

    private NativeDiktatDialogue() { }

    static Scene read(MemoryAPI memory, Contact contact) {
        var saved = memory.get(SAVED);
        if (saved == null) return new Scene(contact, Phase.HUB, "", "");
        try {
            if (!(saved instanceof String raw) || !(CoopJson.parse(raw) instanceof List<?> parts) || parts.size() != 7)
                return null;
            var bound = new Contact((String) parts.get(0), (String) parts.get(1), (String) parts.get(2), (String) parts.get(3));
            if (!contact.equals(bound) || !(parts.get(5) instanceof String contract) || !(parts.get(6) instanceof String reason))
                return null;
            return new Scene(bound, Phase.valueOf((String) parts.get(4)), contract, reason);
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    static Scene select(MemoryAPI memory, Scene expected, String option, String activeContract) {
        if (!current(memory, expected)) return null;
        var next = switch (option) {
            case COMMISSION -> expected.phase() == Phase.HUB && !activeContract.isEmpty()
                    ? expected.advance(Phase.COMMISSION, activeContract, "") : null;
            case COMPENSATION -> expected.phase() == Phase.HUB ? expected.advance(Phase.COMPENSATION, "", "") : null;
            case COMMISSION_REFUSE, COMMISSION_COMPENSATION -> expected.phase() == Phase.COMMISSION && expected.hasSameContract(activeContract)
                    ? expected.advance(Phase.RESIGNING, activeContract, option) : null;
            default -> null;
        };
        return next == null ? null : write(memory, next);
    }

    static Scene confirmResignation(MemoryAPI memory, Scene expected, String endedContract, boolean penaltyApplied) {
        if (expected == null || !penaltyApplied || !expected.hasSameContract(endedContract) || !current(memory, expected))
            return null;
        if (expected.phase() == Phase.ULTIMATUM) return expected;
        if (expected.phase() != Phase.RESIGNING) return null;
        return write(memory, expected.advance(Phase.ULTIMATUM, endedContract, expected.resignationOption()));
    }

    static boolean close(MemoryAPI memory, Scene expected) {
        if (expected == null || expected.phase() == Phase.CLOSED || !current(memory, expected)) return false;
        write(memory, expected.advance(Phase.CLOSED, expected.contract(), expected.resignationOption()));
        return true;
    }

    private static boolean current(MemoryAPI memory, Scene expected) {
        return expected != null && Objects.equals(read(memory, expected.contact()), expected);
    }

    private static Scene write(MemoryAPI memory, Scene scene) {
        memory.set(SAVED, scene.revision());
        return scene;
    }

    private static void add(List<CareerBoard.Choice> options, String option, String label) {
        options.add(new CareerBoard.Choice(option, label));
    }
}
