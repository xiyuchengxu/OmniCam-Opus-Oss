package local.jiege.hook.gr;

import android.view.View;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.master.MasterM1Hook;

/** RMX5200 / 7.006.424. Keep the two native GR button groups and add a physical tele stop for JPG. */
public final class GrZoom {
    private static final float SWITCH = 3f;
    private static final float TELE_BASE = 2.7f;
    private static final String EXTRA = "gt8.gr.zoom";
    private static volatile boolean jpeg;
    private static volatile boolean telePreview;
    private static native boolean nativeReady();
    private static native boolean nativeDetailReady();
    private static native void nativePreview(float[] table, boolean xpan, boolean neutralPalette);

    private GrZoom() {}

    public static boolean isTeleJpeg() {
        return telePreview && jpeg;
    }

    static boolean detailReady() {
        try {
            return nativeDetailReady();
        } catch (LinkageError unavailable) {
            return false;
        }
    }

    public static float teleRatio(float requested) {
        return Math.max(1f, requested / TELE_BASE);
    }

    public static boolean resetLook(String old, String next) {
        return old != null && next != null && !next.equals(old)
                && ("gr".equals(old) || "xpan".equals(old) || "gr".equals(next) || "xpan".equals(next));
    }

    public static boolean correctTele(Object mode, boolean jpeg, boolean tele) {
        return jpeg && tele && "gr".equals(mode);
    }

    public static boolean acceptsStops(Object buttons, Object presets) {
        return buttons instanceof List<?> labels && labels.size() == 2 && labels.contains(1.26f)
                && labels.contains(2f) && presets instanceof List<?> stock && stock.size() == 4;
    }

    private static boolean gr(Object ui) {
        Object model = XposedHelpers.getObjectField(ui, "H0");
        return model != null && "gr".equals(XposedHelpers.callMethod(model, "getCurrentModeName"))
                && Boolean.FALSE.equals(XposedHelpers.callMethod(model, "isFrontCamera"));
    }

    private static boolean tele(Class<?> manager, Class<?> keys) {
        // Reading yl.b during process load blocks preference migration. Read only in a live session.
        Object instance = XposedHelpers.callStaticMethod(manager, "getInstance");
        return "on".equals(XposedHelpers.callMethod(instance, "b",
                XposedHelpers.getStaticObjectField(keys, "e"), "off"));
    }

    private static boolean ready() {
        try {
            return MasterM1Hook.compatibleCamera() && nativeReady();
        } catch (LinkageError unavailable) {
            return false;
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
        for (String name : new String[]{"t0", "h0", "p", "E0", "C0", "C", "U0"}) cfg.getDeclaredField(name);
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
                        if (resetLook(old, next)) XposedHelpers.setIntField(p.thisObject, "O", -1);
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
                if (xpan && MasterM1Hook.calibratedXpan(current)) return;
                if (!xpan && !correctTele(name, jpeg, telePreview)) return;
                // 7.006.424 CombineLutHelper takes the four palette axes first.
                boolean neutral = !xpan && Integer.valueOf(0).equals(p.args[0])
                        && Integer.valueOf(0).equals(p.args[1]) && Integer.valueOf(0).equals(p.args[2])
                        && Integer.valueOf(0).equals(p.args[3]);
                if (ready()) nativePreview(cube, xpan, neutral);
            }
        });

        XposedBridge.hookMethod(create, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                // Lut3dDataManager.J can still name the last lens after
                // resuming from XPAN or the gallery. Trust the new session.
                if (!p.hasThrowable() && "start_preview".equals(p.args[3])) {
                    telePreview = sdk.isInstance(p.thisObject) && "rear_tele".equals(p.args[0]);
                }
            }
        });
        // Use the same non-deferred saving path that GR already supports for RAW.
        XposedBridge.hookMethod(stage, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable() || !telePreview || !jpeg || !ready()
                        || !"none".equals(XposedHelpers.callMethod(p.thisObject, "ma"))) return;
                Object tag = XposedHelpers.getObjectField(p.args[0], "B");
                if (tag != null) XposedHelpers.setBooleanField(tag, "s1", true);
            }
        });

        XposedBridge.hookMethod(supports, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (("pref_support_switch_camera".equals(p.args[0]) || "pref_zoom_key".equals(p.args[0]))
                        && ready() && "none".equals(XposedHelpers.callMethod(p.thisObject, "ma"))) p.setResult(true);
            }
        });
        XposedBridge.hookMethod(configure, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object c = p.getResult();
                if (c == null || !ready()) return;
                jpeg = "none".equals(XposedHelpers.callMethod(p.thisObject, "ma"));
                if (!jpeg) return;
                XposedHelpers.setBooleanField(c, "p", true);
                XposedHelpers.setBooleanField(c, "E0", true);
                XposedHelpers.setBooleanField(c, "C0", true);
                XposedHelpers.setBooleanField(c, "h0", true);
            }
        });
        XposedBridge.hookMethod(init, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) throws ReflectiveOperationException {
                if (!jpeg || !"gr".equals(p.args[19]) || !acceptsStops(p.args[5], p.args[6])) return;
                // Keep min=1.0. A lower bound equal to 1.26 consumes the second tap on 28 mm.
                ArrayList<Object> cycle = new ArrayList<>((List<?>) p.args[6]);
                cycle.add(item.newInstance("3.0", "72"));
                p.args[0] = Math.min(5f, Math.max(1f, (Float) p.args[0]));
                p.args[3] = 5f;
                p.args[4] = new ArrayList<>(List.of(1.26f, 1.575f, 2f, 2.5f, SWITCH, 5f));
                p.args[5] = new ArrayList<>(List.of(1.26f, 2f, SWITCH));
                p.args[6] = cycle;
            }
        });
        XposedBridge.hookMethod(threshold, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (gr(p.thisObject) && ready()) p.setResult(SWITCH);
            }
        });
        XposedBridge.hookMethod(click, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (!gr(p.thisObject) || !ready()) return;
                Object c = XposedHelpers.getObjectField(p.thisObject, "s0");
                // t0 is needed to build GR labels but suppresses physical switching inside Z.
                if (c != null && XposedHelpers.getBooleanField(c, "t0")
                        && (jpeg || tele(manager, keys))) {
                    p.setObjectExtra(EXTRA, c);
                    XposedHelpers.setBooleanField(c, "t0", false);
                }
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object c = p.getObjectExtra(EXTRA);
                if (c != null) XposedHelpers.setBooleanField(c, "t0", true);
            }
        });
        XposedBridge.hookMethod(ratio, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object c = XposedHelpers.getObjectField(p.thisObject, "j");
                if (c == null || !"gr".equals(XposedHelpers.getObjectField(c, "U0"))
                        || XposedHelpers.getBooleanField(c, "C") || !ready() || !tele(manager, keys)) return;
                p.setResult(teleRatio((Float) p.args[0]));
            }
        });
        XposedBridge.hookMethod(refresh, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object owner = p.thisObject;
                if (jpeg || !gr(owner) || !ready() || !tele(manager, keys)) return;
                View v = (View) XposedHelpers.getObjectField(owner, "Z");
                if (v == null) return;
                v.postDelayed(() -> {
                    try {
                        if (!jpeg && v.isAttachedToWindow() && gr(owner) && tele(manager, keys))
                            XposedHelpers.callMethod(owner, "Z", 1.26f, true);
                    } catch (Throwable ignored) {
                        // Presenter disposed during the format switch.
                    }
                }, 300);
            }
        });
        installFormatLabel(loader, mode);
    }
}
