package local.jiege.hook.master;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.List;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

import static de.robv.android.xposed.XposedHelpers.callMethod;
import static de.robv.android.xposed.XposedHelpers.callStaticMethod;
import static de.robv.android.xposed.XposedHelpers.getObjectField;
import static de.robv.android.xposed.XposedHelpers.getStaticBooleanField;
import static de.robv.android.xposed.XposedHelpers.getStaticObjectField;
import static de.robv.android.xposed.XposedHelpers.setAdditionalInstanceField;
import static de.robv.android.xposed.XposedHelpers.setObjectField;

/** 7.006.424 only schedules preset loading from nf.q.onResume. A switch into Master
 * from Photo/GR may have no further resume. Use the same asynchronous vendor loader
 * and keep one pending user tap until its actual callback has run. */
final class Gt8PresetRecovery {
    private static final String STYLE = "com.oplus.feature.effect.style.support";
    private static volatile String last = "接口未就绪";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadLocal<Boolean> basic = new ThreadLocal<>();
    private final Class<?> data, groups, flags, states;
    private final Method open;
    private final Constructor<?> callback, task;
    private volatile Object session = new Object();
    private Request pending;

    static String status() { return last; }

    private Gt8PresetRecovery(ClassLoader loader, Class<?> presenter, Class<?> data, Class<?> groups)
            throws ReflectiveOperationException {
        this.data = data;
        this.groups = groups;
        flags = loader.loadClass("mf.a");
        Class<?> repo = data.getDeclaredField("b").getType();
        states = repo.getDeclaredField("g").getType();
        Class<?> work = repo.getDeclaredField("d").getType();
        if (presenter.getDeclaredField("M").getType() != data || !states.isEnum()
                || !Runnable.class.isAssignableFrom(work) || repo.getDeclaredField("a").getType() != Handler.class)
            throw new NoSuchMethodException("GT8 preset repository");
        repo.getDeclaredMethod("l", states);
        open = presenter.getDeclaredMethod("r2");
        callback = loader.loadClass("kf.a").getDeclaredConstructor(data, List.class);
        task = work.getDeclaredConstructor(int.class, Object.class, Object.class);
        callback.setAccessible(true);
        task.setAccessible(true);
        open.setAccessible(true);
    }

    static void install(ClassLoader loader, Class<?> presenter, Class<?> data, Class<?> groups)
            throws ReflectiveOperationException {
        Gt8PresetRecovery fix = new Gt8PresetRecovery(loader, presenter, data, groups);
        fix.observe(loader, presenter);
        last = "等待大师取景";
    }

