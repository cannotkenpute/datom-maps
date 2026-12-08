#include <jni.h>
#include <dlfcn.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include "../../mobile-core/include/datom_mobile.h"

typedef int (*jolt_init_fn)(int, char **);
typedef void *(*jolt_lookup_fn)(const char *);
static void *jolt_handle;
static JavaVM *vm;
static jobject listener;
static jmethodID callback_method;
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static int (*core_init)(const char *, const char *, const char *);
static int (*core_dispatch)(const char *);
static const char *(*core_snapshot)(void);

static void notify_kotlin(const char *kind, const char *value) {
    JNIEnv *env = NULL; int attached = 0;
    if (!vm || (*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) {
        if (!vm || (*vm)->AttachCurrentThread(vm, &env, NULL) != JNI_OK) return;
        attached = 1;
    }
    pthread_mutex_lock(&lock);
    jobject target = listener ? (*env)->NewLocalRef(env, listener) : NULL;
    jmethodID method = callback_method;
    pthread_mutex_unlock(&lock);
    if (target && method) {
        jstring k = (*env)->NewStringUTF(env, kind ? kind : "");
        jstring v = (*env)->NewStringUTF(env, value ? value : "");
        (*env)->CallVoidMethod(env, target, method, k, v);
        (*env)->DeleteLocalRef(env, k); (*env)->DeleteLocalRef(env, v);
        (*env)->DeleteLocalRef(env, target);
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    }
    if (attached) (*vm)->DetachCurrentThread(vm);
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *java_vm, void *reserved) { (void)reserved; vm = java_vm; return JNI_VERSION_1_6; }
JNIEXPORT void JNICALL Java_world_datom_maps_MobileCore_nativeSetListener(JNIEnv *env, jclass cls, jobject obj) {
    (void)cls; pthread_mutex_lock(&lock);
    if (listener) (*env)->DeleteGlobalRef(env, listener);
    listener = obj ? (*env)->NewGlobalRef(env, obj) : NULL;
    jclass c = obj ? (*env)->GetObjectClass(env, obj) : NULL;
    callback_method = c ? (*env)->GetMethodID(env, c, "onCoreCallback", "(Ljava/lang/String;Ljava/lang/String;)V") : NULL;
    if (c) (*env)->DeleteLocalRef(env, c);
    pthread_mutex_unlock(&lock);
}

JNIEXPORT jint JNICALL Java_world_datom_maps_MobileCore_nativeInit(JNIEnv *env, jclass cls, jstring catalog, jstring search, jstring storage, jstring library) {
    (void)cls;
    if (core_init && core_dispatch && core_snapshot) return 0;
    const char *lib = (*env)->GetStringUTFChars(env, library, NULL);
    jolt_handle = dlopen(lib, RTLD_NOW | RTLD_GLOBAL);
    (*env)->ReleaseStringUTFChars(env, library, lib);
    if (!jolt_handle) jolt_handle = dlopen("libdatom_mobile.so", RTLD_NOW | RTLD_GLOBAL);
    if (!jolt_handle) { notify_kotlin("error", dlerror()); return -1; }
    jolt_init_fn init = (jolt_init_fn)dlsym(jolt_handle, "jolt_library_init");
    jolt_lookup_fn lookup = (jolt_lookup_fn)dlsym(jolt_handle, "jolt_lookup");
    if (!init || !lookup || init(0, NULL) != 0) return -2;
    core_init = (int (*)(const char *, const char *, const char *))lookup("datom_mobile_init");
    core_dispatch = (int (*)(const char *))lookup("datom_mobile_dispatch");
    core_snapshot = (const char *(*)(void))lookup("datom_mobile_get_view_model_json");
    if (!core_init || !core_dispatch || !core_snapshot) return -3;
    const char *c = (*env)->GetStringUTFChars(env, catalog, NULL), *s = (*env)->GetStringUTFChars(env, search, NULL), *d = (*env)->GetStringUTFChars(env, storage, NULL);
    int result = core_init(c, s, d);
    (*env)->ReleaseStringUTFChars(env, catalog, c); (*env)->ReleaseStringUTFChars(env, search, s); (*env)->ReleaseStringUTFChars(env, storage, d);
    return result;
}
JNIEXPORT jint JNICALL Java_world_datom_maps_MobileCore_nativeDispatch(JNIEnv *env, jclass cls, jstring event) {
    (void)cls; if (!core_dispatch) return -1;
    const char *e = (*env)->GetStringUTFChars(env, event, NULL); int result = core_dispatch(e); (*env)->ReleaseStringUTFChars(env, event, e); return result;
}
JNIEXPORT jstring JNICALL Java_world_datom_maps_MobileCore_nativeSnapshot(JNIEnv *env, jclass cls) {
    (void)cls; if (!core_snapshot) return (*env)->NewStringUTF(env, "{}");
    const char *json = core_snapshot(); return (*env)->NewStringUTF(env, json ? json : "{}");
}
__attribute__((visibility("default")))
void view_model_updated(const char *json) { notify_kotlin("view-model", json); }
__attribute__((visibility("default")))
void open_url(const char *url) { notify_kotlin("open-url", url); }
__attribute__((visibility("default")))
void share_text(const char *text) { notify_kotlin("share-text", text); }
__attribute__((visibility("default")))
void pick_photo(void) { notify_kotlin("pick-photo", ""); }
__attribute__((visibility("default")))
void request_location(void) { notify_kotlin("request-location", ""); }
__attribute__((visibility("default")))
void datom_mobile_register_handlers(void *init_cb, void *dispatch_cb, void *snapshot_cb) {
    (void)init_cb; (void)dispatch_cb; (void)snapshot_cb;
}
