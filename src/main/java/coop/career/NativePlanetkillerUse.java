package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** One room-side reservation for each original artifact, even when stock offers use different rule entries. */
final class NativePlanetkillerUse {
    static final String CANCEL_CARD="planetkiller-reservation";
    enum Branch {
        HEGEMONY(Factions.HEGEMONY), HEGEMONY_RESERVE(Factions.HEGEMONY), TRI_TACHYON(Factions.TRITACHYON),
        ARROYO(Factions.TRITACHYON), ARROYO_LOW(Factions.TRITACHYON), DIKTAT(Factions.DIKTAT),
        DIKTAT_COMPLY(Factions.DIKTAT), DIKTAT_GLADLY(Factions.DIKTAT), EXECUTOR(Factions.DIKTAT),
        KNIGHTS(Factions.KOL), PATHER(Factions.LUDDIC_PATH);

        final String faction;
        Branch(String faction) {this.faction=faction;}
    }

    record Offer(String award,String destination,String contact,Branch branch) {
        Offer {
            CareerBoard.word(award,210);
            CareerBoard.word(destination,300);
            CareerBoard.word(contact,160);
        }
        Map<String,Object> wire() {return Map.of("award",award,"destination",destination,"contact",contact,"branch",branch.name());}
        static Offer read(Map<String,Object> data) {
            return new Offer((String)data.get("award"),(String)data.get("destination"),(String)data.get("contact"),
                    Branch.valueOf((String)data.get("branch")));
        }
    }

    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Map<String,String> orders;
    private final Map<String,String> cancellations;
    private final Map<String,String> pendingCancellations;
    private final Map<String,String> terminalCustody;

    NativePlanetkillerUse(SectorAPI sector,CareerTransfers transfers) {
        this.sector=sector;
        this.transfers=transfers;
        orders=CareerBoard.table(sector.getPersistentData(),"planetkillerSelectedBranch");
        cancellations=CareerBoard.table(sector.getPersistentData(),"planetkillerCancelledRequests");
        pendingCancellations=CareerBoard.table(sector.getPersistentData(),"planetkillerPendingCancellation");
        terminalCustody=CareerBoard.table(sector.getPersistentData(),"planetkillerTerminalCustody");
    }

    record Cancellation(String award,String request) {
        Cancellation {
            CareerBoard.word(award,210);
            if (!UUID.fromString(request).toString().equals(request)) throw new IllegalArgumentException("行星杀手撤约编号无效");
        }
        Map<String,Object> wire() {return Map.of("award",award,"request",request);}
        static Cancellation read(Map<String,Object> raw) {return new Cancellation((String)raw.get("award"),(String)raw.get("request"));}
    }

    Cancellation pendingCancellation(String owner) {
        String raw=pendingCancellations.get(owner);
        return raw==null?null:Cancellation.read(CoopJson.parseObject(raw));
    }

    void askCancellation(String owner,String award) {
        pendingCancellations.computeIfAbsent(owner,ignored->json(new Cancellation(award,UUID.randomUUID().toString()).wire()));
    }

    boolean receivedCancellation(String owner,Cancellation cancellation) {
        if (!cancellation.equals(pendingCancellation(owner))) return false;
        pendingCancellations.remove(owner);
        return true;
    }

    String cancelUnexecuted(String actor,Cancellation request,Map<String,Object> checkpoint,
                            NativePatherPlanetkiller pather,NativeExecutorTruce executor) {
        String award=request.award(), identity=json(List.of(actor,award));
        String earlier=cancellations.get(request.request());
        if (earlier!=null) return identity.equals(earlier)?"CANCELED":"BLOCKED";
        String order=orders.get(award);
        if (order!=null) {
            var reserved=CoopJson.parseObject(order);
            var parties=(List<?>)CoopJson.parse((String)reserved.get("binding"));
            if (!actor.equals(parties.get(0)) || !"RESERVED".equals(reserved.get("state"))) return "BLOCKED";
        }
        if (!transfers.deliveredRecoveredPlanetkiller(actor,award)
                || terminalCustody.containsKey(award) || !pather.canCancel(actor,award) || !executor.canCancel(actor,award)) return "BLOCKED";
        if (!(checkpoint.get("planetkiller") instanceof Map<?,?> original)
                || !actor.equals(original.get("owner")) || !award.equals(original.get("award"))) return "WAIT";
        if (!"READY".equals(original.get("status"))) return "BLOCKED";
        pather.cancelUnexecuted(award);
        executor.cancelUnexecuted(actor,award);
        orders.remove(award);
        cancellations.put(request.request(),identity);
        return "CANCELED";
    }

