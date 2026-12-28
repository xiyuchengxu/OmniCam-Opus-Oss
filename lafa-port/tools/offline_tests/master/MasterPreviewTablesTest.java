package local.jiege.hook.master;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class MasterPreviewTablesTest {
    private MasterPreviewTablesTest() {}

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    private static void sized(Path path, int size) throws IOException {
        try (RandomAccessFile out = new RandomAccessFile(path.toFile(), "rw")) {
            out.setLength(size);
        }
    }

    private static void test(Path temp, byte[] main) throws IOException {
        Path odm = Files.createDirectory(temp.resolve("stock"));
        Path cache = Files.createDirectory(temp.resolve("camera"));
        Path ksu = Files.createDirectory(temp.resolve("ksu"));
        Path apk = temp.resolve("test.apk");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(apk))) {
            zip.putNextEntry(new ZipEntry("assets/master64_luma.lmt"));
            zip.write(main);
        }
        sized(odm.resolve("BaseLut"), main.length);
        for (String family : List.of("SC", "CWCM")) {
            for (int n = 0; n < 9; n++) {
                sized(odm.resolve(family + "16Lut" + n), 49152);
                sized(odm.resolve(family + "32Lut" + n), 393216);
            }
        }
        for (int i = 0; i < 4; i++) {
            Path sensor = Files.createDirectories(odm.resolve("Photo/Sensor" + i));
            for (int n = 0; n < 8; n++) sized(sensor.resolve("LMTLut" + n), 393216);
        }
        // KSU's main table has the right length but wrong bytes. None of its links exist.
        sized(ksu.resolve("LMTLut0"), main.length);
        var first = MasterPreviewTables.prepare(cache.toFile(), odm.toFile(), ksu.toFile(), apk.toString());
        check(first.source().equals("APK"), "fallback to packaged asset");
        Path folder = first.directory().toPath();
        for (int n = 0; n < 6; n++) {
            Path lut = folder.resolve("LMTLut" + n);
            check(!Files.isSymbolicLink(lut) && Arrays.equals(main, Files.readAllBytes(lut)), "main " + n);
        }
        try (var files = Files.walk(folder)) {
            check(files.filter(Files::isRegularFile).count() == 75, "complete native table set");
        }
        check(Files.readAllBytes(ksu.resolve("LMTLut0"))[131071] == 0, "KSU untouched");
        Files.delete(apk);
        Files.delete(folder.resolve("LMTLut5"));
        var hit = MasterPreviewTables.prepare(cache.toFile(), odm.toFile(), ksu.toFile(), apk.toString());
        check(hit.source().equals("缓存") && Arrays.equals(main, Files.readAllBytes(folder.resolve("LMTLut5"))), "repair evicted slot");
        Files.write(folder.resolve("LMTLut0"), new byte[main.length]);
        try {
            MasterPreviewTables.prepare(cache.toFile(), odm.toFile(), ksu.toFile(), apk.toString());
            throw new AssertionError("corrupt primary accepted");
        } catch (IOException expected) {
            check(expected.getMessage().contains("主表"), "primary status");
        }
        Files.write(ksu.resolve("LMTLut0"), main);
        var recovered = MasterPreviewTables.prepare(cache.toFile(), odm.toFile(), ksu.toFile(), apk.toString());
        check(recovered.source().equals("KSU"), "KSU works without any links");
        Files.delete(folder.resolve("SC16Lut8"));
        sized(odm.resolve("SC16Lut8"), 10);
        try {
            MasterPreviewTables.prepare(cache.toFile(), odm.toFile(), ksu.toFile(), apk.toString());
            throw new AssertionError("short companion accepted");
        } catch (IOException expected) {
            check(expected.getMessage().contains("SC16Lut8"), "companion status");
        }
        check(Files.size(odm.resolve("SC16Lut8")) == 10, "vendor file untouched");
    }

    public static void main(String[] args) throws IOException {
        check(Gt8PresetIsolation.paired(null, List.of("normal"), List.of(1)) != null, "paired");
        check(Gt8PresetIsolation.paired(null, List.of("normal"), List.of()) == null, "missing labels");
        check(Gt8PresetIsolation.paired(null, List.of("normal"), List.of("name")) == null, "wrong label type");
        check(Gt8PresetIsolation.paired(null, List.of(), List.of()) == null, "empty");
        Path temp = Files.createTempDirectory("preview-lmt-");
        try {
            test(temp, Files.readAllBytes(Path.of(args[0])));
        } finally {
            try (var files = Files.walk(temp)) {
                for (Path path : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("PASS preset pairs and preview tables (KSU, APK, cache, 75 files, partial eviction and invalid input)");
    }
}
