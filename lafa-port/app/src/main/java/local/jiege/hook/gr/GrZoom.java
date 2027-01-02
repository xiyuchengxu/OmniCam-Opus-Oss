package local.jiege.hook.gr;

import android.view.View;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.master.MasterM1Hook;
import local.jiege.hook.wide.Wide21Stop;

/** RMX5200 / 7.006.424. Keep both stock GR groups and route JPEG to the three rear cameras. */
public final class GrZoom {
    private static final String EXTRA = "gt8.gr.zoom";
    private static volatile boolean jpeg;
    private static volatile String previewLens;
    private static volatile GrLensRange range = new GrLensRange(false, false);
    private static volatile float target = GrLensRange.DEFAULT;
    private static volatile WeakReference<Object> currentMode = new WeakReference<>(null);
    private static volatile WeakReference<Object> presenter = new WeakReference<>(null);
    private static int formatClick;
    private static native boolean nativeReady();
    private static native boolean nativeDetailReady();
    private static native void nativePreview(float[] table, boolean xpan, boolean neutralPalette);
    private static native void nativeWidePreview(float[] table, boolean neutralPalette);

    private GrZoom() {}

    public static boolean isTeleJpeg() {
        return "rear_tele".equals(previewLens) && jpeg;
    }

    public static boolean isUltraJpeg() {
        return "rear_wide".equals(previewLens) && jpeg;
    }

    public static boolean immediateJpeg(String lens, boolean jpeg) {
        return jpeg && ("rear_wide".equals(lens) || "rear_tele".equals(lens));
    }

    /** -1 outside an active rear GR JPEG session, otherwise 0 resets the sticky vendor key. */
    public static int cropPolicy() {
        String lens = previewLens;
        if (!jpeg || lens == null || (!range.wide && !range.tele)) return -1;
        return range.fullFrame(lens, target) ? 1 : 0;
    }

    static boolean detailReady() {
        try {
            return nativeDetailReady();
        } catch (LinkageError unavailable) {
            return false;
        }
    }

    public static float teleRatio(float requested) {
        return Math.max(1f, requested / GrLensRange.TELE);
    }

    public static boolean resetLook(String old, String next) {
        return old != null && next != null && !next.equals(old)
                && ("gr".equals(old) || "xpan".equals(old) || "gr".equals(next) || "xpan".equals(next));
    }

    public static boolean correctTele(Object mode, boolean jpeg, boolean tele) {
        return jpeg && tele && "gr".equals(mode);
    }

    public static boolean acceptsStops(Object buttons, Object presets) {
        // The presenter can already contain an ultra-wide button or a stale extended list.
        return buttons instanceof List<?> labels && labels.contains(GrLensRange.DEFAULT)
                && labels.contains(2f) && presets instanceof List<?> stock && stock.size() >= 4;
    }

    private static boolean gr(Object ui) {
        Object model = XposedHelpers.getObjectField(ui, "H0");
        return model != null && "gr".equals(XposedHelpers.callMethod(model, "getCurrentModeName"))
                && Boolean.FALSE.equals(XposedHelpers.callMethod(model, "isFrontCamera"));
    }

    private static boolean enabled(Class<?> manager, Class<?> keys, String key) {
        // Reading yl.b during process load blocks preference migration. Read only in a live session.
        Object instance = XposedHelpers.callStaticMethod(manager, "getInstance");
        return "on".equals(XposedHelpers.callMethod(instance, "b",
                XposedHelpers.getStaticObjectField(keys, key), "off"));
    }

    private static void silent(Class<?> manager, Class<?> keys, String key, Object value) {
        Object instance = XposedHelpers.callStaticMethod(manager, "getInstance");
        XposedHelpers.callMethod(instance, "h", XposedHelpers.getStaticObjectField(keys, key), value, false);
    }

    private static boolean extraLens(Class<?> manager, Class<?> keys) {
        return enabled(manager, keys, "e") || enabled(manager, keys, "b");
    }

