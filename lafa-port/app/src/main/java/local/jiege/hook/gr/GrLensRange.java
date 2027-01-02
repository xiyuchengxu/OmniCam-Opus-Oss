package local.jiege.hook.gr;

import java.util.ArrayList;
import java.util.List;

/** GR's ratios are physical on the main camera. Its OEM 28 mm key is 1.26, not 28/24. */
final class GrLensRange {
    static final float ULTRA = .6f;
    static final float MAIN = 1f;
    static final float TELE = 2.7f;
    static final float CROP = 3f;
    static final float MAX = 5f;
    static final float DEFAULT = 1.26f;
    final boolean wide;
    final boolean tele;

    GrLensRange(boolean wide, boolean tele) {
        this.wide = wide;
        this.tele = tele;
    }

    float teleSwitch() {
        return tele ? TELE : CROP;
    }

    ArrayList<Float> buttons() {
        ArrayList<Float> result = new ArrayList<>(6);
        result.add(ULTRA);
        if (wide) result.add(MAIN);
        result.add(DEFAULT);
        result.add(2f);
        if (tele) result.add(TELE);
        result.add(CROP);
        return result;
    }

    ArrayList<Float> scale() {
        ArrayList<Float> result = buttons();
        result.addAll(List.of(1.575f, 2.5f, MAX));
        result.sort(Float::compare);
        return result;
    }

    int label(float ratio) {
        if (ratio == ULTRA) return 16;
        if (ratio == MAIN && wide) return 21;
        if (ratio == TELE && tele) return 65;
        if (ratio == CROP) return 72;
        return 0;
    }

    boolean fullFrame(String camera, float ratio) {
        return (wide && "rear_main".equals(camera) && Math.abs(ratio - MAIN) < .001f)
                || (tele && "rear_tele".equals(camera) && Math.abs(ratio - TELE) < .001f);
    }

    // In the format picker "on" is RAW and "off" is JPG. These values differ
    // from the SDK's mRawValue strings ("raw" and "none").
    static boolean needsMainForRaw(String value, String preview, boolean extraLens) {
        return ("on".equals(value) || "hq_raw".equals(value))
                && (extraLens || "rear_tele".equals(preview) || "rear_wide".equals(preview));
    }

    // zl.g0.a2/s2 can restore a main-camera default during a non-SAT lens swap.
    // Reuse a target only after the requested physical lens is actually selected.
    float restore(float target, boolean ultra, boolean teleActive) {
        if (ultra && !teleActive && target >= ULTRA && target < MAIN) return target;
        if (!ultra && teleActive && target >= teleSwitch() && target <= MAX) return target;
        if (!ultra && !teleActive && wide && target == MAIN) return MAIN;
        return -1f;
    }
}
