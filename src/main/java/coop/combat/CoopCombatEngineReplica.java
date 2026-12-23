package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.*;
import java.util.*;
import java.util.function.Consumer;

/** Guest engine replicas with native local pilot movement and authority-owned combat results. */
public final class CoopCombatEngineReplica implements CoopCombatEntityReconciler.Port<ShipAPI> {
    private static final String KEY = "coop_authority_replica";
    private static final ShipCommand[] BLOCKED_COMMANDS = Arrays.stream(ShipCommand.values())
            .filter(command -> command != ShipCommand.SELECT_GROUP).toArray(ShipCommand[]::new);
    private static final Set<ShipCommand> NATIVE_MOVEMENT=EnumSet.of(ShipCommand.ACCELERATE,
            ShipCommand.ACCELERATE_BACKWARDS,ShipCommand.DECELERATE,ShipCommand.TURN_LEFT,
            ShipCommand.TURN_RIGHT,ShipCommand.STRAFE_LEFT,ShipCommand.STRAFE_RIGHT);
    private final CoopSakuraMotionWindow sakuraWindow;
    private float sakuraAllowance;
    private final CoopCombatLocalMotion localMotion=new CoopCombatLocalMotion();
    private final CoopCombatPresentationClock presentationClock=new CoopCombatPresentationClock();
    private final CoopCombatDiscontinuities discontinuities=new CoopCombatDiscontinuities();
    private final CoopCombatCosmeticBudget cosmeticBudget=new CoopCombatCosmeticBudget();
    private final boolean nativePilotConfigured=!"false".equalsIgnoreCase(System.getProperty("coop.combat.localNativePilot","true"));
    private final boolean nativeWeaponsConfigured=!"false".equalsIgnoreCase(System.getProperty("coop.combat.nativeWeapons","true"));
    private long nativeFireMask;
    void localFireMask(long mask){nativeFireMask=mask&127;}
    private boolean nativePilotReady=true,nativeAutopilot;
    private long localAuthorityMotionFrames;
    void localPilotReady(boolean ready,boolean autopilot){nativePilotReady=ready;nativeAutopilot=autopilot;}
    private boolean nativePilot(ShipAPI ship){
        return nativePilotConfigured&&nativeManual(ship);
    }
    // Aim ownership survives temporary UI/packet-age gates. They may stop input, not seize turrets.
    private boolean localAimOwner(ShipAPI ship) {
        if (ship == null || ship != engine.getPlayerShip()) return false;
        if (nativeAutopilot || !ship.isAlive() || ship.isHulk()) return false;
        String id = bindingIds.get(ship);
        var sample = id == null ? null : snapshots.motionSample(id);
        return sample != null && CoopCombatReplicaPolicy.localLivingOwner(sample.state(), localPlayerId);
    }

    private boolean nativeManual(ShipAPI ship) {
        return nativePilotReady && !engine.isPaused() && localAimOwner(ship);
    }

