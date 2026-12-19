(ns datom.maps.mobile.nodes
  "Hub-side node registry for the outbound-only datom.maps network.

  Nodes never expose ports: they dial the hub (`map.datom.world`) outbound,
  send a `hello` with a self-generated node id (and optional public key),
  then keep refreshing presence with heartbeats. The hub keeps a small EDN
  registry (`nodes.edn` in the storage dir) with a TTL, and exposes:

    POST /api/nodes/hello     { node_id, label?, version?, capabilities? }
                              -> { ok, node, hub_head, nodes_online }
    POST /api/nodes/heartbeat { node_id, head?, datoms? }
                              -> { ok, node }
    GET  /api/nodes           -> { ok, hub_head, nodes: [ ... ] }
    GET  /api/nodes/:id       -> { ok, node }
    GET  /nodes               -> HTML list page

  A node id is `n1_` + 10 base32 chars (client generated). The hub is the
  central node here (sol), but the registry is deliberately dumb: it only
  records presence and what the node claims, and it never accepts data on
  this endpoint. Persistence mirrors the accounts store (atomic EDN file)."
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

(defn hello!
  "Register or refresh a node. Creates the record on first sight.
  `country` is a 2-letter code the node reports about itself (it never sends
  its IP); a server-side IP lookup wins when it is available."
  [store node-id label version caps ip country]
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
                                     :last_seen t})]
                     (assoc-in s [:nodes node-id] rec)))))
  (get-in @store [:nodes node-id]))

(defn heartbeat! [store node-id head datoms ip active]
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
                                     head (assoc :head (str head))
                                     (number? datoms) (assoc :datoms (long datoms))
                                     (and ip (not (:country prev))) (assoc :country (geo/country-for-ip ip))
                                     (number? (get active "active_N")) (assoc :active_N (long (get active "active_N")))
                                     (contains? active "active_shards") (assoc :active_shards (vec (get active "active_shards")))
                                     (number? (get active "active_datoms")) (assoc :active_datoms (long (get active "active_datoms")))
                                     (number? (get active "active_bytes")) (assoc :active_bytes (long (get active "active_bytes")))
                                     (number? (get active "inactive_bytes")) (assoc :inactive_bytes (long (get active "inactive_bytes")))))))))))
  (get-in @store [:nodes node-id]))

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

(defn assign-shards
  "Round-robin assignment of N shards over the online node ids. Every shard has
  exactly one holder while nodes <= N; with more nodes, shards still get one
  holder each and extra nodes stay idle (they will take over on a failure)."
  [ids N]
  (let [ids (vec (sort ids))
        k (count ids)]
    (if (zero? k)
      {}
      (into {}
            (map (fn [s] [s [(nth ids (mod s k))]]) (range N))))))

