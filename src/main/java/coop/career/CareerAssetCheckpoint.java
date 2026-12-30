package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import coop.net.CoopJson;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.DoubleSupplier;

import static coop.compat.CoopNexCommandLedger.json;

/** Ordered local writes and portable receipts for assets that need a recoverable completion proof. */
public final class CareerAssetCheckpoint {
    private static final String ROOT = "coop.career.assetCheckpoint.v2.";
    static final String CREDIT_CARD = "salvage-credit-balance";
    static final String CREDIT_REVIEW_CARD = "salvage-credit-review.";
    private static final ThreadLocal<Boolean> WRITING = new ThreadLocal<>();
    private static final BigDecimal ZERO = BigDecimal.ZERO;

    private CareerAssetCheckpoint() {}

    public static void requireStable() {
        if (WRITING.get() != null) throw new IllegalStateException("个人资产仍在写入，请待本次操作结束");
    }

    public static void beginMutation() {requireStable();WRITING.set(Boolean.TRUE);}
    public static void endMutation() {WRITING.remove();}

    static boolean managed(CareerTransfers.Effect effect) {
        return NativePlanetkillerOwnership.recoveredAward(effect)
                || SharedGalatiaTutorial.isCoreDebit(effect)
                || CareerCoreGovernors.coreAsset(effect)
                || CareerGateHauler.activationAsset(effect)
                || CareerWormholeAnchors.KIND.equals(effect.kind())
                || CareerFacilityConstruction.MATERIALS.equals(effect.kind())
                || BarCommodityPurchases.isDelivery(effect)
                || HypershuntRepairs.KIT.equals(effect.kind())
                || DwellerSpecimenTransfers.EFFECT.equals(effect.kind())
                || CheapCommodityTrade.isDelivery(effect)
                || CoopNearbyDistress.cargoTransfer(effect)
                || effect.id().startsWith("wreck-loot:")
                || effect.id().contains(".fragments.loot.")
                || affectsWallet(effect);
    }

    static boolean isIncome(CareerTransfers.Effect effect) {
        return effect.quantity()>0 && ("CREDITS".equals(effect.kind()) || SalvageAssets.creditAmount(effect)!=null);
    }

    private static boolean affectsWallet(CareerTransfers.Effect effect) {
        return "CREDITS".equals(effect.kind()) || isIncome(effect);
    }

    private static String key(String owner) { return ROOT + CareerBoard.hash(owner); }

    @SuppressWarnings("unchecked")
    private static Map<String,Object> book(Map<String,Object> save,String owner) {
        Object existing=save.get(key(owner));
        if (existing instanceof Map<?,?>) return (Map<String,Object>) existing;
        var opened=emptyBook(owner);
        save.put(key(owner),opened);
        return opened;
    }

    private static Map<String,Object> emptyBook(String owner) {
        var opened=new LinkedHashMap<String,Object>();
        opened.put("version",2L);
        opened.put("owner",owner);
        opened.put("revision",0L);
        opened.put("checkpoint","");
        opened.put("carry","0");
        opened.put("unpaid",new LinkedHashMap<String,String>());
        opened.put("receipts",new LinkedHashMap<String,String>());
        return opened;
    }

    @SuppressWarnings("unchecked")
    static Map<String,String> records(Map<String,Object> book) {
        return (Map<String,String>)book.get("receipts");
    }

    @SuppressWarnings("unchecked")
    private static Map<String,String> unpaid(Map<String,Object> book) {
        return (Map<String,String>)book.computeIfAbsent("unpaid",ignored->new LinkedHashMap<String,String>());
    }

    static void revised(Map<String,Object> book) {
        long priorRevision=((Number)book.get("revision")).longValue();
        long revisedTo=Math.addExact(priorRevision,1);
        book.put("revision",revisedTo);
        book.put("checkpoint",UUID.randomUUID().toString());
        if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","ASSET_REVISION","WRITE","INFO","BOOK_CHANGED","","","","","scopeId",coop.presence.Flight.ref(book),"versionBefore",priorRevision,"versionAfter",revisedTo,"sideEffect","BOOK_WRITE");
    }

    static String receipt(Map<String,Object> save,CareerTransfers.Effect effect) {
        Object value=save.get(key(effect.player()));
        if (!(value instanceof Map<?,?> row) || !(row.get("receipts") instanceof Map<?,?> receipts)) return null;
        return (String)receipts.get(effect.id());
    }

    static boolean sameAuthority(Map<String,Object> save,CareerTransfers.Effect effect,String ticket) {
        try {
            if (ticket==null || !UUID.fromString(ticket).toString().equals(ticket)) return false;
            String raw=receipt(save,effect);
            if (raw==null) return true;
            var row=CoopJson.parseObject(raw);
            return !row.containsKey("authority") || ticket.equals(row.get("authority"));
        } catch (RuntimeException invalid) {return false;}
    }

    static void bindAuthority(Map<String,Object> save,CareerTransfers.Effect effect,String ticket) {
        var book=book(save,effect.player());
        String raw=records(book).get(effect.id());
        if (raw==null) return;
        var row=CoopJson.parseObject(raw);
        if (!"APPLIED".equals(row.get("state")) && !refusal(effect,row)
                || !effectHash(effect).equals(row.get("hash")) || row.containsKey("authority")) return;
        row.put("authority",ticket);
        records(book).put(effect.id(),json(row));
        revised(book);
    }

    static boolean matchesAuthority(Map<String,Object> snapshot,CareerTransfers.Effect effect,String ticket) {
        if (!(snapshot.get("receipts") instanceof Map<?,?> rows) || !(rows.get(effect.id()) instanceof String raw)) return false;
        return ticket!=null && ticket.equals(CoopJson.parseObject(raw).get("authority"));
    }

    static String effectHash(CareerTransfers.Effect effect) { return CareerBoard.hash(json(effect.wire())); }

