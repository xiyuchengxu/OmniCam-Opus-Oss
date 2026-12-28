package local.jiege.hook.xpan;

import android.content.Context;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.util.HashMap;
import java.util.Map;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.hook.master.MasterM1Config;
import local.jiege.hook.master.MasterM1Hook;
import local.jiege.settings.ModuleSettings;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * XPAN native configuration: registers the ROM's XPAN capture/preview algorithm sections and keeps
 * the Hasselblad orange shutter appearance.
 *
 * <p>The ROM builds XPAN's physical filter list from the algorithm config sections keyed
 * {@code "master"}; without them the IPU xpan filter list is empty and entering XPAN throws
 * IndexOutOfBounds. Only the verified M1 adapter may expose Master mode itself.
 */
public final class XpanAlgoConfig {
    private static final String TAG = "XpanAlgoConfig";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final String UPDATE_HELPER =
        "com.oplus.ocs.camera.consumer.apsAdapter.update.UpdateHelper";
    private static final String KEY_HASSELBLAD = "com.oplus.use.hasselblad.style.support";
    /** Compatibility marker: the accepted Master-era name still turns the orange shutter style off. */
    private static final File HASSELBLAD_OFF = new File(ROOT, "master_hasselblad_off");

    private static long checkedAt;
    private static boolean xpan;
    private static boolean logged;
    private static boolean algoLogged;

    private XpanAlgoConfig() {}

    public static void installCamera(ClassLoader classLoader) {
        refresh();
        Log.guard(TAG, "APS config patch", () -> {
            Class<?> helper = XposedHelpers.findClass(UPDATE_HELPER, classLoader);
            XposedHelpers.findAndHookMethod(helper, "getValidConfigData", Context.class, String.class,
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        patch(param);
                    }
                });
            Log.i(TAG, "installed, xpan=" + xpan);
        });
        Log.guard(TAG, "camera config gate", () -> installGate(classLoader));
    }

    private static synchronized boolean refresh() {
        long now = System.currentTimeMillis();
        if (checkedAt != 0 && now - checkedAt < 500) return xpan;
        checkedAt = now;
        boolean was = xpan;
        xpan = Settings.get(ModuleSettings.XPAN_MODE);
        if (was != xpan) Log.i(TAG, "xpan config " + (xpan ? "on" : "off"));
        return xpan;
    }

    /** XPAN alone keeps the professional UI. A verified M1 session owns the original gate. */
    private static void installGate(ClassLoader classLoader) {
        Class<?> clazz = XposedHelpers.findClassIfExists("pa.s0", classLoader);
        if (clazz == null) {
            Log.i(TAG, "gate: pa.s0 not found, skipped");
            return;
        }
        XposedHelpers.findAndHookMethod(clazz, "a0", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (param.hasThrowable() || !refresh() || MasterM1Hook.active()) return;
                param.setResult(Boolean.FALSE);
            }
        });
        Log.i(TAG, "gate installed");
    }

    private static void patch(XC_MethodHook.MethodHookParam param) {
        boolean xpanOn = refresh();
        if (!xpanOn) return;
        Object result = param.getResult();
        if (!(result instanceof String)) return;
        String json = stripBom((String) result);
        if (json.isEmpty()) return;
        if (json.contains("\"aps_capture_configs\"")) {
            try {
                MasterM1Config.XpanPatch patched = MasterM1Config.patchXpanAlgo(json);
                if (patched == null) return;
                param.setResult(patched.json());
                // afterHookedMethod runs in reverse order: POP -> XPAN -> M1. This extra
                // applies only to this result. Never claim ownership of a ROM-provided section.
                if (patched.addedPair()) param.setObjectExtra(MasterM1Config.XPAN_PAIR, Boolean.TRUE);
                if (!algoLogged) {
                    algoLogged = true;
                    Log.i(TAG, "patched algo_switch_config: XPAN resources, pair=" + patched.addedPair());
                }
            } catch (Throwable error) {
                Log.e(TAG, "patch algo switch", error);
            }
            return;
        }
        try {
            JSONArray data;
            JSONObject root = null;
            if (json.charAt(0) == '[') {
                data = new JSONArray(json);
            } else if (json.charAt(0) == '{') {
                root = new JSONObject(json);
                data = root.optJSONArray("file_data");
            } else {
                return;
            }
            if (data == null || data.length() == 0) return;
            JSONObject first = data.optJSONObject(0);
            if (first == null || first.optString("VendorTag").isEmpty()) return;

            Map<String, JSONObject> existing = new HashMap<>();
            for (int i = 0; i < data.length(); i++) {
                JSONObject item = data.optJSONObject(i);
                if (item != null) existing.put(item.optString("VendorTag"), item);
            }
            JSONObject item = existing.get(KEY_HASSELBLAD);
            if (item == null) {
                item = new JSONObject();
                item.put("VendorTag", KEY_HASSELBLAD);
                data.put(item);
                existing.put(KEY_HASSELBLAD, item);
            }
            item.put("Type", "Byte");
            item.put("Count", "1");
            item.put("Value", HASSELBLAD_OFF.exists() ? "0" : "1");
            param.setResult(root != null ? root.toString() : data.toString());
            if (!logged) {
                logged = true;
                Log.i(TAG, "patched Hasselblad shutter style ("
                    + (HASSELBLAD_OFF.exists() ? "off" : "on") + ")");
            }
        } catch (Throwable error) {
            Log.e(TAG, "patch config", error);
        }
    }

    private static String stripBom(String text) {
        int start = 0;
        while (start < text.length() && (text.charAt(start) == '\uFEFF'
            || Character.isWhitespace(text.charAt(start)))) {
            start++;
        }
        return start == 0 ? text : text.substring(start);
    }
}