    static Offer offer(String award,SectorEntityToken target,PersonAPI person,String branch) {
        String destination=CoopWorldIdentityRegistry.entityKey(target);
        if (award==null || destination==null || person==null || person.getId()==null) return null;
        return new Offer(award,destination,person.getId(),Branch.valueOf(branch));
    }

    private static String binding(String actor,Branch branch,String destination,String contact) {
        return json(List.of(actor,branch.name(),destination,contact));
    }

    private static String state(String binding,boolean completed) {return json(Map.of("binding",binding,"state",completed?"COMPLETE":"RESERVED"));}

    boolean compatible(String actor,String award,Branch branch,String destination,String contact) {
        return transfers.deliveredRecoveredPlanetkiller(actor,award)
                && compatibleOrder(actor,award,branch,destination,contact);
    }

    private boolean compatibleOrder(String actor,String award,Branch branch,String destination,String contact) {
        String stored=orders.get(award);
        if (stored==null) return true;
        var row=CoopJson.parseObject(stored);
        return !"COMPLETE".equals(row.get("state")) && binding(actor,branch,destination,contact).equals(row.get("binding"));
    }

    boolean reserve(String actor,String award,Branch branch,String destination,String contact) {
        if (!compatible(actor,award,branch,destination,contact)) return false;
        orders.putIfAbsent(award,state(binding(actor,branch,destination,contact),false));
        return true;
    }

    boolean matches(String actor,String award,Branch branch,String destination,String contact) {
        String stored=orders.get(award);
        return stored!=null && binding(actor,branch,destination,contact).equals(CoopJson.parseObject(stored).get("binding"));
    }

    void completed(String actor,String award,Branch branch,String destination,String contact) {
        if (matches(actor,award,branch,destination,contact)) orders.put(award,state(binding(actor,branch,destination,contact),true));
    }

    boolean direct(String actor,CampaignFleetAPI fleet,Offer offer) {
        if (offer.branch()==Branch.PATHER || fleet==null || !fleet.isAlive() || fleet.getBattle()!=null) return false;
        var target=CoopWorldIdentityRegistry.resolveEntity(sector,offer.destination());
        var market=target==null?null:target.getMarket();
        if (market==null || market.getPrimaryEntity()!=target || !market.isInEconomy()
                || sector.getEconomy()==null || market!=sector.getEconomy().getMarket(market.getId())
                || !NativeCareerMissions.near(fleet,target) || market.getCommDirectory()==null) return false;
        var entry=market.getCommDirectory().getEntryForPerson(offer.contact());
        if (entry==null || entry.isHidden() || !(entry.getEntryData() instanceof PersonAPI person)
                || person.getMarket()!=market || person.getFaction()==null || !offer.branch().faction.equals(person.getFaction().getId()))
            return false;
        String contact=offer.branch()==Branch.EXECUTOR?person.getPostId():offer.contact();
        if (offer.branch()==Branch.EXECUTOR && !matches(actor,offer.award(),offer.branch(),offer.destination(),contact)) return false;
        return reserve(actor,offer.award(),offer.branch(),offer.destination(),contact);
    }

    void readCompletion(String actor,Map<String,Object> checkpoint) {
        if (!(checkpoint.get("planetkiller") instanceof Map<?,?> seal) || !actor.equals(seal.get("owner"))
                || !(seal.get("award") instanceof String award) || !transfers.deliveredRecoveredPlanetkiller(actor,award)) return;
        if ("REVIEW".equals(seal.get("status"))) {
            terminalCustody.putIfAbsent(award,"REVIEW");
            return;
        }
        if (!"COMPLETE".equals(seal.get("status"))) return;
        terminalCustody.put(award,"COMPLETE");
        if (!(seal.get("selection") instanceof Map<?,?> data)) return;
        var offer=Offer.read(coop.compat.CoopNexCommandLedger.map(data));
        if (!offer.award().equals(seal.get("award"))) return;
        String contact=offer.contact();
        if (offer.branch()==Branch.EXECUTOR) {
            var target=CoopWorldIdentityRegistry.resolveEntity(sector,offer.destination());
            var market=target==null?null:target.getMarket();
            var directory=market==null?null:market.getCommDirectory();
            var entry=directory==null?null:directory.getEntryForPerson(contact);
            if (entry==null || !(entry.getEntryData() instanceof PersonAPI person)) return;
            contact=person.getPostId();
        }
        completed(actor,offer.award(),offer.branch(),offer.destination(),contact);
    }
}