    static String apply(Map<String,Object> save,CareerTransfers.Effect effect,String legacy,
                        CampaignFleetAPI fleet,NativePlanetkillerOwnership ownership) {
        var book=book(save,effect.player());
        String hash=effectHash(effect);
        String raw=records(book).get(effect.id());
        if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","ASSET_APPLY","READ","INFO",raw==null?"NEW":"EXISTING",effect.id(),"",effect.player(),"","scopeId",coop.presence.Flight.ref(book),"prior",raw!=null,"amount",effect.quantity(),"basis",coop.presence.Flight.hash("kind",effect.kind()),"sourceVersion",coop.presence.Flight.hash("effect",hash));
        if (raw!=null) {
            var row=CoopJson.parseObject(raw);
            if (!hash.equals(row.get("hash"))) {coop.presence.Flight.log("CAREER","ASSET_MATCH","CHECK","HOLD","CONTENT_CONFLICT",effect.id(),"",effect.player(),"");return "REVIEW";}
            if (!"RETRY".equals(row.get("state"))) {
                String cached=(String)row.get("state");
                coop.presence.Flight.log("CAREER","ASSET_MATCH","READ","SKIP","EXISTING",effect.id(),"",effect.player(),"","dedup",true,"outcome",coop.presence.Flight.outcome(cached),"sideEffect","NO_REAPPLY","rebuildable","BOOK_RECORD");
                return cached;
            }
            coop.presence.Flight.log("CAREER","ASSET_MATCH","READ","INFO","RETRY",effect.id(),"",effect.player(),"");
            legacy=null;
        }
        boolean wormhole=CareerWormholeAnchors.KIND.equals(effect.kind());
        if (legacy!=null && !wormhole) {
            var old=CoopJson.parseObject(legacy);
            if (!hash.equals(old.get("hash"))) {coop.presence.Flight.log("CAREER","ASSET_LEGACY","CHECK","HOLD","LEGACY_HASH",effect.id(),"",effect.player(),"");return "REVIEW";}
            if ("APPLIED".equals(old.get("state"))) {
                if (NativePlanetkillerOwnership.recoveredAward(effect)
                        && !ownership.hasAwardSeal(effect.player(),effect.id())) {coop.presence.Flight.log("CAREER","ASSET_LEGACY","CHECK","HOLD","AWARD_SEAL",effect.id(),"",effect.player(),"");return "REVIEW";}
                coop.presence.Flight.log("CAREER","ASSET_LEGACY","READ","INFO","PRIOR_APPLIED",effect.id(),"",effect.player(),"","sideEffect","NO_REAPPLY");
                return record(book,effect,"APPLIED",Map.of("legacy",1));
            }
            boolean resumable = (HypershuntRepairs.KIT.equals(effect.kind()) || DwellerSpecimenTransfers.EFFECT.equals(effect.kind()))
                    && "APPLYING".equals(old.get("state"));
            if (!"REFUSED".equals(old.get("state")) && !resumable) {coop.presence.Flight.log("CAREER","ASSET_LEGACY","CHECK","HOLD","UNRESOLVED_LEGACY",effect.id(),"",effect.player(),"");return "REVIEW";}
        }
        if (fleet==null || fleet.getCargo()==null || fleet.getBattle()!=null || WRITING.get()!=null
                || !affectsWallet(effect) && fleet.getFleetData()==null)
            return "WAIT";
        WRITING.set(Boolean.TRUE);
        try {
            if (NativePlanetkillerOwnership.recoveredAward(effect)) return unique(book,effect,fleet,ownership);
            if ("CREDITS".equals(effect.kind()) && effect.quantity()<0) return debit(book,effect,fleet.getCargo());
            if (SharedGalatiaTutorial.isCoreDebit(effect) || CareerCoreGovernors.coreAsset(effect) || CareerGateHauler.activationAsset(effect))
                return moveExactCommodity(book, effect, fleet.getCargo());
            if (CoopNearbyDistress.cargoTransfer(effect)) {
                if (com.fs.starfarer.api.impl.campaign.ids.Commodities.CREW.equals(effect.item())
                        && effect.quantity() > fleet.getCargo().getFreeCrewSpace()) return "REFUSED";
                return moveExactCommodity(book, effect, fleet.getCargo());
            }
            if (wormhole) return CareerWormholeAnchors.move(book, effect, fleet, raw, legacy);
            if (CareerFacilityConstruction.MATERIALS.equals(effect.kind()))
                return CareerFacilityConstruction.move(book, effect, fleet, raw);
            if (HypershuntRepairs.KIT.equals(effect.kind())) return HypershuntRepairs.move(book, effect, fleet, raw, legacy);
            if (DwellerSpecimenTransfers.EFFECT.equals(effect.kind())) return DwellerSpecimenTransfers.move(book, effect, fleet.getCargo(), legacy);
            return SalvageAssets.applyCheckpoint(book,effect,fleet);
        } finally {
            WRITING.remove();
        }
    }

    private static String moveExactCommodity(Map<String, Object> book, CareerTransfers.Effect effect, CargoAPI cargo) {
        String item = effect.item();
        float before = readBack(() -> cargo.getCommodityQuantity(item));
        if (Float.isNaN(before)) return "WAIT";
        int quantity = effect.quantity();
        float after = before + quantity;
        if (!validCargoDelta(before, quantity)) return "REFUSED";
        Runnable add = () -> cargo.addCommodity(item, Math.abs(quantity));
        Runnable remove = () -> cargo.removeCommodity(item, Math.abs(quantity));
        return write(book, effect, before, after, () -> cargo.getCommodityQuantity(item),
                quantity < 0 ? remove : add, ignored -> { if (quantity < 0) add.run(); else remove.run(); },
                Map.of("quantity", Integer.toString(Math.abs(quantity))));
    }

    static boolean validCargoDelta(float before, int delta) {
        float after = before + delta;
        return Float.isFinite(before) && before >= 0f && after >= 0f && (double) after - before == delta;
    }

    private static String unique(Map<String,Object> book,CareerTransfers.Effect effect,CampaignFleetAPI fleet,
                                 NativePlanetkillerOwnership ownership) {
        var cargo=fleet.getCargo();
        var item=new SpecialItemData(Items.PLANETKILLER,null);
        if (cargo.getQuantity(CargoAPI.CargoItemType.SPECIAL,item)!=0f || ownership.hasAnySeal(effect.player())) return "REFUSED";
        try {
            cargo.addSpecial(item,1);
        } catch (RuntimeException | LinkageError interrupted) {
            if (cargo.getQuantity(CargoAPI.CargoItemType.SPECIAL,item)==0f)
                return retry(book,effect,"原件未入舱");
            // The native writer can throw after creating the actual, sole stock stack.
        }
        if (!ownership.record(effect,fleet)) return record(book,effect,"REVIEW",Map.of("reason","原件的货堆无法核实"));
        return record(book,effect,"APPLIED",Map.of("quantity","1"));
    }