    private boolean nativeWeaponScene(ShipAPI ship){
        if(!nativeWeaponsConfigured||engine.isPaused()||ship==null||!ship.isAlive()||ship.isHulk())return false;
        if(localAimOwner(ship)&&!nativePilotReady)return false;
        var id=bindingIds.get(ship);if(id==null)return false;var sample=snapshots.motionSample(id);
        return sample!=null&&sample.state().alive()&&renderAt>=sample.receivedAt()&&renderAt-sample.receivedAt()<=CoopCombatStreamHealth.STALL_MILLIS;
    }
    private record Saved(ShipAIPlugin ai, CollisionClass collision, float alpha, boolean hidden, boolean phased,float maximumHull) { }
    private final CombatEngineAPI engine;
    private final CoopCombatSnapshotBuffer snapshots=new CoopCombatSnapshotBuffer();
    private final CoopCombatShipVisuals shipVisuals=new CoopCombatShipVisuals();
    private final CoopCombatSystemVisuals systemVisuals=new CoopCombatSystemVisuals();
    private final CoopCombatWeaponSlots runtimeWeaponSlots=new CoopCombatWeaponSlots();
    private final CoopReplicaWeaponAi remoteWeaponAi=new CoopReplicaWeaponAi();
    private final CoopCombatGlowColors glowColors=new CoopCombatGlowColors();
    private record Classification(String owner,String authority,CoopSharedCombatFrame.Side side,boolean remote) { }
    private final Map<String,Classification> identityClassifications=new LinkedHashMap<>();
    private long identityClassificationBuilds,identityCacheHits;
    private boolean validatedRemoteOwner(CoopCombatAuthorityFrame.EntityState state,CoopCombatAuthorityFrame frame){
        var old=identityClassifications.get(state.entityId());
        if(old!=null&&old.owner().equals(state.ownerPlayerId())&&old.authority().equals(frame.authorityPlayerId())&&old.side()==state.side()){
            identityCacheHits++;return old.remote();
        }
        boolean remote = CoopCombatReplicaPolicy.remoteOwner(state, frame.authorityPlayerId(), localPlayerId);
        if(identityClassifications.size()>=4096&&!identityClassifications.containsKey(state.entityId()))identityClassifications.remove(identityClassifications.keySet().iterator().next());
        identityClassifications.put(state.entityId(),new Classification(state.ownerPlayerId(),frame.authorityPlayerId(),state.side(),remote));identityClassificationBuilds++;
        return remote;
    }
    // The native API allocates and scans modules on every getAllWeapons call. Reuse only
    // inside this synchronous advance; the next engine frame always samples fresh topology.
    private Map<ShipAPI,List<WeaponAPI>> frameWeaponRosters;
    private List<WeaponAPI> weaponRoster(ShipAPI ship){
        if(frameWeaponRosters==null){var weapons=ship.getAllWeapons();return weapons==null?List.of():weapons;}
        return frameWeaponRosters.computeIfAbsent(ship,s->{var weapons=s.getAllWeapons();return weapons==null?List.of():weapons;});
    }
    private long nextRuntimeSlotSweep;
    private long nativeStationRoots,nativeStationModules;
    private final Set<ShipAPI> retired=Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<String,ShipAPI> wrecks=new LinkedHashMap<>();
    private final Map<String,Long> wreckTicks=new HashMap<>();
    private final CoopCombatNativePresentation presentation;
    private final CoopCombatNativeSteps nativeSteps;
    double nativeStepSeconds(ShipAPI ship){return nativeSteps.seconds(ship);}
    private void nativeStep(ShipAPI ship,long now){
        String id=bindingIds.get(ship);if(id==null||bindings.get(id)!=ship||!present(ship)||!ship.isAlive()||engine.isPaused())return;
        // UI gates must not turn the local manual pilot into a remote authority driver.
        if(localAimOwner(ship))return;
        presentation.stopNativeStep(ship);
        var sample=snapshots.motionSample(id);
        boolean fresh=sample!=null&&sample.state().alive()&&now>=sample.receivedAt()&&now-sample.receivedAt()<=500;
        var runtime=nativeStates.get(id);
        // Wing AI retains native bookkeeping, but cannot invent a direction or fire between samples.
        for(ShipCommand command:BLOCKED_COMMANDS)
            if(!fresh||!CoopCombatNativeRuntime.authorizedPropulsion(command,runtime))ship.blockCommandForOneFrame(command);
        if(!fresh)return;
        CoopCombatNativeRuntime.drivePropulsion(ship,runtime);
        long diagnosticStarted=nativeSteps.weaponSampleStart(ship);
        try{presentation.driveNativeStep(ship,now);}
        finally{if(diagnosticStarted!=0)coop.util.CoopPerformanceDiagnostics.elapsed(coop.util.CoopPerformanceDiagnostics.Stage.REPLICA_NATIVE_WEAPON_STEP_SAMPLED,diagnosticStarted);}
    }
    private final String localPlayerId;
    private final Set<String> localMembers=new HashSet<>();
    private final Set<String> identityWarnings=new HashSet<>();
    private final java.util.function.Function<ShipAPI,String> nativeIdentity;
    private final ShipAPI originalPlayerShip;
    private String localControlMemberId;
    private long hudCapacityRebases;
    private final Map<ShipAPI,CoopCombatHudValues.Capacity> hudCapacities=new IdentityHashMap<>();
    private Map<String,CoopCombatNativeRuntime.State> nativeStates=Map.of();
    void nativeStates(Map<String,CoopCombatNativeRuntime.State> states){nativeStates=Map.copyOf(states);}
    private Map<String,List<CoopCombatAuthorityFrame.WeaponState>> completeLoadouts=Map.of();
    private boolean completeLoadoutsProvided;
    /** Complete validated profile data, independent of the bounded dynamic weapon page. */
    void completeLoadouts(Map<String,List<CoopCombatAuthorityFrame.WeaponState>> states){
        if(states.size()>CoopCombatAuthorityFrame.MAX_ENTITIES)throw new IllegalArgumentException("loadout publication bound");
        var copy=new HashMap<String,List<CoopCombatAuthorityFrame.WeaponState>>();
        for(var entry:states.entrySet()){
            var weapons=List.copyOf(entry.getValue());
            if(weapons.size()>CoopCombatAuthorityFrame.MAX_WEAPONS||weapons.stream().anyMatch(w->!entry.getKey().equals(w.shipEntityId())))throw new IllegalArgumentException("loadout identity/bound");
            copy.put(entry.getKey(),weapons);
        }
        completeLoadouts=Map.copyOf(copy);completeLoadoutsProvided=true;
    }
    List<String> missingEntityIds(){var f=snapshots.latest();if(f==null)return List.of();return f.entities().stream().filter(e->e.alive()&&!CoopCombatEntityStream.transientKind(e.kind())&&(bindings.get(e.entityId())==null||!present(bindings.get(e.entityId())))).map(CoopCombatAuthorityFrame.EntityState::entityId).limit(16).toList();}
    void preferControlMember(String member) {
        member=Objects.toString(member,"");
        if(member.equals(localControlMemberId))return;
        localControlMemberId=member;
        if(!member.isBlank())localMembers.add(member);
        for(var ship:bindings.values())if(member.equals(ship.getFleetMemberId()))remoteWeaponAi.release(ship);
        ShipAPI current=engine.getPlayerShip();
        if(current==null || !member.equals(current.getFleetMemberId()))controlledBinding="";
    }
    private String controlledBinding="";
    private final Set<ShipAPI> applied = Collections.newSetFromMap(new IdentityHashMap<>());
    private boolean receivedFrame;
    private long frameReceivedAt=-1, renderAt;
    private long appliedShipStates,reusedShipStates;
    private final IdentityHashMap<ShipAPI,Saved> originals = new IdentityHashMap<>();
    private final Set<ShipAPI> limitApplied=Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<ShipAPI> spawned = Collections.newSetFromMap(new IdentityHashMap<>());
    private final CoopCombatEntityReconciler<ShipAPI> reconciler;
    private final Map<String,Long> appliedTicks=new HashMap<>();
    private final Map<String,CoopCombatAuthorityFrame.ShipState> shipDetails=new HashMap<>();
    private final Map<String,Map<String,CoopCombatAuthorityFrame.WeaponState>> weaponDetails=new HashMap<>();
    private final Map<String,ShipAPI> bindings = new HashMap<>();
    private final Map<ShipAPI,String> bindingIds = new IdentityHashMap<>();
    private final CoopCombatArmorApplier armorApplier = new CoopCombatArmorApplier();
    private final Map<ShipAPI,CoopCombatNativeRemoteMotion> nativeRemoteMotion = new IdentityHashMap<>();
    private final Map<ShipAPI,CoopCombatRemoteMotion> visualMotion = new IdentityHashMap<>();
    public CoopCombatEngineReplica(CombatEngineAPI engine, String localPlayerId,
            Consumer<CoopCombatAuthorityFrame.Removal> acknowledge) {
        this(engine,localPlayerId,acknowledge,null);
    }
    public CoopCombatEngineReplica(CombatEngineAPI engine,String localPlayerId,
            Consumer<CoopCombatAuthorityFrame.Removal> acknowledge,java.util.function.Function<ShipAPI,String> nativeIdentity){
        this(engine,localPlayerId,acknowledge,nativeIdentity,false);
    }
    CoopCombatEngineReplica(CombatEngineAPI engine,String localPlayerId,
            Consumer<CoopCombatAuthorityFrame.Removal> acknowledge,java.util.function.Function<ShipAPI,String> nativeIdentity,
            boolean sakuraGuest) {
        sakuraWindow = sakuraGuest ? new CoopSakuraMotionWindow() : null;
        this.nativeIdentity=nativeIdentity;
        this.engine = Objects.requireNonNull(engine); this.localPlayerId = localPlayerId;
        this.originalPlayerShip = engine.getPlayerShip();
        this.localControlMemberId = originalPlayerShip == null || originalPlayerShip.isShuttlePod() ? "" : Objects.toString(originalPlayerShip.getFleetMemberId(),"");
        if(!localControlMemberId.isEmpty())localMembers.add(localControlMemberId);
        var sector=Global.getSector();var fleet=sector==null?null:sector.getPlayerFleet();
        if(fleet!=null&&fleet.getFleetData()!=null){
            var members=fleet.getFleetData().getMembersListCopy();if(members!=null)for(var m:members)if(m!=null&&!m.isAlly())localMembers.add(m.getId());
            var snapshot=fleet.getFleetData().getSnapshot();if(snapshot!=null)for(var m:snapshot)if(m!=null&&!m.isAlly())localMembers.add(m.getId());
        }
        reconciler = new CoopCombatEntityReconciler<>(this, acknowledge);
        presentation=new CoopCombatNativePresentation(engine,bindings::get,CoopCombatSyncDetail.configured());
        if(nativeWeaponsConfigured)presentation.nativeWeapons(this::nativeWeaponScene,this::nativeManual,()->nativeFireMask);
        nativeSteps=new CoopCombatNativeSteps(engine,this::nativeStep);
        presentation.nativeStepDriving(nativeSteps::contains);
        presentation.setFrameWeaponRosterSampler(this::weaponRoster);
        shipVisuals.weaponRoster(this::weaponRoster);
        presentation.setMotionSampler(snapshots::motionSample);
        presentation.setPoseSampler((state,now)->snapshots.pose(state,now,false));
        presentation.setRevisionSampler(id->{var sample=snapshots.motionSample(id);return sample==null?-1:sample.tick();});
        presentation.setWeaponAngleSampler((state,now)->snapshots.weaponAngle(state,now,false));
    }
    private void resetSakuraWindow() {
        if (sakuraWindow != null) sakuraWindow.reset();
        sakuraAllowance = 0;
    }
    void baseline(long now,long simulation){resetSakuraWindow();nativeSteps.baseline();presentationClock.reanchor();discontinuities.clear();wreckTicks.clear();remoteWeaponAi.releaseAll();snapshots.recovery();shipVisuals.baseline();glowColors.clear();identityClassifications.clear();localMotion.baseline(bindings,now,simulation);for(var motion:nativeRemoteMotion.values())motion.baseline(now);for(var entry:visualMotion.entrySet()){var ship=entry.getKey();if(ship.getLocation()!=null)entry.getValue().baseline(ship,now);}appliedTicks.clear();reconciler.baseline();presentation.baseline();}
    /** Source pause is a presentation signal only; tactical permission and engine pause belong to the bridge. */
    void sourcePauseChanged(boolean paused,long now){if(snapshots.sourcePauseChanged(paused,now)){presentationClock.reanchor();resetSakuraWindow();}}
    // Remote sprites need not own a native fleet record. Use the name from
    // this battle's accepted frames, even when no local body exists at exit.
    private final Map<String,String> hullNames=new HashMap<>();
    private final Set<String> terminalNotices=new HashSet<>();
    void reliableRemovals(List<CoopCombatAuthorityFrame.Removal> removals){
        reconciler.reliableRemovals(removals);
        presentation.reliableRemovals(removals);
        showRetreats(removals);
    }
    private void showRetreats(List<CoopCombatAuthorityFrame.Removal> removals) {
        for(var row:removals) {
            var id=row.entityId();
            if(terminalNotices.contains(id) || terminalNotices.size()>=4096)continue;
            if(row.destroyed()){terminalNotices.add(id);hullNames.remove(id);continue;}
            var name=hullNames.get(id);
            if(name==null)continue;
            try {
                var ui=engine.getCombatUI();
                if(ui==null)continue;
                ui.addMessage(0,name," 已撤离");
                terminalNotices.add(id);
                hullNames.remove(id);
                coop.util.CoopLog.info(CoopCombatEngineReplica.class,
                        "Coop authority retreat displayed entity="+id+" tick="+row.tick()+" name="+name);
            } catch(RuntimeException | LinkageError unavailable) {
                // Tactical projection and the terminal receipt remain independent of the HUD.
            }
        }
    }
    public void offer(CoopCombatAuthorityFrame frame) {display(frame,-1L);}
    public void offer(CoopCombatAuthorityFrame frame,long receivedAt) {if(snapshots.offer(frame,receivedAt))display(frame,receivedAt);}
    void offer(CoopCombatAuthorityFrame frame,long receivedAt,Map<String,CoopCombatSnapshotBuffer.MotionSample> samples) {
        if(snapshots.offer(frame,receivedAt,samples))display(frame,receivedAt);
    }
    private void display(CoopCombatAuthorityFrame frame,long receivedAt) {
        if (!reconciler.offer(frame)) return;
        for(var state:frame.entities()) {
            if(state.kind()!=CoopSharedCombatFrame.EntityKind.SHIP || !state.alive()
                    || terminalNotices.contains(state.entityId()) || hullNames.size()>=4096)continue;
            var name=state.displayName();
            if(name!=null && !name.isBlank() && name.length()<=128 && name.chars().noneMatch(Character::isISOControl))
                hullNames.putIfAbsent(state.entityId(),name);
        }
        showRetreats(frame.removals());
        // Restore before the next pilot input sample if authority transfers ownership locally.
        for(var state:frame.entities())if(localPlayerId.equals(state.ownerPlayerId())){
            var ship=bindings.get(state.entityId());if(ship!=null)remoteWeaponAi.release(ship);
        }
        if (sakuraWindow != null) {
            if (engine.isPaused() || snapshots.rate() <= 0) resetSakuraWindow();
            else sakuraWindow.observe(receivedAt);
        }
        wreckFrame=frame;
        frameReceivedAt=receivedAt;
        receivedFrame = true;

        shipDetails.clear(); weaponDetails.clear();
        for (var detail : frame.shipStates()) shipDetails.put(detail.entityId(),detail);
        for (var weapon : frame.weapons()) weaponDetails.computeIfAbsent(weapon.shipEntityId(),ignored->new HashMap<>())
                .put(weapon.slotId(),weapon);
        presentation.offerWeapons(frame,receivedAt);
    }
    private final CoopCombatReturnExit returnExit=new CoopCombatReturnExit();
    public void advance(long now) {
        long diagnosticStarted=coop.util.CoopPerformanceDiagnostics.start();
        try {
        // A paged frame can omit the newly selected native player ship; restore before input capture anyway.
        remoteWeaponAi.release(engine.getPlayerShip());
        if(returnExit.maintain(engine))return;
        frameWeaponRosters=new IdentityHashMap<>();
        try {
        renderAt=now;
        if (sakuraWindow != null) {
            if (engine.isPaused() || snapshots.rate() <= 0) resetSakuraWindow();
            else sakuraAllowance = sakuraWindow.seconds(now);
        }
        cosmeticBudget.frame(now,engine.isPaused());presentation.duplicateHitInterval(cosmeticBudget.duplicateHitIntervalMillis());
        remoteWeaponAi.retain(engine);
        if(now>=nextRuntimeSlotSweep){runtimeWeaponSlots.retain(engine.getShips());nextRuntimeSlotSweep=now+1000;}
        engine.setDoNotEndCombat(true);
        var visible=snapshots.display(now);
        if(visible!=null)presentation.offer(visible,snapshots.receivedAt(visible));else if(wreckFrame!=null)presentation.offer(wreckFrame,-1);
        for (ShipAPI ship : new ArrayList<>(engine.getShips())) if(ship!=null&&!ship.isShuttlePod()&&!retired.contains(ship))isolate(ship);
        reconciler.advance(now);
        retireConfirmedDuplicates();
        CoopCombatAttachments.align(bindings,nativeStates,this::present);
        updateWrecks();
        long presentationStarted=coop.util.CoopPerformanceDiagnostics.start();
        try{presentation.advance(now);}
        finally{coop.util.CoopPerformanceDiagnostics.elapsed(coop.util.CoopPerformanceDiagnostics.Stage.REPLICA_PRESENTATION,presentationStarted);}
        CoopCombatTargeting.refresh(engine,engine.getPlayerShip());
        }finally{frameWeaponRosters=null;}
        }finally{coop.util.CoopPerformanceDiagnostics.elapsed(coop.util.CoopPerformanceDiagnostics.Stage.REPLICA_RENDER,diagnosticStarted);}
    }
    private void isolate(ShipAPI ship) {
        if (ship == null || ship.isShuttlePod()) return;
        boolean first=!originals.containsKey(ship);
        originals.computeIfAbsent(ship, s -> new Saved(s.getShipAI(), s.getCollisionClass(), s.getAlphaMult(), s.isDoNotRenderSprite(), s.isPhased(),s.getMaxHitpoints()));
        boolean nativeLocal=nativePilot(ship);
        // Native FighterAI leaders publish wing-level flocking data used by newly launched
        // wingmen in the same engine frame. Clearing the leader AI leaves that data null.
        // Keep native wing AI bookkeeping; command, weapon and damage guards below still apply.
        boolean nativeWingFighter=ship.isFighter()&&ship.getWing()!=null;
        if(nativeWingFighter){
            if(ship.getShipAI()==null&&originals.get(ship).ai()!=null)ship.setShipAI(originals.get(ship).ai());
        }else ship.setShipAI(null); // ordinary fleet AI/autopilot remains on the authority
        boolean collision=nativeWeaponScene(ship);
        CollisionClass original=originals.get(ship).collision();
        ship.setCollisionClass(collision?(original==null||original==CollisionClass.NONE||spawned.contains(ship)?(ship.isFighter()?CollisionClass.FIGHTER:CollisionClass.SHIP):original):CollisionClass.NONE);
        this.presentation.guardSource(ship);
        MutableShipStatsAPI stats = ship.getMutableStats();
        if(first){stats.getHullDamageTakenMult().modifyMult(KEY,0f); stats.getArmorDamageTakenMult().modifyMult(KEY,0f);
        stats.getShieldDamageTakenMult().modifyMult(KEY,0f); stats.getEmpDamageTakenMult().modifyMult(KEY,0f); }
        boolean manual=nativeManual(ship);
        for (ShipCommand command : BLOCKED_COMMANDS) {
            if(NATIVE_MOVEMENT.contains(command)&&(!nativeWingFighter&&nativeLocal || collision&&bindingIds.containsKey(ship)
                    &&(ship!=engine.getPlayerShip()||nativeAutopilot)&&nativeStates.containsKey(bindingIds.get(ship))))continue;
            // Keep the original X binding/toggle and its UI feedback on the owning client.
            if(manual&&command==ShipCommand.HOLD_FIRE)continue;
            if(nativeWeaponsConfigured&&manual&&(command==ShipCommand.FIRE
                    ||command==ShipCommand.TOGGLE_AUTOFIRE||command==ShipCommand.USE_SELECTED_GROUP))continue;
            ship.blockCommandForOneFrame(command);
        }
        for (WeaponAPI weapon : weaponRoster(ship)) {
            if(!nativeSteps.contains(ship)||localAimOwner(ship))weapon.setForceNoFireOneFrame(true);
            weapon.setSuspendAutomaticTurning(bindingIds.containsKey(ship)&&!localAimOwner(ship));
        }
        // Keep the native scene visible while no valid frame has arrived. Never create a blank
        // scene merely because COMMIT arrived; only retire duplicates after a replacement exists.
        boolean hide = receivedFrame && !applied.isEmpty() && !bindingIds.containsKey(ship)
                && !localNative(ship);
        ship.setAlphaMult(hide ? 0f : (spawned.contains(ship) ? 1f : originals.get(ship).alpha()));
        if (spawned.contains(ship)) ship.setDoNotRenderSprite(false);
    }
    /** Only exact identity matches may retire native leftovers; a partial frame is not a roster. */
    private void retireConfirmedDuplicates() {
        Map<String,ShipAPI> enemies=new HashMap<>(); Set<String> ambiguous=new HashSet<>();
        for(var bound:bindings.values()) if(present(bound) && ordinaryEnemy(bound)) {
            String member=bound.getFleetMemberId();
            if(member!=null && !member.isBlank() && enemies.putIfAbsent(member,bound)!=null) ambiguous.add(member);
        }
        for(var ship:new ArrayList<>(engine.getShips())) {
            if(ship==null || bindingIds.containsKey(ship) || retired.contains(ship) || localNative(ship)) continue;
            String known=nativeIdentity==null?null:nativeIdentity.apply(ship);
            if(known!=null && !known.isBlank()
                    && CoopBattleEntityId.fromWireKey(known).localEntityId().startsWith("fleet-member:")
                    && sharedParentIdentity(ship)) continue;
            ShipAPI replacement=known==null||known.isBlank()?null:bindings.get(known);
            if(replacement==null && ordinaryEnemy(ship) && !ambiguous.contains(ship.getFleetMemberId()))
                replacement=enemies.get(ship.getFleetMemberId());
            if(replacement==null || replacement==ship || !present(replacement)) continue;
            remoteWeaponAi.release(ship);
            detachTacticalRecord(engine,ship);
            engine.removeEntity(ship);
        }
    }
    private static boolean ordinaryEnemy(ShipAPI ship) {
        return ship.getOwner()==1 && !ship.isFighter() && !ship.isDrone()
                && !ship.isStation() && !ship.isStationModule()
                && ship.getParentStation()==null && ship.getStationSlot()==null;
    }
    public String statistics() { return "localAuthorityMotionFrames="+localAuthorityMotionFrames+" hudCapacityRebases="+hudCapacityRebases+" nativeStationRoots="+nativeStationRoots+" nativeStationModules="+nativeStationModules+" remoteNativeUpdates="+nativeRemoteMotion.values().stream().mapToLong(CoopCombatNativeRemoteMotion::updates).sum()+" remoteNativeFrames="+nativeRemoteMotion.values().stream().mapToLong(CoopCombatNativeRemoteMotion::nativeFrames).sum()+" remoteNativeHardResets="+nativeRemoteMotion.values().stream().mapToLong(CoopCombatNativeRemoteMotion::hardResets).sum()+" remoteNativePoseCorrections="+nativeRemoteMotion.values().stream().mapToLong(CoopCombatNativeRemoteMotion::corrections).sum()+" maximumNativeOffset="+(int)nativeRemoteMotion.values().stream().mapToDouble(CoopCombatNativeRemoteMotion::maximumOffset).max().orElse(0)+" remoteStaleStops="+nativeRemoteMotion.values().stream().mapToLong(CoopCombatNativeRemoteMotion::stops).sum()+" "+localMotion.statistics()+" shipStateUpdates="+appliedShipStates+" reusedShipStates="+reusedShipStates+" remotePoseCorrections="+visualMotion.values().stream().mapToLong(CoopCombatRemoteMotion::corrections).sum()+" remoteHardResets="+visualMotion.values().stream().mapToLong(CoopCombatRemoteMotion::hardResets).sum()+" maximumRemoteOffset="+(int)visualMotion.values().stream().mapToDouble(CoopCombatRemoteMotion::maximumOffset).max().orElse(0)+" identityClassifications="+identityClassificationBuilds+" identityCacheHits="+identityCacheHits+" "+glowColors.statistics()+" "+reconciler.statistics()+" "+presentation.statistics()+" wrecks="+retired.size()+" "+shipVisuals.statistics()+" "+systemVisuals.statistics()+" "+snapshots.statistics()+" "+remoteWeaponAi.statistics()+" "+nativeSteps.statistics()+" "+presentationClock.statistics()+" "+cosmeticBudget.statistics(); }
    @Override public ShipAPI findRemoved(String id) {
        ShipAPI bound = bindings.get(id);
        if (bound != null) return bound;
        var parsed = CoopBattleEntityId.fromWireKey(id);
        String memberId = parsed.localEntityId();
        if (memberId.startsWith("fleet-member:")) memberId=memberId.substring(13);
        ShipAPI match=null;
        for (ShipAPI ship : engine.getShips()) if (ship!=null&&nativeMatch(ship,id,parsed.playerId(),memberId,false)) {
            if (match != null) throw new IllegalStateException("ambiguous removed member");
            match=ship;
        }
        return match;
    }
    @Override public ShipAPI find(CoopCombatAuthorityFrame.EntityState state) {
        ShipAPI bound = bindings.get(state.entityId());
        if (bound != null && present(bound)) return bound;
        if(bound!=null&&bound.isHulk()&&!retired.contains(bound)){remoteWeaponAi.release(bound);engine.removeEntity(bound);bindings.remove(state.entityId());bindingIds.remove(bound);}
        var station=CoopCombatStationBinding.find(state,nativeStates.get(state.entityId()),bindings,
                engine.getShips(),candidate->!bindingIds.containsKey(candidate)&&present(candidate));
        if(station!=null){bind(state.entityId(),station);if(station.getParentStation()!=null)nativeStationModules++;else nativeStationRoots++;return station;}
        var id = CoopBattleEntityId.fromWireKey(state.entityId());
        String memberId = id.localEntityId();
        if (memberId.startsWith("fleet-member:")) memberId = memberId.substring(13);
        ShipAPI match = null;
        for (ShipAPI ship : engine.getShips()) {
            if (ship == null || bindingIds.containsKey(ship) || !present(ship)) continue;
            if (nativeMatch(ship,state.entityId(),state.ownerPlayerId(),memberId,state.side()==CoopSharedCombatFrame.Side.HOSTILE)) {
                if (match != null) throw new IllegalStateException("ambiguous native fleet-member ID");
                match = ship;
            }
        }
        if (match != null) bind(state.entityId(), match);
        return match;
    }
    private boolean localNative(ShipAPI ship){return ship==originalPlayerShip
            ||ship.getOwner()==0&&localMembers.contains(ship.getFleetMemberId());}
    private static boolean sharedParentIdentity(ShipAPI ship) {
        return ship.isStationModule() || ship.isFighter() || ship.isDrone()
                || ship.getParentStation()!=null || ship.getStationSlot()!=null;
    }
    private boolean nativeMatch(ShipAPI ship,String id,String owner,String member,boolean hostile){
        // Check before the owner mapper: modules may expose a parent's member ID there too.
        if(CoopBattleEntityId.fromWireKey(id).localEntityId().startsWith("fleet-member:")
                && sharedParentIdentity(ship)) return false;
        if(localNative(ship)&&!localPlayerId.equals(owner)){
            if(member.equals(ship.getFleetMemberId())&&identityWarnings.size()<256&&identityWarnings.add(id))
                coop.util.CoopLog.warn(CoopCombatEngineReplica.class,"Coop prevented foreign replica binding to local member entity="+id+" localMember="+member);
            return false;
        }
        String known=nativeIdentity==null?null:nativeIdentity.apply(ship);
        if(known!=null&&!known.isBlank())return known.equals(id);
        if(nativeIdentity!=null&&!localPlayerId.equals(owner)&&!hostile)return false;
        return member.equals(ship.getFleetMemberId());
    }
    @Override public String parentId(CoopCombatAuthorityFrame.EntityState state) {
        var runtime=nativeStates.get(state.entityId());return runtime==null?"":runtime.attachment().parent();
    }
    @Override public ShipAPI spawn(CoopCombatAuthorityFrame.EntityState state, CoopCombatAuthorityFrame frame) {
        ShipAPI pending = bindings.get(state.entityId());
        if (pending != null && spawned.contains(pending) && !present(pending)) {
            engine.addEntity(pending); return pending;
        }
        var runtime=nativeStates.get(state.entityId());
        // Native station/module hulls carry built-in emitters and parent links. Never
        // substitute an unattached FX drone while waiting for their native parent tree.
        if(runtime!=null&&!runtime.attachment().parent().isEmpty()){
            var parent=bindings.get(runtime.attachment().parent());
            if(parent==null||parent.getChildModulesCopy()!=null&&!parent.getChildModulesCopy().isEmpty())return null;
        }
        var details = shipDetails.get(state.entityId());
        if (details == null) return null; // require a complete loadout before creating a real entity
        var loadout=completeLoadouts.get(state.entityId());
        if(completeLoadoutsProvided&&loadout==null)return null;
        if(loadout==null)loadout=frame.weapons().stream().filter(w->w.shipEntityId().equals(state.entityId())).toList();
        ShipVariantAPI variant = Global.getSettings().createEmptyVariant("coop-replica-" + Integer.toHexString(state.entityId().hashCode()),
                Global.getSettings().getHullSpec(state.specId()));
        variant.setNumFluxVents(details.vents()); variant.setNumFluxCapacitors(details.capacitors());
        for (String mod : unpack(details.hullMods())) variant.addMod(mod);
        int wing = 0; for (String id : unpack(details.wings())) variant.setWingId(wing++, id);
        for (var weapon : loadout)
            variant.addWeapon(weapon.slotId(), weapon.weaponId());
        // Restore the local pilot's actual grouping before native weapon groups are constructed.
        if(localPlayerId.equals(state.ownerPlayerId()) && Global.getSector()!=null
                && Global.getSector().getPlayerFleet()!=null) {
            String memberId=CoopBattleEntityId.fromWireKey(state.entityId()).localEntityId().replaceFirst("^fleet-member:","");
            for(var member:Global.getSector().getPlayerFleet().getFleetData().getMembersListCopy())
                if(memberId.equals(member.getId()) && member.getVariant()!=null && member.getVariant().getWeaponGroups()!=null) {
                    for(var original:member.getVariant().getWeaponGroups()) {
                        var group=new com.fs.starfarer.api.loading.WeaponGroupSpec(original.getType());
                        group.setAutofireOnByDefault(original.isAutofireOnByDefault());
                        for(String slot:original.getSlots())group.addSlot(slot);
                        variant.addWeaponGroup(group);
                    }
                    break;
                }
        }
        var grouped=new HashSet<String>();
        if(variant.getWeaponGroups()!=null)for(var group:variant.getWeaponGroups())grouped.addAll(group.getSlots());
        var fallbackGroup=new com.fs.starfarer.api.loading.WeaponGroupSpec(com.fs.starfarer.api.loading.WeaponGroupType.LINKED);
        for(var weapon:loadout)if(grouped.add(weapon.slotId()))fallbackGroup.addSlot(weapon.slotId());
        if(!fallbackGroup.getSlots().isEmpty())variant.addWeaponGroup(fallbackGroup);
        ShipAPI ship = engine.createFXDrone(variant);
        if (ship == null) return null;
        // Register before addEntity: a throwing add cannot cause the next retry to create duplicates.
        bind(state.entityId(),ship); spawned.add(ship);
        ship.setOwner(state.side() == CoopSharedCombatFrame.Side.HOSTILE ? 1 : 0);
        ship.setAlly(state.side()!=CoopSharedCombatFrame.Side.HOSTILE && !localPlayerId.equals(state.ownerPlayerId()));
        ship.setOriginalOwner(ship.getOwner()); ship.setName(state.displayName());
        // A recreated hull is a real pilot presentation, not an FX-only drone.
        ship.setDrone(false);
        // FX drones start on a fighter layer. Restore the actual hull layer, as native ships use.
        if (ship.getHullSize() != null) ship.setLayer(switch (ship.getHullSize()) {
            case CAPITAL_SHIP -> CombatEngineLayers.CAPITAL_SHIPS_LAYER;
            case CRUISER -> CombatEngineLayers.CRUISERS_LAYER;
            case DESTROYER -> CombatEngineLayers.DESTROYERS_LAYER;
            case FRIGATE -> CombatEngineLayers.FRIGATES_LAYER;
            default -> CombatEngineLayers.FIGHTERS_LAYER;
        });
        ship.getLocation().set(state.x(),state.y());
        isolate(ship); engine.addEntity(ship);
        if (state.alive() && localPlayerId.equals(state.ownerPlayerId())) {
            var parsed=CoopBattleEntityId.fromWireKey(state.entityId());
            String memberId=parsed.localEntityId().replaceFirst("^fleet-member:", "");
            if (Global.getSector()!=null && Global.getSector().getPlayerFleet()!=null)
                for (var member : Global.getSector().getPlayerFleet().getFleetData().getMembersListCopy())
                    if (memberId.equals(member.getId())) { ship.setFleetMember(member); break; }
            bindPlayerShip(ship,state);
        }
        return ship;
    }
    @Override public boolean present(ShipAPI ship) { return !retired.contains(ship) && !ship.isHulk() && engine.isEntityInPlay(ship); }
    @Override
    public void apply(ShipAPI ship, CoopCombatAuthorityFrame.EntityState state, CoopCombatAuthorityFrame frame) {
        if (!originals.containsKey(ship)) isolate(ship);
        updateTargetingOwner(ship, state, frame);
        ship.setDoNotRenderSprite(false);
        String id = state.entityId();
        var motionSample = snapshots.motionSample(id);
        long stateTick = motionSample == null ? frame.authorityTick() : motionSample.tick();
        var detail = shipDetails.get(id);
        var runtime = nativeStates.get(id);
        long previousTick = appliedTicks.getOrDefault(id, -1L);
        boolean newTick = previousTick != stateTick;

        ship.setAlphaMult(detail == null ? 1f : detail.alpha());
        boolean phased = detail != null && detail.phased();
        if (ship.isPhased() != phased) ship.setPhased(phased);
        boolean stepReady = motionSample != null && bindings.get(id) == ship && nativeSteps.prepare(ship, renderAt);
        var weapons = weaponRoster(ship);
        presentation.prepareNativeShip(ship, weapons);
        CoopCombatNativeRuntime.apply(ship, runtime, this::livingBoundTarget,
                !currentPilot(ship, state) || nativeAutopilot, runtimeWeaponSlots.slots(ship, weapons),
                glowColors::color, !stepReady);
        shipVisuals.apply(ship, detail, newTick, renderAt, engine.isPaused());
        systemVisuals.apply(engine, ship, runtime, bindings::get, renderAt,
                motionSample == null ? frameReceivedAt : motionSample.receivedAt());

        applied.add(ship);
        bindPlayerShip(ship, state);
        presentation.guardSource(ship);
        applyMotion(ship, state, motionSample, runtime, detail, stateTick, stepReady);
        presentationClock.displayed(ship);

        var sampledWeapons = weaponDetails.getOrDefault(id, Map.of());
        aimWeapons(ship, weapons, sampledWeapons);
        updateHud(ship, state, detail, runtime, newTick);
        if (!newTick) {
            reusedShipStates++;
            return;
        }
        appliedShipStates++;
        if (detail != null) {
            ship.setCurrentCR(detail.combatReadiness());
            armorApplier.apply(ship, detail);
        }
        applyShield(ship, state);
        applyWeaponState(ship, weapons, sampledWeapons, stateTick);
        appliedTicks.put(id, stateTick);
    }

