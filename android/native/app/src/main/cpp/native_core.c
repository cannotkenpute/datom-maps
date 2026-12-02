/*
 * JNI bridge between world.datom.maps.NativeCore and the compiled Jolt core
 * (datom.maps.android-core). The Jolt library is linked into this .so; its
 * datom_start / datom_event / datom_event_free exports are resolved through
 * jolt_lookup after jolt_library_init publishes the export table.
 *
 * Ownership: datom_event returns a malloc'd UTF-8 buffer owned by the caller.
 * This shim copies it into a Java String and releases it immediately, so no
 * Jolt allocation ever escapes into Java. Mirrors the exact ABI exercised by
 * android/native/jolt/test/abi_smoke.c.
 */
#include <jni.h>
#include <stddef.h>
#include <string.h>

/* The only symbols a `jolt build --library` object exports directly. */
extern int jolt_library_init(int argc, char **argv);
extern void *jolt_lookup(const char *name);
extern void jolt_library_release_thread(void);
extern void jolt_library_shutdown(void);

/* datom.maps.android-core exports, resolved through jolt_lookup. */
static int (*datom_start_fn)(const char *places_path, const char *search_path);
static char *(*datom_event_fn)(const char *type, const char *json);
static void (*datom_event_free_fn)(char *ptr);

static int initialized = 0;

/* NewStringUTF expects modified UTF-8 and would corrupt any non-BMP code point
 * in the core's JSON, so convert standard UTF-8 via String(byte[], "UTF-8"). */
static jstring utf8_to_jstring(JNIEnv *env, const char *utf8) {
    size_t len = strlen(utf8);
    if (len > (size_t) 0x7fffffff) return NULL;
    jclass cls = (*env)->FindClass(env, "java/lang/String");
    if (cls == NULL) return NULL;
    jmethodID ctor = (*env)->GetMethodID(env, cls, "<init>", "([BLjava/lang/String;)V");
    if (ctor == NULL) return NULL;
    jbyteArray bytes = (*env)->NewByteArray(env, (jsize) len);
    if (bytes == NULL) return NULL;
    (*env)->SetByteArrayRegion(env, bytes, 0, (jsize) len, (const jbyte *) utf8);
    jstring charset = (*env)->NewStringUTF(env, "UTF-8");
    if (charset == NULL) return NULL;
    return (*env)->NewObject(env, cls, ctor, bytes, charset);
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void) vm;
    (void) reserved;
    if (jolt_library_init(0, NULL) != 0) return JNI_ERR;
    /* Resolve the core's exports while the init thread is still an active Chez
       thread: jolt_lookup enters a plain (non-:collect-safe) foreign-callable
       whose (string) argument allocates a Scheme string, which is only safe on
       an active thread. Cache the pointers before releasing the thread below. */
    datom_start_fn = (int (*)(const char *, const char *)) jolt_lookup("datom_start");
    datom_event_fn = (char *(*)(const char *, const char *)) jolt_lookup("datom_event");
    datom_event_free_fn = (void (*)(char *)) jolt_lookup("datom_event_free");
    if (datom_start_fn == NULL || datom_event_fn == NULL || datom_event_free_fn == NULL) {
        return JNI_ERR;
    }
    /* The thread that called jolt_library_init stays an ACTIVE Chez thread and,
       while parked in host code, blocks a collection started from any other
       thread. Release it now that the lookups are done; every later call enters
       through a :collect-safe export, which activates its caller on the way in. */
    jolt_library_release_thread();
    initialized = 1;
    return JNI_VERSION_1_6;
}

JNIEXPORT void JNICALL JNI_OnUnload(JavaVM *vm, void *reserved) {
    (void) vm;
    (void) reserved;
    if (initialized) {
        initialized = 0;
        jolt_library_shutdown();
    }
}

JNIEXPORT jint JNICALL Java_world_datom_maps_NativeCore_start(
        JNIEnv *env, jclass cls, jstring places_path, jstring search_path) {
    (void) cls;
    if (!initialized || datom_start_fn == NULL) return -1;
    const char *places = (*env)->GetStringUTFChars(env, places_path, NULL);
    if (places == NULL) return -1;
    const char *search = (*env)->GetStringUTFChars(env, search_path, NULL);
    if (search == NULL) {
        (*env)->ReleaseStringUTFChars(env, places_path, places);
        return -1;
    }
    int rc = datom_start_fn(places, search);
    (*env)->ReleaseStringUTFChars(env, search_path, search);
    (*env)->ReleaseStringUTFChars(env, places_path, places);
    return (jint) rc;
}

JNIEXPORT jstring JNICALL Java_world_datom_maps_NativeCore_event(
        JNIEnv *env, jclass cls, jstring type, jstring json) {
    (void) cls;
    if (!initialized || datom_event_fn == NULL) return NULL;
    const char *type_c = (*env)->GetStringUTFChars(env, type, NULL);
    if (type_c == NULL) return NULL;
    const char *json_c = (*env)->GetStringUTFChars(env, json, NULL);
    if (json_c == NULL) {
        (*env)->ReleaseStringUTFChars(env, type, type_c);
        return NULL;
    }
    char *result = datom_event_fn(type_c, json_c);
    (*env)->ReleaseStringUTFChars(env, json, json_c);
    (*env)->ReleaseStringUTFChars(env, type, type_c);
    if (result == NULL) return NULL;
    jstring jresult = utf8_to_jstring(env, result);
    datom_event_free_fn(result);
    return jresult;
}

JNIEXPORT void JNICALL Java_world_datom_maps_NativeCore_stop(JNIEnv *env, jclass cls) {
    (void) env;
    (void) cls;
    if (initialized) {
        initialized = 0;
        jolt_library_shutdown();
    }
}
