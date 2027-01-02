package local.jiege.hook.video;

import static local.jiege.hook.video.ProVideoWide.mainRatio;

public final class ProVideoWideTest {
    private static void expect(float ui, float stock, float expected) {
        float actual = mainRatio(ui, stock);
        if (!(Math.abs(expected - actual) < 0.00001f))
            throw new AssertionError("ui=" + ui + ", expected=" + expected + ", got=" + actual);
    }

    public static void main(String[] args) {
        expect(0.875f, 0.875f, 1f);
        expect(1f, 1f, 24f / 21f);
        expect(1.16f, 1.16f, 1.16f * 24f / 21f);
        expect(35f / 24f, 35f / 24f, 35f / 21f);
        for (float zoom : new float[]{0.6f, 0.8f, 2f, 2.7f, 3f, 6f})
            expect(zoom, zoom, zoom);
        expect(0.875f, 1f, 1f);
        expect(1f, 1.25f, 1.25f);
        float last = 1f;
        for (int i = 8751; i <= 20000; i++) {
            float ui = i / 10000f;
            float next = mainRatio(ui, ui);
            if (!(next > last && next - last < 0.0002f))
                throw new AssertionError("Zoom discontinuity at " + ui);
            last = next;
        }
        System.out.println("ProVideoWideTest passed");
    }
}
