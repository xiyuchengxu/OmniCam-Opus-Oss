package local.jiege.master;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Pure decision logic shared by the C0 preflight and offline tests. It has no Android APIs, I/O, camera calls or
 * configuration writes. A real adapter must supply independently observed
 * snapshots and camera lifecycle events; a receipt never creates a session.
 * No approved on-device profile is shipped. Tests use synthetic profiles.
 */
public final class Gt8MasterController {
    public static final String SPACE = "gt8_master_v1";
    public static final int SCHEMA = 1;
    public static final String APP = "1.4.2";
    public static final String CAMERA = "7.006.424";
    public static final String FIRMWARE = "RMX5200_17.0.2.300(CN01)";
    public static final String UNIT = "3280dc065b5d77bcbfcbd3531db1a5049df8e7428c38b4f43e06e5f6b3fca18c";
    public static final String STOCK = "8c6240f6f150dd4295b353f0f42b6698cf246739945bc3fa0d05925be3f18ee8";
    public static final String HP = "b47702158cf8b96ed44fbba7ebd4e1618b1972d280dc05b15c10c4a4526e594c";

    public enum State { OFF, BLOCKED, PENDING, READY, ACTIVE, FAILED }
    public enum Op { IDLE, ENABLE, CLOSE }
    public enum Marker { CLEAN, NEEDS_EXIT, UNKNOWN }
    public enum Reason {
        NONE, LEGACY_IGNORED, UNCONFIRMED_EXIT, MISSING_SNAPSHOT, DEVICE, VERSION,
        SYMBOLS, LOCKED, PERMISSION, TRANSITION, POP_CONFLICT, XPAN_CONFLICT, HP_STATE,
        CONFIG, NO_PROFILE, CHANGED, TIMEOUT, BAD_ROUTE, BAD_MODE, BAD_JPG, BAD_EXIT,
        CAMERA_FAILED, STALE, MERGED, CLOSE_REQUIRED, SESSION, CLOCK
    }

    public record Flags(String pop, String xpan, String hp) {}

    /** generation must advance on every switch/config transition, even A->B->A. */
    public record Snapshot(String model, String firmware, String app, String camera, int module,
            boolean readable, boolean stable, boolean rollbackLocked, int symbolMatches,
            Flags requested, Flags applied, String config, String unitHash, String featureHash,
            long generation) {}

    /** Supplied only from separately verified C0/C1 evidence, never from the current ack. */
    public record Profile(String config, String baseMode, String baseRoute, String masterRoute,
            boolean standardValidated) {}

    public record Receipt(UUID request, UUID session, long generation, String app, String camera,
            Op operation, long observedMs, boolean ok, String mode, String route,
            boolean standardJpg, boolean drained) {}

    public record Event(long time, UUID request, UUID session, State state, Op op, Reason reason) {}
    public record Legacy(boolean detected, boolean ignored) {}
    public record View(State state, Op operation, boolean requestedEnabled, Marker marker,
            UUID request, UUID session, Reason reason, Reason firstFailure,
            boolean canStartPopOrXpan) {}

    private final LongSupplier clock;
    private final long timeoutMs;
    private final Profile profile;
    private final ArrayDeque<Event> events = new ArrayDeque<>();
    private final Legacy legacy;
    private State state = State.OFF;
    private Op op = Op.IDLE;
    private Reason reason = Reason.NONE;
    private Reason firstFailure = Reason.NONE;
    private boolean needsExit;
    private boolean clockFault;
    private UUID request;
    private UUID session;
    private Snapshot atCheck;
    private long sessionSerial;
    private long operationStarted = -1;
    private long sessionStarted = -1;
    private long lastNow;
    private long maxGeneration;

    // Called only on an independent observation or AFTER validating callback identity.
    // An in-flight operation is pinned to its first observed snapshot, even on close.
    private Reason validate(Snapshot s, boolean enabling) {
        if (s == null) return Reason.MISSING_SNAPSHOT;
        if (s.generation < maxGeneration) return Reason.CHANGED;
        maxGeneration = s.generation;
        Reason r = check(s, enabling);
        if (r != Reason.NONE) return r;
        if (atCheck == null) atCheck = s;
        return atCheck.equals(s) ? Reason.NONE : Reason.CHANGED;
    }

    public Gt8MasterController(LongSupplier elapsedMs, long timeoutMs, Profile approved,
            Marker previous, Map<String, ?> old) {
        clock = Objects.requireNonNull(elapsedMs);
        if (timeoutMs <= 0) throw new IllegalArgumentException("timeout");
        this.timeoutMs = timeoutMs;
        profile = approved;
        needsExit = previous != Marker.CLEAN;
        lastNow = clock.getAsLong();
        if (lastNow < 0) {
            clockFault = true;
            state = State.FAILED;
            reason = firstFailure = Reason.CLOCK;
        }
        boolean seen = old != null && (old.containsKey("master_mode_unlock")
                || old.containsKey("master_active") || old.containsKey("master_applied"));
        legacy = new Legacy(seen, seen);
        if (seen) log(Reason.LEGACY_IGNORED);
        // CLEAN means a verified clean shutdown or first installation of this namespace.
        // Never rehydrate ACTIVE, READY, a request ID or a camera identity from storage.
        if (!clockFault && previous != Marker.CLEAN) {
            needsExit = true;
            fail(Reason.UNCONFIRMED_EXIT);
        }
    }

