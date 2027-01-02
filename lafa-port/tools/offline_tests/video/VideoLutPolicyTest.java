package local.jiege.hook.video;

import static local.jiege.hook.video.VideoLutPolicy.*;

public final class VideoLutPolicyTest {
    private static void check(boolean value) {
        if (!value) throw new AssertionError();
    }

    public static void main(String[] args) {
        check(java.util.Arrays.equals(pickerSizes(null), new int[] {33, 65}));
        int[] stock = {17, 33};
        int[] extra = pickerSizes(stock);
        check(java.util.Arrays.equals(extra, new int[] {17, 33, 65}) && stock.length == 2);
        check(pickerSizes(extra) == extra);
        check(matches(new int[] {1, 0, 0, 0, 1}));
        check(!matches(null) && !matches(new int[0]));
        check(!matches(new int[] {1, 0, 0, 1, 1}));
        check(!matches(new int[] {1, 0, 0, 0, 0}));
        check(!matches(new int[] {1, 1, 1, 1, 1, 1, 1, 2, 1, 1}));
        for (int fps : new int[] {24, 30, 60}) {
            check(supported(3840, 2160, fps) && supported(1920, 1080, fps));
        }
        check(!supported(3840, 2160, 120) && !supported(1920, 1080, 120));
        check(!supported(3840, 1608, 30) && !supported(7680, 4320, 30));
        check(!supported(1920, 1440, 30) && !supported(1920, 1080, 0));
        for (int tone : new int[] {-1, 0, 1, 2, 3, 4}) {
            for (int requested : new int[] {-1, 0, PREVIEW, RECORD}) {
                for (boolean allowed : new boolean[] {false, true}) {
                    int mode = effective(requested, tone, allowed);
                    check(encoderLut(false, mode, tone) == 0);
                    int type = encoderLut(true, mode, tone);
                    if (requested != RECORD) check(requested == mode && type == 0);
                    else if (!allowed || (tone != 1 && tone != 3)) check(mode == PREVIEW && type == 0);
                    else check(mode == RECORD && type == (tone == 3 ? 15 : 9));
                }
            }
        }
        System.out.println("GT8 professional video LOG LUT policy passed");
    }
}
