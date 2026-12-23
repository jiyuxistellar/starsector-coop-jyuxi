package coop.career.fixtures;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class CareerEngineFixture {
    private CareerEngineFixture() { }

    public static FactoryAPI factory() {
        return (FactoryAPI) Proxy.newProxyInstance(FactoryAPI.class.getClassLoader(),
                new Class<?>[]{FactoryAPI.class},
                (proxy, method, args) -> ProxyDefaults.defaultValue(method.getReturnType()));
    }

    public static SectorAPI sector(Map<String, Object> save, List<IntelInfoPlugin> intel) {
        IntelManagerAPI manager = (IntelManagerAPI) Proxy.newProxyInstance(
                IntelManagerAPI.class.getClassLoader(), new Class<?>[]{IntelManagerAPI.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getIntel" -> args == null ? List.copyOf(intel)
                            : intel.stream().filter(((Class<?>) args[0])::isInstance).toList();
                    case "addIntel" -> {
                        intel.add((IntelInfoPlugin) args[0]);
                        yield null;
                    }
                    default -> ProxyDefaults.defaultValue(method.getReturnType());
                });
        MemoryAPI memory = ApiProxies.memory(new HashMap<>());
        var ui=ApiProxies.proxy(com.fs.starfarer.api.campaign.CampaignUIAPI.class,(name,args)->null);
        var listeners=ApiProxies.listenerManager(new java.util.ArrayList<>());
        return (SectorAPI) Proxy.newProxyInstance(
                SectorAPI.class.getClassLoader(), new Class<?>[]{SectorAPI.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getPersistentData" -> save;
                    case "getMemoryWithoutUpdate", "getMemory" -> memory;
                    case "getIntelManager" -> manager;
                    case "getCampaignUI" -> ui;
                    case "getListenerManager" -> listeners;
                    default -> ProxyDefaults.defaultValue(method.getReturnType());
                });
    }
}
