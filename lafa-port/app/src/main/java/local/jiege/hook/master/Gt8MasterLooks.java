package local.jiege.hook.master;

import android.content.Context;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;
import local.jiege.hook.common.Log;

import static de.robv.android.xposed.XposedHelpers.getObjectField;
import static de.robv.android.xposed.XposedHelpers.getStaticObjectField;

/** GT8 7.006.424. Opus' five enabled stock classics and the camera's seven native
 * Master looks. Keep the camera's master preset keys, selection and ordering intact. */
final class Gt8MasterLooks {
    private static final String APP = "com.oplus.camera.filter.";
    private static final String SDK = "com.oplus.ocs.camera.ipusdk.processunit.filter.list.";
    private static final String PRO = "sProFilterGroup";
    private static volatile String state = "等待原厂列表";
    private static volatile Gt8MasterLooks instance;
    private final Class<?> app, sdk, helper;

    record Look(String type, String resource, int captureId) {}
    private static final List<Look> LOOKS = List.of(
            new Look("Radiance.cube.rgb.bin", "camera_filter_oplus_master_radiance_new", 22),
            new Look("Emerald.cube.rgb.bin", "camera_filter_oplus_master_emerald_new", 24),
            new Look("kodak.cube.rgb.bin", "camera_filter_feilin", 36),
            new Look("vivid-warm.cube.rgb.bin", "camera_filter_oplus_basic_vividwarm", 31),
            new Look("fuji.cube.rgb.bin", "camera_fuji_film", 32),
            new Look("portra400_master.bin", "camera_filter_oplus_he_guang", 89),
            new Look("positive_master.bin", "camera_filter_oplus_nong_yu", 90),
            new Look("blackandwhite_HC_master.bin", "camera_filter_fanchaheibai", 91),
            new Look("800t_master.bin", "camera_filter_oplus_neon", 96),
            new Look("fuji_cc_master.bin", "camera_filter_oplus_qing_xin", 97),
            new Look("fuji-proNegHi_master.bin", "camera_filter_oplus_tong_tou", 98),
            new Look("fuji-nc_master.bin", "camera_filter_oplus_fu_gu_new", 99));

    private Gt8MasterLooks(ClassLoader loader) throws ReflectiveOperationException {
        app = loader.loadClass(APP + "FilterGroupManager");
        sdk = loader.loadClass(SDK + "FilterGroupManager");
        helper = loader.loadClass(APP + "FilterHelper");
        app.getDeclaredField(PRO);
        sdk.getDeclaredField(PRO);
        helper.getDeclaredField("sFilterPathConvertMap");
    }

    static void install(ClassLoader loader) throws ReflectiveOperationException {
        Gt8MasterLooks looks = new Gt8MasterLooks(loader);
        Method init = looks.app.getDeclaredMethod("initFromIpu", Context.class, HashMap.class);
        XposedBridge.hookMethod(init, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!p.hasThrowable() && p.args[0] instanceof Context context && Gt8PresetBridge.enabled())
                    looks.sync(context);
            }
        });
        instance = looks;
    }

    static String status() {
        return instance == null ? "接口未就绪" : state;
    }

    // Some launches initialize IPU before the camera settings mirror can be read.
    static void beforePresenters(Object activity) {
        Gt8MasterLooks looks = instance;
        if (looks != null && activity instanceof Context context) looks.sync(context);
    }

    private synchronized void sync(Context context) {
        try {
            Object camera = getStaticObjectField(app, PRO);
            Object engine = getStaticObjectField(sdk, PRO);
            if (camera == null || engine == null) return;
            Map<?, ?> ids = (Map<?, ?>) getStaticObjectField(helper, "sFilterPathConvertMap");
            int count = append(list(camera, "mBackTypeList"), list(camera, "mBackNameIdList"),
                    list(engine, "mBackTypeList"), list(engine, "mBackNameIdList"), ids, look -> {
                        File file = new File("/odm/etc/camera/meishe_lut", look.type);
                        if (!file.isFile() || file.length() == 0L) return 0;
                        return context.getResources().getIdentifier(look.resource, "string", "com.oplus.camera");
                    });
            state = count < 0 ? "两端列表未对齐，保留原厂列表" : "两端匹配 " + count + "/" + LOOKS.size();
        } catch (Throwable error) {
            state = "列表补全失败";
            Log.optional(Gt8PresetBridge.TAG, "native Master looks", error);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> List<T> list(Object group, String name) {
        return (List<T>) getObjectField(group, name);
    }

    // The app uses integer string IDs, the SDK uses R.string names. Both lists
    // start with "default". No donor capture IDs, settings writes or index changes.
    static int append(List<String> types, List<Integer> names, List<String> sdkTypes, List<String> sdkNames,
                      Map<?, ?> ids, ToIntFunction<Look> resolve) {
        int size = types.size();
        if (size == 0 || types == sdkTypes || names == (Object) sdkNames || !types.equals(sdkTypes)
                || !"default".equals(types.get(0)) || size != names.size() || size != sdkNames.size()
                || ids == null) return -1;
        List<String> addTypes = new ArrayList<>();
        List<Integer> addNames = new ArrayList<>();
        List<String> addSdk = new ArrayList<>();
        int matched = 0;
        for (Look look : LOOKS) {
            if (types.contains(look.type)) {
                matched++;
                continue;
            }
            if (!Integer.valueOf(look.captureId).equals(ids.get(look.type))) continue;
            String key = "R.string." + look.resource;
            int name = resolve.applyAsInt(look);
            if (name == 0 || names.contains(name) || sdkNames.contains(key) || addNames.contains(name)) continue;
            addTypes.add(look.type);
            addNames.add(name);
            addSdk.add(key);
        }
        if (addTypes.isEmpty()) return matched;
        try {
            sdkNames.addAll(addSdk);
            sdkTypes.addAll(addTypes);
            names.addAll(addNames);
            types.addAll(addTypes);
        } catch (RuntimeException failure) {
            for (List<?> row : List.of(types, names, sdkTypes, sdkNames)) {
                if (row.size() > size) row.subList(size, row.size()).clear();
            }
            throw failure;
        }
        return matched + addTypes.size();
    }
}
