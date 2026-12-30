package local.jiege.hook.master;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;

/** Opt-in JPEG/R on the stock professional_case, independent of the MAX pipeline. */
final class Gt8JpgHdr {
    private static final String SDK = "com.oplus.ocs.camera.";
    private static final String TRANSFORM = "aps_algo_hdr_transform";
    private static volatile WeakReference<Object> configured = new WeakReference<>(null);
    private static volatile boolean otherFormat;
    private Gt8JpgHdr() {}

    static boolean allow(boolean on, boolean entered, Object session, Object owner,
                         Object format, Object stage, boolean live) {
        return on && entered && session != null && owner == session && !live
                && "none".equals(format) && "before_take_picture".equals(stage);
    }

    static boolean transformReady(String[] flags) {
        if (flags != null) for (String flag : flags) if (TRANSFORM.equals(flag)) return true;
        return false;
    }

    static Set<?> withTransform(Set<?> algos) {
        if (algos == null || algos.isEmpty() || algos.contains("aps_algo_none") || algos.contains(TRANSFORM))
            return algos;
        Set<Object> copy = new HashSet<>(algos);
        copy.add(TRANSFORM);
        return copy;
    }

    private static boolean enabled() {
        return Settings.get(ModuleSettings.GT8_MASTER_JPG_HDR) && MasterM1Hook.active();
    }

    private static boolean rearMaster(Object[] args) {
        return !otherFormat && "professional".equals(args[0]) && Integer.valueOf(0).equals(args[1])
                && MasterM1Hook.masterEntered() && enabled();
    }

    static void onModeSwitch() {
        configured.clear();
        otherFormat = false;
    }

    static void install(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> pro = loader.loadClass(SDK + "producer.mode.ProfessionalMode");
        Class<?> algo = loader.loadClass(SDK + "consumer.apsAdapter.config.AlgoSwitchConfig");
        Class<?> aps = loader.loadClass(SDK + "common.util.ApsRequestTag");
        Class<?> camera = loader.loadClass(SDK + "common.util.CameraRequestTag");
        Object key = XposedHelpers.getStaticObjectField(loader.loadClass(SDK + "metadata.UConfigureKeys"),
                "KEY_CONFIGURE_RAW_CONTROL");
        Method configure = Gt8JpgMax.declared(pro, "onConfigure", 4);
        Method create = Gt8JpgMax.declared(pro, "createRequestTag", 6);
        Method config = algo.getDeclaredMethod("getCaptureConfig", String.class, int.class);
        Method support = algo.getDeclaredMethod("getSupportCaptureAlgo", String.class, int.class, String.class);
        if (key == null || configure.getParameterTypes()[3] != aps
                || !Set.class.isAssignableFrom(config.getReturnType().getDeclaredField("mAlgos").getType())
                || camera.getDeclaredField("mbIsLivePhotoOn").getType() != boolean.class
                || camera.getDeclaredField("mApsAlgoFlags").getType() != String[].class
                || camera.getDeclaredField("mApsRequestTag").getType() != aps
                || camera.getDeclaredField("mbUltraHdrEnable").getType() != boolean.class
                || aps.getDeclaredField("mbUltraHdrEnable").getType() != boolean.class)
            throw new NoSuchFieldException("Master JPEG HDR");

        // The stock professional graph lacks HDRTransform. Setting only the request
        // bits can leave an unencoded P010 buffer in a .jpg. getCaptureConfig returns
        // a per-call copy, but its algorithm set may be shared with the SDK cache.
        XposedBridge.hookMethod(config, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object copy = p.getResult();
                if (p.hasThrowable() || copy == null || !rearMaster(p.args)) return;
                Set<?> original = (Set<?>) XposedHelpers.getObjectField(copy, "mAlgos");
                Set<?> updated = withTransform(original);
                if (updated != original) XposedHelpers.setObjectField(copy, "mAlgos", updated);
            }
        });
        // This query reads sCaptureConfigMap directly, bypassing the per-call copy.
        XposedBridge.hookMethod(support, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!p.hasThrowable() && TRANSFORM.equals(p.args[2]) && rearMaster(p.args)) p.setResult(true);
            }
        });
        XposedBridge.hookMethod(configure, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                configured.clear();
                if (p.thisObject.getClass() != pro || p.args[1] == null) return;
                Object params = XposedHelpers.callMethod(p.args[1], "getConfigureParameter");
                otherFormat = !"none".equals(XposedHelpers.callMethod(params, "get", key));
                if (!otherFormat) p.setObjectExtra("gt8.jpeg", true);
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable() || p.args[3] == null || !Boolean.TRUE.equals(p.getObjectExtra("gt8.jpeg"))
                        || !MasterM1Hook.masterEntered() || !enabled()) return;
                XposedHelpers.setBooleanField(p.args[3], "mbUltraHdrEnable", true);
                configured = new WeakReference<>(p.thisObject);
            }
        });
        XposedBridge.hookMethod(create, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object tag = p.getResult();
                Object session = configured.get();
                if (p.hasThrowable() || tag == null || p.thisObject != session
                        || !"before_take_picture".equals(p.args[3])) return;
                Object raw = XposedHelpers.getObjectField(tag, "mRawValue");
                if (!"none".equals(raw)) return;
                Object frame = XposedHelpers.getObjectField(tag, "mApsRequestTag");
                if (frame == null) return;
                boolean live = XposedHelpers.getBooleanField(tag, "mbIsLivePhotoOn");
                String[] flags = (String[]) XposedHelpers.getObjectField(tag, "mApsAlgoFlags");
                boolean hdr = allow(enabled(), MasterM1Hook.masterEntered(), session, p.thisObject,
                        raw, p.args[3], live) && transformReady(flags);
                XposedHelpers.setBooleanField(frame, "mbUltraHdrEnable", hdr);
                XposedHelpers.setBooleanField(tag, "mbUltraHdrEnable", hdr);
            }
        });
    }
}