(defn active-plan
  "Desired active shards for `nid` given the current online set."
  [store nid N t]
  (let [ids (online-ids store t)
        holders (assign-shards ids N)
        mine (->> holders (filter (fn [[_ hs]] (some #(= % nid) hs))) (map key) sort vec)]
    {:N N
     :node_id nid
     :shards mine
     :holders (into {} (map (fn [[s hs]] [(str s) hs]) holders))
     :online ids
     :min_holders 1}))

(defn routes [store dir hub-head method target body ip]
  (let [path (first (.split (or target "/") "\\?"))]
    (cond
      (and (= method :post) (= path "/api/nodes/hello"))
      (let [b (body-json body)
            nid (str/trim (str (or (get b "node_id") "")))]
        (if-not (valid-node-id? nid)
          (json-resp 400 {:ok false :error "node_id must look like n1_XXXXXXXXXX (10 base32 chars)"})
          (let [rec (hello! store nid (get b "label") (get b "version") (get b "capabilities") ip (get b "country"))]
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
          (let [rec (heartbeat! store nid (get b "head") (get b "datoms") ip b)]
            (persist! dir @store)
            (if rec
              (json-resp 200 {:ok true :node (node-view rec (now))})
              (json-resp 404 {:ok false :error "unknown node — send hello first"})))))

      (and (= method :get) (= path "/api/nodes/active"))
      (let [q (qparams target)
            nid (str/trim (str (or (get q "node_id") "")))
            n (or (some-> (get q "N") parse-long) @shard-count)]
        (if-not (valid-node-id? nid)
          (json-resp 400 {:ok false :error "node_id required"})
          (json-resp 200 (merge {:ok true} (active-plan store nid n (now))))))

      (and (= method :get) (= path "/api/nodes"))
      (json-resp 200 {:ok true
                      :hub_head hub-head
                      :nodes_online (online-count @store)
                      :nodes (list-nodes @store)})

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

(defn nodes-page
  "Render the `/nodes` list from the current store."
  [store]
  (let [t (now)
        nodes (list-nodes store)
        online (online-count store)
        rows (if (seq nodes)
               (str/join "\n"
                         (for [n nodes]
                           (str "<tr>"
                                "<td><span class=\"dot " (if (:online n) "on" "off") "\"></span><code>"
                                (esc (:node_id n)) "</code></td>"
                                "<td>" (esc (or (:label n) "—")) "</td>"
                                "<td>" (esc (or (:country n) "—")) "</td>"
                                "<td><code>" (esc (or (:version n) "—")) "</code></td>"
                                "<td>" (if (:online n) "<span class=\"pill on\">online</span>" "<span class=\"pill off\">offline</span>") "</td>"
                                "<td>" (let [u (or (:uptime_pct n) 0.0)] (str (format "%.1f" (double u)) "%")) "</td>"
                                "<td>" (if-let [a (:active_datoms n)]
                                         (str (long a) " <span class=\"muted\">(" (count (:active_shards n)) "/" (or (:active_N n) 16) " shards)</span>")
                                         "—") "</td>"
                                "<td>" (if-let [ib (:inactive_bytes n)] (str (format "%.1f MB" (/ (double ib) 1e6))) "—") "</td>"
                                "<td><code>" (esc (if (:head n) (subs (str (:head n)) 0 (min 14 (count (str (:head n))))) "—")) "…</code></td>"
                                "<td>" (or (:datoms n) "—") "</td>"
                                "<td>" (ago (:last_seen n) t) "</td>"
                                "<td>" (ago (:first_seen n) t) "</td>"
                                "</tr>")))
               (str "<tr><td colspan=\"12\" class=\"empty\">No nodes yet. Boot a node and it will register here.</td></tr>"))]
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
         ".lede{color:var(--muted);font-size:14.5px;margin:0 0 16px;max-width:680px}"
         ".sum{display:flex;gap:8px;margin:0 0 14px;flex-wrap:wrap}"
         ".pill{display:inline-flex;align-items:center;gap:6px;border-radius:999px;padding:3px 11px;font:600 12px var(--mono)}"
         ".pill.on{background:var(--ok-soft);color:var(--ok)}.pill.off{background:#eef1f4;color:var(--muted)}"
         ".card{background:var(--panel);border:1px solid var(--line);border-radius:10px;overflow:hidden}"
         "table{border-collapse:collapse;width:100%;font-size:13px}"
         "th,td{text-align:left;padding:9px 12px;border-bottom:1px solid var(--line);vertical-align:middle}"
         "th{background:#f7f9fb;font:600 11px var(--mono);letter-spacing:.04em;text-transform:uppercase;color:var(--muted)}"
         "tr:last-child td{border-bottom:0}"
         "code{font:12.5px var(--mono);background:#eef1f4;border:1px solid var(--line);border-radius:5px;padding:1px 5px}"
         ".dot{display:inline-block;width:8px;height:8px;border-radius:50%;margin-right:7px}"
         ".dot.on{background:var(--ok)}.dot.off{background:#c3ccd5}"
         ".empty{text-align:center;color:var(--muted);padding:22px}"
         ".foot{margin-top:26px;color:var(--muted);font-size:12.5px}"
         "</style></head><body><div class=\"wrap\">"
         "<div class=\"top\"><span class=\"mark\">d</span>datom.maps<div class=\"grow\"></div>"
         "<a href=\"/\">map</a><a href=\"/docs\">docs</a><a href=\"/account\">account</a></div>"
         "<h1>Nodes</h1>"
         "<p class=\"lede\">Outbound-only datom.maps nodes registered with this hub. Nodes need no open ports — they dial the hub, announce themselves, and heartbeat here.</p>"
         "<div class=\"sum\"><span class=\"pill on\">" (count nodes) " node" (if (= 1 (count nodes)) "" "s") " known</span>"
         "<span class=\"pill " (if (pos? online) "on" "off") "\">" online " online</span>"
         "<span class=\"pill off\">refreshes every 10s</span></div>"
         "<div class=\"card\"><table><thead><tr><th>Node id</th><th>Label</th><th>Country</th><th>Version</th><th>Status</th><th>Uptime</th><th>Active datoms</th><th>Inactive (compressed)</th><th>Head</th><th>Datoms</th><th>Last seen</th><th>Joined</th></tr></thead>"
         "<tbody>" rows "</tbody></table></div>"
         "<div class=\"foot\">datom.maps · built on datom.world · <a href=\"/docs\">documentation</a></div>"
         "</div></body></html>")))