    private static void prepareSwitch(Object ui, float zoom, Class<?> manager, Class<?> keys) {
        if (XposedHelpers.getBooleanField(ui, "q")) return;
        target = zoom;
        // Do not let one press crossing both lens boundaries dispatch two reconfigurations.
        if (zoom >= range.teleSwitch() && enabled(manager, keys, "b")) {
            silent(manager, keys, "b", "off");
            silent(manager, keys, "m", false);
        } else if (zoom < GrLensRange.MAIN && enabled(manager, keys, "e")) {
            silent(manager, keys, "e", "off");
        }
    }

    private static boolean readFormat(Object mode) {
        boolean jpg = "none".equals(XposedHelpers.callMethod(mode, "ma"));
        if (!jpg || currentMode.get() != mode) target = GrLensRange.DEFAULT;
        if (currentMode.get() != mode) currentMode = new WeakReference<>(mode);
        jpeg = jpg;
        return jpg;
    }

    private static void configureJpeg(Object cfg) {
        XposedHelpers.setBooleanField(cfg, "p", true);
        XposedHelpers.setBooleanField(cfg, "m", true);
        XposedHelpers.setBooleanField(cfg, "n", true);
        XposedHelpers.setBooleanField(cfg, "E0", true);
        XposedHelpers.setBooleanField(cfg, "C0", true);
        XposedHelpers.setBooleanField(cfg, "h0", true);
    }

    private static boolean ready() {
        try {
            return MasterM1Hook.compatibleCamera() && nativeReady();
        } catch (LinkageError unavailable) {
            return false;
        }
    }

