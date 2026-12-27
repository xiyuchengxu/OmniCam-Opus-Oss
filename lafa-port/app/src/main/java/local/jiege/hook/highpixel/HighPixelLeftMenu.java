package local.jiege.hook.highpixel;

import android.os.SystemClock;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import local.jiege.hook.common.DataStore;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.hook.common.Symbols;
import local.jiege.settings.ModuleSettings;

/**
 * 哈苏超清没有左下角左菜单控件（Auto/Pro、美颜等都不支持）：原厂冷启动进这个模式时会自己用
 * {@code EffectPanelUi} 的隐藏路径（{@code g4()} → {@code Ma()} → LeftMenuButtonBoxView.i0）把它藏掉，
 * 但 App 内从别的模式切进来时没有这一步，上一个模式的按钮/点击回调就留在原地；拍完照后
 * 美颜界面的刷新还会再调一次 showLeftMenuButton（{@code EffectPanelUi.showLeftMenu}）把它点亮。
 *
 * <p>这里补两处：
 * <ul>
 *   <li>进入哈苏超清时（BaseMode.onStart / ModeSwitch.switch）按原厂隐藏路径把已有的左按钮清掉；
 *   <li>在 showLeftMenuButton 这个源头入口，当前是哈苏超清就不让它显示。
 * </ul>
 * 其他模式不碰，所以理光 GR 的 Auto/Pro、照片/人像的美颜图标按原逻辑显示。
 */
public final class HighPixelLeftMenu {
    private static final String TAG = "HighPixelLeftMenu";
    private static final String MODE_KEY = "pref_camera_mode_key";
    private static final String MODE_HOLDER = "Keys.cameraMode";
    private static final long MODE_CACHE_MS = 500;

    /** The EffectPanelUi containers alive in this process (one per activity). */
    private static final Map<Object, Boolean> CONTAINERS = Collections.synchronizedMap(new WeakHashMap<>());

    private static Class<?> highPixelMode;
    private static ClassLoader loader;
    /** Set by the mode lifecycle hooks; avoids a store lookup on the common path. */
    private static volatile boolean inHighPixel;
    private static volatile long modeCheckedAt;
    private static volatile boolean checkedHighPixel;
    private static boolean loggedHide;
    private static boolean loggedShow;

    private HighPixelLeftMenu() {}

    public static void installCamera(final ClassLoader classLoader) {
        loader = classLoader;
        final Symbols symbols = Symbols.get();
        highPixelMode = symbols.cls("HighPixelMode");
        Log.guard(TAG, "container instances", () -> hookContainers(symbols));
        Log.guard(TAG, "show gate", () -> hookShow(symbols));
        Log.guard(TAG, "mode lifecycle", () -> hookModeLifecycle(symbols));
        Log.i(TAG, "installed");
    }

    /** Remember every effect panel container; the stock hide path ({@code g4()}) is invoked on it. */
    private static void hookContainers(Symbols symbols) {
        XposedBridge.hookAllConstructors(symbols.cls("EffectPanelUi"), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                addContainer(param.thisObject);
            }
        });
    }

    /**
     * showLeftMenuButton: HP has no left menu button. The stock method only checks palette, EV, OCR,
     * blur, expanded menu, face beautify and GR effect menu, never the mode's own left menu support,
     * so the beauty UI refresh after a capture brings the previous mode's button back.
     */
    private static void hookShow(Symbols symbols) {
        final Method show = symbols.method("EffectPanelUi.showLeftMenu");
        XposedBridge.hookMethod(show, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!isHighPixel()) return;
                param.setResult(null);
                addContainer(param.thisObject);
                // Also clear a button that an earlier mode left visible; g4() is the stock reset
                // that consults the mode's b7() support (false in HP) and calls the hide path.
                hide(param.thisObject);
                if (!loggedShow) {
                    loggedShow = true;
                    Log.i(TAG, "showLeftMenuButton suppressed in high pixel mode");
                }
            }
        });
        Log.i(TAG, "show gate on " + show.getName());
    }

    /**
     * BaseMode.onStart runs on both a cold start and every in-app mode switch (ModeManager calls
     * it after l5.f45841a has been set to the new mode). Track the HP state there and reuse the
     * stock resume reset (g4) to hide the previous mode's left menu button on entry.
     */
    private static void hookModeLifecycle(Symbols symbols) throws NoSuchMethodException {
        Method onStart = symbols.cls("BaseMode").getDeclaredMethod("onStart");
        XposedBridge.hookMethod(onStart, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                boolean highPixel = highPixelMode.isInstance(param.thisObject);
                inHighPixel = highPixel;
                modeCheckedAt = 0;
                if (!highPixel) checkedHighPixel = false;
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (inHighPixel && Settings.get(ModuleSettings.HASSELBLAD_HP)) hideAll();
            }
        });
        final Method modeSwitch = symbols.method("ModeSwitch.switch");
        XposedBridge.hookMethod(modeSwitch, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args.length < 2 || !(param.args[1] instanceof String)) return;
                boolean highPixel = isHighPixelName(param.args[1]);
                inHighPixel = highPixel;
                modeCheckedAt = 0;
                if (!highPixel) checkedHighPixel = false;
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (inHighPixel && Settings.get(ModuleSettings.HASSELBLAD_HP)) hideAll();
            }
        });
        Log.i(TAG, "mode lifecycle installed");
    }

    private static void addContainer(Object container) {
        if (container != null) CONTAINERS.put(container, Boolean.TRUE);
    }

    private static void hideAll() {
        List<Object> copy;
        synchronized (CONTAINERS) {
            copy = new ArrayList<>(CONTAINERS.keySet());
        }
        for (Object container : copy) hide(container);
    }

    private static void hide(Object container) {
        if (container == null) return;
        try {
            // IUIContainer.g4(): stock container reset; it hides the left menu when the mode's
            // b7() left-menu support is false, which 哈苏超清 answers.
            XposedHelpers.callMethod(container, "g4");
            if (!loggedHide) {
                loggedHide = true;
                Log.i(TAG, "left menu hidden on high pixel entry");
            }
        } catch (Throwable error) {
            Log.e(TAG, "hide left menu failed", error);
        }
    }

    /** True in 哈苏超清 under the names both layers use (highPixel / high_pixel_mode). */
    private static boolean isHighPixelName(Object name) {
        if (name == null) return false;
        String value = name.toString().toLowerCase().replace("_", "");
        return value.contains("highpixel");
    }

    private static boolean isHighPixel() {
        if (!Settings.get(ModuleSettings.HASSELBLAD_HP)) return false;
        if (inHighPixel) return true;
        long now = SystemClock.elapsedRealtime();
        if (modeCheckedAt != 0 && now - modeCheckedAt < MODE_CACHE_MS) return checkedHighPixel;
        modeCheckedAt = now;
        try {
            Symbols symbols = Symbols.get();
            Object key = DataStore.key(symbols, MODE_HOLDER, MODE_KEY);
            Object value = DataStore.get(symbols, loader, key, "common");
            checkedHighPixel = isHighPixelName(value);
        } catch (Throwable error) {
            checkedHighPixel = false;
        }
        return checkedHighPixel;
    }
}