    private void updateTargetingOwner(ShipAPI ship, CoopCombatAuthorityFrame.EntityState state,
                                      CoopCombatAuthorityFrame frame) {
        // Positive remote binding is required before suppressing any native targeting decisions.
        boolean remoteOwner = validatedRemoteOwner(state, frame);
        remoteWeaponAi.update(ship, nativeWeaponsConfigured && bindings.get(state.entityId()) == ship
                && state.alive() && remoteOwner && ship != engine.getPlayerShip() && !localNative(ship)
                && ship.isAlive() && !ship.isHulk() && !ship.isFighter());
    }

    private ShipAPI livingBoundTarget(String id) {
        ShipAPI target = bindings.get(id);
        return target != null && present(target) && target.isAlive() && !target.isHulk() ? target : null;
    }

    private boolean currentPilot(ShipAPI ship, CoopCombatAuthorityFrame.EntityState state) {
        return ship == engine.getPlayerShip() && localPlayerId.equals(state.ownerPlayerId());
    }

    private void applyMotion(ShipAPI ship, CoopCombatAuthorityFrame.EntityState state,
                             CoopCombatSnapshotBuffer.MotionSample sample, CoopCombatNativeRuntime.State runtime,
                             CoopCombatAuthorityFrame.ShipState detail, long tick, boolean stepReady) {
        boolean local = currentPilot(ship, state);
        boolean predicted = nativePilot(ship);
        var attachment = runtime == null ? null : runtime.attachment();
        boolean attached = attachment != null && !attachment.parent().isEmpty();
        var pose = predicted || !local ? null : snapshots.pose(state, renderAt, true);
        if (!predicted && attached) pose = attachedPose(state, pose, attachment);
        float timeScale = CoopCombatLocalMotion.timeScale(ship);
        boolean teleport = discontinuities.observe(ship, sample, detail, runtime, timeScale);
        boolean fresh = sample != null && renderAt >= sample.receivedAt() && renderAt - sample.receivedAt() <= 500;
        float travel = presentationClock.compensate(ship, renderAt, nativeSteps.seconds(ship), stepReady && !attached,
                snapshots.rate(), timeScale, engine.isPaused(), fresh, predicted, teleport);

        boolean nativeAutopilotPose = !predicted && !attached && local && nativePilotConfigured
                && ship.isAlive() && !ship.isHulk();
        var mode = CoopCombatReplicaPolicy.motion(predicted, local, attached, nativeAutopilotPose);

        if (mode == CoopCombatReplicaPolicy.Motion.LOCAL_CONTROL) {
            applyLocalMotion(ship, state, sample, tick, teleport, travel);
            return;
        }

        if (!local) localMotion.forget(state.entityId());
        if (mode == CoopCombatReplicaPolicy.Motion.AUTHORITY) {
            applyAuthorityMotion(ship, state, sample, tick, local, fresh, teleport, travel);
            return;
        }

        nativeRemoteMotion.remove(ship);
        if (mode == CoopCombatReplicaPolicy.Motion.DISPLAY_ONLY) {
            pose = visualMotion.computeIfAbsent(ship, key -> new CoopCombatRemoteMotion()).sample(
                    pose, tick, renderAt, state.velocityX(), state.velocityY(), state.angularVelocity());
        }
        ship.getLocation().set(pose.x(), pose.y());
        ship.getVelocity().set(state.velocityX(), state.velocityY());
        ship.setFacing(pose.facing());
        ship.setAngularVelocity(state.angularVelocity());
    }

