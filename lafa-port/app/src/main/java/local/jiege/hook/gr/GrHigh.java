package local.jiege.hook.gr;

import android.util.Pair;
import android.util.Size;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.LinkedList;
import java.util.List;
import local.jiege.hook.common.Settings;
import local.jiege.hook.master.MasterM1Hook;
import local.jiege.settings.ModuleSettings;

/** RMX5200 7.006.424. Keep the GR pipeline after the photo sensor's four-frame front end. */
public final class GrHigh {
    private static final String SDK = "com.oplus.ocs.camera.";
    private static final String HIGH = "gr_mode_hq_raw_case";
    private static final String CROP = "omnicam.gr.output";
    private static final ThreadLocal<Session> configuring = new ThreadLocal<>();
    private static volatile Session current;
    private static volatile boolean ready;

    private static final class Session {
        final WeakReference<Object> owner;
        final Size output;
        volatile boolean full;
        Session(Object owner, int quality) {
            this.owner = new WeakReference<>(owner);
            output = quality == 2 ? new Size(8192, 6144) : new Size(5888, 4416);
        }
    }

    private GrHigh() {}

    private static native boolean nativeReady();

    public static boolean eligible(int feature, int bracket, int count, int sensor, int format, int[] ev, String[] flags) {
        // The 5x end of the slider changes from the full frame to a sensor-centre crop.
        if (!((feature == 61 && bracket == 0 && sensor == 3)
                || (feature == 78 && bracket == 12 && sensor == 7)) || count != 4 || format != 37
                || ev == null || ev.length < 4 || flags == null) return false;
        for (int i = 0; i < 4; i++) if (ev[i] != 0) return false;
        List<String> names = Arrays.asList(flags);
        return names.contains("aps_algo_hybridraw") && names.contains("aps_algo_filter")
                && names.contains("aps_algo_basic_tone") && !names.contains("aps_algo_super_raw");
    }

    static boolean select(Object job, int feature, int bracket, int count, int[] ev, String[] flags) {
        Session s = current;
        if (s == null || !s.full || !GrZoom.isTeleJpeg() || !eligible(feature, bracket, count,
                XposedHelpers.getIntField(job, "mPreviewSensorMode"),
                XposedHelpers.getIntField(job, "mRequestFormat"), ev, flags)) return false;
        // Commit only a validated four-frame RAW10 decision. Leaving the previous ZSL
        // lock size here can make the HAL pre-collect the wrong number of frames.
        XposedHelpers.setIntField(job, "mPreCollectFrameCount", 0);
        XposedHelpers.setIntField(job, "mZslFrameCnt", 0);
        XposedHelpers.setIntField(job, "mApsControlEnableZsl", 0);
        XposedHelpers.setIntField(job, "mPreviewSensorMode", 3);
        XposedHelpers.setIntField(job, "mApsDecisionFeatureType", 60);
        XposedHelpers.setIntField(job, "mApsBracketMode", 35);
        XposedHelpers.setObjectField(job, "mCaseAlgoName", "ALGO_HR_REAR_50M");
        return true;
    }

    private static boolean matches(Session s, Object owner, Object camera) {
        return s != null && s.owner.get() == owner && "rear_tele".equals(camera);
    }

