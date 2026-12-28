package local.jiege.hook.master;

import android.app.Application;
import android.os.Bundle;
import android.os.SystemClock;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;
import local.jiege.master.MasterBaseline;
import local.jiege.master.MasterObservationWindow;
import local.jiege.settings.DiagnosticsContract;

/** C0-only adapter: observe the stock professional route; never enable Master or alter results. */
public final class MasterObservation {
    private static final String TAG = "GT8MasterC0";
    private static final long MAX_WINDOW_MS = MasterBaseline.WINDOW_MS;
    private static final Object LOCK = new Object();
    private static final Map<Object, String> MODE_NAMES = Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile MasterObservationWindow window;
    private static boolean constructorHooked;
    private static boolean lifecycleHooked;
    private static boolean switchHooked;
    private static boolean versionHooked;
    private static boolean sdkHooked;
    private static boolean apsHooked;

    private MasterObservation() {}

    public static Bundle call(ClassLoader classLoader, Application app, String arg, Bundle input) {
        if (app == null || !"com.oplus.camera".equals(app.getPackageName()) || input == null
                || (arg != null && !"com.oplus.camera".equals(arg))
                || !"com.oplus.camera".equals(input.getString(DiagnosticsContract.C0_PACKAGE))) {
            return error("非法检查请求");
        }
        String action = input.getString(DiagnosticsContract.C0_ACTION, "status");
        if ("start".equals(action)) {
            final UUID request;
            try {
                request = UUID.fromString(input.getString(DiagnosticsContract.C0_REQUEST, ""));
            } catch (IllegalArgumentException | NullPointerException e) {
                return error("请求号无效");
            }
            long until = input.getLong(DiagnosticsContract.C0_UNTIL, 0L);
            long remaining = until - System.currentTimeMillis();
            if (remaining <= 0 || remaining > MAX_WINDOW_MS) return error("请求窗口无效");
            MasterObservationWindow created = new MasterObservationWindow(request, until,
                    SystemClock.elapsedRealtime() + remaining);
            synchronized (LOCK) {
                window = created;
                installMissingHooks(classLoader);
                return reply(created, coverage());
            }
        }
        if (!"status".equals(action) && !"stop".equals(action)) return error("未知检查动作");
        synchronized (LOCK) {
            MasterObservationWindow current = window;
            if (current == null) return error("相机尚未收到检查请求");
            String requestId = input.getString(DiagnosticsContract.C0_REQUEST, "");
            if (!current.request().toString().equals(requestId)) return error("请求号不匹配");
            if ("stop".equals(action)) {
                current.close();
                if (window == current) window = null;
                return reply(current, "检查已结束");
            }
            if (!current.live(SystemClock.elapsedRealtime())) {
                if (window == current) window = null;
                return reply(current, "检查窗口已结束");
            }
            return reply(current, coverage());
        }
    }

    private static Bundle reply(MasterObservationWindow current, String note) {
        Bundle out = new Bundle();
        out.putString(DiagnosticsContract.C0_REQUEST, current.request().toString());
        // Identifies this observation window, not an opened camera capture session.
        out.putString(DiagnosticsContract.C0_SESSION, current.observation().toString());
        out.putLong(DiagnosticsContract.C0_UNTIL, current.untilWall());
        out.putString(DiagnosticsContract.C0_SUMMARY,
                current.summary(SystemClock.elapsedRealtime(), note));
        return out;
    }

    private static Bundle error(String message) {
        Bundle out = new Bundle();
        out.putString(DiagnosticsContract.C0_ERROR, message);
        return out;
    }

