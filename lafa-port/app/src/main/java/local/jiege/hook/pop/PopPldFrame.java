package local.jiege.hook.pop;

import android.content.Context;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import local.jiege.hook.common.DataStore;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.hook.common.Symbols;
import local.jiege.settings.ModuleSettings;
import org.json.JSONObject;

/** Connects the original Inst PLD style to the still and Live Photo renderers. */
public final class PopPldFrame {
    private static final String TAG = "PopPldFrame";
    private static final String MODE = "retroCamera";
    private static final String FILTER = "polaroid_sdr.mslut";
    private static final String STYLE = "pld";
    private static final String PHOTO_WATERMARK = "pref_watermark_capture_switch_key";
    private static final String WATERMARK_ALGORITHM = "aps_algo_watermark";
    private static final String BOARD = "board_inner.png";
    private static final String PREVIOUS_SESSION = "popPldPreviousSession";
    private static final String READER =
        "com.oplus.ocs.ipu.watermark.masterwatermark.MasterWatermarkJsonReader";
    private static final String PARAMS =
        "com.oplus.ocs.ipu.watermark.masterwatermark.MasterWatermarkCustomParams";
    private static final String ELEMENTS =
        "com.oplus.ocs.ipu.watermark.masterwatermark.MasterWatermarkElementProcessor";
    private static final Path ASSETS =
        Path.of("/data/user/0/com.oplus.camera/files/pop_port/pld_frame/pld");
    private static final List<String> FILES = List.of(
        "pld.json", BOARD,
        "background_4_3_portrait.jpg", "background_4_3_landscape.jpg",
        "background_1_1_portrait.jpg", "background_1_1_landscape.jpg",
        "background_16_9_portrait.jpg", "background_16_9_landscape.jpg",
        "background_wide_portrait.jpg", "background_wide_landscape.jpg");
    private static final ThreadLocal<Boolean> liveSession = new ThreadLocal<>();
    private static volatile String template;
    private static volatile Object photoWatermarkKey;

    private PopPldFrame() {}

    /** The presenter, encoder and MediaFormat are constructed synchronously by this session. */
    public static boolean isLiveSession() {
        return template != null && Boolean.TRUE.equals(liveSession.get());
    }