    static void install(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> gr = loader.loadClass(SDK + "producer.mode.GRCapMode");
        Class<?> pro = loader.loadClass(SDK + "producer.mode.ProfessionalMode");
        Class<?> helper = loader.loadClass(SDK + "producer.info.CameraConfigHelper");
        Class<?> processor = loader.loadClass(SDK + "consumer.ApsProcessor");
        Class<?> job = loader.loadClass(SDK + "consumer.apsAdapter.adapter.ApsAdapterDecision$DecisionResult");
        for (String name : new String[]{"mPreCollectFrameCount","mZslFrameCnt","mApsControlEnableZsl",
                "mPreviewSensorMode","mRequestFormat"}) {
            var field = job.getDeclaredField(name);
            if (field.getType() != int.class || java.lang.reflect.Modifier.isFinal(field.getModifiers()))
                throw new NoSuchFieldException(name);
        }
        hook(gr, "getSurfaceUseCase", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!ready || p.hasThrowable() || p.args.length != 3) return;
                if (p.args[2] != null) {
                    current = null;
                    configuring.remove();
                    if (!"rear_tele".equals(p.args[0]) || !"gr_mode_case".equals(p.getResult())
                            || !"none".equals(XposedHelpers.getObjectField(p.thisObject, "mRawValue"))
                            || !MasterM1Hook.compatibleCamera() || !GrZoom.detailReady() || !nativeReady()) return;
                    int quality = Settings.getInt(ModuleSettings.GT8_GR_TELE_QUALITY);
                    if (quality == 1 || quality == 2) current = new Session(p.thisObject, quality);
                }
                if (matches(current, p.thisObject, p.args[0])) p.setResult(HIGH);
            }
        });
        hook(pro, "isFullSizeEnable", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!p.hasThrowable() && matches(current, p.thisObject, p.args[0])) p.setResult(true);
            }
        });
        hook(helper, "getUseCaseValues", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable() || current == null || !HIGH.equals(p.args[0])) return;
                LinkedList<Pair<String,String>> outputs = new LinkedList<>();
                for (String name : List.of("preview", "capture_raw10_fullsize", "raw_output", "capture_raw10_dol"))
                    outputs.add(new Pair<>(name, "var_camera"));
                p.setResult(outputs);
            }
        });
        hook(pro, "getSurfaceSize", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Session s = current;
                if (p.hasThrowable() || !matches(s, p.thisObject, p.args[3])
                        || !"capture_raw10_fullsize".equals(p.args[1])) return;
                if (p.getResult() instanceof List<?> sizes && sizes.size() == 1
                        && sizes.get(0) instanceof Pair<?,?> z && new Size(8192,6144).equals(z.first)
                        && z.first.equals(z.second)) configuring.set(s);
            }
        });
        XposedHelpers.findAndHookConstructor("android.hardware.camera2.params.SessionConfiguration", loader,
                int.class, List.class, java.util.concurrent.Executor.class,
                "android.hardware.camera2.CameraCaptureSession$StateCallback", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                Session s = configuring.get();
                configuring.remove();
                if (s != null && s == current && (Integer) p.args[0] == 0x80be) {
                    p.args[0] = 0x8001;
                    s.full = true;
                }
            }
        });
        hook(pro, "needAddToTarget", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Session s = current;
                if (p.hasThrowable() || !matches(s, p.thisObject, p.args[0]) || !s.full
                        || !"before_take_picture".equals(p.args[1]) || p.args[4] == null) return;
                String use = (String) XposedHelpers.callMethod(p.args[2], "getUsage");
                int ft = XposedHelpers.getIntField(p.args[4], "mApsDecisionFeatureType");
                if ("surface_key_capture_full_size".equals(use)) p.setResult(ft == 60);
                if ("surface_key_picture".equals(use) && ft == 60) p.setResult(false);
            }
        });
        hook(pro, "createRequestTag", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Session s = current;
                if (p.hasThrowable() || !matches(s, p.thisObject, p.args[0]) || !s.full
                        || !"before_take_picture".equals(p.args[3])) return;
                Object tag = p.getResult();
                if (tag != null && XposedHelpers.getIntField(tag, "mApsDecisionFeatureType") == 60
                        && XposedHelpers.getIntField(tag, "mRequestNum") == 4
                        && "none".equals(XposedHelpers.getObjectField(tag,"mRawValue"))) {
                    XposedHelpers.setBooleanField(tag, "mbOutputSizeDownScaleEnable", false);
                    XposedHelpers.setObjectField(tag, "mFullSizeCrop", s.output);
                    XposedHelpers.setAdditionalInstanceField(tag, CROP, s.output);
                }
            }
        });
        // Both SDK overloads only honour mFullSizeCrop for professional_mode.
        // Restrict that name to the sizing call, including for delayed jobs.
        hook(processor, "updateUpscaleSize", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                Object tag = p.args[p.args.length - 1];
                if (tag != null && XposedHelpers.getAdditionalInstanceField(tag, CROP) instanceof Size
                        && "gr_mode".equals(XposedHelpers.getObjectField(tag, "mCaptureMode"))) {
                    p.setObjectExtra(CROP, tag);
                    XposedHelpers.setObjectField(tag, "mCaptureMode", "professional_mode");
                }
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object tag = p.getObjectExtra(CROP);
                if (tag != null) XposedHelpers.setObjectField(tag, "mCaptureMode", "gr_mode");
            }
        });
        ready = true;
    }

    private static void hook(Class<?> type, String method, XC_MethodHook hook) throws NoSuchMethodException {
        if (XposedBridge.hookAllMethods(type, method, hook).isEmpty()) throw new NoSuchMethodException(method);
    }
}
