package local.jiege.hook.video;

import android.app.AndroidAppHelper;
import android.os.Handler;
import android.os.Looper;
import android.util.Size;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Map;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.hook.master.MasterM1Hook;
import local.jiege.settings.ModuleSettings;

/** RMX5200 / Camera 7.006.424. Use the stock picker, LUT cache and recording GL renderer. */
public final class ProVideoLog {
    private static final int CUSTOM_LUT_FEATURE = 8;
    private static final int ENCODER = 1;
    private final Class<?> master, data, keys, uiKeys, titles;
    private final Method logOn, mode, tone, size, fps;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile WeakReference<Object> active = new WeakReference<>(null);
    private volatile boolean enabled;

    private ProVideoLog(ClassLoader loader) throws ReflectiveOperationException {
        master = loader.loadClass("hn.c");
        Class<?> video = loader.loadClass("com.oplus.camera.module.a");
        logOn = master.getDeclaredMethod("yk");
        mode = master.getDeclaredMethod("Yj");
        tone = master.getDeclaredMethod("bk");
        size = master.getDeclaredMethod("ok");
        fps = video.getDeclaredMethod("tl");
        data = loader.loadClass("com.oplus.camera.data.DataManager");
        keys = loader.loadClass("u9.d");
        uiKeys = loader.loadClass("u9.e");
        titles = loader.loadClass("vh.b");
    }

    public static void install(ClassLoader loader) throws ReflectiveOperationException {
        // Strategy selection and menu construction are cached by the app for its lifetime.
        if (Settings.get(ModuleSettings.GT8_VIDEO_LOG_LUT)) new ProVideoLog(loader).hook(loader);
    }

