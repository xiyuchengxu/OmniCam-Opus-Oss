package local.jiege.hook.master;

import android.app.Activity;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashSet;
import java.util.Set;
import local.jiege.hook.common.Log;

/**
 * 7.006.424 only declares feature_filter_index on professional_mode/rear_sat.
 * Borrow that one feature for the physical units while the real MasterCapMode
 * builds its presenters. Keep the destination's lens, conflicts and other features.
 */
final class Gt8MasterFilters {
    static final String FILTER = "com.oplus.camera.feature.filter";
    static final String INDEX = "feature_filter_index";
    private static final String MODE = "professional_mode";
    private static final String PARENT = "gt8.filter.parent";
    private static final String PEER = "gt8.filter.professional.peer";
    private static final ThreadLocal<Build> BUILD = new ThreadLocal<>();
    private static volatile String graph = "等待大师取景";
    private static volatile String pages = "未观测到预设页";

    private static final class Build {
        Object target;
        String unit;
    }

    private Gt8MasterFilters() {}

    static boolean physical(String mode, String unit) {
        return MODE.equals(mode) && ("rear_main".equals(unit) || "rear_wide".equals(unit)
                || "rear_tele".equals(unit) || "rear_ultra_tele".equals(unit));
    }

    static Set<?> supplement(Set<?> current, Set<?> professional) {
        if (current == null || current.isEmpty() || current.contains(FILTER)
                || professional == null || !professional.contains(FILTER)) return current;
        Set<String> result = new LinkedHashSet<>();
        for (Object item : current) {
            if (!(item instanceof String name)) return current;
            result.add(name);
        }
        result.add(FILTER);
        return result;
    }

    static String status() {
        return Gt8PresetBridge.enabled() ? graph + " · " + Gt8MasterLooks.status() + " · " + pages : "风格面板关闭";
    }

    static void install(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> master = loader.loadClass("wm.m0");
        Class<?> manager = loader.loadClass("nb.y0");
        Method configure = manager.getDeclaredMethod("f", Activity.class, String.class, int.class, int.class,
                loader.loadClass("com.oplus.camera.filter.IEffectProcessor"),
                loader.loadClass("com.oplus.camera.module.BaseMode"), loader.loadClass("zp.a"));
        Method lookup = loader.loadClass("va.m").getDeclaredMethod("a", String.class, String.class);
        Field adapter = lookup.getReturnType().getDeclaredField("a");
        Class<?> type = loader.loadClass("com.oplus.ocs.camera.config.FeatureConfigureAdapter");
        Method list = type.getDeclaredMethod("getFeatureInfoList", int.class);
        Method info = type.getDeclaredMethod("getFeatureInfo", String.class);
        Method has = type.getDeclaredMethod("hasConfigFeature", String.class);
        if (adapter.getType() != type || list.getReturnType() != Set.class || has.getReturnType() != boolean.class)
            throw new NoSuchMethodException("Master feature adapter");
        lookup.setAccessible(true);
        adapter.setAccessible(true);
        list.setAccessible(true);
        info.setAccessible(true);
        has.setAccessible(true);

        XposedBridge.hookMethod(configure, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (BUILD.get() != null) p.setObjectExtra(PARENT, BUILD.get());
                BUILD.remove();
                if (p.args[5] == null || p.args[5].getClass() != master
                        || !"professional".equals(p.args[1]) || !Gt8PresetBridge.enabled()) return;
                BUILD.set(new Build());
                graph = "等待镜头配置";
                pages = "未观测到预设页";
                Gt8MasterLooks.beforePresenters(p.args[0]);
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.getObjectExtra(PARENT) instanceof Build outer) BUILD.set(outer);
                else BUILD.remove();
            }
        });
        XposedBridge.hookMethod(lookup, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) throws IllegalAccessException {
                Build build = BUILD.get();
                if (build == null || build.target != null || p.hasThrowable() || p.getResult() == null
                        || !MODE.equals(p.args[0]) || !(p.args[1] instanceof String unit)) return;
                if ("rear_sat".equals(unit)) graph = "沿用原厂多摄配置";
                if (!physical(MODE, unit)) return;
                build.unit = unit;
                build.target = adapter.get(p.getResult());
            }
        });
        XposedBridge.hookMethod(list, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Build build = BUILD.get();
                if (build == null || build.target != p.thisObject || p.hasThrowable()
                        || !(p.getResult() instanceof Set<?> original)) return;
                // Consume before querying the peer. It must never become our destination.
                String unit = build.unit;
                build.target = null;
                if (original.contains(FILTER)) {
                    graph = unit + " 已有滤镜";
                    return;
                }
                try {
                    Object row = lookup.invoke(null, MODE, "rear_sat");
                    Object peer = row == null ? null : adapter.get(row);
                    if (peer != null && peer != p.thisObject && list.invoke(peer, p.args[0]) instanceof Set<?> supported) {
                        Set<?> patched = supplement(original, supported);
                        if (patched != original) {
                            XposedHelpers.setAdditionalInstanceField(p.thisObject, PEER, peer);
                            p.setResult(patched);
                            graph = unit + " 已补入原厂滤镜";
                            return;
                        }
                    }
                    graph = unit + " 无可用的专业滤镜配置";
                } catch (Throwable error) {
                    graph = "专业滤镜配置读取失败";
                    Log.optional(Gt8PresetBridge.TAG, "Master filter graph", error);
                }
            }
        });
        // Queries made by the new presenter must see the same metadata as the set.
        // The peer reference lives on this exact adapter, never on other camera modes.
        XC_MethodHook metadata = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) throws ReflectiveOperationException {
                if (p.hasThrowable() || !(INDEX.equals(p.args[0]) || FILTER.equals(p.args[0]))) return;
                boolean support = p.method.equals(has);
                if (support ? Boolean.TRUE.equals(p.getResult()) : p.getResult() != null) return;
                Object peer = XposedHelpers.getAdditionalInstanceField(p.thisObject, PEER);
                if (peer == null || peer == p.thisObject || !Gt8PresetBridge.enabled()
                        || (BUILD.get() == null && !MasterM1Hook.masterEntered())) return;
                Object value = (support ? has : info).invoke(peer, p.args[0]);
                if (support ? Boolean.TRUE.equals(value) : value != null) p.setResult(value);
            }
        };
        XposedBridge.hookMethod(info, metadata);
        XposedBridge.hookMethod(has, metadata);
        // lg.h.g(position, customCount, filterCount) constructs the native style pager.
        Log.optionalGuard(Gt8PresetBridge.TAG, "style pager counts", () ->
            XposedBridge.hookMethod(loader.loadClass("lg.h").getDeclaredMethod("g", int.class, int.class, int.class),
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        if (p.hasThrowable() || !MasterM1Hook.masterEntered() || !Gt8PresetBridge.enabled()) return;
                        pages = "预设页参数 · 内置 " + p.args[2] + " · 自定义 " + p.args[1];
                    }
                }));
    }
}
