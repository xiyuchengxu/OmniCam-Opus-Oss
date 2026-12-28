package local.jiege.settings;

/**
 * Interface between the settings app and the hooked camera (Diagnostics). The camera cannot see
 * the settings app (package visibility), so the app asks: call(CAMERA_AUTHORITY, METHOD_STATE)
 * on the camera's exported EntryProvider, whose call() the hook answers for the module's uid with
 * the keys below. The call starts the camera process when it is not running. An empty Bundle
 * means the camera is not hooked. The gallery answers the same call on its exported
 * GalleryOpenProvider (GALLERY_AUTHORITY), the one without a permission.
 */
public final class DiagnosticsContract {
    public static final String CAMERA_AUTHORITY = "com.oplus.camera.entry";
    public static final String CAMERA_PROVIDER_CLASS = "com.oplus.camera.entry.EntryProvider";
    public static final String GALLERY_PACKAGE = "com.coloros.gallery3d";
    public static final String GALLERY_AUTHORITY = "com.oppo.gallery3d.open.provider";
    public static final String GALLERY_PROVIDER_CLASS = "com.oplus.gallery.openabilitypage.GalleryOpenProvider";
    public static final String METHOD_STATE = "jiege.diagnostics";
    /** Explicit, temporary professional baseline only. Never an enable command. */
    public static final String METHOD_MASTER_C0 = "jiege.gt8_master_v1.baseline";
    public static final String C0_ACTION = "action";
    public static final String C0_PACKAGE = "package";
    public static final String C0_REQUEST = "request";
    public static final String C0_SESSION = "session";
    public static final String C0_UNTIL = "until";
    public static final String C0_SUMMARY = "summary";
    public static final String C0_ERROR = "error";
    /** GT8 Pro Master Mode M1 runtime status & session receipt query. */
    public static final String METHOD_MASTER_M1 = "jiege.gt8_master_v1.m1";
    public static final String M1_ACTION = "action";
    public static final String M1_PACKAGE = "package";
    public static final String M1_ACTIVE = "active";
    public static final String M1_REASON = "reason";
    public static final String M1_GENERATION = "generation";
    public static final String M1_SESSION = "session";
    public static final String M1_SERIAL = "serial";
    public static final String M1_FACTORY = "factory";
    public static final String M1_ENTERED = "entered";
    public static final String M1_APS_ROUTE = "apsRoute";
    public static final String M1_CAMERA_ID = "cameraId";
    public static final String M1_VERSION = "version";
    public static final String M1_SDK_V1 = "sdkV1";
    public static final String M1_CAPTURES = "captures";
    public static final String M1_JPG_COMPLETE = "jpgComplete";
    public static final String M1_LAST_BYTES = "lastBytes";
    public static final String M1_DRAINED = "drained";
    public static final String M1_STORAGE_OBSERVED = "storageObserved";
    public static final String M1_SUMMARY = "summary";
    public static final String M1_ERROR = "error";
    public static final String MODULE_PACKAGE = "local.zk.camera";
    public static final String KEY_PROCESS = "process";
    public static final String KEY_PID = "pid";
    public static final String KEY_START = "start";
    /** The camera APK. */
    public static final String KEY_APK = "apk";
    /** The module APK the hooks were loaded from. */
    public static final String KEY_MODULE_APK = "moduleApk";
    public static final String KEY_SYMBOLS_RESOLVED = "symbolsResolved";
    public static final String KEY_SYMBOLS_MISSING = "symbolsMissing";
    /** Number of error lines (hooks that failed to install or failed at run time). */
    public static final String KEY_ERRORS = "errors";
    /** Whether the process sees the module's /odm files (false: unmounted for it, features off). */
    public static final String KEY_FILES_MOUNTED = "filesMounted";
    /** Recent module log lines of the camera process. */
    public static final String KEY_LOG = "log";

    private DiagnosticsContract() {}
}
