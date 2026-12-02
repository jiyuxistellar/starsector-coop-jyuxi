package coop.net;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Security and dispatch contracts independent of the pump or a running game. */
class CoopMessageRoutingPolicyTest {
    @Test void terminalVerdictsKeepTheirDistinctDropOrdering() {
        assertTrue(CoopMessageRoutingPolicy.isTerminalRejectType(CoopMessages.Type.SEED_LOCK_REJECT));
        assertTrue(CoopMessageRoutingPolicy.isTerminalRejectType(CoopMessages.Type.HANDSHAKE_RESULT));
        assertFalse(CoopMessageRoutingPolicy.isTerminalRejectType(CoopMessages.Type.LOBBY_REJECT),
                "lobby rejection must be applied after the drop rewind so the displayed reason survives");
        assertFalse(CoopMessageRoutingPolicy.isTerminalRejectType(CoopMessages.Type.SESSION_LEAVE));
    }

    @Test void combatCanProgressConnectionAndSceneBarriersWithoutRunningCampaignMutations() {
        for (var type : List.of(CoopMessages.Type.SESSION_RESUME_REQUEST, CoopMessages.Type.RELIABLE_ACK,
                CoopMessages.Type.BATTLE_TRANSITION, CoopMessages.Type.COMBAT_SYNC,
                CoopMessages.Type.DEPLOYMENT_POOL, CoopMessages.Type.REWARD_POOL)) {
            assertTrue(CoopMessageRoutingPolicy.isCombatInboundType(type), () -> type + " must progress during combat");
        }
        for (var type : List.of(CoopMessages.Type.MARKET_TXN, CoopMessages.Type.WORLD_DELTA,
                CoopMessages.Type.COLONY_MGMT, CoopMessages.Type.ENGAGE_GUEST,
                CoopMessages.Type.DIALOG_BEGIN, CoopMessages.Type.SAVE_CHECKPOINT,
                CoopMessages.Type.NEX_COMMAND)) {
            assertFalse(CoopMessageRoutingPolicy.isCombatInboundType(type), () -> type + " must wait for campaign");
        }
    }

    @Test void combatSafeMessagesDoNotAcquirePreSessionPrivileges() {
        for (var type : List.of(CoopMessages.Type.BATTLE_TRANSITION, CoopMessages.Type.COMBAT_SYNC,
                CoopMessages.Type.DEPLOYMENT_POOL, CoopMessages.Type.REWARD_POOL, CoopMessages.Type.RELIABLE_ACK)) {
            assertTrue(CoopMessageRoutingPolicy.isCombatInboundType(type));
            assertFalse(CoopMessageRoutingPolicy.isControlPlane(type), () -> type + " still requires the established session gate");
        }
        assertTrue(CoopMessageRoutingPolicy.isControlPlane(CoopMessages.Type.LOBBY_HELLO));
        assertTrue(CoopMessageRoutingPolicy.isControlPlane(CoopMessages.Type.HANDSHAKE_MANIFEST));
        assertTrue(CoopMessageRoutingPolicy.isControlPlane(CoopMessages.Type.SESSION_RESUME_REQUEST));
    }

    @Test void routineStateTrafficDoesNotHideAssetOrBattleLifecycleEvents() {
        for (var type : List.of(CoopMessages.Type.PING, CoopMessages.Type.BATTLE_STATUS,
                CoopMessages.Type.COMBAT_AUTHORITY_FRAME, CoopMessages.Type.COMBAT_SYNC)) {
            assertTrue(CoopMessageRoutingPolicy.isHighFrequency(type));
        }
        for (var type : List.of(CoopMessages.Type.CREDITS_GRANT, CoopMessages.Type.SHIP_LOST,
                CoopMessages.Type.BATTLE_BEGIN, CoopMessages.Type.BATTLE_END,
                CoopMessages.Type.SESSION_LEAVE, CoopMessages.Type.MARKET_TXN)) {
            assertFalse(CoopMessageRoutingPolicy.isHighFrequency(type), () -> type + " remains visible at normal event log level");
        }
    }

    @Test void nullBehaviorOfExistingPumpEntryPointsIsPreserved() {
        assertFalse(CoopMessageRoutingPolicy.isTerminalRejectType(null));
        assertFalse(CoopMessageRoutingPolicy.isCombatInboundType(null));
        assertFalse(CoopMessageRoutingPolicy.isHighFrequency(null));
        assertThrows(NullPointerException.class, () -> CoopMessageRoutingPolicy.isControlPlane(null));
        assertFalse(CoopNetPump.isTerminalRejectType(null));
        assertFalse(CoopNetPump.isCombatInboundType(null));
        assertFalse(CoopNetPump.isHighFrequency(null));
        assertThrows(NullPointerException.class, () -> CoopNetPump.isControlPlane(null));
    }

    @Test void everyMessageTypeCanBeClassifiedWithoutLoadingPumpEngineOrIoDependencies() throws Exception {
        var denied = new ArrayList<String>();
        ClassLoader isolated = new ClassLoader(getClass().getClassLoader()) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                synchronized (getClassLoadingLock(name)) {
                    if (name.startsWith("com.fs.") || name.startsWith("java.net.")
                            || name.startsWith("java.nio.") || name.startsWith("coop.config.")
                            || name.equals("coop.net.CoopNetPump") || name.equals("coop.net.CoopNetService")
                            || name.equals("coop.net.CoopMessages")) {
                        denied.add(name);
                        throw new ClassNotFoundException("Classification must not load " + name);
                    }
                    if (name.startsWith("coop.net.CoopMessageRoutingPolicy") || name.equals("coop.net.CoopMessages$Type")) {
                        Class<?> found = findLoadedClass(name);
                        if (found == null) {
                            String resource = name.replace('.', '/') + ".class";
                            try (InputStream input = getParent().getResourceAsStream(resource)) {
                                if (input == null) throw new ClassNotFoundException(name);
                                byte[] bytes = input.readAllBytes();
                                found = defineClass(name, bytes, 0, bytes.length);
                            } catch (java.io.IOException error) {
                                throw new ClassNotFoundException(name, error);
                            }
                        }
                        if (resolve) resolveClass(found);
                        return found;
                    }
                    return super.loadClass(name, resolve);
                }
            }
        };
        Class<?> type = isolated.loadClass("coop.net.CoopMessages$Type");
        Class<?> policy = isolated.loadClass("coop.net.CoopMessageRoutingPolicy");
        for (String method : List.of("isTerminalRejectType", "isCombatInboundType", "isControlPlane", "isHighFrequency")) {
            var classify = policy.getMethod(method, type);
            for (Object messageType : type.getEnumConstants()) {
                assertInstanceOf(Boolean.class, classify.invoke(null, messageType));
            }
        }
        assertTrue(denied.isEmpty(), () -> "unexpected side dependency: " + denied);
    }
}
