package local.jiege.master;

import java.util.Map;
import java.util.UUID;

public final class Gt8MasterControllerTest {
    private static long now;
    private static final Gt8MasterController.Profile STOCK = new Gt8MasterController.Profile(
            "stock", "wm.j1", "professional", "master", true);
    private static final Gt8MasterController.Profile HP = new Gt8MasterController.Profile(
            "hp", "wm.j1", "professional", "professionalFull", true);

    private static Gt8MasterController.Snapshot snap(String config, String hp, long generation) {
        return new Gt8MasterController.Snapshot("RMX5200", Gt8MasterController.FIRMWARE,
                Gt8MasterController.APP, Gt8MasterController.CAMERA, 1402, true, true, false, 1,
                new Gt8MasterController.Flags("off", "off", hp),
                new Gt8MasterController.Flags("off", "off", hp), config,
                Gt8MasterController.UNIT,
                "on".equals(hp) ? Gt8MasterController.HP : Gt8MasterController.STOCK,
                generation);
    }

    private static Gt8MasterController.Snapshot withFlags(Gt8MasterController.Snapshot s,
            Gt8MasterController.Flags requested, Gt8MasterController.Flags applied) {
        return new Gt8MasterController.Snapshot(s.model(), s.firmware(), s.app(), s.camera(), s.module(),
                s.readable(), s.stable(), s.rollbackLocked(), s.symbolMatches(), requested, applied,
                s.config(), s.unitHash(), s.featureHash(), s.generation());
    }

    private static Gt8MasterController c(Gt8MasterController.Profile p,
            Gt8MasterController.Marker marker) {
        now = 0;
        return new Gt8MasterController(() -> now, 1000, p, marker,
                Map.of("master_mode_unlock", true));
    }

