package local.jiege.hook.master;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import local.jiege.hook.common.DataStore;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

import static de.robv.android.xposed.XposedHelpers.callMethod;
import static de.robv.android.xposed.XposedHelpers.getBooleanField;
import static de.robv.android.xposed.XposedHelpers.getObjectField;

/**
 * GT8 Pro, camera 7.006.424. Uses the vendor controls, preset repository, preview setup and
 * capture pipeline. Adapted from Opus MasterProPresets, ProParamStore and MasterPresetListSync.
 * The ROM's standard preset has key "", a user preset has key custom_N, and a film uses its LUT ID.
 */
public final class Gt8PresetBridge {
    static final String TAG = "GT8Presets";
    private final ClassLoader loader;
    private final Symbols symbols = Symbols.get();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Method remove;
    private final Method preview;
    private final Class<?> panelClass;
    private final Class<?> keyHelpers;
    private final List<Control> controls = new ArrayList<>();
    private record Control(Object value, Object manual, Object index) {}

    private Object selectedKey;
    private volatile Object selectedIndex;
    private volatile WeakReference<Object> current = new WeakReference<>(null);
    private boolean restoring;
    private String last;
    private Gt8ProSnapshot baseline;
    private Gt8ProSnapshot applied;
    private volatile boolean ready;

    private Gt8PresetBridge(ClassLoader loader) throws ReflectiveOperationException {
        this.loader = loader;
        Class<?> key = loader.loadClass("com.oplus.camera.data.DataKey");
        remove = symbols.method("DataManager.get").getDeclaringClass().getDeclaredMethod("f", key);
        panelClass = loader.loadClass("lf.h0");
        keyHelpers = loader.loadClass("androidx.core.util.c");
        keyHelpers.getDeclaredMethod("l", key);
        keyHelpers.getDeclaredMethod("m", key);
        panelClass.getDeclaredMethod("r", int.class);
        panelClass.getDeclaredMethod("s");
        panelClass.getDeclaredMethod("U");
        preview = symbols.cls("CaptureParams").getDeclaredMethod("x1", boolean.class);
        preview.setAccessible(true);
        remove.setAccessible(true);
        if (preview.getReturnType() != void.class || remove.getReturnType() != void.class
                || !symbols.has("DataManager.put", "ModeSwitch.switch", "Keys.presetIndex",
                        "DataKeys.prefs", "DataManager.getOr", "EffectData.current", "EffectData.delete",
                        "CaptureParams.onModeSwitch", "ModeSwitchStage.stage", "ModeSwitchStage.toMode")) {
            throw new NoSuchMethodException("7.006.424 preset symbols");
        }
    }

    public static void install(ClassLoader loader) throws Throwable {
        Gt8PresetIsolation.install(loader);
        Gt8PresetBridge bridge = new Gt8PresetBridge(loader);
        bridge.observe();
        new Gt8PresetMenu(bridge, loader).install();
        bridge.ready = true;
        Log.i(TAG, "professional preset hooks ready");
    }

    static boolean enabled() {
        return MasterM1Hook.active() && MasterM1Hook.stylePanel();
    }

    static boolean master(Object presenter) {
        return presenter != null && "professional".equals(callMethod(presenter, "getCameraMode"))
                && "professional".equals(callMethod(presenter, "getCurrentModeName"));
    }

    private static int lens(Object presenter) {
        return (int) callMethod(presenter, "getCameraId");
    }

    private boolean pro(Object presenter) {
        if (!ready || !onMain() || !MasterM1Hook.masterEntered() || !master(presenter) || !enabled()) return false;
        Object view = getObjectField(presenter, "d");
        Activity activity = (Activity) callMethod(presenter, "getActivityContext");
        return activity != null && !activity.isFinishing() && !activity.isDestroyed()
                && view != null && getBooleanField(view, "k")
                && panelClass.isInstance(getObjectField(view, "f")) && lens(presenter) >= 0;
    }

    private static boolean onMain() {
        return Looper.myLooper() == Looper.getMainLooper();
    }

