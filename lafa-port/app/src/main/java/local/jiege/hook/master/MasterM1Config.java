package local.jiege.hook.master;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import local.jiege.master.MasterBaseline;
import local.jiege.master.MasterM1State;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** In-memory transformations only. The SDK selects the input path according to its parser version. */
public final class MasterM1Config {
    static final String VENDOR = "oplus_camera_config";
    static final String UNIT = "camera_unit_config";
    static final String ALGO = "oplus_camera_algo_switch_config";
    public static final String XPAN_PAIR = "local.jiege.xpan.addedMasterPair";
    private static final String CAPTURE = "aps_capture_configs";
    private static final String PREVIEW = "aps_preview_configs";
    private static final String RAW = "com.oplus.feature.master.hq.raw.support";
    private static final String SAT = "com.oplus.feature.master.mode.sat.support";
    private static final String STYLE = "com.oplus.feature.effect.style.support";
    private static final String LABEL = "com.oplus.feature.master.film.filter.label.enable";
    private static final String SHUTTER = "com.oplus.use.hasselblad.style.support";
    private static final String PRESET_FLAGS = "com.oplus.camera.master.preset.function.flags";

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

    private MasterM1Config() {}

    public record XpanPatch(String json, boolean addedPair) {}

    /** Keep XPAN's existing per-section fallback, including when only one ROM section is missing. */
    public static XpanPatch patchXpanAlgo(String raw) throws JSONException {
        JSONObject root = new JSONObject(MasterM1State.stripJsonComments(raw));
        boolean capture = addXpan(root.optJSONArray(CAPTURE), XPAN_CAPTURE);
        boolean preview = addXpan(root.optJSONArray(PREVIEW), XPAN_PREVIEW);
        return capture || preview ? new XpanPatch(root.toString(), capture && preview) : null;
    }

    private static boolean addXpan(JSONArray modes, String section) throws JSONException {
        if (modes == null) return false;
        for (int i = 0; i < modes.length(); i++) {
            JSONObject item = modes.optJSONObject(i);
            if (item != null && "master".equals(item.optString("mode"))) return false;
        }
        modes.put(new JSONObject(section));
        return true;
    }

    static boolean supports(String file) {
        return UNIT.equals(file) || VENDOR.equals(file) || ALGO.equals(file);
    }

    /** Returns null when no safe substitution is available. */
    static String patch(String file, String raw, boolean style) throws JSONException {
        return patch(file, raw, style, false);
    }