    private static void ok(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static void same(Object actual, Object expected, String message) {
        ok(java.util.Objects.equals(actual, expected),
                message + " got=" + actual + " want=" + expected);
    }

    private static UUID prepare(Gt8MasterController c, Gt8MasterController.Snapshot s,
            long serial) {
        UUID request = c.requestEnable();
        ok(request != null, "request");
        ok(c.preflight(request, s), "preflight");
        UUID session = c.opened(request, serial, s);
        ok(session != null, "opened");
        return session;
    }

    private static Gt8MasterController.Receipt ack(UUID request, UUID session, long generation,
            Gt8MasterController.Op operation, long observedMs, boolean good, String mode,
            String route, boolean jpg, boolean drained) {
        return new Gt8MasterController.Receipt(request, session, generation,
                Gt8MasterController.APP, Gt8MasterController.CAMERA, operation, observedMs,
                good, mode, route, jpg, drained);
    }

    private static void s01LegacyAndDirtyStart() {
        Gt8MasterController clean = c(STOCK, Gt8MasterController.Marker.CLEAN);
        same(clean.view().state(), Gt8MasterController.State.OFF,
                "old true must remain off");
        ok(clean.legacy().detected() && clean.legacy().ignored(), "legacy marker");

        Gt8MasterController dirty = c(STOCK, Gt8MasterController.Marker.NEEDS_EXIT);
        same(dirty.view().state(), Gt8MasterController.State.FAILED,
                "dirty restore must fail");
        same(dirty.view().reason(), Gt8MasterController.Reason.UNCONFIRMED_EXIT,
                "dirty reason");
        ok(dirty.requestEnable() == null, "dirty state must not enable");
        ok(dirty.view().marker() == Gt8MasterController.Marker.NEEDS_EXIT,
                "exit debt retained");
    }

    private static void s02BlockedInputs() {
        Gt8MasterController c = c(STOCK, Gt8MasterController.Marker.CLEAN);
        UUID request = c.requestEnable();
        Gt8MasterController.Snapshot base = snap("stock", "off", 1);
        Gt8MasterController.Snapshot pop = withFlags(base,
                new Gt8MasterController.Flags("on", "off", "off"), base.applied());
        ok(!c.preflight(request, pop)
                && c.view().reason() == Gt8MasterController.Reason.POP_CONFLICT, "POP");

        c = c(STOCK, Gt8MasterController.Marker.CLEAN);
        request = c.requestEnable();
        Gt8MasterController.Snapshot xpan = withFlags(base,
                new Gt8MasterController.Flags("off", "on", "off"), base.applied());
        ok(!c.preflight(request, xpan)
                && c.view().reason() == Gt8MasterController.Reason.XPAN_CONFLICT, "XPAN");

        c = c(STOCK, Gt8MasterController.Marker.CLEAN);
        request = c.requestEnable();
        ok(!c.preflight(request, snap("wrong", "off", 1))
                && c.view().reason() == Gt8MasterController.Reason.CONFIG, "config");
    }

    private static void s03NoSessionAndStaleReceipt() {
        Gt8MasterController c = c(STOCK, Gt8MasterController.Marker.CLEAN);
        Gt8MasterController.Snapshot s = snap("stock", "off", 1);
        UUID request = c.requestEnable();
        ok(c.preflight(request, s), "ready");
        Gt8MasterController.Receipt noSession = ack(request, UUID.randomUUID(), 1,
                Gt8MasterController.Op.ENABLE, 0, true, "wm.m0", "master", true, false);
        ok(!c.receive(noSession, s), "receipt cannot create session");
        same(c.view().state(), Gt8MasterController.State.READY, "no-session state");

        UUID session = c.opened(request, 1, s);
        Gt8MasterController.Receipt oldGeneration = ack(request, session, 0,
                Gt8MasterController.Op.ENABLE, 0, true, "wm.m0", "master", true, false);
        ok(!c.receive(oldGeneration, s), "old generation");
        same(c.view().state(), Gt8MasterController.State.READY, "stale state");
    }

    private static void s04EnableRouteAndOutput() {
        Gt8MasterController c = c(STOCK, Gt8MasterController.Marker.CLEAN);
        Gt8MasterController.Snapshot s = snap("stock", "off", 1);
        UUID request = c.requestEnable();
        ok(c.preflight(request, s), "preflight");
        UUID session = c.opened(request, 1, s);
        now = 10;
        ok(c.receive(ack(request, session, 1, Gt8MasterController.Op.ENABLE, 10,
                true, "wm.m0", "master", true, false), s), "active");
        same(c.view().state(), Gt8MasterController.State.ACTIVE, "active state");
        UUID oldSession = session;
        c.ended(oldSession);
        same(c.view().state(), Gt8MasterController.State.READY, "ended session returns to ready");
        ok(c.view().marker() == Gt8MasterController.Marker.NEEDS_EXIT,
                "ended session retains exit debt");

        c = c(STOCK, Gt8MasterController.Marker.CLEAN);
        request = c.requestEnable();
        c.preflight(request, s);
        session = c.opened(request, 2, s);
        now = 10;
        ok(!c.receive(ack(request, session, 1, Gt8MasterController.Op.ENABLE, 10,
                true, "wm.m0", "professional", true, false), s), "wrong route");
        same(c.view().reason(), Gt8MasterController.Reason.BAD_ROUTE, "route reason");

        c = c(STOCK, Gt8MasterController.Marker.CLEAN);
        request = c.requestEnable();
        c.preflight(request, s);
        session = c.opened(request, 3, s);
        now = 10;
        ok(!c.receive(ack(request, session, 1, Gt8MasterController.Op.ENABLE, 10,
                true, "wm.m0", "master", false, false), s), "incomplete JPG");
        same(c.view().reason(), Gt8MasterController.Reason.BAD_JPG, "JPG reason");
    }

    private static void s05SessionTimeAndGeneration() {
        Gt8MasterController c = c(STOCK, Gt8MasterController.Marker.CLEAN);
        Gt8MasterController.Snapshot s = snap("stock", "off", 1);
        UUID request = c.requestEnable();
        c.preflight(request, s);
        now = 100;
        UUID session = c.opened(request, 1, s);
        now = 110;
        ok(!c.receive(ack(request, session, 1, Gt8MasterController.Op.ENABLE, 99,
                true, "wm.m0", "master", true, false), s), "before session");
        same(c.view().state(), Gt8MasterController.State.READY, "before-session state");
        ok(c.receive(ack(request, session, 1, Gt8MasterController.Op.ENABLE, 100,
                true, "wm.m0", "master", true, false), s), "at session start");

        c = c(STOCK, Gt8MasterController.Marker.CLEAN);
        request = c.requestEnable();
        c.preflight(request, s);
        session = c.opened(request, 2, s);
        now = 10;
        Gt8MasterController.Snapshot changed = snap("stock", "off", 2);
        ok(!c.receive(ack(request, session, 1, Gt8MasterController.Op.ENABLE, 10,
                true, "wm.m0", "master", true, false), changed), "live generation changed");
        same(c.view().reason(), Gt8MasterController.Reason.CHANGED, "changed reason");

        c = c(STOCK, Gt8MasterController.Marker.CLEAN);
        request = c.requestEnable();
        Gt8MasterController.Snapshot newer = snap("stock", "off", 2);
        ok(!c.observe(newer), "pending observation is not active");
        ok(!c.preflight(request, s), "older preflight must not win");
        same(c.view().reason(), Gt8MasterController.Reason.CHANGED,
                "generation rollback reason");
    }

    private static void s06CloseAndExternalConflict() {
        Gt8MasterController.Snapshot s = snap("stock", "off", 1);
        Gt8MasterController c = c(STOCK, Gt8MasterController.Marker.CLEAN);
        UUID request = c.requestEnable();
        c.preflight(request, s);
        UUID session = c.opened(request, 1, s);
        now = 10;
        ok(c.receive(ack(request, session, 1, Gt8MasterController.Op.ENABLE, 10,
                true, "wm.m0", "master", true, false), s), "on");
        Gt8MasterController.Snapshot pop = withFlags(s,
                new Gt8MasterController.Flags("on", "off", "off"),
                new Gt8MasterController.Flags("on", "off", "off"));
        ok(!c.observe(pop), "external conflict");
        same(c.view().reason(), Gt8MasterController.Reason.POP_CONFLICT, "conflict reason");

        c = c(STOCK, Gt8MasterController.Marker.CLEAN);
        request = c.requestEnable();
        c.preflight(request, s);
        session = c.opened(request, 2, s);
        now = 10;
        ok(c.receive(ack(request, session, 1, Gt8MasterController.Op.ENABLE, 10,
                true, "wm.m0", "master", true, false), s), "on2");
        UUID close = c.requestClose();
        ok(close != null && c.view().operation() == Gt8MasterController.Op.CLOSE,
                "close requested");
        UUID closeSession = c.opened(close, 3, s);
        now = 20;
        ok(c.receive(ack(close, closeSession, 1, Gt8MasterController.Op.CLOSE, 20,
                true, "wm.j1", "professional", true, true), s), "close");
        same(c.view().state(), Gt8MasterController.State.OFF, "off");
        ok(c.view().canStartPopOrXpan(), "safe to consider other switch");
    }

    private static void s07TimeoutRetryAndRestart() {
        Gt8MasterController.Snapshot s = snap("stock", "off", 1);
        Gt8MasterController c = c(STOCK, Gt8MasterController.Marker.CLEAN);
        UUID request = c.requestEnable();
        now = 1000;
        ok(!c.preflight(request, s), "enable timeout");
        same(c.view().reason(), Gt8MasterController.Reason.TIMEOUT, "timeout reason");

        c = c(STOCK, Gt8MasterController.Marker.CLEAN);
        request = c.requestEnable();
        c.preflight(request, s);
        UUID session = c.opened(request, 1, s);
        now = 10;
        ok(c.receive(ack(request, session, 1, Gt8MasterController.Op.ENABLE, 10,
                true, "wm.m0", "master", true, false), s), "active before close");
        UUID close = c.requestClose();
        now = 1010;
        same(c.view().reason(), Gt8MasterController.Reason.TIMEOUT, "close timeout");
        ok(c.view().marker() == Gt8MasterController.Marker.NEEDS_EXIT
                && !c.view().canStartPopOrXpan(), "close timeout keeps debt");
        close = c.requestClose();
        ok(close != null, "close retry");
        UUID closeSession = c.opened(close, 2, s);
        now = 1020;
        ok(c.receive(ack(close, closeSession, 1, Gt8MasterController.Op.CLOSE, 1020,
                true, "wm.j1", "professional", true, true), s), "close retry succeeds");

        Gt8MasterController old = c(STOCK, Gt8MasterController.Marker.CLEAN);
        UUID oldRequest = old.requestEnable();
        old.preflight(oldRequest, s);
        UUID oldSession = old.opened(oldRequest, 1, s);
        Gt8MasterController fresh = c(STOCK, Gt8MasterController.Marker.CLEAN);
        UUID freshRequest = fresh.requestEnable();
        fresh.preflight(freshRequest, s);
        UUID freshSession = fresh.opened(freshRequest, 1, s);
        now = 10;
        ok(!fresh.receive(ack(oldRequest, freshSession, 1, Gt8MasterController.Op.ENABLE,
                10, true, "wm.m0", "master", true, false), s), "cross-owner request");
        ok(!fresh.receive(ack(freshRequest, oldSession, 1, Gt8MasterController.Op.ENABLE,
                10, true, "wm.m0", "master", true, false), s), "cross-session receipt");
    }

    private static void s08HpAndCameraFailure() {
        Gt8MasterController c = c(HP, Gt8MasterController.Marker.CLEAN);
        Gt8MasterController.Snapshot s = snap("hp", "on", 1);
        UUID request = c.requestEnable();
        ok(c.preflight(request, s), "HP preflight");
        UUID session = c.opened(request, 1, s);
        now = 10;
        ok(c.receive(ack(request, session, 1, Gt8MasterController.Op.ENABLE, 10,
                true, "wm.m0", "professionalFull", true, false), s), "HP route");

        c = c(STOCK, Gt8MasterController.Marker.CLEAN);
        s = snap("stock", "off", 1);
        request = c.requestEnable();
        c.preflight(request, s);
        session = c.opened(request, 2, s);
        now = 10;
        ok(!c.receive(ack(request, session, 1, Gt8MasterController.Op.ENABLE, 10,
                false, "wm.m0", "master", true, false), s), "camera failure");
        same(c.view().reason(), Gt8MasterController.Reason.CAMERA_FAILED, "camera reason");
    }

    public static void main(String[] args) {
        s01LegacyAndDirtyStart();
        s02BlockedInputs();
        s03NoSessionAndStaleReceipt();
        s04EnableRouteAndOutput();
        s05SessionTimeAndGeneration();
        s06CloseAndExternalConflict();
        s07TimeoutRetryAndRestart();
        s08HpAndCameraFailure();
        System.out.println("PASS 8 Java scenarios");
    }
}