    private CoopCombatVisualMotion.Pose attachedPose(CoopCombatAuthorityFrame.EntityState state,
                                                      CoopCombatVisualMotion.Pose localPose,
                                                      CoopCombatNativeRuntime.Attachment attachment) {
        var pose = localPose != null ? localPose : snapshots.pose(state, renderAt, false);
        var parent = snapshots.entity(attachment.parent());
        if (parent == null || parent.entityId().equals(state.entityId())) return pose;
        var parentShip = bindings.get(parent.entityId());
        boolean parentLocal = currentPilot(parentShip, parent);
        var parentPose = parentShip != null && present(parentShip)
                ? new CoopCombatVisualMotion.Pose(parentShip.getLocation().x, parentShip.getLocation().y, parentShip.getFacing())
                : snapshots.pose(parent, renderAt, parentLocal);
        return CoopCombatNativeRuntime.compose(parentPose, attachment);
    }

    private void applyLocalMotion(ShipAPI ship, CoopCombatAuthorityFrame.EntityState state,
                                  CoopCombatSnapshotBuffer.MotionSample sample, long tick, boolean teleport,
                                  float travel) {
        var previous = nativeRemoteMotion.remove(ship);
        if (previous != null) {
            // Consume a newly arrived authoritative discontinuity without resetting pilot velocity.
            float vx = ship.getVelocity().x, vy = ship.getVelocity().y, angular = ship.getAngularVelocity();
            previous.applyContinuous(ship, sample, state, tick, renderAt, snapshots.rate(), engine.isPaused(),
                    teleport, travel);
            ship.getVelocity().set(vx, vy);
            ship.setAngularVelocity(angular);
            localMotion.resume(sample, renderAt);
        }
        var raw = sample.state();
        float age = (float) (Math.min(120, Math.max(0, renderAt - sample.receivedAt())) * snapshots.rate() / 1000)
                * CoopCombatLocalMotion.timeScale(ship);
        var target = new CoopCombatVisualMotion.Pose(raw.x() + raw.velocityX() * age, raw.y() + raw.velocityY() * age,
                raw.facing() + raw.angularVelocity() * age);
        localMotion.applyContinuous(ship, sample, target, renderAt, teleport, travel, sakuraAllowance);
    }

