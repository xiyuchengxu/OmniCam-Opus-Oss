package local.jiege.hook.master;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.util.ArrayList;
import java.util.List;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;

/** Advertise the port's preset receiver to the two stock flash-memory clients only. */
public final class MasterFlashImport {
    private static final String FEATURE = "oplus.software.camera.master.preset.import.support";

    private MasterFlashImport() {}

    static boolean enabled() {
        return Settings.get(ModuleSettings.GT8_MASTER_M1_ENABLE)
                && Settings.get(ModuleSettings.GT8_MASTER_M1_STYLE_PANEL);
    }

    static boolean manual(Object event) {
        if (!enabled() || !"2".equals(XposedHelpers.callMethod(event, "getTriggerType"))
                || Boolean.TRUE.equals(XposedHelpers.callMethod(event, "isVoiceMemory"))
                || Boolean.TRUE.equals(XposedHelpers.callMethod(event, "isMemoryImport"))
                || Boolean.TRUE.equals(XposedHelpers.callMethod(event, "isDocumentMemory"))) return false;
        long age = System.currentTimeMillis() - (Long) XposedHelpers.callMethod(event, "getCreatedTime");
        return age >= -1000 && age < 10000;
    }

    public static boolean supports(String pkg) {
        return "com.oplus.aimemory".equals(pkg) || "com.heytap.speechassist".equals(pkg);
    }

    // Assistant processes can see a different Build.MODEL / DEVICE from Camera.
    public static boolean vendorLafa(ClassLoader loader) {
        try {
            Class<?> properties = XposedHelpers.findClass("android.os.SystemProperties", loader);
            return "RMX5200".equals(XposedHelpers.callStaticMethod(properties, "get", "ro.product.vendor.model"))
                    || "RE6030L1".equals(XposedHelpers.callStaticMethod(properties, "get", "ro.product.vendor.device"))
                    || "24624".equals(XposedHelpers.callStaticMethod(properties, "get", "ro.boot.prjname"));
        } catch (Throwable unavailable) {
            return false;
        }
    }

    public static void install(ClassLoader loader, String pkg) {
        if (!supports(pkg)) return;
        try {
            boolean memory = "com.oplus.aimemory".equals(pkg);
            XC_MethodHook feature = new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (!FEATURE.equals(p.args[0]) || p.hasThrowable()
                            || !Boolean.FALSE.equals(p.getResult())) return;
                    if (enabled()) p.setResult(true);
                }
            };
            if (memory) {
                hookFeatureKey(loader, feature);
            } else {
                try {
                    XposedHelpers.findAndHookMethod("com.heytap.speechassist.utils.FeatureOption",
                            loader, "b1", String.class, feature);
                } catch (Throwable differentBuild) {
                    hookFeatureKey(loader, feature);
                }
            }
            XposedBridge.log("OmniImport R34 preset scope ready " + pkg);
            if (memory) {
                Class<?> dataType = XposedHelpers.findClass("com.oplus.aimemory.db.bean.remote.FlashDataType", loader);
                String cameraType = String.valueOf(XposedHelpers.callMethod(
                        XposedHelpers.getStaticObjectField(dataType, "CAMERA"), "getType"));
                XposedHelpers.findAndHookMethod("com.oplus.aimemory.scan.arrange.tasks.flash.FlashBoomTask",
                        loader, "o", "com.oplus.aimemory.db.table.Memory", new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        if (!(p.getResult() instanceof List<?> types) || types.isEmpty()
                                || types.contains(cameraType)) return;
                        if (!manual(p.args[0])) return;
                        List<Object> result = new ArrayList<>(types);
                        result.add(cameraType);
                        p.setResult(result);
                    }
                });
                MasterFlashCard.install(loader);
            }
        } catch (Throwable unavailable) {
            XposedBridge.log("OmniImport missing preset entry " + pkg + " " + unavailable.getClass().getSimpleName());
        }
    }

    // The memory client's obfuscated helper is version-specific. Match the named key instead.
    private static void hookFeatureKey(ClassLoader loader, XC_MethodHook feature) {
        XposedHelpers.findAndHookMethod("com.oplus.content.OplusFeatureConfigManager",
                loader, "hasFeature", String.class, feature);
    }
}
