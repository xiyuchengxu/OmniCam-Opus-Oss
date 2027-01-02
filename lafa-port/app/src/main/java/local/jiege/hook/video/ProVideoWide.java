package local.jiege.hook.video;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import local.jiege.hook.master.MasterM1Hook;
import local.jiege.hook.wide.Wide21Stop;

/** RMX5200 / Camera 7.006.424. The rear SAT video stream starts its main lens at 1.0. */
public final class ProVideoWide {
    private static final float MAIN = 21f / 24f;
    private static final float LAST_WIDE = 35f / 24f;

    private ProVideoWide() {}

    public static void install(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> zoom = loader.loadClass("yl.f");
        Method realZoom = zoom.getDeclaredMethod("g", float.class);
        Field config = zoom.getDeclaredField("j");
        Class<?> type = config.getType();
        Field mode = type.getDeclaredField("U0");
        Field front = type.getDeclaredField("C");
        Field sat = type.getDeclaredField("e");
        if (realZoom.getReturnType() != float.class || mode.getType() != String.class
                || front.getType() != boolean.class || sat.getType() != boolean.class) return;
        config.setAccessible(true);
        mode.setAccessible(true);
        front.setAccessible(true);
        sat.setAccessible(true);

        // yl.f.i stores g(ui) in h for configure/preview/record and ui separately in i.
        // Use the same conversion for zoom targets. Never modify the camera-wide SAT table.
        XposedBridge.hookMethod(realZoom, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) throws Throwable {
                if (p.hasThrowable()) return;
                float ui = (float) p.args[0];
                if (!(ui >= MAIN && ui < 2f)) return;
                Object cfg = config.get(p.thisObject);
                if (cfg == null || !"masterVideo".equals(mode.get(cfg)) || front.getBoolean(cfg)
                        || !sat.getBoolean(cfg) || !MasterM1Hook.compatibleCamera()
                        || !Wide21Stop.wideOn()) return;
                float stock = (float) p.getResult();
                float actual = mainRatio(ui, stock);
                if (actual != stock) p.setResult(actual);
            }
        });
    }

    static float mainRatio(float ui, float stock) {
        // Preserve stock zoom constraints, the ultra-wide branch and all ratios from 2x.
        if (!(ui >= MAIN && ui < 2f) || !(Math.abs(ui - stock) < 0.001f)) return stock;
        float scaled = ui / MAIN;
        if (ui <= LAST_WIDE) return scaled;
        // Gradually return to the native curve after 35 mm so the 2x stop and
        // 2.7x lens handoff stay put, including while scrubbing during recording.
        float t = (ui - LAST_WIDE) / (2f - LAST_WIDE);
        return scaled + (ui - scaled) * (t * t * (3f - 2f * t));
    }
}
