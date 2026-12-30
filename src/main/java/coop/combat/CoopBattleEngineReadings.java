package coop.combat;

import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.BattleCreationContext;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import coop.fleet.CoopMirrorTags;
import coop.util.CoopLog;
import org.lwjgl.util.vector.Vector2f;
import java.util.Objects;

/** Read-only access to native campaign and combat state, with the original fallbacks for absent game data. */
final class CoopBattleEngineReadings {
    private CoopBattleEngineReadings() {}

    static GameState currentGameState() {
        try {
            GameState state=Global.getCurrentState();
            return state==null ? GameState.CAMPAIGN : state;
        } catch (RuntimeException | LinkageError ex) {
            return GameState.CAMPAIGN;
        }
    }

    /**
     * Is this client's own campaign clock stopped? Read live off the sector rather than off the
     * shared-pause coordinator on purpose: what matters to a host-pushed encounter is whether the
     * world the guest is looking at is moving, and on the guest that is the applied host snapshot
     * (the guest never drives {@code setPaused} from its own intent). An unreadable clock counts as
     * paused, so the failure is a late encounter rather than an unasked-for one.
     */
    static boolean isCampaignPaused(SectorAPI sector) {
        try {
            return sector.isPaused();
        } catch (RuntimeException | LinkageError ex) {
            return true;
        }
    }