    static String write(Map<String,Object> book,CareerTransfers.Effect effect,float before,float after,
                        DoubleSupplier read,Runnable mutate,Consumer<Float> rollback,Map<String,Object> measured) {
        boolean returned=false;
        try {
            mutate.run();
            returned=true;
        } catch (RuntimeException | LinkageError interrupted) {
            coop.presence.Flight.caught("ASSET_MUTATE_EXCEPTION","READBACK",interrupted);
        }
        float actual=readBack(read);
        coop.presence.Flight.log("CAREER","ASSET_WRITE","READBACK",Float.isFinite(actual)?"INFO":"UNKNOWN",returned?"RETURNED":"THREW",effect.id(),"",effect.player(),"","before",before,"expected",after,"actual",actual,"unit","CREDITS".equals(effect.kind())?"credits":"count","effectKnown",Float.isFinite(actual));
        if (!Float.isFinite(actual)) {
            return record(book,effect,"REVIEW",Map.of("reason","原生写入后的数量无法回读"));
        }
        if (returned && Float.compare(actual,after)==0) return record(book,effect,"APPLIED",measured);
        if (Float.compare(actual,before)==0) return retry(book,effect,"本次未写入");
        if (!returned && Float.compare(actual,after)==0) {
            try { rollback.accept(before); }
            catch (RuntimeException | LinkageError interrupted) { coop.presence.Flight.caught("ROLLBACK_EXCEPTION","READBACK",interrupted); }
            actual=readBack(read);
            coop.presence.Flight.log("CAREER","ASSET_ROLLBACK","READBACK","INFO","OBSERVED",effect.id(),"",effect.player(),"","expected",before,"actual",actual);
            if (!Float.isFinite(actual)) {
                return record(book,effect,"REVIEW",Map.of("reason","原生回滚后的数量无法回读"));
            }
            if (Float.compare(actual,before)==0) return retry(book,effect,"本次写入已回滚");
        }
        return record(book,effect,"REVIEW",Map.of("reason","原生写入结果不完整",
                "before",Float.toHexString(before),"actual",Float.toHexString(actual)));
    }

    static BigDecimal exact(float amount) { return new BigDecimal((double)amount); }

    static float readBack(DoubleSupplier read) {
        for (int attempt=0;attempt<3;attempt++) {
            try {return (float)read.getAsDouble();}
            catch (RuntimeException | LinkageError unavailable) { /* No native writers run between these reads. */ }
        }
        return Float.NaN;
    }

    private static boolean refusal(CareerTransfers.Effect effect,Map<String,Object> row) {
        return "REFUSED".equals(row.get("state")) && "UNFUNDED_ORDER".equals(row.get("reason"))
                && CareerOrderPayments.orderDebit(effect) && effectHash(effect).equals(row.get("hash"));
    }
    static boolean refusedOrder(Map<String,Object> book,String owner,CareerTransfers.Effect effect) {
        return owner.equals(book.get("owner")) && owner.equals(effect.player()) && book.get("receipts") instanceof Map<?,?> items
                && items.get(effect.id()) instanceof String value && refusal(effect,CoopJson.parseObject(value));
    }
    private static String rejectDebit(Map<String,Object> book,CareerTransfers.Effect effect) {
        return CareerOrderPayments.orderDebit(effect)?record(book,effect,"REFUSED",Map.of("reason","UNFUNDED_ORDER")):"REFUSED";
    }

    private static String debit(Map<String,Object> book,CareerTransfers.Effect effect,CargoAPI cargo) {
        var wallet=cargo.getCredits();
        if (wallet==null) return "WAIT";
        float before=readBack(wallet::get);
        if (Float.isNaN(before)) return "WAIT";
        if (!Float.isFinite(before) || before<0) return "REFUSED";
        var expected=exact(before).add(BigDecimal.valueOf(effect.quantity()));
        float target=expected.floatValue();
        if (expected.signum()<0 || exact(target).compareTo(expected)!=0) return rejectDebit(book,effect);
        return write(book,effect,before,target,wallet::get,()->{
            if (before+effect.quantity()==target) wallet.add(effect.quantity());
            else wallet.set(target);
        },wallet::set,Map.of("debited",Long.toString(-(long)effect.quantity())));
    }

    static String credit(Map<String,Object> book,CareerTransfers.Effect effect,CargoAPI cargo,BigDecimal earned) {
        var wallet=cargo.getCredits();
        if (wallet==null) return "WAIT";
        float before=readBack(wallet::get);
        if (Float.isNaN(before)) return "WAIT";
        if (!Float.isFinite(before) || before<0) return "REFUSED";
        adoptOldCreditReview(book);
        BigDecimal total=amount(book.get("carry")).add(earned);
        float target=walletTarget(before,total.subtract(heldTotal(book)));
        BigDecimal paid=exact(target).subtract(exact(before));
        coop.presence.Flight.log("CAREER","CREDIT_PLAN","BEFORE","INFO","WALLET_TARGET",effect.id(),"",effect.player(),"","before",before,"expected",target,"unit","credits");
        Runnable deposit=()->{
            float delta=paid.floatValue();
            if ("CREDITS".equals(effect.kind()) && before+delta==target) wallet.add(delta);
            else wallet.set(target);
        };
        var terms=creditTerms(earned,ZERO,earned);
        String state;
        if(target==before)state=record(book,effect,"APPLIED",terms);
        else if (CoopGuestMilitaryBounty.creditLine(effect)) {
            // No rollback of an observed deposit. Seal the line before calling an external writer.
            record(book,effect,"REVIEW",Map.of("reason","原悬赏付款尚未确认"));
            try {deposit.run();}catch(RuntimeException|LinkageError interrupted){ /* synchronous readback */ }
            float actual=readBack(wallet::get);
            coop.presence.Flight.log("CAREER","ASSET_WRITE","READBACK","INFO","BOUNTY",effect.id(),"",effect.player(),"","before",before,"expected",target,"actual",actual,"unit","credits");
            if(actual==before) {
                record(book,effect,"RETRY",Map.of("reason","原悬赏付款尚未写入"));
                return "PENDING";
            }
            if(actual!=target)return "REVIEW";
            state=record(book,effect,"APPLIED",terms);
        }else state=write(book,effect,before,target,wallet::get,deposit,wallet::set,terms);
        if ("APPLIED".equals(state)) {
            unpaid(book).put(effect.id(),earned.toPlainString());
            book.put("carry",total.toPlainString());
            allocate(book,allocation(book,paid));
        }
        return state;
    }

