package local.jiege.hook.gallery;

import android.content.Context;
import android.content.res.Resources;
import android.os.Build;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * Gallery photo editor: the hasselblad and LUMO master watermarks for every photo.
 *
 * The editor builds its series tabs from an id array and asks two gates for each series: the
 * hasselblad tab needs "feature_is_support_hassel_watermark" (or a hasselblad photo) and a
 * non-realme layout, the LUMO tab needs the LUMO support answer. On this phone the realme brand
 * answer is true, which keeps the realme layout the camera watermark page needs, and it suppresses
 * both series here: the stock list is built without them. The built list is answered with the two
 * series appended (a stock item object, the stock id and label resources), and the three series are
 * then moved to the order the tab strip shows (HASSELBLAD, 理光 GR, LUMO, then 个性画框 / 文字水印 /
 * 隐私水印).
 *
 * Every tab is selectable only for photos the editor accepts, which is answered true here, and a
 * photo without EXIF make and model (a screenshot) gets the phone's maker and market name in its
 * WatermarkContent, which the watermark text reads.
 *
 * The Ricoh GR series is native on this phone, so it is left alone; with ricohSeries (the series is
 * being ported) the stock tabs are kept exactly as the editor built them.
 */
public final class WatermarkSeriesUnlock {
    private static final String TAG = "WatermarkSeriesUnlock";
    /** Series tabs appended when the list drops them; one id and one label resource each. */
    private static final String[][] APPENDED = {
        {"picture3d_editor_id_watermark_master_hasselblad", "picture_editor_text_watermark_master_hasselblad"},
        {"picture3d_editor_id_watermark_master_lumo", "picture3d_editor_personalise_lumo_image"},
        {"picture3d_editor_id_watermark_master_realme_gr", "picture_edtior_text_watermark_ricoh_GR"},
    };

    private WatermarkSeriesUnlock() {}

    /**
     * @param ricohSeries whether the Ricoh GR series is being ported, as on the reference device.
     *                    False keeps the phone's own GR watermark and adds the hasselblad and LUMO
     *                    tabs this build drops.
     */
    public static void installGallery(ClassLoader classLoader, boolean ricohSeries) {
        Symbols symbols = Symbols.get();
        Log.guard(TAG, "watermark series gates", () -> hookSeriesGates(symbols, ricohSeries));
        Log.guard(TAG, "watermark model text", () -> hookWatermarkContent(symbols));
        Log.guard(TAG, "watermark tabs selectable", () ->
            XposedBridge.hookMethod(symbols.method("MasterVM.photoSupports"), XC_MethodReplacement.returnConstant(Boolean.TRUE)));
        Log.guard(TAG, "watermark style list", () -> hookStyleList(symbols, ricohSeries));
        Log.guard(TAG, "camera watermark page", () -> CameraWatermark.install(classLoader, symbols));
        Log.i(TAG, "installed, ricoh series " + (ricohSeries ? "ported" : "native"));
    }

