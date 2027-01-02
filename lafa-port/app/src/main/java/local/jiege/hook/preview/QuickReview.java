package local.jiege.hook.preview;

import android.content.ContentValues;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Size;
import android.view.View;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import local.jiege.hook.gr.GrZoom;
import local.jiege.hook.master.MasterM1Hook;
import local.jiege.hook.master.MasterProcessing;
import local.jiege.hook.modestate.LiveMode;

/** 7.006.424 publishes a quick JPEG before the final GR, Master or XPAN picture is ready. */
public final class QuickReview {
    private static final long MAX_WAIT_MS = 1800;

    private static boolean jpeg(String format) {
        return "jpeg".equalsIgnoreCase(format) || "jpg".equalsIgnoreCase(format);
    }

    public static boolean eligible(String mode, String format, boolean tele, boolean master) {
        if (format != null && !jpeg(format)) return false;
        return "xpan".equals(mode) || (tele && "gr".equals(mode)) ||
                (master && ("master".equals(mode) || "professional".equals(mode)));
    }

    public static boolean grUltra(String mode, String format, boolean ultraJpeg) {
        return ultraJpeg && "gr".equals(mode) && (format == null || jpeg(format));
    }

    private static final class Shot {
        final long start = SystemClock.uptimeMillis();
        final boolean highPixel;
        final boolean framedPreview;
        volatile Uri saved;

        Shot(boolean highPixel, boolean ultra) {
            this.highPixel = highPixel;
            framedPreview = highPixel || ultra;
        }
    }

    public static boolean fresh(long now, long start) {
        return start >= 0 && now >= start && now - start < 8000;
    }

    public static boolean master200(boolean master, int width, int height) {
        return master && Math.max(width, height) == 16384 && Math.min(width, height) == 12288;
    }

    public static boolean within(long now, long click) {
        return click >= 0 && now >= click && now - click < MAX_WAIT_MS;
    }

    private static Field field(Class<?> owner, String name, Class<?> type) throws ReflectiveOperationException {
        Field f = owner.getDeclaredField(name);
        if (f.getType() != type) throw new NoSuchFieldException(name);
        f.setAccessible(true);
        return f;
    }

    private final LinkedHashMap<Long, Shot> jobs = new LinkedHashMap<>();
    private final Field thumbnail, date, uri, paused, transition, rotation, fromPreview, preview;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Request request;
    private Object opening; // Synchronous re-entry from Request.open on the main thread.
    // The camera may reuse a thumbnail object for another shot. Never pin its pixels
    // or return an older picture to the album binder after the selection changes.
    private record Bound(WeakReference<Object> item, long key, Uri uri, WeakReference<Bitmap> image) {}
    private volatile Bound bound;

    private QuickReview(Class<?> ui, Class<?> item) throws ReflectiveOperationException {
        thumbnail = field(ui, "h", item);
        date = field(item, "f", long.class);
        uri = field(item, "b", Uri.class);
        paused = field(ui, "j", boolean.class);
        transition = field(item, "m", Bitmap.class);
        preview = field(item, "g", Bitmap.class);
        rotation = field(item, "l", int.class);
        fromPreview = field(item, "k", boolean.class);
    }

    private synchronized void start(long key, boolean highPixel, boolean ultra) {
        if (key <= 0 || jobs.containsKey(key)) return;
        if (jobs.size() >= 8) jobs.remove(jobs.keySet().iterator().next());
        jobs.put(key, new Shot(highPixel, ultra));
        if (highPixel) MasterProcessing.start(key);
    }

    private synchronized Shot find(long key) {
        Shot s = jobs.get(key);
        // A clipped quick JPEG can outlive the save on both 200 MP and GR ultra-wide.
        // Keep just the key/URI in the bounded eight-shot map.
        return s != null && (s.framedPreview || fresh(SystemClock.uptimeMillis(), s.start)) ? s : null;
    }

