package coop.save;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MonthlyReport;
import com.fs.starfarer.api.campaign.listeners.EconomyTickListener;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.impl.campaign.CoreScript;
import com.fs.starfarer.api.impl.campaign.shared.SharedData;
import com.fs.starfarer.api.impl.campaign.tutorial.GalatianAcademyStipend;
import com.fs.starfarer.api.impl.campaign.tutorial.SpacerObligation;
import com.fs.starfarer.api.util.MutableValue;
import coop.net.CoopJson;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopPersonalOpeningAccountsTest {
    private static final String STIPEND_FLAG = "$playerReceivingGAStipend";
    private static final int TICKS = 4;
    private final SectorAPI originalSector = Global.getSector();
    private final SettingsAPI originalSettings = Global.getSettings();

    @AfterEach void restore() {
        Global.setSector(originalSector);
        Global.setSettings(originalSettings);
    }

    @Test void differentOpeningTermsAndArrearsReachTheSecondNativeMonthAfterReconnect() {
        var a = new Account(1, 5000, 20, false);
        var b = new Account(2, 1000, 20, false);
        a.use();
        new GalatianAcademyStipend();
        b.use();
        new SpacerObligation();
        var aFirst = a.closeMonth(50);
        var bFirst = b.closeMonth(50);
        assertEquals(15000, aFirst.getRoot().totalIncome);
        assertEquals(0, aFirst.getDebt());
        assertEquals(20000, a.wallet.get());
        assertEquals(4000, bFirst.getRoot().totalUpkeep);
        assertEquals(3000, bFirst.getDebt());
        assertEquals(0, b.wallet.get());

        var aSave = a.archive();
        var bSave = b.archive();
        var aRejoined = new Account(1, a.wallet.get(), 51, false);
        var bRejoined = new Account(2, b.wallet.get(), 51, false);
        aRejoined.load(aSave);
        bRejoined.load(bSave);
        bRejoined.load(bSave);
        assertEquals(0, bRejoined.wallet.get());
        assertEquals(List.of(SpacerObligation.class), bRejoined.listeners.stream().map(Object::getClass).toList());
        assertEquals(List.of(GalatianAcademyStipend.class), aRejoined.listeners.stream().map(Object::getClass).toList());
        var aSecond = aRejoined.closeMonth(80);
        var bSecond = bRejoined.closeMonth(80);
        assertEquals(15000, aSecond.getRoot().totalIncome);
        assertEquals(35000, aRejoined.wallet.get());
        assertEquals(0, bSecond.getRoot().totalIncome);
        assertEquals(3000, bSecond.getPreviousDebt());
        assertEquals(7000, bSecond.getRoot().totalUpkeep);
        assertEquals(7000, bSecond.getDebt());
        assertEquals(0, bRejoined.wallet.get());
    }

    @Test void expiredOrLostAcademyStipendNeverRestartsFromAnOldArchive() {
        var origin = new Account(1, 0, 20, false);
        origin.use();
        new GalatianAcademyStipend();
        var archive = origin.archive();
        long lastDay = 20L + (long) GalatianAcademyStipend.DURATION;
        var atEnd = new Account(1, 0, lastDay, false);
        atEnd.load(archive);
        assertTrue(atEnd.memory.getBoolean(STIPEND_FLAG));
        assertEquals(GalatianAcademyStipend.STIPEND, atEnd.closeMonth(lastDay).getRoot().totalIncome);
        assertEquals(0, atEnd.closeMonth(lastDay + 30).getRoot().totalIncome);
        assertFalse(atEnd.memory.contains(STIPEND_FLAG));
        atEnd.load(archive);
        assertTrue(atEnd.listeners.isEmpty());
        assertEquals(GalatianAcademyStipend.STIPEND, atEnd.wallet.get());
        var missingAcademy = new Account(1, 0, 51, false);
        missingAcademy.hasAcademy = false;
        missingAcademy.load(archive);
        assertTrue(missingAcademy.listeners.isEmpty());
        assertEquals(0, missingAcademy.closeMonth(80).getRoot().totalIncome);
    }

    @Test void olderOrLegacyArchiveCannotRestorePaidArrearsOverANewerMonthlyReport() {
        var previous = new Account(2, 1000, 20, false);
        previous.use();
        new SpacerObligation();
        assertEquals(3000, previous.closeMonth(50).getDebt());
        var older = previous.archive();
        var current = new Account(2, 7000, 20, false);
        current.use();
        new SpacerObligation();
        assertEquals(0, current.closeMonth(80).getDebt());
        current.load(older);
        assertEquals(0, SharedData.getData().getPreviousReport().getDebt());
        assertEquals(80, SharedData.getData().getPreviousReport().getTimestamp());
        current.load(Map.of("stipend", List.of(), "debt", List.of(20L), "stipendFlag", "absent"));
        assertEquals(80, SharedData.getData().getPreviousReport().getTimestamp());
        assertEquals(1000, current.closeMonth(110).getDebt());
    }

    @Test void archiveRollbackRestoresThePreexistingNativeReportAndRemovesNewListeners() {
        var original = new Account(2, 0, 20, false);
        original.use();
        new SpacerObligation();
        original.closeMonth(50);
        var archived = original.archive();
        var fresh = new Account(2, 0, 51, false);
        var before = fresh.archive();
        fresh.load(archived);
        assertEquals(4000, SharedData.getData().getPreviousReport().getDebt());
        CoopPersonalOpeningAccounts.apply(fresh.sector, before, true);
        assertTrue(fresh.listeners.isEmpty());
        assertEquals(0, SharedData.getData().getPreviousReport().getTimestamp());
        assertEquals(0, SharedData.getData().getPreviousReport().getDebt());
        assertEquals(0, fresh.closeMonth(80).getRoot().totalUpkeep);
    }

    @TestFactory Stream<DynamicTest> nativeNexDebtOnlyUsesThatActorsOriginalTerms() {
        if (getClass().getClassLoader().getResource("exerelin/campaign/backgrounds/scripts/HeavyDebtObligation.class") == null)
            return Stream.empty();
        return Stream.of(
                DynamicTest.dynamicTest("Nex spacer obligation keeps the configured 2x terms", () -> checkNexDebt(
                        "exerelin.campaign.customstart.Nex_SpacerObligation", "nexDebt", 8000)),
                DynamicTest.dynamicTest("Nex heavy debt remains personal, and a completed background cannot reopen it", () -> checkNexDebt(
                        "exerelin.campaign.backgrounds.scripts.HeavyDebtObligation", "nexHeavyDebt", 30000)),
                DynamicTest.dynamicTest("Nex personal opening choices survive a different starting template", this::checkBothStockBackgrounds));
    }

    private void checkBothStockBackgrounds() throws Exception {
        var plain = new Account(2, 70_000, 21, true);
        plain.use();
        plain.select("nex_none","tritachyon");
        var plainArchive = plain.career();
        assertEquals("nex_none",assertInstanceOf(Map.class,plainArchive.get("nexBackground")).get("id"));
        var old = new Account(2, 100_000, 21, true);
        old.use();
        var oldArchive = old.career();
        assertEquals("",assertInstanceOf(Map.class,oldArchive.get("nexBackground")).get("id"));

        var debtor = new Account(2, 100_000, 22, true);
        debtor.use();
        debtor.select("nex_unpaid_debt","hegemony");
        var debtType = Class.forName("exerelin.campaign.backgrounds.scripts.HeavyDebtObligation");
        debtType.getConstructor().newInstance();
        var target = proxy(CampaignFleetAPI.class,(m,a) -> "getStarSystem".equals(m) ? debtor.system : null);
        debtor.memory.set("$nex_debtBackgroundTarget",target);
        var debtorArchive = debtor.career();

        var recoveredA = new Account(2, 100_000, 40, true);
        recoveredA.use();
        recoveredA.select("nex_none","tritachyon");
        recoveredA.memory.set("$nex_defeatedDebtBackgroundTarget",true);
        CoopGuestCareerKnowledge.apply(recoveredA.sector,debtorArchive,"A",false);
        CoopGuestCareerKnowledge.apply(recoveredA.sector,debtorArchive,"A",false);
        assertEquals(debtorArchive.get("nexBackground"),recoveredA.career().get("nexBackground"));
        assertEquals(List.of(22L),recoveredA.archive().get("nexHeavyDebt"));
        assertEquals(30_000f,recoveredA.closeMonth(65).getRoot().totalUpkeep);

        var originalTarget = debtor.memory.get("$nex_debtBackgroundTarget");
        debtor.use();
        CoopGuestCareerKnowledge.apply(debtor.sector,plainArchive,"B",false);
        assertEquals(plainArchive.get("nexBackground"),debtor.career().get("nexBackground"));
        assertFalse(debtor.memory.contains("$nex_debtBackgroundTarget"));
        assertEquals(1,debtor.intel.size());
        assertTrue(debtor.listeners.stream().noneMatch(debtType::isInstance));
        CoopGuestCareerKnowledge.apply(debtor.sector,debtorArchive,"A",true);
        debtor.memory.set("$nex_debtBackgroundTarget",originalTarget);
        assertSame(target,debtor.memory.get("$nex_debtBackgroundTarget"));
        assertEquals(List.of(22L),debtor.archive().get("nexHeavyDebt"));

        CoopGuestCareerKnowledge.apply(debtor.sector,oldArchive,"B",false);
        assertFalse(debtor.memory.contains("$nex_selected_background"));
        assertTrue(debtor.intel.isEmpty());
        assertTrue(debtor.listeners.stream().noneMatch(debtType::isInstance));
        assertEquals(0f,debtor.closeMonth(66).getRoot().totalUpkeep);
    }

    private void checkNexDebt(String name, String key, int expected) throws Exception {
        var original = new Account(2, expected, 20, true);
        original.use();
        var type = Class.forName(name);
        type.getConstructor().newInstance();
        assertEquals(expected, original.closeMonth(50).getRoot().totalUpkeep);
        var archive = original.archive();
        assertEquals(List.of(20L), archive.get(key));
        var replacement = new Account(2, 0, 51, true);
        replacement.load(archive);
        assertEquals(List.of(type), replacement.listeners.stream().map(Object::getClass).toList());
        assertEquals(expected, replacement.closeMonth(80).getDebt());
        if (key.equals("nexHeavyDebt")) {
            var settled = new Account(2, 0, 52, true);
            settled.memory.set("$nex_defeatedDebtBackgroundTarget", true);
            settled.load(archive);
            assertTrue(settled.listeners.isEmpty());
            assertEquals(0, settled.closeMonth(80).getRoot().totalUpkeep);
        }
    }

    private static final class Account {
        final Map<String, Object> save = new HashMap<>();
        final List<Object> listeners = new ArrayList<>();
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final MutableValue wallet;
        final com.fs.starfarer.api.campaign.rules.MemoryAPI memory = ApiProxies.memory(new HashMap<>());
        final SectorAPI sector;
        final SettingsAPI settings;
        final StarSystemAPI system = proxy(StarSystemAPI.class,(m,a) -> "getId".equals(m) ? "original-debt-system" : null);
        long timestamp;
        boolean hasAcademy = true;

        Account(int level, float balance, long date, boolean nex) {
            timestamp = date;
            wallet = new MutableValue(balance);
            var listenerManager = proxy(ListenerManagerAPI.class, (method, args) -> switch (method) {
                case "addListener" -> { listeners.add(args[0]); yield null; }
                case "removeListener" -> { listeners.remove(args[0]); yield null; }
                case "removeListenerOfClass" -> { listeners.removeIf(((Class<?>) args[0])::isInstance); yield null; }
                case "hasListener" -> listeners.contains(args[0]);
                case "getListeners" -> listeners.stream().filter(((Class<?>) args[0])::isInstance).toList();
                default -> null;
            });
            var clock = proxy(CampaignClockAPI.class, (method, args) -> switch (method) {
                case "getTimestamp" -> timestamp;
                case "getElapsedDaysSince" -> (float) (timestamp - ((Number) args[0]).longValue());
                default -> null;
            });
            var academy = proxy(MarketAPI.class, (method, args) -> method.equals("getId") ? "ancyra_market" : null);
            var economy = proxy(EconomyAPI.class, (method, args) ->
                    method.equals("getMarket") && hasAcademy && "ancyra_market".equals(args[0]) ? academy : null);
            var stats = proxy(MutableCharacterStatsAPI.class, (method, args) -> switch (method) {
                case "getLevel" -> level;
                case "getSkillsCopy" -> List.of();
                default -> null;
            });
            var cargo = proxy(CargoAPI.class, (method, args) -> method.equals("getCredits") ? wallet : null);
            var fleet = proxy(CampaignFleetAPI.class, (method, args) -> method.equals("getCargo") ? cargo : null);
            var playerFaction = proxy(FactionAPI.class, (method, args) -> switch (method) {
                case "getBaseUIColor" -> Color.WHITE;
                case "getKnownShips", "getKnownWeapons", "getKnownFighters", "getKnownIndustries", "getKnownHullMods" -> Set.of();
                default -> null;
            });
            var character = proxy(CharacterDataAPI.class,(m,a) -> "getHullMods".equals(m) ? Set.of() : null);
            var intelManager = proxy(IntelManagerAPI.class,(m,a) -> switch (m) {
                case "getIntel" -> a == null ? List.copyOf(intel) : intel.stream().filter(((Class<?>)a[0])::isInstance).toList();
                case "addIntel" -> { intel.add((IntelInfoPlugin)a[0]);yield null; }
                case "removeIntel" -> { intel.remove(a[0]);yield null; }
                default -> null;
            });
            var ui = proxy(CampaignUIAPI.class, (method, args) -> null);
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate", "getPlayerMemoryWithoutUpdate" -> memory;
                case "getListenerManager" -> listenerManager;
                case "getEconomy" -> economy;
                case "getClock" -> clock;
                case "getPlayerStats" -> stats;
                case "getPlayerFleet" -> fleet;
                case "getPlayerFaction" -> playerFaction;
                case "getFaction" -> Set.of("hegemony","tritachyon").contains(args[0]) ? playerFaction : null;
                case "getStarSystem" -> system.getId().equals(args[0]) ? system : null;
                case "getCharacterData" -> character;
                case "getIntelManager" -> intelManager;
                case "getCampaignUI" -> ui;
                default -> null;
            });
            var versions = Map.of("nexerelin", "0.12.2d", "lw_lazylib", "3.0.0", "MagicLib", "1.5.6");
            var mods = proxy(ModManagerAPI.class, (method, args) -> switch (method) {
                case "isModEnabled" -> nex && versions.containsKey(args[0]);
                case "getModSpec" -> proxy(ModSpecAPI.class, (name, unused) -> name.equals("getVersion") ? versions.get(args[0]) : null);
                default -> null;
            });
            settings = proxy(SettingsAPI.class, (method, args) -> switch (method) {
                case "getModManager" -> mods;
                case "getFloat" -> args[0].equals("economyIterPerMonth") ? (float) TICKS : 2f;
                case "getBoolean" -> args[0].equals("enableStipend");
                case "getColor" -> Color.WHITE;
                case "getSpriteName" -> "test-icon";
                default -> null;
            });
        }

        void use() {
            Global.setSector(sector);
            Global.setSettings(settings);
        }

        Map<String, Object> archive() {
            use();
            return CoopJson.parseObject(json(CoopPersonalOpeningAccounts.capture(sector)));
        }

        void select(String background, String faction) {
            memory.set("$nex_selected_background",background);
            memory.set("$nex_selected_background_faction",faction);
        }

        Map<String,Object> career() {
            use();
            return CoopJson.parseObject(json(CoopGuestCareerKnowledge.capture(sector)));
        }

        void load(Map<String, Object> archive) {
            use();
            CoopPersonalOpeningAccounts.apply(sector, archive, false);
        }

        MonthlyReport closeMonth(long end) {
            use();
            timestamp = end;
            for (int i = 0; i < TICKS; i++)
                for (var listener : List.copyOf(listeners))
                    if (listener instanceof EconomyTickListener finance) finance.reportEconomyTick(i);
            new CoreScript() { @Override public void doCustomProduction() {} }.reportEconomyMonthEnd();
            return SharedData.getData().getPreviousReport();
        }
    }

    @Test void closedNativeMonthWithSignedTimestampCarriesUnpaidDebtOnceAcrossColdRestore() {
        long april=-55658736000000L;
        var b=new Account(2,1000,april-30,false);
        b.use();
        new SpacerObligation();
        var previous=b.closeMonth(april);
        assertEquals(3000,previous.getDebt());
        var saved=b.archive();
        assertEquals(List.of(april,3000L),saved.get("previousMonthlyDebt"));
        var copy=new Account(2,0,april+1,false);
        var empty=copy.archive();
        copy.load(saved);
        copy.load(saved);
        var report=SharedData.getData().getPreviousReport();
        assertEquals(april,report.getTimestamp());
        assertEquals(3000,report.getDebt());
        report.setDebt(100);
        copy.load(saved);
        assertEquals(100,report.getDebt());
        report.setTimestamp(april+1);
        copy.load(saved);
        assertEquals(100,report.getDebt());
        CoopPersonalOpeningAccounts.apply(copy.sector,empty,true);
        assertEquals(0,report.getDebt());
        assertEquals(0,report.getTimestamp());
        copy.load(saved);
        assertEquals(7000,copy.closeMonth(april+30).getDebt());
    }

    @Test void invalidSignedClaimsNeverReplacePreviousDebt() {
        long date=-55658736000000L;
        var copy=new Account(2,0,date,false);
        var data=new java.util.LinkedHashMap<>(copy.archive());
        for (long bad:new long[]{0,-1,Long.MIN_VALUE,Long.MAX_VALUE,date+1}) {
            data.put("previousMonthlyDebt",List.of(bad,555));
            assertThrows(IllegalArgumentException.class,()->copy.load(data));
            assertEquals(0,SharedData.getData().getPreviousReport().getDebt());
        }
    }
}
