# Design: Peer-first map reads

**Status:** Proposed

## Goal

`datom-maps` should read map data directly from multiple `datom-maps-node` replicas, verify it, and render places as they arrive. The hub can help Maps discover peers, but it should not have to relay the data or answer the query. The first milestone must work with two configured peers and the primary query source offline.

Start with the **Maps JVM service dialing peers directly**, then add browser-to-peer and native-to-peer reads where nodes are reachable. The JVM path removes the primary from the data path, but the browser still talks to the Maps service. Browser-direct mode removes that relay too.

## Phase 1: Serve one place from a replica

- **Reuse the node endpoints.** `datom-maps-node/peer-server.mjs` already serves `/health`, `/manifest`, and `/segment/<hash>`. Start with configured peers and an expected dataset head. Do not add a peer query API yet.
- **Add a peer reader and place projector to Maps.** Start with an exact place ID. Use a fixture-provided mapping from that ID to its required segments until the routing index exists. Fetch the segments from replicas, verify them against their expected content addresses using the dataset's existing verification rules, and fold the `d5` tuples into a place using deterministic dataset ordering. Include a fixture where a place is updated across multiple segments. The existing `placesFromCopy` helper overwrites attributes in file traversal order and is not a canonical projector.
- **Attribute the bytes, not the assignment.** Use `replica_holder` for the scheduler's prediction. Populate `served_by` from successful, verified reads. When several peers contribute to one place, retain provenance per segment rather than crediting one peer for the whole result. Distinguish a cache hit from a live peer fetch.

**Acceptance:** With the primary query source offline, fetch a place using two replicas. Stop one mid-read. Maps retries the missing segment against the other peer, returns the same place as the reference query, and identifies the peer that actually supplied each segment.

## Phase 2: Stream a viewport, not the whole replica

- **Publish a versioned routing index bound to the dataset head.** Map place IDs and geographic cells to the segment hashes needed to reconstruct them. Today's copy manifest maps hashes to storage shards, not places or viewports. Generate the index from the same projection rules and include dependencies on later updates.
- **Read in parallel with bounded concurrency.** Pin each query to one head, deduplicate downloads by hash, and cancel obsolete work when the user pans or zooms. Retry failed segments against peers offering the same hash. Cache verified segments so revisiting a viewport does not redownload them.
- **Stream verified results through `dao.stream.http`.** Add a route such as `/api/datoms/query/stream` that emits NDJSON via `:http/head`, repeated `:http/chunk`, and `:http/end`. `mobile-core/src/datom/maps/mobile/http_dao.clj` currently emits one body chunk and ends; add a streaming response path with backpressure and cancellation on disconnect. Keep the existing JSON route during migration.
- **Make coverage explicit.** Start each stream with its dataset head. Emit places only once their required segments have been applied. End with `complete` or `partial`; include unresolved coverage for partial results. A failed fetch is not evidence of empty geography. Treat a connection closed without a terminal record as incomplete. Start with viewport and exact-ID reads; migrate free-text search once ranking and coverage have a defined contract.

## Phase 3: Let clients read peers directly

Advertise dialable HTTP endpoints separately from DHT addresses and scheduler assignments. The hub can publish the peer directory, but clients must be able to use cached or configured peers when discovery is offline. Start with opted-in peers on the tailnet. Enable browser-direct reads only for intentionally exposed HTTPS peers with an explicit origin policy; never hand public browser clients private peer addresses or replica credentials. Keep the JVM route as an explicitly labeled relay for clients that cannot reach peers.

## End-to-end acceptance

- With the primary offline, a viewport gets useful data from more than one replica.
- Losing one peer does not restart the query; unresolved segments can be retried on another peer.
- Invalid or unverified data never reaches the map, and a query never silently mixes dataset heads.
- Unavailable coverage is reported as partial, not as empty geography.
- Provenance reflects the peers that actually supplied verified data, not nodes assigned to hold the shard.
- In browser-direct mode, network requests for segments go to peers rather than through Maps.

## First pull request

One golden place fixture spanning multiple segments, two local peer servers, one peer-backed exact-ID read in Maps, and one origin-offline integration test. Prove the data path before taking on viewport indexing or a new streaming response contract.
