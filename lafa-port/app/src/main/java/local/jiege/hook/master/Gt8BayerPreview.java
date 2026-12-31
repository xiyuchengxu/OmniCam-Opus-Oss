package local.jiege.hook.master;

/** Sensor-oriented display renders. Never modify the Bayer data. */
final class Gt8BayerPreview {
    interface Rows { void accept(int y, int[] argb); }
    private static final int LEVELS = 4096;
    private final byte[] data;
    private final Gt8DngPreview.Layout raw;
    private final int w, h;
    private final int[] offsets = new int[4];
    private final float[] black = new float[4], scale = new float[4];

    Gt8BayerPreview(byte[] data, Gt8DngPreview.Layout raw) {
        this.data = data;
        this.raw = raw;
        w = raw.width / 2;
        h = raw.height / 2;
        // Slots always R G G B, regardless of the sensor's Bayer phase.
        int green = 1;
        for (int i = 0; i < 4; i++) {
            int c = raw.cfa[i];
            int slot = c == 0 ? 0 : c == 1 ? green++ : 3;
            offsets[slot] = 2 * ((i / 2) * raw.width + i % 2);
            black[slot] = raw.black[i];
            scale[slot] = raw.wb[c] * LEVELS / (raw.white - black[slot]);
        }
    }

    private float read(int base, int slot) {
        int p = base + offsets[slot];
        int value = (data[p] & 255) | ((data[p + 1] & 255) << 8);
        return (value - black[slot]) * scale[slot];
    }

    private float green(int p) {
        return (read(p, 1) + read(p, 2)) * 0.5f;
    }

    private int base(int y) { return raw.first + y * raw.width * 4; }

    private int[] displayCurve(boolean autoExposure) {
        // Only sample this capture's own black-corrected green photosites.
        int[] bins = new int[LEVELS + 1];
        int n = 0;
        for (int y = 0; y + 1 < h; y += 12) {
            for (int x = 0; x + 1 < w; x += 12) {
                int p = base(y) + x * 4, q = base(y + 1) + x * 4;
                float g = (green(p) + green(p + 4) + green(q) + green(q + 4)) * 0.25f;
                bins[Math.min(LEVELS, Math.max(0, Math.round(g)))]++;
                n++;
            }
        }
        int mid = 0, upper = 0, hi = 0, count = 0;
        for (int i = 0; i <= LEVELS; i++) {
            count += bins[i];
            if (count * 2 < n) mid = i + 1;
            if (count * 4 < 3 * n) upper = i + 1;
            if (count * 100 < n * 98) hi = i + 1;
        }
        fillCurve(bins, mid, upper, hi, autoExposure);
        return bins;
    }

    static void fillCurve(int[] bins, int mid, int upper, int hi, boolean autoExposure) {
        double ratio = Math.max(1, hi) / (double) Math.max(24, mid);
        double shoulder = Math.max(0.055, Math.min(0.18, 0.18 * Math.pow(6.0 / ratio, 0.6)));
        // Contrast alone is ambiguous: the same ISO and exposure can produce a
        // very dark preview when a bright lamp leaves the frame. Check where
        // the upper quartile actually falls on the display curve. Fade out the
        // correction near black (sensor noise), and on already bright images.
        double lift = 0;
        if (autoExposure && mid > 8 && upper > 0 && shoulder > 0.065) {
            double q = baseTone(upper, shoulder);
            double room = Math.max(0, Math.min(1, (0.46 - q) / 0.10));
            double backlight = Math.min(1, (shoulder - 0.065) / 0.055);
            lift = 1.66 * room * backlight * Math.min(1, (mid - 8) / 24.0);
        }
        for (int i = 0; i <= LEVELS; i++) {
            double y = baseTone(i, shoulder);
            // Smooth toe leaves deep shadows alone. The y*(1-y)^2.5 term
            // peaks in the midtones and fades to zero before white clips.
            double t = Math.min(1, y / 0.185);
            double toe = t * t * (3 - 2 * t);
            bins[i] = (int) Math.round(255 * (y + lift * toe * y * Math.pow(1 - y, 2.5)));
        }
    }

    private static double baseTone(int i, double shoulder) {
        double x = i / (double) LEVELS;
        return Math.pow(x * (1 + shoulder) / (x + shoulder), 0.78);
    }

