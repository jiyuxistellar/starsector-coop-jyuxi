package coop.save;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.characters.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.career.CareerAssetCheckpoint;
import coop.career.WreckLootReceipts;
import coop.campaign.CoopShipDetail;
import coop.campaign.CoopStoredShipDetails;
import coop.net.CoopJson;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import static coop.save.CoopAssetRevision.CARGO;
import static coop.save.CoopAssetRevision.WALLET;
import static coop.compat.CoopNexCommandLedger.json;

/** A bounded, typed image for local recovery. No network data is deserialized as engine objects. */
public final class CoopGuestFleetImage {
    private static final int MAX_PLAIN = 128 * 1024 * 1024;
    public static final int MAX_WIRE = 80 * 1024 * 1024;
    public static final int MAX_ARCHIVE_BYTES = coop.net.CoopReliableTextParts.MAX_PAYLOAD_BYTES;
    private static final String BACKUP = "coop.guestFleetRecovery.localBeforeReplacement.v1";
    private static final CoopStoredShipDetails SHIPS = new CoopStoredShipDetails(CoopGuestFleetImage.class);
    private CoopGuestFleetImage() {}

    static String tryCapture(SectorAPI sector, CampaignFleetAPI fleet, CoopGuestSnapshot summary) {
        try {
            CareerAssetCheckpoint.requireStable();
            if (CoopDebrisCargo.localHold(sector.getPersistentData())) return "";
            var values=new LinkedHashMap<>(capture(sector,fleet));
            String owner=summary.getPlayerId();
            var wreck=WreckLootReceipts.portable(sector,owner);
            var assets=CareerAssetCheckpoint.portable(sector,owner);
            values.put("assetCheckpoint",assets);
            if (!wreck.isEmpty()) values.put("wreckSalvage",wreck);
            if (fleet.getFleetData().getMembersListCopy().size() != summary.getShips().size()
                    || fleet.getFleetData().getOfficersCopy().size() != summary.getOfficers().size()
                    || fleet.getCargo().getStacksCopy().stream().filter(x->!placeholder(x)).count() != summary.getCargo().size()) return "";
            var cargo=object(values.get("cargo"));
            var cargoRevision=CARGO.record(sector.getPersistentData(),owner,cargo,cargo.isEmpty()
                    && !CareerAssetCheckpoint.hasSettledAssets(assets) && !WreckLootReceipts.hasAppliedClaims(wreck));
            if (sector.getPersistentData().containsKey("coop.guestSnapshots.supplyDebits.v1")) {
                var debits=CoopDebrisCargo.castDebits(sector.getPersistentData());
                if (!debits.isEmpty()) values.put("supplyDebits",new TreeMap<>(debits));
            }
            if (cargoRevision!=null) values.put("cargoRevision",cargoRevision.wire());
            float balance=Float.parseFloat(string(values,"credits"));
            coop.presence.Flight.log("CAREER","WALLET_SAMPLE","CHANGE","INFO","SNAPSHOT_ONLY","","",owner,"","observed",balance,"unit","CREDITS");
            var walletRevision=CoopGuestWalletImage.record(sector,owner,balance,CareerAssetCheckpoint.walletOnly(assets));
            if (walletRevision!=null) values.put("walletRevision",walletRevision.wire());
            var progress = object(values.get("career")).get("progress");
            if (progress != null) {
                var revision = CoopAssetRevision.PROGRESS.record(sector.getPersistentData(), owner, progress, false);
                values.put("progressRevision", revision.wire());
            }
            summary.setCredits(balance);
            return pack(values);
        } catch (RuntimeException | IOException | LinkageError unavailable) {
            // The old inventory summary remains readable when the installed mod has a custom state.
            return "";
        }
    }

    public static void recordCargoChange(SectorAPI sector,String player) {
        if (sector==null || player==null || player.isBlank()) return;
        CargoAPI cargo;
        try {
            var fleet=sector.getPlayerFleet();
            cargo=fleet==null?null:fleet.getCargo();
            if (cargo==null) return;
        } catch (RuntimeException | LinkageError unavailable) {return;}
        try {
            if (CoopDebrisCargo.localHold(sector.getPersistentData())) return;
            if (!CARGO.identity(sector.getPersistentData(),player).isEmpty())
                CARGO.record(sector.getPersistentData(),player,inventory(cargo),false);
        } catch (RuntimeException | LinkageError unavailable) {
            // A nonportable stack cannot advance the last verified inventory.
        }
        try {
            CoopGuestWalletImage.record(sector,player,cargo.getCredits().get(),CareerAssetCheckpoint.walletCheckpoint(sector,player));
        } catch (RuntimeException | LinkageError unavailable) {
            // Keep the last verified balance when the native wallet is unavailable.
        }
    }

    public static String assetRevision(SectorAPI sector,String player) {
        if (sector==null || player==null || player.isBlank()) return "";
        var save=sector.getPersistentData();
        return CARGO.identity(save,player)+"|"+WALLET.identity(save,player);
    }

    static Map<String,Object> capture(SectorAPI sector, CampaignFleetAPI fleet) {
        Map<String,Object> hulls = new TreeMap<>(), officers = new TreeMap<>(), promotions = new TreeMap<>();
        var player = sector.getPlayerPerson();
        for (var data : fleet.getFleetData().getOfficersCopy()) {
            var person = data.getPerson();
            if (person == player || person.isPlayer() || person.getId() == null || person.getId().isBlank()
                    || officers.putIfAbsent(person.getId(), describe(person)) != null)
                throw new IllegalArgumentException("Unknown officer identity");
            promotions.put(person.getId(),Map.of("made",Boolean.toString(data.isMadePicks()),"skills",List.copyOf(data.getSkillPicks())));
        }
        for (var member : fleet.getFleetData().getMembersListCopy()) {
            var detail = Objects.requireNonNull(SHIPS.captureShipDetail(member));
            var tracker = Objects.requireNonNull(member.getRepairTracker());
            var captain = member.getCaptain();
            String captainId = captain == null || captain.isDefault() ? "" :
                    captain == player || captain.isPlayer() ? "$player" : captain.getId();
            if (!captainId.isEmpty() && !captainId.equals("$player") && !officers.containsKey(captainId))
                throw new IllegalArgumentException("Captain outside the officer roster");
            var tags = new ArrayList<>(member.getVariant().getTags());
            Collections.sort(tags);
            var row = Map.of("refit",detail.encode(),"captain",captainId,"moth",bit(tracker.isMothballed()),
                    "crash",bit(tracker.isCrashMothballed()),"prior",Float.toString(tracker.getCRPriorToMothballing()),"tags",tags);
            if (hulls.putIfAbsent(member.getId(), row) != null) throw new IllegalArgumentException("Duplicate ship id");
        }
        var flagship = fleet.getFlagship();
        if (flagship == null || !hulls.containsKey(flagship.getId())) throw new IllegalArgumentException("Missing flagship");
        return Map.of("career",CoopGuestCareerKnowledge.capture(sector),"promotions",promotions,"ships",hulls,"officers",officers,"flagship",flagship.getId(),"cargo",inventory(fleet.getCargo()),
                "credits",Float.toString(fleet.getCargo().getCredits().get()));
    }

