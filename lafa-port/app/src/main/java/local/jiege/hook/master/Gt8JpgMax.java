package local.jiege.hook.master;

import android.util.Pair;
import android.util.Size;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;

/**
 * R9, camera 7.006.424 on RMX5200. Master {@code JPG MAX} on GT8 Pro.
 *
 * <p>The camera SDK on GT8 Pro only has a stub {@code professional_hqraw_case}, handles the full-size
 * RAW10 stream selection of {@code ProfessionalMode} for {@code rear_sat} only (this phone runs
 * Master on physical units), and routes Master through {@code professional} in the APS config where
 * the HybridRaw nodes never run. Everything here is an in-memory substitution inside the camera
 * process. No ROM file, system partition or preference of the camera is written.
 *
 * <p>All hooks are gated on the module opt-in plus the Master M1 gate plus an observed
 * {@code jpg_max} configuration of the ported Master class. Stock Pro, normal Master JPG, POP,
 * XPAN and 哈苏超清 take their original paths.
 */
final class Gt8JpgMax {
    private static final String TAG = "GT8JpgMax";
    private static final String SDK = "com.oplus.ocs.camera.";
    private static final String OWNER = "gt8.max.owner";
    private static final String BASE_OWNER = "gt8.max.baseMenu";
    private static final String OUTER = "gt8.max.format";
    private static final String RAW_MENU_KEY = "pref_raw_control_key";
    private static final String HQRAW_CASE = "professional_hqraw_case";
    private static final int PRO_SESSION = 0x8009;
    private static final int PHOTO_SESSION = 0x8001;
    private static final File MARKER = new File("/data/user/0/com.oplus.camera/files/jiege/master_jpg_max");

    /** Same surfaces as GT8 Pro's own working 50MP {@code xpan_case}. Pure data so host tests need no Android. */
    static final String[][] HQRAW_USECASE = {
        {"preview", "var_camera"},
        {"capture_raw10_fullsize", "var_camera"},
        {"raw_output", "var_camera"},
        {"capture_raw10_dol", "var_camera"},
    };

    /** The Master APS section that the Find X9 Ultra ships, plus segment and upscale. */
    static final String[] MASTER_HQRAW_ALGOS = {
        "aps_algo_hybridraw", "aps_algo_oplus_segment", "aps_algo_mask_refine", "aps_algo_basic_tone",
        "aps_algo_hdr_transform", "aps_algo_cfr", "aps_algo_mfnr", "aps_algo_upscale", "aps_algo_filter",
        "aps_algo_watermark", "aps_algo_rectify", "aps_algo_rotate_mirror", "aps_algo_face_info",
    };

    private static final ThreadLocal<Boolean> MENU = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> BASE_MENU = new ThreadLocal<>();
    private static final ThreadLocal<Request> CONFIG = new ThreadLocal<>();
    private static final AtomicInteger CHECKS = new AtomicInteger();
    private static final AtomicInteger CONFIGURED = new AtomicInteger();
    private static final AtomicInteger USECASES = new AtomicInteger();
    private static final AtomicInteger SESSIONS = new AtomicInteger();
    private static final AtomicInteger TARGETS = new AtomicInteger();
    private static final AtomicInteger CROPS = new AtomicInteger();

    private static volatile boolean ready;
    private static volatile boolean masterMaxConfigured;
    private static volatile boolean raw50Configured;
    private static final ThreadLocal<Boolean> RAW50_SESSION = new ThreadLocal<>();
    private static volatile boolean hqrawSessionActive;
    private static volatile boolean algoEnriched;
    private static volatile Boolean nativeHdrArmed;
    private static volatile WeakReference<Object> hdrOwner = new WeakReference<>(null);
    private static volatile String lastHdr = "等待 JPG MAX 会话";
    private static volatile boolean gainMapRequested;
    private static volatile String lastDecision = "未观察到决策";
    private static volatile String lastSaved = "未收到 JPG MAX 存储回调";
    private static Boolean markerState;

    private static native void nativeSetMasterMax(boolean on);
    private static native boolean nativeSetGainMap(boolean on);

    private static final class Request {
        final Object mode;
        String value;
        Request(Object mode) { this.mode = mode; }
    }

    private Gt8JpgMax() {}

    // ---- pure decisions (host tested) ------------------------------------------------------

