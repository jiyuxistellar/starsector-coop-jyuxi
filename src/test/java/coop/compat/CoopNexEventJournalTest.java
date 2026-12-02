package coop.compat;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopNexEventJournalTest {
    private CoopNexEventJournal host(){return new CoopNexEventJournal(new HashMap<>(),true);}
    private void append(CoopNexEventJournal h,int count){for(int i=0;i<count;i++)h.append("GROUND","battle-"+i,"地面战","VICTORY");}
    @Test void completedEventsSurviveSaveAndHaveNoTimeExpiry(){
        Map<String,Object> data=new HashMap<>();var h=new CoopNexEventJournal(data,true);append(h,40);
        var restored=new CoopNexEventJournal(new HashMap<>(data),true);
        assertEquals(h.stream(),restored.stream());assertEquals(h.events(),restored.events());assertEquals(h.token(40),restored.token(40));
    }
    @Test void repeatedResultDoesNotDuplicateButCorrectionIsPreserved(){var h=host();h.append("GROUND","one","battle","UNKNOWN");h.append("GROUND","one","battle","UNKNOWN");assertEquals(1,h.cursor());h.append("GROUND","one","battle","VICTORY");assertEquals(2,h.cursor());}
    @Test void pagingIsContiguousAndRetriesAreIdempotent(){var h=host();append(h,31);var g=new CoopNexEventJournal(new HashMap<>(),false);g.receive(h.page(0));g.receive(h.page(0));assertEquals(CoopNexEventJournal.PAGE_SIZE,g.cursor());while(g.cursor()<h.cursor())g.receive(h.page(g.cursor()));assertEquals(h.events(),g.events());}
    @Test void oldGuestSaveCanReplayAllMissingFacts(){var h=host();append(h,31);var saved=new HashMap<String,Object>();var g=new CoopNexEventJournal(saved,false);g.receive(h.page(0));Map<String,Object> oldSave=new HashMap<>(saved);while(g.cursor()<h.cursor())g.receive(h.page(g.cursor()));var restored=new CoopNexEventJournal(oldSave,false);while(restored.cursor()<h.cursor())restored.receive(h.page(restored.cursor()));assertEquals(h.events(),restored.events());}
    @Test void missingPageDoesNotMutateGuestStore(){var h=host();append(h,30);var data=new HashMap<String,Object>();var g=new CoopNexEventJournal(data,false);assertThrows(IllegalArgumentException.class,()->g.receive(h.page(12)));assertTrue(data.isEmpty());assertEquals(0,g.cursor());}
    @Test void invalidLastRowRejectsWholePage(){var h=host();append(h,3);var page=new HashMap<>(h.page(0));var rows=new ArrayList<Object>((List<?>)page.get("events"));rows.set(2,Map.of("index",99L,"domain","GROUND","id","x","label","x","result","x"));page.put("events",rows);var data=new HashMap<String,Object>();var g=new CoopNexEventJournal(data,false);assertThrows(IllegalArgumentException.class,()->g.receive(page));assertEquals(0,g.cursor());assertTrue(data.isEmpty());}
    @Test void anotherCampaignNeverOverwritesExistingFacts(){var h=host();append(h,1);var data=new HashMap<String,Object>();var g=new CoopNexEventJournal(data,false);g.receive(h.page(0));var old=new HashMap<>(data);var other=host();append(other,1);assertThrows(IllegalStateException.class,()->g.receive(other.page(0)));assertEquals(old,data);}
    @Test void checkpointHashesEntireHistoryNotJustLastEvent(){var h=host();append(h,3);var g=new CoopNexEventJournal(new HashMap<>(),false);g.receive(h.page(0));assertTrue(h.validCursor(g.stream(),3,g.token(3)));assertFalse(h.validCursor(g.stream(),3,g.token(2)));assertFalse(h.validCursor(g.stream(),Long.MAX_VALUE,"bad"));assertFalse(h.validCursor("wrong",0,h.token(0)));}
    @Test void aForkedSavedHistoryFailsCheckpoint(){var h=host();append(h,3);var data=new HashMap<String,Object>();var g=new CoopNexEventJournal(data,false);g.receive(h.page(0));String json=(String)data.get(CoopNexEventJournal.GUEST_KEY);data.put(CoopNexEventJournal.GUEST_KEY,json.replace("battle-0","forked-0"));var fork=new CoopNexEventJournal(data,false);assertThrows(IllegalArgumentException.class,()->fork.receive(h.page(3)));}
    @Test void guestCannotMintHostFactsAndHostCannotAcceptGuestHistory(){var h=host();var g=new CoopNexEventJournal(new HashMap<>(),false);assertThrows(IllegalStateException.class,()->g.append("X","x","x","x"));assertThrows(IllegalStateException.class,()->h.receive(h.page(0)));}
    @Test void fullJournalNeverEvictsAnUnacknowledgedFact(){var data=new HashMap<String,Object>();var rows=new ArrayList<Map<String,Object>>();for(int i=1;i<=CoopNexEventJournal.MAX_EVENTS;i++)rows.add(new CoopNexEventJournal.Event(i,"GROUND","x"+i,"battle","VICTORY").data());data.put(CoopNexEventJournal.HOST_KEY,CoopNexCommandLedger.json(Map.of("stream","full","events",rows)));var h=new CoopNexEventJournal(data,true);var first=h.events().get(0);assertThrows(IllegalStateException.class,()->h.append("GROUND","overflow","battle","VICTORY"));assertEquals(first,h.events().get(0));assertEquals(CoopNexEventJournal.MAX_EVENTS,h.cursor());}
    @Test void unicodePageFitsWireBudget(){var h=host();String value="🚀".repeat(512);for(int i=0;i<12;i++)h.append("GROUND","x"+i,"舰".repeat(240),value);String encoded=CoopNexCommandLedger.json(h.page(0));assertTrue(encoded.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<88*1024);}
    @Test void corruptedSavedJournalDoesNotBecomeAnEmptySuccess(){var data=new HashMap<String,Object>();data.put(CoopNexEventJournal.HOST_KEY,"{\"stream\":\"x\",\"events\":[{\"index\":2,\"domain\":\"x\",\"id\":\"x\",\"label\":\"x\",\"result\":\"x\"}]}");assertThrows(IllegalStateException.class,()->new CoopNexEventJournal(data,true));}
}
