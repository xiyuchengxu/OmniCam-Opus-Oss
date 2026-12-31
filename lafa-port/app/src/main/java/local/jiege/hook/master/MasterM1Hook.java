package local.jiege.hook.master;

import android.app.AndroidAppHelper;
import android.app.Application;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.hook.common.Symbols;
import local.jiege.master.MasterBaseline;
import local.jiege.master.MasterM1State;
import local.jiege.master.MasterProfile;
import local.jiege.master.MasterM1State.GateDecision;
import local.jiege.master.MasterM1State.SessionTracker;
import local.jiege.settings.DiagnosticsContract;
import local.jiege.settings.ModuleSettings;

/**
 * GT8 Pro Master Mode M1 experimental camera-process adapter.
 *
 * <p>Strictly obeys the 7-layer fail-closed gate in {@link MasterM1State}:
 * <ul>
 *   <li>Only active on the supported RMX5200 build when preferences, the KSU generation and the
 *       camera's own view of the selected POP, XPAN and HP files all match.</li>
 *   <li>Exposes {@code com.oplus.feature.master.mode.version = 2.0} (C1 minimal candidate) while
 *       pinning {@code hq.raw.support=0} and {@code master.mode.sat.support=0} (no 2.1, no parallel,
 *       no HybridRaw/RAW MAX, no SAT).</li>
 *   <li>Clones GT8 Pro's own {@code "professional"} capture &amp; preview sections in
 *       {@code oplus_camera_algo_switch_config} as {@code "master"} in memory (preserving
 *       {@code preview_rectify} and stock professional capture whitelist).</li>
 *   <li>Records live session, mode class ({@code wm.m0} vs {@code wm.j1}/{@code wm.u}), APS route,
 *       and observed JPEG callbacks. Saving to storage is outside the callback's scope.</li>
 * </ul>
 */
public final class MasterM1Hook {
    private static final String TAG = "GT8MasterM1";
    private static final File JIEGE_DIR = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final File STATE_MIRROR = new File(JIEGE_DIR, "gt8_master_m1_state");
    private static final File ROLLBACK_MARKER = new File(JIEGE_DIR, "gt8_master_m1_off");
    private static final File UNIT_CONFIG = new File("/odm/etc/camera/config/camera_unit_config");
    private static final File FEATURE_CONFIG = new File(UNIT_CONFIG.getParentFile(), "camera_unit_feature_config.protobuf");
    private static String checkedMirror;
    private static long checkedAt;
    private static volatile boolean installed;

    private static final String UPDATE_HELPER =
            "com.oplus.ocs.camera.consumer.apsAdapter.update.UpdateHelper";
    private static final String CAMERA_CONFIG = "com.oplus.camera.configure.CameraConfig";
    private static final SessionTracker TRACKER = new SessionTracker();
    private static final Map<Object, String> MODE_NAMES =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, UUID> PICTURE_SESSIONS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static volatile GateDecision cachedGate;
    private static volatile long gateCheckedElapsed;
    private static volatile boolean verifiedCamera;
    private static boolean lastRequested;
    private static volatile long injectedGeneration;

    private static volatile boolean updateHelperHooked;
    private static volatile boolean configFloatHooked;
    private static volatile boolean gateA0Hooked;
    private static boolean constructorHooked;
    private static boolean lifecycleHooked;
    private static boolean switchHooked;
    private static boolean sdkV1Hooked;
    private static boolean apsHooked;
    private static boolean captureStartHooked;
    private static boolean pictureCallbackHooked;
    private static boolean storageHooked;
    private static boolean presetsHooked;
    private static boolean repairHooked;
    private static boolean portraHooked;
    private static boolean previewHooked;
    private static boolean panelHooked;
    private static boolean filtersHooked;
    private static boolean formatsHooked;
    private static boolean liveHooked;
    private static boolean maxHooked;

    private MasterM1Hook() {}

    public static boolean active() {
        return installed && refreshGate(false).active();
    }

    public static boolean stylePanel() {
        return installed && refreshGate(false).stylePanel();
    }

    static boolean masterEntered() {
        return "wm.m0".equals(TRACKER.enteredClass());
    }

    static boolean masterPreview(String mode) {
        return TRACKER.masterPreview(mode);
    }

    public static boolean calibratedXpan(Object manager) {
        return previewHooked && MasterPreview.calibratedXpan(manager);
    }

    static void onMaxConfigured(boolean max) {
        if (!max) TRACKER.onMaxRouteCleared();
    }