    // The stock GR RAW session is main-only. Switching lenses from d2.F after the
    // format has been applied is too late: the first tele RAW request can stall the HAL.
    private static void installFormatSwitch(ClassLoader loader, Class<?> manager, Class<?> keys)
            throws ReflectiveOperationException {
        for (String adapter : new String[]{"i3", "j3"}) {
            Class<?> listener = loader.loadClass("com.oplus.camera.ui.newsetting.container." + adapter);
            String field = "i3".equals(adapter) ? "b" : "c";
            if (!"xo.c".equals(listener.getDeclaredField(field).getType().getName())) continue;
            Method click = listener.getDeclaredMethod("onClick", View.class);
            XposedBridge.hookMethod(click, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    Object item = XposedHelpers.getObjectField(p.thisObject, field);
                    if (item == null || !"pref_raw_control_key".equals(XposedHelpers.getObjectField(item, "a"))) return;
                    int ticket = ++formatClick;
                    Object ui = presenter.get();
                    Object mode = currentMode.get();
                    if (ui == null || mode == null || !gr(ui) || !ready()) return;
                    String value = (String) XposedHelpers.getObjectField(item, "b");
                    if ("off".equals(value)) {
                        View bar = (View) XposedHelpers.getObjectField(ui, "Z");
                        if (bar != null) bar.postDelayed(() -> {
                            try {
                                if (ticket != formatClick || ui != presenter.get() || !bar.isAttachedToWindow()
                                        || !gr(ui) || mode != currentMode.get() || !readFormat(mode)) return;
                                Object config = XposedHelpers.getObjectField(ui, "s0");
                                if (config != null && !range.buttons().equals(XposedHelpers.getObjectField(bar, "H1")))
                                    XposedHelpers.callMethod(ui, "F", config, false);
                            } catch (Throwable ignored) {
                                // A mode switch detached the old zoom bar.
                            }
                        }, 600);
                        return;
                    }
                    if (!jpeg || !GrLensRange.needsMainForRaw(value, previewLens, extraLens(manager, keys))) return;
                    View v = (View) p.args[0];
                    Object button = p.thisObject;
                    p.setResult(null);
                    XposedHelpers.callMethod(ui, "Z", GrLensRange.DEFAULT, true);
                    // The format popup can temporarily disable zoom taps. In that case ask
                    // the same non-SAT preference observer to switch the lens directly.
                    if (extraLens(manager, keys)) {
                        String key = enabled(manager, keys, "e") ? "e" : "b";
                        target = GrLensRange.DEFAULT;
                        silent(manager, keys, "m", false);
                        XposedHelpers.callMethod(XposedHelpers.callStaticMethod(manager, "getInstance"), "g",
                                XposedHelpers.getStaticObjectField(keys, key), "off");
                    }
                    v.getRootView().postDelayed(new Runnable() {
                        int tries;
                        @Override public void run() {
                            try {
                                if (ticket != formatClick || ui != presenter.get() || mode != currentMode.get()
                                        || !gr(ui) || !jpeg) return;
                                View bar = (View) XposedHelpers.getObjectField(ui, "Z");
                                if (bar == null || !bar.isAttachedToWindow()) return;
                                Object popup = XposedHelpers.getObjectField(button, "a");
                                Object panel = XposedHelpers.getObjectField(popup, "h");
                                if (!"rear_main".equals(previewLens) || extraLens(manager, keys)
                                        || (panel != null && Boolean.TRUE.equals(XposedHelpers.callMethod(panel, "i")))) {
                                    if (++tries < 40) bar.postDelayed(this, 75);
                                    return;
                                }
                                XposedBridge.invokeOriginalMethod(click, button, new Object[]{v});
                            } catch (Throwable error) {
                                android.util.Log.w("OmniGr", "RAW transition cancelled", error);
                            }
                        }
                    }, 400);
                }
            });
        }
    }

    // 7.006.424 binds both format labels directly from u9.e.y, independently
    // of CaptureParamView.G3(). Limit the override to this one text binding.
    private static void installFormatLabel(ClassLoader loader, Class<?> mode) throws ReflectiveOperationException {
        Class<?> top = loader.loadClass("uq.o");
        Class<?> group = loader.loadClass("uq.k");
        Class<?> label = loader.loadClass("ir.r");
        Method bindTop = top.getDeclaredMethod("k0");
        Method bindGroup = group.getDeclaredMethod("k0");
        Method text = label.getDeclaredMethod("e", String.class);
        if (top.getDeclaredField("A0").getType() != label || group.getDeclaredField("B0").getType() != label
                || bindTop.getReturnType() != void.class || bindGroup.getReturnType() != void.class
                || text.getReturnType() != void.class) return;

        ThreadLocal<Object> binding = new ThreadLocal<>();
        XC_MethodHook scope = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                p.setObjectExtra(EXTRA, binding.get());
                binding.set(p.thisObject);
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object previous = p.getObjectExtra(EXTRA);
                if (previous == null) binding.remove();
                else binding.set(previous);
            }
        };
        XposedBridge.hookMethod(bindTop, scope);
        XposedBridge.hookMethod(bindGroup, scope);
        XposedBridge.hookMethod(text, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (!"JPG MAX".equals(p.args[0])) return;
                Object option = binding.get();
                if (option == null || !MasterM1Hook.compatibleCamera()) return;
                try {
                    String field = top.isInstance(option) ? "A0" : "B0";
                    if (XposedHelpers.getObjectField(option, field) != p.thisObject
                            || !"pref_raw_control_key".equals(XposedHelpers.callMethod(option, "s"))) return;
                    // Follow the same live BaseMode as uq.k.P0, including cold start.
                    Object camera = XposedHelpers.getObjectField(option, "w");
                    Object host = XposedHelpers.callMethod(camera, "d0");
                    Object state = XposedHelpers.getObjectField(host, "a");
                    Object current = XposedHelpers.getObjectField(state, "a");
                    if (current != null && current.getClass() == mode) p.args[0] = "JPG";
                } catch (Throwable ignored) {
                    // A detached option keeps its original label.
                }
            }
        });
    }

    public static void install(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> mode = loader.loadClass("wm.i");
        Class<?> ui = loader.loadClass("com.oplus.camera.feature.zoom.ui.d2");
        Class<?> bar = loader.loadClass("com.oplus.camera.feature.zoom.view.ZoomSeekBar");
        Class<?> cfg = loader.loadClass("jb.c");
        Class<?> manager = loader.loadClass("com.oplus.camera.data.DataManager");
        Class<?> keys = loader.loadClass("yl.b");
        Class<?> focal = loader.loadClass("yl.g");
        Constructor<?> item = focal.getDeclaredConstructor(String.class, String.class);
        item.setAccessible(true);
        Class<?> sdk = loader.loadClass("com.oplus.ocs.camera.producer.mode.GRCapMode");
        Method create = sdk.getSuperclass().getDeclaredMethod("createRequestTag", String.class, Object.class,
                android.os.Handler.class, String.class,
                loader.loadClass("com.oplus.ocs.camera.metadata.parameter.PreviewParameter$Builder"),
                loader.loadClass("com.oplus.ocs.camera.ProducerConsumerInterfaceContract$ConsumerInterface"));
        Method init = bar.getDeclaredMethod("Vc", float.class, focal, float.class, float.class,
                ArrayList.class, ArrayList.class, ArrayList.class, int.class, boolean.class, boolean.class,
                boolean.class, boolean.class, boolean.class, boolean.class, ArrayList.class, boolean.class,
                boolean.class, float.class, ArrayList.class, String.class);
        Method refresh = ui.getDeclaredMethod("F", cfg, boolean.class);
        Method click = ui.getDeclaredMethod("Z", float.class, boolean.class);
        Method ratio = loader.loadClass("yl.f").getDeclaredMethod("g", float.class);
        Method threshold = ui.getDeclaredMethod("z");
        Method configure = mode.getDeclaredMethod("D7");
        Method supports = mode.getDeclaredMethod("getSupportFunction", String.class);
        for (String name : new String[]{"t0", "h0", "m", "n", "p", "E0", "C0", "C", "U0"}) cfg.getDeclaredField(name);
        Class<?> event = loader.loadClass("com.oplus.camera.protocal.event.message.deviceProtocol."
                + "deviceControlRequest.EventMessageCaptureRequestStage");
        Method stage = mode.getDeclaredMethod("Hg", event);
        if (event.getDeclaredField("B").getType().getDeclaredField("s1").getType() != boolean.class)
            throw new NoSuchFieldException("GR capture deferral");
        Class<?> lut = loader.loadClass("com.oplus.camera.common.utils.Lut3dDataManager");
        Method load = lut.getDeclaredMethod("f", int.class, int.class, String.class);
        Method update = lut.getDeclaredMethod("p");
        Class<?> helper = loader.loadClass("com.oplus.ocs.camera.CombineLutHelper");
        Method process = helper.getDeclaredMethod("process", int.class, int.class, int.class, int.class,
                float.class, float.class, float.class, int[].class);
        if (process.getReturnType() != float[].class || lut.getDeclaredField("N").getType() != helper
                || lut.getDeclaredField("R").getType() != String.class
                || lut.getDeclaredField("O").getType() != int.class
                || lut.getDeclaredField("a").getType() != Object.class) throw new NoSuchFieldException("GR preview");
        // Master and GR share the persisted format. GR hides JPG MAX but
        // still queries it both for the session and when refreshing RAW_CONTROL.
        // Mask only that choice on GR, preserving the Master preference.
        Method full = loader.loadClass("wm.u").getDeclaredMethod("Qc");
        Class<?> provider = loader.loadClass("nf.q$d");
        Method fullView = loader.loadClass("com.oplus.camera.feature.captureparam.view.CaptureParamView")
                .getDeclaredMethod("G3");
        if (full.getReturnType() != boolean.class || fullView.getReturnType() != boolean.class)
            throw new NoSuchMethodException("GR shared format");
        XposedBridge.hookMethod(full, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!p.hasThrowable() && p.thisObject.getClass() == mode
                        && Boolean.TRUE.equals(p.getResult()) && MasterM1Hook.compatibleCamera()) p.setResult(false);
            }
        });
        XposedBridge.hookMethod(fullView, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable() || !Boolean.TRUE.equals(p.getResult()) || !MasterM1Hook.compatibleCamera()) return;
                try {
                    Object owner = XposedHelpers.getObjectField(p.thisObject, "g");
                    if (!provider.isInstance(owner)) return;
                    Object presenter = XposedHelpers.getObjectField(owner, "a");
                    if ("gr".equals(XposedHelpers.callMethod(presenter, "getCurrentModeName"))
                            && "gr".equals(XposedHelpers.callMethod(presenter, "getCameraMode"))) p.setResult(false);
                } catch (Throwable ignored) {
                    // Preserve the stock result when leaving a disposed view.
                }
            }
        });
        // The LUT cache compares type and sensor only. The same combination
        // can require a different transform after a switch between modes.
        // Correct each fresh cube before it is published to the render thread.
        ThreadLocal<Object> owner = new ThreadLocal<>();
        XC_MethodHook preview = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (p.args.length != 0 && p.args[2] instanceof String next && ready()) {
                    synchronized (XposedHelpers.getObjectField(p.thisObject, "a")) {
                        String old = (String) XposedHelpers.getObjectField(p.thisObject, "R");
                        // The LUT sensor index can stay unchanged while GR swaps physical cameras.
                        // Keep a separate cache key per Lut3dDataManager for the applied correction.
                        boolean changedLens = false;
                        if ("gr".equals(next)) {
                            String lens = jpeg && previewLens != null ? previewLens : "stock";
                            Object previous = XposedHelpers.setAdditionalInstanceField(p.thisObject, EXTRA, lens);
                            changedLens = !lens.equals(previous);
                        }
                        if (changedLens || resetLook(old, next)) XposedHelpers.setIntField(p.thisObject, "O", -1);
                    }
                }
                p.setObjectExtra(EXTRA, owner.get());
                owner.set(p.thisObject);
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object previous = p.getObjectExtra(EXTRA);
                if (previous == null) owner.remove();
                else owner.set(previous);
            }
        };
        XposedBridge.hookMethod(load, preview);
        XposedBridge.hookMethod(update, preview);
        XposedBridge.hookMethod(process, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object current = owner.get();
                if (current == null || p.hasThrowable() || p.thisObject != XposedHelpers.getObjectField(current, "N")
                        || !(p.getResult() instanceof float[] cube) || cube.length != 64*64*64*3) return;
                Object name = XposedHelpers.getObjectField(current, "R");
                boolean xpan = "xpan".equals(name);
                boolean wide = "gr".equals(name) && isUltraJpeg();
                if (xpan && MasterM1Hook.calibratedXpan(current)) return;
                if (!xpan && !wide && !correctTele(name, jpeg, "rear_tele".equals(previewLens))) return;
                // 7.006.424 CombineLutHelper takes the four palette axes first.
                boolean neutral = !xpan && Integer.valueOf(0).equals(p.args[0])
                        && Integer.valueOf(0).equals(p.args[1]) && Integer.valueOf(0).equals(p.args[2])
                        && Integer.valueOf(0).equals(p.args[3]);
                if (!ready()) return;
                if (wide) nativeWidePreview(cube, neutral);
                else nativePreview(cube, xpan, neutral);
            }
        });

        XposedBridge.hookMethod(create, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                // Lut3dDataManager.J can still name the last lens after
                // resuming from XPAN or the gallery. Trust the new session.
                if (!p.hasThrowable() && "start_preview".equals(p.args[3])) {
                    previewLens = sdk.isInstance(p.thisObject) && p.args[0] instanceof String lens
                            && lens.startsWith("rear_") ? lens : null;
                    if (previewLens == null) target = GrLensRange.DEFAULT;
                }
            }
        });
        // On the added lenses the deferred JPEG can be a bright quick view for
        // minutes after a lens change. Keep the full GR job on the active session.
        XposedBridge.hookMethod(stage, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable() || !immediateJpeg(previewLens, jpeg) || !ready()
                        || !"none".equals(XposedHelpers.callMethod(p.thisObject, "ma"))) return;
                Object tag = XposedHelpers.getObjectField(p.args[0], "B");
                if (tag != null) XposedHelpers.setBooleanField(tag, "s1", true);
            }
        });

        XposedBridge.hookMethod(supports, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                // GR shares the switch-button area with its effect picker. Only D7 needs lens switching.
                if (("pref_zoom_key".equals(p.args[0]) || "pref_none_sat_ultra_wide_angle_key".equals(p.args[0]))
                        && ready() && "none".equals(XposedHelpers.callMethod(p.thisObject, "ma"))) p.setResult(true);
            }
        });
        // CameraEntry.k tries macro before wide. GR falls through to macro even with the
        // ultra-wide preference set. Borrow only the two physical checks from professional.
        Class<?> cameraEntry = loader.loadClass("com.oplus.camera.entry.CameraEntry");
        Class<?> type = loader.loadClass("com.oplus.camera.entry.CameraEntry$CameraType");
        XposedBridge.hookMethod(cameraEntry.getDeclaredMethod("p", String.class, type), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (jpeg && "gr".equals(p.args[0]) && p.args[1] instanceof Enum<?> lens
                        && ("back_macro".equals(lens.name()) || "back_wide".equals(lens.name()))
                        && target < GrLensRange.MAIN && enabled(manager, keys, "b")
                        && !enabled(manager, keys, "e")) p.args[0] = "professional";
            }
        });
        XposedBridge.hookMethod(configure, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object c = p.getResult();
                if (c == null || !ready()) return;
                if (readFormat(p.thisObject) && !XposedHelpers.getBooleanField(c, "C")) {
                    range = new GrLensRange(Wide21Stop.wideOn(), Wide21Stop.teleOn());
                    configureJpeg(c);
                }
            }
        });
        XposedBridge.hookMethod(init, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) throws ReflectiveOperationException {
                if (!jpeg || !"gr".equals(p.args[19]) || !acceptsStops(p.args[5], p.args[6])) return;
                GrLensRange r = range;
                ArrayList<Object> cycle = new ArrayList<>();
                cycle.add(item.newInstance("0.6", "16"));
                if (r.wide) cycle.add(item.newInstance("1.0", "21"));
                // Preserve real yl.g metadata for all four native focal lengths. Repeated
                // Vc calls can replay a previous camera's list, so never append in place.
                for (Object entry : (List<?>) p.args[6]) {
                    float value = XposedHelpers.getFloatField(entry, "a");
                    if (value >= GrLensRange.DEFAULT && value <= 2.5f) cycle.add(entry);
                }
                if (cycle.size() != (r.wide ? 6 : 5)) return;
                if (r.tele) cycle.add(item.newInstance("2.7", "65"));
                cycle.add(item.newInstance("3.0", "72"));
                p.args[0] = Math.min(GrLensRange.MAX, Math.max(GrLensRange.ULTRA, (Float) p.args[0]));
                // Va otherwise treats the entire [1, 1.26) region as the default 28 mm chip.
                if (r.wide) p.args[1] = cycle.get(1);
                p.args[2] = GrLensRange.ULTRA;
                p.args[3] = GrLensRange.MAX;
                p.args[4] = r.scale();
                p.args[5] = r.buttons();
                p.args[6] = cycle;
            }
        });
        // bm.h caches a global SAT table. Its 1.0 label belongs to photo mode (24 mm).
        // Restrict the override to GR rather than contaminating that shared table.
        XposedBridge.hookMethod(loader.loadClass("bm.h").getDeclaredMethod("b", float.class), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (!jpeg) return;
                int label = range.label((Float) p.args[0]);
                if (label == 0) return;
                Object ui = presenter.get();
                if (ui != null && gr(ui)) p.setResult((float) label);
            }
        });
        XposedBridge.hookMethod(threshold, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (gr(p.thisObject) && ready()) p.setResult(jpeg ? range.teleSwitch() : GrLensRange.CROP);
            }
        });
        XposedBridge.hookMethod(click, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (!gr(p.thisObject) || !ready()) return;
                Object c = XposedHelpers.getObjectField(p.thisObject, "s0");
                // t0 is needed to build GR labels but suppresses physical switching inside Z.
                if (c != null && XposedHelpers.getBooleanField(c, "t0")
                        && (jpeg || extraLens(manager, keys))) {
                    if (!Boolean.TRUE.equals(XposedHelpers.callMethod(
                            XposedHelpers.getObjectField(p.thisObject, "H0"), "q2"))) return;
                    prepareSwitch(p.thisObject, (Float) p.args[0], manager, keys);
                    p.setObjectExtra(EXTRA, c);
                    p.setObjectExtra(EXTRA + ".m", XposedHelpers.getBooleanField(c, "m"));
                    XposedHelpers.setBooleanField(c, "m", true);
                    XposedHelpers.setBooleanField(c, "t0", false);
                }
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object c = p.getObjectExtra(EXTRA);
                if (c != null) {
                    XposedHelpers.setBooleanField(c, "t0", true);
                    XposedHelpers.setBooleanField(c, "m", Boolean.TRUE.equals(p.getObjectExtra(EXTRA + ".m")));
                }
            }
        });
        XposedBridge.hookMethod(ui.getDeclaredMethod("a0", float.class, float.class, boolean.class,
                boolean.class, boolean.class, boolean.class), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (!jpeg || !gr(p.thisObject) || !ready()) return;
                Object c = XposedHelpers.getObjectField(p.thisObject, "s0");
                if (c == null || !"gr".equals(XposedHelpers.getObjectField(c, "U0"))
                        || XposedHelpers.getBooleanField(p.thisObject, "n")) return;
                float zoom = (Float) p.args[0];
                prepareSwitch(p.thisObject, zoom, manager, keys);
                boolean uw = enabled(manager, keys, "b");
                if ((zoom < GrLensRange.MAIN) == uw) return;
                // a0 skips its ultra-wide branch when SAT is off. Use the click route so the
                // dial and chips request the same physical lens, without turning SAT on.
                if (Boolean.TRUE.equals(XposedHelpers.callMethod(p.thisObject, "Z", zoom < 1f
                        ? GrLensRange.ULTRA : zoom, false))) p.setResult(true);
            }
        });
        Class<?> model = loader.loadClass("zl.g0");
        XC_MethodHook restore = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!jpeg || p.hasThrowable() || !ready()) return;
                Object owner = presenter.get();
                if (owner == null || p.thisObject != XposedHelpers.getObjectField(owner, "H0") || !gr(owner)) return;
                float keep = range.restore(target, enabled(manager, keys, "b"), enabled(manager, keys, "e"));
                if (keep > 0f) p.setResult(keep);
            }
        };
        XposedBridge.hookMethod(model.getDeclaredMethod("a2"), restore);
        XposedBridge.hookMethod(model.getDeclaredMethod("s2"), restore);
        XposedBridge.hookMethod(ratio, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object c = XposedHelpers.getObjectField(p.thisObject, "j");
                if (c == null || !"gr".equals(XposedHelpers.getObjectField(c, "U0"))
                        || XposedHelpers.getBooleanField(c, "C") || !ready() || !jpeg || p.hasThrowable()) return;
                float zoom = (Float) p.args[0];
                if (enabled(manager, keys, "b")) p.setResult(Math.max(1f, zoom / GrLensRange.ULTRA));
                else if (enabled(manager, keys, "e")) p.setResult(teleRatio(zoom));
                else if (range.wide && zoom == GrLensRange.MAIN) p.setResult(1f);
            }
        });
        XposedBridge.hookMethod(refresh, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                Object c = p.args[0];
                Object current = currentMode.get();
                if (current == null || c == null || !"gr".equals(XposedHelpers.getObjectField(c, "U0"))
                        || !gr(p.thisObject) || !ready()) return;
                presenter = new WeakReference<>(p.thisObject);
                // RAW -> JPG can reuse the existing D7 config. Re-read the actual format on
                // each seekbar bind instead of relying on the last cached D7 result.
                if (readFormat(current)) {
                    configureJpeg(c);
                    XposedHelpers.setFloatField(p.thisObject, "k", GrLensRange.ULTRA);
                    XposedHelpers.setFloatField(p.thisObject, "l", GrLensRange.MAX);
                }
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object owner = p.thisObject;
                if (jpeg || !gr(owner) || !ready() || !extraLens(manager, keys)) return;
                View v = (View) XposedHelpers.getObjectField(owner, "Z");
                Object source = currentMode.get();
                if (v == null) return;
                v.postDelayed(() -> {
                    try {
                        if (source == null || source != currentMode.get() || !v.isAttachedToWindow()
                                || owner != presenter.get() || !gr(owner)) return;
                        if (!readFormat(source) && extraLens(manager, keys))
                            XposedHelpers.callMethod(owner, "Z", GrLensRange.DEFAULT, true);
                    } catch (Throwable ignored) {
                        // Presenter disposed during the format switch.
                    }
                }, 300);
            }
        });
        installFormatLabel(loader, mode);
        installFormatSwitch(loader, manager, keys);
    }
}
