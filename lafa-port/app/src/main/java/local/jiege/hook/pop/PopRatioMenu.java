package local.jiege.hook.pop;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * POP ratio menu: the factory 宽幅 (wide) entry.
 *
 * <p>Measured on 7.006.424 (classes.dex, dexdump):
 * <ul>
 *   <li>{@code fe.d.o1()} (0x0206) asks {@code pa.s0.z0(mode, isFrontCamera,
 *       isFromMainMenuApp)}; {@code pa.s0.z0} (0x265c48) answers {@code isFromMainMenuApp &&
 *       !isFrontCamera && CameraConfig.z(mode, "com.oplus.camera.wide.frame.ratio.support.modelist")}
 *       (0x226c4c reads that list through {@code CameraConfig.u});</li>
 *   <li>when it is true, the scheduled {@code uc.c} runnable adds the entry through
 *       {@code ui.n4("pref_camera_photo_ratio_key", {"wide"})} (uc.c.run 0x009d..0x00a5), and
 *       {@code BaseMode} repeats the same check for its own ratio support (classes12.dex);</li>
 *   <li>the 全屏 (full) entry comes from the same {@code ui.n4} call with {@code {"full"}}
 *       (uc.c.run 0x00a3..0x00bc). Photo mode schedules it, retro mode does not - but the
 *       reference PND110 (Reno 17 Pro 302) POP declares only standard/square/16_9/wide, i.e. no
 *       全屏 at all, so this port does not add it either (measured 2026-12-21);</li>
 *   <li>{@code fe.d.<init>} (0x17d2ba..0x17d2e4) caches the modelist in {@code fe.d.d} and
 *       {@code fe.d.o1} uses it to reset a "wide" selection the current mode is not allowed.</li>
 * </ul>
 * lafa ships {@code common,professional,night}, so retroCamera never gets the 宽幅 entry; the
 * reference ROMs list {@code retroCamera} in the same key.
 *
 * <p><b>Why the list hook alone is not enough (measured 2026-12-21 on the device):</b> with only
 * {@code CameraConfig.u} hooked, the presenter's own read returned the widened list, but
 * {@code pa.s0.z0} still answered false - ART has the {@code z} call inside {@code z0} inlined
 * in the AOT image, so the inner read never reaches the hook. The gate itself is therefore
 * answered here as well, which is exactly the stock "modelist contains retroCamera" outcome.
 *
 * <p>Ratios are the stock ones, not a crop of our own: {@code pa.t3.g("wide")} returns 12 and
 * {@code pa.t3.j(12)} returns 2.70833 (65:24). The POP unit config declares its stock 12.5M size
 * as 4096x1512 (the 4th pair of {@code com.oplus.sat.*.support.imagesizes});
 * {@code com.oplus.main.full.qbc.output.sizes} carries the matching 25M entry 5888x2176.
 */
public final class PopRatioMenu {
    private static final String TAG = "PopRatioMenu";
    private static final String CONFIG = "com.oplus.camera.configure.CameraConfig";
    private static final String MODELIST = "com.oplus.camera.wide.frame.ratio.support.modelist";
    private static final String RETRO = "retroCamera";
    private static volatile boolean listed;
    private static volatile String lastAnswer;

    private PopRatioMenu() {}

    public static void install(ClassLoader classLoader) {
        Log.guard(TAG, "wide frame ratio modelist", () -> {
            Class<?> config = XposedHelpers.findClass(CONFIG, classLoader);
            Method read = XposedHelpers.findMethodExact(config, "u", String.class);
            XposedBridge.hookMethod(read, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.hasThrowable() || param.args.length != 1) return;
                        if (!MODELIST.equals(param.args[0])) return;
                        Object value = param.getResult();
                        if (!(value instanceof List)) return;
                        List<?> modes = (List<?>) value;
                        if (modes.contains(RETRO)) return;
                        List<String> widened = new ArrayList<>(modes.size() + 1);
                        for (Object mode : modes) {
                            if (mode instanceof String) widened.add((String) mode);
                        }
                        widened.add(RETRO);
                        param.setResult(widened);
                        if (!listed) {
                            listed = true;
                            Log.i(TAG, "modelist offered to " + RETRO + " (stock " + modes + ")");
                        }
                    } catch (Throwable error) {
                        Log.e(TAG, "wide frame ratio modelist", error);
                    }
                }
            });
            Log.i(TAG, "installed (wide frame ratio modelist)");
        });
        Log.guard(TAG, "wide ratio gate", () -> {
            // pa.s0.z0 is resolved by fingerprint (PopRatio.wideGate in symbols.json), so this
            // package never names the obfuscated class (module_safety's M2 rule).
            Symbols symbols = Symbols.get();
            if (!symbols.has("PopRatio.wideGate")) {
                Log.i(TAG, "off (wide ratio gate unavailable)");
                return;
            }
            Method gate = symbols.method("PopRatio.wideGate");
            if (gate == null) {
                Log.i(TAG, "off (wide ratio gate did not resolve)");
                return;
            }
            XposedBridge.hookMethod(gate, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args.length != 3) return;
                        if (!RETRO.equals(param.args[0])) return;
                        // Front POP keeps the stock ratio list (the stock check rejects it too).
                        if (Boolean.TRUE.equals(param.args[1])) return;
                        Object current = param.getResult();
                        if (Boolean.TRUE.equals(current)) return;
                        param.setResult(Boolean.TRUE);
                        String text = "gate " + RETRO + " -> true (stock " + current
                            + ", mainMenu=" + param.args[2] + ")";
                        if (text.equals(lastAnswer)) return;
                        lastAnswer = text;
                        Log.i(TAG, text);
                    } catch (Throwable error) {
                        Log.e(TAG, "wide ratio gate", error);
                    }
                }
            });
            Log.i(TAG, "installed (wide ratio gate)");
        });
    }
}
