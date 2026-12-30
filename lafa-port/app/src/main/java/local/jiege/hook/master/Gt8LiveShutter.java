package local.jiege.hook.master;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;
import java.lang.ref.WeakReference;

/** A non-interactive recording indicator. Only the native recorder starts or stops it. */
final class Gt8LiveShutter extends Drawable implements Runnable {
    private static WeakReference<Gt8LiveShutter> current = new WeakReference<>(null);
    private final View shutter;
    private final WeakReference<Object> presenter;
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int alpha = 255;
    private long updated;

    private Gt8LiveShutter(View shutter, Object presenter) {
        this.shutter = shutter;
        this.presenter = new WeakReference<>(presenter);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
    }

    // UI thread only. A burst may report 1, 2, 1, 0 on the same presenter.
    static void update(Activity host, Object source, int handles) {
        Gt8LiveShutter old = current.get();
        if (handles <= 0) {
            if (old != null && old.presenter.get() == source) old.stop();
            return;
        }
        if (!MasterM1Hook.masterEntered() || host.isFinishing() || host.isDestroyed()) return;
        int id = host.getResources().getIdentifier("shutter_button", "id", host.getPackageName());
        View view = id == 0 ? null : host.findViewById(id);
        if (view == null || !view.isShown() || !view.isAttachedToWindow()) return;
        if (old != null && old.shutter == view && old.presenter.get() == source) {
            old.updated = SystemClock.uptimeMillis();
            return;
        }
        if (old != null) old.stop();
        Gt8LiveShutter ring = new Gt8LiveShutter(view, source);
        ring.updated = SystemClock.uptimeMillis();
        current = new WeakReference<>(ring);
        ring.setBounds(0, 0, view.getWidth(), view.getHeight());
        view.getOverlay().add(ring);
        ring.run();
    }

    private void stop() {
        shutter.removeCallbacks(this);
        shutter.getOverlay().remove(this);
        if (current.get() == this) current.clear();
    }

    @Override public void run() {
        // Clean up a lost callback on camera teardown, not an estimate of video length.
        if (!shutter.isAttachedToWindow() || !shutter.isShown() || !MasterM1Hook.masterEntered()
                || SystemClock.uptimeMillis() - updated > 10000L) {
            stop();
            return;
        }
        invalidateSelf();
        shutter.postOnAnimationDelayed(this, 24);
    }

    @Override public void draw(Canvas canvas) {
        float cx = getBounds().exactCenterX(), cy = getBounds().exactCenterY();
        float r = Math.min(cx, cy);
        float arc = r * 0.90f;
        stroke.setColor((alpha * 0x77 / 255) << 24);
        stroke.setStrokeWidth(r * 0.103f);
        canvas.drawCircle(cx, cy, arc, stroke);
        stroke.setColor((alpha << 24) | 0xffffff);
        stroke.setStrokeWidth(r * 0.072f);
        canvas.drawArc(cx - arc, cy - arc, cx + arc, cy + arc,
                (SystemClock.uptimeMillis() % 1000L) * 0.36f, 136, false, stroke);
        canvas.drawCircle(cx, cy, r * 0.15f, stroke);
        stroke.setStrokeWidth(r * 0.035f);
        canvas.drawCircle(cx, cy, r * 0.28f, stroke);
    }

    @Override public void setAlpha(int alpha) { this.alpha = alpha; invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { stroke.setColorFilter(filter); invalidateSelf(); }
    @SuppressWarnings("deprecation")
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
