package local.jiege.hook.master;

import android.app.Activity;
import android.widget.Toast;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.Serializable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.UUID;
import local.jiege.hook.common.Settings;
import local.jiege.master.MasterM1State.SessionTracker;
import local.jiege.settings.ModuleSettings;

/** Format handling for 7.006.424 MasterCapMode only. Never writes camera preferences or media. */
final class Gt8MasterCapture {
    private static final Object[] EMPTY = {};
    private static final Flight RAW = new Flight();
    private static volatile boolean ready;
    private static volatile String last = "尚未请求 RAW";

    private Gt8MasterCapture() {}

    static void install(ClassLoader loader, SessionTracker tracker) throws ReflectiveOperationException {
        Class<?> master = loader.loadClass("wm.m0");
        Class<?> pro = loader.loadClass("wm.u");
        Class<?> base = loader.loadClass("com.oplus.camera.module.BaseMode");
        Method max = pro.getDeclaredMethod("Qc");
        Method control = base.getDeclaredMethod("ma");
        Method shutter = master.getDeclaredMethod("Cf", boolean.class, boolean.class);
        max.setAccessible(true);
        control.setAccessible(true);
        if (shutter.getReturnType() != boolean.class || max.getReturnType() != boolean.class
                || control.getReturnType() != String.class) throw new NoSuchMethodException("Master format");

        // Before Cf queues its worker, BaseMode.bg still has an explicit capture-failed path.
        // Read the unmodified selection so a remembered R7 MAX cannot silently shoot a JPG.
        XposedBridge.hookMethod(shutter, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (p.thisObject.getClass() != master || !MasterM1Hook.active()) return;
                String reason;
                try {
                    boolean full = Boolean.TRUE.equals(XposedBridge.invokeOriginalMethod(max, p.thisObject, EMPTY));
                    String selected = (String) XposedBridge.invokeOriginalMethod(control, p.thisObject, EMPTY);
                    String preview = (String) XposedHelpers.getObjectField(p.thisObject, "O2");
                    UUID session = tracker.session();
                    reason = check(full, selected, preview, enabled(), MasterM1Hook.masterEntered(),
                            tracker.apsRoute(), session, RAW, System.currentTimeMillis());
                    if (reason == null && !"none".equals(selected)) last = "已请求超级 RAW";
                } catch (Throwable ignored) {
                    reason = "无法核实大师格式，请切回 JPG 后重开相机";
                }
                if (reason != null) {
                    p.setResult(false);
                    last = reason;
                    notifyUser(p.thisObject, reason);
                }
            }
        });

        // Do not advertise 2.1. Also keep stale MAX out of PRO_FULL_SIZE_ENABLE in wm.m0.Z7.
        XposedBridge.hookMethod(max, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!p.hasThrowable() && Boolean.TRUE.equals(p.getResult())
                        && p.thisObject.getClass() == master && MasterM1Hook.active()) p.setResult(false);
            }
        });
        XposedBridge.hookMethod(control, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable() || p.thisObject.getClass() != master
                        || !(p.getResult() instanceof String value) || !remappable(value)
                        || !MasterM1Hook.active()) return;
                p.setResult(request(value, enabled()));
            }
        });

        // Cover both the configure key above and direct preview changes from the format menu.
        Class<?> parameter = loader.loadClass("com.oplus.ocs.camera.CameraParameter");
        Class<?> key = loader.loadClass(parameter.getName() + "$PreviewKey");
        Field raw = parameter.getDeclaredField("RAW_CONTROL");
        raw.setAccessible(true);
        if (raw.getType() != key) throw new NoSuchFieldException("RAW_CONTROL");
        Method preview = base.getDeclaredMethod("M7", key, Serializable.class);
        XposedBridge.hookMethod(preview, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) throws IllegalAccessException {
                if (p.thisObject.getClass() != master || !(p.args[1] instanceof String value)
                        || !remappable(value) || p.args[0] == null || p.args[0] != raw.get(null)
                        || !MasterM1Hook.active()) return;
                p.args[1] = request(value, enabled());
            }
        });

        // V3 checks the stock RAW selection before consulting M2. Keep that selection intact.
        Class<?> view = loader.loadClass("com.oplus.camera.feature.captureparam.view.CaptureParamView");
        Class<?> provider = loader.loadClass("nf.q$d");
        Method force = view.getDeclaredMethod("M2");
        if (force.getReturnType() != boolean.class) throw new NoSuchMethodException("M2");
        XposedBridge.hookMethod(force, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable() || !Boolean.FALSE.equals(p.getResult()) || !enabled()
                        || !MasterM1Hook.masterEntered() || !MasterM1Hook.active()) return;
                Object owner = XposedHelpers.getObjectField(p.thisObject, "g");
                if (provider.isInstance(owner) && Gt8PresetBridge.master(XposedHelpers.getObjectField(owner, "a")))
                    p.setResult(true);
            }
        });
        ready = true;
    }

    private static boolean enabled() {
        try {
            return ready && Settings.get(ModuleSettings.GT8_MASTER_RAW_COMPAT);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean remappable(String value) {
        return "jpg_max".equals(value) || "raw".equals(value);
    }

    static String request(String value, boolean optIn) {
        if ("jpg_max".equals(value)) return "none";
        return optIn && "raw".equals(value) ? "super_raw" : value;
    }

    static String check(boolean full, String selected, String preview, boolean optIn,
                        boolean entered, String route, UUID session, Flight flight, long now) {
        if (full || "jpg_max".equals(selected)) return "大师 JPG MAX 已停用，请切回 JPG";
        if ("none".equals(selected)) {
            if ("raw".equals(preview) || "super_raw".equals(preview) || "hq_raw".equals(preview)
                    || "jpg_max".equals(preview)) return "正在切换格式，请等 JPG 取景恢复";
            return null;
        }
        if (!"raw".equals(selected) && !"super_raw".equals(selected)) return "大师不支持此格式，请切回 JPG";
        if (!optIn) return "大师 RAW 兼容未开启，请切回 JPG";
        if (!entered || session == null || !"professional".equals(route))
            return "未确认专业模式处理路径，请切回 JPG";
        if (!"super_raw".equals(preview)) return "取景未确认超级 RAW，请切回 JPG";
        return flight.begin(session, now) ? null : "上一张 RAW 尚未确认保存，请勿连拍，切回 JPG";
    }

    /** One outstanding attempt per process. A mode switch, a JPEG or a timeout cannot clear it. */
    static final class Flight {
        private UUID pending;
        private long start;
        private long previous;

        synchronized boolean begin(UUID session, long now) {
            if (pending != null || session == null || now <= 0) return false;
            pending = session;
            start = now;
            return true;
        }

        synchronized boolean complete(UUID session, String mode, String format, long taken,
                                      long now, int width, int height) {
            if (pending == null || !pending.equals(session)
                    || !("professional".equals(mode) || "professional_mode".equals(mode) || "master".equals(mode))
                    || !("dng".equals(format) || "raw".equals(format) || "image/x-adobe-dng".equals(format))
                    || width <= 0 || height <= 0 || taken <= previous || taken < start - 500
                    || taken > now || taken - start > 60_000 || now < start || now - start > 60_000) return false;
            previous = taken;
            pending = null;
            return true;
        }

        synchronized boolean waiting() { return pending != null; }
    }

    static void onStorage(UUID session, String mode, String format, long taken, int width, int height) {
        if (RAW.complete(session, mode, format, taken, System.currentTimeMillis(), width, height))
            last = "收到 RAW 存储回调 " + width + "×" + height + "（未验证文件）";
    }

    static String status() {
        return "JPG MAX 已停用 · RAW 兼容" + (enabled() ? "开" : "关") + " · " + last
                + (RAW.waiting() ? " · 未收到匹配回调，已暂停后续 RAW" : "");
    }

    private static void notifyUser(Object mode, String message) {
        try {
            if (XposedHelpers.getObjectField(mode, "Z0") instanceof Activity activity) {
                activity.runOnUiThread(() -> {
                    try {
                        Toast.makeText(activity.getApplicationContext(), message, Toast.LENGTH_SHORT).show();
                    } catch (RuntimeException ignored) { /* The receipt also records the reason. */ }
                });
            }
        } catch (Throwable ignored) { /* The activity may have closed. */ }
    }
}
