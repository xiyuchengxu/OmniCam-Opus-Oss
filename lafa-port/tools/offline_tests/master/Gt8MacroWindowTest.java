package local.jiege.hook.unlock25mp;

import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONObject;

/** Test the actual zoom clauses given to APS. No device or vendor files required. */
public final class Gt8MacroWindowTest {
    private static JSONObject window() throws Exception {
        return new JSONObject("{or:{and2:{gt:[zoomRatio,0.9],lt:[zoomRatio,1.1]},"
                + "and:{gt:[zoomRatio,2.95],lt:[zoomRatio,3.05]}}}");
    }

    private static boolean matches(JSONObject root, double zoom, int pipeline) throws Exception {
        for (String key : new String[]{"and", "and2"}) {
            JSONObject b = root.getJSONObject("or").getJSONObject(key);
            JSONArray role = b.optJSONArray("eq");
            if (role != null && (!"currentPipeline".equals(role.getString(0)) || role.getInt(1) != pipeline))
                continue;
            if (zoom > b.getJSONArray("gt").getDouble(1) && zoom < b.getJSONArray("lt").getDouble(1))
                return true;
        }
        return false;
    }

    public static void main(String[] args) throws Exception {
        JSONObject root = window();
        Unlock25mp.widenZoom(root);
        Unlock25mp.widenZoom(root);
        for (double z : new double[]{2.7, 2.85, 3.0}) {
            if (matches(root, z, 1) || matches(root, z, 0) || !matches(root, z, 2))
                throw new AssertionError("physical lens at " + z);
        }
        if (!matches(root, 0.875, 1) || !matches(root, 1.0, 1)
                || matches(root, 2.0, 1) || matches(root, 3.1, 2))
            throw new AssertionError("zoom limits");
        root.getJSONObject("or").getJSONObject("and").put("eq", new JSONArray().put("other").put(1));
        try {
            Unlock25mp.widenZoom(root);
            throw new AssertionError("must not overwrite unrelated gate");
        } catch (IOException expected) {
            System.out.println("PASS 25MP automatic macro fallback and genuine tele zoom window");
        }
    }
}
