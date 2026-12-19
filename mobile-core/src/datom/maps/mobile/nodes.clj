(ns datom.maps.mobile.nodes
  "Hub-side node registry for the outbound-only datom.maps network.

  Nodes never expose ports: they dial the hub (`map.datom.world`) outbound,
  send a `hello` with a self-generated node id (and optional public key),
  then keep refreshing presence with heartbeats. The hub keeps a small EDN
  registry (`nodes.edn` in the storage dir) with a TTL, and exposes:

    POST /api/nodes/hello     { node_id, label?, version?, capabilities? }
                              -> { ok, node, hub_head, nodes_online }
    POST /api/nodes/heartbeat { node_id, head?, datoms?, active_N?, active_shards?, ... }
                              -> { ok, node }
    GET  /api/nodes           -> { ok, hub_head, nodes: [ ... ] }
    GET  /api/nodes/:id       -> { ok, node }
    GET  /api/nodes/events    ?since=<unix-s>&node=<id>&limit=<n>
                              -> { ok, count, events: [ ... ] }  (the event history)
    GET  /nodes               -> HTML list page + full history table

  A node id is `n1_` + 10 base32 chars (client generated). The hub is the
  central node here (sol), but the registry is deliberately dumb: it only
  records presence and what the node claims, and it never accepts data on
  this endpoint. Persistence mirrors the accounts store (atomic EDN file).

  History: every state change is appended to `nodes-events.d5.jsonl` in the
  storage dir as datom.world/d5 datoms (append-only, never rewritten) — hello, heartbeat deltas
  (head / datoms / active share changed), online/offline edges, shard
  assignments (`shards`), fallback offers, and fallback-served queries."
  (:require [clojure.string :as str]
            [clojure.edn :as edn]
            [datom.maps.mobile.geo :as geo]
            [clojure.java.io :as io]
            [clojure.data.json :as json]))

(def ^:private online-ttl 60)    ;; seconds since last seen => online
(def ^:private prune-after (* 60 60 24 30)) ;; drop records unseen for 30 days

(defn- now [] (quot (System/currentTimeMillis) 1000))

(defn- state-file [dir] (io/file dir "nodes.edn"))

(defn- empty-store [] {:nodes {}})

;; ---------------------------------------------------------------------------
;; Append-only event history as datom.world/d5 datoms
;; (`nodes-events.d5.jsonl` in the storage dir).
;;
;; A datom is the canonical 5-tuple [entity attribute value tx metadata]
;; (see docs: datom.world/d5). Each event becomes a small group of datoms,
;; appended as ONE JSON line holding that event's datoms:
;;
;;   ["event:e1797694125-0001" "event/type" "hello"      1797694125 {...}]
;;   ["event:e1797694125-0001" "event/ts"   1797694125   1797694125 {...}]
;;   ["event:e1797694125-0001" "event/node" "n1_ABCD..." 1797694125 {...}]
;;   ["event:e1797694125-0001" "hello/label" "laptop-1"  1797694125 {...}]
;;   ...
;;
;; The log is append-only and never rewritten: it is the complete history of
;; what the hub observed, in the same data model as the map itself. Read
;; paths derive event maps from the datoms (`read-events`), and
;; `events-d5-doc` projects a slice as one datom.world/d5 document.
;; A legacy `nodes-events.jsonl` (plain JSON events) is still honoured on
;; read so old logs don't vanish.
;; ---------------------------------------------------------------------------

(def event-meta
  {"protocol" "datom.world/d5"
   "datom/maps" "node-events/v1"})

(defn- events-file [dir] (io/file dir "nodes-events.d5.jsonl"))
(defn- legacy-events-file [dir] (io/file dir "nodes-events.jsonl"))

(defn- sha256-hex ^String [^String s]
  (let [md (java.security.MessageDigest/getInstance "SHA-256")]
    (->> (.digest md (.getBytes s "UTF-8"))
         (map #(format "%02x" %))
         (apply str))))

(defn- event-id [ts n]
  (str "event:e" ts "-" (format "%04d" n)))

(defn- event->datoms
  "Encode one event map as its d5 datoms. Entity `event:e<ts>-<seq>`, tx = ts,
  metadata = event-meta. `:node_id`/`:type`/`:ts` map to `event/*`; every
  other key becomes `<type>/<key>` with the value as-is (vectors/numbers
  kept as JSON values)."
  [ts seq-n event]
  (let [nid (get event :node_id)
        typ (get event :type)
        e (event-id ts seq-n)
        base (cond-> [[e "event/type" (str typ) ts event-meta]
                      [e "event/ts" ts ts event-meta]
                      [e "event/node" (str nid) ts event-meta]]
               (get event :cause) (conj [e "event/cause" (str (get event :cause)) ts event-meta]))
        fields (dissoc event :type :node_id :ts :cause)]
    (into base
          (for [[k v] fields
                :when (some? v)]
            [e (str typ "/" (name k)) v ts event-meta]))))

(defn- datom? [d]
  (and (vector? d) (= 5 (count d))))

(defn- datoms->event
  "Derive the event map (string keys, like the JSON wire shape) from one
  group of datoms (same entity)."
  [datoms]
  (let [attrs (into {} (map (fn [[_ a v]] [a v]) datoms))
        typ (get attrs "event/type")
        nid (get attrs "event/node")
        ts (get attrs "event/ts")
        cause (get attrs "event/cause")
        prefix (str typ "/")
        fields (into {}
                     (keep (fn [[a v]]
                             (when (str/starts-with? a prefix)
                               [(subs a (count prefix)) v])))
                     attrs)]
    (cond-> (assoc fields "type" typ "node_id" nid "ts" ts)
      cause (assoc "cause" cause))))

(defn log-event!
  "Append one event map to the datom event log (a d5 datom group, one JSON
  line). Adds :ts if missing. Never throws (history is observability, not a
  hard dependency of a route). Returns the datoms appended."
  [dir event]
  (try
    (let [d (io/file dir)]
      (.mkdirs d)
      (let [ts (long (or (:ts event) (now)))
            ;; sequence within the log: one per existing line (0 for an empty/absent file)
            n (let [f (events-file dir)]
                (if (.exists f)
                  (count (remove str/blank? (str/split-lines (slurp f :encoding "UTF-8"))))
                  0))
            ds (event->datoms ts (inc n) (assoc event :ts ts))]
        (spit (events-file dir) (str (json/write-str ds) "\n")
              :encoding "UTF-8" :append true)
        ds))
    (catch Exception _ nil)))

