package local.jiege.hook.gr;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;
import local.jiege.hook.master.MasterM1Hook;

/** RMX5200 7.006.424. Denoising and same-shot texture for six equal-exposure GR tele frames. */
public final class GrDetail {
    private static final String ROOT = "com.oplus.ocs.camera.consumer.apsAdapter.";
    private static final String MFNR = "ALGO_OFFLINE_MFNR";
    private static final String HYBRID = "aps_algo_hybridraw";
    private static final String DENOISE = "aps_algo_mfnr";
    private static final int FRAMES = 6;

    private GrDetail() {}

    private static native void nativeObserve(long identity, long timestamp, java.nio.ByteBuffer plane, int stride);
    private static native void expire(long identity);

    /** Synchronous read. No reference to the Image or its direct buffer escapes. */
    public static void observe(long identity, long timestamp, java.nio.ByteBuffer plane, int stride) {
        if (identity == timestamp) {
            android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
            if (!handler.postDelayed(() -> {
                try { expire(identity); } catch (LinkageError ignored) {}
            }, 3500L)) return;
        }
        nativeObserve(identity, timestamp, plane, stride);
    }

    public static boolean eligible(String mode, String plan, int physical, int feature,
                                   int bracket, int count, int motion, int[] ev) {
        if (!"grmode".equals(mode) || !"ALGO_HYBRIDRAW_MASTER_MODE".equals(plan)
                || physical != 3 || feature != 63 || bracket != 0 || count != FRAMES
                || motion != 0 || ev == null || ev.length < count) return false;
        // The vendor allocates 20 entries even for a six-frame decision.
        for (int i = 0; i < count; ++i) if (ev[i] != 0) return false;
        return true;
    }

    public static String[] substitute(String[] flags) {
        if (flags == null) return null;
        List<String> list = Arrays.asList(flags);
        int first = list.indexOf(HYBRID);
        int tone = list.indexOf("aps_algo_basic_tone");
        if (first < 0 || list.lastIndexOf(HYBRID) != first || list.contains(DENOISE)
                || tone <= first || list.indexOf("aps_algo_filter") <= tone
                || list.indexOf("aps_algo_hdr_transform") <= tone
                || list.contains("aps_algo_super_raw")) return null;
        String[] updated = flags.clone();
        updated[first] = DENOISE;
        return updated;
    }

    private static Field checked(Class<?> owner, String key, Class<?> type) throws ReflectiveOperationException {
        Field f = owner.getDeclaredField(key);
        if (f.getType() != type || java.lang.reflect.Modifier.isFinal(f.getModifiers()))
            throw new NoSuchFieldException(key);
        f.setAccessible(true);
        return f;
    }

    public static void install(ClassLoader loader) throws ReflectiveOperationException {
        local.jiege.hook.common.Log.optionalGuard("GT8GR", "full sensor", () -> GrHigh.install(loader));
        Class<?> client = loader.loadClass(ROOT + "APSClient");
        Class<?> result = loader.loadClass(ROOT + "adapter.ApsAdapterDecision$DecisionResult");
        Field mode = checked(result, "mCaptureMode", String.class);
        Field physical = checked(result, "mPhysicalCameraId", int.class);
        Field feature = checked(result, "mApsDecisionFeatureType", int.class);
        Field bracket = checked(result, "mApsBracketMode", int.class);
        Field count = checked(result, "mMultiFrameCount", int.class);
        Field motion = checked(result, "mIsMotionScene", int.class);
        Field ev = checked(result, "mCaptureEVList", int[].class);
        Field flags = checked(result, "mApsAlgoFlag", String[].class);
        Field plan = checked(result, "mCaseAlgoName", String.class);
        Field frames = checked(result, "mCaptureMFNRCnt", int.class);
        Field captureFrames = checked(result, "mMFSRFrameCount", int.class);
        var fill = client.getDeclaredMethod("fillDecisionResult", java.util.HashMap.class, result, boolean.class);
        XposedBridge.hookMethod(fill, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) throws IllegalAccessException {
                Object job = p.args[1];
                if (p.hasThrowable() || job == null || !GrZoom.isTeleJpeg()
                        || !"grmode".equals(mode.get(job)) || !MasterM1Hook.compatibleCamera()) return;
                if (physical.getInt(job) == 3 && motion.getInt(job) == 0
                        && "ALGO_HYBRIDRAW_MASTER_MODE".equals(plan.get(job))
                        && GrHigh.select(job, feature.getInt(job), bracket.getInt(job), count.getInt(job), (int[]) ev.get(job),
                        (String[]) flags.get(job))) return;
                if (!eligible((String) mode.get(job), (String) plan.get(job), physical.getInt(job),
                        feature.getInt(job), bracket.getInt(job), count.getInt(job), motion.getInt(job),
                        (int[]) ev.get(job)) || !GrZoom.detailReady()) return;
                String[] selected = substitute((String[]) flags.get(job));
                if (selected == null) return;
                // ApsProcessor serializes mMFSRFrameCount as capture_mfnr_num.
                // mCaptureMFNRCnt alone only updates the preview decision.
                frames.setInt(job, FRAMES);
                captureFrames.setInt(job, FRAMES);
                flags.set(job, selected);
                plan.set(job, MFNR);
                feature.setInt(job, 3);
            }
        });
    }
}
