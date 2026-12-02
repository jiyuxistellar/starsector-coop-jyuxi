package coop.ui;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.intel.BaseIntelPlugin;
import com.fs.starfarer.api.ui.*;
import coop.compat.*;
import coop.util.CoopLog;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.*;

/** Transient command UI removed around saves; native asset and request state lives in Sector data. */
public final class CoopNexerelinCommandIntel extends BaseIntelPlugin {
    public static final String NAME="联机势力操作";
    private static volatile CoopNexCommandChannel source;
    private record Button(String kind,String owner,String id) { }
    public static void setSource(CoopNexCommandChannel channel){source=channel;}
    public static void clearSource(){source=null;}
    public static void ensureRegistered(SectorAPI sector){
        try{if(sector==null||sector.getIntelManager()==null)return;var manager=sector.getIntelManager();if(manager.getIntel(CoopNexerelinCommandIntel.class).isEmpty())manager.addIntel(new CoopNexerelinCommandIntel(),true);}
        catch(RuntimeException|LinkageError ex){CoopLog.warn(CoopNexerelinCommandIntel.class,"Nex command UI unavailable",ex);}
    }
    public static void remove(SectorAPI sector){try{if(sector!=null&&sector.getIntelManager()!=null)for(var intel:List.copyOf(sector.getIntelManager().getIntel(CoopNexerelinCommandIntel.class)))sector.getIntelManager().removeIntel(intel);}catch(RuntimeException|LinkageError ex){CoopLog.warn(CoopNexerelinCommandIntel.class,"Nex command UI removal failed",ex);}}
    @Override public String getName(){return NAME;}
    @Override public String getIcon(){return null;}
    @Override public boolean isEnded(){return false;}
    @Override public boolean isEnding(){return false;}
    @Override public boolean shouldRemoveIntel(){return false;}
    @Override public boolean isHidden(){return source==null;}
    @Override public boolean hasLargeDescription(){return true;}
    @Override public boolean hasSmallDescription(){return false;}
    @Override public Set<String> getIntelTags(SectorMapAPI map){Set<String> tags=super.getIntelTags(map);tags.add(CoopSessionIntel.TAG_COOP);return tags;}
    private static void button(TooltipMakerAPI info,String label,String kind,String owner,String id){info.addButton(label,new Button(kind,owner,id),440,24,6);}
    @Override public void createLargeDescription(CustomPanelAPI panel,float width,float height){
        TooltipMakerAPI info=panel.createUIElement(width,height,true);CoopNexCommandChannel channel=source;
        info.addPara("本页操作主机原生势力、部队与行动。费用和收益属于主机资产；客机独立势力与个人资源尚未接入。",8);
        if(channel==null)info.addPara("等待联机。",8);
        else {
            if(!channel.problem().isEmpty())info.addPara(channel.problem(),8);
            info.addPara("已保存的行动结束记录",12);
            var events=channel.events();
            if(events.isEmpty())info.addPara("尚无已采集的结束记录。",4);
            for(int i=events.size()-1;i>=Math.max(0,events.size()-48);i--){var event=events.get(i);info.addPara(event.label()+" / "+event.id()+" / "+event.result(),6);}
            info.addPara("此处保存主机事件结果供断线后查阅；资源结算以原生资产为准。",4);
            info.addPara("操作回执（等待请求优先）",12);
            List<Receipt> rows=new ArrayList<>(channel.receipts());rows.sort(Comparator.comparingInt((Receipt r)->r.status()==Status.WAITING?0:1).thenComparing(Comparator.comparingLong(Receipt::revision).reversed()));
            for(Receipt r:rows.subList(0,Math.min(48,rows.size()))) {
                info.addPara(channel.playerName(r.owner())+" / "+status(r.status())+" / "+r.offer().label(),10);info.addPara(r.detail(),4);
                if(channel.host()&&r.status()==Status.WAITING){button(info,"批准执行","APPROVE",r.owner(),r.id());button(info,"拒绝","REJECT",r.owner(),r.id());}
                if(channel.host()&&r.status()==Status.UNCERTAIN)button(info,"已在原生界面核对，解除此资产限制","REVIEW",r.owner(),r.id());
            }
            info.addPara("可用原生命令",14);
            for(Offer o:channel.offers()){info.addPara(o.label(),10);info.addPara(o.effects(),4);button(info,channel.host()?"确认执行此操作":"请求主机执行","REQUEST","",o.id());}
        }
        panel.addUIElement(info).inTL(0,0);
    }
    public static String status(Status s){return switch(s){case WAITING->"等待确认";case RUNNING->"执行中";case APPLIED->"已执行";case REJECTED->"已拒绝";case UNCERTAIN->"须核对";case REVIEWED->"已核对";};}
    @Override public boolean doesButtonHaveConfirmDialog(Object id){return id instanceof Button b&&!b.kind().equals("REJECT");}
    @Override public void createConfirmationPrompt(Object id,TooltipMakerAPI info){info.addPara(id instanceof Button b&&b.kind().equals("REVIEW")?"请先核对主机原生事件与库存。解除限制不会重新执行，也不会回滚已发生的结果。":"确认操作主机原生资产？费用、损耗与收益由主机承担；联盟投票提交后仍可能需要主机原生界面表态。",8);}
    @Override public void buttonPressConfirmed(Object id,IntelUIAPI ui){
        try{CoopNexCommandChannel c=source;if(c==null||!(id instanceof Button b))return;
            switch(b.kind()){case "REQUEST"->c.request(b.id());case "APPROVE"->c.decide(b.owner(),b.id(),true);case "REJECT"->c.decide(b.owner(),b.id(),false);case "REVIEW"->c.reviewed(b.owner(),b.id());default->throw new IllegalArgumentException("unknown UI command");}
        }catch(RuntimeException|LinkageError ex){CoopLog.warn(CoopNexerelinCommandIntel.class,"Nex command UI action failed",ex);}finally{ui.updateUIForItem(this);}
    }
}
