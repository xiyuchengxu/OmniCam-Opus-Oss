package local.jiege.hook.master;

import java.util.List;
import java.util.UUID;
import local.jiege.hook.master.Gt8MasterCapture.Flight;
import local.jiege.settings.ModuleSettings;

/** R9: Master JPG MAX pure decisions. No Android class is instantiated. */
public final class Gt8MasterR9Test {
    private Gt8MasterR9Test() {}

    private static void check(boolean value, String description) {
        if (!value) throw new AssertionError(description);
    }

    private static final String FULL = "surface_key_capture_full_size";
    private static final String PICTURE = "surface_key_picture";
    private static final String STAGE = "before_take_picture";

    private static Boolean decide(String unit, String stage, String raw, boolean full, String usage, int format, int ft) {
        return Gt8JpgMax.decideTargetSurface(unit, stage, raw, full, usage, format, ft, 37);
    }

    public static void main(String[] args) {
        check(!ModuleSettings.defaultValue(ModuleSettings.GT8_MASTER_JPG_MAX), "MAX must be opt-in");
        check(!ModuleSettings.defaultValue(ModuleSettings.GT8_MASTER_RAW_COMPAT), "RAW stays opt-in");
        check(!ModuleSettings.GT8_MASTER_JPG_MAX.equals(ModuleSettings.GT8_MASTER_RAW_COMPAT), "separate consent");

        for (int mask = 0; mask < 8; mask++) {
            boolean on = (mask & 1) != 0;
            boolean gate = (mask & 2) != 0;
            boolean entered = (mask & 4) != 0;
            check(Gt8JpgMax.allow(on, gate, true, entered) == (on && gate), "menu before onStart");
            check(!Gt8JpgMax.allow(on, gate, false, entered), "other mode");
            check(Gt8JpgMax.allow(on, gate, null, entered) == (mask == 7), "popup after onStart");
        }

        // The in-memory use case has the exact surfaces of GT8 Pro's working xpan_case.
        String[][] expected = {{"preview", "var_camera"}, {"capture_raw10_fullsize", "var_camera"},
                {"raw_output", "var_camera"}, {"capture_raw10_dol", "var_camera"}};
        check(Gt8JpgMax.HQRAW_USECASE.length == 4, "four surfaces");
        for (int i = 0; i < expected.length; i++) {
            check(Gt8JpgMax.HQRAW_USECASE[i][0].equals(expected[i][0])
                    && Gt8JpgMax.HQRAW_USECASE[i][1].equals(expected[i][1]), "surface " + i);
        }
        check(List.of(Gt8JpgMax.MASTER_HQRAW_ALGOS).containsAll(
                List.of("aps_algo_hybridraw", "aps_algo_oplus_segment", "aps_algo_hdr_transform")), "algos");

        for (String unit : List.of("rear_main", "rear_wide", "rear_tele", "rear_ultra_tele")) {
            check(Gt8JpgMax.physicalUnit(unit), unit);
            for (int ft : new int[] {60, 64, 94}) {
                check(Boolean.TRUE.equals(decide(unit, STAGE, "jpg_max", true, FULL, 37, ft)), "full " + unit + ft);
                check(Boolean.FALSE.equals(decide(unit, STAGE, "jpg_max", true, PICTURE, 37, ft)), "no pic37 " + ft);
                check(Boolean.FALSE.equals(decide(unit, STAGE, "jpg_max", true, PICTURE, 32, ft)), "no pic32 " + ft);
                check(decide(unit, STAGE, "jpg_max", true, "surface_key_picture_dol", 37, ft) == null, "dol stock");
            }
            for (int ft : new int[] {51, 59, 63, 0}) {
                check(Boolean.FALSE.equals(decide(unit, STAGE, "jpg_max", true, FULL, 37, ft)), "binning no full " + ft);
                check(decide(unit, STAGE, "jpg_max", true, PICTURE, 32, ft) == null, "binning picture stock " + ft);
            }
        }
        for (String unit : List.of("rear_sat", "front_main", "rear_macro", "", "rear")) {
            check(!Gt8JpgMax.physicalUnit(unit), "not physical " + unit);
            check(decide(unit, STAGE, "jpg_max", true, FULL, 37, 60) == null, "stock owns " + unit);
        }
        check(decide("rear_main", "start_preview", "jpg_max", true, FULL, 37, 60) == null, "preview untouched");
        check(decide("rear_main", STAGE, "none", true, FULL, 37, 60) == null, "JPG untouched");
        check(decide("rear_main", STAGE, "super_raw", true, FULL, 37, 60) == null, "RAW untouched");
        check(decide("rear_main", STAGE, "jpg_max", false, FULL, 37, 60) == null, "no full size untouched");
        check(decide("rear_main", STAGE, null, true, FULL, 37, 60) == null, "unknown raw untouched");
        check(decide("rear_main", STAGE, "jpg_max", true, null, 37, 60) == null, "unknown usage untouched");
        check(decide("rear_main", STAGE, "jpg_max", true, FULL, 35, 60) == null, "non-RAW stays stock");
        check(Boolean.TRUE.equals(Gt8JpgMax.decideTargetSurface("rear_main", STAGE, "jpg_max", true, FULL, 99, 60, 99)),
                "format that equals the request");
        check(Gt8JpgMax.fullQbc(60) && Gt8JpgMax.fullQbc(64) && Gt8JpgMax.fullQbc(94)
                && !Gt8JpgMax.fullQbc(63) && !Gt8JpgMax.fullQbc(51), "full qbc");

        // Format selection. JPG MAX only survives with its own opt-in and never reuses RAW consent.
        check("none".equals(Gt8MasterCapture.request("jpg_max", true)), "R8 default");
        check("none".equals(Gt8MasterCapture.request("jpg_max", true, false)), "no MAX opt-in");
        check("jpg_max".equals(Gt8MasterCapture.request("jpg_max", false, true)), "MAX opt-in alone");
        check("raw".equals(Gt8MasterCapture.request("raw", false, true)), "MAX does not consent to RAW");
        check("super_raw".equals(Gt8MasterCapture.request("raw", true, false)), "RAW opt-in");
        for (String s : List.of("none", "hq_raw", "super_raw", "unknown")) {
            check(s.equals(Gt8MasterCapture.request(s, true, true)), "preserve " + s);
        }

        UUID id = UUID.randomUUID();
        long t = 100_000;
        Flight flight = new Flight();
        // MAX is blocked without its opt-in even if everything else is right.
        check(Gt8MasterCapture.check(true, "jpg_max", "jpg_max", true, false, true, "master", id, flight, t) != null,
                "no MAX opt-in");
        // Transition: the stock preview has not caught up yet.
        check(Gt8MasterCapture.check(true, "jpg_max", "none", false, true, true, "master", id, flight, t) != null,
                "preview still JPG");
        check(Gt8MasterCapture.check(false, "jpg_max", "jpg_max", false, true, true, "master", id, flight, t) != null,
                "Qc not yet true");
        check(Gt8MasterCapture.check(true, "none", "jpg_max", false, true, true, "master", id, flight, t) != null,
                "stale full-size with JPG selected");
        // Not entered or no session.
        check(Gt8MasterCapture.check(true, "jpg_max", "jpg_max", false, true, false, "master", id, flight, t) != null,
                "not entered");
        check(Gt8MasterCapture.check(true, "jpg_max", "jpg_max", false, true, true, "master", null, flight, t) != null,
                "no session");
        check(Gt8MasterCapture.check(true, "jpg_max", "jpg_max", false, true, true, "common", id, flight, t) != null,
                "foreign route");
        // Fully switched MAX preview opens the shutter, with master, professional or an unknown (mixed) route.
        for (String route : new String[] {"master", "professional", null}) {
            check(Gt8MasterCapture.check(true, "jpg_max", "jpg_max", false, true, true, route, id, flight, t) == null,
                    "MAX allowed " + route);
        }
        check(!flight.waiting(), "JPG MAX never queues the RAW flight");
        // Plain JPG is unaffected by the new parameter.
        check(Gt8MasterCapture.check(false, "none", "none", false, true, true, "master", id, flight, t) == null, "JPG");
        System.out.println("PASS Master JPG MAX R9 decisions, opt-in separation and shutter gate");
    }
}
