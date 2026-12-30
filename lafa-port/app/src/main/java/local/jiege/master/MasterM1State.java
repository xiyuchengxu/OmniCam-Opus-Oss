package local.jiege.master;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Pure Java 17 core for GT8 Pro Master Mode M1 experimental state, 7-layer fail-closed gate,
 * comment-aware JSON sanitization, JPEG header validation, and session/capture receipt tracking.
 *
 * <p>Zero Android or Xposed dependencies so offline javac tests exercise the exact production logic.
 */
public final class MasterM1State {
    public static final String VERSION_STR = "2.0";
    public static final float VERSION_FLOAT = 2.0f;
    public static final long STOCK_UNIT_LEN = 21575L;
    public static final String STOCK_UNIT_SHA = Gt8MasterController.UNIT;
    public static final String STOCK_FEAT_SHA = Gt8MasterController.STOCK;
    public static final String HP_FEAT_SHA = Gt8MasterController.HP;
    public static final String LMT_LUMA_SHA =
            "88fc386efcbcffd7fdddbda6723e31cb03a9183e93699bfad51638ba2089605b";

    private MasterM1State() {}

    public static boolean previewForMode(boolean master, String mode) {
        return master && ("professional".equals(mode) || "master".equals(mode));
    }

    public record RootMirror(boolean valid, boolean enabled, long gen, boolean lmt,
                             String unitSha, String featSha, String reason, MasterProfile profile, String config) {
        static RootMirror invalid(String reason) {
            return new RootMirror(false, false, 0L, false, "", "", reason, null, "");
        }
    }

    public record GateDecision(boolean active, long generation, boolean previewLmt,
                               boolean stylePanel, String reason) {
        public static GateDecision inactive(long gen, String reason) {
            return new GateDecision(false, gen, false, false, reason);
        }
    }