    public Legacy legacy() { return legacy; }
    public synchronized List<Event> history() { return List.copyOf(events); }

    private void log(Reason why) {
        if (events.size() == 64) events.removeFirst();
        events.addLast(new Event(lastNow, request, session, state, op, why));
    }

    private boolean discard() {
        log(Reason.STALE);
        return false;
    }

    private void fail(Reason why) {
        if (firstFailure == Reason.NONE) firstFailure = why;
        reason = why;
        state = State.FAILED;
        log(why); // retain the originating operation and session in the audit event
        op = Op.IDLE;
        operationStarted = -1;
        sessionStarted = -1;
        session = null;
    }

    private boolean checkTime() {
        if (clockFault) return false;
        long now = clock.getAsLong();
        if (now < 0 || now < lastNow) {
            clockFault = true;
            fail(Reason.CLOCK);
            return false;
        }
        lastNow = now;
        if (operationStarted >= 0 && now - operationStarted >= timeoutMs) {
            fail(Reason.TIMEOUT);
            return false;
        }
        return true;
    }

    private boolean ownsEnable() { return op == Op.ENABLE; }

    public synchronized View view() {
        checkTime();
        return new View(state, op, ownsEnable(), needsExit ? Marker.NEEDS_EXIT : Marker.CLEAN,
                request, session, reason, firstFailure,
                op == Op.IDLE && !needsExit && !clockFault); // rejected preflight must not lock stock controls
    }

    private static boolean routeKnown(String route) {
        return "professional".equals(route) || "professionalFull".equals(route)
                || "master".equals(route);
    }

    static Reason checkConfig(Snapshot s, boolean enabling) {
        if (s == null || s.applied == null || s.requested == null) return Reason.MISSING_SNAPSHOT;
        if (!s.readable) return Reason.PERMISSION;
        if (!"RMX5200".equals(s.model) || !FIRMWARE.equals(s.firmware)) return Reason.DEVICE;
        if (!APP.equals(s.app) || !CAMERA.equals(s.camera) || s.module != 1402) return Reason.VERSION;
        if (s.symbolMatches != 1) return Reason.SYMBOLS;
        if (enabling && s.rollbackLocked) return Reason.LOCKED;
        if (!s.stable || s.generation < 1) return Reason.TRANSITION;
        return checkTables(s.requested, s.applied, s.config, s.unitHash, s.featureHash);
    }

    // C0 can compare what is visible now. It cannot manufacture a config generation or a profile.
    static Reason checkTables(Flags want, Flags have, String config, String unit, String feature) {
        if (want == null || have == null) return Reason.MISSING_SNAPSHOT;
        if (!"off".equals(want.pop) || !"off".equals(have.pop)) return Reason.POP_CONFLICT;
        if (!"off".equals(want.xpan) || !"off".equals(have.xpan)) return Reason.XPAN_CONFLICT;
        boolean hp = "on".equals(have.hp);
        if ((!hp && !"off".equals(have.hp)) || !Objects.equals(have.hp, want.hp)) return Reason.HP_STATE;
        if (!(hp ? "hp" : "stock").equals(config) || !UNIT.equals(unit)
                || !(hp ? HP : STOCK).equals(feature)) return Reason.CONFIG;
        return Reason.NONE;
    }

    private Reason check(Snapshot s, boolean enabling) {
        Reason invalid = checkConfig(s, enabling);
        if (invalid != Reason.NONE) return invalid;
        if (profile == null || !s.config.equals(profile.config)
                || !("wm.j1".equals(profile.baseMode) || "wm.u".equals(profile.baseMode))
                || !routeKnown(profile.baseRoute)) return Reason.NO_PROFILE;
        if (enabling && (!profile.standardValidated || !routeKnown(profile.masterRoute))) {
            return Reason.NO_PROFILE;
        }
        return Reason.NONE;
    }

    /** Start only on an explicit UI action. The async preflight must echo this UUID. */
    public synchronized UUID requestEnable() {
        if (!checkTime()) return null;
        if (ownsEnable()) {
            log(Reason.MERGED);
            return request;
        }
        if (needsExit || op == Op.CLOSE || reason == Reason.CLOCK) {
            log(Reason.CLOSE_REQUIRED);
            return null;
        }
        request = UUID.randomUUID();
        session = null;
        atCheck = null;
        firstFailure = reason = Reason.NONE;
        state = State.PENDING;
        op = Op.ENABLE;
        operationStarted = lastNow;
        sessionStarted = -1;
        log(reason);
        return request;
    }

