package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import com.fs.starfarer.api.impl.campaign.missions.academy.GABuyArtifact;
import com.fs.starfarer.api.impl.campaign.missions.academy.GARansomResearcher;
import com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers;
import com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathBaseIntel;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD.RaidDangerLevel;
import coop.campaign.CoopMarketIds;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;

/** Stock GABA/GARR custom objectives at the original contact's port. The Church ransom has no raid option. */
enum AcademyContactRaid {
    ARTIFACT_PIRATE("gaBA", "PIRATE", "突袭海盗，夺回研究物品"),
    ARTIFACT_PATHER("gaBA", "PATHER", "突袭左径，夺回研究物品"),
    RESCUE_PIRATE("gaRR", "PIRATE", "突袭海盗，救回被绑架的研究员"),
    UMBRA_AGENT("sdtu", "UMBRA", "从乌姆布拉接出狮卫队的双面特工"),
    VIRENS_COMPOUND("lke", "MAZALOT", "突袭马扎洛特的维伦斯据点"),
    OLINADU_RELIC("bffi", "OLINADU", "从梅内斯的原庄园夺取伪造圣物"),
    FALSE_IDOLS_STATION("bffi", "PATHER", "夺取左径站的档案并摧毁纳米锻炉"),
    KANTA_ZAL("gaATG", "kantas_den", "派遣陆战队从坎塔巢穴救出扎尔"),
    EPIPHANY_LOKE("gaATG", "epiphany", "派遣陆战队从 Epiphany 带回克隆人洛克");

    static final String KIND = "ACADEMY_CONTACT_RAID";
    static final String REVOKE = "ACADEMY_CONTACT_RAID_REVOKE";
    static boolean validRevocation(String id,String item,String site,int quantity) {
        return valid(item,site,quantity) && id.matches("academy\\.raid\\.[a-f0-9-]{36}\\.cancel");
    }
    static CareerTransfers.Effect revocation(CareerTransfers.Effect original) {
        return new CareerTransfers.Effect(original.id()+".cancel",original.player(),REVOKE,original.item(),original.payload(),1);
    }
    final String mission, variation, label;
    AcademyContactRaid(String mission, String variation, String label) {
        this.mission = mission;
        this.variation = variation;
        this.label = label;
    }

    float difficulty() {
        return switch (this) {
            case RESCUE_PIRATE -> GARansomResearcher.RAID_DIFFICULTY;
            case UMBRA_AGENT -> TheUsurpers.EXTACT_AGENT_RAID_DIFFICULTY;
            case VIRENS_COMPOUND -> 250f;
            case OLINADU_RELIC -> 100f;
            case FALSE_IDOLS_STATION -> 200f;
            case KANTA_ZAL -> GAAtTheGates.KANTA_RAID_DIFFICULTY;
            case EPIPHANY_LOKE -> GAAtTheGates.COTTON_RAID_DIFFICULTY;
            default -> GABuyArtifact.RAID_DIFFICULTY;
        };
    }
    int experience() {
        return switch (danger()) {
            case EXTREME -> 5000;
            case HIGH, MEDIUM -> 3000;
            default -> 2000;
        };
    }
    RaidDangerLevel danger() {
        return switch (this) {
            case UMBRA_AGENT, VIRENS_COMPOUND, FALSE_IDOLS_STATION -> RaidDangerLevel.HIGH;
            case OLINADU_RELIC -> RaidDangerLevel.MEDIUM;
            case KANTA_ZAL, EPIPHANY_LOKE -> RaidDangerLevel.EXTREME;
            default -> RaidDangerLevel.MINIMAL;
        };
    }
    String address(SectorEntityToken site) {
        return this == FALSE_IDOLS_STATION ? CoopMarketIds.address(site.getMarket()) : site.getId();
    }
    SectorEntityToken resolve(SectorAPI sector, String address) {
        if (this != FALSE_IDOLS_STATION) return sector.getEntityById(address);
        var market = CoopMarketIds.market(sector, address);
        return market == null ? null : market.getPrimaryEntity();
    }
    boolean validTarget(SectorAPI sector, SectorEntityToken site) {
        if (!validSite(sector, site)) return false;
        var market = site.getMarket();
        return switch (this) {
            case UMBRA_AGENT -> "umbra".equals(market.getId()) && Factions.PIRATES.equals(market.getFactionId());
            case VIRENS_COMPOUND -> "mazalot".equals(market.getId()) && sector.getEconomy()!=null
                    && sector.getEconomy().getMarket(market.getId())==market;
            case OLINADU_RELIC -> "olinadu".equals(market.getId()) && Factions.PERSEAN.equals(market.getFactionId())
                    && sector.getEconomy()!=null && sector.getEconomy().getMarket(market.getId())==market;
            case FALSE_IDOLS_STATION -> market.isHidden() && Factions.LUDDIC_PATH.equals(market.getFactionId())
                    && sector.getIntelManager() != null && sector.getIntelManager().getIntel(LuddicPathBaseIntel.class).stream()
                            .anyMatch(i -> i instanceof LuddicPathBaseIntel base && !base.isEnding() && !base.isEnded()
                                    && base.getEntity() == site && base.getMarket() == market);
            case KANTA_ZAL, EPIPHANY_LOKE -> variation.equals(market.getId()) && sector.getEconomy() != null
                    && sector.getEconomy().getMarket(variation) == market;
            default -> true;
        };
    }

    static AcademyContactRaid named(String item) {
        for (var raid : values()) if (raid.name().equals(item)) return raid;
        return null;
    }

    static AcademyContactRaid forMission(BaseHubMission hub, Object variation) {
        if (variation == null) return null;
        String id = hub.getClass() == GABuyArtifact.class ? "gaBA" :
                hub.getClass() == GARansomResearcher.class ? "gaRR" : "";
        for (var raid : values()) if (raid.mission.equals(id) && raid.variation.equals(variation.toString())) return raid;
        return null;
    }

    static boolean validSite(SectorAPI sector, SectorEntityToken site) {
        if (site == null || !site.isAlive() || site.getId() == null || sector.getEntityById(site.getId()) != site) return false;
        var market = site.getMarket();
        return market != null && market.isInEconomy() && market.getPrimaryEntity() == site;
    }
    static boolean valid(String item, String site, int qty) {
        return named(item) != null && qty == 1 && site != null && !site.isBlank() && site.length() <= 160;
    }
}
