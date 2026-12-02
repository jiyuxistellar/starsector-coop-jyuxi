package coop.launcher;

import coop.newgame.CoopWorldSetupExchange;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.json.JSONObject;

/** Finite launcher preparation/confirmation boundary checks using a supplied fetch capability.
 * This runs real production room/config methods and real temporary common files. It does not
 * open sockets, start Steam/Sakura/native game processes, or claim multiplayer gameplay. */
public final class BrowserWorldSetup302Test {
    private static final String HOST="host.example.net",TICKET="0123456789abcdef".repeat(4);
    private static final int PORT=7777;
    private static int assertions;
    @FunctionalInterface interface Checked {void run() throws Exception;}
    private static void check(boolean value,String message) {
        assertions++;if(!value)throw new AssertionError(message);
    }
    private static void refused(Checked action,String message) throws Exception {
        assertions++;
        try{action.run();}catch(IllegalArgumentException|IllegalStateException expected){return;}
        throw new AssertionError(message);
    }
    private static JSONObject payload(String campaign,String seed) throws Exception {
        return new JSONObject().put("ready",true).put("seed",seed).put("sectorSize","normal")
                .put("starAge","mixed").put("campaignId",campaign)
                .put("nexWorldgen","").put("nexRequired",false).put("coreVersion","0.2.102");
    }
    private static final class Fetcher {
        String payload;
        boolean failed;
        int calls;
        String lastHost,lastTicket;
        int lastPort;
        Fetcher() throws Exception {payload=payload("fixture302-shared-campaign","MN-302").toString();}
        String fetch(String host,int port,String ticket) throws Exception {
            calls++;lastHost=host;lastPort=port;lastTicket=ticket;
            if(failed)throw new IOException("controlled host unavailable");
            return payload;
        }
    }
    private static final class Guest implements AutoCloseable {
        final Path root;
        final Fetcher fetcher=new Fetcher();
        final BrowserRoomService room;
        Guest(Path parent,String name) throws Exception {
            root=parent.resolve(name);Files.createDirectories(root.resolve("saves/common"));
            Files.writeString(root.resolve("saves/common/coop_options.json.data"),"{\"unowned\":\"retained\"}");
            room=new BrowserRoomService("0.2.102",(host,port,ticket)->fetcher.fetch(host,port,ticket));
            room.setGameRoot(root);
            room.save(new JSONObject().put("confirm",true).put("role","guest").put("host",HOST)
                    .put("port",PORT).put("seed","MN-1").put("sectorSize","small").put("starAge","old")
                    .put("worldTicket",TICKET));
        }
        JSONObject fetch() throws Exception {return room.fetchWorldSetup(HOST,PORT);}
        String prepare() throws Exception {
            var result=fetch();check(result.getBoolean("ready"),"ready host offer returned");
            check(!room.config().getBoolean("worldReadyConfirmed"),"fetch alone is not user confirmation");
            return result.getString("revision");
        }
        void confirm(String revision) throws Exception {room.confirmWorldSetup(HOST,PORT,revision);}
        @Override public void close(){room.close();}
    }

    private static void completeFlow(Path parent) throws Exception {
        try(var guest=new Guest(parent,"complete")) {
            check(guest.room.config().getString("worldTicket").equals(TICKET),"parsed invitation ticket retained in guest draft");
            refused(guest.room::beforeLaunch,"a waiting guest cannot start world generation");
            String revision=guest.prepare();
            check(revision.equals(CoopWorldSetupExchange.revision(guest.fetcher.payload)),"confirmation identifies the exact offer bytes");
            check(guest.fetcher.lastHost.equals(HOST)&&guest.fetcher.lastPort==PORT&&guest.fetcher.lastTicket.equals(TICKET),"fetch capability receives the selected room binding");
            check(guest.room.config().getString("seed").equals("MN-302"),"actual host seed replaces the early placeholder");
            check(guest.room.config().getString("sectorSize").equals("normal"),"actual host sector size replaces the placeholder");
            check(guest.room.config().getString("starAge").equals("mixed"),"actual host age replaces the placeholder");
            refused(guest.room::beforeLaunch,"a fetched offer still cannot launch before explicit confirmation");
            int before=guest.fetcher.calls;guest.confirm(revision);
            check(guest.fetcher.calls==before+1,"confirmation fetches again rather than trusting a cached offer");
            check(guest.room.config().getBoolean("worldReadyConfirmed"),"exact freshly fetched revision becomes confirmed");
            check(guest.room.config().getString("worldSetupRevision").equals(revision),"confirmed revision remains inspectable");
            guest.room.beforeLaunch();
            var options=new JSONObject(Files.readString(guest.root.resolve("saves/common/coop_options.json.data")));
            check(options.getString(CoopLauncherConfig.NEW_GAME_SEED).equals("MN-302"),"launch writes fetched seed for the native game");
            check(options.getString(CoopLauncherConfig.EXPECTED_CAMPAIGN_ID).equals("fixture302-shared-campaign"),"launch writes the fetched campaign binding");
            check(options.getString("unowned").equals("retained"),"unrelated native options survive preparation");
        }
    }

