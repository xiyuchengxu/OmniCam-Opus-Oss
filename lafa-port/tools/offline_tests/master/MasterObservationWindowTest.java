package local.jiege.master;

import java.util.UUID;

/** Pure synthetic C0 observation-window checks; no camera or device API is loaded. */
public final class MasterObservationWindowTest {
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static MasterObservationWindow make() {
        return new MasterObservationWindow(UUID.randomUUID(), 120_100, 120_100);
    }

    private static void s01FactoryIsNotEntry() {
        MasterObservationWindow w = make();
        w.factory("professional", "wm.j1", 10);
        w.aps("professional_mode", 0, "professional", 11);
        require(w.summary(12, null).contains("active=unobserved"), "constructor is not lifecycle entry");
        require(w.summary(12, null).contains("aps=unobserved/-1"), "APS waits for active mode");
    }

    private static void s02RealProfessionalEntryBindsRoute() {
        MasterObservationWindow w = make();
        w.factory("professional", "wm.j1", 10);
        w.modeSwitch("professional", 11);
        w.entered("professional", "wm.j1", 12);
        w.aps("professional_mode", 0, "professional", 13);
        String out = w.summary(14, null);
        require(out.contains("active=professional (wm.j1)"), "active class recorded");
        require(out.contains("aps=professional/0"), "route bound after onStart");
    }

    private static void s03MasterRouteIsNotNormalized() {
        MasterObservationWindow w = make();
        w.entered("professional", "wm.m0", 10);
        w.aps("professional_mode", 0, "master", 11);
        require(w.summary(12, null).contains("aps=master/0"), "master route preserved");
    }

    private static void s04SwitchClearsOldSession() {
        MasterObservationWindow w = make();
        w.entered("professional", "wm.j1", 10);
        w.aps("professional_mode", 0, "professional", 11);
        w.modeSwitch("highPixel", 12);
        w.aps("professional_mode", 0, "master", 13);
        String out = w.summary(14, null);
        require(out.contains("active=unobserved"), "switch is not entry");
        require(out.contains("aps=unobserved/-1"), "old route cleared on switch");
    }

    private static void s05MixedRoutesAreFlagged() {
        MasterObservationWindow w = make();
        w.entered("professional", "wm.u", 10);
        w.aps("professional_mode", 0, "professionalFull", 11);
        w.aps("professional_mode", 1, "master", 12);
        require(w.summary(13, null).contains("aps=inconsistent"), "mixed camera route rejected");
    }

    private static void s06VersionReadConflictsAreVisible() {
        MasterObservationWindow w = make();
        w.version(0f, 10);
        w.version(2f, 11);
        w.v1(false, 12);
        w.v1(true, 13);
        String out = w.summary(14, null);
        require(out.contains("version=multiple") && out.contains("sdkV1=multiple"), "conflicting reads retained");
    }

    private static void s07DeadlineAndCloseStopWrites() {
        MasterObservationWindow w = make();
        w.entered("professional", "wm.j1", 10);
        require(!w.live(120_100), "deadline inclusive");
        w.aps("professional_mode", 0, "master", 120_101);
        require(w.summary(120_102, null).contains("aps=unobserved/-1"), "expired window ignores events");
        w = make();
        w.close();
        w.entered("professional", "wm.m0", 11);
        require(w.summary(12, "检查已结束").contains("active=unobserved"), "closed window ignores events");
    }

    public static void main(String[] args) {
        s01FactoryIsNotEntry();
        s02RealProfessionalEntryBindsRoute();
        s03MasterRouteIsNotNormalized();
        s04SwitchClearsOldSession();
        s05MixedRoutesAreFlagged();
        s06VersionReadConflictsAreVisible();
        s07DeadlineAndCloseStopWrites();
        System.out.println("PASS 7 C0 observation-window scenarios");
    }
}
