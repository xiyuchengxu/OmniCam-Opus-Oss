package local.jiege.hook.master;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class Gt8MasterR7Test {
    private Gt8MasterR7Test() {}

    private static void check(boolean value, String description) {
        if (!value) throw new AssertionError(description);
    }

    private static void nativeLooks() {
        List<String> app = new ArrayList<>(List.of("default", "existing", "positive_master.bin"));
        List<Integer> labels = new ArrayList<>(List.of(1, 2, 3));
        List<String> sdk = new ArrayList<>(app);
        List<String> names = new ArrayList<>(List.of("default", "existing", "R.string.camera_filter_oplus_nong_yu"));
        Map<String, Integer> ids = Map.of("Radiance.cube.rgb.bin", 22, "Emerald.cube.rgb.bin", 24,
                "kodak.cube.rgb.bin", 999, "portra400_master.bin", 89, "fuji_cc_master.bin", 97);
        check(Gt8MasterLooks.append(app, labels, sdk, List.of(), ids, x -> 7) == -1, "missing SDK names");
        check(Gt8MasterLooks.append(app, labels, app, names, ids, x -> 7) == -1, "aliased groups");
        check(Gt8MasterLooks.append(app, labels, List.of("default", "another", "positive_master.bin"),
                names, ids, x -> 7) == -1, "preserve different index mapping");
        try {
            Gt8MasterLooks.append(app, List.copyOf(labels), sdk, names, ids, x -> x.captureId());
            throw new AssertionError("read-only list");
        } catch (UnsupportedOperationException expected) {
            check(app.equals(sdk) && names.size() == 3 && labels.size() == 3, "both lists restored");
        }
        int matched = Gt8MasterLooks.append(app, labels, sdk, names, ids,
                x -> x.captureId() == 97 ? 0 : x.captureId() == 89 ? 2 : x.captureId());
        check(matched == 3 && app.equals(List.of("default", "existing", "positive_master.bin",
                "Radiance.cube.rgb.bin", "Emerald.cube.rgb.bin")), "dedup, unavailable assets and IDs");
        check(app.equals(sdk) && labels.equals(List.of(1, 2, 3, 22, 24)), "same indices in both groups");
        check(names.size() == 5 && names.get(4).equals("R.string.camera_filter_oplus_master_emerald_new"),
                "SDK label matches original resource");
        check(Gt8MasterLooks.append(app, labels, sdk, names, ids, x -> 0) == matched && app.size() == 5,
                "re-entry idempotent");
    }

    public static void main(String[] args) {
        nativeLooks();
        for (String unit : List.of("rear_main", "rear_wide", "rear_tele", "rear_ultra_tele")) {
            check(Gt8MasterFilters.physical("professional_mode", unit), unit);
            for (String mode : List.of("high_pixel_mode", "xpan_mode", "pop_mode", "common_mode")) {
                check(!Gt8MasterFilters.physical(mode, unit), mode);
            }
        }
        for (String unit : List.of("rear_sat", "rear_gr", "front_main", "rear_macro", "rear", "")) {
            check(!Gt8MasterFilters.physical("professional_mode", unit), unit);
        }
        String filter = Gt8MasterFilters.FILTER;
        Set<String> destination = Set.of("shutter", "zoom");
        Set<String> source = Set.of(filter, "unrelated");
        Set<?> result = Gt8MasterFilters.supplement(destination, source);
        check(result.equals(Set.of("shutter", "zoom", filter)), "only borrow filter");
        check(!destination.contains(filter) && source.size() == 2, "inputs preserved");
        check(Gt8MasterFilters.supplement(result, source) == result, "existing filter");
        check(Gt8MasterFilters.supplement(destination, null) == destination, "peer missing");
        check(Gt8MasterFilters.supplement(destination, Set.of("other")) == destination, "filter missing");
        check(Gt8MasterFilters.supplement(null, source) == null, "row missing");
        check(Gt8MasterFilters.supplement(Set.of(), source).isEmpty(), "unsupported entry");
        Set<?> unexpected = Set.of(1);
        check(Gt8MasterFilters.supplement(unexpected, source) == unexpected, "unknown camera schema");
        System.out.println("PASS Master filter list, native looks and rollback");
    }
}
