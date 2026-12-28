package local.jiege.hook.master;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import local.jiege.master.MasterM1State;

/** Materialize the 7.006.424 CombineLut tree in the camera's own cache. No writes to ODM or KSU. */
final class MasterPreviewTables {
    private static final int MAIN = 64 * 64 * 64 * 3 * Float.BYTES;
    private static final String ASSET = "assets/master64_luma.lmt";
    record Prepared(File directory, String source) {}

    private MasterPreviewTables() {}

    static Prepared prepare(File cache, File vendor, File ksu, String apk) throws IOException {
        if (cache == null) throw new IOException("相机缓存不可用");
        Path dir = directory(cache.toPath(), "omnicam_master_7006424_v6");
        Path first = dir.resolve("LMTLut0");
        String source = "缓存";
        if (!valid(first)) {
            byte[] bytes;
            try {
                bytes = primary(Files.newInputStream(ksu.toPath().resolve("LMTLut0")));
                source = "KSU";
            } catch (IOException | SecurityException unreadable) {
                try (ZipFile zip = new ZipFile(apk)) {
                    ZipEntry entry = zip.getEntry(ASSET);
                    if (entry == null) throw new IOException(ASSET);
                    bytes = primary(zip.getInputStream(entry));
                    source = "APK";
                } catch (IOException | RuntimeException error) {
                    throw new IOException("KSU 与 APK 主表读取或校验失败", error);
                }
            }
            write(first, bytes);
        }
        for (int n = 1; n < 6; n++) {
            Path target = dir.resolve("LMTLut" + n);
            if (regular(target, MAIN) && (Files.isSameFile(first, target) || valid(target))) continue;
            try {
                Files.deleteIfExists(target);
                Files.createLink(target, first);
            } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
                write(target, read(Files.newInputStream(first), MAIN));
            }
        }
        // R3 companion entries are root-created symlinks. Open the original ROM files
        // directly as the camera UID. Only copy the known, fixed-size files for this ROM.
        Path stock = vendor.toPath();
        companion(stock, dir, "BaseLut", MAIN);
        for (String family : new String[]{"CWCM", "SC"}) {
            for (int n = 0; n < 9; n++) {
                companion(stock, dir, family + "16Lut" + n, MAIN / 64);
                companion(stock, dir, family + "32Lut" + n, MAIN / 8);
            }
        }
        Path photo = directory(dir, "Photo");
        for (int sensor = 0; sensor < 4; sensor++) {
            String name = "Sensor" + sensor;
            Path dest = directory(photo, name);
            for (int n = 0; n < 8; n++) {
                companion(stock.resolve("Photo").resolve(name), dest, "LMTLut" + n, MAIN / 8);
            }
        }
        return new Prepared(dir.toFile(), source);
    }

    private static Path directory(Path parent, String name) throws IOException {
        Path child = parent.resolve(name);
        if (!Files.exists(child, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(child);
        if (!Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) throw new IOException("缓存目录异常 " + name);
        return child;
    }

    private static boolean regular(Path file, int size) throws IOException {
        return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) == size;
    }

    private static void companion(Path stock, Path dir, String name, int size) throws IOException {
        Path target = dir.resolve(name);
        try {
            if (!regular(target, size)) write(target, read(Files.newInputStream(stock.resolve(name)), size));
        } catch (IOException | SecurityException error) {
            String label = dir.getFileName().toString();
            throw new IOException("配套表读取或缓存失败 " + (label.startsWith("Sensor") ? label + "/" : "") + name, error);
        }
    }

    private static boolean valid(Path table) {
        try {
            if (!regular(table, MAIN)) return false;
            primary(Files.newInputStream(table));
            return true;
        } catch (IOException | SecurityException error) {
            return false;
        }
    }

    private static byte[] primary(InputStream input) throws IOException {
        byte[] bytes = read(input, MAIN);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            String expected = MasterM1State.LMT_LUMA_SHA;
            for (int i = 0; i < digest.length; i++) {
                if ((digest[i] & 255) != Integer.parseInt(expected.substring(i * 2, i * 2 + 2), 16))
                    throw new IOException("LMTLut0 校验失败");
            }
        } catch (NoSuchAlgorithmException error) {
            throw new IOException(error);
        }
        return bytes;
    }

    private static byte[] read(InputStream input, int length) throws IOException {
        try (DataInputStream stream = new DataInputStream(input)) {
            byte[] buffer = new byte[length];
            stream.readFully(buffer);
            if (stream.read() != -1) throw new IOException("表长度异常");
            return buffer;
        }
    }

    private static void write(Path target, byte[] bytes) throws IOException {
        // Never follow an old cache entry when replacing a partially evicted file.
        Path tmp = Files.createTempFile(target.getParent(), ".lut-", ".tmp");
        try {
            Files.write(tmp, bytes);
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
