package local.jiege.hook.master;

import android.app.Activity;
import android.net.Uri;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.widget.Toast;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Constructor;
import local.jiege.preset.Recipe;
import local.jiege.preset.RecipeOcr;

/** Camera 7.006.424. Both entry points end at the stock preset validation and naming UI. */
final class MasterRecipeImport {
    private static final String TASK = "local.jiege.master.recipeTask";

    static void install(ClassLoader loader) throws Exception {
        Class<?> processor = XposedHelpers.findClass("com.oplus.camera.feature.captureparam.preset.f", loader);
        Constructor<?> parseUri = XposedHelpers.findClass("of.q", loader)
                .getConstructor(int.class, Object.class, Object.class, Object.class);
        Class<?> job = XposedHelpers.findClass("of.o", loader);
        if (job.getDeclaredField("a").getType() != processor
                || job.getDeclaredField("b").getType() != Activity.class
                || job.getDeclaredField("c").getType() != Uri.class) return;
        XposedHelpers.findAndHookMethod(job, "run", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (!MasterM1Hook.stylePanel() || Looper.myLooper() == Looper.getMainLooper()) return;
                Object task = p.thisObject;
                Object owner = field(task, "a");
                Activity activity = (Activity) field(task, "b");
                Uri picked = (Uri) field(task, "c");
                Object callback = field(task, "d");
                if (activity == null || picked == null || !"content".equals(picked.getScheme())
                        || callback == null || owner == null) return;
                Object manager = field(callback, "a");
                Object marker = new Object();
                XposedHelpers.setAdditionalInstanceField(manager, TASK, marker);
                try {
                    RecipeOcr.Result result = recognize(activity, picked);
                    String[] fields = result == null ? null : result.values;
                    if (!current(activity, manager, owner, marker)) {
                        p.setResult(null);
                        return;
                    }
                    if (fields == null || fields.length != Recipe.KEYS.length) {
                        XposedBridge.log("OmniImport no complete local recipe, using stock watermark OCR");
                        return;
                    }
                    Uri.Builder uri = new Uri.Builder().scheme("camera").authority("import.preset").path("data");
                    for (int i = 0; i < fields.length; i++) uri.appendQueryParameter(Recipe.KEYS[i], fields[i]);
                    Runnable parse = (Runnable) parseUri.newInstance(0, owner, uri.build(), callback);
                    activity.runOnUiThread(() -> confirm(activity, manager, owner, marker, result, parse));
                    p.setResult(null);
                } catch (Throwable error) {
                    XposedBridge.log("OmniImport stock OCR fallback " + error.getClass().getSimpleName());
                }
            }
        });
        XposedBridge.log("OmniImport R34 camera recipe reader ready");
    }

    private static RecipeOcr.Result recognize(Activity activity, Uri uri) throws Exception {
        try (ParcelFileDescriptor file = activity.getContentResolver().openFileDescriptor(uri, "r")) {
            if (file == null) return null;
            return RecipeOcr.read(activity.getApplicationContext(), file.getFileDescriptor());
        }
    }

    private static Object field(Object target, String name) {
        return XposedHelpers.getObjectField(target, name);
    }

    private static boolean current(Activity a, Object manager, Object owner, Object marker) {
        return !a.isFinishing() && !a.isDestroyed() && field(manager, "f") == owner
                && XposedHelpers.getAdditionalInstanceField(manager, TASK) == marker
                && XposedHelpers.getIntField(field(manager, "g"), "a") == 5;
    }

    private static void confirm(Activity a, Object manager, Object owner, Object marker,
                                RecipeOcr.Result result, Runnable parse) {
        try {
            if (!current(a, manager, owner, marker)) return;
            XposedHelpers.callMethod(manager, "c", 0);
            new MasterRecipeReview(a).show(result, () -> {
                if (a.isFinishing() || a.isDestroyed() || !MasterM1Hook.stylePanel()
                        || field(manager, "f") != owner
                        || XposedHelpers.getAdditionalInstanceField(manager, TASK) != marker) return;
                new Thread(() -> {
                    try {
                        parse.run();
                        XposedBridge.log("OmniImport submitted to stock preset parser");
                    } catch (Throwable failure) {
                        XposedBridge.log("OmniImport stock parser " + failure.getClass().getSimpleName());
                        a.runOnUiThread(() -> Toast.makeText(a, "此相机版本无法导入该预设", Toast.LENGTH_SHORT).show());
                    }
                }, "MasterRecipe").start();
            });
            XposedBridge.log("OmniImport recipe confirmation presented");
        } catch (Throwable failure) {
            XposedBridge.log("OmniImport confirmation " + failure.getClass().getSimpleName());
            if (!a.isFinishing() && !a.isDestroyed())
                Toast.makeText(a, "无法显示参数，请重新选图", Toast.LENGTH_SHORT).show();
        }
    }

    private MasterRecipeImport() {}
}
