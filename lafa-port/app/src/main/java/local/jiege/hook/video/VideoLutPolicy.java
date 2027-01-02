package local.jiege.hook.video;

/** Video-only decisions for the GT8 stock SDR GL encoder. */
final class VideoLutPolicy {
    static final int PREVIEW = 1;
    static final int RECORD = 2;
    static final int CUSTOM_TYPE = 15;

    private VideoLutPolicy() {}

    // Keep the stock app strategy. Only expose the missing custom LUT menu.
    static boolean matches(int[] flags) {
        return flags != null && flags.length == 5 && flags[0] == 1
                && flags[3] == 0 && flags[4] == 1;
    }

    // The Gallery picker defaults to 33 when the camera omits the array.
    // The camera's GL loader reads the grid size from each file.
    static int[] pickerSizes(int[] configured) {
        if (configured == null || configured.length == 0) return new int[] {33, 65};
        for (int size : configured) if (size == 65) return configured;
        int[] sizes = java.util.Arrays.copyOf(configured, configured.length + 1);
        sizes[configured.length] = 65;
        return sizes;
    }

    static boolean supported(int width, int height, int fps) {
        return ((width == 1920 && height == 1080) || (width == 3840 && height == 2160))
                && (fps == 24 || fps == 30 || fps == 60);
    }

    // The HDR monitor LUT (tone 2) requires an HLG output surface. Never
    // attach it to the 8-bit BT.709 encoder, even if "record" was remembered.
    static int lut(int tone) {
        return switch (tone) {
            case 1 -> 9;
            case 3 -> CUSTOM_TYPE;
            default -> 0;
        };
    }

    static int effective(int requested, int tone, boolean supported) {
        return requested == RECORD && (!supported || lut(tone) == 0) ? PREVIEW : requested;
    }

    static int encoderLut(boolean log, int effective, int tone) {
        return log && effective == RECORD ? lut(tone) : 0;
    }
}
