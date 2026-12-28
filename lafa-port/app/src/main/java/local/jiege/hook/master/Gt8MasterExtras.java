package local.jiege.hook.master;

import android.os.Looper;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import local.jiege.hook.common.Log;

/** GT8 Pro camera 7.006.424. Adapted from Opus MasterPortraHalation and MasterPresetListSync. */
final class Gt8MasterExtras {
    private static final String TAG = "GT8MasterExtras";
    private static final String SDK = "com.oplus.ocs.camera.";

    private Gt8MasterExtras() {}

    static void install(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> base = loader.loadClass(SDK + "producer.mode.BaseMode");
        Class<?> professional = loader.loadClass(SDK + "producer.mode.ProfessionalMode");
        Class<?> tag = loader.loadClass(SDK + "common.util.CameraRequestTag");
        Method grain = base.getDeclaredMethod("setPortraFilterGrain", tag);
        if (!base.isAssignableFrom(professional) || grain.getReturnType() != void.class
                || Modifier.isStatic(grain.getModifiers())) throw new NoSuchMethodException(grain.toString());
        Portra fields = new Portra(tag);
        if (XposedBridge.hookMethod(grain, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) throws IllegalAccessException {
                // GRCapMode extends ProfessionalMode. XPAN also uses the same master LUT.
                if (p.hasThrowable() || p.thisObject.getClass() != professional
                        || !MasterM1Hook.masterEntered() || !MasterM1Hook.stylePanel()) return;
                fields.apply(p.args[0]);
            }
        }) == null) throw new IllegalStateException("Portra hook unavailable");
    }

    static final class Portra {
        private final Field mode, filter, highlight, shadow;

        Portra(Class<?> tag) throws NoSuchFieldException {
            mode = field(tag, "mCaptureMode", String.class);
            filter = field(tag, "mFilterType", String.class);
            highlight = field(tag, "mfFilterHighlightThresh", float.class);
            shadow = field(tag, "mfFilterShadowThresh", float.class);
            if (Modifier.isFinal(highlight.getModifiers()) || Modifier.isFinal(shadow.getModifiers())) {
                throw new NoSuchFieldException("read-only Portra thresholds");
            }
        }

        void apply(Object tag) throws IllegalAccessException {
            if (tag == null || !"professional_mode".equals(mode.get(tag))
                    || !"portra400_master.bin".equals(filter.get(tag))
                    || highlight.getFloat(tag) != -1f || shadow.getFloat(tag) != -1f) return;
            // The SDK selects -1/-1 for Master and 1/0.2 for normal Portra. Leave its
            // original LUT name, grain, blur, opacity and all other request fields intact.
            highlight.setFloat(tag, 1f);
            shadow.setFloat(tag, 0.2f);
        }
    }

    static void installPresetRepair(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> manager = loader.loadClass("kf.b");
        Class<?> source = loader.loadClass("nf.q$d");
        Class<?> preset = loader.loadClass("t9.a");
        Method current = manager.getDeclaredMethod("h");
        Field initialized = manager.getDeclaredField("d");
        Field provider = field(manager, "a", loader.loadClass("nf.q$f"));
        Field owner = field(source, "a", loader.loadClass("nf.q"));
        if (current.getReturnType() != preset || initialized.getType() != boolean.class
                || !Modifier.isStatic(initialized.getModifiers()) || !provider.getType().isAssignableFrom(source)) {
            throw new NoSuchMethodException("unexpected GT8 preset source");
        }
        initialized.setAccessible(true);
        Presets presets = new Presets(manager, source, preset);
        if (XposedBridge.hookMethod(current, new XC_MethodHook() {
            private boolean checking;
            private boolean loggedError;

            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (Looper.myLooper() != Looper.getMainLooper() || checking || !MasterM1Hook.masterEntered()
                        || !MasterM1Hook.stylePanel()) return;
                checking = true;
                try {
                    if (!initialized.getBoolean(null)) return;
                    Object filters = provider.get(p.thisObject);
                    if (!source.isInstance(filters) || !Gt8PresetBridge.master(owner.get(filters))) return;
                    int added = presets.repair(p.thisObject, filters);
                    if (added > 0) Log.i(TAG, "restored " + added + " missing built-in presets");
                } catch (ReflectiveOperationException | RuntimeException e) {
                    if (!loggedError) Log.e(TAG, "preset repair skipped", e);
                    loggedError = true;
                } finally {
                    checking = false;
                }
            }
        }) == null) throw new IllegalStateException("preset repair hook unavailable");
    }

    /** The ROM appends built-ins after custom entries. A late filter load can leave a short
     * suffix, causing kf.b.h() to return a blank preset for every out-of-range selection. */
    static final class Presets {
        private final Field list, key, type, index, label;
        private final Method types, names, build;

        Presets(Class<?> manager, Class<?> source, Class<?> preset) throws ReflectiveOperationException {
            list = field(manager, "c", LinkedList.class);
            key = field(preset, "a", String.class);
            type = field(preset, "e", String.class);
            index = field(preset, "f", int.class);
            label = field(preset, "d", String.class);
            types = source.getDeclaredMethod("e");
            names = source.getDeclaredMethod("d");
            build = manager.getDeclaredMethod("a", List.class, LinkedList.class);
            if (types.getReturnType() != List.class || names.getReturnType() != List.class
                    || build.getReturnType() != void.class) throw new NoSuchMethodException("preset builder");
            types.setAccessible(true);
            names.setAccessible(true);
            build.setAccessible(true);
        }

        @SuppressWarnings("unchecked")
        int repair(Object manager, Object source) throws ReflectiveOperationException {
            LinkedList<Object> live = (LinkedList<Object>) list.get(manager);
            if (live == null || live.isEmpty()) return 0;
            List<?> ids = (List<?>) types.invoke(source);
            if (ids == null || ids.size() <= 1 || index.getInt(live.getLast()) >= ids.size() - 1) return 0;
            List<?> labels = (List<?>) names.invoke(source);
            if (labels == null || ids.size() != labels.size() || new HashSet<>(ids).size() != ids.size()) return 0;
            List<Object> before = new ArrayList<>(live);
            int existing = 0;
            for (Object item : before) {
                String id = (String) key.get(item);
                if (existing == 0 && id != null && id.startsWith("custom_")) continue;
                if (!matches(item, ids, existing++)) return 0;
            }
            if (existing == 0 || existing >= ids.size()) return 0;

            // Build into a scratch list. Never clear the live list or replace an edited preset.
            LinkedList<Object> built = new LinkedList<>();
            build.invoke(manager, ids, built);
            if (built.size() != ids.size()) return 0;
            List<Object> missing = built.subList(existing, built.size());
            int next = existing;
            for (Object item : missing) {
                if (!matches(item, ids, next++) || !(label.get(item) instanceof String name)
                        || name.isEmpty()) return 0;
            }
            if (!before.equals(live)) return 0;
            live.addAll(missing);
            return missing.size();
        }

        private boolean matches(Object item, List<?> ids, int i) throws IllegalAccessException {
            return i < ids.size() && ids.get(i) instanceof String id && index.getInt(item) == i
                    && id.equals(type.get(item)) && (i == 0 ? "" : id).equals(key.get(item));
        }
    }

    private static Field field(Class<?> owner, String name, Class<?> type) throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        if (field.getType() != type || Modifier.isStatic(field.getModifiers())) {
            throw new NoSuchFieldException(owner.getName() + "." + name);
        }
        field.setAccessible(true);
        return field;
    }
}
