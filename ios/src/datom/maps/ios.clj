(ns datom.maps.ios
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [datom.maps.basemap :as basemap]
            [datom.maps.navigation :as nav]
            [datom.maps.native-contributions :as contributions]
            [datom.maps.native-wallet :as wallet]
            [datom.maps.query :as query]
            [jolt.ffi :as ffi]))

(ffi/defcfn index-path "datom_maps_search_index_path" [] :string)
(ffi/defcfn set-navigation "datom_maps_set_navigation" [:pointer] :void)
(ffi/defcfn output "datom_maps_navigation_output" [:string :string] :void)
(ffi/defcfn run-map "datom_maps_run" [] :void)

(def ^:private filter-fields ["category" "source" "status"])
(def ^:private category-order ["Food & Drink" "Shopping" "Groceries & Markets" "Health & Wellness" "Travel & Transport"])

(defn- options [catalog field]
  (let [values (into #{} (map #(get % field)) (vals catalog))]
    (if (= field "category")
      (concat (filter values category-order) (sort (remove (set category-order) (disj values ""))))
      (sort (disj values "")))))

(defn- visible-ids [catalog filters]
  (into #{} (keep (fn [[id fields]]
                    (when (every? (fn [[field value]] (= value (get fields field))) filters) id)))
        catalog))

(defn- search [rows visible request]
  (try
    (query/place-ids rows (:query request) visible)
    (catch Exception _ nil)))

(defn- step [{:keys [catalog navigation filters origin] :as app} rows event a b]
  (let [reduce-nav (partial nav/transition (set (keys catalog)))
        next-nav (fn [event] (assoc app :navigation (reduce-nav navigation event)))
        visible (delay (visible-ids catalog filters))]
    (case event
      "start" (assoc app :origin a)
      "clear" (assoc app :filters {} :navigation (reduce-nav navigation {:type :edit-query :query ""}))
      "edit-query" (next-nav {:type :edit-query :query a})
      "submit-search" (let [submitted (reduce-nav navigation {:type :submit-search :available? (boolean (seq rows))})]
                        (assoc app :navigation
                               (if-let [request (:request submitted)]
                                 (reduce-nav submitted {:type :search-results :token (:token request)
                                                        :ids (search rows @visible request)})
                                 submitted)))
      "filter" (if (and (some #{a} filter-fields) (or (empty? b) (some #{b} (options catalog a))))
                 (let [next-filters (if (empty? b) (dissoc filters a) (assoc filters a b))
                       next-nav (reduce-nav navigation {:type :edit-query :query (:query navigation)})
                       next-nav (if (contains? (visible-ids catalog next-filters) (:selected-id next-nav))
                                  next-nav (reduce-nav next-nav {:type :dismiss-place}))]
                   (step (assoc app :filters next-filters :navigation next-nav) rows "submit-search" "" ""))
                 app)
      "category-search"
      (if (some #{a} (options catalog "category"))
        (let [filters (if (= a (get filters "category")) {} {"category" a})
              ids (if (empty? filters) [] (take 80 (sort (visible-ids catalog filters))))]
          (assoc app :filters filters :navigation
                 (assoc (reduce-nav navigation {:type :edit-query :query ""})
                        :selected-id nil :result-ids (vec ids))))
        app)
      "select-result" (next-nav {:type :select-result :id a})
      "select-pin" (if (@visible a) (next-nav {:type :select-pin :id a}) app)
      "dismiss-place" (next-nav {:type :dismiss-place})
      "open-link" (let [trusted? (or (= "datom-maps:" a) (and (seq origin) (= a origin)))
                         linked (reduce-nav navigation {:type :open-link :path (when trusted? b)})
                         id (:selected-id linked)]
                     (cond-> (assoc app :navigation linked)
                       (and id (nil? (:link-status linked)) (not (@visible id))) (assoc :filters {})))
      "share" (do (when-let [path (nav/share-path (:selected-id navigation))]
                     (if (seq origin) (output "share" (str origin path)) (output "share-unavailable" "")))
                   app)
      app)))

(defn- render [{:keys [catalog filters navigation]} rows event]
  (when (= event "start")
    (doseq [[key value] basemap/config]
      (output (str "basemap-" (name key)) (str value)))
    (doseq [field filter-fields value (options catalog field)]
      (output (str field "-option") value)))
  (doseq [field filter-fields] (output field (get filters field "")))
  (doseq [id (visible-ids catalog filters)] (output "pin" id))
  (doseq [id (:result-ids navigation)] (output "result" id))
  (output "query" (:query navigation))
  (output "selected" (or (:selected-id navigation) ""))
  (output "status" (if-let [status (or (:link-status navigation) (:status navigation)
                                       (when (empty? catalog) :catalog-unavailable)
                                       (when-not (seq rows) :search-unavailable))]
                     (name status) "")))

(defn- load-index []
  (when-let [path (index-path)]
    (try (edn/read-string (slurp path))
         (catch Exception error
           (binding [*out* *err*]
             (println "Could not load datom.maps search index:" (.getMessage error)))
           nil))))

(defn -main [& _]
  (let [rows (load-index)
        app (atom {:catalog {} :filters {} :navigation nav/initial-state})]
    (set-navigation
      (ffi/foreign-callable
        (fn [event a b c d]
          (try
            (if (= event "catalog-place")
              (swap! app assoc-in [:catalog a] {"category" b "source" c "status" (if (empty? d) "unknown" d)})
              (render (swap! app step rows event a b) rows event))
            (catch Exception error
              (binding [*out* *err*]
                (println "Navigation bridge error:" (.getMessage error)))
              (output "status" "navigation-error"))))
        [:string :string :string :string :string] :void))
    (contributions/install!)
    (wallet/install!)
    (run-map)))