    // DNG ColorMatrix1 (D65 XYZ -> camera) times linear sRGB -> D65 XYZ.
    // Normalize each row to white, then invert for the white-balanced sensor.
    static float[] colorMatrix(float[] m) {
        double[] xyz = {0.4124564, 0.3575761, 0.1804375, 0.2126729, 0.7151522,
                0.0721750, 0.0193339, 0.1191920, 0.9503041};
        double[] a = new double[9];
        for (int i = 0; i < 9; i += 3) {
            for (int j = 0; j < 3; j++) {
                a[i+j] = m[i]*xyz[j] + m[i+1]*xyz[j+3] + m[i+2]*xyz[j+6];
            }
            double s = a[i] + a[i+1] + a[i+2];
            if (!(s > 0.01)) return null;
            for (int j = i; j < i+3; j++) a[j] /= s;
        }
        double[] adj = {
                a[4]*a[8]-a[5]*a[7], a[2]*a[7]-a[1]*a[8], a[1]*a[5]-a[2]*a[4],
                a[5]*a[6]-a[3]*a[8], a[0]*a[8]-a[2]*a[6], a[2]*a[3]-a[0]*a[5],
                a[3]*a[7]-a[4]*a[6], a[1]*a[6]-a[0]*a[7], a[0]*a[4]-a[1]*a[3]};
        double det = a[0]*adj[0] + a[1]*adj[3] + a[2]*adj[6];
        if (!(Math.abs(det) > 0.001)) return null;
        float[] result = new float[9];
        for (int i = 0; i < 9; i++) {
            result[i] = (float) (adj[i] / det);
            if (!(Math.abs(result[i]) < 6)) return null;
        }
        return result;
    }

    static float[] captureMatrix(float[] matrix) {
        if (matrix == null || matrix.length != 9) return null;
        float[] normalized = new float[9];
        for (int i = 0; i < 9; i += 3) {
            float sum = matrix[i] + matrix[i+1] + matrix[i+2];
            if (!(sum >= 0.85f && sum <= 1.15f && matrix[i+i/3] > 0.40f)) return null;
            for (int j = i; j < i+3; j++) {
                normalized[j] = matrix[j] / sum;
                if (!(Math.abs(normalized[j]) < 3.5f)) return null;
            }
        }
        return normalized;
    }

    private void load(int y, float[] row) {
        for (int x = 0, p = base(y); x < w; x++, p += 4) {
            row[x] = read(p, 0);
            row[x+w] = green(p);
            row[x+w*2] = read(p, 3);
        }
    }

    private static int channel(int[] curve, float value) {
        return curve[Math.max(0, Math.min(LEVELS, (int) (value + 0.5f)))];
    }

    // Decode each photosite in its own Bayer phase. Mirroring preserves that
    // phase at the edges (clamping would treat a red site as green, etc.).
    private void sensorRow(int y, float[] line) {
        int phase = (y & 1) << 1;
        int p = raw.first + y * raw.width * 2;
        for (int x = 0; x < raw.width; x++, p += 2) {
            int site = phase + (x & 1);
            float blackLevel = raw.black[site];
            int v = (data[p] & 255) | ((data[p+1] & 255) << 8);
            line[x] = (v - blackLevel) * raw.wb[raw.cfa[site]] * LEVELS / (raw.white - blackLevel);
        }
    }

    // Interpolate green along the weaker gradient. At red/blue sites store
    // the measured colour minus green, so edges can be shared across channels.
    private void reconstruct(int y, float[][] sensor, float[] row) {
        int n = raw.width;
        float[] prev = sensor[0], here = sensor[1], next = sensor[2];
        int parity = raw.cfa[(y & 1) << 1] == 1 ? 1 : 0;
        for (int x = 0; x < n; x++) {
            if ((x & 1) != parity) {
                row[x] = here[x];
                continue;
            }
            float left = here[x == 0 ? 1 : x-1], right = here[x == n-1 ? n-2 : x+1];
            float top = prev[x], bottom = next[x];
            float dx = Math.abs(left - right) + 16, dy = Math.abs(top - bottom) + 16;
            float green = ((left + right) * dy + (top + bottom) * dx) * 0.5f / (dx + dy);
            row[x] = green;
            row[n+x] = here[x] - green;
        }
    }

