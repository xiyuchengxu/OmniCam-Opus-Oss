package local.jiege.hook.gallery;

import android.view.View;
import android.widget.TextView;

import java.io.File;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import local.jiege.hook.common.Log;

/** Scope the size correction to the Gallery details card. No media or decoder changes. */
public final class Raw50Gallery extends XC_MethodHook {
    private static final String TAG = "GT8Raw50Gallery";
    private static final String LENS_CARD =
            "com.oplus.gallery.photo_page.ui.section.details.widget.PhotoDetailsLensCardView";
    private final Method current;
    private final Field bean, filePath, resolution, dimensions;
    private final ThreadPoolExecutor reader = new ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(8), new ThreadPoolExecutor.DiscardOldestPolicy());

    public static void installGallery(ClassLoader loader) {
        Log.optionalGuard(TAG, "lens details", () -> {
            Class<?> card = Class.forName(LENS_CARD, false, loader);
            Raw50Gallery hook = new Raw50Gallery(card);
            Method bind = card.getDeclaredMethod("i", hook.current.getReturnType());
            if (bind.getReturnType() != void.class) return;
            XposedBridge.hookMethod(bind, hook);
            Log.i(TAG, "RAW details bound");
        });
    }

    // 17.24.84 / 17.31.12 / 17.31.17. The PhotoDetails class changes across builds.
    // i(details) sets the current item and fills tv_resolution and tv_width_height.
    private Raw50Gallery(Class<?> card) throws ReflectiveOperationException {
        current = card.getMethod("getPhotoDetails");
        bean = current.getReturnType().getField("f");
        filePath = bean.getType().getField("s");
        resolution = card.getField("q");
        dimensions = card.getField("r");
        if (filePath.getType() != String.class || resolution.getType() != TextView.class
                || dimensions.getType() != TextView.class) throw new NoSuchFieldException("RAW details");
    }

    private String path(Object details) throws IllegalAccessException {
        Object data = bean.get(details);
        return data == null ? null : (String) filePath.get(data);
    }

    @Override protected void afterHookedMethod(MethodHookParam p) throws IllegalAccessException {
        if (p.hasThrowable() || p.args[0] == null || !(p.thisObject instanceof View card)) return;
        String path = path(p.args[0]);
        if (!Raw50Details.localDng(path)) return;
        if (!(dimensions.get(card) instanceof TextView pixels)
                || !(resolution.get(card) instanceof TextView)) return;
        Locale locale = Locale.getDefault();
        String preview = pixels.getText().toString();
        String full = Raw50Details.fullSize(preview, locale);
        if (full == null) return;
        WeakReference<View> target = new WeakReference<>(card);
        WeakReference<Object> item = new WeakReference<>(p.args[0]);
        reader.execute(() -> {
            if (!Raw50Details.verify(new File(path))) return;
            View view = target.get();
            if (view == null) return;
            view.post(() -> {
                try {
                    // Rebinding can replace either the details object or its inner bean.
                    Object details = item.get();
                    if (details == null || details != current.invoke(view) || !path.equals(path(details))) return;
                    if (!(dimensions.get(view) instanceof TextView sizeView)
                            || !(resolution.get(view) instanceof TextView mpView)
                            || !preview.contentEquals(sizeView.getText())) return;
                    sizeView.setText(full);
                    mpView.setText(String.format(locale, "%dMP", Raw50Details.MEGAPIXELS));
                    Log.i(TAG, "showing verified RAW dimensions");
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    // The host may have disposed of this card while the header was being read.
                }
            });
        });
    }
}