    private void observe(ClassLoader loader, Class<?> presenter) throws ReflectiveOperationException {
        // Last resort for an unavailable repository. Keep the OEM click checks (paused,
        // switching, etc.) and use the original basic editor for this call alone.
        XposedBridge.hookMethod(flags.getDeclaredMethod("e"), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (Boolean.TRUE.equals(basic.get())) p.setResult(false);
            }
        });
        Class<?> config = loader.loadClass("com.oplus.camera.configure.CameraConfig");
        XposedBridge.hookMethod(config.getDeclaredMethod("getConfigBooleanValue", String.class), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (STYLE.equals(p.args[0]) && Boolean.TRUE.equals(basic.get())) p.setResult(false);
            }
        });
        XC_MethodHook cancel = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) { session = new Object(); }
        };
        XposedBridge.hookMethod(presenter.getDeclaredMethod("onPause", boolean.class), cancel);
        XposedBridge.hookMethod(presenter.getDeclaredMethod("onDestroy", boolean.class), cancel);
        XposedBridge.hookMethod(Symbols.get().method("ModeSwitch.switch"), cancel);
        XposedBridge.hookMethod(presenter.getDeclaredMethod("onAfterStartPreview"), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable() || !Gt8PresetBridge.enabled()) return;
                Object token = session, owner = p.thisObject;
                main.post(() -> {
                    if (session == token) Log.guard(Gt8PresetBridge.TAG, "preview presets", () -> request(owner, false));
                });
            }
        });
        XposedBridge.hookMethod(open, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!p.hasThrowable() && Looper.myLooper() == Looper.getMainLooper())
                    Log.guard(Gt8PresetBridge.TAG, "style tap", () -> request(p.thisObject, true));
            }
        });
    }

    private boolean active(Object presenter) {
        return MasterM1Hook.masterEntered() && Gt8PresetBridge.enabled() && Gt8PresetBridge.master(presenter)
                && Boolean.FALSE.equals(callMethod(presenter, "isPaused"))
                && !Integer.valueOf(2).equals(callMethod(presenter, "J1"))
                && Boolean.TRUE.equals(callStaticMethod(flags, "e"));
    }

    private void request(Object presenter, boolean tap) {
        if (!active(presenter)) return;
        if (getStaticBooleanField(data, "d")) {
            // A second physical tap after completion is already handled by r2.
            if (tap) pending = null;
            last = "原厂预设已就绪";
            return;
        }
        if (tap) {
            Object ui = callMethod(presenter, "getMainUIContainer");
            if (Boolean.TRUE.equals(callMethod(callMethod(ui, "m8"), "hd"))
                    && Boolean.TRUE.equals(callMethod(ui, "gb"))) return;
        }
        if (pending != null && pending.owner == presenter && pending.token == session) {
            if (tap) pending.tap = true;
            return;
        }
        pending = new Request(presenter, tap);
        pending.run();
    }

    private final class Request implements Runnable {
        final Object token = session;
        final Object owner;
        final long deadline = SystemClock.uptimeMillis() + 1800;
        boolean tap;
        boolean scheduled;

        Request(Object owner, boolean tap) { this.owner = owner; this.tap = tap; }

        @Override public void run() {
            if (pending != this) return;
            try {
                if (token != session || !active(owner)) {
                    pending = null;
                    return;
                }
                boolean ready = getStaticBooleanField(data, "d");
                if (!ready && SystemClock.uptimeMillis() < deadline) {
                    if (!scheduled) {
                        try {
                            scheduled = load(owner);
                        } catch (Throwable error) {
                            last = "原厂预设加载异常";
                            Log.optional(Gt8PresetBridge.TAG, "preset loader", error);
                            finish(false);
                            return;
                        }
                    }
                    if (main.postDelayed(this, 80L)) return;
                }
                finish(ready);
            } catch (Throwable error) {
                pending = null;
                last = "预设界面不可用";
                Log.optional(Gt8PresetBridge.TAG, "preset retry", error);
            }
        }

        private void finish(boolean ready) throws Throwable {
            pending = null;
            if (ready) last = "原厂预设已就绪";
            if (!tap || token != session || !active(owner)) return;
            if (!ready) {
                last += "，本次使用基础调节";
                basic.set(true);
            }
            try {
                XposedBridge.invokeOriginalMethod(open, owner, new Object[0]);
            } finally {
                basic.remove();
            }
        }
    }

    // Match nf.q.onResume's STATE_LOADING, task discriminator and kf.a callback.
    // Only kf.a may publish initialized=true, after reading the user's saved presets.
    private boolean load(Object presenter) throws ReflectiveOperationException {
        Object manager = getObjectField(presenter, "M");
        Object repo = getObjectField(manager, "b");
        Object loading = getStaticObjectField(states, "STATE_LOADING");
        Object previous = getObjectField(repo, "g");
        Object inFlight = getObjectField(repo, "d");
        if (previous == loading && inFlight != null) {
            last = "等待原厂预设加载";
            return true;
        }
        Object provider = getObjectField(manager, "a");
        Gt8PresetIsolation.Source source = Gt8PresetIsolation.paired(provider,
                callMethod(provider, "e"), callMethod(provider, "d"));
        if (source == null) source = Gt8PresetIsolation.professional(provider, groups);
        if (source == null) {
            last = "等待大师滤镜列表";
            return false;
        }
        Object listener = callback.newInstance(manager, source.types());
        setAdditionalInstanceField(listener, Gt8PresetIsolation.SNAPSHOT, source);
        Runnable work = (Runnable) task.newInstance(6, repo, listener);
        Handler worker = (Handler) getObjectField(repo, "a");
        Object restore = previous == loading ? getStaticObjectField(states, "STATE_NOT_LOAD") : previous;
        boolean posted = false;
        try {
            callMethod(repo, "l", loading);
            setObjectField(repo, "d", work);
            posted = worker.post(work);
            if (!posted) throw new IllegalStateException("preset handler stopped");
        } finally {
            if (!posted && getObjectField(repo, "d") == work) {
                setObjectField(repo, "d", inFlight);
                callMethod(repo, "l", restore);
            }
        }
        last = "已请求原厂预设加载（" + source.types().size() + " 个滤镜）";
        return true;
    }
}
