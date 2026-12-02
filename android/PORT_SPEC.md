# Android parity gate

The ARM64 Raylib catalog APK is a compiler/packaging smoke build, not the datom.maps app. Do not hand off another APK as a replacement until it launches and the core flows below work on Android.

Reference: current `serve.py` mobile layout at `/maps/`, checked at 390×844. Use the current source in an isolated dev server; an existing dev listener can be stale. Reference place: Sang Kee Peking Duck House, `place:osm:node1702834404`.

| Screen | Android acceptance |
| --- | --- |
| Explore | Full-screen, interactive OpenStreetMap basemap with attribution, tappable pins, pan, zoom and recenter. Floating text search and scrollable category chips. Bottom navigation: Explore, You, Contribute. |
| Search | Soft keyboard; real typed queries, category filters, no-match state and tappable results. Selecting a result moves to the marker and opens the same sheet as selecting a pin. |
| Place sheet | Web layout order: name, category/address, rating, Rate & review, Share, Photos, Reviews, Details. Show source and verified catalog hours without inventing them. Verify deep link and share for the reference place. |
| Contribute | Read approved entries; submit review/rating/photo to a test server and confirm it is held for moderation. No production test uploads. |
| You | Match profile and wallet UI. Verify Pera connect, QR display/scanning, transaction list and payment review/signing against a test setup, without broadcasting real funds. |

Keep Jolt compiled into the Android APK for domain logic and state. No WebView. Use a thin Android renderer and service adapters. Measure the 90% first-party Clojure gate separately from feature parity. Preserve the old APK as a reference, not the parity baseline. Build verification requires a signed debug APK with a native ARM64 Jolt library; behavior verification separately requires installation, launch, input, and screenshot comparison on an ARM64 emulator or device. Do not infer that a screenshot or SDK build passed from compilation alone.