    private static boolean matches(File file, String expected) {
        long length = file.length();
        if (length <= 0 || length > 100_000L) return false;
        try (FileInputStream in = new FileInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int total = 0;
            for (int n; (n = in.read(buffer)) > 0;) {
                if ((total += n) > length) return false;
                digest.update(buffer, 0, n);
            }
            if (total != length || expected.length() != 64) return false;
            int i = 0;
            for (byte b : digest.digest()) {
                if (Character.digit(expected.charAt(i++), 16) != ((b & 255) >>> 4)
                        || Character.digit(expected.charAt(i++), 16) != (b & 15)) return false;
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    /** GT8 zoom also uses version-specific camera fields, independently of the Master switch. */
    public static boolean compatibleCamera() {
        return verifiedCamera || compatibleCamera(AndroidAppHelper.currentApplication());
    }

    private static boolean compatibleCamera(Context context) {
        if (verifiedCamera) return true;
        if (context == null) return false;
        try {
            PackageInfo camera = context.getPackageManager().getPackageInfo(MasterBaseline.PROCESS, 0);
            if (MasterBaseline.compatible(Build.MODEL, Build.DEVICE, Build.DISPLAY,
                    camera.versionName, camera.getLongVersionCode())) {
                verifiedCamera = true;
                cachedGate = null;
            }
            return verifiedCamera;
        } catch (Exception e) {
            return false;
        }
    }

    static void warmCamera(Object modeOrContext) {
        if (verifiedCamera) return;
        Context ctx = null;
        if (modeOrContext instanceof Context direct) {
            ctx = direct;
        } else if (modeOrContext != null) {
            try {
                Object activity = XposedHelpers.getObjectField(modeOrContext, "Z0");
                if (activity instanceof Context host) ctx = host;
            } catch (Throwable ignored) {
                // Non-BaseMode receiver or host mock without Z0 falls back to Application below.
            }
        }
        if (ctx == null) {
            try {
                ctx = AndroidAppHelper.currentApplication();
            } catch (Throwable ignored) {
                // Host tests without Android runtime stay fail-closed.
            }
        }
        compatibleCamera(ctx);
    }

    public static synchronized GateDecision refreshGate(boolean force) {
        long now = SystemClock.elapsedRealtime();
        GateDecision prev = cachedGate;
        if (!force && prev != null && (verifiedCamera || !lastRequested) && now - gateCheckedElapsed < 400L) {
            return prev;
        }
        boolean settingOn = false;
        boolean styleOn = false;
        boolean popOn = false;
        boolean xpanOn = false;
        boolean hpOn = false;
        long requestedGeneration = 0;
        try {
            if (force) Settings.reloadNow();
            settingOn = Settings.get(ModuleSettings.GT8_MASTER_M1_ENABLE);
            styleOn = Settings.get(ModuleSettings.GT8_MASTER_M1_STYLE_PANEL);
            popOn = Settings.get(ModuleSettings.POP_MODE);
            xpanOn = Settings.get(ModuleSettings.XPAN_MODE);
            hpOn = Settings.get(ModuleSettings.HASSELBLAD_HP);
            requestedGeneration = Settings.masterGeneration();
        } catch (Throwable error) {
            // Unreadable settings fail closed.
            settingOn = false;
        }
        lastRequested = settingOn;
        boolean rollback = settingOn && ROLLBACK_MARKER.exists();
        long unitLen = settingOn && UNIT_CONFIG.isFile() ? UNIT_CONFIG.length() : -1L;
        String mirror = settingOn || force ? readSmallText(STATE_MIRROR) : "";
        boolean compatible = !settingOn || verifiedCamera || compatibleCamera(AndroidAppHelper.currentApplication());
        GateDecision next = MasterM1State.evaluateGate(
                compatible, settingOn, styleOn, new MasterProfile(popOn, xpanOn, hpOn), rollback, unitLen, mirror);
        if (next.active() && !(updateHelperHooked && configFloatHooked && gateA0Hooked)) {
            next = GateDecision.inactive(next.generation(), "大师配置或版本接口未就绪，请核对相机版本");
        } else if (next.active()) {
            next = MasterM1State.checkGeneration(next, requestedGeneration, injectedGeneration);
        }
        // KSU sees init's mounts. Check the camera namespace on injection and on a new receipt.
        if (next.active() && (force || !mirror.equals(checkedMirror) || now - checkedAt >= 10_000L)) {
            var receipt = MasterM1State.parseRootMirror(mirror);
            if (!matches(UNIT_CONFIG, receipt.unitSha()) || !matches(FEATURE_CONFIG, receipt.featSha())) {
                checkedMirror = null;
                next = GateDecision.inactive(next.generation(), "相机进程配置与 KSU 回执不一致，请重开相机");
            } else {
                checkedMirror = mirror;
                checkedAt = now;
            }
        }
        cachedGate = next;
        gateCheckedElapsed = now;
        if (previewHooked && next.active() && next.previewLmt()) MasterPreview.warm();
        if (next.active() != (prev != null && prev.active())) {
            Log.i(TAG, "gate transition -> active=" + next.active()
                    + " gen=" + next.generation() + " reason=" + next.reason());
            if (maxHooked) Gt8JpgMax.onGate(next.active());
        }
        return next;
    }

    public static void installCamera(ClassLoader classLoader) {
        updateHelperHooked = optional("UpdateHelper config patch", () -> {
            Class<?> helper = XposedHelpers.findClass(UPDATE_HELPER, classLoader);
            XposedHelpers.findAndHookMethod(helper, "getValidConfigData",
                    Context.class, String.class, new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            onValidConfigData(param);
                        }
                    });
        });

        configFloatHooked = optional("CameraConfig.j float gate", () -> {
            Class<?> config = XposedHelpers.findClass(CAMERA_CONFIG, classLoader);
            Method m = config.getDeclaredMethod("j", String.class, boolean.class);
            m.setAccessible(true);
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable() || param.args.length == 0 || !MasterBaseline.VERSION_KEY.equals(param.args[0])) return;
                    GateDecision gate = refreshGate(false);
                    if (gate.active()) {
                        injectedGeneration = gate.generation();
                        param.setResult(MasterM1State.VERSION_FLOAT);
                        TRACKER.onVersionRead(MasterM1State.VERSION_FLOAT);
                    } else if (param.getResult() instanceof Number n) {
                        TRACKER.onVersionRead(n.floatValue());
                    }
                }
            });
        });

        gateA0Hooked = optional("pa.s0.a0 fail-closed guard", () -> {
            Class<?> gateCls = XposedHelpers.findClass("pa.s0", classLoader);
            Method a0 = gateCls.getDeclaredMethod("a0");
            a0.setAccessible(true);
            XposedBridge.hookMethod(a0, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    GateDecision gate = refreshGate(false);
                    if (injectedGeneration != 0 && !gate.active() && Boolean.TRUE.equals(param.getResult())) {
                        param.setResult(Boolean.FALSE);
                    }
                }
            });
        });

        installed = true;
        optional("Master native looks", () -> Gt8MasterLooks.install(classLoader));
        filtersHooked = optional("Master filter presenters", () -> Gt8MasterFilters.install(classLoader));
        formatsHooked = optional("Master format safety", () -> Gt8MasterCapture.install(classLoader, TRACKER));
        liveHooked = formatsHooked && optional("Master live photo", () -> Gt8MasterLive.install(classLoader));
        presetsHooked = optional("Master preset memory", () -> Gt8PresetBridge.install(classLoader));
        optional("Master recipe import", () -> MasterRecipeImport.install(classLoader));
        repairHooked = optional("Master preset list", () -> Gt8MasterExtras.installPresetRepair(classLoader));
        portraHooked = optional("Master Portra", () -> Gt8MasterExtras.install(classLoader));
        previewHooked = optional("Master preview calibration", () -> MasterPreview.install(classLoader));
        panelHooked = optional("Master effect layout", () -> MasterPanelLayout.install(classLoader));
        Symbols symbols = Symbols.get();
        if (symbols.has("BaseMode")) {
            constructorHooked = optional("BaseMode ctor telemetry", () ->
                    XposedBridge.hookAllConstructors(symbols.cls("BaseMode"), new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam p) {
                            if (p.args.length == 0 || !(p.args[0] instanceof String name)) return;
                            MODE_NAMES.put(p.thisObject, name);
                            TRACKER.onFactory(name, p.thisObject.getClass().getName());
                        }
                    }));

            lifecycleHooked = optional("BaseMode.onStart telemetry", () -> {
                Method onStart = symbols.cls("BaseMode").getDeclaredMethod("onStart");
                onStart.setAccessible(true);
                XposedBridge.hookMethod(onStart, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        TRACKER.onStarting(MODE_NAMES.get(p.thisObject), p.thisObject.getClass().getName());
                    }
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        if (p.hasThrowable()) {
                            TRACKER.onModeSwitch();
                            return;
                        }
                        TRACKER.onEntered(MODE_NAMES.get(p.thisObject),
                                p.thisObject.getClass().getName());
                    }
                });
            });
        }

        if (symbols.has("ModeSwitch.switch")) {
            switchHooked = optional("ModeSwitch telemetry", () ->
                    XposedBridge.hookMethod(symbols.method("ModeSwitch.switch"), new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            if (p.args.length >= 2 && p.args[1] instanceof String to && !to.equals(p.args[0])) {
                                TRACKER.onModeSwitch();
                                Gt8JpgHdr.onModeSwitch();
                                if (maxHooked) Gt8JpgMax.onModeSwitch();
                            }
                        }
                    }));
        }

        sdkV1Hooked = optional("CameraConfigHelper.isSupportMasterModeV1 telemetry", () -> {
            Class<?> helper = XposedHelpers.findClass(
                    "com.oplus.ocs.camera.producer.info.CameraConfigHelper", classLoader);
            Method m = helper.getDeclaredMethod("isSupportMasterModeV1");
            m.setAccessible(true);
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (p.getResult() instanceof Boolean b) TRACKER.onSdkV1(b);
                }
            });
        });

        apsHooked = optional("ApsDataConvert.getApsModeName telemetry", () -> {
            Class<?> conv = XposedHelpers.findClass(
                    "com.oplus.ocs.camera.consumer.ApsDataConvert", classLoader);
            Method m = conv.getDeclaredMethod("getApsModeName", String.class, int.class);
            m.setAccessible(true);
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (p.args.length >= 2 && p.args[0] instanceof String key
                            && p.args[1] instanceof Integer camId
                            && p.getResult() instanceof String route) {
                        TRACKER.onApsRoute(key, camId, route);
                    }
                }
            });
        });

        // R9 JPG MAX is installed AFTER the APS route telemetry above. Xposed runs the later hook's
        // afterHookedMethod first, so the telemetry sees the same route that the SDK will use.
        maxHooked = optional("Master JPG MAX", () -> Gt8JpgMax.install(classLoader));
        optional("Master JPEG ProXDR", () -> Gt8JpgHdr.install(classLoader));

        captureStartHooked = optional("CaptureProcessor.k telemetry", () -> {
            String name = "com.oplus.camera.module.processor.captureprocessor.CaptureProcessor";
            Class<?> cp = XposedHelpers.findClass(name, classLoader);
            Method capture = cp.getDeclaredMethod("k", XposedHelpers.findClass(name + "$i", classLoader),
                    boolean.class);
            if (capture.getReturnType() != long.class) throw new NoSuchMethodException("CaptureProcessor.k");
            XposedBridge.hookMethod(capture, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    UUID session = TRACKER.session();
                    if (session != null) {
                        p.setObjectExtra(TAG, session);
                        p.setObjectExtra("gt8.shutterWall", System.currentTimeMillis());
                    }
                }
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    // On 7.006.424 the failure sentinel is -1. The request counter can start at zero.
                    if (!p.hasThrowable() && p.getResult() instanceof Long id && id >= 0
                            && p.getObjectExtra(TAG) instanceof UUID session
                            && p.getObjectExtra("gt8.shutterWall") instanceof Long wall) {
                        TRACKER.onCaptureStarted(session, wall);
                    }
                }
            });
        });

        pictureCallbackHooked = optional("CameraPictureImage JPEG telemetry", () -> {
            Class<?> callback = XposedHelpers.findClass(
                    "com.oplus.camera.aps.service.ApsService$CameraPictureCallbackImpl", classLoader);
            Class<?> picture = XposedHelpers.findClass(
                    "com.oplus.ocs.camera.CameraPictureCallback$CameraPictureImage", classLoader);
            Method received = callback.getDeclaredMethod("onImageReceived", picture);
            Method image = picture.getDeclaredMethod("getImage");
            Method source = picture.getDeclaredMethod("getSourceType");
            Method format = picture.getDeclaredMethod("getFormat");
            if (image.getReturnType() != byte[].class || source.getReturnType() != int.class
                    || format.getReturnType() != int.class) throw new NoSuchMethodException("CameraPictureImage");

            // Observe the existing getter call. Do not request a second copy of the image or
            // read arbitrary byte[] fields (which could hold a thumbnail or a metadata block).
            XposedBridge.hookMethod(image, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (p.hasThrowable() || !(p.getResult() instanceof byte[] bytes)) return;
                    UUID session = PICTURE_SESSIONS.remove(p.thisObject);
                    if (session != null && session.equals(TRACKER.pendingSession())) {
                        TRACKER.onImageReceived(session, bytes);
                        if (maxHooked) Gt8JpgMax.onCandidateJpeg(bytes);
                    }
                }
            });
            XposedBridge.hookMethod(received, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    UUID session = TRACKER.pendingSession();
                    Object frame = p.args[0];
                    if (session == null || frame == null) return;
                    try {
                        if (MasterM1State.candidateImage((int) source.invoke(frame), (int) format.invoke(frame))) {
                            PICTURE_SESSIONS.put(frame, session);
                        }
                    } catch (ReflectiveOperationException ignored) {
                        // An unobservable frame stays unconfirmed.
                    }
                }
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (p.hasThrowable()) PICTURE_SESSIONS.remove(p.args[0]);
                }
            });
        });

        if (symbols.has("Storage.updateImage")) {
            storageHooked = optional("Storage.updateImage telemetry", () ->
                    observeStorage(symbols.method("Storage.updateImage")));
        }
        Log.i(TAG, coverage());
    }

    /** CameraPicture field names verified against 7.006.424. Never read the path, URI,
     *  EXIF or picture data. updateQuick is deliberately excluded. */
    private static void observeStorage(Method updateImage) throws ReflectiveOperationException {
        Class<?> picture = updateImage.getReturnType();
        if (!"com.oplus.camera.picturestore.CameraPicture".equals(picture.getName()))
            throw new NoSuchMethodException("Storage.updateImage");
        Field mode = picture.getField("o");
        Field format = picture.getField("n");
        Field date = picture.getField("q");
        Field width = picture.getField("w");
        Field height = picture.getField("x");
        if (mode.getType() != String.class || format.getType() != String.class || date.getType() != long.class
                || width.getType() != int.class || height.getType() != int.class)
            throw new NoSuchFieldException("CameraPicture");
        XposedBridge.hookMethod(updateImage, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                UUID session = TRACKER.session();
                if (session != null && verifiedCamera) p.setObjectExtra(TAG, session);
            }
            @Override protected void afterHookedMethod(MethodHookParam p) throws IllegalAccessException {
                if (p.hasThrowable() || p.getResult() == null || !(p.getObjectExtra(TAG) instanceof UUID session)) return;
                Object frame = p.getResult();
                if (formatsHooked) Gt8MasterCapture.onStorage(session, (String) mode.get(frame),
                        (String) format.get(frame), date.getLong(frame), width.getInt(frame), height.getInt(frame));
                TRACKER.onStorage(session, (String) mode.get(frame), (String) format.get(frame),
                        date.getLong(frame), System.currentTimeMillis(), width.getInt(frame), height.getInt(frame));
            }
        });
    }

    private static void onValidConfigData(XC_MethodHook.MethodHookParam param) {
        if (param.hasThrowable() || param.args.length < 2 || !(param.args[1] instanceof String path)
                || !configFloatHooked || !gateA0Hooked) return;
        String file = new File(path).getName();
        if (!MasterM1Config.supports(file)) return;
        if (param.args[0] instanceof Context context) compatibleCamera(context);
        GateDecision gate = refreshGate(true);
        if (!gate.active() || !(param.getResult() instanceof String raw)) return;
        try {
            String patched = MasterM1Config.patch(file, raw, gate.stylePanel(),
                    Boolean.TRUE.equals(param.getObjectExtra(MasterM1Config.XPAN_PAIR)));
            if (patched == null) return;
            injectedGeneration = gate.generation();
            param.setResult(patched);
            boolean algo = MasterM1Config.ALGO.equals(file);
            TRACKER.onConfigPatched(!algo, algo);
            Log.i(TAG, "M1 config " + file + " gen=" + gate.generation());
        } catch (Exception error) {
            Log.e(TAG, "cannot prepare M1 config " + file, error);
        }
    }

    public static Bundle call(ClassLoader loader, Application app, String arg, Bundle input) {
        if (app == null || !"com.oplus.camera".equals(app.getPackageName()) || input == null
                || !"status".equals(input.getString(DiagnosticsContract.M1_ACTION))
                || (arg != null && !"com.oplus.camera".equals(arg))
                || !"com.oplus.camera".equals(input.getString(DiagnosticsContract.M1_PACKAGE))) {
            Bundle err = new Bundle();
            err.putString(DiagnosticsContract.M1_ERROR, "非法 M1 回执查询");
            return err;
        }
        GateDecision gate = refreshGate(true);
        Bundle out = new Bundle();
        out.putBoolean(DiagnosticsContract.M1_ACTIVE, gate.active());
        out.putString(DiagnosticsContract.M1_REASON, gate.reason());
        out.putLong(DiagnosticsContract.M1_GENERATION, gate.generation());
        synchronized (TRACKER) {
            UUID sid = TRACKER.session();
            if (sid != null) out.putString(DiagnosticsContract.M1_SESSION, sid.toString());
            out.putLong(DiagnosticsContract.M1_SERIAL, TRACKER.serial());
            if (TRACKER.factoryClass() != null) {
                out.putString(DiagnosticsContract.M1_FACTORY, TRACKER.factoryClass());
            }
            if (TRACKER.enteredClass() != null) {
                out.putString(DiagnosticsContract.M1_ENTERED, TRACKER.enteredClass());
            }
            if (TRACKER.apsRoute() != null) {
                out.putString(DiagnosticsContract.M1_APS_ROUTE, TRACKER.apsRoute());
            }
            out.putInt(DiagnosticsContract.M1_CAMERA_ID, TRACKER.cameraId());
            Float ver = TRACKER.versionRead();
            if (ver != null) out.putFloat(DiagnosticsContract.M1_VERSION, ver);
            Boolean v1 = TRACKER.sdkV1();
            if (v1 != null) out.putBoolean(DiagnosticsContract.M1_SDK_V1, v1);
            out.putInt(DiagnosticsContract.M1_CAPTURES, TRACKER.captureCount());
            out.putBoolean(DiagnosticsContract.M1_JPG_COMPLETE, TRACKER.jpgComplete());
            out.putLong(DiagnosticsContract.M1_LAST_BYTES, TRACKER.lastBytes());
            out.putBoolean(DiagnosticsContract.M1_DRAINED, TRACKER.drained());
            out.putBoolean(DiagnosticsContract.M1_STORAGE_OBSERVED, TRACKER.storageObserved());
            out.putString(DiagnosticsContract.M1_SUMMARY, TRACKER.summary(gate, coverage()));
        }
        return out;
    }

    private static String coverage() {
        return "hooks: cfg=" + updateHelperHooked + " float=" + configFloatHooked
                + " gate=" + gateA0Hooked + " enter=" + lifecycleHooked
                + " aps=" + apsHooked + " sdkV1=" + sdkV1Hooked
                + " cap=" + captureStartHooked + "/" + pictureCallbackHooked
                + " store=" + storageHooked
                + " ctor=" + constructorHooked + " sw=" + switchHooked
                + "\n预设记忆=" + presetsHooked + " · 列表补全=" + repairHooked + " · 和光=" + portraHooked
                + "\n风格预设=" + Gt8PresetRecovery.status()
                + "\n大师滤镜=" + (filtersHooked ? Gt8MasterFilters.status() : "接口未就绪")
                + "\n大师格式=" + (formatsHooked ? Gt8MasterCapture.status() : "接口未就绪，请只用 JPG")
                + "\nJPG MAX=" + (maxHooked ? Gt8JpgMax.status() : "接口未就绪")
                + "\n大师实况=" + (liveHooked ? Gt8MasterLive.status() : "接口未就绪")
                + "\n基础调节面板=" + (panelHooked ? MasterPanelLayout.status() : "接口未就绪")
                + "\n大师取景校准=" + (previewHooked ? MasterPreview.status() : "接口未就绪");
    }

    private static String readSmallText(File file) {
        if (!file.isFile() || !file.canRead()) return "";
        long len = file.length();
        if (len <= 0 || len > 4096) return "";
        byte[] buf = new byte[(int) len];
        int off = 0;
        try (FileInputStream in = new FileInputStream(file)) {
            while (off < buf.length) {
                int r = in.read(buf, off, buf.length - off);
                if (r <= 0) break;
                off += r;
            }
            return new String(buf, 0, off, StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean optional(String name, Installer installer) {
        try {
            installer.install();
            return true;
        } catch (Throwable error) {
            Log.optional(TAG, name, error);
            return false;
        }
    }

    private interface Installer { void install() throws Throwable; }
}