    private static void installMissingHooks(ClassLoader loader) {
        Symbols symbols = Symbols.get();
        if (symbols.has("BaseMode") && !constructorHooked) {
            constructorHooked = optional("mode constructor observe", () ->
                    XposedBridge.hookAllConstructors(symbols.cls("BaseMode"), new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam p) {
                            MasterObservationWindow w = window;
                            if (w == null || p.args.length == 0 || !(p.args[0] instanceof String)) return;
                            String name = (String) p.args[0];
                            MODE_NAMES.put(p.thisObject, name);
                            w.factory(name, p.thisObject.getClass().getName(), SystemClock.elapsedRealtime());
                        }
                    }));
        }
        if (symbols.has("BaseMode") && !lifecycleHooked) {
            lifecycleHooked = optional("mode lifecycle observe", () -> {
                Method onStart = symbols.cls("BaseMode").getDeclaredMethod("onStart");
                onStart.setAccessible(true);
                XposedBridge.hookMethod(onStart, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        if (p.hasThrowable()) return;
                        MasterObservationWindow w = window;
                        if (w != null) w.entered(MODE_NAMES.get(p.thisObject),
                                p.thisObject.getClass().getName(), SystemClock.elapsedRealtime());
                    }
                });
            });
        }
        if (symbols.has("ModeSwitch.switch") && !switchHooked) {
            switchHooked = optional("mode switch observe", () ->
                    XposedBridge.hookMethod(symbols.method("ModeSwitch.switch"), new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            MasterObservationWindow w = window;
                            if (w == null || p.args.length < 2 || !(p.args[1] instanceof String)) return;
                            w.modeSwitch((String) p.args[1], SystemClock.elapsedRealtime());
                        }
                    }));
        }
        if (!versionHooked) {
            versionHooked = optional("master version observe", () -> {
                Class<?> config = XposedHelpers.findClass("com.oplus.camera.configure.CameraConfig", loader);
                Method method = config.getDeclaredMethod("j", String.class, boolean.class);
                method.setAccessible(true);
                XposedBridge.hookMethod(method, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        MasterObservationWindow w = window;
                        if (w == null || p.args.length == 0 || !(p.args[0] instanceof String)) return;
                        if (MasterBaseline.VERSION_KEY.equals(p.args[0])
                                && p.getResult() instanceof Number n) {
                            w.version(n.floatValue(), SystemClock.elapsedRealtime());
                        }
                    }
                });
            });
        }
        if (!sdkHooked) {
            sdkHooked = optional("SDK V1 observe", () -> {
                Class<?> helper = XposedHelpers.findClass(
                        "com.oplus.ocs.camera.producer.info.CameraConfigHelper", loader);
                Method method = helper.getDeclaredMethod("isSupportMasterModeV1");
                method.setAccessible(true);
                XposedBridge.hookMethod(method, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        MasterObservationWindow w = window;
                        if (w != null && p.getResult() instanceof Boolean b) {
                            w.v1(b, SystemClock.elapsedRealtime());
                        }
                    }
                });
            });
        }
        if (!apsHooked) {
            apsHooked = optional("APS route observe", () -> {
                Class<?> converter = XposedHelpers.findClass(
                        "com.oplus.ocs.camera.consumer.ApsDataConvert", loader);
                Method method = converter.getDeclaredMethod("getApsModeName", String.class, int.class);
                method.setAccessible(true);
                XposedBridge.hookMethod(method, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        MasterObservationWindow w = window;
                        if (w == null || p.args.length < 2 || !(p.args[0] instanceof String)
                                || !(p.args[1] instanceof Integer) || !(p.getResult() instanceof String)) return;
                        w.aps((String) p.args[0], (Integer) p.args[1], (String) p.getResult(),
                                SystemClock.elapsedRealtime());
                    }
                });
            });
        }
    }

    private static boolean optional(String name, Installer install) {
        try {
            install.install();
            return true;
        } catch (Throwable error) {
            Log.optional(TAG, name, error);
            return false;
        }
    }

    private static String coverage() {
        return "hooks: enter=" + lifecycleHooked + " APS=" + apsHooked + " version=" + versionHooked
                + " SDK-V1=" + sdkHooked + " switch=" + switchHooked + " factory=" + constructorHooked;
    }

    private interface Installer { void install() throws Throwable; }
}
