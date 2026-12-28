package local.jiege.hook.master;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import local.jiege.master.MasterBaseline;
import org.json.JSONArray;
import org.json.JSONObject;

/** Run on a host with Android-compatible org.json. No Android runtime or device access. */
public final class MasterM1ConfigTest {
    private static final String PRESET_FLAGS = "com.oplus.camera.master.preset.function.flags";
    private static final String CAPTURE = "aps_capture_configs";
    private static final String PREVIEW = "aps_preview_configs";

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void testUnit(String stock) throws Exception {
        JSONObject original = new JSONObject(stock);
        String map = "vendor_tag_type_values";
        JSONObject vendor = original.getJSONObject(map);
        String version = MasterBaseline.VERSION_KEY;
        String raw = "com.oplus.feature.master.hq.raw.support";
        String sat = "com.oplus.feature.master.mode.sat.support";
        String style = "com.oplus.feature.effect.style.support";
        String parallel = "com.oplus.master.mode.aps.parallel.support";
        require(!vendor.has(version) && vendor.length() == 17, "unexpected GT8 unit fixture");
        for (boolean panel : new boolean[] {false, true}) {
            String patched = MasterM1Config.patch(MasterM1Config.UNIT, stock, panel);
            JSONObject updated = new JSONObject(patched);
            JSONObject tags = updated.getJSONObject(map);
            require(tags.length() == vendor.length() + (panel ? 7 : 3), "wrong number of tags");
            for (Iterator<?> it = vendor.keys(); it.hasNext();) {
                String key = it.next().toString();
                require(vendor.getString(key).equals(tags.getString(key)), "stock tag changed: " + key);
            }
            require("2.0".equals(tags.getString(version)) && "0".equals(tags.getString(sat))
                    && "0".equals(tags.getString(raw)) && !tags.has(parallel), "unit tags");
            require(tags.has(style) == panel, "style switch ignored");
            require(panel ? "3".equals(tags.getString(PRESET_FLAGS)) : !tags.has(PRESET_FLAGS),
                    "custom presets must be tied to the style panel");
            updated.put(map, vendor);
            require(updated.toString().equals(original.toString()), "changed non-vendor unit data");
            require(patched.equals(MasterM1Config.patch(MasterM1Config.UNIT, patched, panel)), "duplicate tags");
        }
    }

    private static JSONArray masterEntities(JSONObject root, String section) throws Exception {
        JSONArray modes = root.getJSONArray(section);
        JSONObject master = modes.getJSONObject(modes.length() - 1);
        require("master".equals(master.getString("mode")), "missing master in " + section);
        return master.getJSONArray("entity");
    }

    private static JSONObject masterPreview(JSONObject root) throws Exception {
        return masterEntities(root, PREVIEW).getJSONObject(0).getJSONObject("pipelines").getJSONObject("preview");
    }

