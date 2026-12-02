package coop.career;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.characters.PersonAPI;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Owns the guest's pending native contact and the receipt that may return to that contact. */
final class CommissionContactFlow {
    @FunctionalInterface
    interface Submit {
        String request(CareerBoard.Card card, CareerBoard.Choice choice, InteractionDialogAPI dialog);
    }

    private record Offer(InteractionDialogAPI dialog, PersonAPI issuer, String action, long expires) { }
    private record Submission(String request, WeakReference<InteractionDialogAPI> dialog,
                              WeakReference<PersonAPI> issuer) { }

    private Offer waiting;
    private Submission submitted;

    boolean waiting() { return waiting != null; }

    void clear() {
        waiting = null;
        submitted = null;
    }

    String request(SectorAPI sector, String player, InteractionDialogAPI dialog, boolean resign,
            List<CareerBoard.Card> visible, BooleanSupplier unresolved, long now, Submit submit) {
        if (!PersonalCommissions.isIssuerContact(dialog) || sector.getCampaignUI().getCurrentInteractionDialog() != dialog) {
            return "联机会话或联系人已变化，可返回市场后重新联系。";
        }
        if (waiting() || unresolved.getAsBoolean()) return "请等待先前的委任操作回执。";
        var market = dialog.getInteractionTarget().getMarket();
        String action = resign ? "RESIGN" : "SIGN/" + market.getId();
        String result = submitVisible(player, dialog, action, visible, submit);
        if (result != null) return result;
        waiting = new Offer(dialog, currentIssuer(dialog), action, now + 10000L);
        return "正在核对本次停靠和签约资格。";
    }

    String advance(SectorAPI sector, String player, List<CareerBoard.Card> visible, long now, Submit submit) {
        var offer = waiting;
        if (offer == null) return null;
        var dialog = offer.dialog();
        waiting = null; // Submitting may tick the channel on this same frame.
        if (sector.getCampaignUI().getCurrentInteractionDialog() != dialog
                || !PersonalCommissions.isIssuerContact(dialog) || currentIssuer(dialog) != offer.issuer()) {
            return "已离开签发人，未提交委任申请。";
        }
        if (now >= offer.expires()) {
            String notice = "房主尚未确认此处的委任资格，请返回联系人或在情报中核对。";
            show(dialog, notice);
            return notice;
        }
        if (submitVisible(player, dialog, offer.action(), visible, submit) == null) waiting = offer;
        return null;
    }

    void submitted(String request, InteractionDialogAPI dialog) {
        submitted = new Submission(request, new WeakReference<>(dialog), new WeakReference<>(currentIssuer(dialog)));
    }

    void showReceipt(SectorAPI sector, Object request, String result) {
        if (submitted == null || !submitted.request().equals(request)) return;
        var receipt = submitted;
        submitted = null;
        var dialog = receipt.dialog().get();
        var issuer = receipt.issuer().get();
        if (dialog != null && issuer != null && currentIssuer(dialog) == issuer
                && sector.getCampaignUI().getCurrentInteractionDialog() == dialog) show(dialog, result);
    }

    private static PersonAPI currentIssuer(InteractionDialogAPI dialog) {
        var target = dialog.getInteractionTarget();
        return target == null ? null : target.getActivePerson();
    }

    private static void show(InteractionDialogAPI dialog, String text) {
        if (dialog.getOptionPanel().hasOption(PersonalCommissions.BACK)) dialog.getTextPanel().addPara(text);
    }

    private static String submitVisible(String player, InteractionDialogAPI dialog, String action,
            List<CareerBoard.Card> visible, Submit submit) {
        var market = dialog.getInteractionTarget().getMarket();
        boolean resign = "RESIGN".equals(action);
        for (var card : visible) {
            if (!PersonalCommissions.ownsCard(player, card)
                    || (resign ? !market.getFactionId().equals(card.target()) : !card.target().isEmpty())) continue;
            for (var choice : card.choices()) {
                if (action.equals(choice.id())) return submit.request(card, choice, dialog);
            }
        }
        return null;
    }
}