    private static Map<String,Object> describe(PersonAPI person) {
        var stats = person.getStats();
        Map<String,Object> row = new TreeMap<>(), skills = new TreeMap<>();
        for (var skill : stats.getSkillsCopy()) if (skill.getLevel() > 0f)
            skills.put(skill.getSkill().getId(), Float.toString(skill.getLevel()));
        row.put("skills", skills);
        row.put("level",stats.getLevel()); row.put("xp", Long.toString(stats.getXP())); row.put("points",stats.getPoints());
        row.put("first",trimNull(person.getName().getFirst())); row.put("last",trimNull(person.getName().getLast()));
        row.put("gender",person.getGender().name()); row.put("portrait",trimNull(person.getPortraitSprite()));
        row.put("rank",trimNull(person.getRankId())); row.put("post",trimNull(person.getPostId()));
        row.put("personality",person.getPersonalityAPI().getId()); row.put("faction",person.getFaction().getId());
        row.put("core",trimNull(person.getAICoreId()));
        row.put("tags",person.getTags().stream().sorted().toList());
        // Officer contracts may own live objects through memory. Only portable scalar flags are supported.
        Map<String,Object> memory = new TreeMap<>();
        var mem = person.getMemoryWithoutUpdate();
        for (String key : mem.getKeys()) {
            Object raw = mem.get(key);
            if (raw == null) continue;
            String kind = raw instanceof String ? "s" : raw instanceof Boolean ? "b" : raw instanceof Integer ? "i" :
                    raw instanceof Long ? "l" : raw instanceof Float ? "f" : raw instanceof Double ? "d" : "";
            if (kind.isEmpty()) throw new IllegalArgumentException("Officer script state is not portable");
            memory.put(key,List.of(kind,raw.toString(),Float.toString(mem.getExpire(key))));
        }
        row.put("memory", memory);
        return row;
    }

    public static final int MAX_PORTABLE_ASSET_CHARS = 8 * 1024 * 1024;
    private static final int MAX_PORTABLE_ASSET_BYTES = 32 * 1024 * 1024;
    private static final String PORTABLE_COMPRESSED = "Z1:";

    public static String portableFleetAsset(String manifest) {
        if (manifest.length() <= 20_000) return manifest;
        byte[] plain = manifest.getBytes(StandardCharsets.UTF_8);
        if (plain.length > MAX_PORTABLE_ASSET_BYTES) throw new IllegalArgumentException("特遣队资产清单过大");
        try {
            var compressed = new coop.util.CoopMemoryBuffer(coop.net.CoopReliableTextParts.MAX_PAYLOAD_BYTES+1024*1024);
            try (var stream = new GZIPOutputStream(compressed)) { stream.write(plain); }
            String encoded = PORTABLE_COMPRESSED + Base64.getEncoder().encodeToString(compressed.toByteArray());
            if (encoded.length() > MAX_PORTABLE_ASSET_CHARS) throw new IllegalArgumentException("特遣队资产清单过大");
            return encoded;
        } catch (IOException unavailable) {
            throw new IllegalArgumentException("特遣队资产清单无法封装", unavailable);
        }
    }

    public static Map<String, Object> fleetAssetFields(String manifest) {
        if (manifest.length() > MAX_PORTABLE_ASSET_CHARS) throw new IllegalArgumentException("特遣队资产清单过大");
        if (!manifest.startsWith(PORTABLE_COMPRESSED)) return CoopJson.parseObject(manifest);
        var compressed = Base64.getDecoder().decode(manifest.substring(PORTABLE_COMPRESSED.length()));
        try (var stream = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
            byte[] plain = stream.readNBytes(MAX_PORTABLE_ASSET_BYTES + 1);
            if (plain.length > MAX_PORTABLE_ASSET_BYTES) throw new IllegalArgumentException("特遣队资产清单过大");
            return CoopJson.parseObject(new String(plain, StandardCharsets.UTF_8));
        } catch (IOException unavailable) {
            throw new IllegalArgumentException("特遣队资产清单损坏", unavailable);
        }
    }

    /** One portable ship or officer for personal special-forces custody. */
    public record FleetAsset(FleetMemberAPI ship, OfficerDataAPI officer) {}

    public static String captureFleetAsset(FleetMemberAPI ship, OfficerDataAPI officer) {
        Map<String, Object> row = new TreeMap<>();
        if (ship != null) {
            var detail = Objects.requireNonNull(SHIPS.captureShipDetail(ship));
            var tracker = ship.getRepairTracker();
            row.put("ship", detail.encode());
            row.put("tags", ship.getVariant().getTags().stream().sorted().toList());
            row.put("condition", List.of(bit(tracker.isMothballed()), bit(tracker.isCrashMothballed()),
                    Float.toString(tracker.getCRPriorToMothballing())));
        }
        if (officer != null) {
            var person = officer.getPerson();
            if (person.isPlayer() || person.getId() == null || person.getId().isBlank()) throw new IllegalArgumentException("invalid officer identity");
            row.put("officer", person.getId());
            row.put("profile", describe(person));
            row.put("promotions", Map.of("made", Boolean.toString(officer.isMadePicks()), "skills", List.copyOf(officer.getSkillPicks())));
            row.put("commandsShip", bit(ship != null && ship.getCaptain() == person));
        }
        if (row.isEmpty()) throw new IllegalArgumentException("empty fleet asset");
        return json(row);
    }

    public static FleetAsset prepareFleetAsset(String wire) {
        var row = fleetAssetFields(wire);
        FleetMemberAPI ship = null;
        OfficerDataAPI member = null;
        if (row.get("ship") instanceof String encoded) {
            var detail = CoopShipDetail.decode(encoded);
            var condition = list(row.get("condition"));
            if (detail.memberId().isBlank() || condition.size() != 3) throw new IllegalArgumentException("invalid ship transfer");
            ship = SHIPS.rebuildForRecovery(detail, ((Number)condition.get(0)).intValue() == 1,
                    ((Number)condition.get(1)).intValue() == 1, Float.parseFloat((String)condition.get(2)));
            for (Object tag : list(row.get("tags"))) ship.getVariant().addTag((String)tag);
        }
        if (row.get("officer") instanceof String id) {
            member = Global.getFactory().createOfficerData(officer(id, object(row.get("profile"))));
            restorePicks(member, object(row.get("promotions")));
            if (ship != null && number(row, "commandsShip") == 1) ship.setCaptain(member.getPerson());
        }
        if (ship == null && member == null) throw new IllegalArgumentException("empty fleet asset");
        return new FleetAsset(ship, member);
    }

