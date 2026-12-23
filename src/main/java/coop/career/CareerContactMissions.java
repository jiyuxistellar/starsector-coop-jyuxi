package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.missions.PirateSystemBounty;
import com.fs.starfarer.api.impl.campaign.missions.SpySatDeployment;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;

enum CareerContactMissions {
    PIRATE_BOUNTY("psb","海盗星系赏金","contactPirateBounty","ACCEPT_PSB"),
    MILITARY_SYSTEM_BOUNTY("nex_msb","区域军事赏金","contactMilitarySystemBounty","ACCEPT_NEX_MSB"),
    SPY_SATELLITE(NativeSpySatDeployment.SPEC,"部署间谍卫星","contactSpySatellite","ACCEPT_SSAT"),
    RUINS_DATA_SWAP("rdsm", "遗迹数据交换", "contactRuinsDataSwap", "ACCEPT_RDSM"),
    SECRET_OUTPOST("rsom", "突袭秘密前哨", "contactSecretOutpost", "ACCEPT_RSOM"),
    PILGRIM_TRANSPORT("lpt", "运送卢德朝圣者", "", "ACCEPT_LPT"),
    ANGRY_VIP_TRANSPORT("avipt", "运送不满的贵宾", "", "ACCEPT_AVIPT");

    final String spec, title, report, choice;

    CareerContactMissions(String spec,String title,String report,String choice) {
        this.spec=spec;
        this.title=title;
        this.report=report;
        this.choice=choice;
    }

    static CareerContactMissions bySpec(String id) {
        for (var type:values()) if (type.spec.equals(id)) return type;
        return null;
    }

    static CareerContactMissions of(Object mission) {
        if (CoopRegionalBounties.originalOffer(mission)) return bySpec(((BaseHubMission)mission).getMissionId());
        if (NativeSpySatDeployment.exact(mission)) return SPY_SATELLITE;
        if (NativePassengerContracts.contactMission(mission)) return bySpec(((BaseHubMission)mission).getMissionId());
        return null;
    }

    boolean globalReference() { return this == RUINS_DATA_SWAP || this == SECRET_OUTPOST; }

    boolean barOnly() { return report.isEmpty(); }

    String proof(BaseHubMission mission) {
        return switch(this) {
            case PIRATE_BOUNTY, MILITARY_SYSTEM_BOUNTY -> CoopRegionalBounties.offerProof(mission);
            case SPY_SATELLITE -> NativeSpySatDeployment.offerProof(mission);
            case RUINS_DATA_SWAP, SECRET_OUTPOST, PILGRIM_TRANSPORT, ANGRY_VIP_TRANSPORT -> NativePassengerContracts.contactProof(com.fs.starfarer.api.Global.getSector(), mission);
        };
    }

    String detail(BaseHubMission mission) {
        return switch(this) {
            case PIRATE_BOUNTY, MILITARY_SYSTEM_BOUNTY -> CoopRegionalBounties.offerDetail(mission);
            case SPY_SATELLITE -> NativeSpySatDeployment.offerDetail(mission);
            case RUINS_DATA_SWAP, SECRET_OUTPOST, PILGRIM_TRANSPORT, ANGRY_VIP_TRANSPORT -> NativePassengerContracts.contactDetail(mission);
        };
    }

    boolean started(SectorAPI sector,BaseHubMission mission) {
        if (!sector.getIntelManager().hasIntel(mission)) return false;
        return switch(this) {
            case PIRATE_BOUNTY, MILITARY_SYSTEM_BOUNTY -> CoopRegionalBounties.activeContact(sector,(PirateSystemBounty)mission)
                    && sector.getListenerManager().hasListener(mission);
            case SPY_SATELLITE -> NativeSpySatDeployment.target(sector,(SpySatDeployment)mission)!=null;
            case RUINS_DATA_SWAP, SECRET_OUTPOST, PILGRIM_TRANSPORT, ANGRY_VIP_TRANSPORT -> NativePassengerContracts.contactStarted(sector, mission);
        };
    }
}