    private static void testSharedAlgorithms() throws Exception {
        // Simulate both POP states after PopFrontBasicTone. Use distinct source flags, the
        // original XPAN filter pipeline and an out-of-order professional camera ID.
        String input = """
                {
                  "aps_capture_configs": [
                    {"mode":"common","entity":[{"id":1,"aps_algo_basic_tone":0}]},
                    {"mode":"xpan","entity":[{"id":0,"aps_algo_filter":1}]},
                    {"mode":"professionalFull","entity":[{"id":0,"aps_algo_hybridraw":1}]},
                    {"mode":"professional","entity":[{"id":4,"aps_algo_fusion":1},
                     {"id":0,"enable":1,"aps_algo_filter":0,"aps_algo_hdr":1,"aps_algo_none":0,
                      "aps_algo_pf":0,"aps_algo_basic_tone":0,"metadata":1}]}
                  ],
                  "aps_preview_configs": [
                    {"mode":"xpan","entity":[{"id":0}]},
                    {"mode":"professional","entity":[{"id":0,"pipelines":{"preview":{
                      "enable":1,"algo_list":["preview_rectify","preview_default","preview_rectify"]}}}]}
                  ]
                }
                """;
        for (int pop : new int[] {0, 1}) {
            JSONObject original = new JSONObject(input);
            original.getJSONArray(CAPTURE).getJSONObject(0).getJSONArray("entity")
                    .getJSONObject(0).put("aps_algo_basic_tone", pop);
            MasterM1Config.XpanPatch xpan = MasterM1Config.patchXpanAlgo("\uFEFF// camera\n" + original);
            require(xpan != null && xpan.addedPair(), "XPAN provenance");
            JSONObject solo = new JSONObject(xpan.json());
            JSONObject capture = masterEntities(solo, CAPTURE).getJSONObject(0);
            require(capture.getInt("aps_algo_filter") == 1 && capture.getInt("aps_algo_hdr") == 0
                    && masterPreview(solo).getJSONArray("algo_list").toString().equals("[\"preview_default\"]"),
                    "XPAN alone must keep its original nodes");
            require(MasterM1Config.patchXpanAlgo(xpan.json()) == null, "duplicate XPAN sections");
            require(MasterM1Config.patch(MasterM1Config.ALGO, xpan.json(), true) == null,
                    "never reinterpret matching ROM sections without provenance");
            String patched = MasterM1Config.patch(MasterM1Config.ALGO, xpan.json(), true, xpan.addedPair());
            require(patched != null, "shared master config");
            JSONObject shared = new JSONObject(patched);
            for (String key : new String[] {CAPTURE, PREVIEW}) {
                JSONArray source = original.getJSONArray(key);
                JSONArray merged = shared.getJSONArray(key);
                require(merged.length() == source.length() + 1, "duplicate master " + key);
                for (int i = 0; i < source.length(); i++) {
                    require(source.getJSONObject(i).toString().equals(merged.getJSONObject(i).toString()),
                            "modified " + key + " mode " + i);
                }
            }
            JSONArray entities = masterEntities(shared, CAPTURE);
            JSONObject rear = entities.getJSONObject(0);
            require(entities.length() == 2 && entities.getJSONObject(1).getInt("aps_algo_none") == 1,
                    "XPAN front no-op");
            require(rear.getInt("aps_algo_hdr") == 1 && rear.getInt("aps_algo_fusion") == 0
                    && !rear.has("aps_algo_hybridraw") && !rear.has("metadata") && !rear.has("aps_algo_none"),
                    "professional rear algorithm isolation");
            for (String key : new String[] {"filter", "basic_tone", "rotate_mirror", "mfnr", "cfr",
                    "hdr_transform", "super_raw", "raw2yuv", "rectify", "watermark", "upscale", "face_info"}) {
                require(rear.getInt("aps_algo_" + key) == 1, "lost XPAN " + key);
            }
            JSONObject preview = masterPreview(shared);
            require(preview.getInt("master_input_width") == 1440 && preview.getInt("output_height") == 1080
                    && preview.getJSONArray("algo_list").toString().equals("[\"preview_default\",\"preview_rectify\"]"),
                    "shared preview nodes or geometry");
            require(MasterM1Config.patchXpanAlgo(patched) == null
                    && MasterM1Config.patch(MasterM1Config.ALGO, patched, true, true) == null, "repeat merge");
            require(MasterM1Config.patch(MasterM1Config.ALGO, xpan.json().replace("preview_default", "unknown"),
                    false, true) == null, "modified XPAN template");
            require(MasterM1Config.patch(MasterM1Config.ALGO, xpan.json().replace("professional\"", "other\""),
                    false, true) == null, "missing professional");
        }
        MasterM1Config.XpanPatch half = MasterM1Config.patchXpanAlgo(input.replaceFirst("\"xpan\"", "\"master\""));
        require(half != null && !half.addedPair(), "partial ROM pair cannot be claimed by XPAN");
        require(MasterM1Config.patch(MasterM1Config.ALGO, half.json(), false, half.addedPair()) == null,
                "do not overwrite partial ROM master");
    }

