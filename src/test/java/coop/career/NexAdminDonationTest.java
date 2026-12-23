package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.AdminData;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexAdminDonationTest {
    @Test void donationRemovesOnlyTheActorsOriginalAndRollsBackOnlyAnUninstalledTransfer() {
        var originalSector = Global.getSector();
        try {
            for (String actor : List.of("H", "A", "B", "C")) {
                var lobby = new Local(actor);
                Global.setSector(lobby.sector);
                var offer = new HashMap<String, Object>();
                NexAdminDonation.write(lobby.sector, actor, offer);
                var quotes = (List<?>) offer.get("adminDonationOffers");
                assertNotNull(quotes);
                assertEquals(2, quotes.size());
                String id = "nex.admin." + UUID.randomUUID(), quote = (String) quotes.get(0);
                var remove = new CareerTransfers.Effect(id + ".REMOVE", actor, NexAdminDonation.KIND, "REMOVE", quote, 1);
                var commit = new CareerTransfers.Effect(id + ".RELEASE", actor, NexAdminDonation.KIND, "RELEASE", quote, 1);
                var refund = new CareerTransfers.Effect(id + ".RESTORE", actor, NexAdminDonation.KIND, "RESTORE", quote, 1);
                var wallet = new CareerTransfers(lobby.save, "room");
                for (String other : List.of("H", "A", "B", "C")) if (!actor.equals(other))
                    assertEquals("REFUSED", wallet.apply(other, remove, null));
                assertEquals("APPLIED", wallet.apply(actor, remove, null));
                assertEquals(List.of(lobby.other), lobby.admins.stream().map(AdminData::getPerson).toList());
                var afterReload = new CareerTransfers(lobby.save, "room");
                assertEquals("APPLIED", afterReload.apply(actor, remove, null));
                if (List.of("H", "B").contains(actor)) {
                    assertEquals("APPLIED", afterReload.apply(actor, commit, null));
                    assertEquals("REVIEW", afterReload.apply(actor, refund, null));
                    assertEquals(List.of(lobby.other), lobby.admins.stream().map(AdminData::getPerson).toList());
                } else {
                    assertEquals("APPLIED", afterReload.apply(actor, refund, null));
                    assertEquals("APPLIED", afterReload.apply(actor, refund, null));
                    assertEquals(List.of(lobby.other, lobby.selected), lobby.admins.stream().map(AdminData::getPerson).toList());
                    assertEquals("REFUSED", afterReload.apply(actor, remove, null));
                }
            }
        } finally { Global.setSector(originalSector); }
    }

    private static final class Local {
        final Map<String,Object> save = new HashMap<>();
        final List<AdminData> admins = new ArrayList<>();
        final PersonAPI selected;
        final PersonAPI other;
        final SectorAPI sector;

        Local(String owner) {
            var marketRef = new AtomicReference<MarketAPI>();
            var stats = proxy(MutableCharacterStatsAPI.class, (m, a) -> m.equals("getLevel") ? 1 : null);
            selected = person("staff-" + owner, stats);
            other = person("other-" + owner, stats);
            admins.add(new AdminData(selected));
            admins.add(new AdminData(other));
            var official = proxy(PersonAPI.class, (m, a) -> switch (m) {
                case "getId" -> "official";
                case "getMarket" -> marketRef.get();
                case "getPostId" -> Ranks.POST_ADMINISTRATOR;
                default -> null;
            });
            var flags = ApiProxies.memory(new HashMap<>(Map.of("$tradeMode", "OPEN")));
            var site = proxy(SectorEntityToken.class, (m, a) -> switch (m) {
                case "getMarket" -> marketRef.get();
                case "getActivePerson" -> official;
                case "getMemoryWithoutUpdate" -> flags;
                case "isAlive" -> true;
                default -> null;
            });
            var entry = proxy(CommDirectoryEntryAPI.class, (m, a) -> m.equals("getEntryData") ? official : null);
            var directory = proxy(CommDirectoryAPI.class, (m, a) -> m.equals("getEntryForPerson") ? entry : null);
            marketRef.set(proxy(MarketAPI.class, (m, a) -> switch (m) {
                case "getId" -> "autonomous";
                case "getFactionId" -> Factions.PLAYER;
                case "isInEconomy" -> true;
                case "getPeopleCopy" -> List.of(official);
                case "getCommDirectory" -> directory;
                case "getPrimaryEntity" -> site;
                default -> null;
            }));
            var plugin = Proxy.newProxyInstance(InteractionDialogPlugin.class.getClassLoader(),
                    new Class<?>[]{RuleBasedDialog.class, InteractionDialogPlugin.class}, (self, method, args) -> null);
            var dialog = proxy(InteractionDialogAPI.class, (m, a) -> switch (m) {
                case "getPlugin" -> plugin;
                case "getInteractionTarget" -> site;
                default -> null;
            });
            var ui = proxy(CampaignUIAPI.class, (m, a) -> m.equals("getCurrentInteractionDialog") ? dialog : null);
            var character = proxy(CharacterDataAPI.class, (m, a) -> switch (m) {
                case "getAdmins" -> admins;
                case "removeAdmin" -> { admins.removeIf(admin -> admin.getPerson() == a[0]); yield null; }
                case "addAdmin" -> { admins.add(new AdminData((PersonAPI) a[0])); yield null; }
                default -> null;
            });
            sector = proxy(SectorAPI.class, (m, a) -> switch (m) {
                case "getPersistentData" -> save;
                case "getCharacterData" -> character;
                case "getCampaignUI" -> ui;
                default -> null;
            });
        }
        private static PersonAPI person(String id, MutableCharacterStatsAPI stats) {
            return proxy(PersonAPI.class, (m, a) -> switch (m) {
                case "getId" -> id;
                case "getStats" -> stats;
                case "getName" -> new FullName(id, "", FullName.Gender.ANY);
                default -> null;
            });
        }
    }
}