    private void applyAuthorityMotion(ShipAPI ship, CoopCombatAuthorityFrame.EntityState state,
                                      CoopCombatSnapshotBuffer.MotionSample sample, long tick, boolean local,
                                      boolean fresh, boolean teleport, float travel) {
        // Own autopilot/UI-gated ships use the same packet-gated integration as remote hulls.
        var motion = nativeRemoteMotion.get(ship);
        if (motion == null) {
            motion = new CoopCombatNativeRemoteMotion();
            if (local && localMotion.tracked(state.entityId())) motion.baseline(renderAt);
            nativeRemoteMotion.put(ship, motion);
        }
        if (local) {
            localAuthorityMotionFrames++;
            localMotion.forget(state.entityId());
        }
        motion.applyContinuous(ship, sample, state, tick, renderAt, snapshots.rate(), engine.isPaused(),
                teleport, travel, !local && fresh && !teleport ? sakuraAllowance : 0);
    }

    private void aimWeapons(ShipAPI ship, List<WeaponAPI> weapons,
                            Map<String, CoopCombatAuthorityFrame.WeaponState> samples) {
        boolean localAim = localAimOwner(ship);
        for (var weapon : weapons) {
            var slot = weapon.getSlot();
            if (slot == null) continue;
            weapon.setSuspendAutomaticTurning(!localAim);
            var remote = matchingWeapon(weapon, samples.get(slot.getId()));
            if (remote != null && !(nativeWeaponsConfigured && localAim)) {
                weapon.setCurrAngle(nativeWeaponsConfigured ? remote.angle()
                        : snapshots.weaponAngleRelative(remote, renderAt, ship.getFacing()));
            }
        }
    }

