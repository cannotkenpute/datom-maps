(ns datom.maps.mobile.fallback
  "Node-provided fallback for the datom read path.

  When the primary datom source (sol's datom-global, :8791) is unreachable but
  the maps service is up, the map client should keep working — slower, but
  from a copy. Outbound-only nodes hold a verified copy of the d5 segment
  chain; they push a derived *places index* (place id, name, category, addr,
  lat/lon) to the hub via `POST /api/nodes/offer`. The hub stores that index
  (one JSON file per offering node, the newest/most-complete wins) and, when
  the primary query fails, answers `/api/datoms/query` from it with the same
  bbox / radius / q / limit semantics the client expects.

  All state is one file `fallback-places.json` in the storage dir; reads are
  lock-free (an atom); writes are atomic (temp + rename). No I/O at load."
  (:require [clojure.string :as str]
            [clojure.edn :as edn]
            [clojure.data.json :as json]
            [clojure.java.io :as io]
            [datom.maps.mobile.nodes :as nodes]))

(defn- state-file [dir] (io/file dir "fallback-places.json"))

(defn load-store [dir]
  (let [f (state-file dir)]
    (try
      (if (.exists f)
        (let [s (edn/read-string (slurp f :encoding "UTF-8"))]
          (if (map? s) s {:nodes {}}))
        {:nodes {}})
      (catch Exception _ {:nodes {}}))))

(defn persist! [dir state]
  (let [d (io/file dir)]
    (.mkdirs d)
    (let [tmp (io/file d "fallback-places.json.tmp")]
      (spit tmp (pr-str state) :encoding "UTF-8")
      (try
        (java.nio.file.Files/move (.toPath tmp) (.toPath (state-file dir))
                                   (into-array java.nio.file.CopyOption
                                               [java.nio.file.StandardCopyOption/REPLACE_EXISTING
                                                java.nio.file.StandardCopyOption/ATOMIC_MOVE]))
        (catch Exception _ (.renameTo tmp (state-file dir))))))
  state)

;; A place, normalised: the fields the client's /datoms/query reads.
(defn- norm-place [p]
  (when (map? p)
    (let [id (or (get p "id") (get p :id))
          name (or (get p "name") (get p :name))
          lat (get p "lat" (get p :lat))
          lon (or (get p "lon") (get p "lng") (get p :lon) (get p :lng))]
      (when (and id (number? lat) (number? lon))
        (cond-> {"id" (str id)
                 "name" (str (or name ""))
                 "category" (str (or (get p "category") (get p :category) ""))
                 "address" (str (or (get p "address") (get p :address) ""))
                 "lat" (double lat)
                 "lon" (double lon)}
          (get p "category_group") (assoc "category_group" (str (get p "category_group")))
          (get p :category_group) (assoc "category_group" (str (get p :category_group)))
          ;; the d5 segment holding the place's datom (for node attribution)
          (seq (str (or (get p "segment") (get p :segment) ""))) (assoc "segment" (str (or (get p "segment") (get p :segment)))))))))

(defn offer!
  "Store a node's places offer compactly (a JSON string, not Clojure maps) so
  the hub's heap stays small. Keeps the largest offer per node.
  `dir` (optional) — when given, logs a `fallback-offer` event."
  ([store node-id head places] (offer! store nil node-id head places))
  ([store dir node-id head places]
  (locking store
    (let [clean (->> places (map norm-place) (remove nil?) vec)
          n (count clean)
          rec {:node_id node-id
               :head (when head (str head))
               :place_count n
               :places_json (when (pos? n) (json/write-str clean))
               :pushed_at (quot (System/currentTimeMillis) 1000)}]
      (swap! store
             (fn [s]
               (let [prev (get-in s [:nodes node-id])
                     best-count (or (:place_count prev) 0)]
                 (if (< n best-count)
                   (assoc-in s [:nodes node-id] (merge prev (dissoc rec :places_json :place_count) {:pushed_at (:pushed_at rec)}))
                   (assoc-in s [:nodes node-id] rec)))))
      (when dir
        (nodes/log-event!
         dir {:type "fallback-offer"
              :node_id node-id
              :head (when head (str head))
              :place_count n
              :accepted (>= n (or (:place_count (get-in @store [:nodes node-id])) 0))}))
      (get-in @store [:nodes node-id])))))

(defn best-index
  "The offering node with the most places (ties: most recent). Returns
  {:node_id :head :places_json :pushed_at :place_count} or nil."
  [store]
  (let [with (filter #(and (seq (:places_json %)) (pos? (or (:place_count %) 0))) (vals (:nodes store)))
        best (first (sort-by (juxt (comp - #(or (:place_count %) 0)) (comp - #(or (:pushed_at %) 0))) with))]
    (when best
      (select-keys best [:node_id :head :places_json :pushed_at :place_count]))))

(defn query-fallback
  "Answer a /api/datoms/query request from the offered places index.
  Same parameters as the primary: bbox 'minLat,minLon,maxLat,maxLon',
  q (case-insensitive substring over name/category/address), limit (1..1000).
  Returns a result map with :served_by :node-fallback, or nil when there is
  no fallback index at all.
  `dir` (optional) — when given, logs a `fallback-served` event."
  ([store params] (query-fallback store params nil))
  ([store params dir]
  (when-let [{:keys [node_id head places_json]} (best-index store)]
    (let [places (try (vec (json/read-str places_json)) (catch Exception _ []))
          q (str/lower-case (str/trim (or (get params "q") "")))
          limit (-> (or (get params "limit") "200") (str/trim) (parse-long) (or 200) (min 1000) (max 1))
          bbox (let [b (get params "bbox")
                     parts (when (seq (str b)) (mapv #(parse-double (str/trim %)) (str/split b #",")))]
                 (when (and (= 4 (count parts)) (every? some? parts)) parts))
          lat-param (when-let [v (get params "lat")] (parse-double (str v)))
          lon-param (when-let [v (get params "lon")] (parse-double (str v)))
          radius (or (when-let [v (get params "radius_miles")] (parse-double (str v))) 0.0)
          cos-lat (if (number? lat-param) (max 0.15 (Math/cos (Math/toRadians lat-param))) 1.0)
          matches (fn [p]
                    (let [la (double (get p "lat")) lo (double (get p "lon"))]
                      (and
                       (or (nil? bbox) (and (>= la (nth bbox 0)) (<= la (nth bbox 2))
                                            (>= lo (nth bbox 1)) (<= lo (nth bbox 3))))
                       (or (<= radius 0.0)
                           (not (and (number? lat-param) (number? lon-param)))
                           (let [dy (* (- la lat-param) 111.32)
                                 dx (* (- lo lon-param) 111.32 cos-lat)]
                             (<= (Math/hypot dx dy) (* radius 1.609344))))
                       (or (empty? q)
                           (str/includes? (str/lower-case (str (get p "name") " " (get p "category") " " (get p "address"))) q)))))
          out (->> places (filter matches) (take limit) vec)]
      (when dir
        (nodes/log-event!
         dir {:type "fallback-served"
              :node_id (str node_id)
              :head (str (or head ""))
              :place_count (count out)
              :query (if (empty? q) nil (subs q 0 (min 80 (count q))))
              :bbox (when bbox (str/join "," bbox))
              :limit limit}))
      {:served_by "node-fallback"
       :node (str node_id)
       :head (str (or head ""))
       :protocol "datom.world/d5"
       :count (count out)
       :places out}))))

;; Chunked offers: a node sends its places in parts (--chunk N) so each POST
;; stays under the boundary body cap. Parts are buffered per node in an atom
;; and committed to the store when the last part arrives.

(def ^:private pending (atom {}))

(defn- body-json [body]
  (cond
    (string? body) (try (json/read-str body) (catch Exception _ {}))
    (bytes? body) (try (json/read-str (String. ^bytes body "UTF-8")) (catch Exception _ {}))
    (map? body) body
    :else {}))

(defn status
  "Summary for GET /api/nodes/fallback: the best offering index (no places)."
  [store]
  (let [b (best-index store)]
    (when b
      {:node_id (:node_id b) :head (str (or (:head b) ""))
       :place_count (or (:place_count b) 0) :pushed_at (:pushed_at b)
       :pushed_ago_s (when (:pushed_at b) (- (quot (System/currentTimeMillis) 1000) (:pushed_at b)))})))

(defn offer-route
  "POST /api/nodes/offer {node_id, head?, places:[...], part?, total?}
  Single-shot (no part) or chunked (part 0..total-1). -> {ok, place_count}"
  [store dir method target body]
  (let [path (first (.split (or target "/") "\\?"))]
    (when (and (= method :post) (= path "/api/nodes/offer"))
      (let [b (body-json body)
            node-id (str/trim (str (or (get b "node_id") "")))
            places (vec (or (get b "places") []))
            head (get b "head")
            part (get b "part") total (get b "total")]
        (if (or (not (re-matches #"n1_[A-Z2-7]{10}" node-id)) (empty? places))
          {:status 400 :headers {"Content-Type" "application/json; charset=utf-8"}
           :body "{\"ok\":false,\"error\":\"node_id n1_XXXXXXXXXX and non-empty places[] required\"}"}
          (if (and (number? part) (number? total))
            ;; chunked: buffer parts by index, commit once all arrived
            (let [state (swap! pending
                               (fn [m]
                                 (let [cur (get m node-id {:parts {} :head nil})
                                       cur (assoc cur :parts (assoc (:parts cur) (long part) places) :head (or (:head cur) head))]
                                   (assoc m node-id cur))))
                  cur (get state node-id)
                  n-seen (count (:parts cur))]
              (if (>= n-seen (long total))
                (let [all (vec (mapcat #(get-in cur [:parts %]) (range (long total))))
                      rec (offer! store dir node-id (:head cur) all)]
                  (swap! pending dissoc node-id)
                  (persist! dir @store)
                  {:status 200 :headers {"Content-Type" "application/json; charset=utf-8"}
                   :body (json/write-str {:ok true :node_id node-id :place_count (:place_count rec) :done true})})
                {:status 200 :headers {"Content-Type" "application/json; charset=utf-8"}
                 :body (json/write-str {:ok true :node_id node-id :parts_seen n-seen :total total :done false})}))
            ;; single shot
            (let [rec (offer! store dir node-id head places)]
              (persist! dir @store)
              {:status 200 :headers {"Content-Type" "application/json; charset=utf-8"}
               :body (json/write-str {:ok true :node_id node-id :place_count (:place_count rec) :done true})})))))))
