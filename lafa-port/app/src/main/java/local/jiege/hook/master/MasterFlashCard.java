package local.jiege.hook.master;

import android.os.Handler;
import android.os.Looper;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.util.HashMap;
import java.util.List;
import local.jiege.preset.Recipe;

final class MasterFlashCard {
    private static final String ROOT = "com.oplus.aimemory.";
    private static final String JOB = "local.jiege.currentMasterFlash";
    private static final String HANDLED = JOB + ".handled";

    static void install(ClassLoader loader) {
        Class<?> task = XposedHelpers.findClass(ROOT + "scan.arrange.tasks.flash.RemoteFlashTask", loader);
        Class<?> param = XposedHelpers.findClass(ROOT + "db.table.MasterParam", loader);
        Class<?> card = XposedHelpers.findClass(ROOT + "base.seedling.fluidcloud.FluidCloudCameraMaster", loader);
        XposedHelpers.findAndHookMethod(task, "f0", List.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (p.args[0] instanceof List<?> items && !items.isEmpty()) {
                    Object id = XposedHelpers.getObjectField(p.thisObject, "d");
                    if (id != null) XposedHelpers.setAdditionalInstanceField(p.thisObject, HANDLED, id);
                    XposedHelpers.removeAdditionalInstanceField(p.thisObject, JOB);
                }
            }
        });
        XC_MethodHook parse = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object session = p.thisObject;
                if (p.hasThrowable() || p.args[0] == null) return;
                boolean ocr = p.args[0] instanceof String;
                Object event = ocr ? XposedHelpers.getObjectField(session, "f") : p.args[0];
                if (event == null || !MasterFlashImport.manual(event)) return;
                Object id = XposedHelpers.getObjectField(session, "d");
                if (id == null || !id.equals(XposedHelpers.getStaticObjectField(task, "q"))
                        || id.equals(XposedHelpers.getAdditionalInstanceField(session, HANDLED))) return;
                String text = ocr ? (String) p.args[0] : (String) XposedHelpers.callMethod(event, "getDataText");
                String[] fields = Recipe.parse(text);
                if (fields == null) return;
                Object marker = new Object();
                XposedHelpers.setAdditionalInstanceField(session, JOB, marker);
                new Handler(Looper.getMainLooper()).postDelayed(() -> {
                    try {
                        if (!id.equals(XposedHelpers.getStaticObjectField(task, "q"))
                                || !id.equals(XposedHelpers.getObjectField(session, "d"))
                                || id.equals(XposedHelpers.getAdditionalInstanceField(session, HANDLED))
                                || XposedHelpers.getAdditionalInstanceField(session, JOB) != marker
                                || !MasterFlashImport.manual(event)) return;
                        Object recipe = XposedHelpers.newInstance(param, 0L, id, "", fields[0], "", fields[1],
                                fields[2], "", fields[3], fields[4], fields[5], fields[6], fields[7], fields[8], "");
                        Object cloud = XposedHelpers.newInstance(card, recipe);
                        HashMap<String, String> type = new HashMap<>();
                        type.put("card_type", "16");
                        XposedHelpers.callMethod(cloud, "setTrackInfo", type);
                        XposedHelpers.callMethod(cloud, "show");
                        XposedHelpers.setAdditionalInstanceField(session, HANDLED, id);
                        XposedBridge.log("OmniImport local parameters handed to original card");
                    } catch (Throwable error) {
                        XposedBridge.log("OmniImport no card " + error.getClass().getSimpleName());
                    }
                }, 2800);
            }
        };
        XposedHelpers.findAndHookMethod(task, "X", ROOT + "db.table.Memory", parse);
        XposedHelpers.findAndHookMethod(task, "F0", String.class, parse);
    }
    private MasterFlashCard() {}
}
