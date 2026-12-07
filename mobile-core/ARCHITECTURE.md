# datom.maps Mobile Architecture

## Product UI

Both apps present one map-first Explore screen. A safe-area-aware floating search pill and profile button sit above a full-bleed native map (MapKit on iOS; OpenStreetMap on Android). Category pills scroll horizontally without shrinking or widening the viewport. The map shows clustered place markers and has bottom-right zoom and recenter controls. A three-tab bottom bar switches among **Explore**, **You**, and **Contribute**.

Selecting a marker opens a Google Maps-style place sheet anchored to the bottom edge. It supports drag between compact and expanded detents, internal content scrolling, and dismissal by dragging down or tapping the scrim. **You** opens a native wallet/account sheet; **Contribute** opens a native contribution sheet. Both use the same state and policy decisions from the shared core. Layouts honor device safe areas, keyboard insets, and narrow screens; long labels and addresses wrap or scroll inside their component instead of expanding the page.

## Shared core ownership

`mobile-core/` is the sole product-logic implementation, written entirely in Jolt Clojure (`.clj`). It owns application state and persistence-facing state transitions; catalog loading and projection from `places.json`; normalized search using `search.edn`; category filtering; routing for `/maps/<id>` and `/maps/mobile/<id>`; contribution validation and moderation policy; wallet/account policy; and declarative JSON view-model generation. UI actions are input events, never independent policy implementations in the shells. The core emits effects such as opening a URL, sharing text, choosing a photo, and requesting location through the C ABI callbacks.

The view model is the shared rendering contract: one JSON schema describes screen, selected tab, search and filters, map camera/markers/clusters, sheet state/content, and enabled actions. Native renderers translate that model into platform controls and send user actions as JSON events to `datom_mobile_dispatch`. Native-only capabilities (map drawing, location, photo picker, share UI, URL opening, secure platform storage) remain shell effects; their outcomes return as events. The core notifies the shell after a model change using `view_model_updated`, and the shell may synchronously fetch the current snapshot with `datom_mobile_get_view_model_json`.

## Native shells and build boundary

`ios/` and `android/` are thin native shells. Both link the exact same `mobile-core/src` Jolt Clojure sources and consume the same catalog and search resources; neither carries a second catalog, search, routing, contribution, wallet, or screen-state implementation. Each renders the JSON view model, converts gestures/control input to the same event JSON vocabulary, and implements the same platform callback contract in `include/datom_mobile.h`. UI geometry and native accessibility may differ by platform, but product state and decisions do not.

Initialize once with the catalog JSON path, search EDN path, and app-private storage directory. Register the five platform callbacks before initialization, or export their exact C symbols for Jolt symbol resolution. Pass UTF-8 JSON events to dispatch. Callback and snapshot JSON strings are borrowed and valid only until the next core call; copy them before retaining or asynchronously using them. The platform must copy callback string arguments before returning if it needs them later. The functions return zero on success and nonzero on failure; the snapshot returns a core-owned NUL-terminated JSON string, or `NULL` before successful initialization.

The iOS build keeps its existing `jolt build -m ... --target tpb64l --target-pack ...` target-pack flow and exported C symbols. Android builds the same module with `jolt build --library` and exposes these entry points through JNI. JNI is only a transport adapter: it must not change event semantics or view-model contents.
