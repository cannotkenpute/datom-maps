(ns datom.maps.android-core
  (:require [clojure.data.json :as json]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [datom.maps.query :as query]
            [jolt.ffi :as ffi]))

(def ^:private category-priority
  (zipmap ["Food & Drink" "Shopping" "Groceries & Markets" "Health & Wellness" "Travel & Transport"] (range)))
(def ^:private empty-view
  {:tab "explore" :query "" :category "" :categories [] :results [] :pins [] :selected nil})
(defonce ^:private session (atom nil))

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
;; accents (secondary) and case (tertiary) break ties; the raw name settles any
;; residual tie.
(def ^:private variable-order
  (zipmap " _-－–,:!.'’()/&#•`+|" (range)))

(defn- primary-char [c]
  (cond
    (contains? variable-order c) (char (inc (variable-order c)))
    (Character/isDigit c) c
    (Character/isLetter c) c
    :else (char 21)))

(defn- primary-key [s]
  (apply str (map primary-char (unaccent (str/lower-case s)))))

(defn- case-key [s]
  (apply str (map #(if (Character/isUpperCase %) (char 2) (char 1)) s)))

(defn- name-key [s]
  [(primary-key s) (decompose (str/lower-case s)) (case-key s) s])

(defn- place-valid? [{:strs [id name lat lon category_group] :as place}]
  (and (map? place) (string? id) (not (empty? id)) (string? name)
       (number? lat) (<= -90 lat 90) (number? lon) (<= -180 lon 180)
       (or (nil? category_group) (string? category_group))))

(defn- catalog [places rows]
  (when-not (and (vector? places) (every? place-valid? places)
                 (vector? rows) (= (count places) (count rows)))
    (throw (ex-info "Invalid catalog" {})))
  (let [places (mapv #(merge {"address" nil "phone" nil "website" nil "opening_hours" nil
                              "category_group" nil "category" nil "origin" (get % "source")}
                             %) places)
        by-id (into {} (map (juxt #(get % "id") identity)) places)
        groups (into #{} (keep #(not-empty (get % "category_group"))) places)]
    (when-not (and (= (count by-id) (count places))
                   (every? true? (map (fn [p r]
                                       (and (vector? r) (= 5 (count r)) (every? string? r)
                                            (= (get p "id") (nth r 4))
                                            (= (or (get p "category_group") "") (nth r 1))))
                                     places rows)))
      (throw (ex-info "Catalog index does not match places" {})))
    {:places places :by-id by-id :rows rows :groups groups
     :categories (vec (sort-by #(vector (get category-priority % 99) %) groups))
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

(defn- view [{:keys [places rows categories order-keys by-id state]}]
  (let [{:keys [tab query category selected viewport]} state
        matches (query/matching-indices rows (normalized-query query) category "" "")
        pins (mapv places matches)]
    {:tab tab :query query :category category :categories categories
     :results (into [] (comp (take 80) (map places)) (sort-by order-keys matches))
     :pins (if viewport (filterv #(in-viewport? viewport %) pins) pins)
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
    (when (and (string? id) (contains? (:by-id s) id))
      (str "/maps/" id))))

(defn event [type payload-json]
  (let [previous @session]
    (json/write-str
     (if-not previous
       (assoc empty-view :error "Core not started")
       (let [payload (try (json/read-str payload-json :extra-data-fn json/on-extra-throw)
                          (catch Exception _ nil))]
         (if (= "share" type)
           ;; Read-only derivation: never mutates state; only the selected id
           ;; is canonicalized into the web's /maps/{id} route.
           (if-some [path (when (map? payload) (share-path previous payload))]
             (assoc (view previous) :share path)
             (assoc (view previous) :error "Invalid event or arguments"))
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
