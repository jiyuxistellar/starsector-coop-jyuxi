package coop.save;

import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.career.CareerAssetCheckpoint;

import java.util.LinkedHashMap;
import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;

/** The recoverable wallet and its own history, even when the fleet cannot be serialized. */
public final class CoopGuestWalletImage {
    private CoopGuestWalletImage() {}

    public record Checkpoint(long time, float balance, Map<String,Object> book,CoopAssetRevision.Revision revision) {}

    static CoopGuestSnapshot fromVerifiedCargo(CoopGuestSnapshot snapshot,Checkpoint wallet) {
        var trimmed=onlyWallet(snapshot);
        if (!wallet.book().isEmpty()) attach(trimmed,wallet);
        return trimmed;
    }

    private static void attach(CoopGuestSnapshot snapshot,Checkpoint wallet) {
        var content=new LinkedHashMap<String,Object>();
        content.put("time",wallet.time());
        content.put("balance",Float.toHexString(wallet.balance()));
        content.put("book",wallet.book());
        if (wallet.revision()!=null) content.put("revision",wallet.revision().wire());
        snapshot.setCredits(wallet.balance());
        snapshot.setWalletImage(CoopGuestFleetImage.portableFleetAsset(json(content)));
    }

    static CoopAssetRevision.Revision record(SectorAPI sector,String owner,float balance,Map<String,Object> book) {
        if (!Float.isFinite(balance) || balance<0) throw new IllegalArgumentException("信用点余额无效");
        return CoopAssetRevision.WALLET.record(sector.getPersistentData(),owner,contents(balance,book),
                balance==0 && !hasReceipts(book));
    }

    private static boolean hasReceipts(Map<String,Object> book) {
        return book.get("receipts") instanceof Map<?,?> rows && !rows.isEmpty();
    }

    static Map<String,Object> contents(float balance,Map<String,Object> book) {
        var data=new LinkedHashMap<>(book);
        for (String field:java.util.List.of("version","owner","revision","checkpoint")) data.remove(field);
        data.put("balance",Float.toHexString(balance));
        return data;
    }

    static Checkpoint verified(long time,float balance,Map<String,Object> book,Object storedRevision) {
        if (!Float.isFinite(balance) || balance<0) throw new IllegalArgumentException("信用点余额无效");
        return new Checkpoint(time,balance,book,CoopAssetRevision.verified(storedRevision,contents(balance,book)));
    }

    static void capture(SectorAPI sector,CargoAPI cargo,CoopGuestSnapshot snapshot) {
        if (cargo==null) return;
        try {
            float balance=cargo.getCredits().get();
            if (!Float.isFinite(balance) || balance<0) return;
            String owner=snapshot.getPlayerId();
            var book=CareerAssetCheckpoint.walletCheckpoint(sector,owner);
            var revision=record(sector,owner,balance,book);
            if (revision!=null) attach(snapshot,new Checkpoint(snapshot.getCapturedAtMillis(),balance,book,revision));
        } catch (RuntimeException | LinkageError unavailable) { /* The wallet itself was unreadable. */ }
    }

    public static Checkpoint read(CoopGuestSnapshot snapshot) {
        if (snapshot==null || snapshot.getWalletImage().isEmpty()) return null;
        try {
            var raw=CoopGuestFleetImage.fleetAssetFields(snapshot.getWalletImage());
            long time=((Number)raw.get("time")).longValue();
            float balance=Float.parseFloat((String)raw.get("balance"));
            var book=CareerAssetCheckpoint.validate(raw.get("book"),snapshot.getPlayerId());
            if (time<=0 || book.isEmpty() || !CareerAssetCheckpoint.walletOnly(book).equals(book)) return null;
            if (snapshot.getFleetImage().isEmpty() && (time!=snapshot.getCapturedAtMillis() || balance!=snapshot.getCredits())) return null;
            return verified(time,balance,book,raw.get("revision"));
        } catch (RuntimeException malformed) {return null;}
    }

    static CoopGuestSnapshot onlyWallet(CoopGuestSnapshot original) {
        var copy=new CoopGuestSnapshot();
        copy.setSessionId(original.getSessionId());
        copy.setCampaignId(original.getCampaignId());
        copy.setSeedString(original.getSeedString());
        copy.setPlayerId(original.getPlayerId());
        copy.setPlayerName(original.getPlayerName());
        copy.setCapturedAtMillis(original.getCapturedAtMillis());
        copy.setCredits(original.getCredits());
        copy.setWalletImage(original.getWalletImage());
        return copy;
    }

    static boolean preserves(Checkpoint previous,Checkpoint incoming) {
        if (incoming==null) return false;
        if (previous==null) return true;
        if (!CareerAssetCheckpoint.preservesWalletReceipts(previous.book(),incoming.book())) return false;
        if (previous.revision()!=null) return incoming.revision()!=null && incoming.revision().follows(previous.revision())
                && (incoming.time()>=previous.time() || incoming.revision().path().size()>previous.revision().path().size());
        if (incoming.time()<previous.time()) return false;
        if (previous.balance()==incoming.balance() || previous.balance()==0 && !hasReceipts(previous.book())) return true;
        return CareerAssetCheckpoint.hasNewWalletReceipt(previous.book(),incoming.book());
    }

    static boolean usable(Checkpoint archived,Map<String,Object> local,float balance,CoopAssetRevision.Revision current) {
        if (archived==null) return false;
        var known=CareerAssetCheckpoint.walletOnly(local);
        if (!CareerAssetCheckpoint.preservesWalletReceipts(known,archived.book())) return false;
        if (current!=null) return current.describes(contents(balance,known))
                && archived.revision()!=null && archived.revision().follows(current);
        return archived.balance()==balance || balance==0 && !hasReceipts(known)
                || CareerAssetCheckpoint.hasNewWalletReceipt(known,archived.book());
    }
}