    private void updateHud(ShipAPI ship, CoopCombatAuthorityFrame.EntityState state,
                           CoopCombatAuthorityFrame.ShipState detail, CoopCombatNativeRuntime.State runtime,
                           boolean newTick) {
        if (newTick) {
            CoopCombatNativeRuntime.applyLimits(ship, runtime == null ? null : runtime.limits());
            if (runtime != null && !runtime.limits().equals(CoopCombatNativeRuntime.NO_LIMITS)) limitApplied.add(ship);
        }
        var capacity = CoopCombatHudValues.capacity(ship);
        // Native flux capacity may first refresh after the corresponding packet is applied.
        if (newTick || !capacity.equals(hudCapacities.get(ship))) {
            if (!newTick) hudCapacityRebases++;
            CoopCombatHudValues.apply(ship, state, detail, runtime, capacity);
            hudCapacities.put(ship, capacity);
        }
    }

    private static void applyShield(ShipAPI ship, CoopCombatAuthorityFrame.EntityState state) {
        ShieldAPI shield = ship.getShield();
        if (shield == null) return;
        if (state.shieldActive()) shield.toggleOn();
        else shield.toggleOff();
        shield.forceFacing(state.shieldFacing());
    }

    private void applyWeaponState(ShipAPI ship, List<WeaponAPI> weapons,
                                  Map<String, CoopCombatAuthorityFrame.WeaponState> samples, long tick) {
        for (var weapon : weapons) {
            weapon.setForceNoFireOneFrame(true);
            var slot = weapon.getSlot();
            var remote = matchingWeapon(weapon, samples.get(slot == null ? "" : slot.getId()));
            if (remote == null || presentation.syncWeapon(ship, weapon, remote, tick)) continue;
            if (remote.ammoRemaining() >= 0 && weapon.usesAmmo()) {
                weapon.setAmmo(CoopCombatHudValues.ammo(remote.ammoRemaining(), weapon.getMaxAmmo()));
            }
            weapon.setRemainingCooldownTo(CoopCombatHudValues.cooldown(remote.cooldownRemainingMillis() / 1000f,
                    weapon.getCooldown()));
            if (remote.disabled() && !weapon.isDisabled()) weapon.disable(true);
            else if (!remote.disabled() && weapon.isDisabled()) weapon.repair();
        }
    }

