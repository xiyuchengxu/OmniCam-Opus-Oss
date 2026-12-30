package local.jiege.hook.wide;

import android.view.View;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.master.MasterM1Hook;

/** 7.006.424 sometimes leaves the previous portrait shortcut selected after switching lenses. */
public final class PortraitZoom {
    private static final String PENDING = "gt8.portrait.pending";
    private PortraitZoom() {}

    private static boolean rearPortrait(Object model) {
        return model != null && "portrait".equals(XposedHelpers.callMethod(model, "getCurrentModeName"))
                && Boolean.FALSE.equals(XposedHelpers.callMethod(model, "isFrontCamera"));
    }

    public static void install(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> ui = loader.loadClass("com.oplus.camera.feature.zoom.ui.d2");
        Class<?> view = loader.loadClass("com.oplus.camera.feature.zoom.view.ZoomSeekBar");
        view.getDeclaredMethod("setCenterPointIndex", float.class);
        view.getDeclaredMethod("setCurrentDisplayText", float.class);
        view.getDeclaredMethod("setZoomRate", float.class);
        XposedBridge.hookMethod(ui.getDeclaredMethod("Z", float.class, boolean.class), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!Boolean.TRUE.equals(p.getResult())) return;
                Object presenter = p.thisObject;
                Object model = XposedHelpers.getObjectField(presenter, "H0");
                if (!rearPortrait(model) || !MasterM1Hook.compatibleCamera()) return;
                View bar = (View) XposedHelpers.getObjectField(presenter, "Z");
                if (bar == null) return;
                float target = (Float) p.args[0];
                Object token = new Object();
                XposedHelpers.setAdditionalInstanceField(bar, PENDING, token);
                // The lens-switch animation can finish after the new frame arrives. Only
                // reconcile the latest click, without sending a second zoom request.
                bar.postDelayed(() -> {
                    try {
                        if (!bar.isAttachedToWindow() || XposedHelpers.getAdditionalInstanceField(bar, PENDING) != token
                                || XposedHelpers.getObjectField(presenter, "Z") != bar
                                || XposedHelpers.getObjectField(presenter, "H0") != model || !rearPortrait(model)) return;
                        // l2() reports the remembered start lens (often 1x), even on a
                        // successful 2x or 2.7x click. Use the accepted request itself.
                        if ((Integer) XposedHelpers.callMethod(bar, "Va", target) < 0) return;
                        XposedHelpers.callMethod(bar, "setCenterPointIndex", new Class<?>[]{float.class}, target);
                        XposedHelpers.setIntField(bar, "O2", XposedHelpers.getIntField(bar, "L2"));
                        XposedHelpers.callMethod(bar, "setCurrentDisplayText", target);
                        XposedHelpers.callMethod(bar, "setZoomRate", target);
                        bar.invalidate();
                    } catch (Throwable ignored) {
                        // A disposed presenter cannot be updated.
                    }
                }, 350);
            }
        });
    }
}
