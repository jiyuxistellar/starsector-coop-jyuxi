package coop.career;

import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CommissionContactReceiptTest {
    @Test void lateReceiptCannotAppearUnderAnotherIssuerInTheSameMarketDialog() {
        var flow = new CommissionContactFlow();
        var first = proxy(PersonAPI.class, (name, args) -> null);
        var second = proxy(PersonAPI.class, (name, args) -> null);
        var active = new AtomicReference<>(first);
        var target = proxy(SectorEntityToken.class, (name, args) -> name.equals("getActivePerson") ? active.get() : null);
        var options = proxy(OptionPanelAPI.class, (name, args) ->
                name.equals("hasOption") && PersonalCommissions.BACK.equals(args[0]));
        var lines = new ArrayList<String>();
        var text = proxy(TextPanelAPI.class, (name, args) -> {
            if (name.equals("addPara")) lines.add((String) args[0]);
            return null;
        });
        var dialog = proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
            case "getInteractionTarget" -> target;
            case "getOptionPanel" -> options;
            case "getTextPanel" -> text;
            default -> null;
        });
        var ui = proxy(CampaignUIAPI.class, (name, args) -> name.equals("getCurrentInteractionDialog") ? dialog : null);
        var sector = proxy(SectorAPI.class, (name, args) -> name.equals("getCampaignUI") ? ui : null);

        flow.submitted("old", dialog);
        active.set(second);
        flow.showReceipt(sector, "old", "old issuer");
        assertEquals(List.of(), lines);

        flow.submitted("current", dialog);
        flow.showReceipt(sector, "old", "late replay");
        flow.showReceipt(sector, "current", "current issuer");
        flow.showReceipt(sector, "current", "duplicate");
        assertEquals(List.of("current issuer"), lines);
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            Object result = values.apply(method.getName(), args);
            return result == null ? ProxyDefaults.defaultValue(method.getReturnType()) : result;
        }));
    }
}
