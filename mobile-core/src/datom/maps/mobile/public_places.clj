(ns datom.maps.mobile.public-places
  (:require [clojure.data.json :as json] [clojure.java.io :as io] [clojure.string :as str])
  (:import [java.nio.file Files StandardCopyOption] [java.util UUID]))

(defn- response [status data] {:status status :headers {"Content-Type" "application/json; charset=utf-8" "Cache-Control" "no-store"} :body (json/write-str data)})
(defn- project [ds] (into {"id" (ffirst ds)} (map (fn [[_ a v]] [(subs a 6) v]) ds)))
(def ^:private overture-fields ["id" "name" "lat" "lon" "category" "category_group" "address" "phone" "website" "opening_hours" "status" "source"])
(defn open-store [dir catalog]
  (let [f (io/file dir "public-places")]
    (when-not (or (.isDirectory f) (.mkdirs f)) (throw (java.io.IOException. "place storage unavailable")))
    {:dir f :catalog (into {} (for [p catalog :when (= "overture" (get p "source"))] [(get p "id") p]))
     :items (atom (vec (for [file (.listFiles f) :when (str/ends-with? (.getName file) ".d5.json")] (project (json/read-str (slurp file)))))) :recent (atom [])}))
(defn created-places [store] @(:items store))
(defn- coord? [v cap] (and (number? v) (<= (- cap) v cap)))
(defn- word? [v] (and (string? v) (<= 1 (count (str/trim v)) 160) (not (re-find #"[<>\p{Cntrl}]" v))))
(defn- maybe-word? [v] (or (nil? v) (word? v)))
(defn- distance [lat lon p]
  (let [dy (- lat (get p "lat")) dx (* (Math/cos (Math/toRadians (double lat))) (- lon (get p "lon")))] (+ (* dy dy) (* dx dx))))
(defn suggestions [store q]
  (let [lat (parse-double (str (get q "lat"))) lon (parse-double (str (get q "lon")))]
    (if (and (coord? lat 90) (coord? lon 180))
      (response 200 {:places (->> (vals (:catalog store)) (keep (fn [p] (let [d (distance lat lon p)] (when (< d 0.000025) [d p])))) (sort-by first) (take 8) (map #(select-keys (second %) overture-fields)))})
      (response 400 {:error "invalid coordinates"}))))

(def ^:private optional-text-fields
  {"category_group" #(maybe-word? %) "address" #(maybe-word? %) "phone" #(maybe-word? %)
   "website" #(maybe-word? %) "opening_hours" #(maybe-word? %)
   "description" #(or (nil? %) (word? %))})

(defn create-response! [store body]
  (let [s (if (bytes? body) (String. ^bytes body "UTF-8") (str body))
        p (when (< (count s) 16384) (try (json/read-str s) (catch Exception _ nil)))
        {n "name" c "category" lat "lat" lon "lon" ref "overture_id"} p
        src (get (:catalog store) ref) now (System/currentTimeMillis)]
    (if-not (and (map? p) (word? n) (word? c) (coord? lat 90) (coord? lon 180) (or (nil? ref) (and src (< (distance lat lon src) 1.0e-10))))
      (response 400 {:error "invalid place or Overture reference"})
      (let [pl (get p "photo_urls")
            bad-field (some (fn [[k chk]] (let [v (get p k)] (and (contains? p k) (some? v) (not (chk v))))) optional-text-fields)
            bad-photo (when (some? pl) (or (not (vector? pl)) (> (count pl) 6) (some #(or (not (string? %)) (> (count %) 300) (not (str/starts-with? % "http"))) pl)))
            extras (reduce-kv (fn [m k v] (if-let [chk (get optional-text-fields k)] (if (chk v) (assoc m k (str/trim v)) m) m)) {} p)
            photos (when (and (nil? bad-photo) pl) (vec pl))]
        (cond bad-field (response 400 {:error "invalid optional field"})
              bad-photo (response 400 {:error "invalid photo URLs (max 6 http(s) URLs)"})
              :else
              (locking (:items store)
                (let [recent (filterv #(> % (- now 60000)) @(:recent store))]
                  (cond (>= (count recent) 30) (response 429 {:error "try again shortly"})
                        (>= (count (created-places store)) 10000) (response 503 {:error "contribution storage full"})
                        :else (let [uid (str (UUID/randomUUID)) id (str "place:community:" uid)
                                    fields (cond-> (merge extras {"name" (str/trim n) "category" (str/trim c) "lat" lat "lon" lon "source" "community"})
                                             (some? photos) (assoc "photo_urls" photos)
                                             ref (assoc "overture_id" ref))
                                    ds (mapv (fn [[k v]] [id (str "place/" k) v now {"actor" "anonymous"}]) fields)
                                    tmp (java.io.File/createTempFile "pending-" ".tmp" (:dir store))
                                    place (project ds)]
                                (try (spit tmp (json/write-str ds))
                                     (Files/move (.toPath tmp) (.toPath (io/file (:dir store) (str uid ".d5.json"))) (into-array StandardCopyOption [StandardCopyOption/ATOMIC_MOVE]))
                                     (finally (.delete tmp)))
                                (swap! (:items store) conj place)
                                (reset! (:recent store) (conj recent now))
                                (response 201 {:place place}))))))))))
(defn visible [store q]
  (let [bounds (mapv #(parse-double (str (get q %))) ["south" "west" "north" "east"])]
    (if-not (every? number? bounds) (response 400 {:error "invalid bounds"})
      (let [[s w n e] bounds] (response 200 {:places (take 500 (filter #(and (<= s (get % "lat") n) (<= w (get % "lon") e)) (rseq (created-places store))))})))))