    static boolean allow(boolean setting, boolean gate, Boolean owner, boolean entered) {
        return setting && gate && (owner != null ? owner : entered);
    }

    static boolean allowGainMap(boolean enabled, boolean max, Object owner, Object mode,
                                Object raw, Object stage) {
        return enabled && max && owner != null && owner == mode
                && "jpg_max".equals(raw) && "before_take_picture".equals(stage);
    }

    /**
     * R11: during {@code BaseMode.vj()} on cold start (e.g. {@code CommonCapMode}), keep
     * {@code "jpg_max"} in the shared {@code ISettingUIContainer} singleton when JPG MAX and the
     * Master M1 gate are active; {@code wm.m0.Rj()} then idempotently reconciles visibility.
     */
    static boolean allowR11(boolean setting, boolean gate, Boolean owner, boolean entered, boolean inBaseMenu) {
        return (inBaseMenu && setting && gate) || allow(setting, gate, owner, entered);
    }

    static boolean physicalUnit(String cameraType) {
        return "rear_main".equals(cameraType) || "rear_wide".equals(cameraType)
                || "rear_tele".equals(cameraType) || "rear_ultra_tele".equals(cameraType);
    }

    /** Full-size QuadBayer feature types of this decision tree. */
    static boolean fullQbc(int featureType) {
        return featureType == 60 || featureType == 64 || featureType == 94;
    }

    private static boolean rawFormat(int format) {
        return format == 37 || format == 32;
    }

    /**
     * Surface arbitration that {@code ProfessionalMode.needAddToTarget} only performs for rear_sat.
     * Returns null when the stock decision must stand.
     */
    static Boolean decideTargetSurface(String cameraType, String stage, String rawValue, boolean fullSize,
                                       String usage, int surfaceFormat, int featureType, int requestFormat) {
        if (!"before_take_picture".equals(stage) || !"jpg_max".equals(rawValue) || !fullSize
                || !physicalUnit(cameraType) || usage == null) return null;
        boolean qbc = fullQbc(featureType);
        if ("surface_key_capture_full_size".equals(usage)) {
            if (!qbc) return Boolean.FALSE;
            return rawFormat(surfaceFormat) || surfaceFormat == requestFormat ? Boolean.TRUE : null;
        }
        if ("surface_key_picture".equals(usage) && qbc && rawFormat(surfaceFormat)) return Boolean.FALSE;
        return null;
    }

    static LinkedList<Pair<String, String>> buildHqrawUseCase() {
        LinkedList<Pair<String, String>> list = new LinkedList<>();
        for (String[] row : HQRAW_USECASE) list.add(new Pair<>(row[0], row[1]));
        return list;
    }

    // ---- state -----------------------------------------------------------------------------

    private static boolean optedIn() {
        try {
            return Settings.get(ModuleSettings.GT8_MASTER_JPG_MAX);
        } catch (Throwable unavailable) {
            return false;
        }
    }

    private static boolean masterRequested() {
        try {
            return Settings.get(ModuleSettings.GT8_MASTER_M1_ENABLE);
        } catch (Throwable unavailable) {
            return false;
        }
    }

    private static boolean hdrOptIn() {
        try {
            return Settings.get(ModuleSettings.GT8_MASTER_JPG_MAX_HDR);
        } catch (Throwable unavailable) {
            return false;
        }
    }

    /** Fail-closed: the module opt-in, the Master M1 gate and a fully installed hook set. */
    static boolean active() {
        return ready && optedIn() && MasterM1Hook.active();
    }

    static boolean maxPath() {
        return active() && masterMaxConfigured;
    }

    /** Native guards read this file. It only mirrors the opt-in and never leaves the camera data dir. */
    static synchronized void syncMarker() {
        boolean want = optedIn() && masterRequested();
        if (markerState != null && markerState == want) return;
        try {
            File dir = MARKER.getParentFile();
            if (want) {
                if (dir != null && dir.isDirectory() && (MARKER.exists() || MARKER.createNewFile())) markerState = true;
            } else if (!MARKER.exists() || MARKER.delete()) {
                markerState = false;
            }
        } catch (Throwable ignored) {
            // Host tests and a camera without the data directory simply keep stock behaviour.
        }
    }

