package local.jiege.hook.master;

import android.app.AndroidAppHelper;
import android.app.Application;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;
import local.jiege.master.MasterM1State;

/** Share the calibrated luminance data, never the per-mode renderer or capture state. */
final class MasterPreview {
    private static final File TABLES = new File("/data/user/0/com.oplus.camera/files/jiege/gt8_master_lmt");
    private static final File STOCK_TABLES = new File("/odm/etc/camera/basictone/lmt");
    private static final AtomicBoolean WARMING = new AtomicBoolean();
    private static volatile MasterPreviewTables.Prepared prepared;
    private static volatile String preparationError;
    private static final String OUTER = "gt8.master.preview.parent";
    private static final String PRIVATE = "gt8.master.preview.private";
    private static final String XPAN = "gt8.xpan.preview.private";
    private static final String STOCK = "gt8.master.preview.stock";
    private static final String RENDERER = "gt8.master.preview.renderer";
    private static final ThreadLocal<Boolean> OWNER = new ThreadLocal<>();
    private static final ThreadLocal<Load> LOADING = new ThreadLocal<>();
    private static final AtomicInteger ATTEMPTS = new AtomicInteger();
    private static final AtomicInteger SUCCESSES = new AtomicInteger();
    private static volatile String last = "尚未观测到大师预览加载";
    private static volatile long rejected = -1L;
    private static volatile boolean xpanRejected;

    private static final class Load {
        final long generation;
        final MasterPreviewTables.Prepared tables;
        boolean attempted;
        boolean accepted;
        boolean fallback;
        final boolean xpan;

        Load(long generation, MasterPreviewTables.Prepared tables, boolean xpan) {
            this.generation = generation;
            this.tables = tables;
            this.xpan = xpan;
        }
    }

    private MasterPreview() {}

    static boolean calibratedXpan(Object manager) {
        Load pending = LOADING.get();
        if (pending != null && pending.attempted) return pending.xpan && pending.accepted;
        return Boolean.TRUE.equals(XposedHelpers.getAdditionalInstanceField(manager, XPAN));
    }

    static String status() {
        return last + " · 本进程加载成功 " + SUCCESSES.get() + "/" + ATTEMPTS.get();
    }

    static boolean accepted(Object initResult, boolean failed) {
        // Lut3dDataManager.f branches to "init failed" for any nonzero return.
        return !failed && Integer.valueOf(0).equals(initResult);
    }