    private void hook(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> decision = loader.loadClass("v9.h");
        Class<?> menu = loader.loadClass("com.oplus.camera.feature.logvideo.view.LogLutMenuView");
        Class<?> manager = loader.loadClass("com.oplus.camera.common.utils.Lut3dDataManager");
        Method read = decision.getDeclaredMethod("c", int.class, int.class);
        Field cache = decision.getDeclaredField("d");
        if (read.getReturnType() != int.class || !Modifier.isStatic(read.getModifiers())
                || cache.getType() != int[].class || !Modifier.isStatic(cache.getModifiers())
                || menu.getDeclaredMethod("G").getReturnType() != void.class
                || decision.getDeclaredMethod("i").getReturnType() != boolean.class) return;

        // The stock menu restores a title on cold start. Only a manual selection
        // normally registers the corresponding file with the GL texture loader.
        XposedBridge.hookMethod(manager.getDeclaredMethod("j", int.class,
                loader.loadClass(manager.getName() + "$c")), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (enabled && (int) p.args[0] == VideoLutPolicy.CUSTOM_TYPE) restoreLut(p.thisObject);
            }
        });

        // Also keep the camera's codec profile in sync when a remembered request
        // cannot be baked. Never rewrite the user's recording preference (Y0).
        XposedBridge.hookMethod(mode, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) throws Throwable {
                if (!enabled || p.hasThrowable() || (int) p.getResult() != VideoLutPolicy.RECORD) return;
                Object camera = p.thisObject;
                if (!(boolean) logOn.invoke(camera)) return;
                p.setResult(VideoLutPolicy.effective((int) p.getResult(),
                        (int) tone.invoke(camera), supported(camera)));
            }
        });

        // Switch to the camera's frame recorder only for an actual burn. In this
        // path the preview texture feeds the encoder, so request the exact source
        // size before session creation. Stock otherwise uses 1080p even for 4K.
        XposedBridge.hookMethod(master.getDeclaredMethod("ca", loader.loadClass("ib.d1")), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) throws Throwable {
                if (!enabled || p.hasThrowable()) return;
                if (active.get() != p.thisObject) active = new WeakReference<>(p.thisObject);
                if (encoderType(p.thisObject) != 0) p.setResult(size.invoke(p.thisObject));
            }
        });
        XposedBridge.hookMethod(loader.loadClass("com.oplus.camera.module.a").getDeclaredMethod("B2"),
                new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) throws Throwable {
                if (enabled && !p.hasThrowable() && master.isInstance(p.thisObject)
                        && encoderType(p.thisObject) != 0) p.setResult(true);
            }
        });
        XposedBridge.hookMethod(master.getDeclaredMethod("d7", int.class), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) throws Throwable {
                if (!enabled || p.hasThrowable() || (int) p.args[0] != ENCODER) return;
                int type = encoderType(p.thisObject);
                if (type != 0) p.setResult(type);
            }
        });

        XposedBridge.hookMethod(menu.getDeclaredMethod("B"), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) throws Throwable {
                if (!enabled || !Boolean.TRUE.equals(p.getResult())) return;
                Object camera = active.get();
                if (camera != null && (!supported(camera) || VideoLutPolicy.lut((int) tone.invoke(camera)) == 0)) {
                    p.setResult(false);
                }
            }
        });
        XposedBridge.hookMethod(loader.loadClass("uh.g").getDeclaredMethod("buildSession",
                loader.loadClass("com.oplus.camera.bi")), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!enabled || p.hasThrowable()) return;
                Object presenter = p.thisObject;
                main.post(() -> Log.guard("GT8VideoLog", "LUT icon", () -> refreshIcon(presenter)));
            }
        });

        // Only affect the stock camera's LUT chooser. Leave the gallery's
        // validation, duplicate handling and other editor lists intact.
        Class<?> config = loader.loadClass("com.oplus.camera.configure.CameraConfig");
        XposedBridge.hookMethod(config.getDeclaredMethod("getConfigIntArrayValue", String.class),
                new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (enabled && !p.hasThrowable() &&
                        "com.oplus.camera.lut.allowed.point.count".equals(p.args[0])) {
                    p.setResult(VideoLutPolicy.pickerSizes((int[]) p.getResult()));
                }
            }
        });

        // Install last. Other hooks remain inert if any symbol above is missing.
        // GT8 already uses the app monitor (flag 3 = 0). Enabling the sibling
        // device's HAL strategy would record a flat image with SDR signalling.
        XposedBridge.hookMethod(read, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) throws Throwable {
                if (p.hasThrowable() || (int) p.args[0] != CUSTOM_LUT_FEATURE) return;
                if (MasterM1Hook.compatibleCamera() && VideoLutPolicy.matches((int[]) cache.get(null))) {
                    enabled = true;
                    p.setResult(1);
                }
            }
        });
    }

    private boolean supported(Object camera) throws ReflectiveOperationException {
        Size output = (Size) size.invoke(camera);
        return output != null && VideoLutPolicy.supported(output.getWidth(), output.getHeight(),
                (int) fps.invoke(camera));
    }

    private int encoderType(Object camera) throws ReflectiveOperationException {
        boolean log = (boolean) logOn.invoke(camera);
        if (!log) return 0;
        return VideoLutPolicy.encoderLut(log, (int) mode.invoke(camera), (int) tone.invoke(camera));
    }

    private void restoreLut(Object manager) {
        Map<?, ?> paths = (Map<?, ?>) XposedHelpers.getObjectField(manager, "U");
        if (paths.get(VideoLutPolicy.CUSTOM_TYPE) != null) return;
        Object dm = XposedHelpers.callStaticMethod(data, "getInstance");
        if (!Integer.valueOf(3).equals(XposedHelpers.callMethod(dm, "b",
                XposedHelpers.getStaticObjectField(keys, "h1"), 0))) return;
        Object title = XposedHelpers.callMethod(dm, "b", XposedHelpers.getStaticObjectField(keys, "i1"), "");
        if (!(title instanceof String name) || name.isEmpty()) return;
        Object store = XposedHelpers.callStaticMethod(titles, "c", AndroidAppHelper.currentApplication());
        String path = (String) XposedHelpers.callMethod(store, "b", name);
        if (path != null && !path.isEmpty()) XposedHelpers.callMethod(manager, "n", path);
    }

    private void refreshIcon(Object presenter) throws ReflectiveOperationException {
        // The stock icon reads the preference and misses frame-rate changes.
        Object camera = active.get();
        if (camera == null || !Boolean.TRUE.equals(logOn.invoke(camera))
                || Boolean.TRUE.equals(XposedHelpers.callMethod(presenter, "isPaused"))
                || !"masterVideo".equals(XposedHelpers.callMethod(presenter, "getCameraMode"))) return;
        Object dm = XposedHelpers.callStaticMethod(data, "getInstance");
        Object icon = XposedHelpers.getStaticObjectField(uiKeys, "Z0");
        if ((int) tone.invoke(camera) == 0) return;
        String value = encoderType(camera) != 0 ? "rec" : "preview";
        if (value.equals(XposedHelpers.callMethod(dm, "b", icon, "off"))) return;
        XposedHelpers.callMethod(dm, "g", icon, value);
        Object ui = XposedHelpers.callMethod(presenter, "getMainUIContainer");
        if (ui != null) XposedHelpers.callMethod(XposedHelpers.callMethod(ui, "af"), "Od", "pref_log_lut_video_key");
    }
}