    private static Map<String,Object> creditTerms(BigDecimal earned,BigDecimal paid,BigDecimal rest) {
        return Map.of("earned",earned.toPlainString(),"credited",paid.toPlainString(),"remaining",rest.toPlainString());
    }

    private static Map<String,String> holds(Map<String,Object> book) {
        if (book.get("cashHolds") instanceof Map<?,?> rows) return WreckLootReceipts.strings(rows);
        return book.containsKey("creditReview") ? new LinkedHashMap<>(unpaid(book)) : Map.of();
    }

    private static Map<String,String> cashAttempts(Map<String,Object> book) {
        return WreckLootReceipts.strings(book.get("cashAttempts"));
    }

    private static Map<String,BigDecimal> attemptParts(String attempt) {
        var parts=new LinkedHashMap<String,BigDecimal>();
        WreckLootReceipts.strings(CoopJson.parseObject(attempt).get("parts"))
                .forEach((id,value)->parts.put(id,amount(value)));
        return parts;
    }

    private static Map<String,BigDecimal> legacyHolds(Map<String,Object> book) {
        var remaining=new LinkedHashMap<String,BigDecimal>();
        holds(book).forEach((id,value)->remaining.put(id,amount(value)));
        for (String attempt:cashAttempts(book).values()) {
            for (var part:attemptParts(attempt).entrySet()) {
                var left=remaining.getOrDefault(part.getKey(),ZERO).subtract(part.getValue());
                if (left.signum()<0) throw new IllegalArgumentException("待核写入超过原单待核金额");
                if (left.signum()==0) remaining.remove(part.getKey());
                else remaining.put(part.getKey(),left);
            }
        }
        return remaining;
    }

    private static void adoptOldCreditReview(Map<String,Object> book) {
        if (!book.containsKey("creditReview")) return;
        var old=holds(book);
        book.remove("creditReview");
        book.put("cashHolds",old);
        revised(book);
    }

    private static BigDecimal heldTotal(Map<String,Object> book) {
        return holds(book).values().stream().map(CareerAssetCheckpoint::amount).reduce(ZERO,BigDecimal::add);
    }

    private static Map<String,BigDecimal> allocation(Map<String,Object> book,BigDecimal paid) {
        var parts=new LinkedHashMap<String,BigDecimal>();
        var held=holds(book);
        BigDecimal left=paid;
        for (var entry:unpaid(book).entrySet()) {
            if (left.signum()==0) break;
            var available=amount(entry.getValue()).subtract(amount(held.getOrDefault(entry.getKey(),"0")));
            if (available.signum()<=0) continue;
            var part=left.min(available);
            parts.put(entry.getKey(),part);
            left=left.subtract(part);
        }
        if (left.signum()!=0) throw new IllegalStateException("信用点结余与逐笔入账记录不一致");
        return parts;
    }

    private static void allocate(Map<String,Object> book,Map<String,BigDecimal> parts) {
        BigDecimal paid=ZERO;
        for (var part:parts.entrySet()) {
            String id=part.getKey();
            var allocated=part.getValue();
            var remainder=amount(unpaid(book).get(id)).subtract(allocated);
            var row=CoopJson.parseObject(records(book).get(id));
            row.put("credited",amount(row.get("credited")).add(allocated).toPlainString());
            row.put("remaining",remainder.toPlainString());
            records(book).put(id,json(row));
            if (remainder.signum()==0) unpaid(book).remove(id);
            else unpaid(book).put(id,remainder.toPlainString());
            paid=paid.add(allocated);
        }
        book.put("carry",amount(book.get("carry")).subtract(paid).toPlainString());
    }

    static float walletTarget(float before,BigDecimal total) {
        BigDecimal ceiling=exact(before).add(total);
        float target=ceiling.floatValue();
        if (!Float.isFinite(target)) target=Float.MAX_VALUE;
        return exact(target).compareTo(ceiling)>0 ? Math.nextDown(target) : target;
    }

    static BigDecimal carry(Map<String,Object> save,String owner) {
        return save.get(key(owner)) instanceof Map<?,?> row ? amount(row.get("carry")) : ZERO;
    }

    static void payCarry(Map<String,Object> save,String owner,CampaignFleetAPI fleet) {
        if (carry(save,owner).signum()==0 || WRITING.get()!=null || fleet==null || fleet.getCargo()==null || fleet.getBattle()!=null) return;
        var wallet=fleet.getCargo().getCredits();
        if (wallet==null) return;
        float before=readBack(wallet::get);
        if (!Float.isFinite(before) || before<0) return;
        var book=book(save,owner);
        adoptOldCreditReview(book);
        float target=walletTarget(before,amount(book.get("carry")).subtract(heldTotal(book)));
        if (target==before) return;
        var parts=allocation(book,exact(target).subtract(exact(before)));
        WRITING.set(Boolean.TRUE);
        try {
            try { wallet.set(target); }
            catch (RuntimeException | LinkageError interrupted) { /* Read back the resulting wallet. */ }
            float actual=readBack(wallet::get);
            if (Float.compare(actual,target)==0) {
                allocate(book,parts);
                revised(book);
            } else if (Float.compare(actual,before)!=0) {
                var held=new LinkedHashMap<>(holds(book));
                parts.forEach((id,value)->held.merge(id,value.toPlainString(),
                        (a,b)->amount(a).add(amount(b)).toPlainString()));
                book.put("cashHolds",held);
                var attempts=cashAttempts(book);
                var originalParts=new LinkedHashMap<String,String>();
                parts.forEach((id,value)->originalParts.put(id,value.toPlainString()));
                attempts.put(UUID.randomUUID().toString(),json(Map.of("before",Float.toHexString(before),
                        "target",Float.toHexString(target),"observed",Float.toHexString(actual),"parts",originalParts)));
                book.put("cashAttempts",attempts);
                revised(book);
            }
        } finally {
            WRITING.remove();
        }
    }