    private void observe() throws Throwable {
        Class<?> presenter = preview.getDeclaringClass();
        XC_MethodHook enter = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (!onMain() || restoring || p.thisObject != current.get()) return;
                if (p.args.length > 0 && !Boolean.TRUE.equals(p.args[0])) finish();
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable() || (onMain() && restoring)
                        || (p.args.length > 0 && !Boolean.TRUE.equals(p.args[0]))) return;
                Object active = p.thisObject;
                WeakReference<Object> token = current;
                main.post(() -> {
                    if (token == current) Log.guard(TAG, "enter Pro", () -> enter(active));
                });
            }
        };
        XposedBridge.hookMethod(preview, enter);
        XposedBridge.hookMethod(presenter.getDeclaredMethod("onAfterStartPreview"), enter);
        XC_MethodHook exit = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (onMain() && p.thisObject == current.get()) finish();
            }
        };
        for (String method : new String[]{"onPause", "onDestroy"}) {
            XposedBridge.hookMethod(presenter.getDeclaredMethod(method, boolean.class), exit);
        }
        Class<?> switchStage = loader.loadClass(
                "com.oplus.camera.protocal.event.message.modeProtocol.EventMessageCameraSwitcherStage");
        XposedBridge.hookMethod(presenter.getDeclaredMethod("onCameraSwitchStageChanged", switchStage),
                new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (onMain() && p.thisObject == current.get() && p.args[0] != null
                        && XposedHelpers.getIntField(p.args[0], "b") == 0) finish();
            }
        });
        // Restore before the mode switch handler invalidates the Master session.
        XposedBridge.hookMethod(symbols.method("ModeSwitch.switch"), new XC_MethodHook(XC_MethodHook.PRIORITY_HIGHEST) {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (onMain() && p.args[1] instanceof String && current.get() != null) finish();
            }
        });
        XposedBridge.hookMethod(symbols.method("CaptureParams.onModeSwitch"), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
                if (!onMain() || p.thisObject != current.get() || p.args[0] == null) return;
                Object stage = symbols.get("ModeSwitchStage.stage", p.args[0]);
                if ((Integer.valueOf(0).equals(stage) || Integer.valueOf(2).equals(stage))
                        && !"professional".equals(symbols.get("ModeSwitchStage.toMode", p.args[0]))) finish();
            }
        });

        // The presenter's own observer translates the index into a stable key before we act.
        // No hooks on the camera-wide preference store.
        Method changed = loader.loadClass("o2.c").getDeclaredMethod("onDataChanged",
                loader.loadClass("com.oplus.camera.data.DataKey"));
        XposedBridge.hookMethod(changed, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object index = selectedIndex;
                if (!p.hasThrowable() && index != null && index.equals(p.args[0])
                        && current.get() == getObjectField(p.thisObject, "b")) enqueue();
            }
        });
        XposedBridge.hookMethod(symbols.method("EffectData.delete"), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!ready || !onMain() || p.hasThrowable() || !(p.args[0] instanceof String key)
                        || !key.startsWith("custom_") || !enabled() || !MasterM1Hook.masterEntered()) return;
                Log.guard(TAG, "forget deleted preset", () -> {
                    remove.invoke(DataStore.manager(loader), preference(key));
                    resetSelection(key);
                });
            }
        });
    }

    private void enter(Object presenter) throws Throwable {
        if (!pro(presenter)) return;
        if (current.get() != presenter || (applied != null && applied.cameraId() != lens(presenter))) finish();
        bindKeys();
        current = new WeakReference<>(presenter);
        enqueue();
    }

    // Do not initialize the camera's static preference holders before Application.onCreate.
    private void bindKeys() throws Throwable {
        if (selectedIndex != null) return;
        Object key = DataStore.key(symbols, "Keys.presetIndex", "key_master_mode_current_preset_key");
        controls.clear();
        for (String name : Gt8ProSnapshot.NAMES) {
            Object value = DataStore.key(symbols, "Keys.presetIndex", name);
            controls.add(new Control(value, XposedHelpers.callStaticMethod(keyHelpers, "l", value),
                    XposedHelpers.callStaticMethod(keyHelpers, "m", value)));
        }
        selectedKey = key;
        selectedIndex = DataStore.key(symbols, "Keys.presetIndex", "key_master_mode_current_preset_index");
    }

    private void enqueue() {
        WeakReference<Object> token = current;
        if (token.get() == null) return;
        main.post(() -> Log.guard(TAG, "select preset", () -> {
            Object presenter = token.get();
            if (current != token || !pro(presenter)) return;
            String key = selected(presenter);
            if (key == null || key.equals(last)) return;
            Gt8ProSnapshot next = load(key, lens(presenter));
            if (baseline != null) release(presenter, next == null);
            if (next != null) {
                Gt8ProSnapshot previous = snapshot(lens(presenter));
                apply(presenter, previous, next, true);
                baseline = previous;
                applied = next;
            }
            last = key;
        }));
    }

    /** Require the saved identity and the current list item to agree, even during async rebuilds. */
    String selected(Object presenter) throws Throwable {
        Object data = getObjectField(presenter, "M");
        Object record = symbols.call("EffectData.current", data);
        if (record == null || !((List<?>) getObjectField(data, "c")).contains(record)) return null;
        String key = (String) getObjectField(record, "a");
        Object saved = symbols.call("DataManager.getOr", DataStore.manager(loader), selectedKey, "");
        return Gt8ProSnapshot.preference(key) != null && key.equals(saved) ? key : null;
    }

    Object owner(Object manager) throws Throwable {
        Object presenter = current.get();
        if (presenter == null && manager != null) {
            enter(getObjectField(getObjectField(manager, "a"), "a"));
            presenter = current.get();
        }
        return pro(presenter) && getObjectField(presenter, "M") == manager ? presenter : null;
    }

    private Object preference(String key) throws Throwable {
        String name = Gt8ProSnapshot.preference(key);
        if (name == null) throw new IllegalArgumentException("invalid preset");
        return symbols.call("DataKeys.prefs", null, String.class, name);
    }

    private String records(String key) throws Throwable {
        Object value = DataStore.get(symbols, loader, preference(key), "");
        return value instanceof String text ? text : "";
    }

    private Gt8ProSnapshot load(String key, int cameraId) throws Throwable {
        return Gt8ProSnapshot.forLens(records(key), cameraId);
    }

    boolean remembered(String key, Object presenter) throws Throwable {
        return load(key, lens(presenter)) != null;
    }

    void save(String key, Gt8ProSnapshot snapshot) throws Throwable {
        String text = Gt8ProSnapshot.updateLens(records(key), snapshot.cameraId(), snapshot);
        DataStore.put(symbols, loader, preference(key), text);
        if (!snapshot.equals(load(key, snapshot.cameraId()))) throw new IllegalStateException("save failed");
        last = key;
    }

    void forget(String key, Object presenter) throws Throwable {
        int id = lens(presenter);
        String text = Gt8ProSnapshot.updateLens(records(key), id, null);
        if (text.isEmpty()) remove.invoke(DataStore.manager(loader), preference(key));
        else DataStore.put(symbols, loader, preference(key), text);
        if (load(key, id) != null) throw new IllegalStateException("removal failed");
        resetSelection(key);
    }

    private void resetSelection(String key) {
        if (key.equals(last)) {
            last = null;
            enqueue();
        }
    }

    Gt8ProSnapshot capture(Object presenter) throws Throwable {
        return snapshot(lens(presenter));
    }

    private Gt8ProSnapshot snapshot(int id) throws Throwable {
        Object store = DataStore.manager(loader);
        List<Gt8ProSnapshot.Parameter> values = new ArrayList<>();
        for (Control c : controls) {
            values.add(new Gt8ProSnapshot.Parameter(
                    (String) symbols.call("DataManager.get", store, c.value),
                    (Boolean) symbols.call("DataManager.get", store, c.manual),
                    (Integer) symbols.call("DataManager.get", store, c.index)));
        }
        return new Gt8ProSnapshot(id, values);
    }

    private void write(Object store, Object key, Object before, Object next) throws Throwable {
        if (java.util.Objects.equals(before, next)) return;
        if (next == null) remove.invoke(store, key);
        else symbols.call("DataManager.put", store, key, next);
    }

    private void write(Gt8ProSnapshot before, Gt8ProSnapshot next) throws Throwable {
        Object store = DataStore.manager(loader);
        for (int i = 0; i < controls.size(); i++) {
            Control c = controls.get(i);
            Gt8ProSnapshot.Parameter a = before.parameters().get(i);
            Gt8ProSnapshot.Parameter b = next.parameters().get(i);
            write(store, c.value, a.value(), b.value());
            write(store, c.manual, a.manual(), b.manual());
            write(store, c.index, a.index(), b.index());
        }
    }

    private void refresh(Object presenter, Gt8ProSnapshot values) throws Throwable {
        Object view = getObjectField(presenter, "d");
        Object panel = getObjectField(view, "f");
        boolean reset = getBooleanField(view, "p");
        try {
            XposedHelpers.setBooleanField(view, "p", false);
            preview.invoke(presenter, true);
        } finally {
            XposedHelpers.setBooleanField(view, "p", reset);
        }
        write(snapshot(values.cameraId()), values);
        Map<?, ?> items = (Map<?, ?>) getObjectField(panel, "b");
        if (items != null) {
            for (Map.Entry<?, ?> item : items.entrySet()) {
                callMethod(item.getValue(), "setBarAuto", callMethod(panel, "r", item.getKey()));
            }
        }
        callMethod(panel, "s");
        callMethod(panel, "U");
    }

    private void apply(Object presenter, Gt8ProSnapshot before, Gt8ProSnapshot next,
                       boolean refresh) throws Throwable {
        if (before.equals(next)) return;
        restoring = true;
        try {
            write(before, next);
            if (refresh) refresh(presenter, next);
        } catch (Throwable failure) {
            write(snapshot(before.cameraId()), before);
            throw failure;
        } finally {
            restoring = false;
        }
    }

    private void release(Object presenter, boolean refresh) throws Throwable {
        if (baseline == null || !MasterM1Hook.masterEntered() || !master(presenter)
                || lens(presenter) != baseline.cameraId()) return;
        Gt8ProSnapshot now = snapshot(baseline.cameraId());
        apply(presenter, now, baseline.release(applied, now), refresh);
        baseline = applied = null;
    }

    private void finish() {
        Object presenter = current.get();
        current = new WeakReference<>(null);
        last = null;
        Log.guard(TAG, "restore previous parameters", () -> release(presenter, false));
        baseline = applied = null;
    }
}
