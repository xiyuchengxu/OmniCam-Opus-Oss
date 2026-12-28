package local.jiege.hook.master;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

import static de.robv.android.xposed.XposedHelpers.getObjectField;
import static de.robv.android.xposed.XposedHelpers.getAdditionalInstanceField;
import static de.robv.android.xposed.XposedHelpers.getStaticBooleanField;
import static de.robv.android.xposed.XposedHelpers.getStaticObjectField;

/** Isolate the Master repository from other users of the same CaptureParamPresenter, including GR. */
final class Gt8PresetIsolation {
    private Gt8PresetIsolation() {}

    static final String SNAPSHOT = "gt8.master.preset.source";
    record Source(Object owner, List<?> types, List<?> names) {}

    static Source paired(Object owner, Object types, Object names) {
        if (!(types instanceof List<?> ids) || !(names instanceof List<?> labels)
                || ids.isEmpty() || ids.size() != labels.size()) return null;
        for (Object id : ids) if (!(id instanceof String)) return null;
        for (Object label : labels) if (!(label instanceof Integer)) return null;
        return new Source(owner, new ArrayList<>(ids), new ArrayList<>(labels));
    }

    static Source professional(Object owner, Class<?> groups) {
        Object group = getStaticObjectField(groups, "sProFilterGroup");
        return group == null ? null : paired(owner, getObjectField(group, "mBackTypeList"),
                getObjectField(group, "mBackNameIdList"));
    }

    static void install(ClassLoader loader) {
        Log.optionalGuard(Gt8PresetBridge.TAG, "preset source isolation", () -> {
            Symbols symbols = Symbols.get();
            Class<?> data = symbols.cls("EffectData");
            Class<?> presenter = symbols.cls("CaptureParams");
            Class<?> groups = loader.loadClass("com.oplus.camera.filter.FilterGroupManager");
            Class<?> source = loader.loadClass("nf.q$d");
            Method load = loader.loadClass("kf.a").getDeclaredMethod("a", int.class, ArrayList.class);
            Method resume = presenter.getDeclaredMethod("onResume", boolean.class);
            Method restore = data.getDeclaredMethod("p");
            Method types = source.getDeclaredMethod("e");
            Method names = source.getDeclaredMethod("d");
            Method sync = source.getDeclaredMethod("u");
            if (source.getDeclaredField("a").getType() != presenter
                    || data.getDeclaredField("d").getType() != boolean.class
                    || !types.equals(symbols.method("FilterSource.types"))) {
                throw new NoSuchMethodException("unexpected 7.006.424 preset source");
            }

            // onResume calls FilterSource.types once for global Master initialization, even for
            // GR. Defer that lookup to the real Master preview, where the feature supplies
            // matching labels. Gt8PresetRecovery handles a mode switch without another resume.
            ThreadLocal<Object> skipFirst = new ThreadLocal<>();
            ThreadLocal<Source> pending = new ThreadLocal<>();
            XposedBridge.hookMethod(resume, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (Gt8PresetBridge.enabled() && !Gt8PresetBridge.master(p.thisObject)
                            && !getStaticBooleanField(data, "d")) {
                        skipFirst.set(getObjectField(p.thisObject, "Y"));
                    }
                }
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    skipFirst.remove();
                }
            });

            // Loader callbacks can arrive after leaving Master. Keep their filter IDs and names
            // paired, but never push the completed Master selection into another mode's preview.
            XC_MethodHook scope = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (pending.get() != null || !Gt8PresetBridge.enabled()) return;
                    Object manager = p.method.equals(load) ? getObjectField(p.thisObject, "b") : p.thisObject;
                    Object owner = getObjectField(manager, "a");
                    if (!source.isInstance(owner)) return;
                    Object saved = p.method.equals(load) ? getAdditionalInstanceField(p.thisObject, SNAPSHOT) : null;
                    Source snapshot;
                    if (saved instanceof Source s && s.owner == owner) snapshot = s;
                    else {
                        if (Gt8PresetBridge.master(getObjectField(owner, "a"))) return;
                        snapshot = professional(owner, groups);
                        if (snapshot == null) return;
                    }
                    pending.set(snapshot);
                    p.setObjectExtra("gt8Scoped", true);
                }
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (Boolean.TRUE.equals(p.getObjectExtra("gt8Scoped"))) pending.remove();
                }
            };
            XposedBridge.hookMethod(types, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    Source s = pending.get();
                    if (s != null && p.thisObject == s.owner) p.setResult(s.types);
                    else if (p.thisObject == skipFirst.get()) {
                        skipFirst.remove();
                        p.setResult(List.of());
                    }
                }
            });
            XposedBridge.hookMethod(names, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    Source s = pending.get();
                    if (s != null && p.thisObject == s.owner) p.setResult(s.names);
                }
            });
            XposedBridge.hookMethod(sync, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    Source s = pending.get();
                    if (s != null && p.thisObject == s.owner && (!MasterM1Hook.masterEntered()
                            || !Gt8PresetBridge.master(getObjectField(s.owner, "a")))) p.setResult(null);
                }
            });
            XposedBridge.hookMethod(load, scope);
            XposedBridge.hookMethod(restore, scope);
            Gt8PresetRecovery.install(loader, presenter, data, groups);
        });
    }
}
