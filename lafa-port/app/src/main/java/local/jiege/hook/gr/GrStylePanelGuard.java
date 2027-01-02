package local.jiege.hook.gr;

import android.view.View;
import java.io.File;
import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;
import local.jiege.hook.master.MasterM1Hook;

/**
 * GR's own style panel (gr_style_layout) instead of the master effect bar.
 *
 * <p>{@code nf.q.H2} (openBasicEffectMenu) decides which panel to build before it looks at the
 * mode: when {@code com.oplus.feature.effect.style.support} is true it builds the master panel
 * (layout {@code master_style_layout}, the master effect bar), and only when the tag is false does
 * it reach the GR branch and build the GR panel (layout {@code gr_style_layout}, the GR filter
 * types and image settings).
 * The stock camera can turn that vendor tag on for its Master mode; the tag is global, so on
 * the stock GR mode the style button opened the master bar.
 *
 * <p>H2 also reuses the panel cached in field {@code k} without rebuilding, so a panel built in
 * one mode followed the presenter into the other. The presenter is per activity, not per mode.
 *
 * <p>{@code GrModeHooks} already carries both guards for the GR port, but the port only runs
 * outside lafa; lafa keeps the stock GR mode, so the guards are installed here: answer false for
 * the style tag while H2 runs in GR, and release a cached panel of another mode on the way in.
 *
 * <p>Marker {@code files/jiege/gr_style_panel_off} restores the old behaviour without uninstalling.
 */
public final class GrStylePanelGuard {
    private static final String TAG = "RicohGrPort";
    private static final String STYLE_SUPPORT = "com.oplus.feature.effect.style.support";
    private static final String CAMERA_CONFIG = "com.oplus.camera.configure.CameraConfig";
    private static final File OFF =
        new File("/data/user/0/com.oplus.camera/files/jiege/gr_style_panel_off");

    private GrStylePanelGuard() {}

