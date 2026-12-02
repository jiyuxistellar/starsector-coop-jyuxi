package coop.campaign;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.testing.CoopD11CMFixtures.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DJHiddenStorageTest {
 @Test void storageMarketOutsideEconomyIsFoundThroughItsStation(){var market=api(MarketAPI.class,(m,a)->m.equals("getId")?"abandoned-storage":null);var station=api(SectorEntityToken.class,(m,a)->m.equals("getMarket")?market:null);var location=api(LocationAPI.class,(m,a)->m.equals("getAllEntities")?List.of(station):null);var sector=api(SectorAPI.class,(m,a)->m.equals("getAllLocations")?List.of(location):null);assertSame(market,CoopMarketLookup.find(sector,"abandoned-storage"));assertNull(CoopMarketLookup.find(sector,"foreign-market"));}
}