    static void onGate(boolean activeGate) {
        syncMarker();
        if (!activeGate) clearSession();
    }

    static void onModeSwitch() {
        clearSession();
    }

    static synchronized void resetNative() {
        nativeHdrArmed = null;
        syncNativeHdr(false);
    }

    static void onFormatSelected(String format) {
        raw50Configured = ("hq_raw".equals(format) || "super_raw".equals(format))
                && ready && MasterM1Hook.active() && Gt8Raw50.enabled();
        setMasterMaxConfigured("jpg_max".equals(format) && active());
    }

    private static synchronized void setMasterMaxConfigured(boolean max) {
        boolean was = masterMaxConfigured;
        masterMaxConfigured = max;
        if (max) {
            if (!was) CONFIGURED.incrementAndGet();
        } else {
            Master200.reset();
            hdrOwner.clear();
            gainMapRequested = false;
            hqrawSessionActive = false;
            if (was) MasterM1Hook.onMaxConfigured(false);
        }
        syncNativeHdr(max);
    }

    private static synchronized void syncNativeHdr(boolean want) {
        if (nativeHdrArmed != null && nativeHdrArmed == want) return;
        nativeHdrArmed = want;
        try {
            nativeSetMasterMax(want);
        } catch (Throwable unavailable) {
            // Host tests and processes without libjiege_native run pure Java paths cleanly.
        }
    }

    private static void clearSession() {
        raw50Configured = false;
        RAW50_SESSION.remove();
        setMasterMaxConfigured(false);
    }

    static boolean onJpegSaved(int width, int height) {
        if (width <= 0 || height <= 0 || !maxPath()) return false;
        lastSaved = "MAX 会话最近存储回调 " + width + "×" + height + "（可能含水印）";
        return true;
    }

    static String status() {
        if (!ready) return "接口未就绪";
        if (!optedIn()) return "未开启";
        return "格式检查 " + CHECKS.get() + " 次 · MAX 配置 " + CONFIGURED.get() + " 次 · 用例替换 " + USECASES.get()
                + " 次 · 目标流 " + TARGETS.get() + " 次 · HAL 会话 " + SESSIONS.get() + " 次 · 裁切 " + CROPS.get()
                + " 次 · 决策 " + lastDecision + " · " + lastSaved
                + " · ProXDR " + (hdrOptIn() ? lastHdr : "关（SDR）");
    }

    // ---- reflection helpers ----------------------------------------------------------------