    public static Map<String, String> portableOfficerNames(CoopGuestSnapshot snapshot) {
        if (snapshot == null || snapshot.getFleetImage().isEmpty()) return Map.of();
        try {
            var result = new TreeMap<String, String>();
            object(unpack(snapshot.getFleetImage()).get("officers")).forEach((id, raw) -> {
                var row = object(raw);
                result.put(id, (string(row, "first") + ' ' + string(row, "last")).trim());
            });
            return Map.copyOf(result);
        } catch (RuntimeException | IOException unavailable) { return Map.of(); }
    }

    // Recovery snapshots are mutable. A cached proof only covers the exact input
    // it was built from, even when a transport or recovery preview reuses the object.
    private record Checked<T>(String image, String owner, long time, double credits, T proof) {
        Checked(CoopGuestSnapshot s, T proof) {
            this(s.getFleetImage(), s.getPlayerId(), s.getCapturedAtMillis(), s.getCredits(), proof);
        }
        boolean matches(CoopGuestSnapshot s) {
            return image.equals(s.getFleetImage()) && Objects.equals(owner, s.getPlayerId())
                    && time == s.getCapturedAtMillis() && credits == s.getCredits();
        }
    }

    /** A full fleet manifest cannot fall back to a compact receipt after failing asset checks. */
    public static Map<String,Object> portableSalvage(CoopGuestSnapshot snapshot) {
        if (snapshot == null || snapshot.getFleetImage().isEmpty()) return Map.of();
        var proof = archivedAssets(snapshot);
        if (proof != null) {
            return proof.salvage() instanceof Map<?,?> ? Map.copyOf(object(proof.salvage())) : Map.of();
        }
        // A stand-alone wreck receipt has no fleet or wallet. Its consumers still
        // check the authenticated owner, original operation and commodity claims.
        try {
            var compact = unpack(snapshot.getFleetImage());
            if (compact.size() == 1 && compact.get("wreckSalvage") instanceof Map<?,?> rows)
                return Map.copyOf(object(rows));
        } catch (IOException | RuntimeException invalid) {
            return Map.of();
        }
        return Map.of();
    }

