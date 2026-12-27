package local.jiege.hook.natural;

import android.hardware.camera2.CaptureRequest;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.hook.pop.PopGate;
import local.jiege.settings.ModuleSettings;

/**
 * "Natural photo mode": keeps two files under files/jiege/natural in step with the settings, and
 * nothing else. The native side (natural_mode.cpp) reads them when the camera algorithms start a
 * capture, so a change applies to the next photo.
 *
 *   conf_tuning_params.json  stock tuning json with the selected features zeroed; absent = stock
 *   soften                   guided-filter eps of the normal-photo tone transfer; absent = stock
 */
public final class NaturalMode {
    private static final String TAG = "NaturalMode";
    private static final boolean LAFA = "RMX5200".equals(android.os.Build.MODEL)
        || "RE6030L1".equals(android.os.Build.DEVICE);
    private static final String STOCK_JSON = "/odm/etc/camera/conf_tuning_params.json";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege/natural");
    private static final long CHECK_INTERVAL_MS = 500;
    private static final long RETRY_INTERVAL_MS = 30_000;
    /** eps range of the soften slider: 0 % is the stock value, 100 % the softest setting. */
    private static final double EPS_STOCK = 1e-7;
    private static final double EPS_SOFTEST = 1e-3;

    private static long checkedAt = -1;
    /** No configuration has been checked in this process yet. */
    private static String appliedConfig;
    private static String appliedSoften;
    /** 失败退避：同一个 wanted 失败后 30 秒内不再重试，避免 500ms 一次重读+解析+打堆栈。 */
    private static String failedConfig;
    private static long failedConfigAt;
    private static native void setSoftenMode(boolean enabled);
    private static native void installToningHooks(boolean sunset, boolean ldr);
    private static native void setToningOff(boolean sunset, boolean ldr);
    private static native void installPhotoDetail();
    private static native void setPhotoDetail(boolean tele, int soften);
    private static boolean sunsetOff;
    private static boolean ldrOff;
    /** Temporary: scan this process for the decrypted decision configs (25MP investigation). */
    private static native int nativeScanPlaintext();
    private static native String nativeProbeSymbols();

    private NaturalMode() {}

