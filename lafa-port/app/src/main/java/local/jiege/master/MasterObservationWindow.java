package local.jiege.master;

import java.util.UUID;

/**
 * Pure C0 observation window. This reports what hooks happened to observe; it is not a camera
 * session, capability profile, photo receipt, or Master activation receipt.
 */
public final class MasterObservationWindow {
    private final UUID request;
    private final UUID observation = UUID.randomUUID();
    private final long untilWall;
    private final long expiresElapsed;
    private String factory;
    private String requestedMode;
    private String activeMode;
    private String activeType;
    private String route;
    private String version;
    private String v1;
    private int cameraId = -1;
    private int enters;
    private boolean inconsistent;
    private boolean closed;

    public MasterObservationWindow(UUID request, long untilWall, long expiresElapsed) {
        if (request == null || untilWall < 0 || expiresElapsed < 0) throw new IllegalArgumentException("window");
        this.request = request;
        this.untilWall = untilWall;
        this.expiresElapsed = expiresElapsed;
    }

    public UUID request() { return request; }
    public UUID observation() { return observation; }
    public long untilWall() { return untilWall; }

    public synchronized boolean live(long elapsedNow) {
        if (closed || elapsedNow < 0 || elapsedNow >= expiresElapsed) {
            closed = true;
            return false;
        }
        return true;
    }

    public synchronized void close() { closed = true; }

    public synchronized void factory(String name, String type, long elapsedNow) {
        if (!live(elapsedNow) || !"professional".equals(name)) return;
        factory = type;
    }

    /** A switch is only intent: clear the old active mode until onStart confirms the new object. */
    public synchronized void modeSwitch(String name, long elapsedNow) {
        if (!live(elapsedNow)) return;
        requestedMode = name;
        activeMode = null;
        activeType = null;
        route = null;
        cameraId = -1;
        inconsistent = false;
    }

    /** Bind only on a real BaseMode.onStart for one of the known professional classes. */
    public synchronized void entered(String name, String type, long elapsedNow) {
        if (!live(elapsedNow)) return;
        if (!known(type) || (name != null && !"professional".equals(name))) {
            requestedMode = name;
            activeMode = null;
            activeType = null;
            route = null;
            cameraId = -1;
            inconsistent = false;
            return;
        }
        activeMode = "professional";
        activeType = type;
        requestedMode = "professional";
        route = null;
        cameraId = -1;
        inconsistent = false;
        enters++;
    }

    public synchronized void version(float value, long elapsedNow) {
        if (live(elapsedNow) && Float.isFinite(value)) version = merge(version, Float.toString(value));
    }

    public synchronized void v1(boolean value, long elapsedNow) {
        if (live(elapsedNow)) v1 = merge(v1, Boolean.toString(value));
    }

    public synchronized void aps(String key, int id, String value, long elapsedNow) {
        if (!live(elapsedNow) || !"professional".equals(activeMode) || !known(activeType)
                || !"professional_mode".equals(key)) return;
        if (id < 0 || !("professionalFull".equals(value) || "master".equals(value)
                || "professional".equals(value))) {
            inconsistent = true;
            return;
        }
        if (route != null && (cameraId != id || !route.equals(value))) inconsistent = true;
        cameraId = id;
        route = value;
    }

    public synchronized String summary(long elapsedNow, String note) {
        if (!live(elapsedNow) && note == null) note = "检查窗口已结束";
        String active = activeType == null ? "unobserved" : activeMode + " (" + activeType + ")";
        return "request=" + request + " observation=" + observation + "\n"
                + "factory=" + value(factory) + " requested=" + value(requestedMode)
                + " active=" + active + " enters=" + enters + "\n"
                + "aps=" + (inconsistent ? "inconsistent" : value(route) + "/" + cameraId)
                + " version=" + value(version) + " sdkV1=" + value(v1)
                + (note == null ? "" : "\n" + note);
    }

    private static boolean known(String type) {
        return "wm.j1".equals(type) || "wm.u".equals(type) || "wm.m0".equals(type);
    }

    private static String merge(String previous, String current) {
        return previous == null || previous.equals(current) ? current : "multiple";
    }

    private static String value(String s) { return s == null ? "unobserved" : s; }
}