    public static RootMirror parseRootMirror(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > 4096) {
            return RootMirror.invalid("mirror_missing");
        }
        Map<String, String> kv = new HashMap<>();
        for (String line : raw.split("\\r?\\n")) {
            int eq = line.indexOf('=');
            if (eq <= 0 || kv.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim()) != null) {
                return RootMirror.invalid("bad_field");
            }
        }
        if (!"2".equals(kv.get("schema")) || !kv.keySet().equals(MIRROR_FIELDS)) {
            return RootMirror.invalid("bad_schema");
        }
        long gen;
        try {
            gen = Long.parseLong(kv.getOrDefault("gen", "0"));
        } catch (NumberFormatException e) {
            return RootMirror.invalid("bad_gen");
        }
        if (!("1".equals(kv.get("enabled")) || "0".equals(kv.get("enabled")))
                || !("on".equals(kv.get("lmt")) || "off".equals(kv.get("lmt")))) {
            return RootMirror.invalid("bad_flags");
        }
        boolean en = "1".equals(kv.get("enabled"));
        boolean lmt = "on".equals(kv.get("lmt"));
        String unit = kv.getOrDefault("unit", "");
        String feat = kv.getOrDefault("feat", "");
        String reason = kv.getOrDefault("reason", "");
        if (en && !("enabled".equals(reason) || "reconciled".equals(reason) || "lmt_updated".equals(reason)))
            return RootMirror.invalid("bad_reason");
        MasterProfile profile = MasterProfile.parse(kv.get("pop"), kv.get("xpan"), kv.get("hp"));
        if (gen < 1 || !Long.toString(gen).equals(kv.get("gen")) || (en && profile == null)
                || (!en && lmt)) return RootMirror.invalid("bad_state");
        return new RootMirror(true, en, gen, lmt, unit, feat, reason, profile, kv.get("config"));
    }

    static boolean supportedTables(RootMirror mirror) {
        return mirror.profile() != null && mirror.profile().accepts(
                mirror.config(), mirror.unitSha(), mirror.featSha());
    }

    private static final java.util.Set<String> MIRROR_FIELDS = java.util.Set.of(
            "schema", "enabled", "gen", "lmt", "unit", "feat", "reason", "pop", "xpan", "hp", "config");

    /** A stale profile can indicate a mode switch or a different mount namespace. */
    public static GateDecision evaluateGate(
            boolean isLafa,
            boolean settingEnabled,
            boolean styleSetting,
            MasterProfile settings,
            boolean rollbackMarker,
            long unitFileLen,
            String mirrorText) {
        RootMirror mirror = parseRootMirror(mirrorText);
        long gen = mirror.valid() ? mirror.gen() : 0L;
        if (!isLafa) return GateDecision.inactive(gen, "机型、系统或相机版本未确认");
        if (rollbackMarker) return GateDecision.inactive(gen, "已置回退标记 (gt8_master_m1_off)");
        if (!settingEnabled) return GateDecision.inactive(gen, "M1 大师开关未开启");
        if (!mirror.valid() || !mirror.enabled() || mirror.gen() < 1) {
            return GateDecision.inactive(gen, "KSU 模块状态未就绪 (" + mirror.reason() + ")");
        }
        if (!supportedTables(mirror)) return GateDecision.inactive(gen, "unit/feature 哈希不匹配");
        if (!mirror.profile().equals(settings)) return GateDecision.inactive(gen, "拍摄开关与 KSU 回执未同步");
        if (unitFileLen != settings.length()) return GateDecision.inactive(gen, "相机进程看到的 unit 配置长度不匹配");
        return new GateDecision(true, mirror.gen(), mirror.lmt(), styleSetting, settings.description());
    }

    public static GateDecision checkGeneration(GateDecision gate, long requested, long injected) {
        if (!gate.active()) return gate;
        if (requested <= 0 || gate.generation() != requested)
            return GateDecision.inactive(gate.generation(), "设置与 KSU 回执不一致，请关闭后重新开启");
        if (injected != 0 && injected != requested)
            return GateDecision.inactive(gate.generation(), "相机仍有旧配置，请重开相机");
        return gate;
    }

    /** Strips UTF-8 BOM, // line comments, and block comments outside JSON string literals. */
    public static String stripJsonComments(String text) {
        if (text == null || text.isEmpty()) return "";
        int start = 0;
        while (start < text.length() && (text.charAt(start) == '\uFEFF'
                || Character.isWhitespace(text.charAt(start)))) {
            start++;
        }
        StringBuilder out = new StringBuilder(text.length() - start);
        boolean inString = false;
        boolean escaped = false;
        int n = text.length();
        for (int i = start; i < n; i++) {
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
            if (c == '/' && i + 1 < n && text.charAt(i + 1) == '/') {
                i += 2;
                while (i < n && text.charAt(i) != '\n') i++;
                if (i < n) out.append('\n');
                continue;
            }
            if (c == '/' && i + 1 < n && text.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < n && !(text.charAt(i) == '*' && text.charAt(i + 1) == '/')) i++;
                i++; // skip '/'
                continue;
            }
            out.append(c);
        }
        return out.toString();
    }

    /** A callback can confirm JPEG boundaries, never decode quality or a MediaStore commit. */
    public static boolean isJpegValid(byte[] data) {
        return data != null && data.length > 1024
                && (data[0] & 0xFF) == 0xFF
                && (data[1] & 0xFF) == 0xD8
                && (data[data.length - 2] & 0xFF) == 0xFF
                && (data[data.length - 1] & 0xFF) == 0xD9;
    }

    /** In 7.006.424 source 5 is a side channel and source 6 is consumeQuickImage. */
    public static boolean candidateImage(int source, int format) {
        return source >= 0 && source != 5 && source != 6 && format != 32;
    }

    public static boolean isKnownProOrMasterClass(String type) {
        return "wm.j1".equals(type) || "wm.u".equals(type) || "wm.m0".equals(type);
    }

    /** Thread-safe live camera session and capture telemetry tracker. */
    public static final class SessionTracker {
        private long serial;
        private UUID session;
        private String factoryClass;
        private String enteredClass;
        private int enterCount;
        private int popStarts, xpanStarts, hpStarts, masterStarts;
        private String apsRoute;
        private int cameraId = -1;
        private boolean mixedRoute;
        private Float versionRead;
        private Boolean sdkV1;
        private boolean vendorPatched;
        private boolean algoPatched;
        private int inFlight;
        private int captureCount;
        private boolean jpgComplete;
        private long lastBytes;
        private long shutterWall;
        private long storageWall;
        private int storedWidth;
        private int storedHeight;
        private boolean previewMaster;

        public synchronized void onFactory(String modeName, String className) {
            if ("professional".equals(modeName)) {
                factoryClass = className;
            }
        }

        // BasicTone can initialize inside onStart, before the successful entry receipt.
        // Never count a constructor or a pending start as an actual mode visit.
        public synchronized void onStarting(String modeName, String className) {
            previewMaster = "wm.m0".equals(className)
                    && (modeName == null || "professional".equals(modeName));
        }

        public synchronized boolean masterPreview(String mode) {
            return previewForMode(previewMaster, mode);
        }

        public synchronized void onModeSwitch() {
            previewMaster = false;
            session = null;
            enteredClass = null;
            apsRoute = null;
            cameraId = -1;
            mixedRoute = false;
            inFlight = 0;
            captureCount = 0;
            lastBytes = 0;
            jpgComplete = false;
            shutterWall = 0;
            storageWall = 0;
            storedWidth = 0;
            storedHeight = 0;
        }

        public synchronized void onEntered(String modeName, String className) {
            onModeSwitch();
            // Process-local onStart counts. Constructors, requests and settings are not visits.
            if ("retroCamera".equals(modeName)) popStarts++;
            if ("xpan".equals(modeName)) xpanStarts++;
            if ("highPixel".equals(modeName)) hpStarts++;
            if (!isKnownProOrMasterClass(className)
                    || (modeName != null && !"professional".equals(modeName))) {
                return;
            }
            previewMaster = "wm.m0".equals(className);
            if (previewMaster) masterStarts++;
            serial++;
            session = UUID.randomUUID();
            enteredClass = className;
            enterCount++;
        }

        public synchronized void onApsRoute(String key, int camId, String route) {
            if (!"professional_mode".equals(key)) return;
            if (enteredClass != null && isKnownProOrMasterClass(enteredClass)) {
                if (camId < 0 || !("professional".equals(route) || "professionalFull".equals(route)
                        || "master".equals(route)) || (apsRoute != null
                        && (camId != cameraId || !apsRoute.equals(route)))) {
                    mixedRoute = true;
                }
                cameraId = camId;
                apsRoute = route;
            }
        }

        public synchronized void onVersionRead(float value) {
            if (Float.isFinite(value)) versionRead = value;
        }

        public synchronized void onSdkV1(boolean value) {
            sdkV1 = value;
        }

        public synchronized void onConfigPatched(boolean vendor, boolean algo) {
            if (vendor) vendorPatched = true;
            if (algo) algoPatched = true;
        }

        public synchronized void onCaptureStarted(UUID startedIn, long wallMs) {
            if (session == null || !session.equals(startedIn)) return;
            inFlight++;
            shutterWall = wallMs;
            storageWall = 0;
            storedWidth = 0;
            storedHeight = 0;
        }

        /** Separate observation of the storage callback for the most recent shutter. Android
         *  may defer or skip this callback. A timestamp match cannot verify the saved file. */
        public synchronized void onStorage(UUID observedIn, String mode, String format,
                                           long takenAt, long now, int width, int height) {
            if (session == null || !session.equals(observedIn) || shutterWall <= 0
                    || !("professional".equals(mode) || "professional_mode".equals(mode) || "master".equals(mode))
                    || !"jpeg".equals(format) || width <= 0 || height <= 0 || takenAt < shutterWall
                    || takenAt > now || takenAt - shutterWall > 60_000 || takenAt <= storageWall) return;
            storageWall = takenAt;
            storedWidth = width;
            storedHeight = height;
        }

        public synchronized UUID pendingSession() {
            return inFlight > 0 ? session : null;
        }

        public synchronized void onImageReceived(UUID observedIn, byte[] bytes) {
            if (session == null || !session.equals(observedIn) || inFlight == 0
                    || bytes == null || bytes.length < 2 || bytes[0] != (byte) 0xff || bytes[1] != (byte) 0xd8) return;
            inFlight--;
            captureCount++;
            lastBytes = bytes.length;
            jpgComplete = isJpegValid(bytes);
        }

        public synchronized void onMaxRouteCleared() {
            if ("master".equals(apsRoute)) {
                apsRoute = "professional";
            }
        }

        public synchronized long serial() { return serial; }
        public synchronized UUID session() { return session; }
        public synchronized String factoryClass() { return factoryClass; }
        public synchronized String enteredClass() { return enteredClass; }
        public synchronized String apsRoute() { return mixedRoute ? null : apsRoute; }
        public synchronized String currentApsRoute() { return apsRoute; }
        public synchronized int cameraId() { return mixedRoute ? -1 : cameraId; }
        public synchronized Float versionRead() { return versionRead; }
        public synchronized Boolean sdkV1() { return sdkV1; }
        public synchronized int captureCount() { return captureCount; }
        public synchronized boolean jpgComplete() { return jpgComplete; }
        public synchronized long lastBytes() { return lastBytes; }
        public synchronized boolean drained() { return inFlight == 0; }
        public synchronized boolean storageObserved() { return storageWall > 0; }

        public synchronized String summary(GateDecision gate, String hookCoverage) {
            String gateStr = gate.active()
                    ? "前置条件通过 (gen=" + gate.generation()
                      + ", " + gate.reason() + ", LMT=" + (gate.previewLmt() ? "on" : "off")
                      + ", 风格面板=" + (gate.stylePanel() ? "on" : "off") + ")"
                    : "关闭 (" + gate.reason() + ")";
            String clsStr = enteredClass == null ? "未进入专业/大师" : enteredClass
                    + ("wm.m0".equals(enteredClass) ? " [MasterCapMode]" : " [原厂专业]")
                    + " (进入 " + enterCount + " 次)";
            String apsStr = mixedRoute ? "多路或未知，无法确认"
                    : apsRoute == null ? "未观测" : apsRoute + " / camId=" + cameraId;
            String verStr = (versionRead == null ? "未读" : Float.toString(versionRead))
                    + " · SDK V1=" + (sdkV1 == null ? "未读" : Boolean.toString(sdkV1))
                    + " · 注入(tag=" + vendorPatched + ", algo=" + algoPatched + ")";
            String capStr = "本次 JPEG 回调 " + captureCount + " 次"
                    + (lastBytes > 0 ? " · 最近 " + lastBytes + " B，" + (jpgComplete ? "首尾标记完整" : "标记或长度异常") : "")
                    + " · 未匹配请求 " + inFlight;
            String storage = storageObserved() ? storedWidth + " × " + storedHeight : "未观测";
            return "M1 门控：" + gateStr
                    + "\n本进程进入次数 · POP " + popStarts + " · XPAN " + xpanStarts
                    + " · 超清 " + hpStarts + " · 大师 " + masterStarts
                    + "\n工厂候选：" + (factoryClass == null ? "未观测" : factoryClass)
                    + " · 活动类：" + clsStr
                    + "\nAPS 路由：" + apsStr
                    + "\n版本与配置：" + verStr
                    + "\n" + capStr
                    + "\n最近一次 JPG 存储回调：" + storage + "（未验证文件）"
                    + (hookCoverage == null || hookCoverage.isEmpty() ? "" : "\n" + hookCoverage);
        }
    }
}