    private static CoopCombatAuthorityFrame.WeaponState matchingWeapon(
            WeaponAPI weapon, CoopCombatAuthorityFrame.WeaponState remote) {
        return remote != null && remote.weaponId().equals(weapon.getId()) ? remote : null;
    }

    private boolean authorityNotices;
    void useAuthorityNotices(){authorityNotices=true;}
    @Override public void remove(ShipAPI ship, boolean destroyed) {
        nativeSteps.forget(ship);presentationClock.forget(ship);discontinuities.forget(ship);presentation.forgetShip(ship);
        runtimeWeaponSlots.forget(ship);
        if(destroyed && engine.isPaused())return; // native explosions cannot decay during deployment UI
        armorApplier.forget(ship);
        remoteWeaponAi.release(ship);
        visualMotion.remove(ship);nativeRemoteMotion.remove(ship);
        String removedId=bindingIds.get(ship);if(removedId!=null)identityClassifications.remove(removedId);
        if (destroyed) {
            if(retired.contains(ship))return;
            isolate(ship);
            ship.setPhased(false);if(!(ship.isFighter()&&ship.getWing()!=null))ship.setShipAI(null);
            ship.setExtraAlphaMult(1f);ship.setExtraAlphaMult2(1f);ship.setAlphaMult(1f);ship.setDoNotRenderSprite(false);
            // setHulk(true) alone bypasses the engine's death, breakup and explosion pipeline.
            // Only this authenticated terminal entity may take local cosmetic killing damage.
            var stats=ship.getMutableStats();
            if(stats!=null){stats.getHullDamageTakenMult().unmodify(KEY);stats.getArmorDamageTakenMult().unmodify(KEY);}
            try{
                ship.setHitpoints(1f);
                // Never ask a delegated replica to roll the native disabled/destroyed decision again.
                if(authorityNotices)ship.setHulk(true);
                else engine.applyDamage(ship,new org.lwjgl.util.vector.Vector2f(ship.getLocation()),1000000f,DamageType.OTHER,0f,true,false,null,false);
                ship.setHitpoints(0f);ship.setRenderEngines(false);retired.add(ship);
                detachTacticalRecord(engine,ship);
            }finally{
                if(stats!=null){stats.getHullDamageTakenMult().modifyMult(KEY,0);stats.getArmorDamageTakenMult().modifyMult(KEY,0);}
            }
            // A small native bloom is independent of the user's full-screen-whiteout setting.
            engine.addSmoothParticle(new org.lwjgl.util.vector.Vector2f(ship.getLocation()),new org.lwjgl.util.vector.Vector2f(),Math.max(180,ship.getCollisionRadius()*8),1f,.35f,java.awt.Color.WHITE);
        } else {
            // Retire the tactical record *before* removing its body. A bare removal
            // lets RC8 classify a missing deployed member as a local casualty.
            int side=ship.getOriginalOwner();
            if((side==0 || side==1) && !ship.isFighter() && ship.getParentStation()==null
                    && ship.getStationSlot()==null && ship.getFleetMember()!=null) {
                var manager=engine.getFleetManager(side);
                if(manager!=null) {
                    manager.removeDeployed(ship,true);
                    coop.util.CoopLog.info(CoopCombatEngineReplica.class,
                            "Coop replica retreat entity="+removedId+" member="+ship.getFleetMemberId());
                }
            }
            engine.removeEntity(ship);
        }
    }
    /** removeDeployed(false) detaches the tactical roster but preserves native wreck/debris. */
    static void detachTacticalRecord(CombatEngineAPI engine, ShipAPI ship) {
        int side=ship.getOriginalOwner();
        if(side<0 || side>1) side=ship.getOwner();
        if(side<0 || side>1) return;
        var manager=engine.getFleetManager(side);
        if(manager==null) return;
        manager.removeDeployed(ship,false);
        // Station modules share a parent member: never remove that parent from reserves here.
        if(ship.getParentStation()==null && ship.getStationSlot()==null && ship.getFleetMember()!=null)
            manager.removeFromReserves(ship.getFleetMember());
    }
    private CoopCombatAuthorityFrame wreckFrame;
    private void updateWrecks(){
        if(wreckFrame==null)return;
        int budget=4;
        for(var state:wreckFrame.entities()) {
            if(state.alive()||!CoopCombatEntityReconciler.isShip(state.kind()))continue;
            var detail=shipDetails.get(state.entityId());if(detail==null)continue;
            try{
                ShipAPI ship=bindings.get(state.entityId());
                if(ship==null){if(wrecks.size()>=256||budget--<=0)continue;ship=spawn(state,wreckFrame);if(ship==null)continue;}
                if(!retired.contains(ship))remove(ship,true);
                wrecks.put(state.entityId(),ship);
                var sample=snapshots.motionSample(state.entityId());long revision=sample==null?wreckFrame.authorityTick():sample.tick();
                if(revision>wreckTicks.getOrDefault(state.entityId(),Long.MIN_VALUE)){
                    var raw=sample==null?state:sample.state();
                    ship.getLocation().set(raw.x(),raw.y());ship.getVelocity().set(raw.velocityX(),raw.velocityY());
                    ship.setFacing(raw.facing());ship.setAngularVelocity(raw.angularVelocity());wreckTicks.put(state.entityId(),revision);
                }
                ship.setDoNotRenderSprite(false);ship.setAlphaMult(1);ship.setExtraAlphaMult(1);ship.setExtraAlphaMult2(1);
            }catch(RuntimeException|LinkageError ignored){ /* bounded next-frame retry */ }
        }
    }

