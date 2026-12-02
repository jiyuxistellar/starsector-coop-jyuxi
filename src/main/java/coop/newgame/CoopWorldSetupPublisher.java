package coop.newgame;

import com.fs.starfarer.api.Global;
import coop.compat.CoopNexWorldgenProfile;
import coop.config.CoopNexWorldgenData;
import coop.net.CoopConnectionRole;
import coop.net.CoopNetStartupConfig;
import org.json.JSONObject;

/** Captured on the game thread once per loaded campaign, then served without Global/IO reads. */
public final class CoopWorldSetupPublisher {
    private CoopWorldSetupPublisher(){}
    public static CoopWorldSetupExchange capture(){
        try{
            var cfg=CoopNetStartupConfig.fromSystemProperties();
            if(cfg.role()!=CoopConnectionRole.HOST)return null;
            var invite=Global.getSettings().readJSONFromCommon(CoopWorldSetupExchange.FILE,true);
            if(invite.getInt("port")!=cfg.port()||!invite.getString("passwordHash").equals(CoopWorldSetupExchange.revision(cfg.password()))
                    ||System.currentTimeMillis()-invite.getLong("createdAt")>86400000L)return null;
            var out=new JSONObject().put("coreVersion",coop.build.CoopBuildInfo.VERSION)
                    .put("seed",Global.getSector().getSeedString()).put("sectorSize",CoopWorldSettings.currentSectorSize())
                    .put("starAge",CoopWorldSettings.currentSectorAge()).put("campaignId",coop.seed.CoopSeedSync.currentCampaignId());
            boolean nex=Global.getSettings().getModManager().isModEnabled("nexerelin");
            String profile=CoopNexWorldgenProfile.handshakeValue(Global.getSector());
            if(nex&&profile.startsWith("UNAVAILABLE:"))return new CoopWorldSetupExchange(invite.getString("ticket"),out.put("ready",false).put("message","房主旧档缺少完整开局记录，请房主使用新版本新建战役后重试").toString());
            out.put("ready",true);
            out.put("nexWorldgen",nex?CoopNexWorldgenData.parse(profile).encode():"");
            return new CoopWorldSetupExchange(invite.getString("ticket"),out.toString());
        }catch(Exception|LinkageError ex){return null;}
    }
}