    static CareerBoard.Card creditCard(Map<String,Object> save,String owner) {
        BigDecimal remaining=carry(save,owner);
        if (remaining.signum()==0) return null;
        var book=book(save,owner);
        var held=heldTotal(book);
        var available=remaining.subtract(held);
        String detail="本人可领 "+available.stripTrailingZeros().toPlainString()+" 信用点。";
        var choices=new java.util.ArrayList<CareerBoard.Choice>();
        if (available.signum()>0) choices.add(new CareerBoard.Choice("CASH_OUT","转入当前能入账的信用点"));
        if (held.signum()>0) {
            detail+=" 另有 "+held.stripTrailingZeros().toPlainString()+" 信用点的写入结果待核。";
            if (!legacyHolds(book).isEmpty()) choices.add(new CareerBoard.Choice("CONFIRM_CREDITED","确认旧档待核信用点已到账"));
        }
        return CareerBoard.Card.of(CREDIT_CARD,5,"个人信用点结余",detail,owner,"",
                held.signum()>0?"有旧款待核":"本人结余",CareerBoard.hash(detail+"|"+book.get("checkpoint")),choices);
    }

    static List<CareerBoard.Card> creditReviews(Map<String,Object> save,String owner) {
        if (!save.containsKey(key(owner))) return List.of();
        var book=book(save,owner);
        return cashAttempts(book).entrySet().stream().map(row->creditReview(book,owner,row.getKey(),row.getValue())).toList();
    }

    private static CareerBoard.Card creditReview(Map<String,Object> book,String owner,String attempt,String receipt) {
        if (receipt==null) return null;
        var portions=attemptParts(receipt);
        var paid=portions.values().stream().reduce(ZERO,BigDecimal::add);
        String detail=portions.size()+" 笔原单的 "+paid.stripTrailingZeros().toPlainString()+" 信用点待核。";
        return CareerBoard.Card.of(CREDIT_REVIEW_CARD+attempt,5,"本人信用点写入待核",detail,owner,attempt,
                "原单待核",CareerBoard.hash(receipt+"|"+book.get("checkpoint")),List.of(
                        new CareerBoard.Choice("RECHECK_CASH","尚未到账，查看本次写入凭据"),
                        new CareerBoard.Choice("CONFIRM_CREDITED","确认本次信用点已到账")));
    }

    static String recheckCash(Map<String,Object> save,String owner,CareerBoard.Card offered,CampaignFleetAPI fleet) {
        var book=book(save,owner);
        String attempt=offered.target();
        String raw=cashAttempts(book).get(attempt);
        if (!offered.equals(creditReview(book,owner,attempt,raw))) return "原单结余已变化，请刷新";
        if (raw==null || fleet==null || fleet.getCargo()==null || fleet.getCargo().getCredits()==null) return "目前无法核对这笔写入";
        var evidence=CoopJson.parseObject(raw);
        float current=readBack(fleet.getCargo().getCredits()::get);
        return "本次写入前余额 "+Float.valueOf((String)evidence.get("before"))+"，目标 "+Float.valueOf((String)evidence.get("target"))
                +"，当时回读 "+balanceLabel(Float.parseFloat((String)evidence.get("observed")))+"，当前 "+balanceLabel(current)
                +"。原单继续保留待核。";
    }

    private static String balanceLabel(float balance) {return Float.isFinite(balance)?Float.toString(balance):"无法读取";}

    static boolean confirmCredited(Map<String,Object> save,String owner,CareerBoard.Card offered) {
        if (WRITING.get()!=null) return false;
        var book=book(save,owner);
        String attempt=offered.target();
        var attempts=cashAttempts(book);
        var raw=attempts.get(attempt);
        var current=attempt.isEmpty()?creditCard(save,owner):creditReview(book,owner,attempt,raw);
        if (!offered.equals(current)) return false;
        adoptOldCreditReview(book);
        var parts=attempt.isEmpty()?legacyHolds(book):attemptParts(raw);
        if (parts.isEmpty()) return false;
        var remaining=holds(book);
        parts.forEach((id,paid)->{
            var left=amount(remaining.get(id)).subtract(paid);
            if (left.signum()==0) remaining.remove(id);
            else remaining.put(id,left.toPlainString());
        });
        allocate(book,parts);
        if (remaining.isEmpty()) book.remove("cashHolds");
        else book.put("cashHolds",remaining);
        attempts.remove(attempt);
        if (attempts.isEmpty()) book.remove("cashAttempts");
        else book.put("cashAttempts",attempts);
        revised(book);
        return true;
    }

    static List<CareerBoard.Card> commodityCards(Map<String,Object> save,String owner) {
        return save.containsKey(key(owner))?SalvageCommodityReserve.cards(book(save,owner),owner):List.of();
    }

    static String claimCommodity(Map<String,Object> save,String owner,CareerBoard.Card offered,CampaignFleetAPI fleet) {
        return SalvageCommodityReserve.claim(book(save,owner),owner,offered,fleet);
    }

    static BigDecimal amount(Object raw) {
        if (!(raw instanceof String value) || value.length()>4096) throw new IllegalArgumentException("打捞结余无效");
        BigDecimal parsed=new BigDecimal(value);
        if (parsed.signum()<0 || parsed.scale()>256 || parsed.scale()<-256) throw new IllegalArgumentException("打捞结余无效");
        return parsed;
    }

    static String retry(Map<String,Object> book,CareerTransfers.Effect effect,String reason) {
        record(book,effect,"RETRY",Map.of("reason",reason));
        coop.presence.Flight.log("CAREER","ASSET_RETURN","RETURN","HOLD","RETRY_REVIEW",effect.id(),"",effect.player(),"","status","RETRY","outcome","REVIEW");
        return "REVIEW";
    }

