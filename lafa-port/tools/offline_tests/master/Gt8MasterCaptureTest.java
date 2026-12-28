package local.jiege.hook.master;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import local.jiege.hook.master.Gt8MasterCapture.Flight;
import local.jiege.settings.ModuleSettings;

public final class Gt8MasterCaptureTest {
    private Gt8MasterCaptureTest() {}

    private static void expect(boolean actual, String what) {
        if (!actual) throw new AssertionError(what);
    }

    public static void main(String[] args) throws InterruptedException {
        expect(!ModuleSettings.defaultValue(ModuleSettings.GT8_MASTER_RAW_COMPAT), "RAW defaults off");
        expect("none".equals(Gt8MasterCapture.request("jpg_max", true)), "retire full-size");
        expect("super_raw".equals(Gt8MasterCapture.request("raw", true)), "opt-in Super RAW");
        expect("raw".equals(Gt8MasterCapture.request("raw", false)), "no opt-in");
        for (String s : List.of("none", "hq_raw", "super_raw", "unknown")) {
            expect(s.equals(Gt8MasterCapture.request(s, true)), "preserve " + s);
        }
        UUID id = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        long t = 100_000;
        String pro = "professional";
        for (int mask = 0; mask < 64; mask++) {
            Flight trial = new Flight();
            String reason = Gt8MasterCapture.check((mask & 1) == 0, "raw",
                    (mask & 2) != 0 ? "super_raw" : "raw", (mask & 4) != 0, (mask & 8) != 0,
                    (mask & 16) != 0 ? pro : "professionalFull", (mask & 32) != 0 ? id : null, trial, t);
            expect((reason == null) == (mask == 63) && trial.waiting() == (mask == 63), "gate " + mask);
        }
        Flight f = new Flight();
        for (String bad : List.of("jpg_max", "hq_raw", "future")) {
            expect(Gt8MasterCapture.check(false, bad, "none", true, true, pro, id, f, t) != null, bad);
        }
        expect(Gt8MasterCapture.check(true, "none", "none", false, true, pro, id, f, t) != null, "stale MAX");
        expect(Gt8MasterCapture.check(false, "none", "raw", false, true, pro, id, f, t) != null, "transition");
        AtomicInteger wins = new AtomicInteger();
        Runnable task = () -> { if (f.begin(id, t)) wins.incrementAndGet(); };
        Thread a = new Thread(task);
        Thread b = new Thread(task);
        a.start();
        b.start();
        a.join();
        b.join();
        expect(wins.get() == 1 && f.waiting(), "one pending");
        expect(Gt8MasterCapture.check(false, "none", "none", false, false, null, null, f, t) == null,
                "JPG independent of RAW");
        expect(!f.complete(id, pro, "jpeg", t, t, 10, 10), "paired jpg");
        expect(!f.complete(other, pro, "dng", t, t, 10, 10), "different session");
        expect(!f.complete(id, "common", "dng", t, t, 10, 10), "other mode");
        expect(!f.complete(id, pro, "dng", t, t, -1, -1), "pending dimensions");
        expect(!f.complete(id, pro, "dng", t - 501, t, 10, 10), "stale frame");
        expect(!f.complete(id, pro, "dng", t + 1, t, 10, 10), "future frame");
        expect(!f.complete(id, pro, "dng", t, t + 60_001, 10, 10), "late receipt");
        expect(!f.begin(other, t + 90_000), "no automatic retries after mode switch or timeout");
        expect(f.complete(id, pro, "dng", t, t + 200, 10, 10) && !f.waiting(), "matching receipt");
        expect(f.begin(id, t + 250), "reopened");
        expect(!f.complete(id, pro, "dng", t, t + 260, 10, 10), "duplicate receipt");
        expect(f.complete(id, "master", "image/x-adobe-dng", t + 300, t + 320, 10, 10), "second receipt");
        System.out.println("PASS Master format safety, 64 gate combinations, outstanding RAW and storage correlation");
    }
}