    public static void installCamera(final ClassLoader classLoader) {
        if (OFF.exists()) {
            Log.i(TAG, "GR style panel guard off (marker)");
            return;
        }
        final Symbols symbols = Symbols.get();
        Log.guard(TAG, "GR zoom entry", () -> installDialRestore(classLoader, symbols));
        final ThreadLocal<Boolean> inGrMenu = new ThreadLocal<>();
        Log.guard(TAG, "GR style panel", () -> {
            XposedHelpers.findAndHookMethod(symbols.cls("CaptureParams"), "H2", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (!"gr".equals(symbols.get("FeaturePresenter.modeName", param.thisObject))) return;
                    Object panel = symbols.get("CaptureParams.panel", param.thisObject);
                    if (panel != null && !symbols.cls("GrChips").isInstance(panel)) {
                        // A panel built in another mode; drop it so H2 builds the GR one.
                        symbols.call("CaptureParams.releasePanel", param.thisObject);
                    }
                    inGrMenu.set(Boolean.TRUE);
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    inGrMenu.remove();
                    try {
                        Object panel = symbols.get("CaptureParams.panel", param.thisObject);
                        Log.i(TAG, "GR style panel " + (panel == null ? "null" : panel.getClass().getName()));
                    } catch (Throwable error) {
                        Log.e(TAG, "GR style panel read", error);
                    }
                }
            });
            // H2 checks the tag before the GR branch; in GR answer it as the stock build would.
            XposedHelpers.findAndHookMethod(CAMERA_CONFIG, classLoader, "getConfigBooleanValue",
                String.class, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        if (!Boolean.TRUE.equals(inGrMenu.get())) return;
                        if (STYLE_SUPPORT.equals(param.args[0])) param.setResult(Boolean.FALSE);
                    }
                });
            // One cached panel is shared by every mode; release it when switching into GR or
            // master so the next H2 builds that mode's own panel.
            XposedBridge.hookMethod(symbols.method("CaptureParams.onModeSwitch"), new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object stage = param.args[0];
                        Object value = stage == null ? null : symbols.get("ModeSwitchStage.stage", stage);
                        if (!(value instanceof Integer) || (Integer) value != 2) return;
                        Object target = symbols.get("ModeSwitchStage.toMode", stage);
                        if (!"gr".equals(target) && !"professional".equals(target)) return;
                        if (symbols.get("CaptureParams.panel", param.thisObject) != null) {
                            symbols.call("CaptureParams.releasePanel", param.thisObject);
                        }
                    } catch (Throwable error) {
                        Log.e(TAG, "release panel on switch", error);
                    }
                }
            });
            Log.i(TAG, "GR style panel guard installed");
        });
    }

    /**
     * The GR style entry occupies the stock switch_camera_button. The zoom dial temporarily
     * hides it. On 7.006.424 a rear lens change during collapse can leave the old force-hide
     * flag set. Recheck after the stock 300 ms control animation, not while the dial is open.
     */
    private static void installDialRestore(ClassLoader loader, Symbols symbols) throws Exception {
        Class<?> dial = loader.loadClass("com.oplus.camera.feature.zoom.view.ZoomSeekBar");
        Class<?> base = loader.loadClass("ab.q");
        Class<?> controls = symbols.cls("ControlUi");
        if (!base.isAssignableFrom(dial) || base.getDeclaredField("Q0").getType() != int.class
                || base.getDeclaredMethod("getStatus").getReturnType() != int.class
                || !View.class.isAssignableFrom(controls.getDeclaredMethod("Ug").getReturnType())
                || controls.getDeclaredMethod("Jh").getReturnType() != boolean.class
                || !symbols.has("ControlUi.switchVisibility", "CaptureParams.panel",
                        "FeatureManager.of", "FeatureManager.captureParams", "FeaturePresenter.modeName")) return;
        controls.getDeclaredMethod("kh", boolean.class, boolean.class, boolean.class);
        Method status = base.getDeclaredMethod("setStatus", int.class);
        XposedBridge.hookMethod(status, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable() || !dial.isInstance(p.thisObject) || (int) p.args[0] != 0
                        || XposedHelpers.getIntField(p.thisObject, "Q0") == 0
                        || !MasterM1Hook.compatibleCamera()) return;
                View bar = (View) p.thisObject;
                if (!bar.isAttachedToWindow()) return;
                try {
                    Object owner = rearGrOwner(bar);
                    if (owner != null) bar.postDelayed(() -> restoreEntry(bar, owner, symbols), 320L);
                } catch (Throwable error) {
                    Log.e(TAG, "GR zoom owner", error);
                }
            }
        });
    }

    // Follow the same listener → UI → presenter as ZoomSeekBar.onTouchEvent. Do not keep an
    // activity, a mode name, or a button from a previous session.
    private static Object rearGrOwner(View bar) {
        Object listener = XposedHelpers.getObjectField(bar, "o5");
        if (listener == null || !"com.oplus.camera.feature.zoom.ui.d2$b".equals(listener.getClass().getName()))
            return null;
        Object ui = XposedHelpers.getObjectField(listener, "a");
        Object owner = ui == null ? null : XposedHelpers.getObjectField(ui, "H0");
        return owner != null && "gr".equals(XposedHelpers.callMethod(owner, "getCurrentModeName"))
                && Boolean.FALSE.equals(XposedHelpers.callMethod(owner, "isFrontCamera")) ? owner : null;
    }

    private static void restoreEntry(View bar, Object owner, Symbols symbols) {
        try {
            if (!bar.isShown() || !bar.hasWindowFocus() || rearGrOwner(bar) != owner
                    || !Integer.valueOf(0).equals(XposedHelpers.callMethod(bar, "getStatus"))) return;
            Object host = XposedHelpers.callMethod(owner, "getMainUIContainer");
            if (host == null) return;
            Object controls = XposedHelpers.callMethod(host, "O3");
            if (!symbols.cls("ControlUi").isInstance(controls)
                    || !Boolean.FALSE.equals(XposedHelpers.callMethod(controls, "Jh"))) return;
            View shutter = (View) XposedHelpers.getObjectField(controls, "F0");
            View entry = (View) XposedHelpers.callMethod(controls, "Ug");
            if (shutter == null || !shutter.isShown() || !shutter.isEnabled() || shutter.getAlpha() < .9f
                    || entry == null || !entry.isAttachedToWindow()
                    || (entry.getVisibility() == View.VISIBLE && entry.getAlpha() > 0f)) return;
            Object activity = XposedHelpers.callMethod(owner, "getActivityContext");
            if (activity == null) return;
            Object manager = symbols.call("FeatureManager.of", null, activity);
            Object presenter = manager == null ? null : symbols.call("FeatureManager.captureParams", manager);
            if (presenter == null || !"gr".equals(symbols.get("FeaturePresenter.modeName", presenter))) return;
            Object panel = symbols.get("CaptureParams.panel", presenter);
            if (panel != null && Boolean.TRUE.equals(XposedHelpers.callMethod(panel, "isExpanded"))) return;
            XposedHelpers.callMethod(entry, "setForceHide", false);
            symbols.call("ControlUi.switchVisibility", controls, View.VISIBLE);
            XposedHelpers.callMethod(controls, "kh", true, false, false);
            Log.i(TAG, "GR style entry restored after zoom");
        } catch (Throwable error) {
            Log.e(TAG, "GR zoom restore", error);
        }
    }
}
