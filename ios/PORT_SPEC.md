# Jolt rewrite contract

The existing Python/JS application and iOS built-in bridge are behavioral references. Do not remove features or replace the running web server. A port is complete only after offline catalog/search, navigation/filters/place details/deep links, contributions/moderation, wallet sign-in/profile/account/payment and iPhone installation pass acceptance tests. UIKit/MapKit, device permissions, image codecs, cryptography and wallet transport may use thin platform adapters; feature policies and state belong in Jolt. No real payment, public upload, or moderation action in tests.

## Clojure source gate

Require at least 90% Clojure source (`.clj` and `.cljc`, running in native Jolt) for the first-party codebase. Report both the repository-wide result and the iOS subtree separately; the native IPA must not rely on ClojureScript or a WebView. Use nonblank source lines, including first-party tests, build scripts and platform adapters. Exclude generated output, vendored libraries, documentation, static assets, data and declarative config. Do not count duplicated, unused, or generated Clojure toward the target. Keep legacy code visible in the repository baseline until it is retired from the codebase; do not remove it before parity is verified.

For iOS, keep screen state, view models, navigation, search, contribution and wallet policies in Jolt. UIKit and SwiftUI are allowed as thin platform renderers and service adapters; use OpenStreetMap imagery for the basemap. Passing the ratio is separate from matching the web UI and features and verifying a device build.

| Area | Owner | Paths |
| --- | --- | --- |
| Search and shared place policy | parent | `ios/src/datom/maps/query.clj`, `ios/test-search.clj`, `ios/src/datom/maps/ios.clj` |
| Jolt contribution policy | child | `ios/src/datom/maps/contribution_policy.clj`, `ios/test-contribution-policy.clj` |
| Jolt wallet domain policy | child | `ios/src/datom/maps/wallet_policy.clj`, `ios/test-wallet-policy.clj` |
| Jolt native navigation/state policy | child | `ios/src/datom/maps/navigation.clj`, `ios/test-navigation.clj` |

Run tests with Jolt 0.8.32 from `ios/`. Dedicated tests should verify exact IDs, multilingual data, invalid/unavailable state, and rejected inputs. Use checks against the existing implementation where practical. Report adapters that remain and do not claim a module is integrated until a real caller is tested.