    private void bindPlayerShip(ShipAPI ship, CoopCombatAuthorityFrame.EntityState state) {
        if (!localPlayerId.equals(state.ownerPlayerId())||ship.isShuttlePod()) return;
        ShipAPI current=engine.getPlayerShip();
        // A valid native command transfer to another owned replica must not be pulled back.
        if(current!=null && current!=ship && current.isAlive() && !current.isHulk()) {
            String currentId=bindingIds.get(current);
            if(currentId!=null && localPlayerId.equals(CoopBattleEntityId.fromWireKey(currentId).playerId()))return;
        }
        String member=CoopBattleEntityId.fromWireKey(state.entityId()).localEntityId().replaceFirst("^fleet-member:","");
        if(current!=ship && (localControlMemberId.isEmpty() || !member.equals(localControlMemberId)))return;
        controlledBinding=state.entityId();
        if (engine.getPlayerShip()!=ship) engine.setPlayerShipExternal(ship);
    }
    private void bind(String id, ShipAPI ship) {
        ShipAPI previous=bindings.get(id);
        if(previous!=null&&previous!=ship){nativeSteps.forget(previous);presentationClock.forget(previous);discontinuities.forget(previous);presentation.forgetShip(previous);armorApplier.forget(previous);}
        bindings.put(id,ship);
        if(previous!=null&&previous!=ship){remoteWeaponAi.release(previous);if(id.equals(bindingIds.get(previous)))bindingIds.remove(previous);}
        bindingIds.put(ship,id);
    }
    String entityId(ShipAPI ship){return bindingIds.getOrDefault(ship,"");}
    public void finish(String authorityOutcome) {
        nativeSteps.baseline();presentationClock.reanchor();discontinuities.clear();
        returnExit.request(engine,"replica",authorityOutcome);
    }
    public void cleanup() {
        resetSakuraWindow();
        nativeSteps.cleanup();presentationClock.reanchor();discontinuities.clear();cosmeticBudget.reset();wreckTicks.clear();
        remoteWeaponAi.cleanup();glowColors.clear();identityClassifications.clear();
        runtimeWeaponSlots.retain(null);
        nextRuntimeSlotSweep=0;
        hudCapacities.clear();hudCapacityRebases=0;appliedShipStates=reusedShipStates=0;nativeStates=Map.of();localMotion.clear();nativePilotReady=false;nativeAutopilot=false;nativeFireMask=0;localAuthorityMotionFrames=0;
        visualMotion.clear();nativeRemoteMotion.clear();snapshots.clear();
        presentation.cleanup();
        for(var ship:originals.keySet())try{for(var weapon:ship.getAllWeapons())weapon.setSuspendAutomaticTurning(false);}catch(RuntimeException|LinkageError ignored){}
        shipVisuals.cleanup();systemVisuals.clear();
        for(ShipAPI ship:retired)try{if(engine.isEntityInPlay(ship))engine.removeEntity(ship);}catch(RuntimeException|LinkageError ignored){}
        // CombatEngine has already disposed its entity lists on the first campaign frame.
        // Every engine access must be best effort, including the player-ship restore.
        try {
            engine.setDoNotEndCombat(false);
            if (originalPlayerShip != null && present(originalPlayerShip) && spawned.contains(engine.getPlayerShip()))
                engine.setPlayerShipExternal(originalPlayerShip);
        } catch (RuntimeException | LinkageError ignored) { }
        for (var entry : originals.entrySet()) {
            ShipAPI ship = entry.getKey(); Saved saved = entry.getValue();
            try {
                if (spawned.contains(ship)) { if (present(ship)) engine.removeEntity(ship); continue; }
                ship.setShipAI(saved.ai()); ship.setCollisionClass(saved.collision()); ship.setAlphaMult(saved.alpha());
                ship.setDoNotRenderSprite(saved.hidden()); ship.setPhased(saved.phased());
                if(limitApplied.contains(ship))ship.setMaxHitpoints(saved.maximumHull());
                var stats = ship.getMutableStats();
                if(limitApplied.contains(ship)){stats.getHullBonus().unmodify(CoopCombatNativeRuntime.LIMIT_KEY);stats.getFluxCapacity().unmodify(CoopCombatNativeRuntime.LIMIT_KEY);}
                stats.getHullDamageTakenMult().unmodify(KEY); stats.getArmorDamageTakenMult().unmodify(KEY);
                stats.getShieldDamageTakenMult().unmodify(KEY); stats.getEmpDamageTakenMult().unmodify(KEY);
            } catch (RuntimeException | LinkageError ignored) { }
        }
        controlledBinding="";
        hullNames.clear();terminalNotices.clear();
        retired.clear();wrecks.clear();wreckFrame=null;
        limitApplied.clear();originals.clear(); spawned.clear(); bindings.clear(); bindingIds.clear(); armorApplier.clear(); applied.clear(); receivedFrame=false;
        appliedTicks.clear(); shipDetails.clear(); weaponDetails.clear();
        completeLoadouts=Map.of();completeLoadoutsProvided=false;
    }
    private static CoopCombatAuthorityFrame.ShipState details(CoopCombatAuthorityFrame frame,String id) {
        for (var details : frame.shipStates()) if (details.entityId().equals(id)) return details;
        return null;
    }
    // Compatibility entry points: pure wire rules must not depend on the native engine adapter.
    static List<String> unpack(String value) {
        return CoopCombatStringListCodec.unpack(value);
    }
    static String pack(Collection<String> values) {
        return CoopCombatStringListCodec.pack(values);
    }
}
