package local.jiege.master;

import local.jiege.master.MasterM1State.GateDecision;

public final class MasterM1StateTest {
    public static void main(String[] args) {
        System.out.println("Running MasterM1StateTest...");

        // 1. JSON comment stripping test
        String sample = "[\n  // line comment\n  /* block comment */\n  {\n    \"tag\": \"com.oplus.feature.master\",\n    \"val\": \"2.0\"\n  }\n]";
        String stripped = MasterM1State.stripJsonComments(sample);
        if (stripped.contains("//") || stripped.contains("/*") || !stripped.contains("2.0")) {
            throw new AssertionError("JSON comment stripping failed: " + stripped);
        }
        System.out.println("  JSON comment stripping: PASS");

        // 2. JPEG validation test
        byte[] validJpg = new byte[2048];
        validJpg[0] = (byte) 0xFF;
        validJpg[1] = (byte) 0xD8;
        if (MasterM1State.isJpegValid(validJpg)) throw new AssertionError("Truncated JPEG accepted");
        validJpg[validJpg.length - 2] = (byte) 0xFF;
        validJpg[validJpg.length - 1] = (byte) 0xD9;
        if (!MasterM1State.isJpegValid(validJpg)) {
            throw new AssertionError("Valid JPEG rejected");
        }
        if (MasterM1State.isJpegValid(new byte[100])) {
            throw new AssertionError("Short buffer accepted");
        }
        System.out.println("  JPEG validation: PASS");

        // 3. Root mirror parsing test
        String mirrorText = "schema=2\npop=off\nxpan=off\nhp=off\nconfig=stock\nenabled=1\ngen=42\nlmt=on\nunit=" + MasterM1State.STOCK_UNIT_SHA + "\nfeat=" + MasterM1State.STOCK_FEAT_SHA + "\nreason=enabled";
        var mirror = MasterM1State.parseRootMirror(mirrorText);
        if (!mirror.valid() || !mirror.enabled() || mirror.gen() != 42L || !mirror.lmt()) {
            throw new AssertionError("Root mirror parse failed: " + mirror);
        }
        System.out.println("  Root mirror parsing: PASS");

        // 4. Gate evaluation test (fail-closed checks)
        // Check non-lapa device
        GateDecision d1 = MasterM1State.evaluateGate(false, true, true, new MasterProfile(false, false, false), false, MasterM1State.STOCK_UNIT_LEN, mirrorText);
        if (d1.active()) throw new AssertionError("Non-lafa accepted");

        // Check rollback marker
        GateDecision d2 = MasterM1State.evaluateGate(true, true, true, new MasterProfile(false, false, false), true, MasterM1State.STOCK_UNIT_LEN, mirrorText);
        if (d2.active()) throw new AssertionError("Rollback accepted");

        // A new switch with a stale stock mirror must not activate the camera.
        GateDecision d3 = MasterM1State.evaluateGate(true, true, true, new MasterProfile(true, false, false), false, MasterM1State.STOCK_UNIT_LEN, mirrorText);
        if (d3.active()) throw new AssertionError("POP conflict accepted");

        GateDecision d4 = MasterM1State.evaluateGate(true, true, true, new MasterProfile(false, true, false), false, MasterM1State.STOCK_UNIT_LEN, mirrorText);
        if (d4.active()) throw new AssertionError("XPAN conflict accepted");

        // Check unit len mismatch
        GateDecision d5 = MasterM1State.evaluateGate(true, true, true, new MasterProfile(false, false, false), false, 12345L, mirrorText);
        if (d5.active()) throw new AssertionError("Unit length mismatch accepted");

        // Check valid active gate
        GateDecision d6 = MasterM1State.evaluateGate(true, true, true, new MasterProfile(false, false, false), false, MasterM1State.STOCK_UNIT_LEN, mirrorText);
        if (!d6.active() || d6.generation() != 42L) {
            throw new AssertionError("Valid gate rejected: " + d6.reason());
        }
        if (MasterM1State.checkGeneration(d6, 41, 0).active()
                || MasterM1State.checkGeneration(d6, 42, 41).active()
                || MasterM1State.checkGeneration(d6, 0, 0).active()
                || !MasterM1State.checkGeneration(d6, 42, 42).active()
                || !MasterM1State.checkGeneration(d6, 42, 0).active()) {
            throw new AssertionError("Unmatched request or old camera process");
        }
        System.out.println("  7-layer gate evaluation (fail-closed): PASS");

        // 5. Session tracker test
        MasterM1State.SessionTracker tracker = new MasterM1State.SessionTracker();
        tracker.onFactory("professional", "wm.m0");
        tracker.onEntered("professional", "wm.m0");
        tracker.onApsRoute("professional_mode", 2, "master");
        tracker.onVersionRead(2.0f);
        tracker.onSdkV1(true);
        var first = tracker.session();
        tracker.onImageReceived(first, validJpg);
        if (tracker.captureCount() != 0) throw new AssertionError("Unsolicited image");
        tracker.onCaptureStarted(first, 1000);
        tracker.onStorage(first, "common", "jpeg", 1001, 1020, 4096, 3072);
        tracker.onStorage(first, "professional", "heic", 1001, 1020, 4096, 3072);
        tracker.onStorage(first, "professional", "jpeg", 999, 1020, 4096, 3072);
        tracker.onStorage(first, "professional", "jpeg", 1021, 1020, 4096, 3072);
        tracker.onStorage(first, "professional", "jpeg", 1001, 1020, 0, 3072);
        if (tracker.storageObserved()) throw new AssertionError("Unrelated storage update");
        tracker.onStorage(first, "professional", "jpeg", 1001, 1020, 4096, 3072);
        if (!tracker.storageObserved() || !tracker.summary(d6, "").contains("4096 × 3072")
                || tracker.drained() || tracker.jpgComplete()) throw new AssertionError("Storage ≠ JPEG callback");
        tracker.onImageReceived(first, new byte[1025]);
        if (tracker.drained() || tracker.captureCount() != 0) throw new AssertionError("Non-JPEG consumed a request");
        tracker.onImageReceived(first, validJpg);
        tracker.onImageReceived(first, validJpg);

        if (tracker.captureCount() != 1 || !tracker.jpgComplete() || tracker.lastBytes() != 2048L || !tracker.drained()) {
            throw new AssertionError("Session tracker summary failed: " + tracker.summary(d6, ""));
        }
        if (MasterM1State.candidateImage(5, 256) || MasterM1State.candidateImage(6, 256)
                || MasterM1State.candidateImage(1, 32) || !MasterM1State.candidateImage(1, 256)) {
            throw new AssertionError("Quick image, auxiliary image or RAW accepted");
        }
        tracker.onApsRoute("professional_mode", 0, "professional");
        if (tracker.apsRoute() != null || tracker.cameraId() != -1) throw new AssertionError("Mixed APS paths");
        tracker.onCaptureStarted(first, 2000);
        if (tracker.storageObserved()) throw new AssertionError("Old storage event reused");
        tracker.onModeSwitch();
        if (tracker.session() != null || tracker.pendingSession() != null || tracker.captureCount() != 0
                || tracker.lastBytes() != 0 || tracker.jpgComplete()) throw new AssertionError("Session leak");
        tracker.onEntered("professional", "wm.j1");
        tracker.onCaptureStarted(first, 2100);
        if (!tracker.drained()) throw new AssertionError("Stale capture request");
        tracker.onCaptureStarted(tracker.session(), 2200);
        tracker.onStorage(first, "professional", "jpeg", 2201, 2220, 4096, 3072);
        if (tracker.storageObserved()) throw new AssertionError("Storage event from old session");
        tracker.onImageReceived(first, validJpg);
        if (tracker.drained() || tracker.captureCount() != 0) throw new AssertionError("Stale callback");
        tracker.onEntered("common", "wm.m0");
        if (tracker.session() != null || tracker.enteredClass() != null) throw new AssertionError("Wrong mode");
        var counts = new MasterM1State.SessionTracker();
        counts.onFactory("professional", "wm.m0");
        counts.onEntered("retroCamera", "retro");
        counts.onEntered("xpan", "panorama");
        counts.onEntered("highPixel", "high");
        counts.onEntered("professional", "wm.j1");
        counts.onEntered("professional", "wm.m0");
        counts.onEntered("common", "wm.m0");
        if (!counts.summary(d6, "").contains("POP 1 · XPAN 1 · 超清 1 · 大师 1")
                || counts.session() != null) throw new AssertionError("Four-mode visit isolation");
        System.out.println("  Session tracker telemetry: PASS");

        System.out.println("ALL MasterM1StateTest PASSED!");
    }
}
