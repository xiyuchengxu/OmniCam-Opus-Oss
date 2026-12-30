package local.jiege.hook.modestate;

import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.io.FileOutputStream;

/**
 * Publishes the mode the camera is switching to, for the root module's mode-dependent mounts.
 *
 * The root module reads this signal for mode-dependent native patches (GR LMT redirect, XPAN
 * watermark isolation). The camera writes it before every mode switch.
 *
 * Path: /data/user/0/com.oplus.camera/files/jiege/live_mode
 */
public final class LiveMode {
    private static final File DIR = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final File FILE = new File(DIR, "live_mode");
    private static final File TMP = new File(DIR, "live_mode.tmp");
    private static final String MODE_KEY = "pref_camera_mode_key";

    private static volatile String last;
    private static volatile long lastWriteAt;

    private LiveMode() {}

    public static String currentMode() {
        return last;
    }

    /** Records the mode being entered. Written atomically so the reader never sees half a name. */
    public static void write(String mode) {
        if (mode == null || mode.isEmpty() || mode.equals(last)) return;
        try {
            //noinspection ResultOfMethodCallIgnored
            DIR.mkdirs();
            FileOutputStream out = new FileOutputStream(TMP);
            try {
                out.write(mode.getBytes("UTF-8"));
            } finally {
                out.close();
            }
            if (!TMP.renameTo(FILE)) {
                //noinspection ResultOfMethodCallIgnored
                FILE.delete();
                //noinspection ResultOfMethodCallIgnored
                TMP.renameTo(FILE);
            }
            last = mode;
            lastWriteAt = System.currentTimeMillis();
        } catch (Throwable ignored) {
            // A missing signal only costs freshness: the module falls back to "not professional".
        }
        // 第268轮：XPAN 的 HDR 指令补丁只在 XPAN 会话里生效（否则普通照片也会走 XPAN 那条
        // HDR 分支，跳过 HDR→SDR 转换，落线性暗帧）。这里跟着模式切换打/还原。
        local.jiege.hook.xpan.XpanHdrGate.onMode(mode);
        local.jiege.hook.preview.ViewfinderHdr.onMode(mode);
    }

    /**
     * Launch restores the last mode through DataManager, not through ModeSwitch.switch, so the
     * switch hook alone leaves the signal missing until the user touches the mode bar. Poll the
     * mode the camera keeps in DataManager (the value HighPixelLiveColor reads) and publish it.
     *
     * DataManager updates a little after the switch hook fires, so the poll would otherwise write
     * the *old* mode back right after a switch and make the module swap the tables twice. Stay
     * quiet for a moment after any hook write and let the hook's value stand.
     */
    public static void startWatcher(final ClassLoader loader) {
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(2500);
                } catch (InterruptedException stopped) {
                    return;
                }
                Object key = null;
                while (!Thread.currentThread().isInterrupted()) {
                    try {
                        if (System.currentTimeMillis() - lastWriteAt > 2500) {
                            if (key == null) {
                                key = XposedHelpers.callStaticMethod(
                                        XposedHelpers.findClass("gb.a", loader), "b", MODE_KEY);
                            }
                            Object manager = XposedHelpers.callStaticMethod(
                                    XposedHelpers.findClass(
                                            "com.oplus.camera.data.DataManager", loader),
                                    "getInstance");
                            Object mode = XposedHelpers.callMethod(manager, "b", key, "common");
                            if (mode instanceof String) write((String) mode);
                        }
                    } catch (Throwable ignored) {
                        // DataManager is not up yet (or the key factory is missing): retry later.
                    }
                    try {
                        Thread.sleep(400);
                    } catch (InterruptedException stopped) {
                        return;
                    }
                }
            }
        }, "jiege-live-mode");
        thread.setDaemon(true);
        thread.start();
    }
}