    static String record(Map<String,Object> book,CareerTransfers.Effect effect,String state,Map<String,Object> details) {
        var row=new LinkedHashMap<>(details);
        row.put("hash",effectHash(effect));
        row.put("state",state);
        row.put("effect",effect.wire());
        records(book).put(effect.id(),json(row));
        revised(book);
        if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","ASSET_RECORD","WRITE","INFO","MEMORY_ONLY",effect.id(),"",effect.player(),"","scopeId",coop.presence.Flight.ref(book),"status",coop.presence.Flight.outcome(state),"sideEffect","RECEIPT_CHANGED","rebuildable","BOOK_ENTRY");
        return state;
    }

    public static String identity(SectorAPI sector,String owner) {
        if (sector==null || owner==null || owner.isBlank()) return "";
        var stored=sector.getPersistentData().get(key(owner));
        return stored instanceof Map<?,?> book && book.get("checkpoint") instanceof String value?value:"";
    }

    public static Map<String,Object> portable(SectorAPI sector,String owner) {
        requireStable();
        return copyAssets(sector,owner);
    }

    /** A B16 writer must check for unrelated changes made by a native callback.
     * Never expose a partially written checkpoint to a reader or a save. */
    public static boolean matchesDebrisAssets(SectorAPI sector,String owner,String expected) {
        return expected.equals(DebrisReturnLedger.assets(copyAssets(sector,owner)));
    }

    private static Map<String,Object> copyAssets(SectorAPI sector,String owner) {
        var save=sector.getPersistentData();
        var copy=copyLedger(sector,owner);
        var artifact=NativePlanetkillerOwnership.portable(save,owner,sector.getPlayerFleet());
        if (!artifact.isEmpty()) copy.put("planetkiller",artifact);
        var agreements=NativeExecutorTruce.portable(save,owner);
        if (!agreements.isEmpty()) copy.put("executor",agreements);
        return copy;
    }

    public static String artifactProof(SectorAPI sector,String owner) {
        requireStable();
        var save=sector.getPersistentData();
        var seal=NativePlanetkillerOwnership.portable(save,owner,sector.getPlayerFleet());
        if (!(seal.get("award") instanceof String award) || !(save.get(key(owner)) instanceof Map<?,?> row)
                || !(row.get("receipts") instanceof Map<?,?> receipts) || !(receipts.get(award) instanceof String receipt)
                || !"APPLIED".equals(CoopJson.parseObject(receipt).get("state"))) return "";
        return json(Map.of("planetkiller",seal,"receipt",receipt));
    }

    public static Map<String,Object> portableLedger(SectorAPI sector,String owner) {
        requireStable();
        return copyLedger(sector,owner);
    }

    private static Map<String,Object> copyLedger(SectorAPI sector,String owner) {
        var save=sector.getPersistentData();
        var source=save.containsKey(key(owner))?book(save,owner):emptyBook(owner);
        var copy=new LinkedHashMap<>(source);
        copy.put("receipts",new LinkedHashMap<>(records(source)));
        copy.put("unpaid",new LinkedHashMap<>(unpaid(source)));
        copy.put("unpaidOrder",List.copyOf(unpaid(source).keySet()));
        return copy;
    }

    public static Map<String,Object> walletCheckpoint(SectorAPI sector,String owner) {
        requireStable();
        var save=sector.getPersistentData();
        return walletOnly(save.containsKey(key(owner))?book(save,owner):emptyBook(owner));
    }

    public static Map<String,Object> walletOnly(Map<String,Object> source) {
        if (source.isEmpty()) return source;
        var wallet=new LinkedHashMap<String,Object>();
        for (String field:List.of("version","owner","revision","checkpoint","carry","creditReview","cashHolds","cashAttempts"))
            if (source.containsKey(field)) wallet.put(field,source.get(field));
        var income=new LinkedHashMap<String,String>();
        records(source).forEach((id,raw)->{
            var row=CoopJson.parseObject(raw);
            if (affectsWallet(CareerTransfers.Effect.parse(coop.compat.CoopNexCommandLedger.map(row.get("effect"))))) income.put(id,raw);
        });
        wallet.put("receipts",income);
        wallet.put("unpaid",new LinkedHashMap<>(unpaid(source)));
        wallet.put("unpaidOrder",List.copyOf(unpaid(source).keySet()));
        return wallet;
    }

    public static Map<String,Object> mergeWallet(Map<String,Object> assets,Map<String,Object> cash) {
        if (assets.isEmpty()) return new LinkedHashMap<>(cash);
        var merged=new LinkedHashMap<>(assets);
        var receipts=new LinkedHashMap<>(records(assets));
        records(walletOnly(assets)).keySet().forEach(receipts::remove);
        receipts.putAll(records(cash));
        merged.put("receipts",receipts);
        for (String field:List.of("carry","unpaid","unpaidOrder","creditReview","cashHolds","cashAttempts")) {
            if (cash.containsKey(field)) merged.put(field,cash.get(field));
            else merged.remove(field);
        }
        if (((Number)cash.get("revision")).longValue()>=((Number)assets.get("revision")).longValue()) {
            merged.put("revision",cash.get("revision"));
            merged.put("checkpoint",cash.get("checkpoint"));
        }
        return merged;
    }

    public static Runnable replaceWallet(SectorAPI sector,String owner,Map<String,Object> assets,Map<String,Object> cash) {
        var merged=mergeWallet(assets,cash);
        // Unique-item and negotiation records have their own local storage.
        merged.remove("planetkiller");
        merged.remove("executor");
        merged.remove("unpaidOrder");
        return ()->sector.getPersistentData().put(key(owner),merged);
    }

    static boolean proves(Map<String,Object> snapshot,String owner,CareerTransfers.Effect effect) {
        if (!owner.equals(snapshot.get("owner")) || !owner.equals(effect.player())
                || !(snapshot.get("checkpoint") instanceof String id) || id.isBlank()
                || !(snapshot.get("receipts") instanceof Map<?,?> rows) || !(rows.get(effect.id()) instanceof String raw))
            return false;
        var data=CoopJson.parseObject(raw);
        return "APPLIED".equals(data.get("state")) && effectHash(effect).equals(data.get("hash"))
                && effect.equals(CareerTransfers.Effect.parse(coop.compat.CoopNexCommandLedger.map(data.get("effect"))));
    }

