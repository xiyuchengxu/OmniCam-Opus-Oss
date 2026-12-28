package local.jiege.hook.master;

import android.app.Activity;
import android.app.Dialog;
import android.view.View;
import android.widget.Toast;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

import static de.robv.android.xposed.XposedHelpers.callMethod;
import static de.robv.android.xposed.XposedHelpers.getObjectField;
import static de.robv.android.xposed.XposedHelpers.setObjectField;
import static local.jiege.hook.master.Gt8PresetBridge.TAG;

/** Adds Opus Pro actions to the existing 7.006.424 preset popup. Native rows keep their indices. */
final class Gt8PresetMenu {
    private static final String ACTION = "jiege.gt8.preset.action";
    private final Gt8PresetBridge bridge;
    private final ClassLoader loader;
    private final Symbols symbols = Symbols.get();
    private final ThreadLocal<Save> saving = new ThreadLocal<>();
    private WeakReference<Dialog> saveDialog = new WeakReference<>(null);
    private WeakReference<Object> requestedDraft = new WeakReference<>(null);

    private enum Command {
        REMEMBER("记忆专业参数"), SAVE("另存专业预设"), CLEAR("清除专业参数记忆");
        final String title;
        Command(String title) { this.title = title; }
    }
    private record Action(String key, Command command) {}
    private static final class Save {
        final Object manager;
        final Gt8ProSnapshot snapshot;
        String key;
        Save(Object manager, Gt8ProSnapshot snapshot) {
            this.manager = manager;
            this.snapshot = snapshot;
        }
    }

    Gt8PresetMenu(Gt8PresetBridge bridge, ClassLoader loader) {
        this.bridge = bridge;
        this.loader = loader;
    }