    private static void independentGuestConfirmations(Path parent) throws Exception {
        for(int players:List.of(2,3,4)) {
            var guests=new ArrayList<Guest>();
            try {
                for(int seat=1;seat<players;seat++)guests.add(new Guest(parent,"p"+players+"-seat"+seat));
                var revisions=new ArrayList<String>();
                for(var guest:guests)revisions.add(guest.prepare());
                guests.get(0).confirm(revisions.get(0));
                check(guests.get(0).room.config().getBoolean("worldReadyConfirmed"),"first guest can confirm independently");
                for(int seat=1;seat<guests.size();seat++) {
                    var guest=guests.get(seat);
                    check(!guest.room.config().getBoolean("worldReadyConfirmed"),"another player's confirmation does not authorize this guest");
                    refused(guest.room::beforeLaunch,"unconfirmed participant remains gated");
                    guest.confirm(revisions.get(seat));
                }
                for(var guest:guests){check(guest.room.config().getBoolean("worldReadyConfirmed"),"each participant owns its own confirmation");guest.room.beforeLaunch();}
            }finally{for(var guest:guests)guest.close();}
        }
    }

    private static void changedOfferNeedsFreshConfirmation(Path parent) throws Exception {
        try(var guest=new Guest(parent,"revision")) {
            String old=guest.prepare();
            guest.fetcher.payload=payload("fixture302-loaded-another-save","MN-303").toString();
            refused(()->guest.confirm(old),"changing save/seed between fetch and confirm rejects the old revision");
            check(!guest.room.config().getBoolean("worldReadyConfirmed"),"stale confirmation cannot remain authorized");
            refused(guest.room::beforeLaunch,"changed offer remains blocked");
            String fresh=guest.prepare();check(!fresh.equals(old),"new world gets a new confirmation revision");
            guest.confirm(fresh);check(guest.room.config().getBoolean("worldReadyConfirmed"),"fresh explicit confirmation succeeds");
        }
    }

    private static void selectedBindingChangesInvalidateConfirmation(Path parent) throws Exception {
        var mutations=List.of(
                new JSONObject().put("host","another.example.net"),
                new JSONObject().put("port",7778),
                new JSONObject().put("password","changed-room-password"),
                new JSONObject().put("seed","MN-304"),
                new JSONObject().put("sectorSize","small"),
                new JSONObject().put("starAge","young"),
                new JSONObject().put("campaignId","fixture302-other-campaign"),
                new JSONObject().put("worldTicket","ab".repeat(32)),
                new JSONObject().put("connectionMode","sakura"));
        int sequence=0;
        for(var mutation:mutations)try(var guest=new Guest(parent,"binding-"+(sequence++))) {
            guest.confirm(guest.prepare());
            var patch=new JSONObject(mutation.toString()).put("confirm",true);
            guest.room.save(patch);
            check(!guest.room.config().getBoolean("worldReadyConfirmed"),"changing a selected room/world field revokes its confirmation");
            refused(guest.room::beforeLaunch,"changed room binding cannot reuse previous authorization");
        }
    }

    private static void failureAndMalformedOfferCannotKeepAnOldConfirmation(Path parent) throws Exception {
        try(var guest=new Guest(parent,"failure")) {
            guest.confirm(guest.prepare());guest.fetcher.failed=true;
            try{check(!guest.fetch().optBoolean("ready",false),"host failure returns unready if handled in the adapter");}
            catch(IOException expected){/* Adapter may surface the controlled IO failure to the API. */}
            check(!guest.room.config().getBoolean("worldReadyConfirmed"),"lost host clears an old confirmation");
            refused(guest.room::beforeLaunch,"an unreachable host cannot authorize stale generation");
            guest.fetcher.failed=false;
            for(String invalid:List.of("not JSON","{}",payload("fixture302-invalid","MN-302").put("coreVersion","0.2.101").toString())) {
                guest.fetcher.payload=invalid;
                try{check(!guest.fetch().optBoolean("ready",false),"invalid offer must never be returned as ready");}
                catch(IllegalArgumentException|IllegalStateException expected){/* A rejected offer is also a refusal. */}
                check(!guest.room.config().getBoolean("worldReadyConfirmed"),"invalid data keeps the gate closed");
            }
        }
    }

    private static void cancelRevokesConsent(Path parent) throws Exception {
        try(var guest=new Guest(parent,"cancel")) {
            guest.confirm(guest.prepare());guest.room.cancelWorldSetup();
            check(!guest.room.config().getBoolean("worldReadyConfirmed"),"cancel revokes the participant's consent");
            check(guest.room.config().getString("worldTicket").isEmpty(),"cancel releases the active invitation ticket");
        }
    }

    public static void main(String[] args) throws Exception {
        Path temporary=Files.createTempDirectory("coop-world-setup302-");
        try {
            completeFlow(temporary);independentGuestConfirmations(temporary);
            changedOfferNeedsFreshConfirmation(temporary);selectedBindingChangesInvalidateConfirmation(temporary);
            failureAndMalformedOfferCannotKeepAnOldConfirmation(temporary);cancelRevokesConsent(temporary);
        }finally{try(var paths=Files.walk(temporary)){for(var path:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);}}
        System.out.println("PASS "+assertions+" assertions (world waiting/confirmation, 2-4 participant API boundaries; native gameplay unverified)");
    }
}
