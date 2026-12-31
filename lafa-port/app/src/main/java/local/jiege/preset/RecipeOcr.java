package local.jiege.preset;

import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Canvas;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import com.google.mlkit.common.sdkinternal.MlKitContext;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.media.ExifInterface;
import android.system.Os;
import android.system.OsConstants;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;
import java.io.FileDescriptor;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.concurrent.TimeUnit;

/** The packaged OCR model is only loaded on the camera's existing image import worker. */
public final class RecipeOcr {
    private RecipeOcr() {}

    public static final class Result {
        public final String[] values;
        public final boolean reviewTone;
        private Result(String[] values, boolean reviewTone) {
            this.values = values;
            this.reviewTone = reviewTone;
        }
    }

    public static Result read(Context app, FileDescriptor fd) throws Exception {
        Context module = app.createPackageContext("local.zk.camera", 0);
        Context context = new ContextWrapper(app) {
            @Override public Context getApplicationContext() { return this; }
            @Override public ClassLoader getClassLoader() { return RecipeOcr.class.getClassLoader(); }
            @Override public android.content.res.AssetManager getAssets() { return module.getAssets(); }
            @Override public android.content.res.Resources getResources() { return module.getResources(); }
        };
        MlKitContext.initializeIfNeeded(context, java.util.Arrays.asList(
                new com.google.mlkit.common.internal.CommonComponentRegistrar(),
                new com.google.mlkit.vision.common.internal.VisionCommonRegistrar(),
                new com.google.mlkit.vision.text.internal.TextRegistrar()));
        Os.lseek(fd, 0, OsConstants.SEEK_SET);
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeFileDescriptor(fd, null, opts);
        if (opts.outWidth < 100 || opts.outHeight < 100
                || opts.outWidth > 32768 || opts.outHeight > 32768) return null;
        int rotation = 0;
        try {
            rotation = switch (new ExifInterface(fd).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                case ExifInterface.ORIENTATION_ROTATE_90 -> 90;
                case ExifInterface.ORIENTATION_ROTATE_180 -> 180;
                case ExifInterface.ORIENTATION_ROTATE_270 -> 270;
                default -> 0;
            };
        } catch (java.io.IOException ignored) {}
        opts.inJustDecodeBounds = false;
        opts.inSampleSize = 1;
        while ((long) opts.outWidth * opts.outHeight / opts.inSampleSize / opts.inSampleSize > 6500000
                || Math.max(opts.outWidth, opts.outHeight) / opts.inSampleSize > 4096)
            opts.inSampleSize *= 2;
        Os.lseek(fd, 0, OsConstants.SEEK_SET);
        Bitmap b = BitmapFactory.decodeFileDescriptor(fd, null, opts);
        if (b == null) return null;
        try (TextRecognizer engine = TextRecognition.getClient(
                new ChineseTextRecognizerOptions.Builder().build())) {
            Text text = Tasks.await(engine.process(InputImage.fromBitmap(b, rotation)), 9, TimeUnit.SECONDS);
            String[] result = parse(text);
            if (result != null) return new Result(result, false);
            String[] review = Recipe.reviewToneRow(text.getText());
            if (!text.getText().contains("强度") && !text.getText().contains("锐度")) return null;
            // Isolate the labelled column and resample it before the second pass.
            Rect area = new Rect();
            int count = 0;
            if (rotation == 0) for (Text.TextBlock block : text.getTextBlocks()) {
                for (Text.Line line : block.getLines()) {
                    String label = line.getText().replace(" ", "");
                    for (String name : Recipe.LABELS) {
                        if (label.startsWith(name) && line.getBoundingBox() != null) {
                            area.union(line.getBoundingBox());
                            count++;
                            break;
                        }
                    }
                }
            }
            if (count >= 4 && area.height() > 0) {
                area.inset(-Math.max(52, area.width() / 2), -area.height() / 4);
                area.intersect(0, 0, b.getWidth(), b.getHeight());
            } else {
                area.set(0, 0, b.getWidth(), b.getHeight());
            }
            for (int pass = 0; pass < 2; pass++) {
                float scale = Math.min(pass == 0 ? 2.1f : 1.35f, (pass == 0 ? 2160f : 1520f) / Math.max(area.width(), area.height()));
                int w = Math.max(1, Math.round(area.width() * scale)), h = Math.max(1, Math.round(area.height() * scale));
                Bitmap crop = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                try {
                    Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
                    if (pass == 0) paint.setColorFilter(new ColorMatrixColorFilter(new float[]{
                            -1,0,0,0,255, 0,-1,0,0,255, 0,0,-1,0,255, 0,0,0,1,0}));
                    new Canvas(crop).drawBitmap(b, area, new Rect(0, 0, w, h), paint);
                    Text next = Tasks.await(engine.process(InputImage.fromBitmap(crop, rotation)), 4, TimeUnit.SECONDS);
                    result = parse(next);
                    if (result != null) return new Result(result, false);
                    String[] retry = Recipe.reviewToneRow(next.getText());
                    if (retry != null) {
                        if (review != null) return java.util.Arrays.equals(review, retry)
                                ? new Result(review, true) : null;
                        review = retry;
                    }
                } finally {
                    crop.recycle();
                }
            }
            return null;
        } finally {
            b.recycle();
        }
    }

    private static String[] parse(Text text) {
        String[] fields = Recipe.parse(text.getText());
        if (fields != null) return fields;
        // Two-column guides sometimes place the values in a different OCR block.
        ArrayList<Text.Line> lines = new ArrayList<>();
        for (Text.TextBlock block : text.getTextBlocks())
            for (Text.Line line : block.getLines())
                if (line.getBoundingBox() != null) lines.add(line);
        lines.sort(Comparator.comparingInt(l -> l.getBoundingBox().centerY()));
        StringBuilder rows = new StringBuilder();
        for (int i = 0; i < lines.size();) {
            Rect first = lines.get(i).getBoundingBox();
            int end = i + 1;
            while (end < lines.size() && lines.get(end).getBoundingBox().centerY() - first.centerY()
                    < first.height() * .5f) end++;
            lines.subList(i, end).sort(Comparator.comparingInt(l -> l.getBoundingBox().left));
            for (; i < end; i++) rows.append(lines.get(i).getText());
            rows.append('\n');
        }
        return Recipe.parse(rows.toString());
    }
}