    static boolean isDialogOpen(SectorAPI sector) {
        try {
            CampaignUIAPI ui = sector.getCampaignUI();
            return ui != null && (ui.isShowingDialog() || ui.getCurrentInteractionDialog() != null);
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    static CampaignFleetAPI playerFleetOrNull(SectorAPI sector) {
        try {
            return sector.getPlayerFleet();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    static String currentLocationName() {
        try {
            return fleetLocationName(Global.getSector().getPlayerFleet());
        } catch (RuntimeException | LinkageError ex) {
            return "";
        }
    }

    static String fleetLocationName(CampaignFleetAPI fleet) {
        try {
            LocationAPI location = fleet == null ? null : fleet.getContainingLocation();
            return location == null ? "" : Objects.toString(location.getName(), "");
        } catch (RuntimeException | LinkageError ex) {
            return "";
        }
    }

    static String describeEnemy(CombatEngineAPI engine) {
        try {
            BattleCreationContext context = engine.getContext();
            CampaignFleetAPI other = context == null ? null : context.getOtherFleet();
            if (other == null) {
                return "";
            }
            String name = safeName(other);
            String faction = other.getFaction() == null ? "" : other.getFaction().getDisplayName();
            return faction == null || faction.isEmpty() ? name : faction + " " + name;
        } catch (RuntimeException | LinkageError ex) {
            return "";
        }
    }

    static String safeName(CampaignFleetAPI fleet) {
        try {
            String name = fleet.getName();
            return name == null ? "" : name;
        } catch (RuntimeException | LinkageError ex) {
            return "";
        }
    }

    /** The guest's local mirror of a host fleet, matched on the {@code $coopNpcFleetId} tag. */
    static CampaignFleetAPI findNpcMirror(SectorAPI sector, String coopFleetId) {
        if (sector == null || coopFleetId == null || coopFleetId.isEmpty()) return null;
        var station=CoopStationFleetIdentity.resolve(sector,coopFleetId);
        if(station!=null)return station;
        try {
            var locations=sector.getAllLocations();
            if (locations!=null) for (LocationAPI location : locations) {
                if (location == null) {
                    continue;
                }
                CampaignFleetAPI match = mirrorInLocation(location, coopFleetId);
                if (match != null) return match;
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleEngineReadings.class, "Coop mirror lookup failed for " + coopFleetId, ex);
        }
        try{return coop.campaign.CoopExplorationDefenders.resolve(sector,coopFleetId);}
        catch(RuntimeException | LinkageError ex){return null;}
    }

    private static CampaignFleetAPI mirrorInLocation(LocationAPI location, String id) {
        var fleets=location.getFleets();
        if(fleets==null)return null;
        for (CampaignFleetAPI fleet : fleets) {
            if (fleet != null && id.equals(mirrorCoopFleetId(fleet))) return fleet;
        }
        return null;
    }

    static String mirrorCoopFleetId(CampaignFleetAPI fleet) {
        try {
            return readMirrorId(fleet);
        } catch (RuntimeException | LinkageError ex) {
            return "";
        }
    }

    static String readMirrorId(CampaignFleetAPI fleet) {
        String defender=coop.campaign.CoopExplorationDefenders.id(fleet);if(!defender.isBlank())return defender;
        String stationId=CoopStationFleetIdentity.id(fleet);if(!stationId.isBlank())return stationId;
        MemoryAPI memory = fleet.getMemoryWithoutUpdate();
        if (memory == null || !memory.contains(CoopMirrorTags.NPC_MIRROR_TAG)) return "";
        Object value = memory.get(CoopMirrorTags.NPC_MIRROR_TAG);
        if(value==null || value.toString().isBlank())throw new IllegalStateException("Missing NPC mirror identity");
        return value.toString();
    }

    static long elapsedMillis(CombatEngineAPI engine) {
        try {
            return (long) (engine.getTotalElapsedTime(false) * 1000f);
        } catch (RuntimeException | LinkageError ex) {
            return 0L;
        }
    }

    static CoopBattleStatus.ShipState stateOf(ShipAPI ship) {
        try {
            if (!ship.isAlive()) {
                return CoopBattleStatus.ShipState.DESTROYED;
            }
            if (ship.isHulk()) {
                return CoopBattleStatus.ShipState.DISABLED;
            }
        } catch (RuntimeException | LinkageError ex) {
            return CoopBattleStatus.ShipState.ALIVE;
        }
        return CoopBattleStatus.ShipState.ALIVE;
    }

    static String safeShipId(ShipAPI ship) {
        try {
            String id = ship.getId();
            return id == null ? "" : id;
        } catch (RuntimeException | LinkageError ex) {
            return "";
        }
    }

    static String shipDisplayName(ShipAPI ship) {
        try {
            String name = ship.getName();
            if (name != null && !name.isEmpty()) {
                return name;
            }
        } catch (RuntimeException | LinkageError ex) {
            // fall through to the hull id
        }
        return hullIdOf(ship);
    }

    static String hullIdOf(ShipAPI ship) {
        try {
            return ship.getHullSpec() == null || ship.getHullSpec().getHullId() == null
                    ? "" : ship.getHullSpec().getHullId();
        } catch (RuntimeException | LinkageError ex) {
            return "";
        }
    }

    static float safeHullLevel(ShipAPI ship) {
        try {
            return ship.getHullLevel();
        } catch (RuntimeException | LinkageError ex) {
            return 0f;
        }
    }

    static float safeFluxLevel(ShipAPI ship) {
        try {
            return ship.getFluxLevel();
        } catch (RuntimeException | LinkageError ex) {
            return 0f;
        }
    }

    /**
     * Low-rate observer telemetry only. This is not yet the shared-combat authoritative snapshot
     * stream; that path needs a dedicated latest-wins datagram and must be applied by a combat plugin.
     */
    static CombatTransform safeCombatTransform(ShipAPI ship) {
        try {
            Vector2f location = ship.getLocation();
            Vector2f velocity = ship.getVelocity();
            float facing = ship.getFacing();
            float angularVelocity = ship.getAngularVelocity();
            if (location == null || velocity == null
                    || !Float.isFinite(location.x) || !Float.isFinite(location.y)
                    || !Float.isFinite(velocity.x) || !Float.isFinite(velocity.y)
                    || !Float.isFinite(facing) || !Float.isFinite(angularVelocity)) {
                return CombatTransform.unavailable();
            }
            return new CombatTransform(true, location.x, location.y,
                    velocity.x, velocity.y, facing, angularVelocity);
        } catch (RuntimeException | LinkageError ex) {
            return CombatTransform.unavailable();
        }
    }

    record CombatTransform(boolean available, float x, float y, float velocityX,
                                   float velocityY, float facing, float angularVelocity) {
        static CombatTransform unavailable() {
            return new CombatTransform(false, 0f, 0f, 0f, 0f, 0f, 0f);
        }
    }
}
