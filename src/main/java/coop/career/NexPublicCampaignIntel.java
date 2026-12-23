package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.BaseIntelPlugin;
import exerelin.campaign.PlayerFactionStore;
import exerelin.campaign.intel.*;
import exerelin.campaign.intel.colony.ColonyExpeditionIntel;
import exerelin.campaign.intel.defensefleet.DefenseFleetIntel;
import exerelin.campaign.intel.fleets.*;
import exerelin.campaign.intel.hostileactivity.PoliceRaidFGI;
import exerelin.campaign.intel.invasion.RespawnInvasionIntel;
import exerelin.campaign.intel.missions.ConquestMissionIntel;
import exerelin.campaign.intel.raid.*;
import exerelin.campaign.intel.rebellion.RebellionIntel;
import java.util.*;

/** Mirror the host's public native bulletins. Never run the native reward or victory logic from an observer's card. */
final class NexPublicCampaignIntel {
    private record Family(Class<? extends BaseIntelPlugin> type,String label,boolean privateTarget) {}
    private static final List<Family> TYPES=List.of(
            new Family(FactionSpawnedOrEliminatedIntel.class,"势力成立、复国或消灭",false),
            new Family(ConquestMissionIntel.class,"公开征服委托",false),
            new Family(FactionBountyIntel.class,"势力赏金",false),
            new Family(ColonyExpeditionIntel.class,"殖民远征",false),
            new Family(NexDispatchNative.PersonalColony.class,"殖民远征",false),
            new Family(DefenseFleetIntel.class,"防御舰队",false),
            new Family(RespawnInvasionIntel.class,"复国入侵",false),
            new Family(RebellionIntel.class,"殖民地叛乱",false),
            new Family(BaseStrikeIntel.class,"基地打击",false),
            new Family(RemnantRaidIntel.class,"余晖袭击",false),
            new Family(NexRaidIntel.class,"势力袭击",false),
            new Family(NexAuthorizedRaid.class,"势力袭击",false),
            new Family(PoliceRaidFGI.class,"警察突袭",true),
            new Family(VengeanceFleetIntel.class,"针对房主的复仇舰队",true),
            new Family(Nex_PunitiveExpeditionIntel.class,"针对房主殖民地的惩罚远征",true));
    private record Bulletin(CareerBoard.Card card,boolean privateTarget) {}
    private final SectorAPI sector;
    private final String host;
    private final Map<String,BaseIntelPlugin> refs;
    private final IdentityHashMap<BaseIntelPlugin,String> keys=new IdentityHashMap<>();
    private List<Bulletin> current=List.of();
    @SuppressWarnings("unchecked")
    NexPublicCampaignIntel(SectorAPI s,String host) {
        sector=s;this.host=host;
        refs=(Map<String,BaseIntelPlugin>)s.getPersistentData().computeIfAbsent("coop.career.publicNexIntel.v1",k->new LinkedHashMap<>());
        refs.forEach((id,i)->keys.put(i,id));
    }
    private String outcome(OffensiveFleetIntel intel) {
        var result=intel.getOutcome();
        if(result==null) return switch(intel.getStrategicActionStatus()) {
            case STARTING -> "正在集结";case IN_PROGRESS -> "正在执行";case SUCCESS -> "已达成目标";
            case FAILURE -> "行动失败";case CANCELLED -> "行动已取消";
        };
        return switch(result) {
            case TASK_FORCE_DEFEATED -> "特遣队被击败";case NOT_ENOUGH_REACHED -> "抵达兵力不足";
            case MARKET_NO_LONGER_EXISTS -> "目标市场已消失";case RETREAT_BEFORE_ACTION -> "行动前撤退";
            case SUCCESS -> "已达成目标";case FAIL -> "行动失败";case NO_LONGER_HOSTILE -> "敌对关系已解除";case OTHER -> "行动已结束";
        };
    }
    private SectorEntityToken publicLocation(BaseIntelPlugin intel) {
        var loc=intel instanceof NexDispatchNative.PersonalColony expedition ? expedition.getTargetPlanet() : intel.getMapLocation(null);
        if(loc==null || !loc.isAlive() || loc.getId()==null || loc.getId().isBlank() || loc.getId().length()>200 || sector.getEntityById(loc.getId())!=loc)return null;
        var m=loc.getMarket();
        if(m!=null && m.isHidden())return null;
        if(loc.isDiscoverable())return null;
        return loc;
    }
    void refresh() {
        var open=Collections.newSetFromMap(new IdentityHashMap<BaseIntelPlugin,Boolean>());List<Bulletin> found=new ArrayList<>();
        for(var family:TYPES)for(var entry:sector.getIntelManager().getIntel(family.type())) {
            if(entry.getClass()!=family.type() || !(entry instanceof BaseIntelPlugin intel) || !intel.isPlayerVisible() || intel.isHidden() || !open.add(intel))continue;
            var faction=intel.getFactionForUIColors();String name=intel.getSmallDescriptionTitle();
            if(name==null || name.isBlank())name=family.label();
            var place=publicLocation(intel);String status=intel.isEnding()?"公告即将结束":"已公开";
            if(intel instanceof OffensiveFleetIntel operation)status=outcome(operation);
            if(intel instanceof RebellionIntel rebellion) {
                var result=coop.compat.CoopNexTerminalCapture.rebellionResult(rebellion);
                if(result instanceof RebellionIntel.RebellionResult ending) status=switch(ending) {
                    case GOVERNMENT_VICTORY -> "政府镇压叛乱";
                    case REBEL_VICTORY -> "叛军夺取殖民地";
                    case MUTUAL_ANNIHILATION -> "双方同归于尽";
                    case TIME_EXPIRED -> "叛乱已超期";
                    case LIBERATED -> "殖民地已解放";
                    case DECIVILIZED -> "殖民地已衰落";
                    case OTHER -> "叛乱已结束";
                };
            }
            String detail=family.label();
            if(faction!=null)detail+=" · "+faction.getDisplayName();
            if(place!=null)detail+=" · "+place.getName();
            String id=keys.get(intel);
            if(id==null) {
                id=UUID.randomUUID().toString();refs.put(id,intel);keys.put(intel,id);
            }
            var card=CareerBoard.Card.of("worldBulletin."+id,10,name.length()>320?name.substring(0,320):name,
                    detail.length()>1500?detail.substring(0,1500):detail,"",place==null?"":place.getId(),status,id,List.of());
            found.add(new Bulletin(card,family.privateTarget()));
        }
        refs.entrySet().removeIf(e->{if(open.contains(e.getValue()))return false;keys.remove(e.getValue());return true;});
        current=List.copyOf(found);
    }
    List<CareerBoard.Card> cards(String actor) {
        if(host.equals(actor))return List.of();
        String affiliation=PersonalCommissions.forPlayer(sector,actor);
        boolean same=(affiliation==null || affiliation.isEmpty()?Factions.PLAYER:affiliation).equals(PlayerFactionStore.getPlayerFactionId());
        return current.stream().filter(b->!b.privateTarget() || same).map(Bulletin::card).toList();
    }
}
