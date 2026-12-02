/* Exercise the same callback ABI as UIKit, using an offline display catalog. */
#include <assert.h>
#include <stdio.h>
#include <string.h>
#include <stdlib.h>

static void (*navigate)(const char *, const char *, const char *, const char *, const char *);
static int results, pins;
static int saw_overture;
static char selected[256], status[256], share[512];
static const char *id = " Đà/東京+%2F?#😀 ";
static const char *real = "place:overture:336aa7a0-df86-44d8-bd8b-fcd9f92788bb";
const char *datom_maps_search_index_path(void) { return getenv("DATOM_TEST_NO_INDEX") ? NULL : "resources/search.edn"; }
void datom_maps_set_navigation(void (*callback)(const char *, const char *, const char *, const char *, const char *)) { navigate = callback; }
void datom_maps_navigation_output(const char *kind, const char *value) {
    assert(kind && value);
    if (!strcmp(kind, "result")) { assert(!strcmp(value, real)); ++results; }
    if (!strcmp(kind, "pin")) ++pins;
    if (!strcmp(kind, "source-option") && !strcmp(value, "overture")) saw_overture = 1;
    if (!strcmp(kind, "selected")) snprintf(selected, sizeof selected, "%s", value);
    if (!strcmp(kind, "status")) snprintf(status, sizeof status, "%s", value);
    if (!strcmp(kind, "share")) snprintf(share, sizeof share, "%s", value);
}
static void event(const char *type, const char *a, const char *b) {
    results = pins = 0;
    selected[0] = status[0] = share[0] = '\0';
    navigate(type, a, b, "", "");
}
typedef void (*JsonHandler)(const char *, const char *);
static JsonHandler contribution_handler, wallet_handler;
static int contribution_views, wallet_views;
const char *datom_maps_contributions_catalog_path(void) { return "resources/places.json"; }
void datom_maps_set_contributions_handler(JsonHandler f) { contribution_handler = f; }
void datom_maps_set_wallet_handler(JsonHandler f) { wallet_handler = f; }
void datom_maps_contributions_view(const char *json) { assert(json && strstr(json, "phase")); ++contribution_views; }
void datom_maps_wallet_view(const char *json) { assert(json && strstr(json, "phase")); ++wallet_views; }
const char *datom_maps_wallet_checksum(const char *hex) { (void)hex; return NULL; }

void datom_maps_run(void) {
    assert(navigate && contribution_handler && wallet_handler);
    contribution_handler("open", "{}");
    wallet_handler("open", "{}");
    assert(contribution_views == 1 && wallet_views == 1);
    navigate("catalog-place", id, "Food & Drink", "local", "");
    navigate("catalog-place", real, "Health & Wellness", "overture", "open");
    event("start", "https://maps.example.org", "");
    assert(pins == 2 && saw_overture);
    event("edit-query", "  ADRIENNE  ", "");
    event("submit-search", "", "");
    if (getenv("DATOM_TEST_NO_INDEX")) {
        assert(results == 0 && !strcmp(status, "search-unavailable"));
    } else {
        assert(results == 1);
        event("select-result", real, "");
        assert(!strcmp(selected, real));
    }
    event("category-search", "Health & Wellness", "");
    assert(pins == 1 && results == 1 && !selected[0]);
    event("category-search", "Health & Wellness", "");
    assert(pins == 2 && results == 0);
    event("clear", "", "");
    event("filter", "status", "unknown");
    assert(pins == 1);
    event("select-pin", real, "");
    assert(!selected[0]);
    event("select-pin", id, "");
    assert(!strcmp(selected, id));
    event("share", "", "");
    assert(!strcmp(share, "https://maps.example.org/maps/mobile/%20%C4%90%C3%A0%2F%E6%9D%B1%E4%BA%AC%2B%252F%3F%23%F0%9F%98%80%20"));
    event("dismiss-place", "", "");
    assert(!selected[0]);
    event("open-link", "https://attacker.example", "/maps/%FF");
    assert(!selected[0] && !strcmp(status, "invalid-link"));
    event("open-link", "https://maps.example.org", "/maps/%FF");
    assert(!selected[0] && !strcmp(status, "invalid-link"));
    event("open-link", "https://maps.example.org", "/maps/absent");
    assert(!selected[0] && !strcmp(status, "place-not-found"));
    event("open-link", "https://maps.example.org", "/maps/mobile/place%3Aoverture%3A336aa7a0-df86-44d8-bd8b-fcd9f92788bb");
    assert(!strcmp(selected, real) && pins == 2);
    event("open-link", "datom-maps:", "/maps/mobile/%20%C4%90%C3%A0%2F%E6%9D%B1%E4%BA%AC%2B%252F%3F%23%F0%9F%98%80%20");
    assert(!strcmp(selected, id));
    puts("Compiled iOS navigation ABI passed: search, filters, selection, share, and deep links");
}