    static Method declared(Class<?> owner, String name, int params) throws NoSuchMethodException {
        for (Method method : owner.getDeclaredMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == params) {
                method.setAccessible(true);
                return method;
            }
        }
        throw new NoSuchMethodException(owner.getName() + "." + name + "/" + params);
    }

    private static Method declaredOrPublic(Class<?> owner, String name) throws NoSuchMethodException {
        try {
            Method method = owner.getDeclaredMethod(name);
            method.setAccessible(true);
            return method;
        } catch (NoSuchMethodException ignored) {
            Method method = owner.getMethod(name);
            method.setAccessible(true);
            return method;
        }
    }

    private static void syncRawFormatMenu(Object mode, Method uiGetter, Method settingUi,
                                          Method showItems, Method hideItems) {
        try {
            Object ui = uiGetter.invoke(mode);
            if (ui == null) return;
            Object container = settingUi.invoke(ui);
            if (container == null) return;
            boolean showMax = active();
            boolean showHqRaw = MasterM1Hook.active() && Gt8MasterCapture.rawCompatEnabled();
            (showMax ? showItems : hideItems).invoke(container, RAW_MENU_KEY, (Object) new String[] {"jpg_max"});
            (showHqRaw ? showItems : hideItems).invoke(container, RAW_MENU_KEY, (Object) new String[] {"hq_raw"});
        } catch (Throwable error) {
            Log.e(TAG, "sync raw format menu", error);
        }
    }

    private static int intField(Object target, String name, int fallback) {
        try {
            return XposedHelpers.getIntField(target, name);
        } catch (Throwable error) {
            return fallback;
        }
    }

    // ---- installation ----------------------------------------------------------------------

    static void install(ClassLoader loader) throws ReflectiveOperationException {
        ready = false;
        Class<?> master = loader.loadClass("wm.m0");
        Class<?> pro = loader.loadClass("wm.u");
        Class<?> base = loader.loadClass("com.oplus.camera.module.BaseMode");
        Method check = loader.loadClass("pa.s0").getDeclaredMethod("B");
        Method masterMenu = master.getDeclaredMethod("Rj");
        Method baseMenu = base.getDeclaredMethod("vj");
        Method rawValue = base.getDeclaredMethod("ma");
        Method configure = master.getDeclaredMethod("Z7", loader.loadClass("com.oplus.camera.bi"));
        if (master.getSuperclass() != pro || !base.isAssignableFrom(master)
                || check.getReturnType() != boolean.class || !Modifier.isStatic(check.getModifiers())
                || rawValue.getReturnType() != String.class || configure.getReturnType() != void.class) {
            throw new NoSuchMethodException("GT8 MAX interface");
        }

        Class<?> professional = loader.loadClass(SDK + "producer.mode.ProfessionalMode");
        Class<?> helper = loader.loadClass(SDK + "producer.info.CameraConfigHelper");
        Class<?> convert = loader.loadClass(SDK + "consumer.ApsDataConvert");
        Class<?> algo = loader.loadClass(SDK + "consumer.apsAdapter.config.AlgoSwitchConfig");
        Class<?> surfaceKey = loader.loadClass(SDK + "common.surface.SurfaceKey");
        Method useCase = helper.getDeclaredMethod("getUseCaseValues", String.class);
        Method surfaceCase = declared(professional, "getSurfaceUseCase", 3);
        Method needAdd = declared(professional, "needAddToTarget", 5);
        Method fullSize = professional.getDeclaredMethod("isFullSizeEnable", String.class);
        Method apsName = convert.getDeclaredMethod("getApsModeName", String.class, int.class);
        Method usage = surfaceKey.getMethod("getUsage");
        Method format = surfaceKey.getMethod("getFormat");
        Field rawField = professional.getDeclaredField("mRawValue");
        fullSize.setAccessible(true);
        rawField.setAccessible(true);
        if (!Modifier.isStatic(useCase.getModifiers()) || useCase.getReturnType() != LinkedList.class
                || surfaceCase.getReturnType() != String.class || needAdd.getReturnType() != boolean.class
                || fullSize.getReturnType() != boolean.class || apsName.getReturnType() != String.class
                || usage.getReturnType() != String.class || format.getReturnType() != int.class
                || rawField.getType() != String.class) throw new NoSuchMethodException("GT8 MAX SDK interface");

        Method uiGetter = declaredOrPublic(base, "y9");
        Method settingUi = uiGetter.getReturnType().getMethod("af");
        Class<?> containerType = settingUi.getReturnType();
        Method showItems = containerType.getMethod("gd", String.class, String[].class);
        Method hideItems = containerType.getMethod("n4", String.class, String[].class);
        if (showItems.getReturnType() != void.class || hideItems.getReturnType() != void.class) {
            throw new NoSuchMethodException("GT8 setting container interface");
        }

        // Both menu builders can execute before onStart or during a switch. Warm camera verification
        // and force-reload preferences at entry so cold-start CommonCapMode.vj() never strips jpg_max
        // from the shared ISettingUIContainer, and wm.m0.Rj() idempotently reconciles jpg_max + hq_raw.
        XposedBridge.hookMethod(masterMenu, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                MasterM1Hook.warmCamera(p.thisObject);
                MasterM1Hook.refreshGate(true);
                if (MENU.get() != null) p.setObjectExtra(OWNER, MENU.get());
                MENU.set(p.thisObject != null && p.thisObject.getClass() == master);
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.getObjectExtra(OWNER) instanceof Boolean parent) MENU.set(parent);
                else MENU.remove();
                if (!p.hasThrowable() && p.thisObject != null && p.thisObject.getClass() == master) {
                    syncRawFormatMenu(p.thisObject, uiGetter, settingUi, showItems, hideItems);
                }
            }
        });
        XposedBridge.hookMethod(baseMenu, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                MasterM1Hook.warmCamera(p.thisObject);
                try {
                    Settings.reloadNow();
                } catch (Throwable ignored) {
                    // Unreadable settings stay fail-closed.
                }
                if (MENU.get() != null) p.setObjectExtra(OWNER, MENU.get());
                if (BASE_MENU.get() != null) p.setObjectExtra(BASE_OWNER, BASE_MENU.get());
                MENU.set(p.thisObject != null && p.thisObject.getClass() == master);
                BASE_MENU.set(Boolean.TRUE);
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.getObjectExtra(BASE_OWNER) instanceof Boolean parentBase) BASE_MENU.set(parentBase);
                else BASE_MENU.remove();
                if (p.getObjectExtra(OWNER) instanceof Boolean parent) MENU.set(parent);
                else MENU.remove();
                if (!p.hasThrowable() && p.thisObject != null && p.thisObject.getClass() == master) {
                    syncRawFormatMenu(p.thisObject, uiGetter, settingUi, showItems, hideItems);
                }
            }
        });

        XposedBridge.hookMethod(check, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable() || !Boolean.FALSE.equals(p.getResult())) return;
                if (allowR11(optedIn(), MasterM1Hook.active(), MENU.get(), MasterM1Hook.masterEntered(),
                        Boolean.TRUE.equals(BASE_MENU.get()))) {
                    CHECKS.incrementAndGet();
                    p.setResult(true);
                }
            }
        });

        // Z7 writes PRO_FULL_SIZE_ENABLE from Qc(), then KEY_CONFIGURE_RAW_CONTROL from BaseMode.ma().
        // Observe the string returned during that specific call to learn whether MAX is configured.
        XposedBridge.hookMethod(configure, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (CONFIG.get() != null) p.setObjectExtra(OUTER, CONFIG.get());
                CONFIG.remove();
                if (p.thisObject.getClass() == master) {
                    Master200.bind(p.thisObject);
                    CONFIG.set(new Request(p.thisObject));
                }
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Request request = CONFIG.get();
                if (p.getObjectExtra(OUTER) instanceof Request previous) CONFIG.set(previous);
                else CONFIG.remove();
                if (request == null || p.hasThrowable() || request.value == null) return;
                onFormatSelected(request.value);
            }
        });
        XposedBridge.hookMethod(rawValue, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable() || !(p.getResult() instanceof String value)) return;
                Request request = CONFIG.get();
                boolean inConfigure = request != null && request.mode == p.thisObject;
                if (inConfigure) {
                    request.value = value;
                    onFormatSelected(value);
                } else if (p.thisObject != null && p.thisObject.getClass() == master
                        && MasterM1Hook.masterEntered()) {
                    setMasterMaxConfigured("jpg_max".equals(value) && active());
                }
            }
        });

        // Reuse the high-resolution photo HAL, but keep professional_case and
        // the actual RAW_SENSOR surface. RAW10 cannot be passed to Super RAW.
        XposedBridge.hookMethod(declared(professional, "getSurfaceSize", 5), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable() || !raw50Configured || !MasterM1Hook.active()
                        || !"capture_raw".equals(p.args[1]) || !(p.args[2] instanceof String camera)
                        || !camera.equals(p.args[3]) || !Gt8Raw50.supported(camera)
                        || !(p.getResult() instanceof List<?> sizes) || sizes.size() != 1
                        || !(sizes.get(0) instanceof Pair<?, ?> current)) return;
                Size standard = new Size(4096, 3072);
                if (!standard.equals(current.first) || !standard.equals(current.second)) return;
                Size full = new Size(Gt8Raw50Dng.WIDTH, Gt8Raw50Dng.HEIGHT);
                p.setResult(new ArrayList<>(List.of(new Pair<>(full, full))));
                RAW50_SESSION.set(Boolean.TRUE);
            }
        });

        // GT8 Pro only ships a stub professional_hqraw_case. Serve the xpan_case style full-size set.
        XposedBridge.hookMethod(useCase, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable() || !HQRAW_CASE.equals(p.args[0]) || !maxPath()) return;
                p.setResult(buildHqrawUseCase());
                USECASES.incrementAndGet();
            }
        });
        XposedBridge.hookMethod(surfaceCase, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable() || !(p.getResult() instanceof String name)) return;
                if (HQRAW_CASE.equals(name)) hqrawSessionActive = maxPath();
                else if ("professional_case".equals(name)) hqrawSessionActive = false;
            }
        });

        // The only HAL session that reads the 50MP QuadBayer sensor mode correctly is the photo one.
        // Same finding as XPAN: professional 0x8009 -> photo 0x8001, only while the HQRAW case is live.
        XposedHelpers.findAndHookConstructor("android.hardware.camera2.params.SessionConfiguration", loader,
                int.class, List.class, java.util.concurrent.Executor.class,
                "android.hardware.camera2.CameraCaptureSession$StateCallback", new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        boolean raw50 = Boolean.TRUE.equals(RAW50_SESSION.get());
                        RAW50_SESSION.remove();
                        if (p.args.length < 1 || !(p.args[0] instanceof Integer type) || type != PRO_SESSION) return;
                        if (raw50 && raw50Configured && MasterM1Hook.active()) {
                            p.args[0] = PHOTO_SESSION;
                            return;
                        }
                        if (!hqrawSessionActive || !maxPath()) return;
                        p.args[0] = PHOTO_SESSION;
                        SESSIONS.incrementAndGet();
                        Log.i(TAG, "sessionType 0x8009 -> 0x8001 for Master JPG MAX");
                    }
                });

        // rear_sat is the only camera type whose full-size / picture RAW10 arbitration the stock
        // ProfessionalMode performs. Do it for the physical units of this phone.
        XposedBridge.hookMethod(needAdd, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    if (!maxPath() || !(p.args[0] instanceof String cameraType)
                            || !(p.args[1] instanceof String stage) || p.args[2] == null || p.args[4] == null) return;
                    if (!physicalUnit(cameraType) || !"before_take_picture".equals(stage)) return;
                    Object rawName = rawField.get(p.thisObject);
                    boolean full = Boolean.TRUE.equals(fullSize.invoke(p.thisObject, cameraType));
                    Boolean decided = decideTargetSurface(cameraType, stage, rawName instanceof String s ? s : null,
                            full, (String) usage.invoke(p.args[2]), (int) format.invoke(p.args[2]),
                            intField(p.args[4], "mApsDecisionFeatureType", 0),
                            intField(p.args[4], "mRequestFormat", 0));
                    if (decided != null) {
                        p.setResult(decided);
                        TARGETS.incrementAndGet();
                    }
                } catch (Throwable error) {
                    // Fail open: the stock decision stands.
                }
            }
        });

        // The Master section must be reached. Professional would skip every HybridRaw node on GT8 Pro.
        XposedBridge.hookMethod(apsName, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable() || !"professional_mode".equals(p.args[0])
                        || !"professional".equals(p.getResult()) || !maxPath()) return;
                p.setResult("master");
            }
        });
        XposedBridge.hookAllMethods(algo, "parseConfigData", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                algoEnriched = false;
            }
        });
        XC_MethodHook enrich = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (!algoEnriched && maxPath()) enrichMasterAlgos(algo);
            }
        };
        XposedBridge.hookAllMethods(algo, "getCaptureConfig", enrich);
        XposedBridge.hookAllMethods(algo, "getPreviewConfig", enrich);
        ready = true;
        resetNative();
        syncMarker();
        Log.i(TAG, "R17 Master JPG MAX hooks installed");

        // Enhancements. A miss only reduces telemetry or tone handling and never opens JPG MAX itself.
        Log.optionalGuard(TAG, "APS decision", () -> installDecision(loader));
        Log.optionalGuard(TAG, "full size crop", () -> installCrop(loader, professional));
        Log.optionalGuard(TAG, "telephoto output", () -> Master200.install(loader));
        Log.optionalGuard(TAG, "gain map", () -> installGainMap(loader, professional));
    }

    @SuppressWarnings("unchecked")
    private static synchronized void enrichMasterAlgos(Class<?> algo) {
        if (algoEnriched) return;
        try {
            Map<String, Object> capture = (Map<String, Object>) XposedHelpers.getStaticObjectField(algo, "sCaptureConfigMap");
            if (capture == null || capture.isEmpty()) return;
            int changed = 0;
            for (Map.Entry<String, Object> row : new ArrayList<>(capture.entrySet())) {
                String key = row.getKey();
                Object entry = row.getValue();
                if (key == null || entry == null || !key.startsWith("master@")) continue;
                Object raw = XposedHelpers.getObjectField(entry, "mAlgos");
                Set<String> algos = raw instanceof Set ? new HashSet<>((Set<String>) raw) : new HashSet<>();
                // An id without rear algorithms (the front no-op) stays untouched.
                if (algos.isEmpty() || algos.contains("aps_algo_none")) continue;
                if (algos.addAll(Arrays.asList(MASTER_HQRAW_ALGOS))) {
                    XposedHelpers.setObjectField(entry, "mAlgos", algos);
                    changed++;
                }
            }
            algoEnriched = true;
            if (changed > 0) Log.i(TAG, "master capture algos enriched in " + changed + " entries");
        } catch (Throwable error) {
            Log.e(TAG, "enrich master algos", error);
        }
    }

    private static void installDecision(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> client = loader.loadClass(SDK + "consumer.apsAdapter.APSClient");
        Class<?> resultType = loader.loadClass(SDK + "consumer.apsAdapter.adapter.ApsAdapterDecision$DecisionResult");
        XposedBridge.hookAllMethods(client, "fillDecisionResult", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.args.length < 2 || !resultType.isInstance(p.args[1]) || !masterMaxConfigured) return;
                Object result = p.args[1];
                try {
                    Object mode = XposedHelpers.getObjectField(result, "mCaptureMode");
                    if (!"master".equals(mode) && !"APS_CAPMODE_MASTER".equals(mode)) return;
                    String[] flags = (String[]) XposedHelpers.getObjectField(result, "mApsAlgoFlag");
                    List<String> updated = new ArrayList<>();
                    boolean hasSegment = false;
                    if (flags != null) for (String flag : flags) hasSegment |= "aps_algo_oplus_segment".equals(flag);
                    if (flags != null) {
                        for (String flag : flags) {
                            if (!hasSegment && "aps_algo_hybridraw".equals(flag)) updated.add("aps_algo_oplus_segment");
                            updated.add(flag);
                        }
                        if (updated.size() != flags.length) {
                            XposedHelpers.setObjectField(result, "mApsAlgoFlag", updated.toArray(new String[0]));
                        }
                    }
                    lastDecision = "cam=" + intField(result, "mCameraId", -1)
                            + " ft=" + intField(result, "mApsDecisionFeatureType", -1)
                            + " bk=" + intField(result, "mApsBracketMode", -1)
                            + " sensor=" + intField(result, "mPreviewSensorMode", -1);
                } catch (Throwable ignored) {
                    // Telemetry and a segment order hint only.
                }
            }
        });
    }


    // ProfessionalMode.onConfigure copies ULTRA_HDR_ENABLE into ApsRequestTag.
    // Scope the override to that instance, never modify the shared SDK config.
    private static void installGainMap(ClassLoader loader, Class<?> professional) throws ReflectiveOperationException {
        Object rawKey = XposedHelpers.getStaticObjectField(loader.loadClass(SDK + "metadata.UConfigureKeys"),
                "KEY_CONFIGURE_RAW_CONTROL");
        Method configure = declared(professional, "onConfigure", 4);
        Class<?> cameraTag = loader.loadClass(SDK + "common.util.CameraRequestTag");
        Class<?> apsTag = loader.loadClass(SDK + "common.util.ApsRequestTag");
        if (rawKey == null || configure.getParameterTypes()[3] != apsTag
                || cameraTag.getDeclaredField("mbUltraHdrEnable").getType() != boolean.class
                || apsTag.getDeclaredField("mbUltraHdrEnable").getType() != boolean.class
                || cameraTag.getDeclaredField("mApsRequestTag").getType() != apsTag) {
            throw new NoSuchFieldException("JPG MAX HDR tags");
        }
        XposedBridge.hookMethod(configure, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!maxPath() || !hdrOptIn()) return;
                hdrOwner.clear();
                lastHdr = "配置不匹配，沿用 SDR";
                if (p.hasThrowable() || p.args[1] == null || p.args[3] == null) return;
                try {
                    Object params = XposedHelpers.callMethod(p.args[1], "getConfigureParameter");
                    if (!"jpg_max".equals(XposedHelpers.callMethod(params, "get", rawKey))) return;
                    if (!nativeGainMapReady()) {
                        lastHdr = "底图校准接口未就绪，沿用 SDR";
                        return;
                    }
                    XposedHelpers.setBooleanField(p.args[3], "mbUltraHdrEnable", true);
                    hdrOwner = new WeakReference<>(p.thisObject);
                    lastHdr = "已配置，等待拍摄";
                } catch (Throwable ignored) {
                    // Missing or changed SDK stays on the R15 path.
                }
            }
        });
    }

    private static native boolean nativeGainMapReady();

    // Reuse MasterM1Hook's existing in-flight JPEG observation. A camera
    // callback is evidence about these bytes, not about the final disk file.
    static void onCandidateJpeg(byte[] bytes) {
        if (!gainMapRequested || bytes == null || bytes.length < 1024
                || bytes[0] != -1 || bytes[1] != (byte) 0xd8 || !maxPath()) return;
        lastHdr = Gt8GainMap.hasMetadata(bytes)
                ? "JPEG 回调含 MPF 和增益图元数据" : "JPEG 回调未确认增益图";
    }

    private static synchronized void applyGainMap(Object mode, Object tag, Object raw, Object stage) {
        boolean hdr = false;
        Object frame = null;
        try {
            frame = XposedHelpers.getObjectField(tag, "mApsRequestTag");
            if (frame != null && allowGainMap(hdrOptIn(), maxPath(), hdrOwner.get(), mode, raw, stage)
                    && nativeSetGainMap(true)) {
                XposedHelpers.setBooleanField(tag, "mbUltraHdrEnable", true);
                XposedHelpers.setBooleanField(frame, "mbUltraHdrEnable", true);
                hdr = true;
                lastHdr = "已请求增益图，未核验文件";
            }
        } catch (Throwable ignored) {
            // Restore both tags below, even on a partial SDK write.
        }
        if (!hdr) {
            try { nativeSetGainMap(false); } catch (Throwable ignored) {}
            try { XposedHelpers.setBooleanField(tag, "mbUltraHdrEnable", false); } catch (Throwable ignored) {}
            if (frame != null) {
                try { XposedHelpers.setBooleanField(frame, "mbUltraHdrEnable", false); } catch (Throwable ignored) {}
            }
            if (hdrOptIn()) lastHdr = "拍摄条件不匹配，沿用 SDR";
        }
        gainMapRequested = hdr;
    }

    private static void installCrop(ClassLoader loader, Class<?> professional) throws ReflectiveOperationException {
        Class<?> characteristics = loader.loadClass(SDK + "producer.info.CameraCharacteristicsHelper");
        Method create = declared(professional, "createRequestTag", 6);
        XposedBridge.hookMethod(create, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object tag = p.getResult();
                if (tag == null || p.hasThrowable() || !maxPath() || !"before_take_picture".equals(p.args[3])) return;
                try {
                    Object raw = XposedHelpers.getObjectField(tag, "mRawValue");
                    if (!"jpg_max".equals(raw)) return;
                    int feature = intField(tag, "mApsDecisionFeatureType", 0);
                    applyGainMap(p.thisObject, tag, raw, p.args[3]);
                    Log.i(TAG, "R17 JPG MAX feature=" + feature + " gainMapRequested=" + gainMapRequested);
                    if (!fullQbc(feature)) return;
                    // Keep ApsProcessor.setCropSize from halving the 50MP frame.
                    XposedHelpers.setBooleanField(tag, "mbOutputSizeDownScaleEnable", false);
                    if (XposedHelpers.getObjectField(tag, "mFullSizeCrop") != null) return;
                    double ratio = 4.0 / 3.0;
                    try {
                        Object aps = XposedHelpers.getObjectField(tag, "mApsRequestTag");
                        Object picture = aps == null ? null : XposedHelpers.getObjectField(aps, "mPictureSize");
                        if (picture instanceof Size s && s.getWidth() > 0 && s.getHeight() > 0) {
                            ratio = (double) s.getWidth() / s.getHeight();
                        }
                    } catch (Throwable ignored) {
                        // The default 4:3 is what the 8192x6144 sensor mode offers.
                    }
                    Object crop = XposedHelpers.callStaticMethod(characteristics, "getCustomRawMaxSize",
                            p.args[0], ratio);
                    if (crop instanceof Size s && (s.getWidth() > 4096 || s.getHeight() > 3072)) {
                        XposedHelpers.setObjectField(tag, "mFullSizeCrop", crop);
                        CROPS.incrementAndGet();
                    }
                } catch (Throwable ignored) {
                    // Stock output size decision stands.
                }
            }
        });
    }
}