    void install() throws Throwable {
        Class<?> popup = loader.loadClass("com.oplus.camera.common.view.popupwindow.CameraPopupListWindow");
        Class<?> listener = loader.loadClass("of.p0");
        Class<?> item = loader.loadClass("com.coui.appcompat.poplist.q0");
        Class<?> ui = loader.loadClass("com.oplus.camera.feature.captureparam.preset.g");
        Class<?> data = symbols.cls("EffectData");
        Class<?> record = symbols.method("EffectData.current").getReturnType();
        Method select = listener.getDeclaredMethod("a", int.class, item);
        Method show = popup.getDeclaredMethod("s", View.class, int.class, int.class);
        popup.getDeclaredMethod("b");
        popup.getDeclaredMethod("i");
        ui.getDeclaredMethod("r", int.class, record);
        if (data.getDeclaredMethod("i").getReturnType() != record) {
            throw new NoSuchMethodException("preset draft");
        }
        ui.getDeclaredField("f");
        item.getDeclaredField("l");
        item.getDeclaredField("o");
        if (ui.getDeclaredField("k").getType() != data || listener.getDeclaredField("a").getType() != ui) {
            throw new IllegalStateException("Unexpected preset popup");
        }
        installSave(ui, data, record);
        XposedBridge.hookMethod(select, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (p.args[1] == null) return;
                Object marker = XposedHelpers.getAdditionalInstanceField(p.args[1], ACTION);
                if (!(marker instanceof Action action)) return;
                p.setResult(null);
                Log.guard(TAG, "preset action", () -> click(getObjectField(p.thisObject, "a"), action));
            }
        });
        XposedBridge.hookMethod(show, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
                Object handler = getObjectField(p.thisObject, "m");
                if (!listener.isInstance(handler)) return;
                Object owner = getObjectField(handler, "a");
                if (p.thisObject != getObjectField(owner, "e")) return;
                Object presenter = bridge.owner(getObjectField(owner, "k"));
                if (presenter == null) return;
                String key = bridge.selected(presenter);
                if (key == null) return;
                extend(p.thisObject, item, key, bridge.remembered(key, presenter));
            }
        });
    }

    @SuppressWarnings("unchecked")
    private void extend(Object popup, Class<?> item, String key, boolean remembered) throws Throwable {
        Object adapter = getObjectField(popup, "j");
        List<Object> rows = (List<Object>) getObjectField(adapter, "a");
        if (rows == null || rows.isEmpty()) return;
        List<Object> additions = new ArrayList<>();
        for (Command command : Command.values()) {
            if (command == Command.CLEAR && !remembered) continue;
            Object row = XposedHelpers.newInstance(item);
            setObjectField(row, "l", command.title);
            XposedHelpers.setBooleanField(row, "o", true);
            XposedHelpers.setAdditionalInstanceField(row, ACTION, new Action(key, command));
            additions.add(row);
        }
        // of.h0 normally clears its adapter at +0241. Also handle an in-place popup redisplay.
        rows.removeIf(row -> XposedHelpers.getAdditionalInstanceField(row, ACTION) instanceof Action);
        rows.addAll(additions);
        try {
            callMethod(adapter, "notifyDataSetChanged");
            callMethod(popup, "b");
        } catch (Throwable failure) {
            rows.removeAll(additions);
            throw failure;
        }
    }

    private void click(Object owner, Action action) throws Throwable {
        Object popup = getObjectField(owner, "e");
        Runnable previous = (Runnable) getObjectField(popup, "l");
        setObjectField(popup, "l", (Runnable) () -> {
            setObjectField(popup, "l", previous);
            if (previous != null) previous.run();
            Log.guard(TAG, "preset command", () -> run(owner, action));
        });
        try {
            callMethod(popup, "i");
        } catch (Throwable failure) {
            setObjectField(popup, "l", previous);
            throw failure;
        }
    }

    private void run(Object owner, Action action) throws Throwable {
        Object manager = getObjectField(owner, "k");
        Object presenter = bridge.owner(manager);
        if (presenter == null || !action.key.equals(bridge.selected(presenter))) return;
        Activity activity = (Activity) getObjectField(owner, "b");
        switch (action.command) {
            case REMEMBER -> {
                bridge.save(action.key, bridge.capture(presenter));
                Toast.makeText(activity, "已记忆当前镜头的专业参数", Toast.LENGTH_SHORT).show();
            }
            case CLEAR -> {
                bridge.forget(action.key, presenter);
                Toast.makeText(activity, "已清除当前镜头的专业参数记忆", Toast.LENGTH_SHORT).show();
            }
            case SAVE -> {
                // of.e0 writes the new title directly into the dialog argument. Give it a
                // free-standing effect snapshot, never the selected entry in the live preset list.
                Object draft = callMethod(manager, "i");
                if (draft == null) return;
                requestedDraft = new WeakReference<>(draft);
                callMethod(owner, "r", 0, draft);
            }
        }
    }

    private void installSave(Class<?> ui, Class<?> data, Class<?> record) throws Throwable {
        Method add = data.getDeclaredMethod("b", record);
        Method save = data.getDeclaredMethod("q", String.class);
        if (add.getReturnType() != save.getReturnType()
                || add.getReturnType().getDeclaredField("a").getType() != int.class
                || record.getDeclaredField("a").getType() != String.class) {
            throw new NoSuchMethodException("preset save status");
        }
        XposedBridge.hookMethod(ui.getDeclaredMethod("s", int.class, record), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                // The native UI may defer creation until its orientation transition finishes.
                if (p.args[1] == null || p.args[1] != requestedDraft.get() || p.hasThrowable()) return;
                requestedDraft.clear();
                saveDialog = new WeakReference<>((Dialog) getObjectField(p.thisObject, "f"));
            }
        });
        XposedBridge.hookMethod(save, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
                Dialog dialog = saveDialog.get();
                if (dialog == null || !dialog.isShowing() || saving.get() != null) return;
                Object presenter = bridge.owner(p.thisObject);
                if (presenter == null) return;
                Save job = new Save(p.thisObject, bridge.capture(presenter));
                p.setObjectExtra(ACTION, job);
                saving.set(job);
            }
            @Override protected void afterHookedMethod(MethodHookParam p) throws Throwable {
                if (!(p.getObjectExtra(ACTION) instanceof Save job)) return;
                saving.remove();
                if (!success(p) || job.key == null || !job.key.startsWith("custom_")) return;
                saveDialog.clear();
                bridge.save(job.key, job.snapshot);
            }
        });
        XposedBridge.hookMethod(add, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Save job = saving.get();
                if (job != null && job.manager == p.thisObject && success(p)) {
                    job.key = (String) getObjectField(p.args[0], "a");
                }
            }
        });
        // Native duplicate detection compares only the visual effects. Only the explicit
        // "另存专业预设" operation can add an otherwise identical look with different Pro values.
        for (String name : new String[]{"g", "m"}) {
            Method duplicate = data.getDeclaredMethod(name, record);
            if (duplicate.getReturnType() != ("g".equals(name) ? int.class : boolean.class)) {
                throw new NoSuchMethodException("duplicate check");
            }
            XposedBridge.hookMethod(duplicate, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    Save job = saving.get();
                    if (job != null && job.manager == p.thisObject) {
                        p.setResult("g".equals(name) ? Integer.valueOf(-1) : Boolean.FALSE);
                    }
                }
            });
        }
    }

    private static boolean success(XC_MethodHook.MethodHookParam p) {
        return !p.hasThrowable() && p.getResult() != null && XposedHelpers.getIntField(p.getResult(), "a") == 0;
    }
}