    // Decode only the still that was tapped. ImageDecoder applies the EXIF orientation.
    // Never modify the file, its gain map, or the gallery's rendering of the full image.
    private static Bitmap decode(android.content.ContentResolver resolver, Uri uri) {
        try {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri), (decoder, info, src) -> {
                int side = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                decoder.setTargetSampleSize(Math.max(1, (side + 1599) / 1600));
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
            });
        } catch (java.io.IOException | RuntimeException | OutOfMemoryError failure) {
            return null;
        }
    }

    // eq.e.g is the already oriented, framed preview for this shutter. The
    // separate fast JPEG can be clipped in the SDR base itself. Never strip
    // gain data on a bitmap borrowed from the camera or pass it to its recycler.
    private Bitmap previewCopy(Object current) {
        try {
            Bitmap source = (Bitmap) preview.get(current);
            if (source == null || source.isRecycled() || source.getConfig() != Bitmap.Config.ARGB_8888
                    || (long) source.getWidth() * source.getHeight() > 4_000_000) return null;
            return source.copy(Bitmap.Config.ARGB_8888, true);
        } catch (IllegalAccessException | RuntimeException | OutOfMemoryError ignored) {
            return null;
        }
    }

    private final class Request implements Runnable {
        final long tapped = SystemClock.uptimeMillis();
        final Object owner;
        final View button;
        final Shot shot;
        final long key;
        final Uri selected;
        final String mode = LiveMode.currentMode();
        boolean decoding;

        Request(Object owner, View button, Shot shot, long key, Uri selected) {
            this.owner = owner;
            this.button = button;
            this.shot = shot;
            this.key = key;
            this.selected = selected;
        }

        private Object valid() {
            if (request != this || !button.isAttachedToWindow() || !button.hasWindowFocus()
                    || !button.isShown() || !java.util.Objects.equals(mode, LiveMode.currentMode())) return null;
            try {
                Object item = thumbnail.get(owner);
                if (paused.getBoolean(owner) || item == null || date.getLong(item) != key ||
                        !selected.equals(uri.get(item))) return null;
                return item;
            } catch (IllegalAccessException ignored) {
                return null;
            }
        }

        @Override public void run() {
            if (request != this) return;
            if (valid() == null) { request = null; return; }
            // GR ultra-wide publishes a much brighter quick JPEG. Give its matching
            // final URI the same bounded wait as tele. A 200 MP save can take
            // substantially longer, so keep the immediate framed preview there.
            if (shot.highPixel && shot.saved == null) { open(null); return; }
            if (!within(SystemClock.uptimeMillis(), tapped)) { open(null); return; }
            if (shot.saved == null) {
                main.postDelayed(this, 32);
                return;
            }
            if (!selected.equals(shot.saved)) { open(null); return; }
            if (decoding) return;
            decoding = true;
            var resolver = button.getContext().getContentResolver();
            main.postDelayed(this, Math.max(1, tapped + MAX_WAIT_MS - SystemClock.uptimeMillis()));
            new Thread(() -> {
                Bitmap b = decode(resolver, selected);
                main.post(() -> open(b));
            }, "OmniCam-Review").start();
        }

        private void open(Bitmap b) {
            if (request != this) return;
            main.removeCallbacks(this);
            Object current = valid();
            request = null;
            if (current == null) return;
            if (!shot.framedPreview) {
                synchronized (QuickReview.this) { jobs.remove(key); }
            } else if (b == null && (shot.saved == null || selected.equals(shot.saved))) {
                b = previewCopy(current);
            }
            if (b != null) {
                try {
                    if (b.hasGainmap()) b.setGainmap(null);
                    transition.set(current, b);
                    // The binder uses the quick copy separately from the transition surface.
                    rotation.setInt(current, 0);
                    fromPreview.setBoolean(current, false);
                    bound = new Bound(new WeakReference<>(current), key, selected, new WeakReference<>(b));
                } catch (RuntimeException | IllegalAccessException ignored) {}
            }
            opening = owner;
            try {
                ((View.OnClickListener) owner).onClick(button);
            } finally {
                opening = null;
            }
        }
    }

    public static void install(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> info = loader.loadClass("en.z0$a");
        Method generate = loader.loadClass("en.z0").getDeclaredMethod("L", info, Bitmap.class);
        Field mode = field(info, "c", String.class);
        Field format = field(info, "P", String.class);
        Field date = field(info, "l", long.class);
        Field size = field(info, "e", Size.class);
        Class<?> pic = loader.loadClass("com.oplus.camera.picturestore.CameraPicture");
        Method saved = loader.loadClass("yn.p").getDeclaredMethod("Z", pic, ContentValues.class);
        Field written = field(pic, "q", long.class);
        Field writtenUri = field(pic, "g", Uri.class);
        Field writtenFormat = field(pic, "n", String.class);
        Class<?> ui = loader.loadClass("cq.q2");
        Class<?> item = loader.loadClass("eq.e");
        Method click = ui.getDeclaredMethod("onClick", View.class);
        Method quick = item.getDeclaredMethod("s", boolean.class);
        if (saved.getReturnType() != pic || !View.OnClickListener.class.isAssignableFrom(ui)
                || quick.getReturnType() != Bitmap.class) throw new NoSuchMethodException("review");
        QuickReview review = new QuickReview(ui, item);
        XposedBridge.hookMethod(generate, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) throws IllegalAccessException {
                Object source = p.args[0];
                if (source == null || !MasterM1Hook.compatibleCamera()) return;
                String name = (String) mode.get(source);
                boolean master = ("master".equals(name) || "professional".equals(name)) && MasterM1Hook.active();
                String type = (String) format.get(source);
                // Bind the lens at capture. The user may have switched focal lengths by review time.
                boolean ultra = grUltra(name, type, GrZoom.isUltraJpeg());
                if (ultra || eligible(name, type, GrZoom.isTeleJpeg(), master)) {
                    // The first callback has the requested size. The quick JPEG that
                    // follows has its own, much smaller dimensions and the same key.
                    Size output = (Size) size.get(source);
                    review.start(date.getLong(source), output != null &&
                            master200(master, output.getWidth(), output.getHeight()), ultra);
                }
            }
        });
        XposedBridge.hookMethod(saved, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) throws IllegalAccessException {
                if (p.hasThrowable() || p.getResult() == null) return;
                Shot s = review.find(written.getLong(p.getResult()));
                if (s != null && jpeg((String) writtenFormat.get(p.getResult()))) {
                    s.saved = (Uri) writtenUri.get(p.getResult());
                    if (s.highPixel) MasterProcessing.saved(written.getLong(p.getResult()));
                }
            }
        });
        XposedBridge.hookMethod(quick, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) throws IllegalAccessException {
                Bound view = review.bound;
                if (view == null || view.item.get() != p.thisObject ||
                        view.key != review.date.getLong(p.thisObject) || !view.uri.equals(review.uri.get(p.thisObject))) return;
                Bitmap b = view.image.get();
                if (b == null || b.isRecycled() || b != review.transition.get(p.thisObject)) return;
                try {
                    Bitmap copy = Boolean.TRUE.equals(p.args[0]) ? b.copy(Bitmap.Config.ARGB_8888, true) : b;
                    if (copy != null) p.setResult(copy);
                } catch (RuntimeException | OutOfMemoryError ignored) {
                    // Use the camera's own binder on allocation failure.
                }
            }
        });
        XposedBridge.hookMethod(click, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) throws IllegalAccessException {
                Object owner = p.thisObject;
                if (review.opening == owner) return;
                Object selected = review.thumbnail.get(owner);
                if (selected == null || !(p.args[0] instanceof View v) || review.paused.getBoolean(owner)) return;
                long key = review.date.getLong(selected);
                Shot job = review.find(key);
                if (job == null || !(review.uri.get(selected) instanceof Uri uri)
                        || !"media".equals(uri.getAuthority())) return;
                if (job.framedPreview && job.saved != null && !job.saved.equals(uri)) return;
                if (review.request == null || review.request.key != key || !uri.equals(review.request.selected)) {
                    review.request = review.new Request(owner, v, job, key, uri);
                    review.main.post(review.request);
                }
                p.setResult(null);
            }
        });
    }
}