    static boolean install(ClassLoader loader) {
        try {
            Symbols symbols = Symbols.get();
            Method watermarkOpen = symbols.method("WatermarkModel.isOpen");
            Method watermarkEnabled = symbols.method("PopPld.watermarkEnabled");
            Method lookup = symbols.method("PopPld.template");
            Method currentFilter = symbols.method("PopPld.currentFilter");
            Method captureWatermark = symbols.method("PopPld.captureWatermark");
            Method pldStyleSupported = symbols.method("PopPld.styleSupported");
            Method captureAlgo = symbols.method("PopPld.captureAlgo");
            Class<?> session = symbols.cls("PopPld.session");
            Class<?> params = XposedHelpers.findClass(PARAMS, loader);
            Class<?> reader = XposedHelpers.findClass(READER, loader);
            Class<?> creator = XposedHelpers.findClass(
                "com.oplus.ocs.ipu.watermark.masterwatermark.MasterWatermarkCreator", loader);
            Class<?> frameData = XposedHelpers.findMethodExact(params, "getYuvInfo").getReturnType();
            Method buildParams = XposedHelpers.findMethodExact(creator, "buildParamsFromJson",
                Context.class, frameData);
            Class<?> elements = XposedHelpers.findClass(ELEMENTS, loader);
            Class<?> paths = XposedHelpers.findClass(READER + "$AiMasterWatermarkResPath", loader);
            Field retroPath = XposedHelpers.findField(paths, "RETRO_LIMIT_RES_PATH");
            Field assetPath = symbols.field("PldPath.dir");
            Method styleId = XposedHelpers.findMethodExact(params, "getStyleId");
            Method readBackground = XposedHelpers.findMethodExact(reader,
                "readBackground", Context.class, params);
            Method findBackground = XposedHelpers.findMethodExact(reader,
                "findRetroBackgroundFile", String.class, params);
            Method setBackgroundPath = XposedHelpers.findMethodExact(params,
                "setBackgroundPath", String.class);
            Method normalRes = XposedHelpers.findMethodExact(elements,
                "buildNormalResFilePath", Context.class, params, String.class);

            String json = stageAssets();
            if (!STYLE.equals(new JSONObject(json).optString("styleId"))) {
                throw new IllegalStateException("Missing stock PLD styleId");
            }

            XposedBridge.hookAllConstructors(session, new XC_MethodHook(100) {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    param.setObjectExtra(PREVIOUS_SESSION, liveSession.get());
                    liveSession.remove();
                    if (template == null || param.args.length != 2 || param.args[1] == null) return;
                    try {
                        Object mode = XposedHelpers.callMethod(param.args[1], "getCurrentModeName");
                        if (usesFrame(mode, currentFilter.invoke(null))
                                && watermarkOn(symbols, loader)) {
                            liveSession.set(Boolean.TRUE);
                        }
                    } catch (Throwable error) {
                        Log.e(TAG, "Unable to identify PLD session", error);
                    }
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(param.getObjectExtra(PREVIOUS_SESSION))) {
                        liveSession.set(Boolean.TRUE);
                    } else {
                        liveSession.remove();
                    }
                }
            });
            XposedBridge.hookMethod(readBackground, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    Object target = param.args[1];
                    if (template == null || param.hasThrowable() || target == null
                            || !STYLE.equals(styleId.invoke(target))) return;
                    // The generic reader asks for out.jpg. PLD stores a paper for each ratio and orientation.
                    File background = (File) findBackground.invoke(null, ASSETS.toString(), target);
                    if (background != null && background.isFile()) {
                        setBackgroundPath.invoke(target, background.getAbsolutePath());
                    }
                }
            });
            XposedBridge.hookMethod(normalRes, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (template != null && param.args[1] != null && BOARD.equals(param.args[2])
                            && STYLE.equals(styleId.invoke(param.args[1]))) {
                        param.setResult(ASSETS.resolve(BOARD).toString());
                    }
                }
            });
            XposedBridge.hookMethod(lookup, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    String source = template;
                    if (source == null || !usesFrame(param.args[0], param.args[1])
                            || !Boolean.FALSE.equals(param.args[3])) return;
                    if (watermarkOn(symbols, loader)) {
                        // The renderer may change its copy (for example on horizontal shots).
                        param.setResult(new JSONObject(source));
                    } else if (FILTER.equals(param.args[1])) {
                        // Avoid the native Inst fallback loading PLD after the photo switch is off.
                        param.args[1] = "default";
                    }
                }
            });
            XC_MethodHook stockSwitch = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (template != null && usesFrame(param.args[2], param.args[4])) {
                        param.setResult(watermarkOn(symbols, loader));
                    }
                }
            };
            XposedBridge.hookMethod(watermarkOpen, stockSwitch);
            XposedBridge.hookMethod(watermarkEnabled, stockSwitch);
            XposedBridge.hookMethod(buildParams, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    Object info = param.args[1];
                    if (info == null || template == null) return;
                    Object input = XposedHelpers.getObjectField(info, "z0");
                    if (input instanceof JSONObject json && STYLE.equals(json.optString("styleId"))) {
                        // Use the native Retro geometry for PLD even with a different film LUT.
                        XposedHelpers.setIntField(info, "y", 4);
                    }
                }
            });
            XposedBridge.hookMethod(captureWatermark, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (template == null || param.hasThrowable()
                            || !Boolean.FALSE.equals(param.getResult())
                            || !usesFrame(param.args[1], param.args[2])
                            || !watermarkOn(symbols, loader)) return;
                    // The general watermark gate rejects Retro before it reaches the
                    // camera's per-filter style check. Use it for requests that need the frame.
                    Object activity = XposedHelpers.callMethod(param.thisObject, "e");
                    if (activity instanceof Context context && Boolean.TRUE.equals(
                            pldStyleSupported.invoke(null, context, param.args[0], MODE, param.args[2], param.args[3]))) {
                        param.setResult(true);
                    }
                }
            });
            XposedBridge.hookMethod(captureAlgo, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (template == null || param.hasThrowable()
                            || !Boolean.FALSE.equals(param.getResult()) || !MODE.equals(param.args[0])
                            || !WATERMARK_ALGORITHM.equals(param.args[2])
                            || !usesFrame(param.args[0], currentFilter.invoke(null))
                            || !watermarkOn(symbols, loader)) return;
                    // Reno registers this algorithm for Retro. Limit the missing
                    // capability to the active POP filter when it uses the frame.
                    param.setResult(true);
                }
            });
            Object originalAssetPath = assetPath.get(null);
            assetPath.set(null, ASSETS.getParent().toString());
            try {
                retroPath.set(null, ASSETS.toString());
            } catch (IllegalAccessException | RuntimeException error) {
                assetPath.set(null, originalAssetPath);
                throw error;
            }
            template = json;
            Log.i(TAG, "Stock PLD template and renderer ready for POP");
            return true;
        } catch (Throwable error) {
            Log.e(TAG, "PLD frame unavailable", error);
            return false;
        }
    }

    private static boolean usesFrame(Object mode, Object filter) {
        return MODE.equals(mode) && (FILTER.equals(filter)
            || Settings.get(ModuleSettings.POP_PLD_ALL_FILTERS));
    }

    private static boolean watermarkOn(Symbols symbols, ClassLoader loader) throws Throwable {
        Object key = photoWatermarkKey;
        if (key == null) {
            // Resolve only on a Retro watermark request. The preference holder
            // waits for data migration if it is initialized while the app loads.
            key = DataStore.key(symbols, "Keys.styleId", PHOTO_WATERMARK);
            photoWatermarkKey = key;
        }
        return "on".equals(DataStore.get(symbols, loader, key, "off"));
    }

    private static String stageAssets() throws Exception {
        Files.createDirectories(ASSETS);
        try (ZipFile apk = new ZipFile(Symbols.modulePath())) {
            for (String name : FILES) {
                ZipEntry entry = apk.getEntry("assets/pld/" + name);
                if (entry == null || entry.getSize() <= 0) {
                    throw new IllegalStateException("PLD asset missing: " + name);
                }
                Path staged = Files.createTempFile(ASSETS, name, ".tmp");
                try (var from = apk.getInputStream(entry)) {
                    long copied = Files.copy(from, staged, StandardCopyOption.REPLACE_EXISTING);
                    if (copied != entry.getSize()) throw new IllegalStateException("Incomplete PLD asset: " + name);
                    Files.move(staged, ASSETS.resolve(name), StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(staged);
                }
            }
        }
        return Files.readString(ASSETS.resolve("pld.json"));
    }
}