    static String patch(String file, String raw, boolean style, boolean xpanPair) throws JSONException {
        if (!supports(file)) return null;
        String text = MasterM1State.stripJsonComments(raw).trim();
        if (text.isEmpty()) return null;
        JSONObject root = text.charAt(0) == '{' ? new JSONObject(text) : null;
        if (ALGO.equals(file)) {
            if (root == null || !prepareMaster(root.optJSONArray(CAPTURE), xpanPair, true)
                    || !prepareMaster(root.optJSONArray(PREVIEW), xpanPair, false)) return null;
            return root.toString();
        }

        if (UNIT.equals(file)) {
            // ApsUtils.parseJsonJSONObject uses string values directly, without Type/Count rows.
            JSONObject tags = root == null ? null : root.optJSONObject("vendor_tag_type_values");
            if (tags == null || tags.length() == 0) return null;
            applyTags((name, type, value) -> tags.put(name, value), style);
            return root.toString();
        }

        JSONArray rows = root != null ? root.optJSONArray("file_data")
                : text.charAt(0) == '[' ? new JSONArray(text) : null;
        if (rows == null || rows.length() == 0) return null;
        Map<String, JSONObject> byName = new HashMap<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || row.optString("VendorTag").isEmpty()) return null;
            byName.put(row.optString("VendorTag"), row);
        }
        applyTags((name, type, value) -> {
            JSONObject row = byName.get(name);
            if (row == null) {
                row = new JSONObject().put("VendorTag", name);
                rows.put(row);
            }
            row.put("Type", type).put("Count", "1").put("Value", value);
        }, style);
        return root == null ? rows.toString() : root.toString();
    }

    private interface TagWriter {
        void put(String name, String type, String value) throws JSONException;
    }

    private static void applyTags(TagWriter tags, boolean style) throws JSONException {
        tags.put(MasterBaseline.VERSION_KEY, "Float", MasterM1State.VERSION_STR);
        tags.put(RAW, "Byte", "0");
        tags.put(SAT, "Byte", "0");
        if (style) {
            tags.put(STYLE, "Byte", "1");
            tags.put(LABEL, "Byte", "1");
            tags.put(SHUTTER, "Byte", "1");
            // Camera 7.006.424 checks bits 0 and 1 for its custom preset UI.
            tags.put(PRESET_FLAGS, "Int32", "3");
        }
    }

    // Both halves must succeed before this local JSON object can be published.
    private static boolean prepareMaster(JSONArray modes, boolean xpanPair, boolean capture)
            throws JSONException {
        if (modes == null) return false;
        JSONObject source = null;
        JSONObject master = null;
        for (int i = 0; i < modes.length(); i++) {
            JSONObject item = modes.optJSONObject(i);
            if (item == null) return false;
            String mode = item.optString("mode");
            if ("master".equals(mode)) {
                if (!xpanPair || master != null) return false;
                master = item;
            }
            if ("professional".equals(mode)) {
                if (source != null) return false;
                source = item;
            }
        }
        if (source == null) return false;
        JSONArray entities = source.optJSONArray("entity");
        if (entities == null || entities.length() == 0) return false;
        if (!xpanPair) {
            modes.put(new JSONObject(source.toString()).put("mode", "master"));
            return true;
        }

        // An unmodified XPAN pair from this invocation is the only pre-existing master we own.
        if (master == null || !matchesTemplate(master, new JSONObject(capture ? XPAN_CAPTURE : XPAN_PREVIEW))) {
            return false;
        }
        JSONObject rear = null;
        for (int i = 0; i < entities.length(); i++) {
            JSONObject entity = entities.optJSONObject(i);
            if (entity == null) return false;
            if (entity.optInt("id", -1) == 0) {
                if (rear != null) return false;
                rear = entity;
            }
        }
        if (rear == null || rear.optInt("enable", 1) != 1) return false;
        JSONObject target = master.getJSONArray("entity").getJSONObject(0);
        if (capture) {
            // Union enabled rear algorithms only. Keep XPAN's front no-op and every original
            // professional, professionalFull, common and xpan section intact.
            for (Iterator<?> keys = rear.keys(); keys.hasNext();) {
                String key = keys.next().toString();
                if (key.startsWith("aps_algo_") && !"aps_algo_none".equals(key)
                        && rear.optInt(key, 0) == 1) target.put(key, 1);
            }
            return true;
        }
        JSONObject pipes = rear.optJSONObject("pipelines");
        JSONObject preview = pipes == null ? null : pipes.optJSONObject("preview");
        if (preview == null || preview.optInt("enable", 1) != 1) return false;
        JSONArray nodes = preview.optJSONArray("algo_list");
        if (nodes == null || nodes.length() == 0) return false;
        JSONArray shared = target.getJSONObject("pipelines").getJSONObject("preview")
                .getJSONArray("algo_list");
        Set<String> enabled = new HashSet<>();
        enabled.add("preview_default");
        for (int i = 0; i < nodes.length(); i++) {
            if (!(nodes.opt(i) instanceof String name) || name.isEmpty()) return false;
            if (enabled.add(name)) shared.put(name);
        }
        return true;
    }

    /** org.json does not guarantee object key order. Only the template controls recursion. */
    private static boolean matchesTemplate(Object actual, Object template) throws JSONException {
        if (template instanceof JSONObject obj) {
            if (!(actual instanceof JSONObject value) || obj.length() != value.length()) return false;
            for (Iterator<?> keys = obj.keys(); keys.hasNext();) {
                String key = keys.next().toString();
                if (!matchesTemplate(value.opt(key), obj.get(key))) return false;
            }
            return true;
        }
        if (template instanceof JSONArray arr) {
            if (!(actual instanceof JSONArray value) || arr.length() != value.length()) return false;
            for (int i = 0; i < arr.length(); i++) {
                if (!matchesTemplate(value.get(i), arr.get(i))) return false;
            }
            return true;
        }
        return template.equals(actual);
    }
}
