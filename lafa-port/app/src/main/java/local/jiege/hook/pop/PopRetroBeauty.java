package local.jiege.hook.pop;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import local.jiege.hook.common.Log;

/**
 * POP beauty entry: the vendor's own retro beauty keys and panel, enabled by answering the mode's
 * beauty support bits. Installed for every camera session (Zeku, 2026-12-19, chose to expose it by
 * default); keeps the vendor retro key tables and state values unchanged. In particular, tiny-screen
 * and custom-back-camera tables do not support retro on this firmware and must not be enabled here.
 * No capture algorithm switches are overridden; a beauty capture keeps the stock 12.5M size
 * (PopHighPixel forces it), so beauty and the 26MP path stay mutually exclusive.
 *
 * The 424 BeautyModel already maps retroCamera to its own retro keys (pref_retro_face_beauty_state,
 * key_beauty_custom_retro_*); it must not be rewritten to "common", because that changes the
 * mode-scoped storage lookup rather than providing a missing alias.
 *
 * Entry, panel, storage and capture output were accepted on 7.006.424 (2026-12-19); smoothing is
 * weak at the default level and still listed as unknown in the item report.
 */
public final class PopRetroBeauty {
    private static final String TAG = "PopBeauty";
    private static final Set<Class<?>> HOOKED = Collections.synchronizedSet(new HashSet<>());
    private static final Set<String> ANSWERED = Collections.synchronizedSet(new HashSet<>());
    private PopRetroBeauty() {}

    public static void installCamera(ClassLoader loader) {
        Class<?> base = XposedHelpers.findClass("com.oplus.camera.module.BaseMode", loader);
        XposedBridge.hookAllConstructors(base, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                for (Class<?> type = param.thisObject.getClass(); type != null;
                        type = type.getSuperclass()) {
                    if (HOOKED.add(type)) hookSupport(type);
                    if (type == base) break;
                }
            }
        });
        Log.i(TAG, "retro beauty entry enabled");
    }

    private static void hookSupport(Class<?> type) {
        for (Method method : type.getDeclaredMethods()) {
            if (!method.getName().equals("getSupportFunction")) continue;
            Class<?>[] args = method.getParameterTypes();
            if (args.length != 1 || args[0] != String.class || method.getReturnType() != boolean.class) continue;
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    String key = String.valueOf(param.args[0]);
                    Boolean answer;
                    switch (key) {
                        case "func_face_beauty_process":
                        case "func_face_beauty_common":
                        case "func_face_beauty_custom":
                        case "key_support_makeup":
                            answer = Boolean.TRUE;
                            break;
                        case "func_face_beauty_tiny_screen_process":
                        case "func_face_beauty_custom_back_camera":
                            answer = Boolean.FALSE;
                            break;
                        default:
                            return;
                    }
                    if ("retroCamera".equals(XposedHelpers.callMethod(param.thisObject, "getCurrentModeName"))) {
                        param.setResult(answer);
                        if (ANSWERED.add(key + "=" + answer)) {
                            Log.i(TAG, "retro support " + key + "=" + answer);
                        }
                    }
                }
            });
        }
    }
}
