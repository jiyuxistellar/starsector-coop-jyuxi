package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.util.MutableValue;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class PersonalCommissionPayrollTest {
    private final SettingsAPI priorSettings = Global.getSettings();

    @AfterEach
    void restoreSettings() {
        Global.setSettings(priorSettings);
    }

    @Test
    void onePlayerResignationKeepsTheSecondPlayersSalaryAndReceiptsSeparate() {
        var f = new Fixture();
        f.now = 16;
        var cardA = f.payroll.cards("A").get(0);
        assertEquals("已辞职", f.payroll.execute("A", cardA, "RESIGN"));
        var a = f.pending("A");
        assertEquals(1_500, a.quantity());
        assertTrue(f.payroll.cards("A").get(0).detail().contains("待入账"));
        assertEquals("", PersonalCommissions.forPlayer(f.sector, "A"));
        assertEquals("navy-b", PersonalCommissions.forPlayer(f.sector, "B"));
        var ended = CoopJson.parseObject(CareerBoard.table(f.save, "commissionHistory").get("contract-A"));
        assertEquals("A", ended.get("player"));
        assertEquals(16L, ended.get("ended"));

        f.now = 31;
        f.payroll.payroll();
        var b = f.pending("B");
        assertEquals(3_000, b.quantity());
        assertNotEquals(a.id(), b.id());
        assertTrue(f.payroll.cards("B").get(0).detail().contains("待入账"));
        f.reload();
        f.payroll.payroll();
        assertEquals(b, f.pending("B"));
        assertEquals(a, f.pending("A"));

        f.transfers.acknowledge("A", b.id(), "APPLIED");
        assertEquals(b, f.pending("B"));
        var walletA = new Wallet();
        var walletB = new Wallet();
        assertEquals("APPLIED", f.transfers.apply("A", a, walletA.fleet));
        f.transfers.acknowledge("A", a.id(), "APPLIED");
        assertEquals("APPLIED", f.transfers.apply("B", b, walletB.fleet));
        f.transfers.acknowledge("B", b.id(), "APPLIED");
        f.reload();
        f.payroll.payroll();
        assertEquals("APPLIED", f.transfers.apply("B", b, walletB.fleet));
        assertEquals(1_500f, walletA.balance.get());
        assertEquals(3_000f, walletB.balance.get());
        assertTrue(f.transfers.pending("A").isEmpty());
        assertTrue(f.transfers.pending("B").isEmpty());
        assertTrue(f.payroll.cards("B").get(0).detail().contains("已入账"));
        assertEquals(2, CareerBoard.table(f.save, "payrollReceipts").size());
    }

    private static final class Fixture {
        final Map<String, Object> save = new HashMap<>();
        final SectorAPI sector;
        long now = 1;
        CareerTransfers transfers;
        PersonalCommissions payroll;

        Fixture() {
            Global.setSettings(proxy(SettingsAPI.class, args -> args.name.equals("getFloat")
                    ? args.arguments[0].equals("factionCommissionStipendBase") ? 3_000f : 0f : null));
            var clock = proxy(CampaignClockAPI.class, args -> switch (args.name) {
                case "getCycle" -> 1;
                case "getMonth" -> now <= 30 ? 1 : 2;
                case "getTimestamp" -> now;
                case "getElapsedDaysSince" -> (float) (now - (long) args.arguments[0]);
                default -> null;
            });
            sector = proxy(SectorAPI.class, args -> switch (args.name) {
                case "getClock" -> clock;
                case "getPersistentData" -> save;
                default -> null;
            });
            var contracts = CareerBoard.table(save, "commissions");
            for (String key : List.of("A", "B")) {
                contracts.put(key, CoopNexCommandLedger.json(Map.of("id", "contract-" + key,
                        "faction", "navy-" + key.toLowerCase(Locale.ROOT), "started", 1L,
                        "since", 1L, "period", 12, "level", 1)));
            }
            reload();
        }

        private void reload() {
            transfers = new CareerTransfers(save, "same-room");
            payroll = new PersonalCommissions(sector, "host", transfers);
        }

        private CareerTransfers.Effect pending(String player) {
            var pending = transfers.pending(player);
            assertEquals(1, pending.size());
            return pending.get(0);
        }
    }

    private static final class Wallet {
        final MutableValue balance = new MutableValue(0);
        final CampaignFleetAPI fleet;

        Wallet() {
            var cargo = proxy(CargoAPI.class, args -> args.name.equals("getCredits") ? balance : null);
            var data = proxy(FleetDataAPI.class, args -> null);
            fleet = proxy(CampaignFleetAPI.class, args -> switch (args.name) {
                case "getCargo" -> cargo;
                case "getFleetData" -> data;
                default -> null;
            });
        }
    }

    private record Call(String name, Object[] arguments) {}

    private static <T> T proxy(Class<T> type, Function<Call, Object> answers) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            Object answer = answers.apply(new Call(method.getName(), args));
            return answer == null ? ProxyDefaults.defaultValue(method.getReturnType()) : answer;
        }));
    }
}
