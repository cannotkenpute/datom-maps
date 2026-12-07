#ifndef DATOM_MOBILE_H
#define DATOM_MOBILE_H

#ifdef __cplusplus
extern "C" {
#endif

/* Platform -> shared Jolt core. Paths are UTF-8; JSON strings are UTF-8. */
int datom_mobile_init(const char *catalog_json_path,
                      const char *search_edn_path,
                      const char *storage_dir);
int datom_mobile_dispatch(const char *event_json);
const char *datom_mobile_get_view_model_json(void);

/* Jolt -> platform callbacks. The platform owns callback arguments. */
void view_model_updated(const char *json);
void open_url(const char *url);
void share_text(const char *text);
void pick_photo(void);
void request_location(void);

#ifdef __cplusplus
}
#endif

#endif /* DATOM_MOBILE_H */
