/* Host-only C adapter: exercise the exact ABI consumed by JNI. */
#include <assert.h>
#include <dlfcn.h>
#include <stdio.h>
#include <string.h>

int main(int argc, char **argv) {
    assert(argc == 4);
    void *lib = dlopen(argv[1], RTLD_NOW | RTLD_LOCAL);
    if (!lib) { fprintf(stderr, "%s\n", dlerror()); return 1; }
    int (*init)(int, char **) = (int (*)(int, char **))dlsym(lib, "jolt_library_init");
    void *(*lookup)(const char *) = (void *(*)(const char *))dlsym(lib, "jolt_lookup");
    void (*shutdown)(void) = (void (*)(void))dlsym(lib, "jolt_library_shutdown");
    assert(init && lookup && shutdown && init(0, NULL) == 0);
    int (*start)(const char *, const char *) = (int (*)(const char *, const char *))lookup("datom_start");
    char *(*event)(const char *, const char *) = (char *(*)(const char *, const char *))lookup("datom_event");
    void (*release)(char *) = (void (*)(char *))lookup("datom_event_free");
    assert(start && event && release);
    char *not_ready = event("start", "{}");
    assert(not_ready && strstr(not_ready, "Core not started"));
    release(not_ready);
    assert(start(argv[2], argv[3]) == 0);
    char *initial = event("start", "{}");
    assert(initial && strlen(initial) > 100000 && strstr(initial, "\"explore\""));
    char *matches = event("search", "{\"query\":\"  SÁNG KEE  \"}");
    assert(matches && strstr(matches, "place:osm:node1702834404"));
    char *unicode = event("search", "{\"query\":\"Xi’an\"}");
    assert(unicode && strstr(unicode, "Xi’an Sizzling Woks"));
    assert(strstr(initial, "\"explore\"") && strstr(matches, "place:osm:node1702834404"));
    release(unicode);
    release(initial);
    release(matches);
    for (int i = 0; i < 128; ++i) {
        char *selection = event("select", "{\"id\":\"place:osm:node1702834404\"}");
        assert(selection && strstr(selection, "\"selected\":{") && strstr(selection, "Sang Kee Peking Duck House"));
        release(selection);
    }
    char *invalid = event("nav", "{}junk");
    assert(invalid && strstr(invalid, "\"error\"") && strstr(invalid, "Sang Kee Peking Duck House"));
    release(invalid);
    shutdown();
    puts("Host Android core ABI: init, catalog, UTF-8, owned responses, exact selection, rejection, shutdown passed");
    return 0;
}