    private static void advance(float[][] lines) {
        float[] used = lines[0];
        lines[0] = lines[1];
        lines[1] = lines[2];
        lines[2] = used;
    }

    /** Full Bayer demosaic using a constant number of scanlines. */
    boolean renderFull(boolean autoExposure, Rows output) {
        float[] c = colorMatrix(raw.matrix);
        if (c == null) return false;
        int n = raw.width, height = raw.height;
        int[] curve = displayCurve(autoExposure), pixels = new int[n];
        float[][] sensor = new float[3][n], lines = new float[3][2*n];
        sensorRow(1, sensor[0]);
        sensorRow(0, sensor[1]);
        sensorRow(1, sensor[2]);
        reconstruct(0, sensor, lines[1]);
        for (int y = 0; y < height; y++) {
            if (y + 1 < height) {
                advance(sensor);
                sensorRow(y + 2 < height ? y + 2 : y, sensor[2]);
                reconstruct(y+1, sensor, lines[2]);
            }
            float[] prev = y == 0 ? lines[2] : lines[0], here = lines[1];
            float[] next = y == height-1 ? prev : lines[2];
            int phase = (y & 1) << 1;
            boolean redRow = raw.cfa[phase] == 0 || raw.cfa[phase+1] == 0;
            for (int x = 0; x < n; x++) {
                int l = x == 0 ? 1 : x-1, r = x == n-1 ? n-2 : x+1;
                float same, other;
                if (raw.cfa[phase + (x & 1)] == 1) {
                    same = (here[n+l] + here[n+r]) * 0.5f;
                    other = (prev[n+x] + next[n+x]) * 0.5f;
                } else {
                    same = here[n+x];
                    other = (prev[n+l] + prev[n+r] + next[n+l] + next[n+r]) * 0.25f;
                }
                float g = here[x];
                float red = Math.min(LEVELS, g + (redRow ? same : other));
                float blue = Math.min(LEVELS, g + (redRow ? other : same));
                g = Math.min(LEVELS, g);
                int rr = channel(curve, c[0]*red + c[1]*g + c[2]*blue);
                int gg = channel(curve, c[3]*red + c[4]*g + c[5]*blue);
                int bb = channel(curve, c[6]*red + c[7]*g + c[8]*blue);
                pixels[x] = 0xff000000 | (rr << 16) | (gg << 8) | bb;
            }
            output.accept(y, pixels);
            advance(lines);
        }
        return true;
    }

    boolean render(boolean autoExposure, Rows output) {
        float[] c = raw.display == null ? colorMatrix(raw.matrix) : raw.display;
        if (c == null) return false;
        int[] curve = displayCurve(autoExposure), pixels = new int[w];
        float[][] rows = new float[3][3*w];
        load(0, rows[0]);
        load(0, rows[1]);
        for (int y = 0; y < h; y++) {
            load(Math.min(h - 1, y + 1), rows[2]);
            for (int x = 0; x < w; x++) {
                // Reduce single-frame colour noise in shadows. Ignore neighbours
                // across a brightness edge and keep the central green detail.
                float center = rows[1][x+w], threshold = 32 + Math.abs(center) * 0.32f;
                float rs = 0, gs = 0, bs = 0;
                int count = 0;
                for (float[] row : rows) {
                    for (int j = Math.max(0, x-1); j <= Math.min(w-1, x+1); j++) {
                        float g = row[j+w];
                        if (Math.abs(g - center) > threshold) continue;
                        rs += row[j];
                        gs += g;
                        bs += row[j+w*2];
                        count++;
                    }
                }
                float detail = (center - gs / count) * 0.45f;
                float r = Math.min(LEVELS, rs/count + detail);
                float g = Math.min(LEVELS, gs/count + detail);
                float b = Math.min(LEVELS, bs/count + detail);
                int red = channel(curve, c[0]*r + c[1]*g + c[2]*b);
                int green = channel(curve, c[3]*r + c[4]*g + c[5]*b);
                int blue = channel(curve, c[6]*r + c[7]*g + c[8]*b);
                pixels[x] = 0xff000000 | (red << 16) | (green << 8) | blue;
            }
            output.accept(y, pixels);
            float[] used = rows[0];
            rows[0] = rows[1];
            rows[1] = rows[2];
            rows[2] = used;
        }
        return true;
    }
}
