package coop.combat;

import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.combat.CoopCombatAuthorityFrame.EntityState;
import coop.ui.CoopRemoteControlCanvas;
import java.awt.Color;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.lwjgl.util.vector.Vector2f;

/** Draws the authority's tactical frame directly in campaign coordinates. No local simulation. */
final class CoopRemoteTacticalMap {
    record Status(boolean linked, boolean committed, String battle, CoopCombatAuthorityFrame frame,
                  String player,float budget,List<String> roster,Map<String,Integer> costs,
                  Map<String,FleetMemberAPI> local,Set<String> deployed,int index,
                  EntityState pilot,String target,boolean auto,int group,String message) {}

    private static final Color WATER=new Color(9,19,30), PANEL=new Color(15,36,52),
            GRID=new Color(19,43,54), DIM=new Color(152,181,195), INK=new Color(218,241,248),
            OWN=new Color(79,235,197), ALLY=new Color(114,178,255), ALERT=new Color(255,195,88),
            FOE=new Color(254,110,94);
    private static final int RAIL=280, TOP=49, BOTTOM=104;
    private final CoopRemoteControlCanvas canvas;
    private boolean wide=true, pointer, chinese, initial, done;
    void deploymentPhase(boolean awaiting,boolean completed){initial=awaiting;done=completed;}
    private static String dp(float value){
        return value==(int)value?Integer.toString((int)value):Float.toString(value);
    }
    private float centerX,centerY,cx,cy,scale=1,mx,my,width,height;

    private record Point(String id,int x,int y,int side) {}
    private List<Point> points=List.of();
    void objectives(Map<String,Integer> markers){
        var next=new java.util.ArrayList<Point>();
        for(var e:markers.entrySet()){
            String key=e.getKey();
            int j=key.lastIndexOf(':'),i=key.lastIndexOf(':',j-1);
            if(i<=10 || !key.startsWith("objective:"))throw new IllegalArgumentException("objective identity");
            int x=Integer.parseInt(key.substring(i+1,j)),y=Integer.parseInt(key.substring(j+1));
            next.add(new Point(key,x,y,e.getValue()));
        }
        points=List.copyOf(next);
    }
    String nearestObjective(){
        var point=aim();
        if(point==null)return "";
        double min=Double.POSITIVE_INFINITY;
        String best="";
        for(var p:points){
            if(!inside(x(p.x),y(p.y),5))continue;
            double d=Math.hypot(p.x-point.x,p.y-point.y);
            if(d<min){min=d;best=p.id;}
            else if(d==min)best="";
        }
        return best;
    }

    CoopRemoteTacticalMap(CoopRemoteControlCanvas canvas) {this.canvas=canvas;}
    String label(String zh,String en) {return chinese?zh:en;}
    void toggleScale() {wide=!wide;}
    void pointer(float x,float y) {pointer=true;mx=x;my=y;}
    private boolean inside(float px,float py,float margin){
        return px>=RAIL+margin && px<=width-margin && py>=BOTTOM+margin && py<=height-TOP-margin;
    }
    Vector2f aim() {
        return pointer && inside(mx,my,0)?new Vector2f(cx+(mx-centerX)/scale,cy+(my-centerY)/scale):null;
    }
    boolean enemy(EntityState e) {
        return e.alive() && e.side()==CoopSharedCombatFrame.Side.HOSTILE
                && e.kind()==CoopSharedCombatFrame.EntityKind.SHIP;
    }
    String escort(CoopCombatAuthorityFrame frame,String own) {
        Vector2f point=aim();
        if(point==null)return "";
        String result="";
        double minimum=Double.MAX_VALUE;
        for(var e:frame.entities()){
            if(!e.alive() || e.side()!=CoopSharedCombatFrame.Side.FRIENDLY
                    || e.kind()!=CoopSharedCombatFrame.EntityKind.SHIP || e.entityId().equals(own))continue;
            if(!inside(x(e.x()),y(e.y()),0))continue;
            double d=Math.hypot(point.x-e.x(),point.y-e.y());
            if(d<minimum){result=e.entityId();minimum=d;}else if(d==minimum)result="";
        }
        return result;
    }
    String nearest(CoopCombatAuthorityFrame frame) {
        Vector2f point=aim();
        if (point==null) return "";
        String result="";
        double minimum=Double.MAX_VALUE;
        for (var e:frame.entities()) if (enemy(e)) {
            if(!inside(x(e.x()),y(e.y()),0))continue;
            double distance=Math.hypot(point.x-e.x(),point.y-e.y());
            if (distance<minimum) { result=e.entityId(); minimum=distance; } else if(distance==minimum)result="";
        }
        return result;
    }

