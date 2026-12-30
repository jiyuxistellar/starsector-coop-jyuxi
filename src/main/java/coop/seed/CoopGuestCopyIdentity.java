package coop.seed;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import coop.save.CoopOfflineFleetArchive;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** A player may opt into a separate local guest identity for a copy of a host's save. */
public final class CoopGuestCopyIdentity {
    private CoopGuestCopyIdentity() {}

    public static String resolve(String savedId) throws IOException {
        var sector = Global.getSector();
        if (sector != null && !CoopOfflineFleetArchive.recoveredHost(sector.getPersistentData(), savedId).isEmpty())
            return savedId;
        SettingsAPI settings = Global.getSettings();
        String file = fileFor(savedId);
        if (settings == null || !settings.fileExistsInCommon(file)) return savedId;
        // A profile on disk only proves that this device once requested a
        // different seat. It cannot transfer a loaded fleet, wallet or quest.
        String alias = readAlias(settings, file, savedId);
        if (sector == null) return savedId;
        var data = sector.getPersistentData();
        return alias.equals(data.get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID))
                && savedId.equals(CoopOfflineFleetArchive.recoveredHost(data, alias)) ? alias : savedId;
    }

    public static String create(String savedId) throws IOException {
        SettingsAPI settings = Global.getSettings();
        if (settings == null) throw new IOException("Game settings unavailable");
        String file = fileFor(savedId);
        if (!settings.fileExistsInCommon(file)) {
            settings.writeTextFileToCommon(file, UUID.randomUUID().toString());
        }
        return readAlias(settings, file, savedId);
    }

    private static String readAlias(SettingsAPI settings, String file, String savedId) throws IOException {
        String value = settings.readTextFileFromCommon(file);
        String alias = value == null ? "" : value.trim();
        try {
            if (UUID.fromString(alias).toString().equals(alias) && !alias.equals(savedId)) return alias;
        } catch (IllegalArgumentException ignored) {
            // Preserve the existing profile so a damaged record cannot assign someone a new identity.
        }
        throw new IOException("Invalid local guest identity");
    }

    private static String fileFor(String savedId) {
        UUID key = UUID.nameUUIDFromBytes(savedId.getBytes(StandardCharsets.UTF_8));
        return "coop_guest_copy_" + key + ".txt";
    }
}
