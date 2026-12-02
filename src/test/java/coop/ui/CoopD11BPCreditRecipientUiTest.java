package coop.ui;
import coop.campaign.*;
import coop.testing.FakeCreditEngine;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11BPCreditRecipientUiTest {
 final FakeCreditEngine wallet=new FakeCreditEngine(10000);
 final Set<String> online=new HashSet<>(List.of("host","a","b","c"));
 final List<CoopDirectedCreditTransfer.Envelope> sent=new ArrayList<>();
 final CoopCreditTransfer transfer=new CoopCreditTransfer(wallet,new CoopCreditTransfer.Link(){public boolean canSend(){return true;}public String mintLedgerId(){return "old";}public void sendGrant(String id,int amount,String reason){fail("must not broadcast a gift");}});
 final CoopOptionsPage page=new CoopOptionsPage();
 @BeforeEach void setup(){transfer.enableDirected(new CoopDirectedCreditTransfer.Context(){
  public String localId(){return "a";}public String hostId(){return "host";}public boolean host(){return false;}public boolean active(){return true;}
  public List<CoopDirectedCreditTransfer.Recipient> players(){return List.of(new CoopDirectedCreditTransfer.Recipient("host","房主"),new CoopDirectedCreditTransfer.Recipient("a","自己"),new CoopDirectedCreditTransfer.Recipient("b","同名玩家"),new CoopDirectedCreditTransfer.Recipient("c","同名玩家"));}
  public boolean online(String id){return online.contains(id);}public String mintId(){return "test-"+sent.size();}public long now(){return 1000;}
  public boolean send(String id,CoopDirectedCreditTransfer.Envelope e){assertEquals("host",id);sent.add(e);return true;}
 });CoopCreditTransfer.install(transfer);page.amountText=()->"100";}
 @AfterEach void cleanup(){CoopCreditTransfer.uninstall();}
 @Test void multiplePlayersRequireAnExplicitSelectionAndExcludeSelf(){
  assertEquals(3,transfer.directed().recipients().size());assertFalse(page.doesButtonHaveConfirmDialog(CoopOptionsPage.BUTTON_SEND_CREDITS));page.buttonPressConfirmed(CoopOptionsPage.BUTTON_SEND_CREDITS,null);assertEquals(10000,wallet.credits);assertTrue(sent.isEmpty());
 }
 @Test void confirmationFreezesTheAmountAndUsesStableIdForSameNamedPlayers(){
  page.buttonPressConfirmed(new CoopOptionsPage.CreditRecipient("b"),null);assertTrue(page.doesButtonHaveConfirmDialog(CoopOptionsPage.BUTTON_SEND_CREDITS));
  page.amountText=()->"900";page.buttonPressConfirmed(CoopOptionsPage.BUTTON_SEND_CREDITS,null);
  assertEquals("b",sent.get(0).to());assertEquals(100,sent.get(0).amount());assertEquals(9900,wallet.credits);
 }
 @Test void recipientLeavingBeforeConfirmNeverRedirectsToAnotherPlayer(){
  page.buttonPressConfirmed(new CoopOptionsPage.CreditRecipient("b"),null);assertTrue(page.doesButtonHaveConfirmDialog(CoopOptionsPage.BUTTON_SEND_CREDITS));online.remove("b");page.buttonPressConfirmed(CoopOptionsPage.BUTTON_SEND_CREDITS,null);assertTrue(sent.isEmpty());assertEquals(10000,wallet.credits);assertTrue(page.lastCreditRefusal().contains("离线"));
 }
 @Test void legacySendApiRefusesAnAmbiguousPartnerInsteadOfBroadcasting(){assertEquals(CoopCreditTransfer.Result.NO_RECIPIENT,transfer.send(100));assertTrue(sent.isEmpty());assertEquals(10000,wallet.credits);}
}