    void paint(Status status) throws Exception {
        width=canvas.width(); height=canvas.height();
        if (!(width>=720 && height>=440)) throw new IllegalStateException("remote control area too small");
        canvas.begin();
        try {
            chinese=canvas.chinese();
            canvas.fill(0,0,width,height,WATER);
            scene(status);
            roster(status);
            controls(status);
        } finally {canvas.end();}
    }

    private float x(float v) {return centerX+(v-cx)*scale;}
    private float y(float v) {return centerY+(v-cy)*scale;}

    private void scene(Status s) {
        float w=width-RAIL,h=height-TOP-BOTTOM;
        centerX=RAIL+w/2;centerY=BOTTOM+h/2;
        for (int dx=0;dx<w;dx+=56) canvas.line(RAIL+dx,BOTTOM,RAIL+dx,height-TOP,GRID);
        for (int dy=0;dy<h;dy+=56) canvas.line(RAIL,BOTTOM+dy,width,BOTTOM+dy,GRID);
        if (s.frame==null || !s.committed || !s.linked) {
            var msg=!s.linked?label("连接已中断，等待房主确认","Link interrupted. Waiting for authority"):
                    !s.committed?label("等待战斗确认，舰队尚未部署","Preparing battle. No deployment yet"):
                    label("等待首帧，收到后开放部署","Waiting for first frame to deploy");
            canvas.text(RAIL+24,centerY,w-40,msg,ALERT);
            return;
        }
        cx=cy=0;
        float spanX=2000,spanY=2000;
        if (s.pilot!=null && !wide) {
            cx=s.pilot.x();cy=s.pilot.y();
            scale=Math.min(w,h)/3200;
        } else {
            for (var e:s.frame.entities()) if (e.kind()==CoopSharedCombatFrame.EntityKind.SHIP) {
                spanX=Math.max(spanX,Math.abs(e.x()));
                spanY=Math.max(spanY,Math.abs(e.y()));
            }
            for(var p:points){
                spanX=Math.max(spanX,Math.abs((float)p.x));
                spanY=Math.max(spanY,Math.abs((float)p.y));
            }
            scale=.45f*Math.min(w/spanX,h/spanY);
        }
        for(var p:points){
            float px=x(p.x),py=y(p.y);
            if(!inside(px,py,5))continue;
            var ink=p.side==0?ALLY:p.side==1?FOE:ALERT;
            canvas.line(px-5,py,px,py+5,ink);canvas.line(px,py+5,px+5,py,ink);
            canvas.line(px+5,py,px,py-5,ink);canvas.line(px,py-5,px-5,py,ink);
        }
        for (var beam:s.frame.beams())
            canvas.line(x(beam.fromX()),y(beam.fromY()),x(beam.toX()),y(beam.toY()),new Color(beam.rgba(),false));
        for (var ship:s.frame.entities()) {
            float x=x(ship.x()),y=y(ship.y());
            if (!inside(x,y,0) || !ship.alive()) continue;
            Color color=s.player.equals(ship.ownerPlayerId())?OWN:switch(ship.side()) {
                case FRIENDLY -> ALLY;
                case HOSTILE -> FOE;
                case NEUTRAL -> DIM;
            };
            if (ship.kind()!=CoopSharedCombatFrame.EntityKind.SHIP) {
                float radius=ship.kind()==CoopSharedCombatFrame.EntityKind.PROJECTILE?1:2;
                canvas.fill(x-radius,y-radius,2*radius,2*radius,color);
                continue;
            }
            double yaw=Math.toRadians(ship.facing());
            float dx=(float)Math.cos(yaw),dy=(float)Math.sin(yaw);
            for (int i:new int[]{-1,1}) {
                float ax=x-dx*6+i*dy*6,ay=y-dy*6-i*dx*6;
                canvas.line(x+dx*9,y+dy*9,ax,ay,color);
                canvas.line(ax,ay,x-2*dx,y-2*dy,color);
            }
            canvas.fill(x-10,y-12,20*ship.hullFraction(),2,color);
            canvas.fill(x-10,y-15,20*ship.fluxLevel(),2,ALLY);
            if (ship.shieldActive()) {
                double start=Math.toRadians(ship.shieldFacing()-.5*ship.shieldArc());
                double step=Math.toRadians(ship.shieldArc())/16d;
                for (int i=0;i<16;i++) {
                    double r=start+i*step;
                    canvas.line(x+13*(float)Math.cos(r),y+13*(float)Math.sin(r),
                            x+13*(float)Math.cos(r+step),y+13*(float)Math.sin(r+step),ALLY);
                }
            }
            if (s.pilot==ship || s.target.equals(ship.entityId())) {
                canvas.text(x-22,y+34,145,ship.displayName(),s.pilot==ship?OWN:ALERT);
                if (s.pilot==ship && pointer) canvas.line(x,y,mx,my,new Color(79,235,197,72));
                if (s.target.equals(ship.entityId())) {
                    canvas.line(x-17,y+16,x-17,y-18,ALERT);
                    canvas.line(x+17,y+16,x+17,y-18,ALERT);
                }
            }
        }
        if (pointer) {
            canvas.line(mx-6,my,mx+6,my,INK);
            canvas.line(mx,my-6,mx,my+6,INK);
        }
    }

