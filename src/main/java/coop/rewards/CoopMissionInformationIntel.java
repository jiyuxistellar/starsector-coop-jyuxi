package coop.rewards;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.BaseIntelPlugin;
import com.fs.starfarer.api.ui.SectorMapAPI;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import java.util.LinkedHashSet;
import java.util.Set;

/** Read-only information, never a second native task, loot source or completion script. */
public final class CoopMissionInformationIntel extends BaseIntelPlugin {
    private String key,title,targetId,targetName,sourceName,description,locationId;
    public CoopMissionInformationIntel(String key,String title,String targetId,String targetName,String sourceName,String description,String locationId){this.key=key;this.title=title;this.targetId=targetId;this.targetName=targetName;this.sourceName=sourceName;this.description=description;this.locationId=locationId;}
    public String key(){return key;}
    @Override public String getName(){return "联合情报 · "+title;}
    @Override public String getIcon(){return Global.getSettings().getSpriteName("intel","discovered_entity");}
    @Override public void createIntelInfo(TooltipMakerAPI info,ListInfoMode mode){info.addPara(getName(),0);}
    @Override public void createSmallDescription(TooltipMakerAPI info,float width,float height){info.addPara("情报提供者："+sourceName,0);info.addPara("目标位置："+targetName,10);if(description!=null&&!description.isBlank())info.addPara(description,10);info.addPara("这是队友共享的位置情报；若本地尚未生成目标，地图先标记所在星系。交易费用、任务物品和原生任务仍由接取者处理。",10);}
    @Override public SectorEntityToken getMapLocation(SectorMapAPI map){var sector=Global.getSector();if(sector==null)return null;var target=sector.getEntityById(targetId);if(target!=null)return target;
        if(locationId!=null&&sector.getStarSystems()!=null)for(var system:sector.getStarSystems())if(locationId.equals(system.getId()))return system.getCenter();
        return null;}
    @Override
    public Set<String> getIntelTags(SectorMapAPI map) {
        // The native EventsPanel adds its current New and Important filters to this set.
        Set<String> tags = new LinkedHashSet<>();
        tags.add(Tags.INTEL_EXPLORATION);
        return tags;
    }
}