    // PreviewRenderer.A0 can run before BaseMode.onStart. Its delegate is bound to an
    // actual BaseMode instance, unlike a factory candidate or a requested switch target.
    // Scope that information to the synchronous call, including nested renderer calls.
    private static void bindRenderer(ClassLoader loader) throws ReflectiveOperationException {
        // The camera's DEX package "do" is a Java keyword. Resolve the DEX name via Xposed.
        Class<?> renderer = XposedHelpers.findClass("do.l", loader);
        Field listener = XposedHelpers.findField(renderer, "y");
        Field delegate = listener.getType().getDeclaredField("a");
        Field owner = delegate.getType().getDeclaredField("a");
        if (!owner.getType().getName().equals("com.oplus.camera.module.BaseMode"))
            throw new NoSuchFieldException("PreviewRenderer mode");
        listener.setAccessible(true);
        delegate.setAccessible(true);
        owner.setAccessible(true);
        XposedBridge.hookMethod(XposedHelpers.findMethodExact(renderer, "A0", int.class, boolean.class, boolean.class),
                new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) throws IllegalAccessException {
                        if (OWNER.get() != null) p.setObjectExtra(RENDERER, OWNER.get());
                        OWNER.remove();
                        Object first = listener.get(p.thisObject);
                        Object second = first == null ? null : delegate.get(first);
                        Object mode = second == null ? null : owner.get(second);
                        if (mode != null) OWNER.set("wm.m0".equals(mode.getClass().getName()));
                    }
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        if (p.getObjectExtra(RENDERER) instanceof Boolean previous) OWNER.set(previous);
                        else OWNER.remove();
                    }
                });
    }

    // Only started from an active, verified gate. Never call refreshGate from the worker.
    static void warm() {
        if (prepared != null || AndroidAppHelper.currentApplication() == null || !WARMING.compareAndSet(false, true)) return;
        try {
            new Thread(MasterPreview::prepare, "OmniCam-Master-LMT").start();
        } catch (RuntimeException error) {
            Log.optional("GT8MasterM1", "preview warmup", error);
        }
    }

    private static synchronized MasterPreviewTables.Prepared prepare() {
        if (prepared != null && new File(prepared.directory(), "LMTLut0").isFile()) return prepared;
        prepared = null;
        Application app = AndroidAppHelper.currentApplication();
        if (app == null) {
            preparationError = "相机尚未就绪";
            return null;
        }
        try {
            prepared = MasterPreviewTables.prepare(app.getCacheDir(), STOCK_TABLES, TABLES, Symbols.modulePath());
        } catch (Exception error) {
            String detail = error.getMessage();
            preparationError = detail != null && !detail.contains("/data/") && detail.length() < 60
                    ? detail : "相机缓存异常 " + error.getClass().getSimpleName();
            Log.optional("GT8MasterM1", "preview table preparation", error);
        }
        return prepared;
    }

    static void install(ClassLoader loader) throws Throwable {
        Symbols symbols = Symbols.get();
        var load = symbols.method("Lut3d.load");
        if (!symbols.has("Lut3d.mode") || !symbols.has("Lut3d.index")) throw new NoSuchFieldException("Lut3d");
        Class<?> combine = XposedHelpers.findClass("com.oplus.ocs.camera.CombineLutHelper", loader);
        var hooks = XposedBridge.hookAllMethods(combine, "init", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                Load pending = LOADING.get();
                if (pending == null || p.args.length < 4 || !(p.args[0] instanceof String stock)
                        || !stock.endsWith("/basictone/lmt")) return;
                p.setObjectExtra(STOCK, stock);
                p.args[0] = pending.tables.directory().getAbsolutePath();
                pending.attempted = true;
                if (!pending.xpan) ATTEMPTS.incrementAndGet();
            }

            @Override protected void afterHookedMethod(MethodHookParam p) throws Throwable {
                Load pending = LOADING.get();
                if (pending == null || !(p.getObjectExtra(STOCK) instanceof String stock)) return;
                p.args[0] = stock;
                pending.accepted = accepted(p.getResult(), p.hasThrowable());
                if (pending.accepted || p.hasThrowable()) return;
                // Retry the original preview setup with the vendor tables if the private
                // directory was rejected. Do not swallow exceptions or invent success.
                Object retry = XposedBridge.invokeOriginalMethod(p.method, p.thisObject, p.args);
                pending.fallback = accepted(retry, false);
                p.setResult(retry);
            }
        });
        if (hooks.isEmpty()) throw new NoSuchMethodException("CombineLutHelper.init");
        XposedBridge.hookMethod(load, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
                if (LOADING.get() != null) p.setObjectExtra(OUTER, LOADING.get());
                LOADING.remove();
                Boolean owner = OWNER.get();
                boolean master = p.args[2] instanceof String mode && (owner == null
                        ? MasterM1Hook.masterPreview(mode)
                        : MasterM1State.previewForMode(owner, mode));
                boolean prior = ATTEMPTS.get() > 0
                        && Boolean.TRUE.equals(XposedHelpers.getAdditionalInstanceField(p.thisObject, PRIVATE));
                boolean xpan = "xpan".equals(p.args[2]) && MasterM1Hook.compatibleCamera();
                boolean priorXpan = Boolean.TRUE.equals(XposedHelpers.getAdditionalInstanceField(p.thisObject, XPAN));
                if (!master && !prior && !xpan && !priorXpan) return;
                Load request = null;
                if (xpan && !xpanRejected) {
                    MasterPreviewTables.Prepared tables = prepare();
                    if (tables != null) request = new Load(-1L, tables, true);
                } else if (master && !xpan) {
                    MasterM1State.GateDecision gate = MasterM1Hook.refreshGate(false);
                    if (!gate.active() || !gate.previewLmt()) last = "未启用";
                    else if (rejected != gate.generation()) {
                        // After a rejected load, leave the working stock cache alone until
                        // the user changes the request or starts a new camera process.
                        MasterPreviewTables.Prepared tables = prepare();
                        if (tables != null) request = new Load(gate.generation(), tables, false);
                        else {
                            last = preparationError + "，沿用原厂表";
                            if (AndroidAppHelper.currentApplication() != null) rejected = gate.generation();
                        }
                    }
                }
                // 7.006.424 compares only index and size before reusing the previous mode's LUT.
                // A first load can precede onStart. Invalidate when the actual directory changes,
                // including the first confirmed Master load and rollback with the same index.
                if ((request != null && !request.xpan) != prior || (request != null && request.xpan) != priorXpan) {
                    symbols.set("Lut3d.index", p.thisObject, -1);
                    if (prior) XposedHelpers.removeAdditionalInstanceField(p.thisObject, PRIVATE);
                    if (priorXpan) XposedHelpers.removeAdditionalInstanceField(p.thisObject, XPAN);
                }
                if (request != null) LOADING.set(request);
            }

            @Override protected void afterHookedMethod(MethodHookParam p) throws Throwable {
                Load pending = LOADING.get();
                if (p.getObjectExtra(OUTER) instanceof Load outer) LOADING.set(outer);
                else LOADING.remove();
                // A cache hit also returns false, without calling init. Keep the previous
                // successful directory marker and never count a cache hit as a fresh load.
                if (pending == null || !pending.attempted) return;
                if (pending.xpan) {
                    if (pending.accepted && !p.hasThrowable() && Boolean.TRUE.equals(p.getResult())) {
                        XposedHelpers.setAdditionalInstanceField(p.thisObject, XPAN, Boolean.TRUE);
                    } else {
                        xpanRejected = true;
                        XposedHelpers.removeAdditionalInstanceField(p.thisObject, XPAN);
                        if (!pending.fallback || p.hasThrowable()) symbols.set("Lut3d.index", p.thisObject, -1);
                    }
                    return;
                }
                if (pending.accepted && !p.hasThrowable() && Boolean.TRUE.equals(p.getResult())) {
                    XposedHelpers.setAdditionalInstanceField(p.thisObject, PRIVATE, Boolean.TRUE);
                    SUCCESSES.incrementAndGet();
                    last = "校准表已加载（" + pending.tables.source() + "）";
                } else {
                    rejected = pending.generation;
                    XposedHelpers.removeAdditionalInstanceField(p.thisObject, PRIVATE);
                    if (pending.fallback && !p.hasThrowable() && Boolean.TRUE.equals(p.getResult())) {
                        last = "校准表加载失败，已恢复原厂表";
                    } else {
                        last = "预览表初始化失败";
                        symbols.set("Lut3d.index", p.thisObject, -1);
                    }
                }
            }
        });
        Log.optionalGuard("GT8MasterM1", "early preview owner", () -> bindRenderer(loader));
    }
}
