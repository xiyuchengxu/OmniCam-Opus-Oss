package local.jiege.hook.master;

import java.util.UUID;
import local.jiege.hook.master.Gt8MasterCapture.Flight;

/**
 * R12: verifies strict single-frame optical RAW recognition ({@link Gt8MasterCapture#isMasterSingleRaw})
 * so multi-frame RAW MAX ({@code super_raw}), JPG MAX, bursts, and non-Master modes stay on their
 * native paths, plus {@link Flight#abort} recovery so an aborted RAW never locks subsequent RAW MAX.
 */
public final class Gt8MasterR12Test {
    private Gt8MasterR12Test() {}

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    public static void main(String[] args) {
        // 1. Strict single-frame Master RAW predicate.
        check(Gt8MasterCapture.isMasterSingleRaw("raw", "professional", 1, false, false, 1, true),
                "Master single-frame RAW on professional route is claimed");
        check(Gt8MasterCapture.isMasterSingleRaw("raw", "master", 1, false, false, 1, true),
                "Master single-frame RAW on master route is claimed");
        check(Gt8MasterCapture.isMasterSingleRaw("raw", "professional_mode", 1, false, false, 1, true),
                "Master single-frame RAW on professional_mode route is claimed");
        check(!Gt8MasterCapture.isMasterSingleRaw("raw", "professional", 1, false, false, 1, false),
                "Stock Pro mode (masterEntered=false) is never intercepted");
        check(!Gt8MasterCapture.isMasterSingleRaw("super_raw", "professional", 1, false, true, 4, true),
                "Multi-frame RAW MAX (super_raw) stays on native APS path");
        check(!Gt8MasterCapture.isMasterSingleRaw("raw", "professional", 1, false, true, 1, true),
                "superRaw=true flag stays on native APS path");
        check(!Gt8MasterCapture.isMasterSingleRaw("raw", "professional", 4, false, false, 4, true),
                "Multi-frame requestNum/mergeNum > 1 stays on native APS path");
        check(!Gt8MasterCapture.isMasterSingleRaw("raw", "professional", 1, true, false, 1, true),
                "Burst shot is never intercepted");
        check(!Gt8MasterCapture.isMasterSingleRaw("jpg_max", "master", 1, false, false, 1, true),
                "JPG MAX is never intercepted");
        check(!Gt8MasterCapture.isMasterSingleRaw("raw", "common", 1, false, false, 1, true),
                "Foreign captureMode is rejected fail-closed");

        // 2. Flight.abort(session) releases pending slot only for the matching session so RAW MAX works next.
        Flight flight = new Flight();
        UUID s1 = UUID.randomUUID();
        UUID s2 = UUID.randomUUID();
        check(flight.begin(s1, 100_000L, false), "arm single-frame RAW");
        check(flight.waiting(), "flight waiting");
        flight.abort(s2);
        check(flight.waiting(), "mismatched session abort does not clear active flight");
        flight.abort(s1);
        check(!flight.waiting(), "matching session abort clears flight cleanly");
        check(flight.begin(s1, 101_000L, true), "subsequent RAW MAX arms immediately after abort");
        check(flight.complete(s1, "professional", "image/x-adobe-dng", 101_050L, 101_100L, 4096, 3072),
                "subsequent RAW MAX completes normally");
        check(flight.lastMultiFrame(), "completed shot recorded as multi-frame RAW MAX");

        // 3. Trap #3 Storage.updateImage (CameraPicture.o0) single-use identity gate.
        Gt8MasterCapture.registerSingleRawIdentity(9001L, 50_000L);
        check(!Gt8MasterCapture.shouldEnableAppRawWrite(9002L, true, "raw", 25_000_000, false, 50_100L),
                "unregistered RAW MAX / foreign identity never sets o0");
        check(!Gt8MasterCapture.shouldEnableAppRawWrite(9001L, true, "jpeg", 2_000_000, false, 50_100L),
                "JPEG format never consumes single-frame RAW identity");
        check(Gt8MasterCapture.shouldEnableAppRawWrite(9001L, true, "raw", 25_000_000, false, 50_100L),
                "registered single-frame RAW enables Oplus writeDataByUri once");
        check(!Gt8MasterCapture.shouldEnableAppRawWrite(9001L, true, "raw", 25_000_000, false, 50_200L),
                "single-frame RAW identity is consumed once and cannot fire twice");

        Gt8MasterCapture.registerSingleRawIdentity(9003L, 50_000L);
        Gt8MasterCapture.removeSingleRawIdentity(9003L);
        check(!Gt8MasterCapture.shouldEnableAppRawWrite(9003L, true, "raw", 25_000_000, false, 50_100L),
                "removed identity on delivery failure stays disabled");

        // 4. Verified single-frame RAW Storage unlock clears Flight even if CameraPicture.o is null.
        check(flight.begin(s1, 102_000L, false), "arm consecutive single-frame RAW");
        check(!flight.complete(s1, null, "raw", 0L, 102_200L, 4096, 3072),
                "null mode would fail generic complete()");
        check(flight.completeVerifiedSingleRaw(s1), "verified Storage hook unlocks Flight directly");
        check(!flight.waiting() && !flight.lastMultiFrame(),
                "Flight unlocked and marked single-frame after verified single-RAW write");
        check(flight.begin(s1, 103_000L, true), "subsequent RAW MAX arms immediately");

        System.out.println("PASS Master R12 single-frame optical RAW DNG predicate, Storage gate & Flight abort");
    }
}
