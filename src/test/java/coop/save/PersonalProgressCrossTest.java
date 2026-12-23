package coop.save;

import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.SkillSpecAPI;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class PersonalProgressCrossTest {
    private static final class Sheet {
        final Map<String,Object> values=new HashMap<>(Map.of("XP",0L,"BonusXp",0L,"DeferredBonusXp",0L,
                "Level",1,"Points",0,"StoryPoints",0));
        final Map<String,Float> skills=new TreeMap<>();
        SkillSpecAPI spec(String id) {
            return proxy(SkillSpecAPI.class,(n,a)->switch(n){case "getId" -> id;case "isPermanent" -> id.equals("quest");default -> null;});
        }
        final MutableCharacterStatsAPI stats=proxy(MutableCharacterStatsAPI.class,(n,a)->switch(n){
            case "getSkillsCopy" -> skills.entrySet().stream().map(e->proxy(MutableCharacterStatsAPI.SkillLevelAPI.class,(fn,args)->
                    switch(fn){case "getSkill"->spec(e.getKey());case "getLevel"->e.getValue();default->null;})).toList();
            case "getSkillLevel" -> skills.getOrDefault((String)a[0],0f);
            case "setSkillLevel" -> {skills.put((String)a[0],(Float)a[1]);yield null;}
            case "isSkipRefresh" -> values.getOrDefault("SkipRefresh",false);
            default -> {if(n.startsWith("set")){values.put(n.substring(3),a[0]);yield null;}
                yield n.startsWith("get")?values.get(n.substring(3)):null;}
        });
    }
    @TestFactory Stream<DynamicTest> restoreOneOfFour() {
        return IntStream.range(0,4).boxed().flatMap(owner->IntStream.range(0,4).mapToObj(visitor->DynamicTest.dynamicTest(owner+" restore / "+visitor+" observes",()->{
            var room=List.of(new Sheet(),new Sheet(),new Sheet(),new Sheet());
            for(int i=0;i<4;i++) {
                var s=room.get(i);s.stats.setLevel(i+4);s.stats.setXP(200000L*(i+1));s.stats.setBonusXp(525+i);
                s.stats.setDeferredBonusXp(85+i);s.stats.setStoryPoints(i+2);s.stats.setPoints(5-i);s.skills.put("personal"+i,2f);
            }
            var before=room.stream().map(s->CoopPersonalProgress.capture(s.stats)).toList();var actor=room.get(owner);
            actor.stats.setXP(10);actor.stats.setPoints(11);actor.stats.setStoryPoints(0);actor.skills.clear();actor.skills.put("quest",1f);actor.skills.put("wrong",1f);
            CoopPersonalProgress.restore(actor.stats,before.get(owner),actor::spec,false);
            CoopPersonalProgress.restore(actor.stats,before.get(owner),actor::spec,false);
            assertEquals(2f,actor.stats.getSkillLevel("personal"+owner));assertEquals(0f,actor.stats.getSkillLevel("wrong"));
            assertEquals(1f,actor.stats.getSkillLevel("quest"));assertEquals(200000L*(owner+1),actor.stats.getXP());
            assertEquals(owner+2,actor.stats.getStoryPoints());
            if(!owner.equals(visitor))assertEquals(before.get(visitor),CoopPersonalProgress.capture(room.get(visitor).stats));
            CoopPersonalProgress.restore(actor.stats,before.get(owner),actor::spec,true);
            assertEquals(before.get(owner),CoopPersonalProgress.capture(actor.stats));
            var invalid=new HashMap<String,Object>(before.get(owner));invalid.put("level","-1");
            assertThrows(IllegalArgumentException.class,()->CoopPersonalProgress.restore(actor.stats,invalid,actor::spec,false));
            assertEquals(before.get(owner),CoopPersonalProgress.capture(actor.stats));
        })));
    }

    @org.junit.jupiter.api.Test void archivedBlueprintPointsRemainPersonalAndCanBeRolledBackExactly() {
        String key="nex_BPSwapPoints";
        var saves=new java.util.ArrayList<java.util.Map<String,Object>>();
        for(int i=0;i<4;++i){var save=new java.util.HashMap<String,Object>();if(i>0)save.put(key,0.25f+i);saves.add(save);}
        for(int seat=0;seat<4;++seat) {
            var before=saves.stream().map(CoopGuestCareerKnowledge::capturePrismBalance).toList();
            var own=saves.get(seat);
            CoopGuestCareerKnowledge.restorePrismBalance(own,"125.5");
            CoopGuestCareerKnowledge.restorePrismBalance(own,"125.5");
            org.junit.jupiter.api.Assertions.assertEquals(125.5f,own.get(key));
            for(var invalid:java.util.List.of("NaN","-1.0","Infinity")) {
                org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,()->CoopGuestCareerKnowledge.restorePrismBalance(own,invalid));
                org.junit.jupiter.api.Assertions.assertEquals(125.5f,own.get(key));
            }
            CoopGuestCareerKnowledge.restorePrismBalance(own,before.get(seat));
            org.junit.jupiter.api.Assertions.assertEquals(before,saves.stream().map(CoopGuestCareerKnowledge::capturePrismBalance).toList());
        }
    }

    @Test void preservingCurrentAssetsAlsoKeepsCurrentSkillsAndMergesArchivedKnowledge() {
        var older=new Sheet();
        older.stats.setLevel(3);
        older.stats.setXP(3_000);
        older.stats.setStoryPoints(4);
        older.skills.put("quest",1f);
        var current=new Sheet();
        current.stats.setLevel(4);
        current.stats.setXP(8_000);
        current.stats.setStoryPoints(1);
        current.skills.put("chosen",2f);
        var merged=CoopPersonalProgress.withoutRewinding(CoopPersonalProgress.capture(older.stats),
                CoopPersonalProgress.capture(current.stats),current::spec);
        CoopPersonalProgress.restore(current.stats,merged,current::spec,false);
        assertEquals(8_000,current.stats.getXP());
        assertEquals(1,current.stats.getStoryPoints());
        assertEquals(2f,current.stats.getSkillLevel("chosen"));
        assertEquals(1f,current.stats.getSkillLevel("quest"));
        var oldRecord=new LinkedHashMap<String,Object>(Map.of(
                "contacts",Map.of("same","old standing","missing","archived contact"),"prismPoints","99.0"));
        CoopGuestCareerKnowledge.mergeAfterAssetConflict(oldRecord,Map.of("contacts",Map.of("same","new standing")));
        assertEquals(Map.of("same","new standing","missing","archived contact"),oldRecord.get("contacts"));
        assertFalse(oldRecord.containsKey("prismPoints"));
    }

}