    static Map<String,Object> walletProof(Map<String,Object> snapshot,String id) {
        if (!(snapshot.get("receipts") instanceof Map<?,?> rows) || !(rows.get(id) instanceof String raw)) return Map.of();
        var data=CoopJson.parseObject(raw);
        return walletTerms(data);
    }

    static Map<String,Object> walletTerms(Map<String,Object> row) {
        if (!"APPLIED".equals(row.get("state")) || !row.containsKey("earned")) return Map.of();
        return creditTerms(amount(row.get("earned")),amount(row.get("credited")),amount(row.get("remaining")));
    }

    public static Map<String,Object> validate(Object raw,String owner) {
        if (raw==null) return Map.of();
        var data=coop.compat.CoopNexCommandLedger.map(raw);
        if (!owner.equals(data.get("owner")) || !(data.get("version") instanceof Number version) || version.longValue()!=2
                || !(data.get("revision") instanceof Number revision) || revision.longValue()<0
                || !(data.get("checkpoint") instanceof String checkpoint)) throw new IllegalArgumentException("个人资产归档身份无效");
        var validated=new LinkedHashMap<>(data);
        var items=WreckLootReceipts.strings(data.get("receipts"));
        if (revision.longValue()==0) {
            if (!checkpoint.isEmpty() || !items.isEmpty()) throw new IllegalArgumentException("个人资产检查点无效");
        } else UUID.fromString(checkpoint);
        var remainder=amount(data.get("carry"));
        var unpaid=new LinkedHashMap<String,String>();
        items.forEach((id,value)->{
            var row=CoopJson.parseObject(value);
            var effect=CareerTransfers.Effect.parse(coop.compat.CoopNexCommandLedger.map(row.get("effect")));
            if (!owner.equals(effect.player()) || !id.equals(effect.id()) || !managed(effect)
                    || !effectHash(effect).equals(row.get("hash"))
                    || !List.of("APPLIED","RETRY","REVIEW").contains(row.get("state")) && !refusal(effect,row))
                throw new IllegalArgumentException("个人资产归档回执与原订单不一致");
            if ("APPLIED".equals(row.get("state")) && row.containsKey("earned")) {
                String priced=SalvageAssets.creditAmount(effect);
                BigDecimal earned=amount(row.get("earned")),paid=amount(row.get("credited")),remaining=amount(row.get("remaining"));
                if (priced==null || earned.compareTo(amount(priced))!=0 || earned.compareTo(paid.add(remaining))!=0)
                    throw new IllegalArgumentException("个人资产归档的信用点明细不一致");
                if (remaining.signum()>0) unpaid.put(id,remaining.toPlainString());
            }
        });
        var recorded=WreckLootReceipts.strings(data.get("unpaid"));
        if (!unpaid.equals(recorded) || unpaid.values().stream().map(CareerAssetCheckpoint::amount)
                .reduce(ZERO,BigDecimal::add).compareTo(remainder)!=0) throw new IllegalArgumentException("打捞结余与原入账明细不一致");
        var ordered=new LinkedHashMap<String,String>();
        var order=data.get("unpaidOrder") instanceof List<?> keys?keys:List.copyOf(recorded.keySet());
        for (var id:order) if (!(id instanceof String item) || !recorded.containsKey(item) || ordered.putIfAbsent(item,recorded.get(item))!=null)
            throw new IllegalArgumentException("打捞结余顺序无效");
        if (ordered.size()!=recorded.size()) throw new IllegalArgumentException("打捞结余顺序不完整");
        validated.put("unpaid",ordered);
        validated.put("receipts",items);
        SalvageCommodityReserve.check(validated,items);
        if (data.containsKey("cashHolds")) {
            var holds=WreckLootReceipts.strings(data.get("cashHolds"));
            holds.forEach((id,value)->{
                if (!recorded.containsKey(id) || amount(value).signum()==0 || amount(value).compareTo(amount(recorded.get(id)))>0)
                    throw new IllegalArgumentException("待核信用点超出原单结余");
            });
            validated.put("cashHolds",holds);
        }
        var attempts=cashAttempts(validated);
        attempts.forEach((id,rawAttempt)->{
            UUID.fromString(id);
            var attempt=CoopJson.parseObject(rawAttempt);
            float before=Float.parseFloat((String)attempt.get("before"));
            float target=Float.parseFloat((String)attempt.get("target"));
            Float.parseFloat((String)attempt.get("observed"));
            var parts=attemptParts(rawAttempt);
            if (!Float.isFinite(before) || !Float.isFinite(target) || before<0 || target<=before
                    || parts.values().stream().anyMatch(part->part.signum()==0)
                    || parts.values().stream().reduce(ZERO,BigDecimal::add).compareTo(exact(target).subtract(exact(before)))!=0)
                throw new IllegalArgumentException("待核信用点写入明细无效");
        });
        if (!attempts.isEmpty()) legacyHolds(validated);
        return validated;
    }

    public static boolean hasLaterOrDifferent(Map<String,Object> local,Map<String,Object> archive) {
        if (local.isEmpty()) return false;
        if (archive.isEmpty()) return ((Number)local.getOrDefault("revision",0)).longValue()>0
                || local.containsKey("planetkiller") || local.containsKey("executor");
        long previous=((Number)local.get("revision")).longValue(),next=((Number)archive.get("revision")).longValue();
        if (previous==next && !Objects.equals(local.get("checkpoint"),archive.get("checkpoint"))) return true;
        if (previous>next) return true;
        var incoming=records(archive);
        return records(local).entrySet().stream().anyMatch(entry->!preservesReceipt(entry.getValue(),incoming.get(entry.getKey())))
                || !NativePlanetkillerOwnership.preserves(local.get("planetkiller"),archive.get("planetkiller"))
                || !NativeExecutorTruce.preserves(local.get("executor"),archive.get("executor"));
    }

