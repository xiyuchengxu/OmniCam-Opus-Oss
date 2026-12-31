package local.jiege.hook.master;

import java.util.List;
import java.util.LinkedHashSet;
import java.util.Set;

public final class Gt8MasterLiveTest {
    private Gt8MasterLiveTest() {}

    private static void check(boolean pass, String label) {
        if (!pass) throw new AssertionError(label);
    }

    public static void main(String[] args) {
        String key = "pref_live_photo_key";
        check(Gt8MasterLive.staleIcon(true, false, key, 10, 9, 10), "Master retained the High Pixel menu");
        check(Gt8MasterLive.staleIcon(false, true, key, 9, 9, 10), "restore High Pixel after Master");
        check(!Gt8MasterLive.staleIcon(false, true, key, 10, 9, 10), "keep High Pixel icons");
        check(!Gt8MasterLive.staleIcon(true, false, key, 9, 9, 10), "ordinary icon already set");
        check(!Gt8MasterLive.staleIcon(true, true, key, 10, 9, 10), "ignore transition");
        check(!Gt8MasterLive.staleIcon(false, false, key, 10, 9, 10), "other mode");
        check(!Gt8MasterLive.staleIcon(true, false, key, 0, 9, 0), "missing resource");
        check(!Gt8MasterLive.staleIcon(false, true, key, 8, 9, 10), "unrelated icons");
        check(!Gt8MasterLive.staleIcon(true, false, "pref_flash_mode_key", 10, 9, 10), "other option");
        String live = Gt8MasterLive.LIVE;
        Set<String> original = new LinkedHashSet<>(List.of("raw", "filter", "capture_params"));
        Set<String> source = Set.of("stock_photo_only", live);
        Set<?> result = Gt8MasterLive.supplement(original, source);
        check(List.copyOf(result).equals(List.of("raw", "filter", "capture_params", live)), "feature order");
        check(original.size() == 3 && !original.contains(live) && source.size() == 2, "no mutation");
        check(Gt8MasterLive.supplement(result, source) == result, "no duplicate");
        check(Gt8MasterLive.supplement(original, Set.of("unsupported")) == original, "missing native feature");
        check(Gt8MasterLive.supplement(original, null) == original, "no config");
        check(Gt8MasterLive.supplement(null, source) == null, "missing target");
        for (int mask = 0; mask < 4; mask++) {
            boolean active = (mask & 1) != 0;
            boolean present = (mask & 2) != 0;
            check(Gt8MasterLive.showSwitch(present, active) == (mask == 3), "menu needs Master and peer");
            for (String mode : new String[]{"professional", "common", "highPixel", "xpan", null}) {
                for (int n : new int[]{-1, 0, 1, 2}) {
                    boolean ok = n == 0 || (n > 0 && mask == 3 && "professional".equals(mode));
                    check(Gt8MasterLive.recordingEvent(n, active, present, mode) == ok, "scoped live recording");
                }
            }
        }
        for (String chosen : new String[]{null, "none", "jpg_max", "raw", "hq_raw", "super_raw", "unknown"}) {
            for (String preview : new String[]{null, "none", "jpg_max", "raw", "hq_raw", "super_raw", "unknown"}) {
                boolean jpg = Gt8MasterLive.plain(chosen, preview, true);
                check(jpg == ("none".equals(chosen) && "none".equals(preview)), "live needs preview");
                check(Gt8MasterLive.plain(chosen, preview, false)
                        == ("none".equals(chosen) && (preview == null || "none".equals(preview))),
                        "selection / preview mismatch");
                for (int mask = 0; mask < 4; mask++) {
                    boolean opt = (mask & 1) != 0;
                    boolean entered = (mask & 2) != 0;
                    check(Gt8MasterLive.allowShot(opt, entered, jpg, false), "normal mode unchanged");
                    check(!Gt8MasterLive.allowShot(opt, entered, jpg, null), "unreadable live state");
                    check(Gt8MasterLive.allowShot(opt, entered, jpg, true) == (mask == 3 && jpg),
                            "live only on opted-in Master JPG");
                }
            }
        }
        System.out.println("PASS Master live switch, 80 recorder events and 196 format/gate combinations");
    }
}
