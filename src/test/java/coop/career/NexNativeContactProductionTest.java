package coop.career;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
class NexNativeContactProductionTest extends NativeContactProductionLifecycleTest {
    @Test void actualDClassAcceptsItsOwnOfferOnlyOnce() throws Exception {setup();contract(new CoopRemnantProductionContract(),"nex_cpcRem");}

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void twoGuestsFundTheRemnantContactQuoteAcrossReconnectAndCancellation(boolean cancel) throws Exception {
        setup();
        fundStockQuote(new CoopRemnantProductionContract(), "nex_cpcRem", cancel);
    }
}
