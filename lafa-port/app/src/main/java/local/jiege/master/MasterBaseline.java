package local.jiege.master;

import java.util.Objects;
import java.util.UUID;
import static local.jiege.master.Gt8MasterController.*;

/** Shared GT8 preflight rules and the C0 observation window. No activation side effects. */
public final class MasterBaseline {
    public static final long WINDOW_MS = 120_000L;
    public static final String PROCESS = "com.oplus.camera";
    public static final String WIDE21 = "d889921fd853160ded0905a06489e55c37ae7b18c314cf6a79ad5ce0e63dbea0";
    public static final String SELECTOR = "03bc5def5e85e3d9df00a041015ff822fbe96c221fc7091b8442d20aca346cd5";
    public static final String CAMERA_SHA = "a113c812175461191053d52f230b65df76b5a566be65d7a494702af310539cc3";
    public static final String SDK_SHA = "2492aa63cd5a5a01d0792fee11531ac984753010cf6b3dbf6434093a9bf33b71";
    public static final String VERSION_KEY = "com.oplus.feature.master.mode.version";
    public static final String NO_DATA = "未观测到";

    private MasterBaseline() {}

    /** Two independent, identical reads are required. They are NOT a configuration generation. */
    public static String problem(String raw) {
        return snapshotProblem(raw, false);
    }

    /** M1 verifies all three switches. Only C0 requires factory tables. */
    public static String m1Problem(String raw) {
        return snapshotProblem(raw, true);
    }

    public static String m1Problem(String raw, MasterProfile settings) {
        String problem = m1Problem(raw);
        if (problem != null) return problem;
        String[] v = raw.split("\\|", 8);
        return settings.equals(MasterProfile.parse(v[4], v[5], v[6])) ? null
                : "拍摄页开关与 KSU 回执未同步，请刷新拍摄页";
    }

    private static String snapshotProblem(String raw, boolean master) {
        if (raw == null || raw.length() > 2048) return "模块快照缺失或过长";
        String[] lines = raw.replaceFirst("\\r?\\n\\z", "").split("\\r?\\n", -1);
        if (lines.length != 2) return "模块快照格式异常，需要两行状态";
        if (!lines[0].equals(lines[1])) return "两次模块快照不一致，请稍后重试";
        String[] v = lines[0].split("\\|", -1);
        if (v.length != 14 || !"C0".equals(v[0])) return "模块快照格式异常，需要 14 个字段";
        if (!"1402".equals(v[1]) || !WIDE21.equals(v[2]) || !SELECTOR.equals(v[3]))
            return "需要配套的 Hydrogen 1.4.2 R3 KSU 模块";
        if (!"ok".equals(v[13])) return "模块已停用或正在维护";
        Flags want = new Flags(v[4], v[5], v[6]);
        Flags have = new Flags(v[7], v[8], v[9]);
        String[] hashes = v[11].split(":", -1);
        if (hashes.length != 2) return "无法校验相机配置哈希";
        if (master) return MasterProfile.problem(want, have, v[12], v[10], hashes[0], hashes[1]);
        boolean pop = "on".equals(v[4]) || "on".equals(v[7]) || "armed".equals(v[12]);
        boolean xpan = "on".equals(v[5]) || "on".equals(v[8]);
        if (pop || xpan) return "仅原厂对照观察需要关闭 POP 和 XPAN，大师模式支持同时开启";
        if (!"clear".equals(v[12])) return "POP 标记状态未知";
        if (!"off".equals(v[6]) || !"off".equals(v[9]))
            return "首次对照需要哈苏超清已关闭，不自动切换";
        return switch (checkTables(want, have, v[10], hashes[0], hashes[1])) {
            case NONE -> null;
            case POP_CONFLICT -> "POP 请求或回执未知，请稍后重试";
            case XPAN_CONFLICT -> "XPAN 请求或回执未知，请稍后重试";
            case HP_STATE -> "哈苏超清请求和回执未同步，请稍后重试";
            default -> "相机 unit/feature 配置或哈希不匹配";
        };
    }

    public static boolean compatible(String model, String device, String display, String camera, long code) {
        return "RMX5200".equals(model) && "RE6030L1".equals(device) && FIRMWARE.equals(display)
                && CAMERA.equals(camera) && code == 60000;
    }

    /** A short-lived window in ONE camera process. No image, path, location or EXIF is held. */
    public static final class Window {
        public final UUID request;
        public final UUID session = UUID.randomUUID();
        public final long start;
        private boolean closed;
        private String factory, mode, route, version, v1;
        private int cameraId = -1;
        private boolean mixed;
        private int visits;

        public Window(UUID request, long now) {
            this.request = Objects.requireNonNull(request);
            if (now < 0) throw new IllegalArgumentException("clock");
            this.start = now;
        }
        public synchronized boolean live(long now) {
            if (now < start || now - start >= WINDOW_MS) closed = true;
            return !closed;
        }
        public boolean matches(UUID id, UUID sid) { return request.equals(id) && session.equals(sid); }
        public synchronized void close() { closed = true; }
        private static boolean known(String type) {
            return "wm.j1".equals(type) || "wm.u".equals(type) || "wm.m0".equals(type);
        }
        public synchronized void factory(String name, String type, long now) {
            if (live(now) && "professional".equals(name)) factory = known(type) ? type : "未知类";
        }
        // Construction can happen before entry. Only onStart opens a route window.
        public synchronized void entered(String type, long now) {
            if (!live(now)) return;
            mode = known(type) ? type : null;
            if (mode != null) visits++;
            route = null;
            cameraId = -1;
            mixed = false;
        }
        public synchronized void aps(String key, int id, String result, long now) {
            if (!live(now) || mode == null || !"professional_mode".equals(key)) return;
            if (id < 0 || !("professionalFull".equals(result) || "professional".equals(result)
                    || "master".equals(result))) { mixed = true; return; }
            if (route != null && (id != cameraId || !route.equals(result))) mixed = true;
            cameraId = id;
            route = result;
        }
        public synchronized void appVersion(String key, float value, long now) {
            if (!live(now) || !VERSION_KEY.equals(key)) return;
            version = merge(version, Float.isFinite(value) ? Float.toString(value) : "未知");
        }
        public synchronized void sdkV1(boolean value, long now) {
            if (live(now)) v1 = merge(v1, Boolean.toString(value));
        }
        private static String merge(String previous, String current) {
            return previous == null || previous.equals(current) ? current : "多值";
        }
        private static String show(String value) { return value == null ? NO_DATA : value; }
        public synchronized String summary(long now) {
            if (!live(now)) return "检查已结束";
            String path = mixed ? "多路或未知，不作判定" : route == null ? NO_DATA : route + " / ID " + cameraId;
            return "专业工厂：" + show(factory) + "\n当前专业类：" + show(mode) + "（进入 " + visits + " 次）"
                    + "\nAPS：" + path + "\n本次窗口内版本读值：" + show(version) + " · SDK V1：" + show(v1);
        }
    }
}