(defn read-datoms
  "All datoms in the event log, oldest first (flattened from the JSONL
  batches). Each is a 5-tuple [e a v t m]."
  [dir]
  (let [f (events-file dir)]
    (if (.exists f)
      (try
        (->> (str/split-lines (slurp f :encoding "UTF-8"))
             (remove str/blank?)
             (mapcat (fn [line]
                       (try (let [x (json/read-str line)]
                              (if (and (vector? x) (seq x) (every? datom? x)) x []))
                            (catch Exception _ nil))))
             vec)
        (catch Exception _ []))
      [])))

(defn- read-legacy-events [dir]
  (let [f (legacy-events-file dir)]
    (when (.exists f)
      (try
        (->> (str/split-lines (slurp f :encoding "UTF-8"))
             (remove str/blank?)
             (keep (fn [line] (try (let [m (json/read-str line)]
                                     (when (map? m) m)) (catch Exception _ nil))))
             vec)
        (catch Exception _ [])))))

(defn read-events
  "All recorded events as maps, oldest first — derived from the d5 datoms
  (plus any legacy JSONL events, mapped into the same shape)."
  [dir]
  (let [datoms (read-datoms dir)
        groups (partition-by first datoms)            ;; entity is [0] of a datom
        from-datoms (mapv datoms->event groups)
        legacy (or (read-legacy-events dir) [])]
    (->> (concat from-datoms legacy)
         (sort-by #(long (or (get % "ts") 0)))
         vec)))

(defn- read-events-from
  "Events with :ts >= since, or the last `limit` events when since is nil."
  [dir since limit]
  (let [all (read-events dir)
        filtered (if since (filter #(>= (long (or (get % "ts") 0)) (long since)) all) all)]
    (if limit (vec (take-last limit filtered)) (vec filtered))))

(defn events-d5-doc
  "Project a slice of the event history as one datom.world/d5 document:
  {protocol, version, entity, head, count, datoms} where datoms are the
  canonical 5-tuples. `since` selects ts >= since (nil = all), `limit` the
  newest N events. The head is sha256 over the compact datoms JSON."
  ([dir] (events-d5-doc dir nil nil))
  ([dir since limit]
  (let [all (read-datoms dir)
        ;; keep datom groups in order; each group's entity is (first (first group))
        groups (if (seq all) (partition-by first all) [])
        evs (map (fn [g] (datoms->event g)) groups)
        ;; decide which groups belong to the requested slice
        idx (vec (range (count groups)))
        sel (sequence (keep identity)
                      (map (fn [i]
                             (let [ts (long (or (get (nth evs i) "ts") 0))]
                               (when (or (nil? since) (>= ts (long since))) i)))
                           idx))
        sel (if limit (take-last limit sel) sel)
        ds (vec (mapcat (fn [i] (nth groups i)) sel))
        body (json/write-str ds)
        head (str "sha256-" (sha256-hex body))]
    {"protocol" "datom.world/d5"
     "version" 1
     "entity" "catalog:node-events"
     "head" head
     "count" (count ds)
     "datoms" ds})))

(defn migrate-legacy-events!
  "One-time: convert a legacy `nodes-events.jsonl` (plain JSON events) into
  d5 datom lines appended to `nodes-events.d5.jsonl`, then rename the legacy
  file to `.migrated` (that rename is the idempotency guard). Returns the
  number of events migrated."
  [dir]
  (let [lf (legacy-events-file dir)
        df (events-file dir)]
    (if (not (.exists lf))
      0
      (let [evs (or (read-legacy-events dir) [])
            n0 (if (.exists df)
                 (count (remove str/blank? (str/split-lines (slurp df :encoding "UTF-8"))))
                 0)]
        (doseq [[i ev] (map-indexed vector evs)]
          (let [ts (long (or (get ev "ts") (now)))
                kw (into {} (map (fn [[k v]] [(keyword k) v])) ev)
                ds (event->datoms ts (+ n0 i 1) kw)]
            (spit df (str (json/write-str ds) "\n") :encoding "UTF-8" :append true)))
        (.renameTo lf (io/file dir "nodes-events.jsonl.migrated"))
        (count evs)))))

(defn load-store [dir]
  (let [f (state-file dir)]
    (try
      (if (.exists f)
        (merge (empty-store) (edn/read-string (slurp f :encoding "UTF-8")))
        (empty-store))
      (catch Exception _ (empty-store)))))

(defn persist! [dir state]
  (let [d (io/file dir)]
    (.mkdirs d)
    (let [tmp (io/file d "nodes.edn.tmp")]
      (spit tmp (pr-str state) :encoding "UTF-8")
      (try
        (java.nio.file.Files/move (.toPath tmp) (.toPath (state-file dir))
                                   (into-array java.nio.file.CopyOption
                                               [java.nio.file.StandardCopyOption/REPLACE_EXISTING
                                                java.nio.file.StandardCopyOption/ATOMIC_MOVE]))
        (catch Exception _ (.renameTo tmp (state-file dir))))))
  state)

(defn valid-node-id? [s]
  (boolean (re-matches #"n1_[A-Z2-7]{10}" (str s))))

(defn- prune [store]
  (let [t (now)
        keep (fn [[_ v]] (> (+ (or (:last_seen v) 0) prune-after) t))
        live (into {} (filter keep (:nodes store)))]
    (assoc store :nodes live)))

(defn- uptime-pct
  "Percent of the time since first_seen that the node has been seen online.
  Uses the accumulated online seconds (updated on each heartbeat) plus the
  current live window while online."
  [n t online]
  (let [first-seen (long (or (:first_seen n) 0))
        online-s (long (or (:online_seconds n) 0))
        cur (if online (min online-ttl (max 0 (- (long t) (long (or (:last_seen n) 0))))) 0)
        elapsed (- (long t) first-seen)]
    (when (pos? elapsed)
      (min 100.0 (-> (* 100.0 (/ (double (+ online-s cur)) (double elapsed)))
                     (* 10.0) Math/round (/ 10.0))))))

(defn- node-view [n t]
  (when n
    (let [online (> (+ (or (:last_seen n) 0) online-ttl) t)]
      (-> n
          (assoc :online online)
          (assoc :uptime_pct (or (uptime-pct n t online) 0.0))))))

(defn list-nodes
  "All nodes, online first, then most-recently-seen."
  [store]
  (let [t (now)]
    (->> (:nodes store)
         vals
         (map #(node-view % t))
         (sort-by (juxt (comp not :online) #(- (or (:last_seen %) 0))))
         vec)))

(defn online-count [store]
  (let [t (now)]
    (count (filter #(> (+ (or (:last_seen %) 0) online-ttl) t) (vals (:nodes store))))))

(defn- add-online-seconds
  "Attribute the gap since last_seen (capped at the online TTL) to online_seconds."
  [prev nid t]
  (update prev :online_seconds
          (fn [v]
            (let [last (long (or (:last_seen prev) 0))]
              (+ (long (or v 0)) (max 0 (min online-ttl (- t last))))))))

(defn- country-of
  "Resolve the client IP to an ISO country code. The IP itself is never stored."
  [prev ip]
  (or (:country prev)
      (when ip (geo/country-for-ip ip))))

(defn- clean-country [c]
  (let [s (some-> c str str/trim str/upper-case)]
    (when (and s (re-matches #"[A-Z]{2}" s) (not= s "ZZ")) s)))

(defn- was-online? [prev t]
  (boolean (and prev (> (+ (or (:last_seen prev) 0) online-ttl) t))))

(defn hello!
  "Register or refresh a node. Creates the record on first sight.
  `country` is a 2-letter code the node reports about itself (it never sends
  its IP); a server-side IP lookup wins when it is available.
  `dir` (optional) is where the event history is appended."
  ([store node-id label version caps ip country] (hello! store nil node-id label version caps ip country))
  ([store dir node-id label version caps ip country] (hello! store dir node-id label version caps ip country nil))
  ([store dir node-id label version caps ip country storage-mb]
   (let [was-known? (some? (get-in @store [:nodes node-id]))]
     (locking store
       (swap! store (fn [s]
                      (let [s (prune s)
                            t (now)
                            prev (get-in s [:nodes node-id])
                            prev (if prev (add-online-seconds prev node-id t) prev)
                            rec (merge prev
                                       {:node_id node-id
                                        :country (or (country-of prev ip) (clean-country country))
                                        :label (let [s (str label)] (when (seq s) (subs s 0 (min 80 (count s)))))
                                        :version (let [s (str version)] (when (seq s) (subs s 0 (min 40 (count s)))))
                                        :capabilities (vec (take 20 (map str (or caps []))))
                                        :first_seen (or (:first_seen prev) t)
                                        :last_seen t}
                                       (when (number? storage-mb) {:storage_mb (max 0 (long storage-mb))}))]
                        (assoc-in s [:nodes node-id] rec)))))
     (let [rec (get-in @store [:nodes node-id])]
       (when dir
         (log-event! dir {:type "hello"
                          :node_id node-id
                          :label (:label rec) :version (:version rec)
                          :country (:country rec)
                          :capabilities (:capabilities rec)
                          :first (not was-known?)
                          :online true}))
       rec))))

(defn heartbeat!
  "Record a heartbeat. `dir` (optional) is where the event history is appended.
  Logs a `heartbeat` event only when a tracked field actually changed, an
  `online` edge when a previously-offline node returns, and an `offline` edge
  when the TTL lapses."
  ([store node-id head datoms ip active] (heartbeat! store nil node-id head datoms ip active))
  ([store dir node-id head datoms ip active]
   (let [t (now)
         prev0 (get-in @store [:nodes node-id])
         was-online (was-online? prev0 t)]
     (locking store
      (swap! store (fn [s]
                     (let [t (now)
                           prev (get-in s [:nodes node-id])]
                       (if-not prev
                         s
                         (let [prev (add-online-seconds prev node-id t)
                               active (when (map? active) active)]
                           (assoc-in s [:nodes node-id]
                                     (cond-> (assoc prev :last_seen t)
                                       (:offline_logged prev) (dissoc :offline_logged)
                                       head (assoc :head (str head))
                                       (number? datoms) (assoc :datoms (long datoms))
                                       (and ip (not (:country prev))) (assoc :country (geo/country-for-ip ip))
                                       (number? (get active "active_N")) (assoc :active_N (long (get active "active_N")))
                                       (contains? active "active_shards") (assoc :active_shards (vec (get active "active_shards")))
                                       (number? (get active "active_datoms")) (assoc :active_datoms (long (get active "active_datoms")))
                                       (number? (get active "active_bytes")) (assoc :active_bytes (long (get active "active_bytes")))
                                       (number? (get active "inactive_bytes")) (assoc :inactive_bytes (long (get active "inactive_bytes")))
                                       ;; dao.jing.dht identity/status reported by the node
                                       (and (string? (get active "dht_node_id")) (not (str/blank? (str (get active "dht_node_id"))))) (assoc :dht_node_id (str (get active "dht_node_id")))
                                       (number? (get active "dht_announced")) (assoc :dht_announced (long (get active "dht_announced")))
                                       (number? (get active "dht_peers")) (assoc :dht_peers (long (get active "dht_peers")))
                                       (contains? active "dht_refusal") (assoc :dht_refusal (get active "dht_refusal"))
                                       (number? (get active "storage_mb")) (assoc :storage_mb (max 0 (long (get active "storage_mb"))))
                                       ;; the node's own DHT address + its peer list (host:port)
                                       (and (string? (get active "dht_addr")) (not (str/blank? (str (get active "dht_addr"))))) (assoc :dht_addr (let [s (str/trim (str (get active "dht_addr")))] (subs s 0 (min 80 (count s)))))
                                       (sequential? (get active "dht_peers_list")) (assoc :dht_peers_list (vec (take 32 (map str (get active "dht_peers_list"))))))))))))
    (let [rec (get-in @store [:nodes node-id])]
      (when (and dir (some? prev0) rec)
        (let [changed (cond-> {}
                        (and head (not= (str head) (str (:head prev0)))) (assoc :head (str head))
                        (and (number? datoms) (not= (long datoms) (long (or (:datoms prev0) -1)))) (assoc :datoms (long datoms))
                        (and (number? (get (or active {}) "active_N")) (not= (long (get active "active_N")) (long (or (:active_N prev0) -1)))) (assoc :active_N (long (get active "active_N")))
                        (and (contains? (or active {}) "active_shards") (not= (vec (get active "active_shards")) (vec (or (:active_shards prev0) [])))) (assoc :active_shards (vec (get active "active_shards")))
                        (and (number? (get (or active {}) "active_datoms")) (not= (long (get active "active_datoms")) (long (or (:active_datoms prev0) -1)))) (assoc :active_datoms (long (get active "active_datoms")))
                        (and (number? (get (or active {}) "active_bytes")) (not= (long (get active "active_bytes")) (long (or (:active_bytes prev0) -1)))) (assoc :active_bytes (long (get active "active_bytes")))
                        (and (number? (get (or active {}) "inactive_bytes")) (not= (long (get active "inactive_bytes")) (long (or (:inactive_bytes prev0) -1)))) (assoc :inactive_bytes (long (get active "inactive_bytes")))
                        (and (string? (get (or active {}) "dht_node_id")) (not= (str (get active "dht_node_id")) (str (:dht_node_id prev0)))) (assoc :dht_node_id (str (get active "dht_node_id")))
                        (and (number? (get (or active {}) "dht_announced")) (not= (long (get active "dht_announced")) (long (or (:dht_announced prev0) -1)))) (assoc :dht_announced (long (get active "dht_announced")))
                        (and (number? (get (or active {}) "dht_peers")) (not= (long (get active "dht_peers")) (long (or (:dht_peers prev0) -1)))) (assoc :dht_peers (long (get active "dht_peers")))
                        (and (number? (get (or active {}) "storage_mb")) (not= (long (get active "storage_mb")) (long (or (:storage_mb prev0) -1)))) (assoc :storage_mb (max 0 (long (get active "storage_mb"))))
                        (and ip (not (:country prev0)) (:country rec)) (assoc :country (:country rec)))]
          ;; A heartbeat from a node that had lapsed past the TTL: online edge.
          (when (and (not was-online) (some? prev0))
            (log-event! dir {:type "online" :node_id node-id}))
          (when (seq changed)
            (log-event! dir (assoc changed :type "heartbeat" :node_id node-id)))))
      (get-in @store [:nodes node-id]))))))

(defn online-edges!
  "Scan for nodes that lapsed past their TTL and append one `offline` event
  per lapse (`:offline_logged` on the record makes it idempotent). `store` may
  be the store atom (preferred — the flag is written back) or a plain store
  map (nothing written back, the scan still logs each lapse). Called from the
  /nodes page and /api/nodes routes so the history sees every lapse even when
  no heartbeat ever arrives again. Returns the number of offline nodes."
  [store dir]
  (let [t (now)
        scan (fn [s]
               (reduce (fn [s [nid n]]
                         (let [online? (> (+ (or (:last_seen n) 0) online-ttl) t)
                               was-logged? (true? (:offline_logged n))]
                           (cond
                             (and (not online?) (not was-logged?))
                             (do (log-event! dir {:type "offline" :node_id nid
                                                  :cause "ttl" :last_seen (:last_seen n)})
                                 (assoc-in s [:nodes nid :offline_logged] true))
                             (and online? was-logged?)
                             (assoc-in s [:nodes nid :offline_logged] false)
                             :else s)))
                       s (get s :nodes {})))]
    (let [s (if (instance? clojure.lang.IAtom store)
              (locking store (swap! store scan))
              (scan store))]
      (count (filter #(get % :offline_logged) (vals (:nodes s)))))))

(defn get-node [store node-id]
  (node-view (get-in @store [:nodes node-id]) (now)))

(defn- json-resp [status obj]
  {:status status
   :headers {"Content-Type" "application/json; charset=utf-8"
             "Cache-Control" "no-store"
             "Access-Control-Allow-Origin" "*"}
   :body (json/write-str obj)})

(defn- body-json [body]
  (cond
    (nil? body) {}
    (string? body) (try (json/read-str body) (catch Exception _ {}))
    (bytes? body) (try (json/read-str (String. ^bytes body "UTF-8")) (catch Exception _ {}))
    (map? body) body
    :else {}))

;; ---------------------------------------------------------------------------
;; routes: (method target body) -> response or nil
;; The handler already creates the store atom + dir and passes them in.

;; ---------------------------------------------------------------------------
;; Active-shard scheduler (replication): the more nodes online, the smaller each
;; node's active share; when nodes go down the remaining ones take over.

(def ^:private shard-count
  (delay (let [v (System/getenv "DATOM_SHARDS")] (or (some-> v parse-long) 16))))

(defn- qparams
  "Parse the query string of a target into a {name value} map (URL-decoded)."
  [target]
  (let [qs (second (.split (or target "/") "\\?" 2))]
    (if (or (nil? qs) (empty? qs))
      {}
      (into {}
            (keep (fn [kv]
                    (let [[k v] (.split kv "=" 2)]
                      (when (seq k)
                        [(java.net.URLDecoder/decode (str k) "UTF-8")
                         (if v (java.net.URLDecoder/decode (str v) "UTF-8") "")]))))
            (.split qs "&")))))

(defn- online-ids [store t]
  (->> (:nodes @store)
       (filter (fn [[_ n]] (> (+ (or (:last_seen n) 0) online-ttl) t)))
       (map first)
       sort))

(def ^:private storage-weight-max 8)

(defn- storage-weight
  "A node's storage weight from its declared `storage_mb` cap: how many copies of
  the round-robin ring it fills. Unset/0 (unlimited) counts as 1 — the plain
  round-robin share. A big declared cap earns up to `storage-weight-max` slots,
  so a node that offers more disk holds a bigger share of the active shards."
  [n]
  (let [mb (long (or (:storage_mb n) 0))]
    (if (pos? mb)
      (min storage-weight-max (max 1 (long (Math/ceil (/ (double mb) 1024.0)))))
      1)))

(defn assign-shards
  "Round-robin assignment of N shards over the online node ids. Every shard has
  exactly one holder while nodes <= N; with more nodes, shards still get one
  holder each and extra nodes stay idle (they will take over on a failure).

  With `weights` ({node-id w}, w >= 1) the ring repeats each id w times, so a
  node with weight 2 holds about twice the shards. Equal weights (or no
  weights) is exactly the plain round-robin: shard s -> ids[s mod k]."
  ([ids N] (assign-shards ids N nil))
  ([ids N weights]
   (let [ids (vec (sort ids))
         k (count ids)]
     (if (zero? k)
       {}
       (let [ring (vec (mapcat (fn [id]
                                  (let [w (max 1 (long (or (get weights id) 1)))]
                                    (repeat w id)))
                                ids))
             r (count ring)]
         (into {}
               (map (fn [s] [s [(nth ring (mod s r))]]) (range N))))))))

(defn- weights-of
  "Storage weights for the online ids from the node records."
  [store ids]
  (into {} (map (fn [id] [id (storage-weight (get-in @store [:nodes id]))]) ids)))

(defn shard-of
  "Shard id of a segment hash: int(sha256(hash)[0:4] big-endian) % N.
  Same function as replica.mjs `shardOf`, so nodes and hub agree.
  Accepts a hash with or without the `blake3-` prefix."
  [seg-hash N]
  (let [h (str seg-hash)
        body (if (str/starts-with? h "blake3-") (subs h 7) h)
        n (max 1 (long N))
        md (java.security.MessageDigest/getInstance "SHA-256")
        d (.digest md (.getBytes body "UTF-8"))
        v (bit-and 0xffffffff
                   (reduce (fn [acc i] (bit-or (bit-shift-left acc 8) (bit-and (aget d i) 0xff)))
                           0 (range 4)))]
    (mod v n)))

(defn holders-by-shard
  "Current shard -> [node-id ...] plan over the online nodes (nil when none)."
  [store]
  (let [t (now)
        ids (online-ids store t)
        N @shard-count]
    (when (seq ids)
      (assign-shards ids N (weights-of store ids)))))

(defn shard-holder-labels
  "Current shard -> [{:node_id .. :label ..}] for the online plan."
  [store]
  (let [t (now)
        ids (online-ids store t)
        N @shard-count
        plan (assign-shards ids N (weights-of store ids))]
    (into {}
          (map (fn [[s nids]]
                 [s (mapv (fn [nid]
                            (let [n (get-in @store [:nodes nid])]
                              {:node_id nid :label (or (:label n) nid)}))
                          nids)])
               plan))))

(defn attribute-place
  "Decorate one place map with `served_by`: the node currently holding the
  shard of the segment its datom lives in (dynamic — follows the shard plan).
  `labels` is shard -> [{:node_id :label}]. Returns the place unchanged when
  it has no segment/shard or no holder is online."
  [labels place]
  (let [seg (or (get place "segment") (get place :segment))
        N @shard-count]
    (if-let [holders (when (and seg (seq seg)) (get labels (shard-of seg N)))]
      (let [h (first holders)]
        (assoc place "served_by"
               {"node_id" (:node_id h) "label" (:label h)
                "shard" (shard-of seg N) "n" N
                "segment" seg}))
      (if seg
        (assoc place "served_by" {"shard" (shard-of seg N) "n" N "segment" seg "node_id" nil "label" nil})
        place))))

(defn attribute-places
  "Decorate a /api/datoms/query response body (JSON string) with the serving
  node per place. Returns the re-serialized JSON string."
  [store body]
  (try
    (let [doc (json/read-str (str body))
          labels (shard-holder-labels store)
          places (get doc "places")]
      (if (sequential? places)
        (json/write-str
         (assoc doc "places" (mapv #(attribute-place labels %) places)
                "shard_N" @shard-count))
        body))
    (catch Exception _ body)))

(defn active-plan
  "Desired active shards for `nid` given the current online set.
  When `dir` is given, logs a `shards` event whenever the plan for `nid`
  differs from the last one recorded for it (so the history shows every
  shard assignment / handoff)."
  ([store nid N t] (active-plan store nil nid N t))
  ([store dir nid N t]
  (let [ids (online-ids store t)
        holders (assign-shards ids N (weights-of store ids))
        mine (->> holders (filter (fn [[_ hs]] (some #(= % nid) hs))) (map key) sort vec)
        plan {:N N
              :node_id nid
              :shards mine
              :holders (into {} (map (fn [[s hs]] [(str s) hs]) holders))
              :online ids
              :min_holders 1}]
    (when dir
      (let [prev (get-in @store [:nodes nid])
            prev-shards (vec (sort (or (:active_shards prev) [])))
            prev-N (:active_N prev)]
        (when (or (not= prev-shards mine) (not= prev-N N))
          (log-event! dir {:type "shards" :node_id nid
                           :active_N N :active_shards mine
                           :previous_active_N prev-N :previous_shards prev-shards
                           :online (vec ids)}))))
    plan)))

(defn routes [store dir hub-head method target body ip]
  (let [path (first (.split (or target "/") "\\?"))]
    (cond
      (and (= method :post) (= path "/api/nodes/hello"))
      (let [b (body-json body)
            nid (str/trim (str (or (get b "node_id") "")))]
        (if-not (valid-node-id? nid)
          (json-resp 400 {:ok false :error "node_id must look like n1_XXXXXXXXXX (10 base32 chars)"})
          (let [smb (let [v (get b "storage_mb")] (when (number? v) (max 0 (long v))))
                rec (hello! store dir nid (get b "label") (get b "version") (get b "capabilities") ip (get b "country") smb)]
            (persist! dir @store)
            (json-resp 200 {:ok true
                            :node (node-view rec (now))
                            :hub_head hub-head
                            :nodes_online (online-count @store)}))))

      (and (= method :post) (= path "/api/nodes/heartbeat"))
      (let [b (body-json body)
            nid (str/trim (str (or (get b "node_id") "")))]
        (if-not (valid-node-id? nid)
          (json-resp 400 {:ok false :error "invalid node_id"})
          (let [rec (heartbeat! store dir nid (get b "head") (get b "datoms") ip b)]
            (persist! dir @store)
            (when rec (online-edges! store dir))
            (if rec
              (json-resp 200 {:ok true :node (node-view rec (now))})
              (json-resp 404 {:ok false :error "unknown node — send hello first"})))))

      (and (= method :get) (= path "/api/nodes/active"))
      (let [q (qparams target)
            nid (str/trim (str (or (get q "node_id") "")))
            n (or (some-> (get q "N") parse-long) @shard-count)]
        (if-not (valid-node-id? nid)
          (json-resp 400 {:ok false :error "node_id required"})
          (json-resp 200 (merge {:ok true} (active-plan store dir nid n (now))))))

      (and (= method :get) (= path "/api/nodes/events"))
      (let [q (qparams target)
            since (some-> (get q "since") parse-long)
            node (some-> (get q "node") str/trim)
            limit (or (some-> (get q "limit") parse-long) 500)
            doc (events-d5-doc dir since limit)
            ds0 (get doc "datoms")
            ; when a node filter is given, keep only that node's datom groups
            ds (if (seq node)
                 (vec (mapcat (fn [g] (when (= node (get (datoms->event g) "node_id")) g))
                              (if (seq ds0) (partition-by first ds0) [])))
                 ds0)
            evs (cond->> (read-events-from dir since limit)
                  (seq node) (filter #(= node (get % "node_id"))))]
        (json-resp 200 (assoc doc "ok" true "datoms" ds "count" (count ds)
                              "events" (vec evs))))

      (and (= method :get) (= path "/api/nodes"))
      (do (online-edges! store dir)
          (json-resp 200 {:ok true
                          :hub_head hub-head
                          :nodes_online (online-count @store)
                          :nodes (list-nodes @store)}))

      (and (= method :get) (str/starts-with? path "/api/nodes/"))
      (let [nid (subs path (count "/api/nodes/"))
            rec (get-node store nid)]
        (if rec
          (json-resp 200 {:ok true :node rec})
          (json-resp 404 {:ok false :error "unknown node"})))

      :else nil)))

;; ---------------------------------------------------------------------------
;; /nodes HTML page

(defn- esc [s]
  (-> (str (or s ""))
      (str/replace "&" "&amp;")
      (str/replace "<" "&lt;")
      (str/replace ">" "&gt;")))

(defn- ago [ts t]
  (let [d (- t (or ts 0))]
    (cond
      (<= d 5) "just now"
      (< d 60) (str d "s ago")
      (< d 3600) (str (quot d 60) "m ago")
      (< d 86400) (str (quot d 3600) "h ago")
      :else (str (quot d 86400) "d ago"))))

;; ---------------------------------------------------------------------------
;; Cached /nodes snapshot: written on every successful render; served as a
;; fallback when rendering fails or the hub is briefly unavailable (nginx
;; error_page → /nodes/cached), so the page never shows a 502.

(def ^:private cache-dir
  (delay (or (System/getenv "DATOM_STORAGE_DIR") "/tmp/datom-mobile-dao-stream")))

(defn- cache-file [] (io/file @cache-dir "nodes-cache.html"))

(defn write-cached-page!
  "Persist the rendered /nodes HTML atomically (tmp + rename)."
  [html]
  (when (seq html)
    (let [f (cache-file)
          tmp (io/file @cache-dir "nodes-cache.html.tmp")]
      (io/make-parents f)
      (spit tmp html :encoding "UTF-8")
      (java.nio.file.Files/move (.toPath tmp) (.toPath f)
                                (into-array java.nio.file.CopyOption
                                            [java.nio.file.StandardCopyOption/REPLACE_EXISTING
                                             java.nio.file.StandardCopyOption/ATOMIC_MOVE]))
      true)))

(defn read-cached-page
  "The last rendered /nodes HTML, or nil if none yet."
  []
  (let [f (cache-file)]
    (when (and (.exists f) (.isFile f))
      (try (slurp f :encoding "UTF-8") (catch Exception _ nil)))))

(defn- fmt-event-detail
  "A compact human rendering of one history event's type-specific fields."
  [e]
  (let [typ (get e "type")
        shards (get e "active_shards")
        parts (keep identity
                     [(when (get e "label") (str "label=" (get e "label")))
                      (when (get e "version") (str "v" (get e "version")))
                      (when (get e "country") (str "country=" (get e "country")))
                      (when (get e "head") (str "head=" (subs (str (get e "head")) 0 (min 14 (count (str (get e "head"))))) "…"))
                      (when (and (get e "datoms") (not= typ "hello")) (str "datoms=" (get e "datoms")))
                      (when (and (sequential? shards) (seq shards))
                        (str "shards=" (clojure.string/join "," shards) " (" (count shards) "/" (or (get e "active_N") "?") ")"))
                      (when (sequential? shards) (when (empty? shards) "shards=none"))
                      (when (get e "active_datoms") (str "active_datoms=" (get e "active_datoms")))
                      (when (get e "active_bytes") (str "active=" (format "%.1fMB" (/ (double (get e "active_bytes")) 1e6))))
                      (when (get e "inactive_bytes") (str "inactive=" (format "%.1fMB" (/ (double (get e "inactive_bytes")) 1e6))))
                      (when (get e "dht_node_id") (str "dht=" (subs (str (get e "dht_node_id")) 0 (min 10 (count (str (get e "dht_node_id"))))) "…"))
                      (when (get e "dht_announced") (str "dht_announced=" (get e "dht_announced")))
                      (when (get e "dht_peers") (str "dht_peers=" (get e "dht_peers")))
                      (when (= typ "shards")
                        (str "shards " (count (or (get e "previous_shards") [])) "->" (count shards)
                             "/" (or (get e "active_N") "?") ": " (str/join "," shards)))
                      (when (get e "place_count") (str "places=" (get e "place_count")))
                      (when (get e "accepted") (str "accepted=" (get e "accepted")))
                      (when (get e "cause") (str "cause=" (get e "cause")))
                      (when (get e "query") (str "q=\"" (get e "query") "\""))
                      (when (get e "limit") (str "limit=" (get e "limit")))
                      (when (get e "first") "first-seen")
                      (when (= typ "offline") (str "last_seen=" (ago (get e "last_seen") (now))))])]
    (str/join " " parts)))

(defn- event-badge-class [typ]
  (case typ
    "hello" "ev-hello"
    "heartbeat" "ev-heartbeat"
    "online" "ev-online"
    "offline" "ev-offline"
    "fallback-served" "ev-fallback"
    "fallback-offer" "ev-offer"
    "shards" "ev-shards"
    "ev-other"))

(defn- history-rows
  "The History table rows, newest first. `events` are json maps."
  [events t]
  (if (seq events)
    (str/join "\n"
              (for [e (reverse events)]
                (str "<tr>"
                     "<td class=\"ts\">" (esc (let [ts (long (or (get e "ts") 0))]
                                                (str (java.time.Instant/ofEpochSecond ts))) ) "</td>"
                     "<td><span class=\"ev " (event-badge-class (get e "type")) "\">" (esc (get e "type")) "</span></td>"
                     "<td><code>" (esc (or (get e "node_id") "—")) "</code></td>"
                     "<td class=\"detail\">" (esc (fmt-event-detail e)) "</td>"
                     "</tr>")))
    "<tr><td colspan=\"4\" class=\"empty\">No events recorded yet.</td></tr>"))

(defn nodes-page
  "Render the `/nodes` list from the current store, plus the complete event
  history from `nodes-events.d5.jsonl` (d5 datoms) when `dir` is given (shard storage,
  online/offline edges, fallback offers and fallback-served queries).
  The caller records offline edges (`online-edges!`) before rendering.
  When `log-node` (a node id) is given, that node's event log is shown at the
  top (newest first); the per-row ☰ button links to `/nodes?log=<id>`."
  ([store] (nodes-page store nil nil))
  ([store dir] (nodes-page store dir nil))
  ([store dir log-node]
  (let [t (now)
        nodes (list-nodes store)
        online (online-count store)
        events (if dir (or (read-events dir) []) [])
        node-events (if (and dir log-node)
                      (filterv #(= log-node (get % "node_id")) events)
                      [])
        rows (if (seq nodes)
               (str/join "\n"
                         (for [n nodes]
                           (str "<tr>"
                                "<td class=\"logcell\"><a class=\"logbtn\" href=\"/nodes?log=" (esc (:node_id n)) "\" title=\"event log for " (esc (:node_id n)) "\" aria-label=\"log\">"
                                "<span></span><span></span><span></span></a></td>"
                                "<td><span class=\"dot " (if (:online n) "on" "off") "\"></span><code>"
                                (esc (:node_id n)) "</code></td>"
                                "<td>" (esc (or (:label n) "—")) "</td>"
                                "<td>" (esc (or (:country n) "—")) "</td>"
                                "<td><code>" (esc (or (:version n) "—")) "</code></td>"
                                "<td>" (if (:online n) "<span class=\"pill on\">online</span>" "<span class=\"pill off\">offline</span>") "</td>"
                                "<td>" (let [u (or (:uptime_pct n) 0.0)] (str (format "%.1f" (double u)) "%")) "</td>"
                                "<td>" (let [sh (:active_shards n)]
                                         (if (seq sh)
                                           (let [srt (sort sh)
                                                 shown (str/join "," (take 8 srt))]
                                             (str "<span class=\"muted\">" (count sh) "/" (or (:active_N n) 16) " shards</span> <code title=\""
                                                  (esc (str/join "," srt)) "\">" (esc shown)
                                                  (when (> (count srt) 8) "…") "</code>"))
                                           (if (:active_N n) (str "<span class=\"muted\">0/" (:active_N n) " shards</span>") "—"))) "</td>"
                                "<td>" (if-let [a (:active_datoms n)]
                                         (str (long a))
                                         "—") "</td>"
                                "<td>" (if-let [ib (:inactive_bytes n)] (str (format "%.1f MB" (/ (double ib) 1e6))) "—") "</td>"
                                "<td>" (let [cap (long (or (:storage_mb n) 0))
                                             used (+ (long (or (:active_bytes n) 0)) (long (or (:inactive_bytes n) 0)))
                                             w (if (pos? cap) (min 8 (max 1 (long (Math/ceil (/ (double cap) 1024.0))))) 1)]
                                         (str (if (pos? cap) (str (format "%.1f GB" (/ (double cap) 1024.0))) "<span class=\"muted\">unlimited</span>")
                                              " <span class=\"muted\">· w" (int w) " · " (format "%.1f MB" (/ (double used) 1e6)) "</span>")) "</td>"
                                "<td>" (if-let [d (:dht_node_id n)]
                                         (str "<code title=\"" (esc (str d)) "\">" (esc (subs (str d) 0 (min 10 (count (str d))))) "…</code> <span class=\"muted\">" (or (:dht_announced n) 0) " ann.</span>")
                                         "—") "</td>"
                                "<td><code>" (esc (if (:head n) (subs (str (:head n)) 0 (min 14 (count (str (:head n))))) "—")) "…</code></td>"
                                "<td>" (or (:datoms n) "—") "</td>"
                                "<td>" (ago (:last_seen n) t) "</td>"
                                "<td>" (ago (:first_seen n) t) "</td>"
                                "</tr>")))
               (str "<tr><td colspan=\"16\" class=\"empty\">No nodes yet. Boot a node and it will register here.</td></tr>"))]
    (str "<!doctype html>\n<html lang=\"en\"><head><meta charset=\"utf-8\">"
         "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
         "<title>datom.maps — Nodes</title>"
         "<meta http-equiv=\"refresh\" content=\"10\">"
         "<style>"
         ":root{--bg:#f3f5f7;--panel:#fff;--ink:#151a20;--muted:#5f6b78;--line:#e2e7ec;--accent:#0a5cd1;--accent-soft:#e7f0fd;--accent-ink:#0a4cab;--ok:#1a7f37;--ok-soft:#e8f5ec;--mono:ui-monospace,SFMono-Regular,Menlo,Consolas,monospace}"
         "*{box-sizing:border-box}html,body{margin:0;background:var(--bg);color:var(--ink);font:14px/1.55 system-ui,-apple-system,\"Segoe UI\",Roboto,Inter,Arial,sans-serif}"
         "a{color:var(--accent);text-decoration:none}a:hover{text-decoration:underline}"
         ".wrap{max-width:1000px;margin:0 auto;padding:22px 20px 70px}"
         ".top{display:flex;align-items:center;gap:10px;padding:6px 0 14px;font-weight:700;font-size:15.5px}"
         ".mark{width:26px;height:26px;border-radius:7px;background:var(--accent);color:#fff;display:grid;place-items:center;font-weight:800}"
         ".top .grow{flex:1}.top a{font:600 12.5px var(--mono);color:var(--muted)}"
         "h1{font-size:26px;font-weight:800;letter-spacing:-.4px;margin:6px 0 4px}"
         "h2{font-size:17px;font-weight:700;margin:28px 0 8px}"
         ".lede{color:var(--muted);font-size:14.5px;margin:0 0 16px;max-width:680px}"
         ".sum{display:flex;gap:8px;margin:0 0 14px;flex-wrap:wrap}"
         ".pill{display:inline-flex;align-items:center;gap:6px;border-radius:999px;padding:3px 11px;font:600 12px var(--mono)}"
         ".pill.on{background:var(--ok-soft);color:var(--ok)}.pill.off{background:#eef1f4;color:var(--muted)}"
         ".card{background:var(--panel);border:1px solid var(--line);border-radius:10px;overflow:hidden}"
         ".card.scroll{overflow-x:auto}"
         "table{border-collapse:collapse;width:100%;font-size:13px}"
         "th,td{text-align:left;padding:9px 12px;border-bottom:1px solid var(--line);vertical-align:middle}"
         "th{background:#f7f9fb;font:600 11px var(--mono);letter-spacing:.04em;text-transform:uppercase;color:var(--muted)}"
         "tr:last-child td{border-bottom:0}"
         "code{font:12.5px var(--mono);background:#eef1f4;border:1px solid var(--line);border-radius:5px;padding:1px 5px}"
         ".muted{color:var(--muted)}"
         ".dot{display:inline-block;width:8px;height:8px;border-radius:50%;margin-right:7px}"
         ".dot.on{background:var(--ok)}.dot.off{background:#c3ccd5}"
         ".empty{text-align:center;color:var(--muted);padding:22px}"
         ".foot{margin-top:26px;color:var(--muted);font-size:12.5px}"
         "#history td.ts{font:11.5px var(--mono);color:var(--muted);white-space:nowrap}"
         "#history td.detail{color:var(--ink);font-size:12.5px}"
         ".ev{display:inline-block;border-radius:5px;padding:1px 7px;font:600 11px var(--mono)}"
         ".ev-hello{background:#e7f0fd;color:#0a4cab}.ev-heartbeat{background:#eef1f4;color:#44505c}"
         ".ev-online{background:#e8f5ec;color:#1a7f37}.ev-offline{background:#fcecea;color:#c5221f}"
         ".ev-fallback{background:#fdf1d6;color:#8a5a00}.ev-offer{background:#efe9fb;color:#5b3a9a}"
         ".ev-shards{background:#e6f4f1;color:#0b6b5c}"
         ".logcell{width:1%;white-space:nowrap;padding-right:0}"
         ".logbtn{display:inline-flex;flex-direction:column;justify-content:center;gap:3px;width:26px;height:26px;padding:0 6px;border:1px solid var(--line);border-radius:6px;background:#fff;vertical-align:middle}"
         ".logbtn:hover{border-color:var(--accent);background:var(--accent-soft)}"
         ".logbtn span{display:block;height:2px;background:var(--muted);border-radius:1px}"
         ".logbtn:hover span{background:var(--accent)}"
         ".closelog{font:600 12px var(--mono);margin-left:10px}"
         ".nodlog td.ts{font:11.5px var(--mono);color:var(--muted);white-space:nowrap}"
         ".nodlog td.detail{color:var(--ink);font-size:12.5px}"
         "</style></head><body><div class=\"wrap\">"
         "<div class=\"top\"><span class=\"mark\">d</span>datom.maps<div class=\"grow\"></div>"
         "<a href=\"/\">map</a><a href=\"/docs\">docs</a><a href=\"/account\">account</a></div>"
         "<h1>Nodes</h1>"
         "<p class=\"lede\">Outbound-only datom.maps nodes registered with this hub. Nodes need no open ports — they dial the hub, announce themselves, and heartbeat here.</p>"
         "<div class=\"sum\"><span class=\"pill on\">" (count nodes) " node" (if (= 1 (count nodes)) "" "s") " known</span>"
         "<span class=\"pill " (if (pos? online) "on" "off") "\">" online " online</span>"
         "<span class=\"pill off\">" (count events) " history events</span>"
         "<span class=\"pill off\">refreshes every 10s</span></div>"
         "<div class=\"card scroll\"><table><thead><tr><th class=\"logcell\"></th><th>Node id</th><th>Label</th><th>Country</th><th>Version</th><th>Status</th><th>Uptime</th><th>Active shards</th><th>Active datoms</th><th>Inactive (compressed)</th><th>Storage</th><th>DHT</th><th>Head</th><th>Datoms</th><th>Last seen</th><th>Joined</th></tr></thead>"
         "<tbody>" rows "</tbody></table></div>"
         (when log-node
           (str "<h2>Log · <code>" (esc log-node) "</code> "
                "<a class=\"closelog\" href=\"/nodes\">back to all nodes</a></h2>"
                "<p class=\"lede\">" (count node-events) " event" (if (= 1 (count node-events)) "" "s")
                " recorded for this node, newest first.</p>"
                "<div class=\"card\"><table class=\"nodlog\"><thead><tr><th>When</th><th>Event</th><th>Detail</th></tr></thead>"
                "<tbody>"
                (if (seq node-events)
                  (str/join "\n"
                            (for [e (reverse node-events)]
                              (str "<tr>"
                                   "<td class=\"ts\">" (esc (str (java.time.Instant/ofEpochSecond (long (or (get e "ts") 0))))) "</td>"
                                   "<td><span class=\"ev " (event-badge-class (get e "type")) "\">" (esc (get e "type")) "</span></td>"
                                   "<td class=\"detail\">" (esc (fmt-event-detail e)) "</td>"
                                   "</tr>")))
                  "<tr><td colspan=\"3\" class=\"empty\">No events recorded for this node yet.</td></tr>")
                "</tbody></table></div>"))
         "<h2>History</h2>"
         "<p class=\"lede\">Every recorded event: node hellos, online/offline edges, shard assignments (active share), fallback offers, and fallback-served queries. Newest first. Full log: <code>nodes-events.d5.jsonl</code> (datom.world/d5 datoms) · <a href=\"/api/nodes/events\">d5 JSON</a>.</p>"
         "<div class=\"card\"><table id=\"history\"><thead><tr><th>When</th><th>Event</th><th>Node</th><th>Detail</th></tr></thead>"
         "<tbody>" (history-rows events t) "</tbody></table></div>"
         "<div class=\"foot\">datom.maps · built on datom.world · <a href=\"/docs\">documentation</a></div>"
         "</div></body></html>"))))
