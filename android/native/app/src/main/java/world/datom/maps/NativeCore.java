package world.datom.maps;

/**
 * Static JNI facade over the compiled Jolt core (datom.maps.android-core).
 *
 * <p>The core is owned by {@link MapsActivity}'s single-thread executor: every
 * method here forwards to a {@code :collect-safe} Jolt export, so it is safe to
 * call from any thread, but MapsActivity keeps calls serialized anyway. The
 * methods are additionally {@code synchronized} on the class as a guard against
 * accidental concurrent entry.</p>
 *
 * <p>Lifecycle: {@link #start} runs once after the packaged catalog has been
 * copied to private storage. {@link #stop} finalizes the runtime and is intended
 * for process termination only — never call it on an Activity rotation.</p>
 */
public final class NativeCore {
    static {
        System.loadLibrary("native_core");
    }

    private NativeCore() { }

    /**
     * Initializes the offline catalog. Both paths must be absolute files on
     * device storage. Returns 0 on success, non-zero if the catalog is rejected.
     */
    public static synchronized native int start(String placesPath, String searchPath);

    /**
     * Runs one core event and returns its result as a UTF-8 JSON object, or
     * {@code null} if the core is unavailable or the call failed.
     */
    public static synchronized native String event(String type, String payloadJson);

    /** Finalizes the Jolt runtime. Idempotent; for process termination only. */
    public static synchronized native void stop();
}