    public static void installCamera(ClassLoader classLoader) {
        ROOT.mkdirs();
        Log.guard(TAG, "soften mode isolation", () -> XposedBridge.hookMethod(
            local.jiege.hook.common.Symbols.get().method("ModeSwitch.switch"), new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    String to = (String) param.args[1];
                    if (to != null && !to.isEmpty()) {
                        setSoftenMode(!"professional".equals(to) && !"gr".equals(to));
                        if (!"common".equals(to)) {
                            updateToning(false, false);
                            if (LAFA) setPhotoDetail(false, 0);
                        }
                    }
                }
            }));
        Log.guard(TAG, "settings sync", () -> XposedBridge.hookAllMethods(CaptureRequest.Builder.class, "build",
            new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    sync();
                }
            }));
        if (Settings.get(ModuleSettings.NATURAL_MODE)) {
            boolean sunset = Settings.get(ModuleSettings.NATURAL_NO_SUNSET);
            boolean ldr = Settings.get(ModuleSettings.NATURAL_NO_LDR);
            boolean detail = LAFA && (Settings.get(ModuleSettings.NATURAL_NO_TELE_CONTRAST)
                || Settings.getInt(ModuleSettings.NATURAL_SOFTEN) > 0);
            if (sunset || ldr || detail) {
                Log.guard(TAG, "toning capture scope",
                    () -> installToningCaptureHook(classLoader, sunset, ldr, detail));
            }
            if (Settings.get(ModuleSettings.NATURAL_NO_TELE_SR)) {
                Log.guard(TAG, "AI telescope zoom", NaturalTeleSr::install);
            }
        }
        if (new File(ROOT.getParentFile(), "decision_log").isFile()) {
            Log.guard(TAG, "decision log", () -> hookDecisionLog(classLoader));
        }
        // POP master switch: one shared gate with ModuleEntry (see PopGate). With POP off the
        // module also drops POP's config layers, so the support flag must answer false — otherwise
        // the mode library puts the retroCamera row back and entering it opens a mode whose configs
        // are gone (frozen viewfinder). An unreadable settings mirror counts as not ready, not as on.
        if (PopGate.enabled()) {
            installPopProbe(classLoader);
        } else {
            String reason = PopGate.reason();
            if ("off".equals(reason)) Log.i(TAG, "POP switch off: support probe not installed");
            else Log.i(TAG, "POP not ready (" + reason + "): support probe not installed");
        }
        Log.i(TAG, "installed");
    }

    /**
     * POP (retroCamera) probe — temporary, see docs/HANDOFF.md §8.9 and artifacts/pop/README.md.
     *
     * <p>Four things are needed on top of the three config layers: the app-side support flag, the
     * binary torch-config bit that makes gl.o build the inverse-mask shader, the APS capture-mode
     * alias, and a retry for the UI runnable that runs before RetroCameraUI exists.
     */
    private static void installPopProbe(ClassLoader classLoader) {
        Log.guard(TAG, "pop support flag", () -> {
            Class<?> config = XposedHelpers.findClass("com.oplus.camera.configure.CameraConfig", classLoader);
            XposedBridge.hookAllMethods(config, "getConfigBooleanValue", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args.length > 0 && param.args[0] instanceof String
                        && ((String) param.args[0]).contains("retro.camera.support")) {
                        param.setResult(Boolean.TRUE);
                    }
                }
            });
        });
        Log.guard(TAG, "pop inverse mask bit", () -> {
            Class<?> config = XposedHelpers.findClass("com.oplus.camera.configure.CameraConfig", classLoader);
            XposedBridge.hookAllMethods(config, "v", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args.length == 2 && param.args[0] instanceof String
                        && "com.oplus.feature.colorful.screen.torch.config".equals(param.args[0])) {
                        String value = String.valueOf(param.getResult());
                        int bits;
                        try {
                            bits = Integer.parseInt(value, 2);
                        } catch (Throwable bad) {
                            bits = 0;
                        }
                        // must stay a *binary* string: the camera parses it with radix 2
                        param.setResult(Integer.toBinaryString(bits | 4));
                    }
                }
            });
        });
        Log.guard(TAG, "pop aps mode alias", () -> {
            Class<?> convert = XposedHelpers.findClass("com.oplus.ocs.camera.consumer.ApsDataConvert", classLoader);
            XposedBridge.hookAllMethods(convert, "getApsFeatureName", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if ("retroCamera".equals(param.getResult())) param.setResult("common");
                }
            });
        });
        Log.guard(TAG, "pop ui runnable retry", () -> {
            Class<?> runnable = XposedHelpers.findClass("cp.b", classLoader);
            XposedBridge.hookAllMethods(runnable, "run", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object target = XposedHelpers.getObjectField(param.thisObject, "b");
                        if (target == null || !"xq.f0".equals(target.getClass().getName())) return;
                        if (XposedHelpers.getObjectField(target, "f") != null) return;
                        Object seen = XposedHelpers.getAdditionalInstanceField(param.thisObject, "popRetry");
                        int count = seen instanceof Integer ? (Integer) seen : 0;
                        if (count < 20) {
                            XposedHelpers.setAdditionalInstanceField(param.thisObject, "popRetry", count + 1);
                            new android.os.Handler(android.os.Looper.getMainLooper())
                                .postDelayed((Runnable) param.thisObject, 100);
                        }
                        param.setResult(null);
                    } catch (Throwable ignored) {
                        // field layout changed: let the original run
                    }
                }
            });
        });
        // Which preview capabilities does the retro mode report? The filter pipeline picks its texture
        // format from func_support_preview_hdr, so this table is the place where POP differs.
        Log.guard(TAG, "pop support function probe", () -> {
            final java.util.Set<String> seen = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
            Class<?> baseMode = XposedHelpers.findClass("com.oplus.camera.module.BaseMode", classLoader);
            XposedBridge.hookAllMethods(baseMode, "getSupportFunction", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args.length != 1 || !(param.args[0] instanceof String)) return;
                    String name = (String) param.args[0];
                    // Force the 10-bit preview path in the retro mode while files/jiege/pop_hdr exists:
                    // the effect processor picks RGBA8 (no data space) when this reports false, and the
                    // film filter cannot render on that texture.
                    if (("key_support_hdr_upper_transform".equals(name) || "func_support_preview_hdr".equals(name))
                        && "um.o1".equals(param.thisObject.getClass().getName())
                        && new File(ROOT.getParentFile(), "pop_hdr").exists()) {
                        param.setResult(Boolean.TRUE);
                        if (seen.add("forced|" + name)) Log.i(TAG, "pop support forced " + name + " = true");
                    }
                    if (!name.contains("hdr") && !name.contains("lut") && !name.contains("render")
                        && !name.contains("filter") && !name.contains("effect")) return;
                    String mode = local.jiege.hook.common.ModeName.of(param.thisObject);
                    if (!seen.add(mode + "|" + name + "|" + param.getResult())) return;
                    Log.i(TAG, "pop support " + mode + " " + name + " = " + param.getResult());
                }
            });
            // The meishe (IPU) engine refuses to draw when the effect request describes the preview
            // buffer as 8-bit with no colour space: "Unmatched input and output buffer settings,
            // inputTex colorPrimaries: 0 ... outputTex colorPrimaries: -1". The retro mode reports
            // func_support_preview_hdr = false, so zf.g.run() builds exactly that request while the
            // buffers are the same ones photo mode describes as RGB10_A2 / BT2020. Force the working
            // pair on the request only (marker files/jiege/pop_fmt) — the mode's support functions
            // stay untouched, so the plain viewfinder path is not switched to HDR.
            Class<?> request = XposedHelpers.findClass(
                "com.oplus.camera.filter.texturepreview.TexturePreviewRequest", classLoader);
            XC_MethodHook forceFormat = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args.length != 1 || !(param.args[0] instanceof Integer)) return;
                    try {
                        if (!"retroCamera".equals(XposedHelpers.getObjectField(param.thisObject, "mCapModeName"))) return;
                    } catch (Throwable ignored) {
                        return;
                    }
                    boolean format = "setTextureFormat".equals(param.method.getName());
                    param.args[0] = format ? 32857 : 168427520;
                }
            };
            XposedBridge.hookAllMethods(request, "setTextureFormat", forceFormat);
            XposedBridge.hookAllMethods(request, "setTextureDataSpace", forceFormat);
        });
        PopTrace.install(classLoader, new File(ROOT.getParentFile(), "pop_trace"));
        // Round 54 (Zeku, 11-06): the viewfinder used to be redirected to *_preview.bin copies
        // (PopPreviewSplit) so the still tables could be calibrated separately. That split is
        // gone: every POP filter now reads one pre-composed table on all three paths, like Muse.
        // Rollback: put PopPreviewSplit.install(classLoader) back here, re-add the *_preview.bin
        // copies from artifacts/pop/color_unify/before/ and restore the split LUT set.
        PopLutUnify.install(classLoader);
        // 流光 is now the stock Meishe LightFlow effect from the Opus-patched libmsnativefilter.so
        // mounted by the module; the old app-side PopGlow overlay is retired to avoid doubling it.
    }

    /**
     * Diagnostic: one line per changed preview decision, so the 25MP unlock can be judged from
     * captureMode / algo list instead of the saved resolution.
     */
    private static void hookDecisionLog(ClassLoader classLoader) {
        Class<?> client = XposedHelpers.findClass("com.oplus.ocs.camera.consumer.apsAdapter.APSClient", classLoader);
        Class<?> resultType = XposedHelpers.findClass(
            "com.oplus.ocs.camera.consumer.apsAdapter.adapter.ApsAdapterDecision$DecisionResult", classLoader);
        XposedBridge.hookAllMethods(client, "fillDecisionResult", new XC_MethodHook() {
            private String last = "";
            @Override protected void afterHookedMethod(MethodHookParam param) {
                Object result = param.args[1];
                if (result == null || !resultType.isInstance(result)) return;
                try {
                    String desc = "mode=" + XposedHelpers.getObjectField(result, "mCaptureMode")
                        + " apsMode=" + XposedHelpers.getIntField(result, "mApsCameraMode")
                        + " condition=" + XposedHelpers.getObjectField(result, "m25mDecisionCondition")
                        + " remosaic=" + XposedHelpers.getIntField(result, "mRemosaicType")
                        + " triggerHD=" + XposedHelpers.getIntField(result, "mTriggerHighDefinition")
                        + " algos=" + java.util.Arrays.toString((String[]) XposedHelpers.getObjectField(result, "mApsAlgoFlag"));
                    if (!desc.equals(last)) {
                        last = desc;
                        Log.i(TAG, "decision " + desc);
                    }
                } catch (Throwable ignored) {
                    // field names differ on another build
                }
            }
        });
    }

    /** Brings the two files up to date with the settings; cheap, at most twice a second. */
    private static synchronized void sync() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (checkedAt >= 0 && now - checkedAt < CHECK_INTERVAL_MS) return;
        checkedAt = now;
        boolean on = Settings.get(ModuleSettings.NATURAL_MODE);
        syncConfig(on && Settings.get(ModuleSettings.NATURAL_NO_AI_DETAIL), on && Settings.get(ModuleSettings.NATURAL_NO_LCE));
        syncSoften(on && !LAFA ? Settings.getInt(ModuleSettings.NATURAL_SOFTEN) : 0);
    }

    private static void installToningCaptureHook(ClassLoader loader, boolean sunset, boolean ldr, boolean detail) {
        String sdk = "com.oplus.ocs.camera.";
        Class<?> tagType = XposedHelpers.findClass(sdk + "common.util.CameraRequestTag", loader);
        java.lang.reflect.Field mode = XposedHelpers.findField(tagType, "mCaptureMode");
        XposedHelpers.findAndHookMethod(sdk + "consumer.ApsProcessor", loader, "createMetaItemInfo", tagType,
            new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws IllegalAccessException {
                    Object tag = param.args[0];
                    boolean photo = tag != null && "photo_mode".equals(mode.get(tag))
                        && Settings.get(ModuleSettings.NATURAL_MODE);
                    updateToning(photo && sunset && Settings.get(ModuleSettings.NATURAL_NO_SUNSET),
                        photo && ldr && Settings.get(ModuleSettings.NATURAL_NO_LDR));
                    if (detail) {
                        setPhotoDetail(photo && Settings.get(ModuleSettings.NATURAL_NO_TELE_CONTRAST),
                            photo ? Settings.getInt(ModuleSettings.NATURAL_SOFTEN) : 0);
                    }
                }
            });
        if (sunset || ldr) installToningHooks(sunset, ldr);
        if (detail) installPhotoDetail();
    }

    private static synchronized void updateToning(boolean sunset, boolean ldr) {
        if (sunset == sunsetOff && ldr == ldrOff) return;
        setToningOff(sunset, ldr);
        if (sunset != sunsetOff) Log.i(TAG, "sunset tuning " + (sunset ? "off (photo)" : "stock"));
        if (ldr != ldrOff) Log.i(TAG, "LDR enhancement " + (ldr ? "off (photo)" : "stock"));
        sunsetOff = sunset;
        ldrOff = ldr;
    }

    private static void syncConfig(boolean noAiDetail, boolean noLce) {
        String wanted = noAiDetail || noLce ? "ai=" + noAiDetail + ",lce=" + noLce : "";
        if (wanted.equals(appliedConfig)) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (wanted.equals(failedConfig) && now - failedConfigAt < RETRY_INTERVAL_MS) return;
        File target = new File(ROOT, "conf_tuning_params.json");
        try {
            if (wanted.isEmpty()) {
                Files.deleteIfExists(target.toPath());
            } else {
                write(target, NaturalConfig.apply(read(new File(STOCK_JSON)), noAiDetail, noLce));
            }
            appliedConfig = wanted;
            failedConfig = null;
            Log.i(TAG, "tuning json: " + (wanted.isEmpty() ? "stock" : wanted));
        } catch (Exception error) {
            Log.e(TAG, "tuning json", error);
            target.delete();
            appliedConfig = null;
            failedConfig = wanted;
            failedConfigAt = now;
        }
    }

    private static void syncSoften(int percent) {
        String wanted = percent <= 0 ? "" : String.format(Locale.ROOT, "%.3e", epsFor(percent));
        if (wanted.equals(appliedSoften)) return;
        File target = new File(ROOT, "soften");
        try {
            if (wanted.isEmpty()) {
                Files.deleteIfExists(target.toPath());
            } else {
                write(target, wanted);
            }
            appliedSoften = wanted;
            Log.i(TAG, "soften " + percent + "%, eps " + (wanted.isEmpty() ? "stock" : wanted));
        } catch (IOException error) {
            Log.e(TAG, "soften", error);
            target.delete();
            appliedSoften = null;
        }
    }

    /** Log-interpolated eps for 1..100 %. */
    private static double epsFor(int percent) {
        double t = Math.min(100, percent) / 100.0;
        double logStock = Math.log10(EPS_STOCK);
        return Math.pow(10, logStock + t * (Math.log10(EPS_SOFTEST) - logStock));
    }

    private static String read(File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** Replaces the file atomically so the native reader never sees a partial write. */
    private static void write(File target, String content) throws IOException {
        File tmp = new File(target.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
        if (!tmp.renameTo(target)) throw new IOException("rename " + tmp);
    }
}
