# Vendored: dao.stream HTTP boundary (from datom.world)

These namespaces are copied verbatim from the **datom.world** repository
(`https://github.com/sonwh98/datomworld`, commit `0c0c96e4a539050e7f5457e92f563f49a54efae9`):

- `dao/host/bytes.cljc` — host byte array primitives (`src/cljc/dao/host/bytes.cljc`)
- `dao/host/text.cljc` — host string primitives (`src/cljc/dao/host/text.cljc`)
- `dao/stream.cljc` — DaoStream media/medium protocols (`src/cljc/dao/stream.cljc`)
- `dao/stream/ringbuffer.cljc` — ringbuffer medium (`src/cljc/dao/stream/ringbuffer.cljc`)
- `dao/stream/http.cljc` — HTTP boundary core (events in, effects out) (`src/cljc/dao/stream/http.cljc`)
- `dao/stream/http/wire.cljc` — HTTP/1.1 wire parser (`src/cljc/dao/stream/http/wire.cljc`)
- `dao/stream/http/jvm.clj` — JVM host edge (http-kit listener) (`src/clj/dao/stream/http/jvm.clj`)

Why vendored: datom.maps runs its HTTP server on the datom.world
`dao.stream.http` boundary instead of a bespoke HTTP library. Only this
closure (~1.8k lines) is needed; the datom.world repo itself is far larger.

License: datom.world is GPL-2.0 (with its `LICENSE-EXCEPTION`); the files
here retain their original headers. `datom-maps` itself is Unlicense.
Requires JVM Clojure (>= 1.11) and `http-kit` 2.8.0 at runtime — the
`:dao-stream` alias in `mobile-core/deps.edn` adds them.

The `dao.stream.http` boundary only runs on the JVM in this repo:
`dao.host.text` uses `java.nio` and `java.text.Normalizer` in its `:clj`
branch, which Jolt does not provide.