    public static boolean preservesWalletReceipts(Map<String,Object> previous,Map<String,Object> incoming) {
        if (previous.isEmpty()) return true;
        var actual= incoming.isEmpty()?Map.<String,String>of():records(incoming);
        return records(previous).entrySet().stream().allMatch(entry->preservesReceipt(entry.getValue(),actual.get(entry.getKey())));
    }

    public static boolean hasNewWalletReceipt(Map<String,Object> previous,Map<String,Object> incoming) {
        if (incoming.isEmpty()) return false;
        var receipts=previous.isEmpty()?Map.<String,String>of():records(previous);
        return records(incoming).entrySet().stream().anyMatch(entry->{
            var latest=CoopJson.parseObject(entry.getValue());
            if (!"APPLIED".equals(latest.get("state"))) return false;
            String old=receipts.get(entry.getKey());
            if (old==null) return true;
            var older=CoopJson.parseObject(old);
            if (!"APPLIED".equals(older.get("state"))) return true;
            return latest.containsKey("credited") && older.containsKey("credited")
                    && amount(latest.get("credited")).compareTo(amount(older.get("credited")))>0;
        });
    }

    private static boolean preservesReceipt(String previous,String next) {
        if (Objects.equals(previous,next)) return true;
        if (next==null) return false;
        var old=CoopJson.parseObject(previous);
        var fresh=CoopJson.parseObject(next);
        if (!Objects.equals(old.get("hash"),fresh.get("hash"))) return false;
        if ("REFUSED".equals(old.get("state"))) {
            var prior=old.remove("authority");var current=fresh.remove("authority");
            return old.equals(fresh) && (prior==null || prior.equals(current));
        }
        if ("RETRY".equals(old.get("state"))) return true;
        if (!"APPLIED".equals(fresh.get("state"))) return false;
        if (!"APPLIED".equals(old.get("state"))) return true;
        var authority=old.remove("authority");
        if (authority!=null && !authority.equals(fresh.get("authority"))) return false;
        fresh.remove("authority");
        if (old.containsKey("earned") && fresh.containsKey("earned")) {
            if (amount(fresh.remove("credited")).compareTo(amount(old.remove("credited")))<0
                    || amount(fresh.remove("remaining")).compareTo(amount(old.remove("remaining")))>0) return false;
        }
        if (old.containsKey("stockEarned") && fresh.containsKey("stockEarned")) {
            if (amount(fresh.remove("stockApplied")).compareTo(amount(old.remove("stockApplied")))<0
                    || amount(fresh.remove("stockRemaining")).compareTo(amount(old.remove("stockRemaining")))>0) return false;
        }
        return old.equals(fresh);
    }

    public static boolean hasSettledAssets(Map<String,Object> asset) {
        return !asset.isEmpty() && (asset.containsKey("planetkiller") || records(asset).values().stream()
                .anyMatch(raw->"APPLIED".equals(CoopJson.parseObject(raw).get("state"))));
    }

    public static Runnable backup(SectorAPI sector,String owner,Map<String,Object> local) {
        var save=sector.getPersistentData();
        var contents=new LinkedHashMap<String,Object>();
        String ownerHash=CareerBoard.hash(owner);
        for (String savedKey:List.of(key(owner),"coop.career.recoveredPlanetkiller.v2."+ownerHash,
                "coop.career.wreckLoot."+ownerHash+".v1","coop.career.wreckLoot."+ownerHash+".claims.v1",
                "coop.career.localWrecks."+ownerHash+".v1","coop.career.wreckAck."+ownerHash+".v1",
                "coop.career.localDebris."+ownerHash+".v1")) {
            Object value=save.get(savedKey);
            contents.put(savedKey,value instanceof Map<?,?> existing ? new LinkedHashMap<>(existing) : value);
        }
        var artifact=NativePlanetkillerOwnership.prepareRestore(save,owner,local.get("planetkiller"),sector);
        var agreements=NativeExecutorTruce.backup(save);
        return ()->{
            contents.forEach((savedKey,value)->{
                if (value==null) save.remove(savedKey);
                else save.put(savedKey,value);
            });
            agreements.run();
            artifact.run();
            WreckLootReceipts.invalidatePending(sector,owner);
        };
    }

    /** Only after DebrisReturnLedger proved that no other receipt or wallet field changed. */
    static void acceptDebrisClaims(SectorAPI sector,String owner,Map<String,Object> verified) {
        var copy = new LinkedHashMap<>(verified);
        copy.remove("unpaidOrder");
        copy.remove("planetkiller");
        copy.remove("executor");
        copy.put("receipts",new LinkedHashMap<>(records(verified)));
        copy.put("unpaid",new LinkedHashMap<>(unpaid(verified)));
        sector.getPersistentData().put(key(owner),copy);
    }

    public static Runnable prepareRestore(SectorAPI sector,String owner,Map<String,Object> asset) {
        if (asset.isEmpty()) return () -> {};
        var saved=sector.getPersistentData();
        var copy=new LinkedHashMap<>(asset);
        copy.remove("unpaidOrder");
        copy.put("receipts",new LinkedHashMap<>(records(asset)));
        copy.put("unpaid",new LinkedHashMap<>(unpaid(asset)));
        if (copy.get("planetkiller") instanceof Map<?,?> provenance && "READY".equals(provenance.get("status"))) {
            var award=new CareerTransfers.Effect((String)provenance.get("award"),owner,"SPECIAL",Items.PLANETKILLER,"",1);
            if (!proves(asset,owner,award)) {
                if (!"yes".equals(provenance.get("legacy"))) throw new IllegalArgumentException("行星杀手缺少原奖励入舱凭据");
                record(copy,award,"APPLIED",Map.of("legacy",1));
            }
        }
        var restore=NativePlanetkillerOwnership.prepareRestore(saved,owner,copy.remove("planetkiller"),sector);
        var truce=NativeExecutorTruce.prepareRestore(saved,owner,copy.remove("executor"));
        return ()->{ restore.run(); truce.run(); saved.put(key(owner),copy); };
    }

    static void notePlanetkiller(Map<String,Object> save,String owner) {
        revised(book(save,owner));
    }
}
