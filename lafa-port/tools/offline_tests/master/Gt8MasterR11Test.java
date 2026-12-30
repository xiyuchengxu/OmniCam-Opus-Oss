package local.jiege.hook.master;

import java.util.UUID;
import local.jiege.hook.master.Gt8MasterCapture.Flight;
import local.jiege.master.MasterM1State.SessionTracker;

/**
 * R11: verifies cold-start JPG MAX menu retention ({@link Gt8JpgMax#allowR11}) and distinct
 * single-frame optical {@code RAW} vs multi-frame computational {@code RAW MAX} ({@code hq_raw} ->
 * {@code super_raw}) routing, shutter checks, and {@code image/x-adobe-dng} storage receipts.
 */
public final class Gt8MasterR11Test {
    private Gt8MasterR11Test() {}

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    public static void main(String[] args) {
        // 1. Issue 1: Cold-start BaseMode.vj() (CommonCapMode) retains jpg_max in shared container
        // when setting + Master gate are active, while non-Master pa.s0.B() callers stay blocked.
        check(Gt8JpgMax.allowR11(true, true, null, false, true),
                "cold-start BaseMode.vj() retains jpg_max when setting and gate are active");
        check(!Gt8JpgMax.allowR11(false, true, null, false, true),
                "cold-start BaseMode.vj() hides jpg_max when setting is off");
        check(!Gt8JpgMax.allowR11(true, false, null, false, true),
                "cold-start BaseMode.vj() hides jpg_max when Master gate is off");
        check(!Gt8JpgMax.allowR11(true, true, Boolean.FALSE, false, false),
                "non-Master mode caller stays blocked outside BaseMode.vj()");
        check(Gt8JpgMax.allowR11(true, true, Boolean.TRUE, false, false),
                "Master wm.m0.Rj() allows jpg_max");

        // 2. Issue 3: Distinct single-frame RAW ("raw") vs multi-frame RAW MAX ("hq_raw" -> "super_raw").
        check("raw".equals(Gt8MasterCapture.requestR11("raw", true, true)),
                "single-frame RAW stays optical raw in R11");
        check("raw".equals(Gt8MasterCapture.requestR11("raw", true, false)),
                "single-frame RAW unaffected by JPG MAX toggle");
        check("super_raw".equals(Gt8MasterCapture.requestR11("hq_raw", true, false)),
                "RAW MAX (hq_raw) routes to multi-frame super_raw when RAW compat is enabled");
        check("none".equals(Gt8MasterCapture.requestR11("hq_raw", false, true)),
                "RAW MAX fails closed to none when RAW compat is disabled");
        check("jpg_max".equals(Gt8MasterCapture.requestR11("jpg_max", false, true)),
                "JPG MAX stays jpg_max when MAX opt-in is active");
        check("none".equals(Gt8MasterCapture.requestR11("jpg_max", true, false)),
                "JPG MAX fails closed to none when MAX opt-in is off");

        // 3. Shutter validation & X-ADOBEDNG storage receipts distinguish RAW vs RAW MAX.
        SessionTracker tracker = new SessionTracker();
        tracker.onFactory("professional", "wm.m0");
        tracker.onEntered("professional", "wm.m0");
        tracker.onApsRoute("professional_mode", 2, "professional");
        UUID session = tracker.session();
        check(session != null, "active master session");

        Flight flight = new Flight();
        long now = 500_000L;

        // Single-frame optical RAW shot -> X-ADOBEDNG receipt reports single-frame optical RAW.
        check("取景未确认单帧 RAW，请等取景恢复".equals(
                Gt8MasterCapture.checkR11(false, "raw", "none", true, true, true,
                        tracker.currentApsRoute(), session, flight, now)),
                "single-frame RAW waits for raw preview");
        check(Gt8MasterCapture.checkR11(false, "raw", "raw", true, true, true,
                tracker.currentApsRoute(), session, flight, now) == null,
                "single-frame RAW shutter allowed when preview=raw");
        check("已请求单帧光学 RAW (DNG)".equals(Gt8MasterCapture.requestReceiptR11("raw")),
                "single-frame RAW request receipt");
        check(flight.waiting(), "single-frame RAW flight armed");
        check(flight.complete(session, "professional", "image/x-adobe-dng", now + 40, now + 90, 4096, 3072),
                "single-frame RAW completes on X-ADOBEDNG MIME");
        check(!flight.lastMultiFrame(), "single-frame RAW marked multiFrame=false");
        check("收到单帧光学 RAW (DNG) 存储回调 4096×3072（未验证文件）".equals(
                Gt8MasterCapture.storageReceiptR11(flight.lastMultiFrame(), 4096, 3072)),
                "single-frame RAW storage receipt");

        // Multi-frame RAW MAX shot -> X-ADOBEDNG receipt reports multi-frame Super-RAW MAX.
        check("取景未确认超清 RAW MAX，请等取景恢复".equals(
                Gt8MasterCapture.checkR11(false, "super_raw", "raw", true, true, true,
                        tracker.currentApsRoute(), session, flight, now + 200)),
                "RAW MAX rejects stale single-frame preview");
        check(Gt8MasterCapture.checkR11(false, "super_raw", "super_raw", true, true, true,
                tracker.currentApsRoute(), session, flight, now + 250) == null,
                "RAW MAX shutter allowed when preview=super_raw");
        check("已请求多帧超清 RAW MAX (DNG)".equals(Gt8MasterCapture.requestReceiptR11("hq_raw")),
                "RAW MAX hq_raw request receipt");
        check("已请求多帧超清 RAW MAX (DNG)".equals(Gt8MasterCapture.requestReceiptR11("super_raw")),
                "RAW MAX super_raw request receipt");
        check(flight.complete(session, "professional", "image/x-adobe-dng", now + 300, now + 360, 4096, 3072),
                "RAW MAX completes on X-ADOBEDNG MIME");
        check(flight.lastMultiFrame(), "RAW MAX marked multiFrame=true");
        check("收到多帧超清 RAW MAX (DNG) 存储回调 4096×3072（未验证文件）".equals(
                Gt8MasterCapture.storageReceiptR11(flight.lastMultiFrame(), 4096, 3072)),
                "RAW MAX storage receipt");

        System.out.println("PASS Master R11 cold-start JPG MAX menu & RAW vs RAW MAX separation");
    }
}
