# Vendored: dao.space datom engine (from datom.world)

These namespaces are copied **verbatim** from the **datom.world** repository
(`/tmp/dw`, sparse checkout; upstream `https://github.com/sonwh98/datomworld`):

- `dao/datom.cljc` — reserved d5 m-slot ids (`:db/retract 0`, `:db/assert 1`, `:db/derived 2`), `first-user-id 16`, `retracted?`/`asserted?`
- `dao/space/query.cljc` — `relation`, `current`, `history`, `match`, `q`, `rows`, `collect`, `pull`
- `dao/space/query/datomic.cljc` — Datomic-Client call shape `(q query & args)`
- `dao/space/query/execution.cljc` — bounded execution kernel used by the above
- `dao/space/transact.cljc` — `prepare-tx` (entity maps / raw datoms -> canonical d5 `[e a v t m]`, tempids, cardinality-one implicit retractions, unique checks)
- `dao/space/transactor.cljc`, `dao/space/schema.cljc` — streaming transactor + schema wrapper (not used by the embedded adapter but needed by the closure)
- `dao/space/index.cljc` — covered-index publication/read (EAVT/AEVT/AVET/VAET)
- `dao/space/store.cljc`, `dao/space/store/fs.cljc` — durable directory (`content.jing` + `HEAD` + `lock`)
- `dao/space/dql.clj` — CLI Datalog reader (example, not on the hot path)
- `dao/jing.cljc`, `dao/jing/*.cljc`, `dao/jing/content/*`, `dao/jing/coordinate.cljc` — content-addressed byte store (`materialize!`, `get`)
- `dao/data/btree*.cljc`, `dao/data/arrays.cljc` — persistent B-tree
- `dao/host/{bytes,text,float,integer,number,hash}.cljc` — host primitives
- `dao/stream/{base64,observe}.cljc` — stream helpers required by jing/space
  (`dao.stream`, `dao.host.bytes`, `dao.host.text`, `dao.stream.http*` already live in `vendor/dao-stream`)

Why vendored: datom.maps stores all EverShop data as datoms using datom.world's
own `dao.space` engine instead of SQL or a bespoke store. Only the closure
needed by `dao.space.query` + `dao.space.transact` + `dao.space.store` is
included. `dao.posix.file` is a Jolt-only reader branch (`:jolt`) and is not
needed on the JVM.

License: datom.world is GPL-2.0 (with its `LICENSE-EXCEPTION`); files retain
their original headers. `datom-maps` itself is Unlicense. Requires JVM
Clojure >= 1.11, `clojure.data.json` 2.5.0, `http-kit` 2.8.0 and
`io.github.rctcwyvrn/blake3` 1.3 (for `dao.host.hash`) — the `:dao-stream`
alias in `mobile-core/deps.edn` adds them; add `vendor/dao-space` to `:paths`.
