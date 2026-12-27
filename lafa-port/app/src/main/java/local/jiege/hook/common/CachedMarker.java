package local.jiege.hook.common;

import android.os.SystemClock;
import java.io.File;

/** A live diagnostic marker read at most once a second across camera callbacks. */
public final class CachedMarker {
    private static final long CHECK_MS = 1_000;

    private record State(long checkedAt, boolean present) {}

    private final File file;
    private volatile State state;

    public CachedMarker(File file) {
        this.file = file;
    }

    public boolean isEnabled() {
        long now = SystemClock.elapsedRealtime();
        State current = state;
        if (current != null && now - current.checkedAt() < CHECK_MS) return current.present();
        synchronized (this) {
            current = state;
            if (current != null && now - current.checkedAt() < CHECK_MS) return current.present();
            boolean present = file.exists();
            state = new State(now, present);
            return present;
        }
    }
}