    /**
     * The series list is built once per editing session, and the two series this build drops are
     * added back to the result. The item is the stock series item (an obfuscated holder of id,
     * label resource, tag, extra and type), created exactly as the builder creates it; 12 is the
     * value the builder itself uses for these entries and the label is the resource it names them
     * with in the stock list.
     */
    private static void hookStyleList(Symbols symbols, final boolean ricohSeries) {
        Method method = symbols.method("MasterVM.seriesList");
        XposedBridge.hookMethod(method, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                try {
                    Object result = param.getResult();
                    if (ricohSeries || !(result instanceof List)) return;
                    List<Object> tabs = (List<Object>) result;
                    appendMissing(tabs);
                    reorderSeries(tabs);
                } catch (Throwable error) {
                    Log.e(TAG, "style list after failed", error);
                }
            }
        });
        Log.i(TAG, "style list hooked");
    }

    /**
     * The list builder creates the hasselblad and LUMO tabs and then drops them; they are put back
     * here. The item is an obfuscated holder of (id, label resource, tag, extra, type); 12 is the
     * value the builder itself uses for these entries and the label is the resource it names them
     * with in the stock list.
     */
    private static void appendMissing(List<Object> list) {
        if (list.isEmpty()) return;
        try {
            Context context = (Context) XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("android.app.AndroidAppHelper", null), "currentApplication");
            if (context == null) return;
            Resources resources = context.getResources();
            String pkg = context.getPackageName();
            // The list may hold other item types too (the restrict buttons), so the first element
            // that is the stock series item supplies the constructor.
            Constructor<?> constructor = null;
            for (Object item : list) {
                try {
                    constructor = seriesItemConstructor(item.getClass());
                    break;
                } catch (Throwable other) {
                    // another item type
                }
            }
            if (constructor == null) {
                Log.i(TAG, "no series item class in a list of " + list.size() + " item(s)");
                return;
            }
            for (String[] series : APPENDED) {
                int id = resources.getIdentifier(series[0], "id", pkg);
                int label = resources.getIdentifier(series[1], "string", pkg);
                if (id == 0 || label == 0) {
                    Log.i(TAG, "series resources missing: " + series[0] + " " + id + "/" + label);
                    continue;
                }
                if (contains(list, id)) continue;
                Object item = constructor.newInstance(id, label, null, null, 12);
                XposedHelpers.callMethod(item, "setSelectable", true);
                list.add(item);
                Log.i(TAG, "series tab added: " + series[0]);
            }
        } catch (Throwable error) {
            Log.e(TAG, "series tab append failed", error);
        }
    }

    /** The stock item takes an optional extra object whose type varies by gallery version. */
    private static Constructor<?> seriesItemConstructor(Class<?> itemClass) throws NoSuchMethodException {
        Constructor<?> match = null;
        for (Constructor<?> candidate : itemClass.getDeclaredConstructors()) {
            Class<?>[] types = candidate.getParameterTypes();
            if (types.length != 5 || types[0] != int.class || types[1] != int.class
                    || types[2] != String.class || types[3].isPrimitive() || types[4] != int.class) continue;
            if (match != null) throw new NoSuchMethodException("multiple series item constructors on " + itemClass.getName());
            match = candidate;
        }
        if (match == null) throw new NoSuchMethodException("no series item constructor on " + itemClass.getName());
        match.setAccessible(true);
        return match;
    }

    private static boolean contains(List<Object> list, int id) {
        for (Object item : list) if (idOf(item) == id) return true;
        return false;
    }

    /**
     * The tab strip follows the list order. The editor asks for HASSELBLAD, 理光 GR, LUMO first and
     * then the stock tails (个性画框 / 文字水印 / 隐私水印). The builder walks the id array in its
     * resource order and this class appends the dropped series at the end, so the three series are
     * moved to the front here; the strip's own "无" entry, when the list has one, stays ahead of
     * them exactly as it was.
     */
    private static void reorderSeries(List<Object> list) {
        try {
            Context context = (Context) XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("android.app.AndroidAppHelper", null), "currentApplication");
            if (context == null) return;
            Resources resources = context.getResources();
            String pkg = context.getPackageName();
            int none = resources.getIdentifier("picture3d_editor_id_watermark_master_none", "id", pkg);
            int hasselblad = resources.getIdentifier("picture3d_editor_id_watermark_master_hasselblad", "id", pkg);
            int gr = resources.getIdentifier("picture3d_editor_id_watermark_master_realme_gr", "id", pkg);
            int lumo = resources.getIdentifier("picture3d_editor_id_watermark_master_lumo", "id", pkg);
            if (hasselblad == 0 || gr == 0 || lumo == 0) {
                Log.i(TAG, "series order skipped: " + none + "/" + hasselblad + "/" + gr + "/" + lumo);
                return;
            }
            List<Object> head = new ArrayList<>();
            Object noneItem = removeId(list, none);
            if (noneItem != null) head.add(noneItem);
            for (int id : new int[] {hasselblad, gr, lumo}) {
                Object item = removeId(list, id);
                if (item != null) head.add(item);
            }
            if (head.isEmpty()) return;
            list.addAll(0, head);
            StringBuilder order = new StringBuilder();
            for (Object item : list) {
                if (order.length() > 0) order.append(',');
                order.append(Integer.toHexString(idOf(item)));
            }
            Log.i(TAG, "series order " + order);
        } catch (Throwable error) {
            Log.e(TAG, "series order failed", error);
        }
    }

    /** Removes the first item carrying the id, returning it; null when the list has none. */
    private static Object removeId(List<Object> list, int id) {
        if (id == 0) return null;
        for (java.util.Iterator<Object> it = list.iterator(); it.hasNext(); ) {
            Object item = it.next();
            if (idOf(item) != id) continue;
            it.remove();
            return item;
        }
        return null;
    }

    /** The stock item keeps the id used by the strip in its first field. */
    private static int idOf(Object item) {
        try {
            Field field = item.getClass().getDeclaredFields()[0];
            field.setAccessible(true);
            return field.getInt(item);
        } catch (Throwable error) {
            return 0;
        }
    }

    /** The configuration switches the gallery reads to decide which watermark series it offers. */
    private static void hookSeriesGates(Symbols symbols, boolean ricohSeries) {
        final Set<String> forced = new HashSet<>();
        // Deliberately NOT forced: feature_is_support_hassel_watermark. The album editor must keep
        // the stock answer (its true branch runs the realme check against the photo); the two
        // series are appended to the built list instead. The camera watermark page answers it
        // true on its own branch below.
        forced.add("feature_is_support_hassel_device");
        forced.add("feature_is_support_lumo_watermark");
        // The realme brand answer keeps the layout the camera watermark page needs (the OPPO
        // layout has no 理光GR entry); the album editor's two series are supplied without it.
        forced.add("is_realme_brand");
        if (ricohSeries) forced.add("feature_is_camera_gr_supported");
        // The gallery asks its configuration through several overloads of one helper, so every
        // static boolean getter that takes a key String is answered here.
        final Class<?> config = symbols.method("Config.getBoolean").getDeclaringClass();
        int hooked = 0;
        for (Method candidate : config.getDeclaredMethods()) {
            if (!java.lang.reflect.Modifier.isStatic(candidate.getModifiers())) continue;
            if (candidate.getReturnType() != boolean.class) continue;
            boolean takesKey = false;
            for (Class<?> parameter : candidate.getParameterTypes()) if (parameter == String.class) takesKey = true;
            if (!takesKey) continue;
            candidate.setAccessible(true);
            XposedBridge.hookMethod(candidate, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    for (Object argument : param.args) {
                        if (!(argument instanceof String)) continue;
                        // The camera page builds its HASSELBLAD group behind this key; only that
                        // page answers it true (the album editor must keep the stock answer).
                        if (!forced.contains(argument)) {
                            if (!"feature_is_support_hassel_watermark".equals(argument)) continue;
                            if (!CameraWatermark.inCameraSession()) continue;
                        }
                        param.setResult(Boolean.TRUE);
                        return;
                    }
                }
            });
            hooked++;
        }
        if (hooked == 0) throw new IllegalStateException("no boolean config getter in " + config.getName());
    }

    /** WatermarkContent(make, deviceName, location, time, shooting info, location array, address). */
    private static void hookWatermarkContent(Symbols symbols) {
        int hooked = 0;
        for (Constructor<?> constructor : symbols.cls("WatermarkContent").getDeclaredConstructors()) {
            Class<?>[] types = constructor.getParameterTypes();
            if (types.length != 7 || types[0] != String.class || types[1] != String.class) continue;
            XposedBridge.hookMethod(constructor, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (blank(param.args[0])) param.args[0] = Build.MANUFACTURER;
                    if (blank(param.args[1])) param.args[1] = marketName();
                }
            });
            hooked++;
        }
        if (hooked == 0) throw new IllegalStateException("no WatermarkContent constructor");
    }

    private static boolean blank(Object text) {
        return !(text instanceof String) || ((String) text).trim().isEmpty();
    }

    private static String marketName() {
        try {
            Object name = XposedHelpers.callStaticMethod(Class.forName("android.os.SystemProperties"), "get", "ro.vendor.oplus.market.name", "");
            if (name instanceof String && !((String) name).isEmpty()) return (String) name;
        } catch (Throwable ignored) {
        }
        return Build.MODEL;
    }
}