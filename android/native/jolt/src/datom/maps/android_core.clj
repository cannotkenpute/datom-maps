(ns datom.maps.android-core
  (:require [clojure.data.json :as json]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [datom.maps.basemap :as basemap]
            [datom.maps.navigation :as nav]
            [datom.maps.query :as query]
            [jolt.ffi :as ffi]))

(def ^:private category-priority
  (zipmap ["Food & Drink" "Shopping" "Groceries & Markets" "Health & Wellness" "Travel & Transport"] (range)))
(def ^:private empty-view
  {:tab "explore" :query "" :category "" :categories [] :results [] :pins [] :clusters [] :selected nil})
(defonce ^:private session (atom nil))

;; OSM tile policy lives in Jolt (shared with iOS basemap.clj); only the
;; user-agent identifies the Android renderer. The MapLibre adapter reads these
;; numbers from the read-only `config` event instead of hardcoding the tile
;; template, attribution, or retry tuning in XML/Java.
(def ^:private tile-config
  (assoc basemap/config :user-agent "DatomMaps/1.0 (Android; world.datom.maps)"))

(defn- decompose [s] (java.text.Normalizer/normalize s java.text.Normalizer$Form/NFD))
(defn- unaccent [s] (str/replace (decompose s) #"\p{M}+" ""))
(defn- normalized-query [s]
  ;; JavaScript trim includes nonbreaking spaces and the BOM, but not U+0085.
  (-> s (str/replace #"^[\p{Z}\uFEFF\t\n\v\f\r]+|[\p{Z}\uFEFF\t\n\v\f\r]+$" "")
      str/lower-case unaccent (str/replace "đ" "d")))

;; The web app sorts results by `name.localeCompare(name)` (ICU default
;; collation, alternate=non-ignorable). Replicate that ordering without the
;; locale-dependent Collator (unavailable in the Jolt runtime). Sort keys are
;; strings because Jolt's vector `compare` is length-first (unsafe for the
;; differing-length names): variable characters (space and punctuation) map to
;; control chars below digits, in DUCET order; digits sort before letters;
;; accents (secondary) and case (tertiary) break ties; collation-equivalent
;; spellings remain tied so stable sorting preserves source order.
(def ^:private variable-order
  ;; Captured from the browser's default localeCompare punctuation order. Keep
  ;; distinct symbols at distinct primary weights; collapsing unknown symbols
  ;; into one sentinel incorrectly leaves their order dependent on source data.
  (zipmap "\u0085 \u3000\u00A0\u2007\u202F\u200B\u2060_-‐–—;:：!?…,.·'’\"()[]{}§@*/\\&#%‰•※^°©®←→+÷×<=>|~−¤¢£¥₡₦₩₪₫₭₮₱₲₴₸₹₺₼₽₾₿$€™" (range)))

(defn- primary-char [c]
  (cond
    (contains? variable-order c) (char (inc (variable-order c)))
    (Character/isDigit c) c
    (Character/isLetter c) c
    ;; Preserve unknown Unicode code units as distinct weights. A shared low
    ;; sentinel made emoji/symbol names compare equal and retain source order,
    ;; unlike the browser's localeCompare ordering.
    :else c))

(defn- expand-ligatures [s]
  (-> s
      (str/replace "ﬀ" "ff")
      (str/replace "ﬁ" "fi")
      (str/replace "ﬂ" "fl")))

(defn- primary-key [s]
  (apply str (map primary-char (unaccent (expand-ligatures (str/lower-case s))))))

(defn- case-key [s]
  (apply str (map #(if (Character/isUpperCase %) (char 2) (char 1)) s)))

(defn- accent-key [s]
  ;; ICU's default collation orders common Latin accents independently of
  ;; Unicode combining-mark code points (notably ring before diaeresis).
  (apply str
         (map (fn [c]
                (case c
                  \u0301 (char 1)
                  \u0300 (char 2)
                  \u0306 (char 3)
                  \u0302 (char 4)
                  \u030C (char 5)
                  \u030A (char 6)
                  \u0308 (char 7)
                  \u030B (char 8)
                  \u0303 (char 9)
                  \u0307 (char 10)
                  \u0327 (char 11)
                  \u0328 (char 12)
                  \u0304 (char 13)
                  \u0323 (char 14)
                  \u0331 (char 15)
                  c))
              (str/replace (decompose (str/lower-case s)) #"[^\p{M}]" ""))))

(defn- name-key [s]
  ;; Compare accent weights before case weights, matching default localeCompare
  ;; (accent is secondary, case is tertiary). For primary-equivalent Latin
  ;; ligature expansions, the browser sorts the plain spelling first.
  [(primary-key s)
   (accent-key s)
   (case-key (expand-ligatures (decompose s)))
   (if (re-find #"[ﬀﬁﬂ]" s) 1 0)])

(defn- place-valid? [{:strs [id name lat lon category_group] :as place}]
  (and (map? place) (string? id) (not (empty? id)) (string? name)
       (number? lat) (<= -90 lat 90) (number? lon) (<= -180 lon 180)
       (or (nil? category_group) (string? category_group))))

(defn- catalog [places rows]
  (when-not (and (vector? places) (every? place-valid? places)
                 (vector? rows) (= (count places) (count rows)))
    (throw (ex-info "Invalid catalog" {})))
  (let [places (mapv #(merge {"address" nil "phone" nil "website" nil "opening_hours" nil
                              "category_group" nil "category" nil "status" nil
                              "origin" (get % "source")}
                             %) places)
        by-id (into {} (map (juxt #(get % "id") identity)) places)
        category-groups (vec (distinct (keep #(not-empty (get % "category_group")) places)))
        groups (set category-groups)]
    (when-not (and (= (count by-id) (count places))
                   (every? true? (map (fn [p r]
                                       (and (vector? r) (= 5 (count r)) (every? string? r)
                                            (= (get p "id") (nth r 4))
                                            (= (or (get p "category_group") "") (nth r 1))))
                                     places rows)))
      (throw (ex-info "Catalog index does not match places" {})))
    {:places places :by-id by-id :rows rows :groups groups
     ;; Match the web's priority-first, then `localeCompare` category order.
     ;; The same locale key used for place names handles punctuation, accents,
     ;; and case consistently instead of falling back to code-point ordering.
     :categories (vec (sort-by #(vector (get category-priority % 99) (name-key %)) category-groups))
     :order-keys (mapv #(name-key (get % "name")) places)
     :state (select-keys empty-view [:tab :query :category])}))

(defn start [places-path search-path]
  (if-not (every? #(and (string? %) (str/starts-with? % "/")) [places-path search-path])
    1
    (try
      (reset! session (catalog (json/read-str (slurp places-path)) (edn/read-string (slurp search-path))))
      0
      (catch Exception _ 1))))

(defn- valid-viewport? [{:strs [south west north east]}]
  (and (every? number? [south west north east])
       (<= -90 south north 90) (<= -180 west 180) (<= -180 east 180)))

(defn- in-viewport? [{:strs [south west north east]} {:strs [lat lon]}]
  (and (<= south lat north)
       (if (<= west east)
         (<= west lon east)
         (or (<= west lon) (<= lon east)))))

(def ^:private cluster-grid-size 12)
(def ^:private min-cell-degrees 1e-7)

(defn- cluster-bounds [pins bbox]
  (if (and (vector? bbox) (= 4 (count bbox)) (every? number? bbox))
    (let [[south west north east] bbox]
      {:min-lat south :max-lat north :min-lon west
       :max-lon (if (> west east) (+ east 360) east)
       :wrap-longitude? (> west east)})
    (let [lats (map #(get % "lat") pins)
          lons (map #(get % "lon") pins)]
      {:min-lat (reduce min lats) :max-lat (reduce max lats)
       :min-lon (reduce min lons) :max-lon (reduce max lons)})))

(defn cluster-pins
  "Grid-cluster place pins into zoom-adaptive markers. `pins` is a seq of place
  maps with string keys \"lat\"/\"lon\"/\"id\". `bbox` is an optional
  [south west north east] viewport that sizes the grid cells; when nil, cells
  are sized to the pins' own extent. The grid spans `cluster-grid-size` cells
  across the wider dimension, so granularity scales with zoom. Every cell with
  2+ places becomes {:lat centroid :lon centroid :count n :ids [ids]}; singleton
  cells are not clusters (the renderer draws them as plain pins). Deterministic:
  members are averaged in id order and clusters are sorted by their first id."
  [pins bbox]
  (let [pins (vec pins)]
    (if (seq pins)
      (let [{:keys [min-lat max-lat min-lon max-lon wrap-longitude?]} (cluster-bounds pins bbox)
            lat-span (max (- max-lat min-lat) min-cell-degrees)
            lon-span (max (- max-lon min-lon) min-cell-degrees)
            cell (max (/ lat-span cluster-grid-size) (/ lon-span cluster-grid-size))]
        (->> pins
             (group-by (fn [p]
                         (let [lon (get p "lon")
                               lon (if (and wrap-longitude? (< lon min-lon)) (+ lon 360) lon)]
                           ;; For a wrapped viewport, put the antimeridian in
                           ;; the middle of a longitude cell rather than on a
                           ;; cell boundary. Nearby pins on either side of 180°
                           ;; then remain one cluster instead of splitting.
                           [(int (Math/floor (/ (- (get p "lat") min-lat) cell)))
                            (int (Math/floor (/ (+ (- lon min-lon)
                                                  (if wrap-longitude? (/ cell 2) 0))
                                               cell)))])))
             vals
             (keep (fn [members]
                     (when (< 1 (count members))
                       (let [members (sort-by #(get % "id") members)
                             n (count members)
                             mean-lon (/ (reduce + (map (fn [p]
                                                          (let [lon (get p "lon")]
                                                            (if (and wrap-longitude? (< lon min-lon))
                                                              (+ lon 360) lon)))
                                                        members)) n)
                             mean-lon (cond (>= mean-lon 180) (- mean-lon 360)
                                            (< mean-lon -180) (+ mean-lon 360)
                                            :else mean-lon)]
                         {:lat (/ (reduce + (map #(get % "lat") members)) n)
                          :lon mean-lon
                          :count n
                          :ids (mapv #(get % "id") members)}))))
             (sort-by (comp first :ids))
             vec))
      [])))

(defn- view [{:keys [places rows categories order-keys by-id state]}]
  (let [{:keys [tab query category selected viewport]} state
        matches (query/matching-indices rows (normalized-query query) category "" "")
        pins (mapv places matches)
        visible-pins (if viewport (filterv #(in-viewport? viewport %) pins) pins)
        bbox (when viewport [(get viewport "south") (get viewport "west")
                             (get viewport "north") (get viewport "east")])]
    {:tab tab :query query :category category :categories categories
     :results (into [] (comp (take 80) (map places)) (sort-by order-keys matches))
     :pins visible-pins
     ;; Without a viewport there is no zoom context, so clustering the whole
     ;; catalog into a fixed 12x12 grid would collapse it into a few city-scale
     ;; cells. Defer clustering until the renderer reports a viewport.
     :clusters (if viewport (cluster-pins visible-pins bbox) [])
     :selected (get by-id selected)}))

(defn- transition [s type payload]
  (case type
    "start" (when (empty? payload) s)
    "search" (let [q (get payload "query")] (when (string? q) (assoc-in s [:state :query] q)))
    "category" (let [group (get payload "group")]
                 (when (or (= "" group) (contains? (:groups s) group))
                   (assoc-in s [:state :category] group)))
    "select" (let [id (get payload "id")]
               (when (contains? (:by-id s) id) (assoc-in s [:state :selected] id)))
    "dismiss" (when (empty? payload) (update s :state dissoc :selected))
    "nav" (let [tab (get payload "tab")]
            (when (contains? #{"explore" "you" "contribute"} tab)
              (assoc-in s [:state :tab] tab)))
    "viewport" (when (valid-viewport? payload) (assoc-in s [:state :viewport] payload))
    nil))

(defn- share-path [s payload]
  (let [id (get payload "id")]
    ;; The canonical share route is the web's /maps/mobile/{percent-encoded id}.
    ;; Delegate to the shared iOS navigation policy so Android and iOS emit the
    ;; byte-identical path (encodeURIComponent == escape-byte for place ids).
    (when (and (string? id) (contains? (:by-id s) id))
      (nav/share-path id))))

(defn event [type payload-json]
  (let [previous @session]
    (json/write-str
     (if-not previous
       (assoc empty-view :error "Core not started")
       (let [payload (try (json/read-str payload-json :extra-data-fn json/on-extra-throw)
                          (catch Exception _ nil))]
         (cond
           ;; Read-only derivations: never mutate state.
           (= "share" type)
           (if-some [path (when (map? payload) (share-path previous payload))]
             (assoc (view previous) :share path)
             (assoc (view previous) :error "Invalid event or arguments"))

           (= "config" type)
           ;; Expose the Jolt-owned OSM tile policy (template, attribution,
           ;; user-agent, caching/retry tuning) to the thin renderer adapter.
           (assoc (view previous) :config tile-config)

           :else
           (let [updated (when (map? payload) (transition previous type payload))]
             (if updated
               (let [result (view updated)] (reset! session updated) result)
               (assoc (view previous) :error "Invalid event or arguments"))))))
     :escape-unicode false)))

(defn- event-pointer [type payload-json]
  (ffi/string->ptr (event type payload-json)))

(defn- release-event [pointer]
  (when-not (ffi/null? pointer) (ffi/free pointer)))

;; Raw C string ABI with explicit allocator ownership. A collect-safe callback
;; cannot return Jolt's managed :string; use a foreign allocation instead.
(ffi/export! "datom_start" start [:string :string] :int :collect-safe)
(ffi/export! "datom_event" event-pointer [:string :string] :pointer :collect-safe)
(ffi/export! "datom_event_free" release-event [:pointer] :void :collect-safe)