    static String pack(Map<String,Object> values) throws IOException {
        String image=json(values);
        byte[] bytes = image.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_PLAIN) return "";
        coop.util.CoopMemoryBuffer compressed = new coop.util.CoopMemoryBuffer(coop.net.CoopReliableTextParts.MAX_PAYLOAD_BYTES+1024*1024);
        try (GZIPOutputStream stream = new GZIPOutputStream(compressed)) { stream.write(bytes); }
        String wire = Base64.getEncoder().encodeToString(compressed.toByteArray());
        return wire.length() <= MAX_WIRE ? wire : "";
    }

    static Map<String, Object> unpack(String wire) throws IOException {
        byte[] compressed = Base64.getDecoder().decode(wire);
        try (var stream = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
            byte[] raw = stream.readNBytes(MAX_PLAIN + 1);
            if (raw.length > MAX_PLAIN) throw new IOException("舰队归档超出上限");
            return CoopJson.parseObject(new String(raw, StandardCharsets.UTF_8));
        }
    }

    // RC8 persists a shared zero-sized NULL divider (V03 ref 41377).
    // The summary already excludes it. A missing stack or a real zero-sized item remains invalid.
    private static boolean placeholder(com.fs.starfarer.api.campaign.CargoStackAPI stack){
        return stack!=null && stack.isNull() && stack.getType()==CargoAPI.CargoItemType.NULL && stack.getSize()==0;
    }
    static SortedMap<String,Object> inventory(CargoAPI cargo) {
        SortedMap<String,Double> amounts = new TreeMap<>();
        Double observedSupplies=null;
        for (var stack : cargo.getStacksCopy()) {
            if(placeholder(stack))continue;
            if (stack == null || stack.isNull() || !Float.isFinite(stack.getSize()) || stack.getSize() <= 0)
                throw new IllegalArgumentException("Invalid cargo stack");
            String kind = stack.getType().name(), id, data = "", hasData = "";
            boolean commodity=stack.isCommodityStack();
            if (commodity) id = stack.getCommodityId();
            else if (stack.isWeaponStack()) id = stack.getWeaponSpecIfWeapon().getWeaponId();
            else if (stack.isFighterWingStack()) id = stack.getFighterWingSpecIfWing().getId();
            else if (stack.isSpecialStack()) {
                var item = stack.getSpecialDataIfSpecial();
                id = item.getId();
                if (item.getData() != null) { data = item.getData(); hasData = "1"; }
            } else throw new IllegalArgumentException("Unknown cargo type");
            if (id == null || id.isBlank()) throw new IllegalArgumentException("Unknown cargo id");
            Double amount=amounts.merge(json(List.of(kind,id,hasData,data)),(double)stack.getSize(),Double::sum);
            if(coop.presence.Flight.on() && commodity && "supplies".equals(id))observedSupplies=amount;
        }
        SortedMap<String,Object> result = new TreeMap<>();
        if(coop.presence.Flight.on() && observedSupplies!=null)coop.presence.Flight.log("CAREER","SUPPLY_SAMPLE","CHANGE","INFO","INVENTORY_ONLY","","","","","observed",observedSupplies,"unit","SUPPLIES","source",coop.presence.Flight.ref(cargo));
        amounts.forEach((k,v) -> result.put(k,Float.toString(v.floatValue())));
        return result;
    }

    private record AssetImage(Map<String,Object> checkpoint,Object salvage,Object cargo,Object credits,
                              CoopAssetRevision.Revision revision,CoopGuestWalletImage.Checkpoint wallet) {
        boolean pristineCargo() {
            return cargo instanceof Map<?,?> rows && rows.isEmpty() && (revision==null || revision.path().size()==1)
                    && !CareerAssetCheckpoint.hasSettledAssets(checkpoint) && !WreckLootReceipts.hasAppliedClaims(salvage);
        }
    }
    private static final Map<CoopGuestSnapshot,Checked<AssetImage>> ASSET_IMAGES = new WeakHashMap<>();

    private static synchronized AssetImage archivedAssets(CoopGuestSnapshot snapshot) {
        if (snapshot == null || snapshot.getFleetImage().isEmpty()) return null;
        var prior = ASSET_IMAGES.get(snapshot);
        if (prior != null && prior.matches(snapshot)) return prior.proof();
        try {
            var image = unpack(snapshot.getFleetImage());
            var checkpoint = CareerAssetCheckpoint.validate(image.get("assetCheckpoint"), snapshot.getPlayerId());
            var proof = new AssetImage(checkpoint, image.get("wreckSalvage"), image.get("cargo"), image.get("credits"),
                    CoopAssetRevision.verified(image.get("cargoRevision"), image.get("cargo")),
                    confirmedWallet(snapshot, image, checkpoint));
            ASSET_IMAGES.put(snapshot, new Checked<>(snapshot, proof));
            return proof;
        } catch (RuntimeException | IOException corrupt) { return null; }
    }

    // A temporary encounter roster can be impossible to archive (e.g. no flagship). Preserve the
    // same full character sheet, revision, native cargo and wallet, never install it as a fleet.
    private static final String FORCE_ONLY="force33:";
    public static boolean paymentOnly(CoopGuestSnapshot snapshot){
        return snapshot!=null && snapshot.getFleetImage().startsWith(FORCE_ONLY);
    }
    public static ForceImage paymentEvidence(SectorAPI sector,CoopGuestSnapshot snapshot) {
        if(snapshot==null || sector==null || snapshot.getPlayerId()==null || snapshot.getPlayerId().isBlank()
                || CoopDebrisCargo.localHold(sector.getPersistentData()))return null;
        CareerAssetCheckpoint.requireStable();
        var stats=sector.getPlayerStats();
        if(stats==null || stats.getLevel()<1)return null;
        var cargo=sector.getPlayerFleet().getCargo();
        float credits=cargo.getCredits().get();
        if(!Float.isFinite(credits))return null;
        var manifest=inventory(cargo);
        var progress=CoopPersonalProgress.capture(stats);
        var revision=CoopAssetRevision.PROGRESS.record(sector.getPersistentData(),snapshot.getPlayerId(),progress,false);
        try {
            var packed=pack(Map.of("career",Map.of("progress",progress),"progressRevision",revision.wire(),
                    "credits",Float.toString(credits),"cargo",manifest));
            if(packed.isBlank() || packed.length()+FORCE_ONLY.length()>MAX_WIRE)return null;
            snapshot.setFleetImage(FORCE_ONLY+packed);
            return forceImage(snapshot);
        }catch(IOException unavailable){return null;}
    }

    /** Copy just the witnessed payment fields. A retry must never become a fallback fleet archive. */
    public static String paymentCopy(CoopGuestSnapshot snapshot) {
        if(paymentOnly(snapshot))return snapshot.encodeBody();
        try{
            var full=unpack(snapshot.getFleetImage());
            var packed=pack(Map.of("career",Map.of("progress",object(full.get("career")).get("progress")),
                    "progressRevision",full.get("progressRevision"),"credits",full.get("credits"),"cargo",full.get("cargo")));
            if(packed.isEmpty() || FORCE_ONLY.length()+packed.length()>MAX_WIRE)return "";
            var copy=CoopGuestSnapshot.decodeBody(snapshot.encodeBody());
            copy.setFleetImage(FORCE_ONLY+packed);
            return copy.encodeBody();
        }catch(IOException unreadable){
            throw new IllegalStateException("无法封存原追击付款凭据",unreadable);
        }
    }
    public record ForceImage(String revision,String parent,int points,String other,String digest) {}
    /** A wallet-only image cannot witness spendStoryPoints. Compare adjacent full progress revisions. */
    public static ForceImage forceImage(CoopGuestSnapshot snapshot) {
        try {
            if (snapshot==null || snapshot.getFleetImage().isEmpty()) return null;
            String wire=snapshot.getFleetImage();
            var full=unpack(paymentOnly(snapshot)?wire.substring(FORCE_ONLY.length()):wire);
            var progress=object(object(full.get("career")).get("progress"));
            var revision=CoopAssetRevision.verified(full.get("progressRevision"),progress);
            if (revision==null || revision.path().isEmpty()) return null;
            var rest=new TreeMap<>(progress);
            int points=Integer.parseInt((String)rest.remove("story"));
            if (points<0) return null;
            // Native confirmation may add bonus XP. It may not change earned XP, skills, cargo or credits.
            rest.remove("bonus");rest.remove("deferred");
            var path=revision.path();
            String hash=coop.handshake.CoopChecksum.sha256Text(coop.compat.CoopNexCommandLedger.json(
                    List.of(snapshot.getPlayerId(),snapshot.getSessionId(),snapshot.getCampaignId(),
                            full.get("credits"),full.get("cargo"),rest)));
            return new ForceImage(revision.head(),path.size()>1?path.get(path.size()-2):"",points,hash,
                    coop.handshake.CoopChecksum.sha256Text(snapshot.encodeBody()));
        } catch (RuntimeException | IOException unreadable) {return null;}
    }

    public static Map<String,Object> assetCheckpoint(CoopGuestSnapshot snapshot) {
        var assets=archivedAssets(snapshot);
        if (assets!=null) return assets.checkpoint();
        var wallet=CoopGuestWalletImage.read(snapshot);
        return wallet==null?Map.of():wallet.book();
    }

    public static boolean recoverable(CoopGuestSnapshot snapshot) {
        return snapshot!=null && (!snapshot.getFleetImage().isEmpty() || CoopGuestWalletImage.read(snapshot)!=null);
    }

    public static CoopGuestSnapshot walletFromComplete(CoopGuestSnapshot snapshot) {
        var wallet=completeWallet(snapshot);
        return wallet==null?snapshot:CoopGuestWalletImage.fromVerifiedCargo(snapshot,wallet);
    }

    static CoopGuestWalletImage.Checkpoint completeWallet(CoopGuestSnapshot snapshot) {
        var full=archivedAssets(snapshot);
        return full==null?null:full.wallet();
    }

    static boolean missedLegacyRestore(SectorAPI sector,CoopGuestSnapshot snapshot) {
        try {
            var saved=archivedAssets(snapshot);
            if (saved==null || saved.revision()==null || saved.pristineCargo()
                    || !(saved.cargo() instanceof Map<?,?> archived) || archived.isEmpty() || saved.wallet().balance()<=0) return false;
            String owner=snapshot.getPlayerId();
            var data=sector.getPersistentData();
            var cargo=sector.getPlayerFleet().getCargo();
            var root=CARGO.current(data,owner);
            return root!=null && root.path().size()==1 && root.describes(Map.of()) && WALLET.current(data,owner)==null
                    && cargo.getCredits().get()==0 && inventory(cargo).isEmpty()
                    && ((Number)CareerAssetCheckpoint.portableLedger(sector,owner).get("revision")).longValue()==0
                    && !CareerAssetCheckpoint.hasSettledAssets(CareerAssetCheckpoint.portable(sector,owner))
                    && !WreckLootReceipts.hasAppliedClaims(WreckLootReceipts.portable(sector,owner));
        } catch (RuntimeException | LinkageError unavailable) {return false;}
    }

    private static CoopGuestWalletImage.Checkpoint confirmedWallet(CoopGuestSnapshot snapshot,Map<String,Object> image,
                                                                   Map<String,Object> checkpoint) {
        float balance=Float.parseFloat(string(image,"credits"));
        if (balance!=snapshot.getCredits()) throw new IllegalArgumentException("钱包与归档概要不一致");
        return CoopGuestWalletImage.verified(snapshot.getCapturedAtMillis(),balance,CareerAssetCheckpoint.walletOnly(checkpoint),
                image.get("walletRevision"));
    }

    // A captured battle prize can have no install-wide variant. Only its original complete
    // refit, keyed to this member and hull, can explain the empty stock id in the summary.
    static boolean provesPrivateRefits(CoopGuestSnapshot snapshot) {
        try {
            if (snapshot.getFleetImage().isEmpty() || paymentOnly(snapshot)) return false;
            var image=unpack(snapshot.getFleetImage());
            var rows=object(image.get("ships"));
            if (rows.size()!=snapshot.getShips().size() || image.get("assetCheckpoint")==null || !rows.containsKey(string(image,"flagship"))) return false;
            var seen=new HashSet<String>();
            var privateIds=new HashSet<String>();
            for (var ship:snapshot.getShips()) {
                String id=ship.getFleetMemberId();
                if (id==null || id.isBlank() || !seen.add(id)) return false;
                var row=object(rows.get(id));
                var detail=CoopShipDetail.decode(string(row,"refit"));
                if (!id.equals(detail.memberId()) || !ship.getHullId().equals(detail.hullSpecId())) return false;
                if (ship.getVariantId().isEmpty() &&
                        !coop.fleet.CoopShipLoadout.privateVariantId(id).equals(detail.baseVariantId())) {
                    // RC8 gives original fitted variants transient hexadecimal IDs. The
                    // summary omits non-streamable ids. Require the actual member's full
                    // native refit, not a guessed stock replacement or another ship's id.
                    if (!detail.baseVariantId().matches("[0-9a-f]{1,16}") || !privateIds.add(detail.baseVariantId())
                            || rows.containsKey(detail.baseVariantId()) || !detail.shipName().equals(ship.getShipName())
                            || !row.keySet().containsAll(Set.of("captain","tags","moth","crash","prior"))
                            || !(row.get("tags") instanceof List<?>) || !(row.get("captain") instanceof String)
                            || !Float.isFinite(Float.parseFloat(string(row,"prior")))
                            || detail.vents()<0 || detail.caps()<0
                            || !detail.encode().equals(string(row,"refit"))) return false;
                }
            }
            var checkpoint=CareerAssetCheckpoint.validate(image.get("assetCheckpoint"),snapshot.getPlayerId());
            CoopAssetRevision.verified(image.get("cargoRevision"),object(image.get("cargo")));
            return confirmedWallet(snapshot,image,checkpoint)!=null;
        } catch (IOException | RuntimeException corrupt) {
            return false;
        }
    }

    /** An authenticated image may replace the last complete image only if it keeps its durable proofs. */
    static boolean preservesAssetHistory(CoopGuestSnapshot previous,CoopGuestSnapshot replacement) {
        return assetHistoryConflict(previous,replacement).isEmpty();
    }

    /** Only lengths and the first divergent version, never inventory, owner or path tokens. */
    public static String cargoLineageForReview(CoopGuestSnapshot previous, CoopGuestSnapshot incoming) {
        if (previous == null || incoming == null || !Objects.equals(previous.getPlayerId(), incoming.getPlayerId())
                || !Objects.equals(previous.getCampaignId(), incoming.getCampaignId())
                || !Objects.equals(previous.getSeedString(), incoming.getSeedString())) return "scopeMismatch";
        var before = archivedAssets(previous);
        var after = archivedAssets(incoming);
        if (before == null || after == null) return "unreadable";
        List<String> a = before.revision() == null ? List.of() : before.revision().path();
        List<String> b = after.revision() == null ? List.of() : after.revision().path();
        int common = 0;
        while (common < a.size() && common < b.size() && a.get(common).equals(b.get(common))) common++;
        String cause = a.isEmpty() || b.isEmpty() ? "missing"
                : common < Math.min(a.size(), b.size()) ? "fork"
                : common < a.size() ? "behind"
                : common < b.size() ? "ahead"
                : Objects.equals(before.cargo(), after.cargo()) ? "same" : "inventory";
        return "hostDepth=" + a.size() + " guestDepth=" + b.size() + " common=" + common + " relation=" + cause;
    }

    // Stable field names only. Never emit serialized personal archives in error messages.
    static String assetHistoryConflict(CoopGuestSnapshot previous,CoopGuestSnapshot replacement) {
        if (previous==replacement) return "";
        var prior=archivedAssets(previous);
        if (prior==null) return "";
        var candidate=archivedAssets(replacement);
        if (candidate==null) return "invalidFleetImage";
        if (!prior.pristineCargo() && (candidate.pristineCargo() || prior.revision()!=null
                && (candidate.revision()==null || !candidate.revision().follows(prior.revision()))))
            return "cargoRevision";
        if (replacement.getCapturedAtMillis()<previous.getCapturedAtMillis()
                && !(prior.revision()!=null && candidate.revision()!=null && candidate.revision().follows(prior.revision())
                && candidate.revision().path().size()>prior.revision().path().size()))
            return "snapshotTime";
        if (!CoopGuestWalletImage.preserves(prior.wallet(),candidate.wallet())) return "walletRevision";
        if (CareerAssetCheckpoint.hasLaterOrDifferent(prior.checkpoint(),candidate.checkpoint())) return "assetCheckpoint";
        if (!WreckLootReceipts.preservesBatches(prior.salvage(),candidate.salvage())) return "salvageBatches";
        return WreckLootReceipts.hasLaterClaims(prior.salvage(),candidate.salvage())?"salvageClaims":"";
    }

    public static boolean conflictsWithCompleteArchive(CoopGuestSnapshot complete,CoopGuestSnapshot requested) {
        if (complete==null || complete==requested
                || !complete.getPlayerId().equals(requested.getPlayerId()) || !complete.getCampaignId().equals(requested.getCampaignId())
                || !complete.getSeedString().equals(requested.getSeedString())) return false;
        var current=archivedAssets(complete);
        if (current!=null && requested.getFleetImage().isEmpty()) {
            var wallet=CoopGuestWalletImage.read(requested);
            return wallet!=null && !CoopGuestWalletImage.preserves(current.wallet(),wallet);
        }
        var older=archivedAssets(requested);
        if (current==null || older==null) return false;
        return !preservesAssetHistory(complete,requested)
                || (CareerAssetCheckpoint.hasSettledAssets(current.checkpoint()) || WreckLootReceipts.hasAppliedClaims(current.salvage()))
                && (!Objects.equals(current.cargo(),older.cargo()) || !Objects.equals(current.credits(),older.credits()));
    }

    private static boolean keepCurrentCargo(SectorAPI sector,String owner,Map<String,Object> image,
                                            Map<String,Object> local,Map<String,Object> incoming) {
        var wreck=WreckLootReceipts.portable(sector,owner);
        var cargo=inventory(sector.getPlayerFleet().getCargo());
        var prior=CARGO.current(sector.getPersistentData(),owner);
        var replacement=CoopAssetRevision.verified(image.get("cargoRevision"),image.get("cargo"));
        boolean pristine=cargo.isEmpty() && (prior==null || prior.path().size()==1 && prior.describes(cargo))
                && !CareerAssetCheckpoint.hasSettledAssets(local) && !WreckLootReceipts.hasAppliedClaims(wreck);
        if (!pristine && prior!=null && (!prior.describes(cargo) || replacement==null || !replacement.follows(prior))) return true;
        if (CareerAssetCheckpoint.hasLaterOrDifferent(local,incoming)
                || WreckLootReceipts.hasLaterClaims(wreck,image.get("wreckSalvage"))) return true;
        if (!CareerAssetCheckpoint.hasSettledAssets(local) && !WreckLootReceipts.hasAppliedClaims(wreck)) return false;
        long localRevision=((Number)local.get("revision")).longValue();
        long savedRevision=((Number)incoming.getOrDefault("revision",0)).longValue();
        if (savedRevision>localRevision) return false;
        return !cargo.equals(image.get("cargo"));
    }

    public static String recoveryNote(SectorAPI sector,CoopGuestSnapshot snapshot) {
        if (snapshot==null || sector.getPlayerFleet()==null) return "";
        try {
            String owner=snapshot.getPlayerId();
            var local=CareerAssetCheckpoint.portable(sector,owner);
            float current=sector.getPlayerFleet().getCargo().getCredits().get();
            var walletRevision=WALLET.current(sector.getPersistentData(),owner);
            if (snapshot.getFleetImage().isEmpty()) {
                var wallet=CoopGuestWalletImage.read(snapshot);
                if (wallet==null) return "";
                return CoopGuestWalletImage.usable(wallet,local,current,walletRevision)
                        ?" 这份归档可恢复本人钱包和收付款凭据，余额 "+wallet.balance()+"。"
                        :walletDifference(current,wallet);
            }
            var image=unpack(snapshot.getFleetImage());
            var incoming=CareerAssetCheckpoint.validate(image.get("assetCheckpoint"),owner);
            var wallet=preferredWallet(snapshot,confirmedWallet(snapshot,image,incoming));
            String cash=CoopGuestWalletImage.usable(wallet,local,current,walletRevision)?"":walletDifference(current,wallet);
            if (keepCurrentCargo(sector,owner,image,local,incoming)) {
                return " 本人货舱和原单与归档有差异，保留现有货舱和本地原单供核对。"
                        +cargoDifferences(object(image.get("cargo")),inventory(sector.getPlayerFleet().getCargo()))+cash;
            }
            if (incoming.isEmpty()) return " 旧归档缺少个人资产检查点，仅能恢复当时保存的记录。"+cash;
            return cash;
        } catch (IOException | RuntimeException unavailable) {
            return " 原归档资产明细暂无法核对。";
        }
    }

    private static CoopGuestWalletImage.Checkpoint preferredWallet(CoopGuestSnapshot snapshot,CoopGuestWalletImage.Checkpoint baseline) {
        var attached=CoopGuestWalletImage.read(snapshot);
        return CoopGuestWalletImage.preserves(baseline,attached)?attached:baseline;
    }

    private static String walletDifference(float current,CoopGuestWalletImage.Checkpoint archive) {
        return " 钱包记录待核，保留本人当前余额 "+current+"，归档余额 "+archive.balance()+"。";
    }

    private static String cargoDifferences(Map<String,Object> archived,Map<String,Object> actual) {
        var keys=new TreeSet<>(archived.keySet());
        keys.addAll(actual.keySet());
        var conflicts=new ArrayList<String>();
        int different=0;
        for (String key:keys) {
            Object before=archived.getOrDefault(key,"0"), after=actual.getOrDefault(key,"0");
            if (Objects.equals(before,after)) continue;
            different++;
            if (conflicts.size()<4) {
                var stack=list(CoopJson.parse(key));
                String item=(String)stack.get(1);
                if ("1".equals(stack.get(2))) item+="（"+stack.get(3)+"）";
                conflicts.add(item+"（归档 "+before+"，当前 "+after+"）");
            }
        }
        return conflicts.isEmpty()?"":" 货量不同的项目有 "+String.join("、",conflicts)+(different>4?" 等 "+different+" 项。":"。");
    }

    static void canonicalizeRefits(Map<String,Object> image) {
        var canonical = new TreeMap<String,Object>();
        object(image.get("ships")).forEach((id,raw) -> {
            var row = new LinkedHashMap<>(object(raw));
            var refit = CoopShipDetail.decode(string(row, "refit"));
            if (!id.equals(refit.memberId())) throw new IllegalStateException("Rebuilt ship identity mismatch");
            row.put("refit", refit.canonicalKey());
            canonical.put(id, row);
        });
        image.put("ships", canonical);
    }

    /** Returns the unresolved differences when only part of the archive could be applied. */
    public static String restore(SectorAPI sector, CoopGuestSnapshot snapshot) throws IOException {
        if (CoopDebrisCargo.localHold(sector.getPersistentData())) throw new IllegalStateException("碎片场货舱正在核对，请稍后恢复");
        CareerAssetCheckpoint.requireStable();
        var fleet = Objects.requireNonNull(sector.getPlayerFleet());
        if (fleet.getBattle() != null) throw new IllegalStateException("战斗期间无法恢复归档");
        if (snapshot.getFleetImage().isEmpty()) {
            return restoreWallet(sector,snapshot,fleet.getCargo());
        }
        Map<String,Object> image = unpack(snapshot.getFleetImage());
        String owner=snapshot.getPlayerId();
        var local=CareerAssetCheckpoint.portable(sector,owner);
        var incoming=CareerAssetCheckpoint.validate(image.get("assetCheckpoint"),owner);
        boolean keepCargo=keepCurrentCargo(sector,owner,image,local,incoming);
        var restoreSalvage=WreckLootReceipts.restore(sector,owner,keepCargo?null:image.get("wreckSalvage"));
        var assets=keepCargo?local:incoming;
        var wallet=preferredWallet(snapshot,confirmedWallet(snapshot,image,incoming));
        float localBalance=fleet.getCargo().getCredits().get();
        var localWallet=WALLET.current(sector.getPersistentData(),owner);
        boolean keepWallet=!CoopGuestWalletImage.usable(wallet,local,localBalance,localWallet);
        boolean keepRoster=keepCargo || keepWallet;
        var walletBook=keepWallet?CareerAssetCheckpoint.walletOnly(local):wallet.book();
        if (!walletBook.isEmpty()) assets=CareerAssetCheckpoint.mergeWallet(assets,walletBook);
        var restoreAssets=CareerAssetCheckpoint.prepareRestore(sector,owner,assets);
        var restorePriorAssets=CareerAssetCheckpoint.backup(sector,owner,local);
        var cargoRevision=CoopAssetRevision.verified(image.remove("cargoRevision"),image.get("cargo"));
        var progressRevision = CoopAssetRevision.verified(image.remove("progressRevision"),
                image.containsKey("career") ? object(image.get("career")).get("progress") : null);
        image.remove("walletRevision");
        image.remove("supplyDebits"); // Audit metadata, not part of the physical fleet.
        image.remove("wreckSalvage");
        image.remove("assetCheckpoint");
        Map<String,Object> shipRows = object(image.get("ships")), officerRows = object(image.get("officers"));
        if (shipRows.isEmpty() || shipRows.size() != snapshot.getShips().size() || officerRows.size() != snapshot.getOfficers().size()
                || !shipRows.keySet().equals(new HashSet<>(snapshot.getShips().stream().map(CoopGuestSnapshot.Ship::getFleetMemberId).toList())))
            throw new IllegalArgumentException("舰船清单不一致");
        var officers = new LinkedHashMap<String,PersonAPI>();
        officerRows.forEach((id,row) -> officers.put(id,officer(id,object(row))));
        Map<String,FleetMemberAPI> ships = new LinkedHashMap<>();
        for (var archived : snapshot.getShips()) {
            String id = archived.getFleetMemberId();
            var row = object(shipRows.get(id));
            var detail = CoopShipDetail.decode(string(row,"refit"));
            if (!id.equals(detail.memberId()) || !archived.getHullId().equals(detail.hullSpecId())) throw new IllegalArgumentException("舰体编号不一致");
            var member = SHIPS.rebuildForRecovery(detail,number(row,"moth")==1,number(row,"crash")==1,
                    Float.parseFloat(string(row,"prior")));
            for (Object tag : list(row.get("tags"))) member.getVariant().addTag((String)tag);
            String captain = string(row,"captain");
            if (!captain.isEmpty()) member.setCaptain(captain.equals("$player") ? sector.getPlayerPerson() : Objects.requireNonNull(officers.get(captain)));
            ships.put(id,member);
        }
        var flagship = Objects.requireNonNull(ships.get(string(image,"flagship")));
        var cargo = Global.getFactory().createCargo(true);
        var manifest = object(image.get("cargo"));
        if (manifest.size() > CoopGuestSnapshotRecoveryExecutor.MAX_CARGO_STACKS) throw new IllegalArgumentException("货物记录过多");
        manifest.forEach((key,n) -> {
            var identity = list(CoopJson.parse(key));
            if (identity.size() != 4) throw new IllegalArgumentException("无效的货物类型");
            var type = CargoAPI.CargoItemType.valueOf((String)identity.get(0));
            String id = (String)identity.get(1);
            Object data = switch (type) {
                case RESOURCES -> { Objects.requireNonNull(Global.getSettings().getCommoditySpec(id)); yield id; }
                case WEAPONS -> { Objects.requireNonNull(Global.getSettings().getWeaponSpec(id)); yield id; }
                case FIGHTER_CHIP -> { Objects.requireNonNull(Global.getSettings().getFighterWingSpec(id)); yield id; }
                case SPECIAL -> { Objects.requireNonNull(Global.getSettings().getSpecialItemSpec(id));
                    yield new SpecialItemData(id,"1".equals(identity.get(2)) ? (String)identity.get(3) : null); }
                default -> throw new IllegalArgumentException("不支持的货物类型");
            };
            float count = Float.parseFloat((String)n);
            if (!Float.isFinite(count) || count <= 0) throw new IllegalArgumentException("无效的货物数量");
            cargo.addItems(type,data,count);
        });
        float credits = Float.parseFloat(string(image,"credits"));
        if (!Float.isFinite(credits) || credits < 0 || credits != (float)snapshot.getCredits() || !inventory(cargo).equals(manifest))
            throw new IllegalArgumentException("资金或货物与归档不一致");
        var restoredOfficers=new ArrayList<OfficerDataAPI>();
        var picks=image.containsKey("promotions")?object(image.get("promotions")):null;
        if(picks!=null && !picks.keySet().equals(officers.keySet()))throw new IllegalArgumentException("军官晋升记录不完整");
        for(var e:officers.entrySet()) {
            var officer=Global.getFactory().createOfficerData(e.getValue());
            if(picks!=null) restorePicks(officer,object(picks.get(e.getKey())));
            restoredOfficers.add(officer);
        }
        var contents = fleet.getFleetData();
        String unresolved=keepCargo?" 货舱和原单待核，保留本人当前记录。"+cargoDifferences(manifest,inventory(fleet.getCargo())):"";
        if (keepWallet) unresolved+=walletDifference(localBalance,wallet);
        var before = new LinkedHashMap<String,Object>();
        before.put("ships", new ArrayList<>(contents.getMembersListCopy()));
        before.put("officers", new ArrayList<>(contents.getOfficersCopy()));
        before.put("cargo",fleet.getCargo().createCopy()); before.put("credits",fleet.getCargo().getCredits().get());
        before.put("flagship",fleet.getFlagship());
        List<PersonAPI> originalCaptains = new ArrayList<>();
        for (var member : contents.getMembersListCopy()) originalCaptains.add(member.getCaptain());
        before.put("captains", originalCaptains);
        if(image.containsKey("career")) {
            before.put("career",CoopGuestCareerKnowledge.capture(sector));
            if (CoopGuestCareerKnowledge.hasNexCareerD()) before.put("nexDebtTarget",NexOpeningBackground.currentTarget(sector));
        }
        sector.getPersistentData().put(BACKUP, before);
        CareerAssetCheckpoint.beginMutation();
        try {
            Runnable finishProgress = () -> { };
            if (keepRoster) {
                var actual=capture(sector,fleet);
                for (String field:List.of("ships","officers","flagship","promotions")) image.put(field,actual.get(field));
                replaceCargo(fleet.getCargo(),keepCargo?null:cargo,keepWallet?localBalance:wallet.balance());
            } else {
                replace(fleet,new ArrayList<>(ships.values()),restoredOfficers,cargo,wallet.balance(),flagship,
                        ships.values().stream().map(FleetMemberAPI::getCaptain).toList());
            }
            if (keepCargo) image.put("cargo",inventory((CargoAPI)before.get("cargo")));
            image.put("credits",Float.toString(keepWallet?localBalance:wallet.balance()));
            if (image.containsKey("career")) {
                var career=new LinkedHashMap<>(object(image.get("career")));
                var localCareer=object(before.get("career"));
                if (keepCargo || keepWallet) CoopGuestCareerKnowledge.mergeAfterAssetConflict(career,localCareer);
                else if (localCareer.containsKey("nexMercenaries")) career.putIfAbsent("nexMercenaries",localCareer.get("nexMercenaries"));
                finishProgress = CoopGuestCareerKnowledge.prepareProgressRestore(sector,owner,career,localCareer,progressRevision);
                CoopGuestCareerKnowledge.apply(sector,career,snapshot.getPlayerId(),false);
            }
            var observed=new TreeMap<>(capture(sector,fleet));var expected=new TreeMap<>(image);
            observed.remove("career");expected.remove("career");
            if(picks==null && !keepRoster)observed.remove("promotions");
            // Refit maps and sets can iterate in another order on the new JVM. Only
            // canonicalize after checking exact membership and the ordered group bindings.
            canonicalizeRefits(observed);
            canonicalizeRefits(expected);
            if (!json(observed).equals(json(expected))) throw new IllegalStateException("写入后逐项回读不一致");
            restoreSalvage.run();
            restoreAssets.run();
            if (!keepCargo) CARGO.install(sector.getPersistentData(),owner,cargoRevision);
            if (!keepWallet) WALLET.install(sector.getPersistentData(),owner,wallet.revision());
            finishProgress.run();
        } catch (RuntimeException | LinkageError problem) {
            try { rollback(sector); }
            finally { restorePriorAssets.run(); }
            throw problem;
        } finally {
            CareerAssetCheckpoint.endMutation();
        }
        return unresolved;
    }

    private static String restoreWallet(SectorAPI sector,CoopGuestSnapshot snapshot,CargoAPI cargo) {
        var wallet=CoopGuestWalletImage.read(snapshot);
        if (wallet==null) throw new IllegalStateException("未找到本人可恢复的钱包");
        String owner=snapshot.getPlayerId();
        var credits=cargo.getCredits();
        var local=CareerAssetCheckpoint.portableLedger(sector,owner);
        float before=credits.get();
        if (!CoopGuestWalletImage.usable(wallet,local,before,WALLET.current(sector.getPersistentData(),owner)))
            return walletDifference(before,wallet);
        var install=CareerAssetCheckpoint.replaceWallet(sector,owner,local,wallet.book());
        CareerAssetCheckpoint.beginMutation();
        try {
            credits.set(wallet.balance());
            if (wallet.balance()!=credits.get()) throw new IllegalStateException("钱包回读不一致");
            install.run();
            WALLET.install(sector.getPersistentData(),owner,wallet.revision());
        } catch (RuntimeException | LinkageError failure) {
            credits.set(before);
            throw failure;
        } finally {
            CareerAssetCheckpoint.endMutation();
        }
        return "";
    }

    private static void restorePicks(OfficerDataAPI data,Map<String,Object> row) {
        var skills=list(row.get("skills"));var choiceState=row.get("made");
        if(skills.size()>128 || !("true".equals(choiceState) || "false".equals(choiceState)))
            throw new IllegalArgumentException("军官晋升选项无效");
        boolean made="true".equals(choiceState);
        var restored=new ArrayList<String>();
        for(Object token:skills) {
            if(!(token instanceof String id) || id.isBlank() || id.length()>160 || restored.contains(id))throw new IllegalArgumentException("军官技能编号无效");
            Objects.requireNonNull(Global.getSettings().getSkillSpec(id));restored.add(id);
        }
        if(made && !data.isMadePicks())data.makeSkillPicks(new Random(0));
        data.getSkillPicks().clear();data.getSkillPicks().addAll(restored);
        if(data.isMadePicks()!=made || !data.getSkillPicks().equals(restored))throw new IllegalStateException("无法还原军官的原始候选");
    }
    @SuppressWarnings("unchecked")
    private static void rollback(SectorAPI sector) {
        var old = object(sector.getPersistentData().get(BACKUP));
        replace(sector.getPlayerFleet(),(List<FleetMemberAPI>)old.get("ships"),(List<OfficerDataAPI>)old.get("officers"),
                (CargoAPI)old.get("cargo"),(Float)old.get("credits"),(FleetMemberAPI)old.get("flagship"),(List<PersonAPI>)old.get("captains"));
        if(old.containsKey("career")) {
            CoopGuestCareerKnowledge.apply(sector,object(old.get("career")),coop.seed.CoopSeedSync.currentLocalPlayerId(),true);
            if (old.containsKey("nexDebtTarget")) NexOpeningBackground.restoreTarget(sector,old.get("nexDebtTarget"));
        }
    }

    private static void replace(CampaignFleetAPI fleet, List<FleetMemberAPI> ships, List<OfficerDataAPI> officers,
            CargoAPI cargo, float credits, FleetMemberAPI flagship, List<PersonAPI> captains) {
        var contents = fleet.getFleetData();
        for (var member : contents.getMembersListCopy()) contents.removeFleetMember(member);
        for (var officer : contents.getOfficersCopy()) contents.removeOfficer(officer.getPerson());
        replaceCargo(fleet.getCargo(),cargo,credits);
        officers.forEach(contents::addOfficer);
        ships.forEach(contents::addFleetMember);
        if (flagship != null) contents.setFlagship(flagship);
        for (int i=0; i<ships.size(); i++) if (captains.get(i)!=null) ships.get(i).setCaptain(captains.get(i));
        contents.syncIfNeeded();
    }

    private static void replaceCargo(CargoAPI inventory,CargoAPI cargo,float credits) {
        if (cargo!=null) {
            for (var stack : inventory.getStacksCopy()) inventory.removeStack(stack);
            for (var stack : cargo.getStacksCopy()) inventory.addFromStack(stack);
        }
        if (inventory.getCredits().get()!=credits) inventory.getCredits().set(credits);
    }

    private static PersonAPI officer(String id, Map<String,Object> row) {
        if (id.isBlank() || id.equals("$player")) throw new IllegalArgumentException("军官编号无效");
        var person = Global.getFactory().createPerson();
        person.setId(id);
        person.setName(new FullName(string(row,"first"),string(row,"last"),FullName.Gender.valueOf(string(row,"gender"))));
        person.setFaction(string(row,"faction")); person.setPortraitSprite(string(row,"portrait"));
        person.setPersonality(string(row,"personality")); person.setRankId(string(row,"rank")); person.setPostId(string(row,"post"));
        if (!string(row,"core").isEmpty()) person.setAICoreId(string(row,"core"));
        for (Object tag : list(row.get("tags"))) person.addTag((String)tag);
        var stats = person.getStats();
        stats.setXP(Long.parseLong(string(row,"xp"))); stats.setLevel(number(row,"level")); stats.setPoints(number(row,"points"));
        object(row.get("skills")).forEach((name,level)-> {
            Objects.requireNonNull(Global.getSettings().getSkillSpec(name));
            stats.setSkillLevel(name, Float.parseFloat((String)level));
        });
        object(row.get("memory")).forEach((key,value) -> {
            var entry = list(value); String s = (String)entry.get(1);
            Object raw = switch ((String)entry.get(0)) {
                case "s" -> s; case "b" -> Boolean.valueOf(s); case "i" -> Integer.valueOf(s);
                case "l" -> Long.valueOf(s); case "f" -> Float.valueOf(s); case "d" -> Double.valueOf(s);
                default -> throw new IllegalArgumentException("军官记忆字段无法还原");
            };
            float days = Float.parseFloat((String)entry.get(2));
            if (days < 0) person.getMemoryWithoutUpdate().set(key,raw); else person.getMemoryWithoutUpdate().set(key,raw,days);
        });
        return person;
    }

    private static int bit(boolean b) { return b ? 1 : 0; }
    private static String trimNull(String s) { return s == null ? "" : s; }
    private static String string(Map<String,Object> data,String key) { return (String)Objects.requireNonNull(data.get(key)); }
    private static int number(Map<String,Object> data,String key) { return ((Number)Objects.requireNonNull(data.get(key))).intValue(); }
    @SuppressWarnings("unchecked") private static Map<String,Object> object(Object value) {
        if (!(value instanceof Map<?,?>)) throw new IllegalArgumentException("Invalid archive map");
        return (Map<String,Object>)value;
    }
    private static List<?> list(Object value) { return (List<?>)Objects.requireNonNull(value); }
}