    public static void main(String[] args) throws Exception {
        Path stockPath = Path.of(args[0]);
        String stock = Files.readString(stockPath);
        testUnit(stock);
        for (String variant : new String[] {"pop_seed", "xpan", "xpan_pop"}) {
            testUnit(Files.readString(stockPath.getParent().resolveSibling(variant).resolve("camera_unit_config")));
        }
        String version = MasterBaseline.VERSION_KEY;
        String rows = "[{\"VendorTag\":\"" + version + "\",\"Value\":\"0\"}]";
        JSONArray legacy = new JSONArray(MasterM1Config.patch(MasterM1Config.VENDOR, "\uFEFF//tag\n" + rows, false));
        require(legacy.length() == 3 && "Float".equals(legacy.getJSONObject(0).getString("Type"))
                && "2.0".equals(legacy.getJSONObject(0).getString("Value")), "legacy override");
        String wrapped = "{\"file_data\":" + rows + ",\"value\":\"http://example\"}";
        JSONObject result = new JSONObject(MasterM1Config.patch(MasterM1Config.VENDOR, wrapped, true));
        require(result.getJSONArray("file_data").length() == 7
                && "http://example".equals(result.getString("value")), "wrapped tag list");
        JSONObject flags = result.getJSONArray("file_data").getJSONObject(6);
        require(PRESET_FLAGS.equals(flags.getString("VendorTag")) && "Int32".equals(flags.getString("Type"))
                && "1".equals(flags.getString("Count")) && "3".equals(flags.getString("Value")), "preset flags");
        String hp = "com.oplus.camera.hasselblad.super.definition.support";
        String extra = "[{\"VendorTag\":\"" + hp + "\",\"Value\":\"1\"},{\"VendorTag\":\""
                + PRESET_FLAGS + "\",\"Value\":\"0\"}]";
        JSONArray withHp = new JSONArray(MasterM1Config.patch(MasterM1Config.VENDOR, extra, true));
        require(withHp.length() == 8 && hp.equals(withHp.getJSONObject(0).getString("VendorTag"))
                && "1".equals(withHp.getJSONObject(0).getString("Value"))
                && "3".equals(withHp.getJSONObject(1).getString("Value")), "preserve HP, update existing flags");
        JSONArray noStyles = new JSONArray(MasterM1Config.patch(MasterM1Config.VENDOR, extra, false));
        require("0".equals(noStyles.getJSONObject(1).getString("Value")), "untouched ROM presets when off");
        require(MasterM1Config.patch("other_config", rows, true) == null, "wrong path");
        require(MasterM1Config.patch(MasterM1Config.VENDOR, stock, true) == null, "wrong schema");
        require(MasterM1Config.patch(MasterM1Config.UNIT, rows, true) == null, "wrong unit format");

        String pro = "{\"mode\":\"professional\",\"entity\":[{\"id\":0,\"preview_rectify\":1}]}";
        String pair = "{\"aps_capture_configs\":[" + pro + "],/*stock*/\"aps_preview_configs\":[" + pro + "]}";
        String patched = MasterM1Config.patch(MasterM1Config.ALGO, pair, false);
        JSONObject algo = new JSONObject(patched);
        for (String key : new String[] {"aps_capture_configs", "aps_preview_configs"}) {
            JSONArray modes = algo.getJSONArray(key);
            require(modes.length() == 2, "count");
            for (int i = 0; i < modes.length(); i++) {
                JSONObject section = modes.getJSONObject(i);
                require(section.length() == 2 && section.getString("mode").equals(i == 0 ? "professional" : "master"),
                        "changed original or wrong clone");
                JSONArray entities = section.getJSONArray("entity");
                require(entities.length() == 1 && entities.getJSONObject(0).length() == 2
                        && entities.getJSONObject(0).getInt("id") == 0
                        && entities.getJSONObject(0).getInt("preview_rectify") == 1, "entity");
            }
        }
        require(MasterM1Config.patch(MasterM1Config.ALGO, patched, false) == null, "duplicate master");
        require(MasterM1Config.patch(MasterM1Config.ALGO, pair.replace("aps_preview", "other"), false) == null,
                "partial clone");
        require(MasterM1Config.patch(MasterM1Config.ALGO, pair.replaceFirst("professional", "master"), false) == null,
                "existing master");
        testSharedAlgorithms();
        System.out.println("PASS GT8 four unit maps, HP + presets, paired APS clone and POP/XPAN/M1 isolation");
    }
}
