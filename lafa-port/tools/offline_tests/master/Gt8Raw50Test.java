package local.jiege.hook.master;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import javax.imageio.ImageIO;

/** Regression for the new path. This runs against the debug app classes on the host JDK. */
public final class Gt8Raw50Test {
    private Gt8Raw50Test() {}

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    private static int value(ByteBuffer in, int start, int tag) {
        int n = Short.toUnsignedInt(in.getShort(start));
        for (int i = 0; i < n; i++) {
            int p = start + 2 + i * 12;
            if (Short.toUnsignedInt(in.getShort(p)) == tag) return in.getInt(p + 8);
        }
        throw new AssertionError("Missing tag " + tag);
    }

    public static void main(String[] args) throws Exception {
        check(Gt8Raw50.supported("rear_main") && Gt8Raw50.supported("rear_tele"), "eligible");
        check(!Gt8Raw50.supported("rear_wide") && !Gt8Raw50.supported(null), "lens isolation");
        check(Gt8Raw50.matches(2,21) && Gt8Raw50.matches(4,65), "matched sensors");
        check(!Gt8Raw50.matches(2,65) && !Gt8Raw50.matches(3,16), "no stale metadata");
        check(Gt8Raw50.claim(true,"professional_mode",1,6,6,7), "match");
        check(!Gt8Raw50.claim(false,"professional_mode",1,6,6,7), "off");
        check(!Gt8Raw50.claim(true,"photo_mode",1,6,6,7), "photo isolation");
        check(!Gt8Raw50.claim(true,"professional_mode",2,6,6,7), "ambiguous stream");
        check(!Gt8Raw50.claim(true,"professional_mode",1,6,2,7), "mismatched group");
        check(!Gt8Raw50.claim(true,"professional_mode",1,6,6,0), "no group");
        check(Gt8Raw50.exposurePair(1,33000000,800,800,2000,2000), "pair");
        check(!Gt8Raw50.exposurePair(1,1,800,800,2000,2000), "no duplicate");
        check(!Gt8Raw50.exposurePair(1,260000000,800,800,2000,2000), "too far apart");
        check(!Gt8Raw50.exposurePair(1,33000000,800,801,2000,2000), "ISO");
        check(!Gt8Raw50.exposurePair(1,33000000,800,800,2000,2100), "exposure");
        check(Gt8Raw50Dng.orientation(0) == 1 && Gt8Raw50Dng.orientation(90) == 6
                && Gt8Raw50Dng.orientation(180) == 3 && Gt8Raw50Dng.orientation(270) == 8, "rotation");

        Gt8RawMax receipt = new Gt8RawMax();
        receipt.input(17,4,"super_raw",6,6,true);
        receipt.fullResolution(18,"wrong");
        check(!receipt.receipt(4096,3072).contains("wrong"), "foreign receipt");
        receipt.fullResolution(17,"pair");
        check(receipt.receipt(8192,6144).startsWith("pair"), "receipt");

        Gt8DngPreview.Layout raw = new Gt8DngPreview.Layout(8192,6144,0,1023,
                new float[]{64,64,64,64},new float[]{2,1,2},new float[]{1,0,0,0,1,0,0,0,1},
                new int[]{2,1,1,0});
        Gt8RawExif lens = new Gt8RawExif(0,1,6,65,15.38f,2.6f,null);
        check(Gt8Raw50.usableMetadata(4,lens,17,17L,800,2000L), "full metadata");
        check(!Gt8Raw50.usableMetadata(2,lens,17,17L,800,2000L), "wrong sensor");
        check(!Gt8Raw50.usableMetadata(4,lens,17,18L,800,2000L), "wrong timestamp");
        check(!Gt8Raw50.usableMetadata(4,lens,17,null,800,2000L), "missing timestamp");
        check(!Gt8Raw50.usableMetadata(4,lens,17,17L,null,2000L), "missing ISO");
        check(!Gt8Raw50.usableMetadata(4,lens,17,17L,800,null), "missing shutter");
        check(!Gt8Raw50.usableMetadata(4,null,17,17L,800,2000L), "missing lens");
        ByteArrayOutputStream preview = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(4096,3072,BufferedImage.TYPE_INT_RGB),"jpg",preview);
        byte[] jpeg = preview.toByteArray();
        byte[] pixels = new byte[Gt8Raw50Dng.BYTES];
        for (int i = 0; i < pixels.length; i += 2) {
            pixels[i] = (byte) (i / 2);
            pixels[i+1] = (byte) ((i >>> 9) & 3);
        }
        byte[] encoded = Gt8Raw50Dng.encode(pixels,jpeg,raw,lens,90,"2026:12:30 12:00:00",
                20000000,800,21,new float[]{.5f,1,.5f},0,17,raw.matrix,
                Gt8Raw50Dng.Geo.from(-12.5, 179.999999999, 1700000000000L));
        check("8192×6144".equals(Gt8RawMax.dimensions(encoded)), "CFA IFD");
        ByteBuffer in = ByteBuffer.wrap(encoded).order(ByteOrder.LITTLE_ENDIAN);
        int sub = value(in,8,330), exif = value(in,8,34665), strip = value(in,sub,273);
        check(value(in,8,274) == 6 && value(in,8,256) == 4096 && value(in,8,257) == 3072, "preview");
        check(value(in,sub,33422)==0x00010102 && value(in,sub,50717)==1023, "BGGR");
        check(value(in,sub,262)==32803 && value(in,sub,258)==16 && value(in,sub,259)==1, "CFA16");
        check(value(in,sub,279)==pixels.length && strip+pixels.length==encoded.length, "strip bounds");
        check(Arrays.equals(pixels,0,pixels.length,encoded,strip,encoded.length), "all samples");
        byte[] mode = "ASCII\0\0\0oplus_34360787232\0".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        int comment = value(in, exif, 37510);
        check(Arrays.equals(mode, 0, mode.length, encoded, comment, comment+mode.length), "RAW50 Master tag");
        check(value(in,exif,41989)==65 && value(in,exif,34855)==800, "capture EXIF");
        int gps = value(in,8,34853);
        check(value(in,gps,1) == 'S' && value(in,gps,3) == 'E', "hemisphere");
        check(in.getInt(value(in,gps,4)) == 180, "GPS rounding carry");
        check(in.getInt(value(in,gps,2)+8) == 30, "GPS minutes");
        check(value(in,8,50779) == 17 && value(in,8,50722) > 0, "second illuminant");
        check(Gt8Raw50Dng.Geo.from(0,0,1) == null && Gt8Raw50Dng.Geo.from(91,0,1) == null
                && Gt8Raw50Dng.Geo.from(1,Double.NaN,1) == null, "no bogus GPS");
        check(Gt8BayerPreview.captureMatrix(new float[9]) == null, "empty CCM");
        check(Arrays.equals(Gt8BayerPreview.captureMatrix(raw.matrix), raw.matrix), "unit CCM");
        System.out.println("Gt8Raw50Test passed");
    }
}
