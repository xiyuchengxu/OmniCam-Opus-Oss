package local.jiege.hook.xpan;

import android.content.Context;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.util.HashMap;
import java.util.Map;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * XPAN native configuration: registers the ROM's XPAN capture/preview algorithm sections and keeps
 * the Hasselblad orange shutter appearance.
 *
 * <p>The ROM builds XPAN's physical filter list from the algorithm config sections keyed
 * {@code "master"}; without them the IPU xpan filter list is empty and entering XPAN throws
 * IndexOutOfBounds. These sections are therefore an XPAN dependency, not a Master mode unlock.
 * The module no longer writes any Master identity vendor tag.
 */
public final class XpanAlgoConfig {
    private static final String TAG = "XpanAlgoConfig";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final String UPDATE_HELPER =
        "com.oplus.ocs.camera.consumer.apsAdapter.update.UpdateHelper";
    private static final String KEY_HASSELBLAD = "com.oplus.use.hasselblad.style.support";
    /** Compatibility marker: the accepted Master-era name still turns the orange shutter style off. */
    private static final File HASSELBLAD_OFF = new File(ROOT, "master_hasselblad_off");

    /** ROM algorithm config section that makes the XPAN filter list available. */
    private static final String XPAN_CAPTURE =
        "{\"mode\":\"master\",\"entity\":[{\"id\":0,\"enable\":1,"
        + "\"aps_algo_blurless\":0,\"aps_algo_bokeh\":0,\"aps_algo_hdr\":0,"
        + "\"aps_algo_lowlight_hdr\":0,\"aps_algo_raw_hdr\":0,\"aps_algo_pf\":0,"
        + "\"aps_algo_fusion\":0,\"aps_algo_rectify\":1,\"aps_algo_supernight\":0,"
        + "\"aps_algo_superphoto\":0,\"aps_algo_watermark\":1,\"aps_algo_face_beauty\":0,"
        + "\"aps_algo_rotate_mirror\":1,\"aps_algo_filter\":1,\"aps_algo_single_blur\":0,"
        + "\"aps_algo_upscale\":1,\"aps_algo_video_blur\":0,\"aps_algo_super_text\":0,"
        + "\"aps_algo_face_info\":1,\"aps_algo_dered_eye\":0,\"aps_algo_super_raw\":1,"
        + "\"aps_algo_raw2yuv\":1,\"aps_algo_basic_tone\":1,\"aps_algo_cfr\":1,"
        + "\"aps_algo_hdr_transform\":1,\"aps_algo_mfnr\":1},"
        + "{\"id\":1,\"enable\":1,\"aps_algo_none\":1}]}";

    private static final String XPAN_PREVIEW =
        "{\"mode\":\"master\",\"entity\":[{\"id\":0,\"camera_num\":1,"
        + "\"separate_preview_video\":0,\"pipelines\":{\"preview\":{\"enable\":1,"
        + "\"master_input_width\":1440,\"master_input_height\":1080,"
        + "\"slave_input_width\":0,\"slave_input_height\":0,"
        + "\"third_input_width\":0,\"third_input_height\":0,"
        + "\"output_width\":1440,\"output_height\":1080,\"skip_frame_cnt\":0,"
        + "\"pipeline_copy_from\":\"\",\"algonode_copy_from\":\"\","
        + "\"algo_list\":[\"preview_default\"]},\"video\":{\"enable\":0},"
        + "\"asd\":{\"enable\":0}}}]}";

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

    /** Keeps the camera's professional UI (not the Master relabel) while XPAN is on. */
    private static void installGate(ClassLoader classLoader) {
        Class<?> clazz = XposedHelpers.findClassIfExists("pa.s0", classLoader);
        if (clazz == null) {
            Log.i(TAG, "gate: pa.s0 not found, skipped");
            return;
        }
        XposedHelpers.findAndHookMethod(clazz, "a0", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!refresh()) return;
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
            String patched = patchAlgoSwitch(json);
            if (patched != null) {
                param.setResult(patched);
                if (!algoLogged) {
                    algoLogged = true;
                    Log.i(TAG, "patched algo_switch_config: XPAN capture + preview sections");
                }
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

    private static String patchAlgoSwitch(String json) {
        try {
            JSONObject root = new JSONObject(stripComments(json));
            boolean changed = addMode(root.optJSONArray("aps_capture_configs"), XPAN_CAPTURE);
            changed |= addMode(root.optJSONArray("aps_preview_configs"), XPAN_PREVIEW);
            return changed ? root.toString() : null;
        } catch (Throwable error) {
            Log.e(TAG, "patch algo switch", error);
            return null;
        }
    }

    private static boolean addMode(JSONArray arr, String section) throws Exception {
        if (arr == null) return false;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.optJSONObject(i);
            if (item != null && "master".equals(item.optString("mode"))) return false;
        }
        arr.put(new JSONObject(section));
        return true;
    }

    private static String stripComments(String text) {
        StringBuilder out = new StringBuilder(text.length());
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                out.append(c);
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') inString = false;
                continue;
            }
            if (c == '"') {
                inString = true;
                out.append(c);
                continue;
            }
            if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '/') {
                while (i < text.length() && text.charAt(i) != '\n') i++;
                out.append('\n');
                continue;
            }
            out.append(c);
        }
        return out.toString();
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
