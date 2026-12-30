package local.jiege.hook.preview;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.hook.common.Symbols;
import local.jiege.hook.master.MasterM1Hook;
import local.jiege.settings.ModuleSettings;

/** OPUS viewfinder HDR, scoped to the camera's own preview surface and texture transform. */
public final class ViewfinderHdr {
    private static final String TAG = "ViewfinderHdr";
    private static final int TYPE_MASK = 0xFFFF0000;
    private static final int TYPE_HDR_EDR = 8 << 16;
    private static final int TYPE_HDR_IMAGE = 1 << 16;

    // The 7.006.424 XPAN surface otherwise asks the display for 5x SDR white.
    private static final float XPAN_LIMIT = 1.2f;
    private static volatile boolean limitXpan;
    private static volatile boolean xpan;
    private static Field threshold;
    private static float stock;

    private ViewfinderHdr() {}

    // On a direct launch the mode watcher may publish the mode after the first
    // HDR transaction. The preview controller already has the actual BaseMode.
    private static boolean isXpan(Object control) {
        if (!limitXpan || !MasterM1Hook.compatibleCamera()) return false;
        try {
            Object mode = XposedHelpers.callMethod(control, "b");
            if (mode != null && XposedHelpers.getObjectField(mode, "U0") instanceof String name
                    && !name.isEmpty()) return "xpan".equals(name);
        } catch (Throwable ignored) {
            // No active mode between two preview surfaces.
        }
        return xpan;
    }

    public static synchronized void onMode(String mode) {
        if (!limitXpan) return;
        xpan = "xpan".equals(mode);
        if (threshold != null) {
            try {
                threshold.setFloat(null, xpan ? stock : Float.NEGATIVE_INFINITY);
            } catch (IllegalAccessException e) {
                Log.e(TAG, "preview tolerance", e);
            }
        }
    }

    public static void installCamera() {
        installCamera(false);
    }

    public static void installCamera(boolean gt8) {
        boolean boost = Settings.get(ModuleSettings.VIEWFINDER_HDR);
        // Stock EDR also asks for 5x in XPAN when the optional highlight boost is off.
        if (!boost && !gt8) return;
        limitXpan = gt8;
        Log.guard(TAG, "HDR preview", () -> {
            Symbols symbols = Symbols.get();
            Method applyFlags = symbols.method("ViewfinderEdr.applyFlags");
            if (boost) {
                Class<?> preview = symbols.cls("HdrTransformPreview");
                Field tolerance = symbols.field("HdrTransformPreview.tolerance");

                XposedBridge.hookAllConstructors(preview, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) throws IllegalAccessException {
                        // Keep the transform active even when the HDR/SDR ratio is near the native one.
                        synchronized (ViewfinderHdr.class) {
                            if (threshold == null) {
                                stock = tolerance.getFloat(null);
                                threshold = tolerance;
                            }
                            tolerance.setFloat(null, xpan ? stock : Float.NEGATIVE_INFINITY);
                        }
                    }
                });
                XposedBridge.hookMethod(applyFlags, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        int flags = (Integer) param.args[0];
                        if ((flags & TYPE_MASK) == TYPE_HDR_EDR && !isXpan(param.thisObject)) {
                            param.args[0] = (flags & ~TYPE_MASK) | TYPE_HDR_IMAGE;
                        }
                    }
                });
            }
            if (!gt8) return;
            // Keep the preview controller's cached ratio in sync with the
            // transaction so it can restore the next mode on the same surface.
            Method desired = applyFlags.getDeclaringClass().getDeclaredMethod("d");
            XposedBridge.hookMethod(desired, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (p.getResult() instanceof Float ratio && ratio > XPAN_LIMIT && isXpan(p.thisObject))
                        p.setResult(XPAN_LIMIT);
                }
            });
            Method brightness = applyFlags.getDeclaringClass().getDeclaredMethod("A", float.class, float.class);
            XposedBridge.hookMethod(brightness, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if ((float) p.args[1] > XPAN_LIMIT && isXpan(p.thisObject)) {
                        p.args[0] = Math.min(XPAN_LIMIT, (float) p.args[0]);
                        p.args[1] = XPAN_LIMIT;
                    }
                }
            });
            Log.i(TAG, "installed");
        });
    }
}
