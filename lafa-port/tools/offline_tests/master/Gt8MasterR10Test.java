package local.jiege.hook.master;

import java.util.UUID;
import local.jiege.hook.master.Gt8MasterCapture.Flight;
import local.jiege.master.MasterM1State.SessionTracker;

/**
 * R10: verifies RAW shutter routing across multi-camera ID queries (logical 0 / physical 2 / tele 3)
 * and format transitions (JPG -> JPG MAX -> RAW -> JPG), while preserving mixed-route telemetry
 * nulling in {@link SessionTracker#apsRoute()}.
 */
public final class Gt8MasterR10Test {
    private Gt8MasterR10Test() {}

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    public static void main(String[] args) {
        SessionTracker tracker = new SessionTracker();
        tracker.onFactory("professional", "wm.m0");
        tracker.onEntered("professional", "wm.m0");
        UUID session = tracker.session();
        check(session != null, "active master session");

        // 1. Multi-camera queries on startup or lens switch (0 -> 2 -> 3) set mixedRoute=true,
        // so apsRoute() is null for C0/M1 telemetry, while currentApsRoute() stays "professional".
        tracker.onApsRoute("professional_mode", 0, "professional");
        check("professional".equals(tracker.apsRoute()), "single cam apsRoute");
        check("professional".equals(tracker.currentApsRoute()), "single cam currentApsRoute");

        tracker.onApsRoute("professional_mode", 2, "professional");
        tracker.onApsRoute("professional_mode", 3, "professional");
        check(tracker.apsRoute() == null && tracker.cameraId() == -1, "mixedRoute telemetry preserved");
        check("professional".equals(tracker.currentApsRoute()), "multi-lens keeps current professional route");

        Flight flight = new Flight();
        long now = 200_000L;
        // RAW shutter succeeds after multi-lens queries!
        check(Gt8MasterCapture.check(false, "raw", "super_raw", true, true, true,
                tracker.currentApsRoute(), session, flight, now) == null,
                "RAW allowed after multi-camera professional queries");
        check(flight.waiting(), "RAW flight armed");
        check(flight.complete(session, "professional", "dng", now + 50, now + 120, 4096, 3072),
                "RAW DNG storage receipt completes flight");
        check(!flight.waiting(), "RAW flight cleared");

        // 2. Switch to JPG MAX -> route becomes "master", then switch to RAW -> onMaxRouteCleared()
        // restores underlying "professional" route immediately even before next getApsModeName call.
        tracker.onApsRoute("professional_mode", 2, "master");
        check(tracker.apsRoute() == null, "mixedRoute stays latched");
        check("master".equals(tracker.currentApsRoute()), "current route reflects JPG MAX master");
        check(Gt8MasterCapture.check(true, "jpg_max", "jpg_max", true, true, true,
                tracker.currentApsRoute(), session, flight, now + 300) == null,
                "JPG MAX shutter allowed on master route");

        tracker.onMaxRouteCleared();
        check("professional".equals(tracker.currentApsRoute()),
                "disarming JPG MAX restores underlying professional route");
        check(Gt8MasterCapture.check(false, "raw", "super_raw", true, true, true,
                tracker.currentApsRoute(), session, flight, now + 500) == null,
                "RAW shutter allowed immediately after JPG MAX -> RAW switch");
        check(flight.complete(session, "professional", "dng", now + 550, now + 600, 4096, 3072),
                "second RAW shot completes cleanly");

        // 3. Foreign / unsafe routes ("professionalFull") are NEVER rewritten by onMaxRouteCleared()
        // and MUST still block RAW fail-closed.
        tracker.onApsRoute("professional_mode", 2, "professionalFull");
        tracker.onMaxRouteCleared();
        check("professionalFull".equals(tracker.currentApsRoute()),
                "professionalFull is never rewritten");
        check("未确认专业模式处理路径，请切回 JPG".equals(
                Gt8MasterCapture.check(false, "raw", "super_raw", true, true, true,
                        tracker.currentApsRoute(), session, flight, now + 800)),
                "professionalFull blocks RAW fail-closed");

        // 4. Mode switch resets currentApsRoute() to null.
        tracker.onModeSwitch();
        check(tracker.currentApsRoute() == null && tracker.session() == null,
                "mode switch clears currentApsRoute and session");

        System.out.println("PASS Master R10 multi-lens RAW routing and JPG MAX <-> RAW transitions");
    }
}
