/* Host-only smoke fixture for the exact iOS ABI; no Apple UI or SDK required. */
#include <assert.h>
#include <stdio.h>
#include <string.h>
static void (*search)(const char *);
static int count;
const char *datom_maps_search_index_path(void) { return "resources/search.edn"; }
void datom_maps_set_search(void (*callback)(const char *)) { search = callback; }
void datom_maps_search_result(const char *identifier) {
    assert(identifier && !strncmp(identifier, "place:", 6));
    count++;
}
void datom_maps_run(void) {
    assert(search);
    search("noodles");
    assert(count > 0);
    printf("Jolt → C → Jolt search returned %d places\n", count);
    int positive_count = count;
    search("zzzz-no-such-place-zzzz");
    assert(count == positive_count);
}