    public synchronized boolean preflight(UUID id, Snapshot s) {
        if (!checkTime()) return false;
        if (!ownsEnable() || state != State.PENDING || !Objects.equals(request, id)) return discard();
        Reason checked = validate(s, true);
        if (checked != Reason.NONE) {
            block(checked);
            return false;
        }
        state = State.READY;
        // No camera yet: no running work, no countdown. Bind starts the receipt deadline.
        operationStarted = -1;
        log(Reason.NONE);
        return true;
    }

    private void block(Reason why) {
        state = State.BLOCKED;
        op = Op.IDLE;
        operationStarted = -1;
        reason = why;
        log(why);
    }

    /** Independent observer. Also call immediately before accepting a new camera task. */
    public synchronized boolean observe(Snapshot s) {
        if (!checkTime()) return false;
        if (op == Op.IDLE) {
            if (s != null) maxGeneration = Math.max(maxGeneration, s.generation);
            return false;
        }
        Reason checked = validate(s, ownsEnable());
        if (checked != Reason.NONE) {
            if (state == State.PENDING) block(checked); else fail(checked);
            return false;
        }
        return state == State.ACTIVE;
    }

    /**
     * A lifecycle observer, not a receipt, binds a camera session. serial is a
     * strictly increasing positive process/session generation.
     */
    public synchronized UUID opened(UUID id, long serial, Snapshot s) {
        if (!checkTime()) return null;
        if (id == null || !Objects.equals(request, id) || serial <= 0 || serial <= sessionSerial) {
            discard();
            return null;
        }
        if (op == Op.IDLE || (state != State.READY && state != State.ACTIVE)) {
            discard();
            return null;
        }
        sessionSerial = serial;
        Reason checked = validate(s, ownsEnable());
        if (checked != Reason.NONE) {
            fail(checked);
            return null;
        }
        // A rebind gets a new identity and minimum timestamp, not a renewed deadline.
        if (operationStarted < 0) operationStarted = lastNow;
        needsExit = true;
        session = UUID.randomUUID();
        sessionStarted = lastNow;
        state = State.READY;
        log(Reason.SESSION);
        return session;
    }

    /** Stop new work; the exit debt remains until a current-session close receipt is verified. */
    public synchronized UUID requestClose() {
        if (!checkTime()) return null;
        if (op == Op.CLOSE) {
            log(Reason.MERGED);
            return request;
        }
        request = UUID.randomUUID();
        session = null;
        sessionStarted = -1;
        atCheck = null;
        reason = Reason.NONE;
        if (needsExit) {
            op = Op.CLOSE;
            state = State.READY;
            operationStarted = lastNow;
        } else {
            op = Op.IDLE;
            state = State.OFF;
            operationStarted = -1;
        }
        log(reason);
        return request;
    }

    public synchronized boolean receive(Receipt ack, Snapshot live) {
        if (!checkTime()) return false;
        // Identity is checked before any live snapshot can change the current state.
        if (ack == null || op == Op.IDLE || state != State.READY || session == null || atCheck == null
                || !Objects.equals(request, ack.request) || !Objects.equals(session, ack.session)
                || op != ack.operation || !APP.equals(ack.app) || !CAMERA.equals(ack.camera)
                || ack.observedMs < sessionStarted || ack.observedMs > lastNow
                || ack.generation != atCheck.generation) return discard();
        Reason checked = validate(live, ownsEnable());
        if (checked != Reason.NONE) {
            fail(checked);
            return false;
        }
        if (!ack.ok) {
            fail(Reason.CAMERA_FAILED);
            return false;
        }
        if (op == Op.CLOSE) {
            if (!ack.drained || profile == null || !profile.baseMode.equals(ack.mode)
                    || !profile.baseRoute.equals(ack.route)) {
                fail(Reason.BAD_EXIT);
                return false;
            }
            state = State.OFF;
            op = Op.IDLE;
            needsExit = false;
            operationStarted = -1;
            sessionStarted = -1;
            session = null;
            log(Reason.NONE);
            return true;
        }
        if (!"wm.m0".equals(ack.mode)) {
            fail(Reason.BAD_MODE);
            return false;
        }
        if (profile == null || !profile.masterRoute.equals(ack.route)) {
            fail(Reason.BAD_ROUTE);
            return false;
        }
        if (!ack.standardJpg) {
            fail(Reason.BAD_JPG);
            return false;
        }
        state = State.ACTIVE;
        operationStarted = -1;
        sessionStarted = -1;
        log(Reason.NONE);
        return true;
    }

    /** A confirmed end of the bound session revokes ACTIVE immediately. */
    public synchronized void ended(UUID id) {
        if (!checkTime()) return;
        if (session == null || !Objects.equals(session, id)) {
            discard();
            return;
        }
        log(Reason.SESSION);
        session = null;
        sessionStarted = -1;
        if (state == State.ACTIVE && op == Op.ENABLE) {
            state = State.READY;
            operationStarted = -1; // No running check while waiting for the next launch.
        } else {
            fail(Reason.UNCONFIRMED_EXIT);
        }
    }
}
