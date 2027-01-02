package local.jiege.hook.gr;

import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** JVM checks for 7.006.424's rear GR JPEG zoom and stream selection. */
public final class GrLensRangeTest {
    private static final String TELE = "rear_tele";
    private static final String STOCK = "gr_mode_case";
    private static final String HIGH = "gr_mode_hq_raw_case";

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static boolean previewRequest(Object owner) throws Exception {
        // Preview requests can carry the same zoom and camera as a stream build on another thread.
        FutureTask<Boolean> request = new FutureTask<>(() ->
                GrHigh.selectStream(owner, TELE, STOCK, "none", 1));
        Thread thread = new Thread(request, "GR preview request");
        thread.setDaemon(true);
        thread.start();
        return request.get(5, TimeUnit.SECONDS);
    }

    private static void checkStockStream(Object owner, String camera, String stockCase, String raw, int quality) {
        GrHigh.beginStream(owner);
        check(!GrHigh.selectStream(owner, camera, stockCase, raw, quality));
        // A later request cannot upgrade a stream already built with stock surfaces.
        check(!GrHigh.selectStream(owner, TELE, STOCK, "none", 1));
        GrHigh.endStream(false);
        check(!GrHigh.highStream(owner, TELE));
    }

    private static void checkGalleryReturn() throws Exception {
        Object owner = new Object();
        Object other = new Object();
        check(!GrHigh.selectStream(owner, TELE, STOCK, "none", 1));
        // Returning from the gallery reuses the same GRCapMode for a new stream.
        for (int quality : List.of(1, 2, 2)) {
            GrHigh.beginStream(owner);
            check(!GrHigh.highStream(owner, TELE));
            check(!GrHigh.selectStream(other, TELE, STOCK, "none", quality));
            check(!previewRequest(owner));
            check(GrHigh.selectStream(owner, TELE, STOCK, "none", quality));
            check(GrHigh.highStream(owner, TELE));
            check(GrHigh.selectStream(owner, TELE, HIGH, null, 0));
            GrHigh.endStream(false);
            check(GrHigh.highStream(owner, TELE));
            check(!GrHigh.highStream(other, TELE));
            check(!GrHigh.selectStream(owner, "rear_main", STOCK, "none", 1));
            check(GrHigh.selectStream(owner, TELE, STOCK, "hq_raw", 0));
            check(previewRequest(owner));
        }

        checkStockStream(owner, TELE, STOCK, "raw", 1);
        checkStockStream(owner, TELE, STOCK, "hq_raw", 2);
        checkStockStream(owner, TELE, HIGH, "none", 1);
        checkStockStream(owner, TELE, STOCK, "none", 0);
        checkStockStream(owner, TELE, STOCK, "none", 3);
        for (String camera : List.of("rear_main", "rear_wide", "rear_sat"))
            checkStockStream(owner, camera, STOCK, "none", 1);

        GrHigh.beginStream(owner);
        check(GrHigh.selectStream(owner, TELE, STOCK, "none", 2));
        GrHigh.endStream(true);
        check(!GrHigh.highStream(owner, TELE));
        check(!previewRequest(owner));
        GrHigh.beginStream(owner);
        GrHigh.endStream(true);
        check(!GrHigh.selectStream(owner, TELE, STOCK, "none", 1));
    }

    public static void main(String[] args) throws Exception {
        checkGalleryReturn();
        List<Float> nativeChips = List.of(1.26f, 2f);
        List<Integer> nativePresets = List.of(28, 35, 40, 50);
        check(GrZoom.acceptsStops(nativeChips, nativePresets));
        check(!GrZoom.acceptsStops(List.of(1f, 2f), nativePresets));
        check(!GrZoom.acceptsStops(nativeChips, List.of(28, 40)));
        for (String raw : List.of("on", "hq_raw")) {
            check(GrLensRange.needsMainForRaw(raw, "rear_tele", true));
            check(GrLensRange.needsMainForRaw(raw, "rear_wide", true));
            check(GrLensRange.needsMainForRaw(raw, "rear_tele", false));
            check(GrLensRange.needsMainForRaw(raw, "rear_main", true));
            check(!GrLensRange.needsMainForRaw(raw, "rear_main", false));
        }
        check(!GrLensRange.needsMainForRaw("off", "rear_tele", true));
        check(!GrLensRange.needsMainForRaw("jpg_max", "rear_tele", true));
        for (int flags = 0; flags < 4; flags++) {
            boolean wide = (flags & 1) != 0;
            boolean tele = (flags & 2) != 0;
            GrLensRange r = new GrLensRange(wide, tele);
            List<Float> chips = r.buttons();
            List<Float> scale = r.scale();
            check(chips.size() <= 6 && chips.containsAll(List.of(1.26f, 2f, 3f)));
            check(scale.containsAll(chips) && scale.containsAll(List.of(1.575f, 2.5f, 5f)));
            for (int i = 1; i < scale.size(); ++i) check(scale.get(i) > scale.get(i - 1));
            check(chips.contains(1f) == wide && (r.label(1f) == 21) == wide);
            check(chips.contains(2.7f) == tele && (r.label(2.7f) == 65) == tele);
            check(r.label(3f) == 72);
            check(GrZoom.acceptsStops(chips, nativePresets));
            check(GrZoom.acceptsStops(chips, scale));
            // Rebinding a previously extended JPEG list or a stock list after RAW
            // must keep 72 mm even when one of the full-frame switches is disabled.
            chips.clear();
            check(r.buttons().contains(3f));
            check(r.fullFrame("rear_main", 1f) == wide);
            check(r.fullFrame("rear_tele", 2.7f) == tele);
            check(!r.fullFrame("rear_tele", 3f) && !r.fullFrame("rear_main", 1.26f));
            check(!r.fullFrame("rear_wide", .6f) && !r.fullFrame("rear_main", 2.7f));
            check(!r.fullFrame("rear_tele", 1f) && !r.fullFrame(null, 1f));
            check(r.restore(1f, false, false) == (wide ? 1f : -1f));
            check(r.restore(2.7f, false, true) == (tele ? 2.7f : -1f));
            check(r.teleSwitch() == (tele ? 2.7f : 3f));
            check(r.restore(3f, false, true) == 3f && r.restore(5f, false, true) == 5f);
            check(r.restore(3f, true, true) < 0 && r.restore(3f, false, false) < 0);
            check(r.restore(2f, false, true) < 0 && r.restore(5.1f, false, true) < 0);
            check(r.restore(.6f, false, false) < 0 && r.restore(.6f, true, true) < 0);
            check(r.buttons().get(0) == .6f && r.label(.6f) == 16);
            check(r.restore(.6f, true, false) == .6f && r.restore(1f, true, false) < 0);
        }
        System.out.println("GR lens range and stream checks passed");
    }
}
