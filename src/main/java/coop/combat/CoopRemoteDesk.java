package coop.combat;

import com.fs.starfarer.api.campaign.SectorAPI;

/** A campaign overlay owned by this seat. Never a stand-in for an RC8 battle. */
interface CoopRemoteDesk {
    boolean open(SectorAPI sector);
    boolean ready();
    boolean valid();
    boolean commit();
    void close();
}