    private void roster(Status s) {
        canvas.fill(0,BOTTOM,RAIL,height-TOP-BOTTOM,PANEL);
        canvas.text(18,height-68,250,label("本人舰队","Your fleet"),INK);
        canvas.text(18,height-90,250,label("共享可用部署点  ","Shared DP left  ")+dp(s.budget)+" / 600",OWN);
        int visible=(int)((height-BOTTOM-140)/32);
        int offset=(s.index/visible)*visible;
        for (int i=offset;i<s.roster.size() && i<offset+visible;i++) {
            String id=s.roster.get(i);
            var name=s.local.get(id).getShipName();
            boolean admitted=s.deployed.contains(id);
            float cost=admitted?0f:s.local.get(id).getDeploymentPointsCost();
            boolean valid=Float.isFinite(cost)&&cost>=0&&(int)Math.ceil(cost)==s.costs.get(id);
            float y=height-126-32*(i-offset);
            if (s.index==i) canvas.fill(8,y-19,RAIL-16,27,new Color(34,71,92));
            canvas.text(19,y,181,(i+1)+"   "+(name==null||name.isBlank()?id:name),admitted?OWN:INK);
            canvas.text(206,y,60,admitted?label("已部署","In play"):valid?dp(cost)+" DP":"?",
                    admitted?OWN:!valid||cost>s.budget?ALERT:DIM);
        }
        canvas.text(18,BOTTOM+26,244,(s.index+1)+" / "+s.roster.size()+"    "+label("上 / 下  选择舰船","Up / Down  Select ship"),DIM);
    }

    private void controls(Status s) {
        canvas.fill(0,height-TOP,width,TOP,PANEL);
        canvas.text(18,height-17,RAIL-25,label("战斗控制","Combat control")+"    "+s.battle.substring(Math.max(0,s.battle.length()-12)),INK);
        String state=!s.linked?label("已断线","Disconnected"):!s.committed?label("待确认","Preparing"):
                s.frame==null?label("待同步","Waiting for sync"):label("同步帧 ","Tick ")+s.frame.authorityTick();
        canvas.text(RAIL+14,height-17,154,state,s.linked?OWN:ALERT);
        if (s.pilot!=null)
            canvas.text(RAIL+166,height-17,width-RAIL-174,(s.auto?label("自动","Auto"):label("手动","Manual"))
                    +"   "+label("武器组 ","Group ")+(s.group+1)+"   "+label("舰体 ","Hull ")+Math.round(s.pilot.hullFraction()*100)
                    +"%   "+label("幅能 ","Flux ")+Math.round(s.pilot.fluxLevel()*100)+"%",OWN);
        canvas.fill(0,0,width,BOTTOM,WATER);
        canvas.text(18,94,width-34,s.message.isEmpty()?label("部署以房主确认的本舰回执为准","Only a receipt for your ship confirms deployment"):s.message,ALERT);
        if(initial){
            canvas.text(18,69,width-34,done?label("清单已确认，等待房主开战","Roster confirmed. Waiting for host"):
                    label("Enter  逐舰部署    F  确认本人实派清单","Enter  deploy selected ship     F  confirm your deployed ships"),INK);
            canvas.text(18,46,width-34,label("上 / 下  选择舰船    开战后可接管本人舰船","Up / Down  select ship     Pilot your ships after start"),DIM);
            return;
        }
        canvas.text(18,69,width-34,label("Enter  部署或接管     Tab  远近切换     R  锁定光标附近目标     U  自动驾驶",
                "Enter  deploy or pilot      Tab  zoom      R  target near cursor      U  autopilot"),INK);
        canvas.text(18,46,width-34,label("按战斗绑定操船     左键开火     右键护盾     1-7 武器组     V 排幅     F 系统",
                "Flight bindings     LMB fire     RMB shield     1-7 weapon group     V vent     F system"),DIM);
        canvas.text(18,23,width-34,label("Ins 支援  J 搜索  K 攻击  H 护航  F8 规避  F6 占点  F7 防守  Shift+退格 撤",
                "Ins support  J search  K engage  H escort  F8 avoid  F6 take  F7 defend  Shift+Backspace retreat"),DIM);
    }
}
