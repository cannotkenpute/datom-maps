(ns datom.maps.android-core-test
  (:require [clojure.data.json :as json]
            [clojure.test :refer [deftest is run-tests]]
            [datom.maps.android-core :as core]
            [datom.maps.basemap :as basemap]
            [datom.maps.navigation :as nav]))

(def places-path (str (System/getProperty "user.dir") "/../../../ios/resources/places.json"))
(def search-path (str (System/getProperty "user.dir") "/../../../ios/resources/search.edn"))
(def sang-kee "place:osm:node1702834404")
(defn event [type args]
  (json/read-str (core/event type (json/write-str args)) :key-fn keyword))
(defn ids [places] (mapv :id places))

(deftest android-tile-config-is-jolt-owned
  (is (= (assoc basemap/config :user-agent "DatomMaps/1.0 (Android; world.datom.maps)")
         (:config (event "config" {}))))
  (let [before (:category (event "start" {}))]
    (event "config" {})
    (is (= before (:category (event "start" {})))))
  (is (= "https://tile.openstreetmap.org/{z}/{x}/{y}.png"
         (:tile-template (:config (event "config" {}))))))

(deftest real-catalog-start-and-search
  (is (= 0 (core/start places-path search-path)))
  (let [{:keys [tab query category categories results pins selected]} (event "start" {})]
    (is (= ["explore" "" "" nil] [tab query category selected]))
    ;; The web renders priority groups first, then remaining groups alphabetically.
    (is (= ["Food & Drink" "Shopping" "Groceries & Markets" "Health & Wellness" "Travel & Transport"
            "Arts & Entertainment" "Beauty & Personal Care" "Community & Government" "Education"
            "Hotels & Lodging" "Other" "Parks & Recreation" "Professional & Business Services"]
           categories))
    (is (= 80 (count results)))
    (is (= (ids (json/read-str (slurp places-path) :key-fn keyword)) (ids pins))))
  (let [matches (:results (event "search" {:query "  SÁNG KEE  "}))]
    (is (some #(= sang-kee (:id %)) matches)))
  (is (= [] (:results (event "search" {:query "no such place zzzzzzz"})))))

(deftest indexed-metadata-search-keeps-category-projection-order
  ;; The browser search index includes category metadata beyond the visible name.
  ;; This query only matches the indexed specialty/category terms, not the place name.
  (is (= 0 (core/start places-path search-path)))
  (let [initial-categories (:categories (event "start" {}))
        expected ["place:overture:b12f7b15-3b92-43d7-8cec-1c613a68d0f6"]
        searched (event "search" {:query "specialty_store cannabis_dispensary"})]
    (is (= expected (ids (:results searched)))
        "multiword search matches indexed category metadata and keeps exact result order")
    (is (= initial-categories (:categories searched))
        "search keeps the complete category-chip ordering")
    (is (= expected (ids (:results (event "category" {:group "Shopping"}))))
        "category projection preserves the metadata-search result order")))

(deftest category-and-viewport
  (is (= 0 (core/start places-path search-path)))
  (let [food (event "category" {:group "Food & Drink"})
        in-bounds (event "viewport" {:south 39.95 :west -75.16 :north 39.954 :east -75.15})]
    (is (= "Food & Drink" (:category food)))
    (is (pos? (count (:pins in-bounds))))
    (is (< (count (:pins in-bounds)) (count (:pins food))))
    (is (= (:results food) (:results in-bounds)))
    (is (every? #(and (= "Food & Drink" (:category_group %))
                      (<= 39.95 (:lat %) 39.954) (<= -75.16 (:lon %) -75.15))
                (:pins in-bounds)))
    (is (= "" (:category (event "category" {:group ""}))))
    ;; Filtering to any category must preserve the web's global name ordering,
    ;; rather than re-sorting the matching subset by a different key. Results
    ;; are capped at 80, so compare only category entries present in the global
    ;; 80-result window; later entries intentionally have no global position.
    (let [all-ids (ids (:results (event "category" {:group ""})))]
      (doseq [group (:categories food)]
        (let [filtered-ids (ids (:results (event "category" {:group group})))
              positions (filterv #(<= 0 %) (mapv #(.indexOf all-ids %) filtered-ids))]
          (is (= positions (vec (sort positions))) (str group " keeps global name ordering")))))))

(deftest viewport-crossing-antimeridian-is-accepted
  ;; west > east represents a viewport spanning the ±180° meridian.
  (is (= 0 (core/start places-path search-path)))
  (event "search" {:query "sang kee"})
  (event "category" {:group "Food & Drink"})
  (let [state (event "viewport" {:south -20 :west 170 :north 20 :east -170})]
    (is (nil? (:error state)))
    (is (= "sang kee" (:query state)))
    (is (= "Food & Drink" (:category state)))
    (is (empty? (:pins state)))
    (is (pos? (count (:results state))))))

(deftest selection-and-invalid-events-are-transactional
  (is (= 0 (core/start places-path search-path)))
  (event "search" {:query "zzz"})
  (event "category" {:group "Shopping"})
  (let [good (event "select" {:id sang-kee})]
    (is (= sang-kee (get-in good [:selected :id])))
    (is (= "osm" (get-in good [:selected :origin])))
    (is (string? (get-in good [:selected :opening_hours])))
    (doseq [[type payload] [["select" {:id (str " " sang-kee)}]
                            ["select" {:id "place%3Aosm%3Anode1702834404"}]
                            ["category" {:group "food & drink"}]
                            ["search" {:query 3}]
                            ["search" []]
                            ["nav" {:tab "invalid"}]
                            ["viewport" {:south 10 :west -75 :north -10 :east 75}]
                            ["viewport" {:south 0 :west -75 :north 15}]
                            ["start" {:unexpected true}]
                            ["unknown" {}]]]
      (let [bad (event type payload)]
        (is (string? (:error bad)))
        (is (= good (dissoc bad :error)))))
    (let [bad (json/read-str (core/event "nav" "{") :key-fn keyword)]
      (is (string? (:error bad)))
      (is (= good (dissoc bad :error))))
    (is (= 1 (core/start "/not/a/catalog.json" search-path)))
    (is (= good (event "start" {})))
    (let [dismissed (event "dismiss" {})]
      (is (nil? (:selected dismissed)))
      (is (= (:query good) (:query dismissed)))
      (is (= (:category good) (:category dismissed)))
      (is (= (:tab good) (:tab dismissed)))
      (is (= (:results good) (:results dismissed)))
      (is (= (:pins good) (:pins dismissed))))
    (is (= "you" (:tab (event "nav" {:tab "you"}))))
    (is (= "contribute" (:tab (event "nav" {:tab "contribute"}))))
    (is (= "explore" (:tab (event "nav" {:tab "explore"}))))))

(deftest status-round-trips-through-selection
  ;; The web place sheet shows an "Open" badge when status === 'open'; the core
  ;; must surface the catalog status so the Android renderer can draw it.
  (is (= 0 (core/start places-path search-path)))
  (let [open-id "place:overture:336aa7a0-df86-44d8-bd8b-fcd9f92788bb"
        open-sel (event "select" {:id open-id})
        ref-sel (event "select" {:id sang-kee})]
    (is (= "open" (get-in open-sel [:selected :status])))
    (is (= nil (get-in ref-sel [:selected :status])))
    (is (= "permanently_closed"
           (get-in (event "select" {:id "place:overture:cea4bbfb-28f6-4473-82d5-b4d32e467b79"})
                   [:selected :status])))))

(deftest share-event-returns-canonical-path
  (is (= 0 (core/start places-path search-path)))
  (let [good (event "select" {:id sang-kee})]
    (is (= sang-kee (get-in good [:selected :id])))
    (let [viewport {:south 39.95 :west -75.16 :north 39.96 :east -75.15}
          before (event "viewport" viewport)
          shared (event "share" {:id sang-kee})]
      ;; Sharing is a read-only derivation: it preserves the full current view,
      ;; including viewport-filtered pins and clusters, as well as selection.
      (is (= (dissoc before :clusters) (dissoc shared :clusters :share)))
      (is (= (:clusters before) (:clusters shared)))
      ;; The web emits location.origin + '/maps/mobile/' + encodeURIComponent(id);
      ;; the shared navigation policy must match byte-for-byte.
      (is (= "/maps/mobile/place%3Aosm%3Anode1702834404" (:share shared)))
      ;; The emitted path decodes back to the exact id through the same policy,
      ;; so a shared link opened by the app resolves to the place.
      (is (= sang-kee (nav/place-id-from-path (:share shared))))
      ;; read-only: the share event derives the route without mutating state.
      (is (= sang-kee (get-in shared [:selected :id])))
      (is (= (:tab good) (:tab shared))))
    (doseq [payload [{:id "place:osm:does-not-exist"} {:id (str " " sang-kee)} {:id 3} {} []]]
      (let [bad (event "share" payload)]
        (is (string? (:error bad)))
        (is (nil? (:share bad)))))
    (let [before-invalid (event "start" {})]
      (is (= before-invalid (dissoc (event "share" {:id "nope"}) :error)))
      ;; A failed share must not disturb a non-default view or its selection.
      (event "search" {:query "Sang Kee"})
      (event "category" {:group "Food & Drink"})
      (event "select" {:id sang-kee})
      (let [before (event "start" {})
            bad (event "share" {:id "place:osm:missing"})]
        (is (string? (:error bad)))
        (is (= before (dissoc bad :error)))
        ;; A valid share is also read-only for query, category, and selection.
        (let [shared (event "share" {:id sang-kee})]
          (is (= sang-kee (get-in shared [:selected :id])))
          (is (= "Sang Kee" (:query shared)))
          (is (= "Food & Drink" (:category shared)))
          (is (= "/maps/mobile/place%3Aosm%3Anode1702834404" (:share shared))))))))

(deftest config-event-exposes-osm-tile-policy
  (is (= 0 (core/start places-path search-path)))
  (let [state (event "config" {})
        config (:config state)]
    ;; The Android renderer reads its OSM tile policy from Jolt, not XML/Java.
    (is (= "https://tile.openstreetmap.org/{z}/{x}/{y}.png" (:tile-template config)))
    (is (= "© OpenStreetMap contributors" (:attribution config)))
    (is (= "https://www.openstreetmap.org/copyright" (:attribution-url config)))
    (is (= "DatomMaps/1.0 (Android; world.datom.maps)" (:user-agent config)))
    (is (= 19 (:tile-max-zoom config)))
    (is (= 2 (:tile-retry-count config)))
    (is (= 250 (:tile-retry-base-delay-ms config)))
    (is (= 15 (:tile-timeout-seconds config)))
    (is (= 8 (:tile-cache-memory-mb config)))
    (is (= 64 (:tile-cache-disk-mb config)))
    ;; The retry policy is the shared Jolt one (transient-only, bounded backoff).
    (is (= {:retry? true :delay-ms 250} (basemap/tile-retry-policy config 1 503 false)))
    (is (= {:retry? true :delay-ms 500} (basemap/tile-retry-policy config 2 429 false)))
    (is (= {:retry? true :delay-ms 250} (basemap/tile-retry-policy config 1 nil true)))
    ;; Retry-count and status boundaries are part of the adapter policy:
    ;; transient server failures retry, client failures and extra attempts do not.
    (is (= {:retry? true :delay-ms 250} (basemap/tile-retry-policy config 1 500 false)))
    (is (nil? (basemap/tile-retry-policy config 1 499 false)))
    (is (nil? (basemap/tile-retry-policy config 0 503 false)))
    (is (nil? (basemap/tile-retry-policy config 1 404 false)))
    (is (nil? (basemap/tile-retry-policy config 1 400 false)))
    (is (nil? (basemap/tile-retry-policy config 3 503 false)))
    ;; read-only: config does not mutate state.
    (is (= ["explore" "" ""] [(:tab state) (:query state) (:category state)]))
    (is (= (dissoc (event "start" {}) :config)
           (dissoc state :config)))))

(deftest pin-clustering
  ;; bbox [south west north east] = [0 0 12 12] -> cell = 1.0 degree, so
  ;; integer-degree cell indices make the math exact for the synthetic pins.
  (let [well-formed? (fn [c] (and (>= (:count c) 2)
                                  (= (:count c) (count (:ids c)))
                                  (number? (:lat c)) (number? (:lon c))))]
    ;; two places in one cell become a cluster with a centroid
    (let [cs (core/cluster-pins [{"id" "a" "lat" 0.25 "lon" 0.0}
                                 {"id" "b" "lat" 0.75 "lon" 0.0}]
                                [0 0 12 12])]
      (is (= 1 (count cs)))
      (is (= {:count 2 :ids ["a" "b"] :lat 0.5 :lon 0.0}
             (select-keys (first cs) [:count :ids :lat :lon]))))
    ;; places in different cells are not clustered
    (is (= [] (core/cluster-pins [{"id" "a" "lat" 0.5 "lon" 0.5}
                                  {"id" "b" "lat" 5.0 "lon" 5.0}]
                                 [0 0 12 12])))
    ;; a single place is never a cluster
    (is (= [] (core/cluster-pins [{"id" "a" "lat" 0.5 "lon" 0.5}] [0 0 12 12])))
    ;; two clustered, one singleton
    (let [cs (core/cluster-pins [{"id" "a" "lat" 0.1 "lon" 0.1}
                                 {"id" "b" "lat" 0.2 "lon" 0.2}
                                 {"id" "c" "lat" 6.0 "lon" 6.0}]
                                [0 0 12 12])]
      (is (= 1 (count cs)))
      (is (= ["a" "b"] (:ids (first cs))))
      (is (= 2 (:count (first cs)))))
    ;; Cluster membership, centroid, and output order are independent of input order.
    (let [pins [{"id" "a" "lat" 0.1 "lon" 0.1}
                {"id" "b" "lat" 0.2 "lon" 0.2}
                {"id" "c" "lat" 6.0 "lon" 6.0}]
          forward (core/cluster-pins pins [0 0 12 12])
          reversed (core/cluster-pins (reverse pins) [0 0 12 12])]
      (is (= forward reversed)))
    ;; A wrapped antimeridian viewport must keep longitude cells near both
    ;; edges instead of treating the viewport's wide numeric span as zoomed out.
    (let [wrapped-bounds [0 170 10 -170]
          wrapped-pins [{"id" "east-a" "lat" 1.0 "lon" 179.0}
                        {"id" "east-b" "lat" 1.1 "lon" 179.1}
                        {"id" "west-a" "lat" 1.0 "lon" -179.0}
                        {"id" "west-b" "lat" 1.1 "lon" -179.1}]
          clusters (core/cluster-pins wrapped-pins wrapped-bounds)]
      (is (= [["east-a" "east-b"] ["west-a" "west-b"]] (mapv :ids clusters)))
      (is (every? #(<= 2 (:count %)) clusters))
      (let [dateline (core/cluster-pins [{"id" "east" "lat" 5.0 "lon" 179.9}
                                         {"id" "west" "lat" 5.2 "lon" -179.9}]
                                        wrapped-bounds)]
        (is (= [["east" "west"]] (mapv :ids dateline)))
        (is (= 180.0 (Math/abs (:lon (first dateline)))))))
    ;; empty pins yield no clusters
    (is (= [] (core/cluster-pins [] [0 0 12 12])))
    ;; a nil bbox sizes cells from the pins' own extent
    (let [cs (core/cluster-pins [{"id" "a" "lat" 0.1 "lon" 0.0}
                                 {"id" "b" "lat" 0.2 "lon" 0.0}
                                 {"id" "c" "lat" 2.0 "lon" 0.0}]
                                nil)]
      (is (= 1 (count cs)))
      (is (= ["a" "b"] (:ids (first cs)))))
    ;; viewport responses carry well-formed clusters over real data
    (is (= 0 (core/start places-path search-path)))
    (let [{:keys [pins clusters]} (event "viewport" {:south 39.951 :west -75.161
                                                     :north 39.959 :east -75.152})
          pin-ids (set (ids pins))]
      (is (vector? clusters))
      (is (pos? (count clusters)))  ; 1344 pins into a 12x12 grid -> pigeonhole
      (is (every? well-formed? clusters))
      (is (every? (fn [c] (every? pin-ids (:ids c))) clusters))
      (is (every? (fn [c] (and (<= 39.951 (:lat c) 39.959)
                               (<= -75.161 (:lon c) -75.152)))
                  clusters)))
    ;; no viewport yet -> clustering is deferred, not applied to the whole city
    (is (= 0 (core/start places-path search-path)))
    (is (= [] (:clusters (event "start" {}))))))

;; The web app sorts place names with `name.localeCompare(name)` (ICU default
;; collation). The core's generated name keys are only an approximation of that
;; runtime collation; these captured web-reference fixtures are authoritative.
;; Any change to the native ordering key must keep this punctuation-sensitive
;; ordering ("A|X…" before "Abacus…", "A Cup Of Tea" before "A-best…") and the
;; first 80 place ids below unchanged, or first refresh the fixtures from the
;; web oracle and review the behavior change explicitly.
(def ^:private golden-first-80
  ["place:osm:node1590298736"
   "place:overture:e56b7ffb-6484-4508-9d8b-3226f4f553ac"
   "place:overture:725c2a7a-acc3-4ba9-a22b-cc02da26da9f"
   "place:overture:8da97930-a688-4189-904d-40991a5410b6"
   "place:overture:e6881b3c-9375-4a8c-8f81-d237df12a7ad"
   "place:osm:node1590298756"
   "place:overture:6c1fa96a-a29d-4aa2-b7b0-7b36ae905dd2"
   "place:osm:node1590298770"
   "place:osm:node12271671219"
   "place:overture:dadab5f3-b384-42ff-b77e-b279e4fd5c32"
   "place:overture:c6e5b81d-16f0-4ec4-ab66-3ede30d79fa6"
   "place:overture:586d7752-c74e-4bc9-a142-6ae583db6b59"
   "place:osm:node7977009020"
   "place:overture:a0b9e846-5ce6-4b9e-8217-7e7cdb13b9cc"
   "place:osm:way329361995"
   "place:overture:210245d8-af20-42ba-a2a0-4d5c43656ee3"
   "place:osm:node6899186380"
   "place:overture:3cf96b19-851e-40a2-907d-eea1bf105f65"
   "place:overture:16adc90d-ef85-494d-9230-ff6954ac941b"
   "place:overture:e9032a8b-aab5-44a7-99f3-8e746aac0cff"
   "place:overture:e684f6fc-fdb8-45bc-a7b6-febaec7954b6"
   "place:overture:d80672aa-6ccc-4f11-965b-903abd18e923"
   "place:osm:way336018360"
   "place:overture:ced38a74-7d71-4d55-8b32-e93bbc8596df"
   "place:overture:abc089a9-2fff-4d7b-9b0d-72854582446d"
   "place:osm:node6964126498"
   "place:overture:d240d6cf-9440-426b-ac8c-8b4dc736b094"
   "place:overture:ea9f812c-3e6e-405f-b797-01cce5d61f97"
   "place:overture:494e7fb7-65bc-4c3f-94ff-485f8d59b760"
   "place:osm:node7977009029"
   "place:overture:c0bc0c3d-a64c-4a59-b7f3-c3c67ecb4d10"
   "place:osm:node12271671234"
   "place:overture:2833273e-7c56-46b1-a9ee-0e2c75a9296c"
   "place:overture:dbc09625-7f95-4169-8c48-442360fff559"
   "place:osm:node6223847440"
   "place:overture:78a152f2-922a-4696-88aa-e1cbfd52a55d"
   "place:osm:node8591448483"
   "place:overture:2d91fdeb-82fb-42bd-9e7e-c1b25ecf09ed"
   "place:overture:ec6714f1-c8d6-4fd4-9df5-2054bbecc91c"
   "place:overture:d4b9ab84-3cec-4b49-8516-d886de97b58e"
   "place:overture:4c8ae3de-fafa-403e-8e48-62156391c528"
   "place:osm:node3554597101"
   "place:overture:4f448ce4-b8ed-446f-8f1e-f40f00fd903f"
   "place:overture:fe1aea23-e3ab-467a-a562-ed88eba70ff8"
   "place:overture:fcb74912-40b0-41b4-902c-4a0d01b4691e"
   "place:overture:01289708-4440-4c2d-b681-1054fd3e8b8e"
   "place:overture:336aa7a0-df86-44d8-bd8b-fcd9f92788bb"
   "place:overture:717a0b57-d31d-4c8c-80a2-33ae570e6c49"
   "place:overture:d5b00ca3-7d8b-4f98-abfb-e051d9c6bb43"
   "place:overture:6179af8e-3731-4294-91ec-b12264e1cdbd"
   "place:overture:d9718222-8961-4981-8f3f-c7125c91346b"
   "place:overture:0720b50f-a3c1-491b-a0a4-e3917e273dc2"
   "place:overture:182add5c-2056-4589-a9bf-c85caa265dce"
   "place:osm:way338894894"
   "place:overture:bbf01900-380e-431a-9534-4148974226ae"
   "place:overture:1e0bdfa1-4b38-41e0-9f60-354fd1c7de2f"
   "place:overture:964a4bcb-d647-4118-af6f-04b1cadf1abb"
   "place:overture:b316b94b-f5f3-428a-90b1-c3f06028b8d9"
   "place:overture:53260a6a-1626-44fb-b3c1-9084b6d96df6"
   "place:osm:node7204177389"
   "place:overture:ebb679de-3e22-4bf2-bce8-ef6164b9c89d"
   "place:overture:f716fe15-f860-49e8-95fa-4638d1fab4a1"
   "place:overture:dd39d9d8-c32b-493a-a52f-e20a1394bb89"
   "place:overture:1f3a094b-4318-44b6-b804-b33344dcd7ec"
   "place:overture:1eb03183-51b5-4e7a-922d-7743066cecb4"
   "place:overture:aa2971ca-e648-4099-a321-4e6bd388854d"
   "place:overture:6d86e592-a13f-42bc-8dfb-bf38b7101022"
   "place:overture:956eafd3-c9c5-4108-a037-da9cccb3e2a7"
   "place:overture:5dde0269-0a1a-44c6-8f78-972a6459f093"
   "place:overture:f4867bff-f615-41db-b3a2-f1e4e1c80aa4"
   "place:overture:f40d70b4-4679-4a25-a9cc-619b51e4bc65"
   "place:overture:9717d939-b34f-4aa6-8203-67d8443063d8"
   "place:overture:2184ff60-18b9-49b4-9acc-cd5d77d7b513"
   "place:overture:997c1dc8-7753-40d6-ab24-009fceed2f61"
   "place:osm:node6556392906"
   "place:overture:cfc8b8b7-463b-4770-9831-f0f3c99891d3"
   "place:overture:fdbb6246-83d9-46b0-b856-a5888bbdaadc"
   "place:overture:dd7196b5-fee8-46cb-acea-f552de9a0fd0"
   "place:overture:869d0a54-64a2-44cc-81cf-e95521723768"
   "place:osm:way338894922"])

(deftest category-results-match-web-name-ordering
  ;; Captured from the reference web's `name.localeCompare(name)` over each
  ;; category independently. Unlike comparing category results against the
  ;; first 80 global results, these fixtures prove the category's actual prefix.
  (is (= 0 (core/start places-path search-path)))
  (let [expected {"Arts & Entertainment" ["place:overture:dadab5f3-b384-42ff-b77e-b279e4fd5c32"
                                           "place:overture:2d91fdeb-82fb-42bd-9e7e-c1b25ecf09ed"
                                           "place:osm:node7204177389"]
                  "Beauty & Personal Care" ["place:overture:16adc90d-ef85-494d-9230-ff6954ac941b"
                                            "place:overture:d80672aa-6ccc-4f11-965b-903abd18e923"
                                            "place:overture:ea9f812c-3e6e-405f-b797-01cce5d61f97"]
                  "Community & Government" ["place:overture:725c2a7a-acc3-4ba9-a22b-cc02da26da9f"
                                             "place:overture:494e7fb7-65bc-4c3f-94ff-485f8d59b760"
                                             "place:overture:fcb74912-40b0-41b4-902c-4a0d01b4691e"]
                  "Education" ["place:overture:717a0b57-d31d-4c8c-80a2-33ae570e6c49"
                               "place:overture:3dbcaa6d-4afe-4425-9ea4-70c265d8c613"
                               "place:overture:a916184c-1bf8-4861-8779-8f3f92c542f4"]
                  "Food & Drink" ["place:overture:586d7752-c74e-4bc9-a142-6ae583db6b59"
                                   "place:overture:210245d8-af20-42ba-a2a0-4d5c43656ee3"
                                   "place:overture:e9032a8b-aab5-44a7-99f3-8e746aac0cff"]
                  "Groceries & Markets" ["place:overture:ced38a74-7d71-4d55-8b32-e93bbc8596df"
                                          "place:overture:abc089a9-2fff-4d7b-9b0d-72854582446d"
                                          "place:osm:node6964126498"]
                  "Health & Wellness" ["place:osm:node6899186380"
                                       "place:overture:01289708-4440-4c2d-b681-1054fd3e8b8e"
                                       "place:overture:336aa7a0-df86-44d8-bd8b-fcd9f92788bb"]
                  "Hotels & Lodging" ["place:osm:way346886795"
                                      "place:overture:fa7a28db-4c00-41a3-8d6e-09459345a628"
                                      "place:osm:way345167224"]
                  "Other" ["place:overture:e684f6fc-fdb8-45bc-a7b6-febaec7954b6"
                           "place:overture:260796f9-2d32-4693-b1d8-62717680a00d"
                           "place:overture:e035d99d-8c31-4ff5-9b5f-fc5dff6ec6b9"]
                  "Parks & Recreation" ["place:overture:e6881b3c-9375-4a8c-8f81-d237df12a7ad"
                                        "place:overture:fe1aea23-e3ab-467a-a562-ed88eba70ff8"
                                        "place:overture:fdbb6246-83d9-46b0-b856-a5888bbdaadc"]
                  "Professional & Business Services" ["place:overture:3cf96b19-851e-40a2-907d-eea1bf105f65"
                                                      "place:overture:ec6714f1-c8d6-4fd4-9df5-2054bbecc91c"
                                                      "place:overture:4c8ae3de-fafa-403e-8e48-62156391c528"]
                  "Shopping" ["place:overture:a0b9e846-5ce6-4b9e-8217-7e7cdb13b9cc"
                              "place:overture:d4b9ab84-3cec-4b49-8516-d886de97b58e"
                              "place:overture:4f448ce4-b8ed-446f-8f1e-f40f00fd903f"]
                  "Travel & Transport" ["place:osm:node1590298736"
                                        "place:overture:e56b7ffb-6484-4508-9d8b-3226f4f553ac"
                                        "place:overture:8da97930-a688-4189-904d-40991a5410b6"]}]
    (doseq [[group expected-ids] expected]
      (is (= expected-ids
             (vec (take 3 (ids (:results (event "category" {:group group}))))))
          (str group " begins in web localeCompare order")))))

(deftest category-chip-order-matches-web-reference
  ;; The web uses the five curated groups first, then remaining groups in
  ;; localeCompare order. Pin the complete visible category sequence, not only
  ;; per-category result order, so chip ordering cannot drift unnoticed.
  (is (= 0 (core/start places-path search-path)))
  (is (= ["Food & Drink" "Shopping" "Groceries & Markets"
          "Health & Wellness" "Travel & Transport"
          "Arts & Entertainment" "Beauty & Personal Care"
          "Community & Government" "Education" "Hotels & Lodging"
          "Other" "Parks & Recreation" "Professional & Business Services"]
         (:categories (event "start" {})))))

(deftest category-chip-order-is-stable-across-query-replacements
  ;; Search and category events change the result set, not the web's canonical
  ;; chip order. Check both sides of each transition to catch stale/recomputed
  ;; order differences in the renderer-facing response.
  (is (= 0 (core/start places-path search-path)))
  (let [expected (:categories (event "start" {}))]
    (doseq [query ["tea" "bank" "coffee" "tea coffee"]]
      (let [searched (event "search" {:query query})]
        (is (= expected (:categories searched))
            (str query " preserves category chip order after search"))
        (doseq [group expected]
          (let [filtered (event "category" {:group group})]
            (is (= expected (:categories filtered))
                (str query " / " group " preserves category chip order")))))
      ;; Replace the active query after cycling through all category chips.
      (let [replaced (event "search" {:query (str query " tea")})]
        (is (= expected (:categories replaced))
            (str query " replacement preserves category chip order"))))))

(deftest category-chip-order-survives-map-and-navigation-events
  ;; Map movement, selection, sharing, and tab changes must not reconstruct
  ;; category chips from a transient viewport/result subset.
  (is (= 0 (core/start places-path search-path)))
  (let [expected (:categories (event "start" {}))]
    (doseq [[type payload] [["search" {"query" "tea"}]
                            ["viewport" {"south" 39.94 "west" -75.17
                                         "north" 39.97 "east" -75.14}]
                            ["select" {"id" sang-kee}]
                            ["share" {"id" sang-kee}]
                            ["nav" {"tab" "you"}]
                            ["nav" {"tab" "contribute"}]
                            ["dismiss" {}]]]
      (is (= expected (:categories (event type payload)))
          (str type " preserves canonical category chip order")))))

(deftest category-chip-order-survives-query-replacement-under-active-filter
  ;; Replacing a query while a chip is selected must keep the canonical chip
  ;; sequence intact, not rebuild it from the active category's result subset.
  (is (= 0 (core/start places-path search-path)))
  (let [expected (:categories (event "start" {}))]
    (event "search" {:query "tea"})
    (let [filtered (event "category" {:group "Food & Drink"})
          replaced (event "search" {:query "bank"})
          cleared (event "category" {:group ""})]
      (is (= "Food & Drink" (:category filtered)))
      (is (= "Food & Drink" (:category replaced)))
      (is (= expected (:categories filtered)))
      (is (= expected (:categories replaced)))
      (is (= expected (:categories cleared)))
      (is (= "bank" (:query cleared))))))

(deftest category-filtering-preserves-search-name-order
  ;; For narrow queries, every matching place fits in the result window. Each
  ;; category result must therefore be an ordered subsequence of the same
  ;; query's unfiltered web-ordered results, including for query-specific ties.
  (doseq [q ["tea" "bank" "hotel" "sang kee"]]
    (is (= 0 (core/start places-path search-path)))
    (let [all-results (:results (event "search" {:query q}))
          all-ids (ids all-results)]
      (is (< (count all-results) 80) (str q " fixture stays below result cap"))
      (doseq [group (:categories (event "start" {}))]
        (let [filtered-ids (ids (:results (event "category" {:group group})))
              positions (mapv #(.indexOf all-ids %) filtered-ids)]
          (is (every? #(<= 0 %) positions) (str q " / " group " is in query results"))
          (is (= positions (vec (sort positions)))
              (str q " / " group " preserves global localeCompare order")))))))

(deftest search-results-match-web-name-ordering
  (is (= 0 (core/start places-path search-path)))
  (let [results (:results (event "start" {}))
        result-ids (ids results)
        names-by-id (into {} (map (juxt :id :name) results))
        ordered-ids ["place:overture:2833273e-7c56-46b1-a9ee-0e2c75a9296c"
                     "place:overture:ec6714f1-c8d6-4fd4-9df5-2054bbecc91c"
                     "place:overture:d4b9ab84-3cec-4b49-8516-d886de97b58e"
                     "place:overture:4c8ae3de-fafa-403e-8e48-62156391c528"]
        ordered-names (mapv names-by-id ordered-ids)
        positions (mapv #(.indexOf result-ids %) ordered-ids)]
    (is (= golden-first-80 (vec (take 80 result-ids))))
    ;; Browser String.localeCompare ordering for variable punctuation: spaces,
    ;; hyphen, and pipe sort before letters. These names occur in the live data.
    (is (= ["A Cup Of Tea" "A-best Insurance & Financial"
            "A|X Outlet Philadelphia" "Abacus Federal Savings Bank"] ordered-names))
    (is (every? #(<= 0 %) positions))
    (is (= positions (vec (sort positions))))
    ;; Reference order captured from the web's indexed `tea` matches sorted by
    ;; name.localeCompare; this checks a filtered query, not only the global list.
    (is (= ["place:overture:2833273e-7c56-46b1-a9ee-0e2c75a9296c"
            "place:osm:node8591448485"
            "place:osm:node7170228685"
            "place:osm:node12348319203"
            "place:overture:6d46d81c-db7b-4491-8640-6f9c8e847f89"
            "place:overture:5a8c9c5a-e10f-4d21-8ed4-d289acc2c30a"
            "place:overture:a4914b75-eb90-4260-b65e-da41da6bf989"
            "place:overture:11f9f64b-981f-47b0-b77e-cbb8b131f94b"]
           (vec (take 8 (ids (:results (event "search" {"query" "tea"}))))))))
    ;; Full web-reference prefix captured from the legacy app's PLACES filtering
    ;; and name.localeCompare sort. Extending the prefix covers duplicate names
    ;; and names with accents beyond the original eight-result fixture.
    (let [tea-results (:results (event "search" {"query" "tea"}))]
      (is (= 35 (count tea-results)))
      (is (= ["place:overture:2833273e-7c56-46b1-a9ee-0e2c75a9296c"
              "place:osm:node8591448485"
              "place:osm:node7170228685"
              "place:osm:node12348319203"
              "place:overture:6d46d81c-db7b-4491-8640-6f9c8e847f89"
              "place:overture:5a8c9c5a-e10f-4d21-8ed4-d289acc2c30a"
              "place:overture:a4914b75-eb90-4260-b65e-da41da6bf989"
              "place:overture:11f9f64b-981f-47b0-b77e-cbb8b131f94b"
              "place:osm:node6556392899"
              "place:overture:1c637f78-69d4-4598-b545-0e40226817d0"
              "place:overture:8800954e-6263-4caf-a4a1-e51b9dc3a39b"
              "place:overture:afbc1f7b-1028-45bf-875e-e4638af18023"]
             (vec (take 12 (ids tea-results))))))

  ;; Category filtering must preserve that same global name ordering.
  (let [all-ids (ids (:results (event "category" {:group ""})))]
    (doseq [group (:categories (event "start" {}))]
      (let [filtered-ids (ids (:results (event "category" {:group group})))
            positions (filterv #(<= 0 %) (mapv #(.indexOf all-ids %) filtered-ids))]
        (is (= positions (vec (sort positions))) (str group " preserves global ordering")))))
  ;; Search + category is a distinct web interaction path. These are the
  ;; captured first eight `tea` results; filtering to Food & Drink must retain
  ;; their relative web localeCompare order (the category may add other matches).
  (let [_ (event "search" {:query "tea"})
        food-tea (event "category" {:group "Food & Drink"})
        expected ["place:overture:2833273e-7c56-46b1-a9ee-0e2c75a9296c"
                  "place:osm:node8591448485"
                  "place:osm:node7170228685"
                  "place:overture:6d46d81c-db7b-4491-8640-6f9c8e847f89"
                  "place:overture:5a8c9c5a-e10f-4d21-8ed4-d289acc2c30a"
                  "place:overture:a4914b75-eb90-4260-b65e-da41da6bf989"
                  "place:overture:11f9f64b-981f-47b0-b77e-cbb8b131f94b"]]
    (let [food-tea-ids (ids (:results food-tea))
          positions (mapv #(.indexOf food-tea-ids %) expected)]
      (is (= "tea" (:query food-tea)) "category filter retains the active query")
      (is (every? #(<= 0 %) positions) "all captured food tea results remain present")
      (is (= positions (vec (sort positions)))
          "combined query and category preserve web name ordering")
      (is (= expected (vec (take (count expected) food-tea-ids)))
          "combined query and category begins with the captured web prefix")
      (is (< (count expected) (count food-tea-ids))
          "captured prefix is not the complete filtered result")
      ;; Applying every category after a search must retain the query's global
      ;; order, not reorder matches within the filtered result set.
      (let [tea-ids (ids (:results (event "category" {:group ""})))]
        (doseq [group (:categories (event "start" {}))]
          (let [filtered (event "category" {:group group})
                filtered-ids (ids (:results filtered))
                positions (mapv #(.indexOf tea-ids %) filtered-ids)]
            (is (= "tea" (:query filtered)) (str group " retains active search"))
            (is (every? #(<= 0 %) positions) (str group " results belong to search"))
            (is (= positions (vec (sort positions)))
                (str group " preserves searched web order"))))))))

(deftest category-filter-results-are-exact-search-subsequences
  ;; Keep each query below the result cap so this checks exact membership and
  ;; order for every category, not merely monotonic positions in a truncated list.
  (doseq [query ["Sang Kee" "noodle" "bakery"]]
    (is (= 0 (core/start places-path search-path)))
    (event "search" {:query query})
    (let [all-results (:results (event "category" {:group ""}))]
      (is (< (count all-results) 80) (str query " stays below the native result cap"))
      (doseq [group (:categories (event "start" {}))]
        (let [expected (ids (filterv #(= group (:category_group %)) all-results))
              actual (ids (:results (event "category" {:group group})))]
          (is (= expected actual)
              (str query ": " group " is the exact ordered category subset")))))))

(deftest category-subsets-preserve-ordered-search-results-across-query-families
  ;; Exercise distinct indexed token families, not only the existing tea/noodle/
  ;; bakery fixtures. Every category view must be the exact ordered subsequence
  ;; of its uncategorized search when the result set is below the cap.
  (doseq [query ["coffee" "clinic" "school" "pizza" "dentist" "museum" "café"]]
    (is (= 0 (core/start places-path search-path)))
    (let [all-results (:results (event "search" {:query query}))]
      (is (seq all-results) (str query " exercises indexed search results"))
      (is (< (count all-results) 80) (str query " remains below the cap"))
      (doseq [group (:categories (event "start" {}))]
        (let [expected (ids (filterv #(= group (:category_group %)) all-results))
              actual (ids (:results (event "category" {:group group})))]
          (is (= expected actual)
              (str query ": " group " preserves exact search ordering")))))))

(deftest repeated-token-search-results-preserve-baseline-order
  ;; Repeated terms may narrow matches, but any surviving results must remain
  ;; in the same web-name order as the original indexed query.
  (doseq [query ["tea" "coffee" "pizza" "noodle"]]
    (is (= 0 (core/start places-path search-path)))
    (event "search" {:query query})
    (let [baseline (ids (:results (event "category" {:group ""})))]
      (is (seq baseline) (str query " exercises non-empty indexed results"))
      (event "search" {:query (str query " " query)})
      (let [repeated (event "category" {:group ""})
            repeated-ids (ids (:results repeated))
            positions (mapv #(.indexOf baseline %) repeated-ids)]
        (is (every? #(<= 0 %) positions)
            (str (pr-str query) " repeated-term matches belong to the baseline"))
        (is (= positions (vec (sort positions)))
            (str (pr-str query) " repeated-term matches preserve baseline order"))
        (is (= (str query " " query) (:query repeated))
            "the query text remains unchanged through category filtering")
        ;; Every category result must be the exact ordered subsequence of the
        ;; repeated-token query's uncategorized results, even after chip cycling.
        (doseq [group (:categories (event "start" {}))]
          (let [expected (ids (filterv #(= group (:category_group %))
                                       (:results repeated)))
                actual (ids (:results (event "category" {:group group})))]
            (is (= expected actual)
                (str (pr-str query) " repeated-token category " group
                     " is the exact ordered subset"))))))))

(deftest explore-interaction-sequence-keeps-rendered-state-in-sync
  ;; Model the native adapter's search -> category -> viewport -> result selection
  ;; flow, then verify tab navigation, share, and dismiss retain/clear the same
  ;; state the Android renderer consumes.
  (is (= 0 (core/start places-path search-path)))
  ;; MapsActivity requires this stable response shape before rendering each event.
  ;; Keep categories/results/pins/clusters present even when selection is nil.
  (doseq [type ["start" "search" "category" "viewport" "nav" "dismiss"]
          :let [args (case type
                       "search" {:query "Sang Kee"}
                       "category" {:group "Food & Drink"}
                       "viewport" {:south 39.94 :west -75.17 :north 39.97 :east -75.14}
                       "nav" {:tab "you"}
                       {})
                state (event type args)]]
    (is (vector? (:categories state)) (str type " categories"))
    (is (vector? (:results state)) (str type " results"))
    (is (vector? (:pins state)) (str type " pins"))
    (is (vector? (:clusters state)) (str type " clusters")))
  (let [searched (event "search" {:query "Sang Kee"})
        filtered (event "category" {:group "Food & Drink"})
        visible (event "viewport" {:south 39.94 :west -75.17
                                    :north 39.97 :east -75.14})
        selected (event "select" {:id sang-kee})]
    (is (some #(= sang-kee (:id %)) (:results searched)))
    (is (= "Food & Drink" (:category filtered)))
    (is (= (:results filtered) (:results visible)))
    (is (some #(= sang-kee (:id %)) (:pins visible)))
    (is (= sang-kee (get-in selected [:selected :id])))
    ;; The native renderer draws the selected place as a highlighted pin. Keep
    ;; it in the viewport pin response; Java suppresses its ordinary marker and
    ;; re-adds it with selected=true, rather than losing it during selection.
    (is (some #(= sang-kee (:id %)) (:pins selected)))
    (is (= (:query searched) (:query selected)))
    (is (= (:category filtered) (:category selected)))
    (let [you (event "nav" {:tab "you"})
          explore (event "nav" {:tab "explore"})
          shared (event "share" {:id sang-kee})
          dismissed (event "dismiss" {})]
      (is (= "you" (:tab you)))
      (is (= sang-kee (get-in you [:selected :id])))
      (is (= "explore" (:tab explore)))
      (is (= sang-kee (get-in explore [:selected :id])))
      (is (= "/maps/mobile/place%3Aosm%3Anode1702834404" (:share shared)))
      (is (= sang-kee (get-in shared [:selected :id])))
      (is (nil? (:selected dismissed)))
      (is (= (:query selected) (:query dismissed)))
      (is (= (:category selected) (:category dismissed))))))

(deftest searched-category-subsets-preserve-relative-order-across-empty-reset
  ;; The web filters the currently ordered search result list when a chip is
  ;; selected, and clearing the chip restores that exact list. Exercise several
  ;; category transitions to catch state-dependent re-sorting or stale results.
  (is (= 0 (core/start places-path search-path)))
  (event "search" {:query "tea"})
  (let [all-results (:results (event "category" {:group ""}))
        searched (ids all-results)
        groups (:categories (event "start" {}))]
    (doseq [group groups]
      (let [expected (ids (filterv #(= group (:category_group %)) all-results))
            filtered (event "category" {:group group})
            actual (ids (:results filtered))]
        (is (= "tea" (:query filtered)) (str group " retains active query"))
        (is (= expected actual) (str group " follows the active search ordering"))))
    (is (= searched (ids (:results (event "category" {:group ""}))))
        "clearing category restores the unchanged tea ordering")))

(deftest normalized-query-variants-keep-identical-result-order
  ;; Browser search trims Unicode whitespace/BOM, lowercases, and folds accents.
  ;; Equivalent inputs must retain ordered results and category subsets.
  (is (= 0 (core/start places-path search-path)))
  (event "search" {:query "tea"})
  (let [plain (event "category" {:group ""})
        plain-ids (ids (:results plain))]
    (doseq [variant ["  TÉA  " "\u00A0TÉA\u00A0" "\uFEFFTEA\uFEFF"
                     "\u202FTEA\u202F" "\u2007TEA\u2007"]]
      (event "search" {:query variant})
      (let [normalized (event "category" {:group ""})]
        (is (= plain-ids (ids (:results normalized)))
            (str (pr-str variant) " keeps exact result order"))
        (doseq [group (:categories (event "start" {}))]
          (let [plain-subset (ids (filterv #(= group (:category_group %)) (:results plain)))
                variant-subset (ids (:results (event "category" {:group group})))]
            (is (= plain-subset variant-subset)
                (str group " keeps exact order for " (pr-str variant)))))))))

(deftest searched-category-cycling-preserves-query-order
  ;; Switching chips repeatedly must derive each view from the same ordered
  ;; search set, rather than from a prior category's truncated result list.
  (is (= 0 (core/start places-path search-path)))
  (doseq [query ["tea" "bakery"]]
    (event "search" {:query query})
    (let [all-results (:results (event "category" {:group ""}))
          all-ids (ids all-results)]
      (doseq [group (:categories (event "start" {}))]
        (let [expected (ids (filterv #(= group (:category_group %)) all-results))]
          (is (= expected (ids (:results (event "category" {:group group}))))
              (str query ": selecting " group " matches the ordered search subset"))))
      (is (= all-ids (ids (:results (event "category" {:group ""}))))
          (str query ": clearing category restores original search order")))))

(deftest searched-category-cap-is-independent-and-stable-while-cycling
  ;; A broad active query plus category chips must keep each category's own
  ;; ordered first-80 window; it must not inherit the global or prior chip cap.
  (is (= 0 (core/start places-path search-path)))
  (event "search" {:query "e"})
  (let [windows (mapv (fn [group]
                        [group (ids (:results (event "category" {:group group})))])
                      (:categories (event "start" {})))
        capped (filterv #(= 80 (count (second %))) windows)]
    (is (seq capped) "broad searched category windows exercise the 80-result cap")
    (doseq [[group expected] capped]
      (doseq [[other _] windows :when (not= group other)]
        (event "category" {:group other}))
      (is (= expected (ids (:results (event "category" {:group group}))))
          (str group " restores its searched category window after chip cycling"))
      (is (every? #(= group (:category_group %))
                  (:results (event "category" {:group group})))
          (str group " keeps the searched cap category-pure")))))

(deftest searched-results-order-survives-non-search-state-transitions
  ;; The web derives search results independently of navigation, viewport, and
  ;; selection. Keep the full capped order stable through those UI-only events.
  (is (= 0 (core/start places-path search-path)))
  (let [baseline (ids (:results (event "search" {"query" "e"})))]
    (is (= 80 (count baseline)) "broad search exercises the global result cap")
    (event "nav" {"tab" "you"})
    (event "viewport" {"south" 39.94 "west" -75.18
                        "north" 39.98 "east" -75.13})
    (event "select" {"id" sang-kee})
    (is (= baseline (ids (:results (event "start" {}))))
        "navigation, viewport, and selection do not reorder broad results")
    (event "nav" {"tab" "explore"})
    (is (= baseline (ids (:results (event "start" {}))))
        "returning to Explore preserves the exact capped ordering")))

(deftest broad-search-category-results-preserve-global-order-prefix
  ;; Category views are independently capped after filtering, so they can
  ;; contain matches beyond the global first 80. The global matches must remain
  ;; the exact prefix of each category's independently expanded result window.
  (is (= 0 (core/start places-path search-path)))
  (let [all-results (:results (event "search" {"query" "e"}))]
    (is (= 80 (count all-results)))
    (doseq [group (:categories (event "start" {}))]
      (let [expected (ids (filterv #(= group (:category_group %)) all-results))
            actual (ids (:results (event "category" {:group group})))]
        (is (= expected (vec (take (count expected) actual)))
            (str group " preserves global ordered matches before its own cap"))))))

(deftest multiword-search-normalization-is-order-independent
  ;; The web search index treats normalized query terms as an unordered AND:
  ;; surrounding whitespace and term order must not change the locale-sorted
  ;; result vector or its capped prefix.
  (is (= 0 (core/start places-path search-path)))
  (let [search (fn [q] (ids (:results (event "search" {"query" q}))))
        tea (search "tea")]
    (is (= tea (search "  tea  ")))
    (is (= (search "tea bank") (search "bank tea")))))

(deftest nonempty-search-category-reapplication-preserves-order
  ;; Reapplying a real multiword query and cycling category chips must preserve
  ;; each category's exact ordered projection of the active search results.
  (is (= 0 (core/start places-path search-path)))
  (let [first-pass (event "search" {"query" "sang kee"})
        canonical-ids (ids (:results first-pass))]
    (is (seq canonical-ids) "multiword fixture is non-empty")
    (doseq [group (:categories (event "start" {}))]
      (let [expected (ids (filterv #(= group (:category_group %))
                                   (:results first-pass)))
            filtered (event "category" {"group" group})
            actual (ids (:results filtered))
            reapplied (ids (:results (event "category" {"group" group})))]
        (is (= expected actual)
            (str group " is the exact ordered subset of the active query"))
        (is (= actual reapplied)
            (str group " stays stable when the same category is reapplied"))))))

(deftest category-subsets-preserve-search-name-order-for-savings
  ;; The savings fixture spans multiple records; each category must be an exact
  ;; ordered subset of the same nonempty, capped search result.
  (is (= 0 (core/start places-path search-path)))
  (let [results (:results (event "search" {"query" "savings"}))]
    (is (seq results) "savings matches real catalog entries")
    (is (< (count results) 80) "fixture stays below the native result cap")
    (doseq [group (:categories (event "start" {}))]
      (let [expected (ids (filterv #(= group (:category_group %)) results))
            actual (ids (:results (event "category" {"group" group})))]
        (is (= expected actual)
            (str group " preserves exact savings search ordering")))))
  ;; Replacing the query while a category is active must rebuild results from
  ;; the new ordered search, not retain stale IDs or their former ordering.
  (event "search" {"query" "tea bank"})
  (event "category" {"group" "Food & Drink"})
  (let [results (:results (event "search" {"query" "bank tea"}))
        expected (ids (filterv #(= "Food & Drink" (:category_group %)) results))
        actual (ids (:results (event "category" {"group" "Food & Drink"})))]
    (is (= expected actual)
        "active category follows the replacement query's canonical search order")))

(deftest replacing-search-under-active-category-rebuilds-ordered-subset
  ;; Search replacement must apply the active chip to the new canonical result
  ;; sequence, not intersect against the previous query's capped result window.
  (doseq [[initial replacement group] [["tea" "noodle" "Food & Drink"]
                                       ["coffee" "pizza" "Food & Drink"]
                                       ["school" "clinic" "Health & Wellness"]]]
    (is (= 0 (core/start places-path search-path)))
    (event "search" {:query initial})
    (event "category" {:group group})
    (let [replacement-results (:results (event "search" {:query replacement}))
          expected (ids (filterv #(= group (:category_group %)) replacement-results))
          actual (ids (:results (event "category" {:group group})))]
      (is (seq replacement-results) (str replacement " fixture is non-empty"))
      (is (= expected actual)
          (str initial " -> " replacement " rebuilds " group " in canonical order")))))

(deftest broad-search-first-10-matches-web-locale-order
  ;; Captured from the web search-index matches for "e", sorted with
  ;; name.localeCompare before the native 80-result cap is applied.
  (is (= 0 (core/start places-path search-path)))
  (let [results (:results (event "search" {:query "e"}))]
    (is (= 80 (count results)))
    (is (= ["place:osm:node1590298736"
            "place:overture:e56b7ffb-6484-4508-9d8b-3226f4f553ac"
            "place:overture:725c2a7a-acc3-4ba9-a22b-cc02da26da9f"
            "place:overture:8da97930-a688-4189-904d-40991a5410b6"
            "place:overture:e6881b3c-9375-4a8c-8f81-d237df12a7ad"
            "place:osm:node1590298756"
            "place:overture:6c1fa96a-a29d-4aa2-b7b0-7b36ae905dd2"
            "place:osm:node1590298770"
            "place:osm:node12271671219"
            "place:overture:dadab5f3-b384-42ff-b77e-b279e4fd5c32"]
           (ids (take 10 results))))))

(deftest normalized-multiword-query-keeps-category-result-order
  ;; Case/spacing normalization must preserve canonical web-name order in both
  ;; the search result and every category projection.
  (is (= 0 (core/start places-path search-path)))
  (let [groups (:categories (event "start" {}))
        first-results (:results (event "search" {"query" "Sang Kee"}))
        first-ids (ids first-results)
        normalized (:results (event "search" {"query" "  sang kee  "}))]
    (is (seq first-results) "the multiword ordering fixture is non-empty")
    (is (< (count first-results) 80) "the fixture fits below the result cap")
    (is (= first-ids (ids normalized))
        "normalization preserves canonical web-name order")
    (doseq [group groups]
      (let [expected (ids (filterv #(= group (:category_group %)) normalized))
            actual (ids (:results (event "category" {"group" group})))]
        (is (= expected actual)
            (str group " remains the exact ordered subset after normalization"))))))

(deftest category-cap-is-applied-after-category-filtering
  ;; A category view gets its own first-80 window. It must not be limited to
  ;; entries that happened to fit inside the unfiltered global first-80 window.
  (is (= 0 (core/start places-path search-path)))
  (let [global-ids (set (ids (:results (event "start" {}))))
        category-results (mapv (fn [group]
                                [group (:results (event "category" {:group group}))])
                              (:categories (event "start" {})))
        category-only (for [[_ results] category-results
                            place results
                            :when (not (contains? global-ids (:id place)))]
                        (:id place))]
    (is (some? (first category-only))
        "at least one category's own ordered window extends beyond global first 80")
    (doseq [[group results] category-results]
      (is (<= (count results) 80) (str group " respects the result cap"))
      (is (every? #(= group (:category_group %)) results)
          (str group " contains only matching results")))
    ;; Cycling chips must recompute each category's own ordered window, rather
    ;; than filtering the previous category's capped results. Compare complete
    ;; ID vectors before and after visiting every other category.
    (doseq [[group expected] category-results]
      (doseq [[other _] category-results :when (not= group other)]
        (event "category" {:group other}))
      (is (= (ids expected) (ids (:results (event "category" {:group group}))))
          (str group " retains its independent ordered first-80 window")))))

(deftest synthetic-category-order-matches-web-collation-independent-of-source-order
  ;; Exercise the category comparator directly with web-reference punctuation
  ;; boundaries. The curated group remains first; other labels follow the same
  ;; localeCompare ordering as place names regardless of catalog insertion order.
  (let [make-place (fn [id group]
                     {"id" id "name" group "lat" 0 "lon" 0 "category_group" group})
        labels ["Abacus" "A|X Outlet" "A-best Insurance" "Food & Drink" "A Cup Of Tea"]
        places (mapv (fn [[i label]] (make-place (str "place:test:" i) label))
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                    ["" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        forward (:categories (catalog places rows))
        reversed (:categories (catalog (vec (reverse places)) (vec (reverse rows))))]
    (is (= ["Food & Drink" "A Cup Of Tea" "A-best Insurance"
            "A|X Outlet" "Abacus"] forward))
    (is (= forward reversed)
        "category order does not depend on source catalog order")))

(deftest synthetic-category-case-order-matches-browser-collation
  ;; Browser default localeCompare places lowercase before uppercase at the
  ;; tertiary collation level, with accent differences still secondary.
  (let [make-place (fn [id group]
                     {"id" id "name" group "lat" 0 "lon" 0 "category_group" group})
        labels ["CAFE" "Café" "Cafe" "cafe" "Café Shop" "Food & Drink"]
        places (mapv (fn [[i label]] (make-place (str "place:test:case:" i) label))
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                    ["" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        forward (:categories (catalog places rows))
        reversed (:categories (catalog (vec (reverse places)) (vec (reverse rows))))]
    (is (= ["Food & Drink" "cafe" "Cafe" "CAFE" "Café" "Café Shop"] forward))
    (is (= forward reversed)
        "case and accent ordering does not depend on source catalog order")))

(deftest synthetic-category-supplementary-symbol-order-is-stable
  ;; Supplementary-plane symbols must remain distinct sort weights, not collapse
  ;; to one sentinel when represented as UTF-16 surrogate pairs in the runtime.
  (let [make-place (fn [id group]
                     {"id" id "name" group "lat" 0 "lon" 0 "category_group" group})
        labels ["🧀 Market" "😀 Market" "Food & Drink"]
        places (mapv (fn [[i label]] (make-place (str "place:test:symbol:" i) label))
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                    ["" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        forward (:categories (catalog places rows))
        reversed (:categories (catalog (vec (reverse places)) (vec (reverse rows))))]
    (is (= ["Food & Drink" "😀 Market" "🧀 Market"] forward))
    (is (= forward reversed)
        "supplementary-symbol category order does not depend on source order")))

(deftest synthetic-search-supplementary-symbol-order-is-stable
  ;; Search names containing supplementary symbols must retain distinct
  ;; collation weights, independent of catalog insertion order.
  (let [labels ["🧀 Market tea" "😀 Market tea"]
        places (mapv (fn [[i label]]
                       {"id" (str "place:test:search-symbol:" i) "name" label
                        "lat" 0 "lon" 0 "category_group" "Shopping"})
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["tea" "Shopping" "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        state {:tab "explore" :query "tea" :category ""}
        forward (mapv #(get % "id") (:results (view (assoc (catalog places rows) :state state))))
        reversed (mapv #(get % "id") (:results (view (assoc (catalog (vec (reverse places))
                                                                    (vec (reverse rows)))
                                                        :state state))))]
    (is (= ["place:test:search-symbol:1" "place:test:search-symbol:0"] forward))
    (is (= forward reversed)
        "reversing the source does not collapse distinct supplementary symbols")))

(deftest supplementary-symbol-order-survives-category-projection
  ;; Filtering must project the already-collated search sequence without
  ;; collapsing supplementary code points or reordering equal category members.
  (let [places [{"id" "place:test:symbol:cheese" "name" "🧀 Market tea"
                 "lat" 0 "lon" 0 "category_group" "Shopping"}
                {"id" "place:test:symbol:grin" "name" "😀 Market tea"
                 "lat" 0 "lon" 0 "category_group" "Food & Drink"}
                {"id" "place:test:symbol:coffee" "name" "☕ Market tea"
                 "lat" 0 "lon" 0 "category_group" "Shopping"}]
        rows (mapv (fn [place]
                     ["tea" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        make-view (fn [ps rs group]
                    (:results (view (assoc (catalog ps rs)
                                           :state {:tab "explore" :query "tea"
                                                   :category group}))))
        all (mapv #(get % "id") (make-view places rows ""))
        shopping (mapv #(get % "id") (make-view places rows "Shopping"))
        reversed-all (mapv #(get % "id")
                           (make-view (vec (reverse places)) (vec (reverse rows)) ""))]
    (is (= ["place:test:symbol:coffee" "place:test:symbol:grin"
            "place:test:symbol:cheese"] all))
    (is (= ["place:test:symbol:coffee" "place:test:symbol:cheese"] shopping))
    (is (= all reversed-all)
        "supplementary-symbol search order is independent of catalog order")))

(deftest synthetic-category-accent-order-is-stable
  ;; The category comparator uses accent-sensitive secondary weights after its
  ;; accent-folded primary key. Keep this independent of real-catalog labels so
  ;; Unicode collation drift remains visible even when the source data changes.
  (let [make-place (fn [id group]
                     {"id" id "name" group "lat" 0 "lon" 0 "category_group" group})
        labels ["Café Shop" "Cafe" "Café" "Food & Drink"]
        places (mapv (fn [[i label]] (make-place (str "place:test:accent:" i) label))
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                    ["" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        forward (:categories (catalog places rows))
        reversed (:categories (catalog (vec (reverse places)) (vec (reverse rows))))]
    (is (= ["Food & Drink" "Cafe" "Café" "Café Shop"] forward))
    (is (= forward reversed)
        "accented category order does not depend on source catalog order")))

(deftest latin-accent-secondary-order-matches-browser
  ;; Captured from Node/browser default localeCompare. Combining-mark codepoint
  ;; order puts diaeresis before ring, while ICU's secondary weights do the reverse.
  (let [labels ["Å" "Ä" "Á" "À" "Â" "Ã" "A" "a"
                "á" "à" "ä" "â" "ã" "A\u030A" "A\u0308"
                "A\u0301" "A\u0300"]
        name-key (var-get #'datom.maps.android-core/name-key)
        expected ["a" "A" "á" "Á" "A\u0301" "à" "À" "A\u0300"
                  "â" "Â" "Å" "A\u030A" "ä" "Ä" "A\u0308" "ã" "Ã"]]
    (is (= expected (vec (sort-by name-key labels))))
    (is (= (name-key "Å") (name-key "A\u030A"))
        "composed and decomposed ring spellings remain collation-equivalent")))

(deftest category-chip-order-survives-search-and-navigation-transitions
  ;; Chip order is catalog-derived, not dependent on the current result window,
  ;; query, or active tab. Keep the exact web-reference sequence through UI events.
  (is (= 0 (core/start places-path search-path)))
  (let [expected ["Food & Drink" "Shopping" "Groceries & Markets"
                  "Health & Wellness" "Travel & Transport"
                  "Arts & Entertainment" "Beauty & Personal Care"
                  "Community & Government" "Education" "Hotels & Lodging"
                  "Other" "Parks & Recreation" "Professional & Business Services"]]
    (doseq [[type args] [["search" {"query" "tea"}]
                         ["category" {"group" "Food & Drink"}]
                         ["nav" {"tab" "you"}]
                         ["nav" {"tab" "contribute"}]
                         ["nav" {"tab" "explore"}]
                         ["search" {"query" "e"}]
                         ["category" {"group" ""}]]]
      (let [state (event type args)]
        (is (= expected (:categories state))
            (str type " keeps the exact web-reference category chip order"))))))

(deftest duplicate-name-ties-preserve-catalog-order
  ;; Both the web's stable name sort and the native name-key sort must leave
  ;; equal-name records in source catalog order; IDs are not a secondary key.
  (is (= 0 (core/start places-path search-path)))
  (let [results (:results (event "start" {}))
        catalog (json/read-str (slurp places-path) :key-fn keyword)
        result-ids (set (ids results))
        tied-names (->> results (group-by :name) (keep (fn [[name places]]
                                                         (when (< 1 (count places)) name))) set)
        ;; Check every equal-name group visible in the result window against
        ;; source order, not only the known 7-Eleven fixture.
        catalog-ties (for [name tied-names]
                       [name (ids (filterv #(and (= name (:name %))
                                                 (contains? result-ids (:id %))) catalog))])
        duplicate-ids ["place:overture:ced38a74-7d71-4d55-8b32-e93bbc8596df"
                       "place:overture:abc089a9-2fff-4d7b-9b0d-72854582446d"
                       "place:osm:node6964126498"]
        positions (mapv #(.indexOf (ids results) %) duplicate-ids)]
    (is (seq catalog-ties) "the capped fixture includes at least one tied name")
    (doseq [[name expected] catalog-ties]
      (is (= expected (ids (filterv #(= name (:name %)) results)))
          (str (pr-str name) " follows source order for every visible tie")))
    (is (= 3 (count (filter #(= "7-Eleven" (:name %)) results))))
    (is (every? #(<= 0 %) positions))
    (is (= positions (vec (sort positions)))
        "equal-name records retain catalog order in the capped results")
    ;; The indexed-search path must preserve the same stable tie order, and
    ;; category filtering must remain an ordered subset of that search result.
    (let [searched (event "search" {:query "7-eleven"})
          matching-ids (ids (filterv #(= "7-Eleven" (:name %)) (:results searched)))
          grocery-ids (ids (filterv #(= "Groceries & Markets" (:category_group %))
                                    (:results (event "category" {:group "Groceries & Markets"}))))]
      (is (= duplicate-ids matching-ids)
          "duplicate names retain catalog order in indexed search results")
      (is (= matching-ids grocery-ids)
          "category filtering preserves duplicate-name search order"))))

(deftest replacing-query-under-active-category-preserves-duplicate-name-ties
  ;; Query replacement must rebuild the active category from canonical search
  ;; order, including stable ties among records with identical names.
  (is (= 0 (core/start places-path search-path)))
  (event "search" {"query" "7-eleven"})
  (event "category" {"group" "Groceries & Markets"})
  (let [expected ["place:overture:ced38a74-7d71-4d55-8b32-e93bbc8596df"
                  "place:overture:abc089a9-2fff-4d7b-9b0d-72854582446d"
                  "place:osm:node6964126498"]
        replacement (event "search" {"query" "  7-ELEVEN  "})
        ids-after-search (ids (:results replacement))
        ids-after-filter (ids (:results (event "category"
                                              {"group" "Groceries & Markets"})))]
    (is (= expected ids-after-search)
        "normalized replacement search retains duplicate-name catalog order")
    (is (= expected ids-after-filter)
        "active category keeps duplicate-name records in catalog order")
    (is (= ids-after-search ids-after-filter)
        "the active category is the exact ordered subset for this query")
    ;; The exact search fixture includes three equal-name records. Check every
    ;; category, including empty ones, against the full search sequence so the
    ;; tie order cannot drift when a different chip is active.
    (let [all-results (:results (event "category" {"group" ""}))]
      (doseq [group (:categories (event "start" {}))]
        (let [expected (ids (filterv #(= group (:category_group %)) all-results))
              actual (ids (:results (event "category" {:group group})))]
          (is (= expected actual)
              (str group " is the exact ordered subset of duplicate-name search")))))
    ;; Clearing the chip, navigating away, and returning must not perturb the
    ;; stable tie sequence; reapplying the chip must recover the same subset.
    (is (= expected (ids (:results (event "category" {"group" ""}))))
        "clearing category preserves duplicate-name query order")
    (event "nav" {"tab" "you"})
    (event "nav" {"tab" "explore"})
    (is (= expected (ids (:results (event "start" {}))))
        "navigation preserves duplicate-name query order")
    (is (= expected
           (ids (:results (event "category" {"group" "Groceries & Markets"}))))
        "reapplying category restores the exact duplicate-name order")))

(deftest broad-search-category-ties-retain-catalog-order
  ;; A broad indexed query exercises duplicate names outside the specific
  ;; 7-Eleven fixture. Search and every category view must retain source order
  ;; within each visible equal-name group, as the web's stable locale sort does.
  (is (= 0 (core/start places-path search-path)))
  (let [catalog (json/read-str (slurp places-path) :key-fn keyword)
        results (:results (event "search" {:query "e"}))
        visible-ids (set (ids results))
        ties (keep (fn [[name rows]]
                     (let [source-ids (ids (filterv #(and (= name (:name %))
                                                         (contains? visible-ids (:id %))) catalog))]
                       (when (< 1 (count source-ids)) [name source-ids])))
                   (group-by :name results))]
    (is (= 80 (count results)) "broad indexed query reaches the result cap")
    (is (seq ties) "broad indexed query contains visible duplicate-name ties")
    (doseq [[name expected] ties]
      (is (= expected (ids (filterv #(= name (:name %)) results)))
          (str (pr-str name) " retains source order in broad search")))
    (doseq [group (:categories (event "start" {}))]
      (let [filtered (:results (event "category" {:group group}))
            filtered-ids (set (ids filtered))]
        (doseq [[name search-order] ties
                :let [expected (filterv #(contains? filtered-ids %) search-order)
                      actual (ids (filterv #(= name (:name %)) filtered))]
                :when (< 1 (count expected))]
          (is (= expected actual)
              (str group " / " (pr-str name)
                   " retains the canonical search tie order")))))))

(deftest broad-category-windows-preserve-catalog-order-for-equal-names
  ;; Category windows are capped independently. Check ties in each complete
  ;; category window against the source catalog, not only ties also visible in
  ;; the global first 80.
  (is (= 0 (core/start places-path search-path)))
  (let [catalog (json/read-str (slurp places-path) :key-fn keyword)]
    (event "search" {:query "e"})
    (doseq [group (:categories (event "start" {}))]
      (let [results (:results (event "category" {:group group}))
            visible-ids (set (ids results))
            ties (keep (fn [[name _]]
                         (let [source-ids (ids (filterv #(and (= name (:name %))
                                                             (contains? visible-ids (:id %)))
                                                       catalog))]
                           (when (< 1 (count source-ids)) [name source-ids])))
                       (group-by :name results))]
        (is (<= (count results) 80) (str group " respects the independent result cap"))
        (doseq [[name expected] ties]
          (is (= expected (ids (filterv #(= name (:name %)) results)))
              (str group " / " (pr-str name) " follows catalog order at its own cap")))))))

(deftest equal-name-order-is-stable-at-search-and-category-caps
  ;; Put equal-name records on both sides of the 80-result boundary with IDs
  ;; deliberately unrelated to source order. Stable browser sorting must retain
  ;; source order before each independent global/category cap is applied.
  (let [places (mapv (fn [i]
                       {"id" (str "place:test:cap:" (- 99 i))
                        "name" "Same Name" "lat" 0 "lon" 0
                        "category_group" (if (even? i) "Food & Drink" "Shopping")})
                     (range 90))
        rows (mapv (fn [place]
                     ["same" (get place "category_group") "" "" (get place "id")])
                   places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        results-for (fn [group]
                      (:results (view (assoc (catalog places rows)
                                             :state {:tab "explore" :query "same"
                                                     :category group}))))
        ids-for (fn [group] (mapv #(get % "id") (results-for group)))]
    (is (= (mapv #(str "place:test:cap:" (- 99 %)) (range 80))
           (ids-for ""))
        "global first-80 window preserves source order across equal-name ties")
    (is (= (mapv #(str "place:test:cap:" (- 99 (* 2 %))) (range 45))
           (ids-for "Food & Drink"))
        "category window independently caps after stable ordered filtering")
    (is (= (mapv #(str "place:test:cap:" (- 98 (* 2 %))) (range 45))
           (ids-for "Shopping"))
        "interleaved category ties preserve their source-relative order")))

(deftest repeated-query-category-transitions-keep-identical-order
  ;; Reapplying the same query/category after switching chips must reproduce
  ;; the exact ordered result window, including ordering across equal names.
  (is (= 0 (core/start places-path search-path)))
  (event "search" {:query "e"})
  (let [groups (:categories (event "start" {}))]
    (doseq [group groups]
      (let [first-pass (ids (:results (event "category" {:group group})))]
        (doseq [other groups]
          (event "category" {:group other}))
        (is (= first-pass (ids (:results (event "category" {:group group}))))
            (str group " query/category transitions preserve exact result order"))))))

(deftest broad-search-category-prefixes-match-web-reference
  ;; Captured from the web index for query "e", filtered per category, sorted
  ;; with name.localeCompare, then independently capped at 80.
  (is (= 0 (core/start places-path search-path)))
  (event "search" {"query" "e"})
  (let [expected {"Health & Wellness" ["place:osm:node6899186380"
                                       "place:overture:01289708-4440-4c2d-b681-1054fd3e8b8e"
                                       "place:overture:336aa7a0-df86-44d8-bd8b-fcd9f92788bb"
                                       "place:overture:d5b00ca3-7d8b-4f98-abfb-e051d9c6bb43"
                                       "place:osm:way338894894"
                                       "place:overture:5dde0269-0a1a-44c6-8f78-972a6459f093"
                                       "place:overture:9717d939-b34f-4aa6-8203-67d8443063d8"
                                       "place:overture:997c1dc8-7753-40d6-ab24-009fceed2f61"
                                       "place:osm:node6556392906"
                                       "place:overture:66a5600e-7735-40fa-8020-cbf5608ba7dc"]}]
    (doseq [[group expected-prefix] expected]
      (let [results (:results (event "category" {"group" group}))]
        (is (= expected-prefix (vec (take (count expected-prefix) (ids results))))
            (str group " begins with the captured web category prefix"))
        (is (= 80 (count results))
            (str group " is independently capped after filtering"))))))

(deftest broad-search-replacement-rebuilds-category-window-identically
  ;; A broad query reaches the independent per-category cap. Replacing it while
  ;; a chip is active, then clearing/reapplying that chip, must reconstruct the
  ;; same ordered category window rather than reuse the global 80-result slice.
  (is (= 0 (core/start places-path search-path)))
  (event "search" {"query" "e"})
  (let [group "Health & Wellness"
        initial (ids (:results (event "category" {"group" group})))]
    (is (= 80 (count initial)) "the category has its own capped result window")
    (event "search" {"query" "tea"})
    (let [tea-ids (ids (:results (event "category" {"group" group})))]
      (is (< (count tea-ids) 80) "replacement query exercises a shorter window")
      (let [restored (event "search" {"query" "e"})
            restored-global (ids (:results (event "category" {"group" group})))
            cleared (ids (:results (event "category" {"group" ""})))
            reapplied (ids (:results (event "category" {"group" group})))]
        (is (= "e" (:query restored)))
        (is (= initial restored-global)
            "replacement reconstructs the same independent category cap")
        (is (= 80 (count cleared)) "global broad search remains independently capped")
        (is (= initial reapplied)
            "clearing and reapplying the chip restores the exact category window")))))

(deftest broad-search-replacement-preserves-each-category-window
  ;; The replacement/cap invariant applies to every chip, not just the health
  ;; fixture above. Cache each broad-search window, replace with a shorter query,
  ;; then ensure the broad query rebuilds each category's exact ordered prefix.
  (is (= 0 (core/start places-path search-path)))
  (event "search" {"query" "e"})
  (let [windows (mapv (fn [group]
                        [group (ids (:results (event "category" {"group" group})))])
                      (:categories (event "start" {})))
        capped (filterv #(= 80 (count (second %))) windows)]
    (is (seq capped) "the broad query reaches category-specific caps")
    (event "search" {"query" "tea"})
    (doseq [[group _] capped]
      (let [shorter (ids (:results (event "category" {"group" group})))]
        (is (< (count shorter) 80)
            (str group " replacement query is shorter than its broad window"))))
    (event "search" {"query" "e"})
    (doseq [[group expected] windows]
      (is (= expected (ids (:results (event "category" {"group" group}))))
          (str group " restores its exact ordered category window")))))

(deftest reordered-multiword-search-keeps-category-order-identical
  ;; Search terms are an unordered AND in the web index. Reversing a multiword
  ;; query must preserve each category's complete ordered result projection.
  (is (= 0 (core/start places-path search-path)))
  (let [groups (:categories (event "start" {}))
        results-for (fn [query group]
                      (event "search" {"query" query})
                      (ids (:results (event "category" {"group" group}))))]
    (doseq [[forward-query reversed-query] [["tea bank" "bank tea"]
                                            ["café bank" "bank café"]]
            group (conj groups "")]
      (let [forward (results-for forward-query group)
            reversed (results-for reversed-query group)]
        (is (= forward reversed)
            (str (pr-str group) " keeps exact result order when query terms are reversed: "
                 forward-query))))))

(deftest category-results-are-stable-ordered-projections-for-normalized-queries
  ;; Category filtering must preserve the canonical result sequence for each
  ;; normalized query, including query edits while a chip is already active.
  (is (= 0 (core/start places-path search-path)))
  (let [groups (conj (:categories (event "start" {})) "")
        queries ["bank tea" "tea bank" "  TEA   BANK  "
                 "café bank" "bank café"]]
    (doseq [query queries]
      (let [canonical (:results (event "search" {"query" query}))]
        (doseq [group groups]
          (let [filtered (:results (event "category" {"group" group}))
                expected (if (= "" group)
                           canonical
                           (filterv #(= group (:category_group %)) canonical))]
            (is (= (ids expected) (ids filtered))
                (str (pr-str group) " keeps canonical order for " (pr-str query)))))))))

(deftest accent-folded-search-category-order-survives-chip-cycling
  ;; Accent folding and query normalization must feed the same canonical
  ;; name-ordered result vector before each category projection.
  (is (= 0 (core/start places-path search-path)))
  (let [groups (:categories (event "start" {}))
        results-for (fn [query group]
                      (event "search" {"query" query})
                      (ids (:results (event "category" {"group" group}))))]
    (is (seq (results-for "cafe" "")) "accent-folded fixture has indexed matches")
    (doseq [group (conj groups "")]
      (let [plain (results-for "cafe" group)
            accented (results-for "café" group)
            decomposed (results-for "café" group)
            normalized (results-for "  CAFÉ  " group)]
        (is (= plain accented)
            (str (pr-str group) " keeps ordering across accent folding"))
        (is (= plain decomposed)
            (str (pr-str group) " keeps ordering for decomposed Unicode accents"))
        (is (= plain normalized)
            (str (pr-str group) " keeps ordering after case/space normalization"))))))

(deftest accent-folded-multiword-category-order-is-query-order-independent
  ;; Combine multiword AND matching, accent folding, and query normalization.
  ;; Sang Kee is a known nonempty catalog fixture; compare each category's
  ;; complete window across equivalent spellings and term order.
  (is (= 0 (core/start places-path search-path)))
  (let [groups (:categories (event "start" {}))
        queries ["Sang Kee" "kee sang" "Sáng Kee" "kee sáng"
                 "  KEE  SÁNG  "]]
    (doseq [group (conj groups "")]
      (let [windows (mapv (fn [query]
                            (event "search" {"query" query})
                            (ids (:results (event "category" {"group" group}))))
                          queries)]
        (when (= "" group)
          (is (seq (first windows)) "accented multiword fixture has indexed matches"))
        (doseq [[query expected] (map vector queries windows)]
          (event "search" {"query" query})
          (is (= expected (ids (:results (event "category" {"group" group}))))
              (str (pr-str group) " preserves the canonical category ordering for "
                   (pr-str query))))))))

(deftest equal-key-indexed-search-and-category-projections-keep-source-order
  ;; Search rows can be assembled independently of catalog iteration. Equal
  ;; locale keys must still preserve the catalog's stable order in both paths.
  (let [places [{"id" "place:test:tie:z" "name" "Café" "lat" 0 "lon" 0
                 "category_group" "Food & Drink"}
                {"id" "place:test:tie:a" "name" "Café" "lat" 0 "lon" 0
                 "category_group" "Shopping"}]
        rows (mapv (fn [place]
                     ["cafe" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        results-for (fn [ps rs group]
                      (:results (view (assoc (catalog ps rs)
                                             :state {:tab "explore" :query "cafe"
                                                     :category group}))))
        all (mapv #(get % "id") (results-for places rows ""))
        food (mapv #(get % "id") (results-for places rows "Food & Drink"))
        reversed (mapv #(get % "id")
                       (results-for (vec (reverse places)) (vec (reverse rows)) ""))]
    (is (= ["place:test:tie:z" "place:test:tie:a"] all)
        "indexed search keeps canonical-equivalent names stable in source order")
    (is (= ["place:test:tie:z"] food)
        "category projection preserves the equal-key search subsequence")
    (is (= (vec (reverse all)) reversed)
        "reversing catalog and index rows reverses the stable equal-key order")))

(deftest canonical-equivalent-search-ties-survive-query-normalization
  ;; Whitespace, case, and accent spelling must not alter the stable tie order
  ;; emitted by indexed search or its category projections.
  (let [places [{"id" "place:test:tie:z" "name" "Café" "lat" 0 "lon" 0
                 "category_group" "Food & Drink"}
                {"id" "place:test:tie:a" "name" "Café" "lat" 0 "lon" 0
                 "category_group" "Shopping"}]
        rows (mapv (fn [place]
                     ["cafe" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        ids-for (fn [query group]
                  (mapv #(get % "id")
                        (:results (view (assoc (catalog places rows)
                                               :state {:tab "explore" :query query
                                                       :category group})))))]
    (doseq [group ["" "Food & Drink" "Shopping"]]
      (let [expected (ids-for "cafe" group)]
        (is (= (if (= "" group)
                 ["place:test:tie:z" "place:test:tie:a"]
                 [(if (= group "Food & Drink") "place:test:tie:z" "place:test:tie:a")])
               expected)
            (str group " includes its stable canonical-equivalent tie"))
        (doseq [query ["  CAFÉ  " "CAFÉ" "café"]]
          (is (= expected (ids-for query group))
              (str group " preserves tie order for normalized query " (pr-str query))))))))

(deftest synthetic-name-ties-preserve-source-order-not-id-order
  ;; Stable web sorting leaves exact equal-name records in catalog order. Use
  ;; deliberately reverse-sorted IDs so an accidental ID tie-break is visible.
  (is (= 0 (core/start places-path search-path)))
  (let [places [{"id" "place:test:z" "name" "Equal Name" "lat" 0 "lon" 0
                 "category_group" "Food & Drink"}
                {"id" "place:test:a" "name" "Equal Name" "lat" 0 "lon" 0
                 "category_group" "Food & Drink"}
                {"id" "place:test:m" "name" "Equal Name" "lat" 0 "lon" 0
                 "category_group" "Food & Drink"}]
        rows (mapv (fn [place]
                     ["equal" "Food & Drink" "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        {:keys [order-keys]} (catalog places rows)]
    (is (= ["place:test:z" "place:test:a" "place:test:m"]
           (mapv #(get % "id") (map places (sort-by order-keys (range 3)))))
        "equal locale keys retain input order even when IDs sort differently")))

(deftest searched-results-are-name-ordered-while-pins-retain-catalog-order
  ;; The web sorts the list independently from map pins, which stay in source
  ;; order. Keep both renderer-facing projections distinct for the same query.
  (is (= 0 (core/start places-path search-path)))
  (let [source-ids (ids (json/read-str (slurp places-path) :key-fn keyword))
        state (event "search" {"query" "tea"})
        result-ids (ids (:results state))
        pin-ids (ids (:pins state))
        pin-positions (mapv #(.indexOf source-ids %) pin-ids)]
    (is (= ["place:overture:2833273e-7c56-46b1-a9ee-0e2c75a9296c"
            "place:osm:node8591448485"
            "place:osm:node7170228685"
            "place:osm:node12348319203"
            "place:overture:6d46d81c-db7b-4491-8640-6f9c8e847f89"
            "place:overture:5a8c9c5a-e10f-4d21-8ed4-d289acc2c30a"
            "place:overture:a4914b75-eb90-4260-b65e-da41da6bf989"
            "place:overture:11f9f64b-981f-47b0-b77e-cbb8b131f94b"]
           (vec (take 8 result-ids)))
        "list results retain the captured web name order")
    (is (= pin-positions (vec (sort pin-positions)))
        "map pins retain source catalog order")
    (is (not= (vec (take 8 pin-ids)) (vec (take 8 result-ids)))
        "list ordering does not leak into the map pin projection")))

(deftest synthetic-category-punctuation-order-matches-web-collation
  ;; Keep a compact punctuation boundary fixture sourced from the browser's
  ;; localeCompare oracle. This covers quote variants and symbols alongside
  ;; the space/underscore/hyphen ordering, independent of source row order.
  (let [labels ["A #1 Shop" "A & B" "A’B" "A'B" "A.B" "A/B"
                "A-B" "A_B" "A B" "A+B" "A|B" "A:B"]
        make-place (fn [i group]
                     {"id" (str "place:test:punct:" i) "name" group
                      "lat" 0 "lon" 0 "category_group" group})
        places (mapv (fn [[i label]] (make-place i label))
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        expected ["A & B" "A #1 Shop" "A B" "A_B" "A-B" "A:B"
                  "A.B" "A'B" "A’B" "A/B" "A+B" "A|B"]]
    (is (= expected (:categories (catalog places rows))))
    (is (= expected
           (:categories (catalog (vec (reverse places)) (vec (reverse rows)))))
        "punctuation ordering does not depend on source catalog order")))

(deftest synthetic-category-digit-and-accent-order-matches-web-collation
  ;; Browser localeCompare oracle (default ICU options, numeric=false): digit
  ;; runs compare lexically, while accents break ties after the primary key.
  (let [labels ["Cafe 2" "Cafe 10" "Café 2" "Cafe 02" "Cafe 1" "Café 10"]
        make-place (fn [i group]
                     {"id" (str "place:test:digit:" i) "name" group
                      "lat" 0 "lon" 0 "category_group" group})
        places (mapv (fn [[i label]] (make-place i label))
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        expected ["Cafe 02" "Cafe 1" "Cafe 10" "Café 10" "Cafe 2" "Café 2"]]
    (is (= expected (:categories (catalog places rows))))
    (is (= expected
           (:categories (catalog (vec (reverse places)) (vec (reverse rows)))))
        "digit and accent ordering does not depend on catalog insertion order")))

(deftest synthetic-category-nbsp-order-matches-web-collation
  ;; The browser collator distinguishes ordinary space from NBSP while keeping
  ;; both before word characters. Keep this boundary explicit for chip labels.
  (let [labels ["A\u00A0B" "A_B" "A B"]
        make-place (fn [i group]
                     {"id" (str "place:test:space:" i) "name" group
                      "lat" 0 "lon" 0 "category_group" group})
        places (mapv (fn [[i label]] (make-place i label))
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        expected ["A B" "A\u00A0B" "A_B"]]
    (is (= expected (:categories (catalog places rows))))
    (is (= expected
           (:categories (catalog (vec (reverse places)) (vec (reverse rows)))))
        "space and NBSP ordering does not depend on catalog insertion order")))

(deftest synthetic-category-unicode-separator-order-matches-browser
  ;; Browser localeCompare places NEL before ordinary space, then zero-width
  ;; space and word joiner. Keep these distinct from unknown code-point order.
  (let [labels ["A\u2060B" "A\u200BB" "A B" "A\u0085B"]
        make-place (fn [i group]
                     {"id" (str "place:test:unicode-separator:" i) "name" group
                      "lat" 0 "lon" 0 "category_group" group})
        places (mapv (fn [[i label]] (make-place i label))
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        expected ["A\u0085B" "A B" "A\u200BB" "A\u2060B"]]
    (is (= expected (:categories (catalog places rows))))
    (is (= expected
           (:categories (catalog (vec (reverse places)) (vec (reverse rows)))))
        "Unicode separator order does not depend on catalog insertion order")))

(deftest synthetic-category-case-and-accent-ties-match-web-collation
  ;; Default browser localeCompare uses accents as secondary and case as
  ;; tertiary weights; keep their precedence explicit for category labels.
  (let [labels ["Á" "A" "á" "a"]
        make-place (fn [i group]
                     {"id" (str "place:test:case:" i) "name" group
                      "lat" 0 "lon" 0 "category_group" group})
        places (mapv (fn [[i label]] (make-place i label))
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        expected ["a" "A" "á" "Á"]]
    (is (= expected (:categories (catalog places rows))))
    (is (= expected
           (:categories (catalog (vec (reverse places)) (vec (reverse rows)))))
        "case/accent ordering does not depend on catalog insertion order")))

(deftest canonical-equivalent-name-keys-preserve-stable-order
  ;; localeCompare treats composed and decomposed spellings as equivalent.
  ;; The stable sort must keep their source order rather than use raw codepoints.
  (let [name-key (var-get #'datom.maps.android-core/name-key)
        composed "Å"
        decomposed "Å"
        labels [composed "A" decomposed]]
    (is (= (name-key composed) (name-key decomposed))
        "canonical equivalents have identical collation keys")
    (is (= ["A" composed decomposed] (vec (sort-by name-key labels)))
        "collation-equivalent spellings retain their input order")))

(deftest canonical-equivalent-category-labels-retain-source-order
  ;; Distinct category strings can be collation-equivalent even though they
  ;; remain distinct labels. The stable sort must use source order as the final
  ;; tie-break, not raw spelling or an ID; reversing the source reverses the tie.
  (let [labels ["Å" "Å"]
        make-place (fn [i group]
                     {"id" (str "place:test:category-equivalent:" i) "name" group
                      "lat" 0 "lon" 0 "category_group" group})
        places (mapv (fn [[i label]] (make-place i label))
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                    ["" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        name-key (var-get #'datom.maps.android-core/name-key)
        forward (:categories (catalog places rows))
        reversed (:categories (catalog (vec (reverse places)) (vec (reverse rows))))]
    (is (= (name-key "Å") (name-key "Å"))
        "composed and decomposed category labels have equal collation keys")
    (is (= labels forward) "equal-key category labels retain source order")
    (is (= (vec (reverse labels)) reversed)
        "reversing source rows reverses only the stable equal-key tie")))

(deftest synthetic-category-extended-punctuation-order-matches-browser
  ;; Captured from the browser's default String.localeCompare. Keep punctuation
  ;; weights distinct: otherwise symbols sharing the fallback weight retain
  ;; source order instead of matching the web's collation.
  (let [labels ["A~B" "A=B" "A·B" "A：B" "A:B" "A−B" "A‐B" "A–B" "A—B"
                "A\u00A0B" "A B" "A&B" "A#B" "A@B" "A_B" "A-B"
                "A.B" "A/B" "A+B" "A|B" "A’B" "A’b" "Á" "A"
                "A!B" "A?B" "A;B" "A\\B" "A*B" "A%B" "A$B" "A^B"
                "A(B" "A)B" "A{B" "A}B" "A[B" "A]B" "A<B" "A>B"
                "A€B" "A©B" "A™B" "A§B" "A°B" "A…B" "A\"B"]
        make-place (fn [i group]
                     {"id" (str "place:test:extended-punct:" i) "name" group
                      "lat" 0 "lon" 0 "category_group" group})
        places (mapv (fn [[i label]] (make-place i label))
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        expected ["A" "Á" "A B" "A\u00A0B" "A_B" "A-B" "A‐B" "A–B"
                  "A—B" "A;B" "A:B" "A：B" "A!B" "A?B" "A…B" "A.B"
                  "A·B" "A’b" "A’B" "A\"B" "A(B" "A)B" "A[B" "A]B"
                  "A{B" "A}B" "A§B" "A@B" "A*B" "A/B" "A\\B" "A&B"
                  "A#B" "A%B" "A^B" "A°B" "A©B" "A+B" "A<B" "A=B"
                  "A>B" "A|B" "A~B" "A−B" "A$B" "A€B" "A™B"]]
    (is (= expected (:categories (catalog places rows))))
    (is (= expected
           (:categories (catalog (vec (reverse places)) (vec (reverse rows)))))
        "extended punctuation ordering is independent of source catalog order")))

(deftest browser-symbol-boundaries-match-localecompare
  ;; Browser oracle: previously-unmapped variable symbols compare after '$'
  ;; in the native fallback although ICU places them before '^' and '$'.
  (let [symbols ["‰" "•" "※" "^" "°" "©" "←" "→" "+" "÷" "×"
                 "<" "=" ">" "|" "~" "−" "$" "€" "™"]
        labels (mapv #(str "A" %) symbols)
        places (mapv (fn [[i label]]
                       {"id" (str "place:test:browser-symbol:" i) "name" label
                        "lat" 0 "lon" 0 "category_group" label})
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)]
    (is (= labels (:categories (catalog places rows))))
    (is (= labels
           (:categories (catalog (vec (reverse places)) (vec (reverse rows)))))
        "browser symbol order is independent of source catalog order")))

(deftest broad-search-results-remain-name-ordered
  ;; Check the complete capped window, not just captured prefixes. This guards
  ;; the ordering contract when a broad indexed query crosses the 80-result cap.
  (is (= 0 (core/start places-path search-path)))
  (let [results (:results (event "search" {"query" "e"}))
        names (mapv :name results)
        name-key (var-get #'datom.maps.android-core/name-key)]
    (is (= 80 (count results)) "broad query exercises the capped result window")
    (is (= names (vec (sort-by name-key names)))
        "the entire visible search window is in canonical name order")))

(deftest synthetic-search-category-projection-keeps-web-order
  ;; Exercise the real view projection with a compact web-collation fixture.
  ;; Search matching and category filtering must not replace the name order key
  ;; with source order or category-local ordering.
  (let [labels ["Abacus tea" "A|X tea" "A-best tea" "A Cup Of Tea"]
        groups ["Shopping" "Food & Drink" "Shopping" "Food & Drink"]
        places (mapv (fn [[i label group]]
                       {"id" (str "place:test:projection:" i) "name" label
                        "lat" 0 "lon" 0 "category_group" group})
                     (map vector (range) labels groups))
        rows (mapv (fn [place]
                     ["tea" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        initial (view (assoc (catalog places rows)
                             :state {:tab "explore" :query "tea" :category ""}))
        food (view (assoc (catalog places rows)
                          :state {:tab "explore" :query "tea"
                                  :category "Food & Drink"}))]
    (is (= ["place:test:projection:3" "place:test:projection:2"
            "place:test:projection:1" "place:test:projection:0"]
           (mapv #(get % "id") (:results initial))))
    (is (= ["place:test:projection:3" "place:test:projection:1"]
           (mapv #(get % "id") (:results food)))
        "category results are the exact ordered projection of search results")))

(deftest synthetic-search-ordering-collation-boundaries
  ;; Exercise search ordering over punctuation, case/accent, digits, and
  ;; canonical Unicode equivalents. Preserve records by ID so equal collation
  ;; keys cannot be mistaken for duplicate names or silently collapsed.
  (let [labels ["Cafe 2 tea" "Cafe 10 tea" "Café 2 tea" "Cafe 02 tea"
                "Cafe 1 tea" "Café 10 tea" "A~B tea" "A=B tea"
                "A·B tea" "A：B tea" "A:B tea" "A−B tea" "A‐B tea"
                "A–B tea" "A—B tea" "A B tea" "A B tea" "A&B tea"
                "A#B tea" "A@B tea" "A_B tea" "A-B tea" "A.B tea"
                "A/B tea" "A+B tea" "A|B tea" "A’B tea" "A’b tea"
                "Á tea" "A tea" "A!B tea" "A?B tea" "A;B tea"
                "A\\B tea" "A*B tea" "A%B tea" "A$B tea" "A^B tea"
                "A(B tea" "A)B tea" "A{B tea" "A}B tea" "A[B tea"
                "A]B tea" "A<B tea" "A>B tea" "A€B tea" "A©B tea"
                "A™B tea" "A§B tea" "A°B tea" "A…B tea" "A\"B tea"
                "Å tea" "Å tea" "a tea" "á tea"]
        places (mapv (fn [[i label]]
                       {"id" (str "place:test:search-collation:" i) "name" label
                        "lat" 0 "lon" 0 "category_group" "Food & Drink"})
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["tea" "Food & Drink" "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        name-key (var-get #'datom.maps.android-core/name-key)
        reversed-places (vec (reverse places))
        reversed-rows (vec (reverse rows))
        results (:results (view (assoc (catalog reversed-places reversed-rows)
                                       :state {:tab "explore" :query "tea"
                                               :category ""})))
        result-ids (mapv #(get % "id") results)
        expected-ids (mapv #(get % "id")
                           (sort-by #(name-key (get % "name")) reversed-places))
        positions (into {} (map-indexed (fn [i place] [(get place "name") i]) results))]
    (is (= (count labels) (count results)) "every synthetic tea record matches")
    (is (= expected-ids result-ids)
        "search output is a stable collation-key ordering of every record")
    (is (= (name-key "Å tea") (name-key "Å tea"))
        "canonically equivalent search names share a collation key")
    (is (< (positions "Å tea") (positions "Å tea"))
        "canonical-equivalent records retain their reversed source order")
    ;; Browser-reference order from the existing real-data fixture: punctuation
    ;; sorts before the later alphabetic names; this guards the search path too.
    (let [projection-places [{"id" "place:test:web:abacus" "name" "Abacus tea"
                              "lat" 0 "lon" 0 "category_group" "Food & Drink"}
                             {"id" "place:test:web:pipe" "name" "A|X tea"
                              "lat" 0 "lon" 0 "category_group" "Food & Drink"}
                             {"id" "place:test:web:hyphen" "name" "A-best tea"
                              "lat" 0 "lon" 0 "category_group" "Food & Drink"}
                             {"id" "place:test:web:space" "name" "A Cup Of Tea"
                              "lat" 0 "lon" 0 "category_group" "Food & Drink"}]
          projection-rows (mapv (fn [place]
                                 ["tea" "Food & Drink" "" "" (get place "id")])
                               projection-places)
          projected (:results (view (assoc (catalog projection-places projection-rows)
                                           :state {:tab "explore" :query "tea"
                                                   :category ""})))]
      (is (= ["place:test:web:space" "place:test:web:hyphen"
              "place:test:web:pipe" "place:test:web:abacus"]
             (mapv #(get % "id") projected))
          "search punctuation ordering matches the browser-reference boundary"))))

(deftest synthetic-search-cap-applies-after-web-name-ordering
  ;; A reversed source catalog must still return the browser-ordered first 80,
  ;; rather than whichever records happened to appear first in source order.
  (let [places (mapv (fn [i]
                       {"id" (str "place:test:search-cap:" i)
                        "name" (format "Tea place %03d" i)
                        "lat" 0 "lon" 0 "category_group" "Food & Drink"})
                     (reverse (range 85)))
        rows (mapv (fn [place]
                     ["tea" "Food & Drink" "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        results (:results (view (assoc (catalog places rows)
                                       :state {:tab "explore" :query "tea"
                                               :category ""})))]
    (is (= 80 (count results)) "search keeps the renderer's 80-result cap")
    (is (= (mapv #(str "place:test:search-cap:" %) (range 80))
           (mapv #(get % "id") results))
        "cap is applied to the web-ordered results, independent of source order")))

(deftest synthetic-search-cap-keeps-source-order-for-boundary-ties
  ;; When the cap cuts through an equal-name group, stable web sorting keeps
  ;; the source-order prefix; IDs must not become a hidden tie-breaker.
  (let [prefix (mapv (fn [i]
                       {"id" (str "place:test:cap-prefix:" i)
                        "name" (format "Tea %03d" i)
                        "lat" 0 "lon" 0 "category_group" "Food & Drink"})
                     (range 78))
        tied (mapv (fn [id]
                    {"id" (str "place:test:cap-tie:" id)
                     "name" "Tea 078"
                     "lat" 0 "lon" 0 "category_group" "Food & Drink"})
                  ["z" "a" "m" "b"])
        places (into prefix tied)
        rows (mapv (fn [place]
                     ["tea" "Food & Drink" "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        results (:results (view (assoc (catalog places rows)
                                       :state {:tab "explore" :query "tea"
                                               :category ""})))
        result-ids (mapv #(get % "id") results)]
    (is (= 80 (count results)) "synthetic tie fixture reaches the result cap")
    (is (= (into (mapv #(str "place:test:cap-prefix:" %) (range 78))
                 ["place:test:cap-tie:z" "place:test:cap-tie:a"])
           result-ids)
        "the cap retains the first two equal-name records in source order")))

(deftest synthetic-search-cap-at-single-tie-boundary-keeps-first-source-record
  ;; Put a two-record equal-name group exactly across positions 80/81. The
  ;; renderer must retain only the first source record, even though its ID sorts
  ;; after the omitted record's ID; this pins stable tie behavior at the cap.
  (let [prefix (mapv (fn [i]
                       {"id" (str "place:test:single-cap-prefix:" i)
                        "name" (format "Tea %03d" i)
                        "lat" 0 "lon" 0 "category_group" "Food & Drink"})
                     (range 79))
        tied [{"id" "place:test:single-cap-tie:z" "name" "Tea 079"
               "lat" 0 "lon" 0 "category_group" "Food & Drink"}
              {"id" "place:test:single-cap-tie:a" "name" "Tea 079"
               "lat" 0 "lon" 0 "category_group" "Food & Drink"}]
        places (into prefix tied)
        rows (mapv (fn [place]
                     ["tea" "Food & Drink" "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        results (:results (view (assoc (catalog places rows)
                                       :state {:tab "explore" :query "tea"
                                               :category ""})))
        result-ids (mapv #(get % "id") results)]
    (is (= 80 (count results)) "single-tie boundary reaches the result cap")
    (is (= "place:test:single-cap-tie:z" (last result-ids))
        "the cap includes the first source tie and omits the later tie despite ID order")
    (is (not-any? #(= "place:test:single-cap-tie:a" %) result-ids)
        "the source-later equal-name record beyond the cap is omitted")))

(deftest synthetic-category-cap-at-single-tie-boundary-keeps-first-source-record
  ;; Category filtering has its own 80-result cap. If that cap splits an
  ;; equal-name group, retain the first catalog record, not the lexically
  ;; smaller ID or a record chosen from the global search window.
  (let [prefix (mapv (fn [i]
                       {"id" (str "place:test:category-cap-prefix:" i)
                        "name" (format "Tea %03d" i)
                        "lat" 0 "lon" 0 "category_group" "Food & Drink"})
                     (range 79))
        tied [{"id" "place:test:category-cap-tie:z" "name" "Tea 079"
               "lat" 0 "lon" 0 "category_group" "Food & Drink"}
              {"id" "place:test:category-cap-tie:a" "name" "Tea 079"
               "lat" 0 "lon" 0 "category_group" "Food & Drink"}]
        places (into prefix tied)
        rows (mapv (fn [place]
                     ["tea" "Food & Drink" "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        results (:results (view (assoc (catalog places rows)
                                       :state {:tab "explore" :query "tea"
                                               :category "Food & Drink"})))
        result-ids (mapv #(get % "id") results)]
    (is (= 80 (count results)) "category result projection reaches its independent cap")
    (is (= "place:test:category-cap-tie:z" (last result-ids))
        "the category cap includes the first source tie despite reversed ID order")
    (is (not-any? #(= "place:test:category-cap-tie:a" %) result-ids)
        "the source-later equal-name category record falls beyond the cap")))

(deftest synthetic-category-filter-precedes-global-search-cap
  ;; A target-category match after the global first 80 must still be visible:
  ;; the web filters by category before sorting/capping that category's window.
  (let [other-category (mapv (fn [i]
                               {"id" (str "place:test:pre-cap:other:" i)
                                "name" (format "Tea %03d" i)
                                "lat" 0 "lon" 0 "category_group" "Shopping"})
                             (range 80))
        target {"id" "place:test:pre-cap:target" "name" "Tea 080"
                "lat" 0 "lon" 0 "category_group" "Food & Drink"}
        places (conj other-category target)
        rows (mapv (fn [place]
                     ["tea" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        global (view (assoc (catalog places rows)
                            :state {:tab "explore" :query "tea" :category ""}))
        filtered (view (assoc (catalog places rows)
                              :state {:tab "explore" :query "tea"
                                      :category "Food & Drink"}))]
    (is (= 80 (count (:results global))) "global search reaches its first-80 cap")
    (is (not-any? #(= "place:test:pre-cap:target" (get % "id")) (:results global))
        "the target-category match lies beyond the global cap")
    (is (= ["place:test:pre-cap:target"]
           (mapv #(get % "id") (:results filtered)))
        "category filtering happens before the category result cap")))

(deftest synthetic-search-supplementary-symbol-order-matches-browser
  ;; Browser String.localeCompare keeps unknown supplementary symbols distinct
  ;; and after the ASCII punctuation boundary instead of treating them as ties.
  (let [labels ["A😀 Tea" "A😁 Tea" "A! Tea" "A# Tea" "A Tea"]
        places (mapv (fn [[i label]]
                       {"id" (str "place:test:unicode-symbol:" i) "name" label
                        "lat" 0 "lon" 0 "category_group" "Food & Drink"})
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["tea" "Food & Drink" "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        result-ids (fn [places rows]
                     (mapv #(get % "id")
                           (:results (view (assoc (catalog places rows)
                                                  :state {:tab "explore" :query "tea"
                                                          :category ""})))))]
    (is (= ["place:test:unicode-symbol:4" "place:test:unicode-symbol:2"
            "place:test:unicode-symbol:3" "place:test:unicode-symbol:0"
            "place:test:unicode-symbol:1"]
           (result-ids places rows)))
    (is (= (result-ids places rows)
           (result-ids (vec (reverse places)) (vec (reverse rows))))
        "supplementary symbol ordering does not depend on source catalog order")))

(deftest synthetic-multiplication-division-order-matches-browser-collation
  ;; Browser localeCompare places division sign before multiplication sign,
  ;; with both before less-than. These symbols exposed a native code-point fallback.
  ;; Cover both renderer-facing paths: category chips and sorted search results.
  (let [labels ["A×B" "A<B" "A÷B"]
        places (mapv (fn [[i label]]
                       {"id" (str "place:test:math-symbol:" i) "name" label
                        "lat" 0 "lon" 0 "category_group" label})
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["tea" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        expected-names ["A÷B" "A×B" "A<B"]
        expected-ids ["place:test:math-symbol:2"
                      "place:test:math-symbol:0"
                      "place:test:math-symbol:1"]
        search-ids (fn [places rows]
                     (mapv #(get % "id")
                           (:results (view (assoc (catalog places rows)
                                                  :state {:tab "explore" :query "tea"
                                                          :category ""})))))]
    (is (= expected-names (:categories (catalog places rows))))
    (is (= expected-ids (search-ids places rows)))
    (is (= expected-ids (search-ids (vec (reverse places)) (vec (reverse rows))))
        "search math-symbol ordering is independent of source catalog order")))

(deftest synthetic-category-priority-and-locale-order-are-independent
  ;; Priority groups stay first in the product-defined sequence. Remaining
  ;; groups use the same punctuation-sensitive name collation as search.
  (let [groups ["Zebra" "Food & Drink" "A×B" "Shopping" "A<B" "A÷B"]
        places (mapv (fn [[i group]]
                       {"id" (str "place:test:category-order:" i)
                        "name" (str "Cafe " i) "lat" 0 "lon" 0
                        "category_group" group})
                     (map-indexed vector groups))
        rows (mapv (fn [place]
                     ["cafe" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        expected ["Food & Drink" "Shopping" "A÷B" "A×B" "A<B" "Zebra"]]
    (is (= expected (:categories (catalog places rows))))
    (is (= expected (:categories (catalog (vec (reverse places)) (vec (reverse rows)))))
        "category ordering is independent of catalog source order")))

(deftest synthetic-category-supplementary-symbol-order-is-stable
  ;; Verify browser locale ordering for supplementary-plane labels, including
  ;; independence from the catalog's insertion order.
  (let [groups ["Cafe 😀" "Cafe 🧡" "Cafe 😁"]
        places (mapv (fn [[i group]]
                       {"id" (str "place:test:category-emoji:" i)
                        "name" (str "Cafe " i) "lat" 0 "lon" 0
                        "category_group" group})
                     (map-indexed vector groups))
        rows (mapv (fn [place]
                     ["cafe" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        expected ["Cafe 😀" "Cafe 😁" "Cafe 🧡"]]
    (is (= expected (:categories (catalog places rows))))
    (is (= expected (:categories (catalog (vec (reverse places)) (vec (reverse rows)))))
        "supplementary category order is independent of source order")))

(deftest synthetic-category-collation-equivalent-labels-keep-first-seen-order
  ;; Stable browser sorting preserves source order when canonical Unicode
  ;; spellings compare equal; category collection must not erase that order.
  (let [groups ["Café" "Café"]
        places (mapv (fn [[i group]]
                       {"id" (str "place:test:category-equivalent:" i)
                        "name" (str "Cafe " i) "lat" 0 "lon" 0
                        "category_group" group})
                     (map-indexed vector groups))
        rows (mapv (fn [place]
                     ["cafe" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)]
    (is (= groups (:categories (catalog places rows))))
    (is (= (vec (reverse groups))
           (:categories (catalog (vec (reverse places)) (vec (reverse rows)))))
        "collation-equivalent category labels retain first-seen order")))

(deftest mixed-case-accent-search-order-survives-category-projection
  ;; Category chip fixtures cover accent/case collation, but the renderer-facing
  ;; search projection must use the same secondary-accent then tertiary-case
  ;; weights. Keep a mixed-category fixture so filtering cannot mask that order.
  (let [places [{"id" "place:test:case-accent:upper-accent" "name" "Á tea"
                 "lat" 0 "lon" 0 "category_group" "Shopping"}
                {"id" "place:test:case-accent:lower" "name" "a tea"
                 "lat" 0 "lon" 0 "category_group" "Food & Drink"}
                {"id" "place:test:case-accent:upper" "name" "A tea"
                 "lat" 0 "lon" 0 "category_group" "Shopping"}
                {"id" "place:test:case-accent:lower-accent" "name" "á tea"
                 "lat" 0 "lon" 0 "category_group" "Food & Drink"}]
        rows (mapv (fn [place]
                     ["tea" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        results-for (fn [ps rs group]
                      (:results (view (assoc (catalog ps rs)
                                             :state {:tab "explore" :query "tea"
                                                     :category group}))))
        ids-for (fn [ps rs group]
                  (mapv #(get % "id") (results-for ps rs group)))
        expected ["place:test:case-accent:lower" "place:test:case-accent:upper"
                  "place:test:case-accent:lower-accent"
                  "place:test:case-accent:upper-accent"]]
    (is (= expected (ids-for places rows "")))
    (is (= ["place:test:case-accent:lower" "place:test:case-accent:lower-accent"]
           (ids-for places rows "Food & Drink"))
        "category projection preserves accent-before-case search ordering")
    (is (= expected
           (ids-for (vec (reverse places)) (vec (reverse rows)) ""))
        "distinct collation keys remain ordered when source insertion is reversed")))

(deftest canonical-equivalent-search-names-keep-source-order-through-category-projection
  ;; The browser collator treats composed/decomposed accents as equivalent.
  ;; Search sorting must therefore be stable, and category filtering must retain
  ;; that exact order rather than introduce an ID or normalization tie-break.
  (let [places [{"id" "place:test:canonical:z" "name" "Café tea" "lat" 0 "lon" 0
                 "category_group" "Shopping"}
                {"id" "place:test:canonical:a" "name" "Café tea" "lat" 0 "lon" 0
                 "category_group" "Food & Drink"}
                {"id" "place:test:canonical:m" "name" "Cafe tea" "lat" 0 "lon" 0
                 "category_group" "Shopping"}]
        rows (mapv (fn [place]
                     ["tea" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        results-for (fn [ps rs group]
                      (:results (view (assoc (catalog ps rs)
                                             :state {:tab "explore" :query "tea"
                                                     :category group}))))
        all-ids (mapv #(get % "id") (results-for places rows ""))
        food-ids (mapv #(get % "id") (results-for places rows "Food & Drink"))
        reversed-all (mapv #(get % "id")
                           (results-for (vec (reverse places)) (vec (reverse rows)) ""))]
    (is (= ["place:test:canonical:m" "place:test:canonical:z"
            "place:test:canonical:a"] all-ids)
        "canonical equivalents keep catalog order after the distinct Cafe name")
    (is (= ["place:test:canonical:a"] food-ids)
        "category projection retains the matching canonical-equivalent record")
    (is (= ["place:test:canonical:m" "place:test:canonical:a"
            "place:test:canonical:z"] reversed-all)
        "reversing source order reverses only the stable equivalent-name tie")))

(deftest unicode-space-search-order-matches-browser-collation
  ;; ICU orders separator variants as distinct variable weights, not by raw
  ;; Unicode code point. Keep an invisible format separator in the same boundary.
  (let [labels ["a\u00A0tea" "a tea" "a\u2007tea" "a\u202Ftea" "a\u2060tea" "a\u3000tea"]
        places (mapv (fn [i label]
                       {"id" (str "place:test:space:" i) "name" label
                        "lat" 0 "lon" 0 "category_group" "Shopping"})
                     (range) labels)
        rows (mapv (fn [place]
                     ["tea" "Shopping" "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        results (:results (view (assoc (catalog places rows)
                                       :state {:tab "explore" :query "tea" :category ""})))
        ids (mapv #(get % "id") results)
        reversed-results (:results (view (assoc (catalog (vec (reverse places))
                                                           (vec (reverse rows)))
                                                :state {:tab "explore" :query "tea" :category ""})))]
    (is (= ["place:test:space:1" "place:test:space:5" "place:test:space:0"
            "place:test:space:2" "place:test:space:3" "place:test:space:4"] ids)
        "Unicode space variants match the browser's localeCompare ordering")
    (is (= ids (mapv #(get % "id") reversed-results))
        "distinct Unicode space collation keys ignore catalog insertion order")))

(deftest unicode-space-category-chip-order-matches-browser-collation
  ;; Category chips share the same locale ordering as names. This separately
  ;; guards the category projection, including the zero-width format separator.
  (let [labels ["a\u00A0tea" "a tea" "a\u2007tea" "a\u202Ftea" "a\u2060tea" "a\u3000tea"]
        places (mapv (fn [i label]
                       {"id" (str "place:test:category-space:" i) "name" "Tea"
                        "lat" 0 "lon" 0 "category_group" label})
                     (range) labels)
        rows (mapv (fn [place]
                     ["tea" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        expected ["a tea" "a\u3000tea" "a\u00A0tea" "a\u2007tea" "a\u202Ftea" "a\u2060tea"]]
    (doseq [source [places (vec (reverse places))]]
      (let [source-rows (if (= source places) rows (vec (reverse rows)))
            actual (:categories (view (catalog source source-rows)))]
        (is (= expected actual)
            "category chip separator ordering matches browser localeCompare")))))

(deftest newly-mapped-symbol-search-order-matches-browser
  ;; Keep the symbols added to the fallback collation table covered in the
  ;; renderer-facing search projection, not only in category-chip sorting.
  (let [labels ["A‰ tea" "A• tea" "A※ tea" "A^ tea" "A° tea"
                "A© tea" "A← tea" "A→ tea" "A+ tea"]
        places (mapv (fn [[i label]]
                       {"id" (str "place:test:mapped-symbol:" i) "name" label
                        "lat" 0 "lon" 0 "category_group" "Food & Drink"})
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["tea" "Food & Drink" "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        ids-for (fn [ps rs]
                  (mapv #(get % "id")
                        (:results (view (assoc (catalog ps rs)
                                               :state {:tab "explore" :query "tea"
                                                       :category ""})))))]
    (is (= (mapv #(str "place:test:mapped-symbol:" %) (range 9))
           (ids-for places rows))
        "mapped punctuation weights follow the captured browser order")
    (is (= (ids-for places rows)
           (ids-for (vec (reverse places)) (vec (reverse rows))))
        "mapped-symbol search order is independent of source catalog order")))

(deftest mixed-variable-symbol-search-order-matches-browser
  ;; Verify the renderer-facing ordering across punctuation families rather
  ;; than only within the recently added symbol run above.
  (let [labels ["Tea~shop" "Tea-shop" "Tea_shop" "Tea shop" "Tea/shop"
                "Tea:shop" "Tea;shop" "Tea,shop" "Tea.shop" "Tea+shop"]
        places (mapv (fn [[i label]]
                       {"id" (str "place:test:mixed-variable:" i) "name" label
                        "lat" 0 "lon" 0 "category_group" "Food & Drink"})
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["shop" "Food & Drink" "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        ids-for (fn [ps rs]
                  (mapv #(get % "id")
                        (:results (view (assoc (catalog ps rs)
                                               :state {:tab "explore" :query "shop"
                                                       :category ""})))))]
    (is (= ["place:test:mixed-variable:3" "place:test:mixed-variable:2"
            "place:test:mixed-variable:1" "place:test:mixed-variable:6"
            "place:test:mixed-variable:5" "place:test:mixed-variable:7"
            "place:test:mixed-variable:8" "place:test:mixed-variable:4"
            "place:test:mixed-variable:9" "place:test:mixed-variable:0"]
           (ids-for places rows))
        "mixed punctuation follows captured browser localeCompare order")
    (is (= (ids-for places rows)
           (ids-for (vec (reverse places)) (vec (reverse rows))))
        "mixed punctuation ordering is independent of source catalog order")))

(deftest interleaved-category-caps-keep-independent-name-order
  ;; Interleave two categories in source order so each category's own first-80
  ;; window must be rebuilt from canonical name order, not source order or the
  ;; global first-80 slice.
  (let [places (mapv (fn [i]
                       {"id" (str "place:test:interleaved:" i)
                        "name" (format "Tea place %03d" i)
                        "lat" 0 "lon" 0
                        "category_group" (if (even? i) "Food & Drink" "Shopping")})
                     (range 170))
        rows (mapv (fn [place]
                     ["tea" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        state-for (fn [group]
                    (view (assoc (catalog places rows)
                                 :state {:tab "explore" :query "tea"
                                         :category group})))
        food-ids (mapv #(get % "id") (:results (state-for "Food & Drink")))
        shopping-ids (mapv #(get % "id") (:results (state-for "Shopping")))]
    (is (= 80 (count food-ids)) "food category has its own capped window")
    (is (= 80 (count shopping-ids)) "shopping category has its own capped window")
    (is (= (mapv #(str "place:test:interleaved:" (* 2 %)) (range 80)) food-ids)
        "food results are the ordered first 80 even-numbered records")
    (is (= (mapv #(str "place:test:interleaved:" (inc (* 2 %))) (range 80)) shopping-ids)
        "shopping results are the ordered first 80 odd-numbered records")))

(deftest interleaved-category-caps-keep-multiword-search-order
  ;; Combine multiword matching with independently capped category projections:
  ;; each category must get its own first-80 window from the ordered matches.
  (let [places (mapv (fn [i]
                       {"id" (str "place:test:interleaved-query:" i)
                        "name" (format "Tea place %03d bank" i)
                        "lat" 0 "lon" 0
                        "category_group" (if (even? i) "Food & Drink" "Shopping")})
                     (range 170))
        rows (mapv (fn [place]
                     ["bank tea" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        result-ids (fn [query group]
                     (mapv #(get % "id")
                           (:results (view (assoc (catalog places rows)
                                                  :state {:tab "explore" :query query
                                                          :category group})))))]
    (doseq [[group multiplier offset] [["Food & Drink" 2 0] ["Shopping" 2 1]]]
      (let [expected (mapv #(str "place:test:interleaved-query:" (+ offset (* multiplier %)))
                           (range 80))]
        (is (= expected (result-ids "bank tea" group))
            (str group " multiword search has its independent ordered cap"))))))

(deftest interleaved-category-caps-are-stable-for-normalized-multiword-queries
  ;; Equivalent whitespace-normalized multiword queries must preserve each
  ;; independently capped category window. Synthetic rows interleave categories
  ;; so the assertions exercise ordering at the real 80-result cap.
  (let [places (mapv (fn [i]
                       {"id" (str "place:test:normalized-cap:" i)
                        "name" (format "Tea place %03d bank" i)
                        "lat" 0 "lon" 0
                        "category_group" (if (even? i) "Food & Drink" "Shopping")})
                     (range 170))
        rows (mapv (fn [place]
                     ["bank tea" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        result-ids (fn [query group]
                     (mapv #(get % "id")
                           (:results (view (assoc (catalog places rows)
                                                  :state {:tab "explore" :query query
                                                          :category group})))))]
    (doseq [group ["Food & Drink" "Shopping" ""]]
      (let [canonical (result-ids "bank tea" group)
            normalized (result-ids "  bank tea  " group)]
        (is (= 80 (count canonical)) (str (pr-str group) " has an independent capped window"))
        (is (= canonical normalized)
            (str (pr-str group) " preserves exact order after query whitespace normalization"))))))

(deftest canonical-equivalent-name-ties-remain-stable-at-result-cap
  ;; Canonically equivalent spellings compare equal under browser localeCompare.
  ;; Preserve their catalog order even when the ordered search window is capped.
  (let [places (mapv (fn [i]
                       {"id" (str "place:test:canonical-cap:" i)
                        "name" (if (even? i) "Café tea" "Café tea")
                        "lat" 0 "lon" 0
                        "category_group" (if (even? i) "Food & Drink" "Shopping")})
                     (range 170))
        rows (mapv (fn [place]
                     ["tea" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        ids-for (fn [ps rs group]
                  (mapv #(get % "id")
                        (:results (view (assoc (catalog ps rs)
                                               :state {:tab "explore" :query "tea"
                                                       :category group})))))]
    (doseq [[group stride offset] [["" 1 0]
                                   ["Food & Drink" 2 0]
                                   ["Shopping" 2 1]]]
      (let [expected (mapv #(str "place:test:canonical-cap:" (+ offset (* stride %)))
                           (range 80))]
        (is (= expected (ids-for places rows group))
            (str (pr-str group) " retains source order across equivalent names at cap"))
        (let [reversed-expected (->> (range 169 -1 -1)
                                     (filter #(or (= group "")
                                                  (= group (if (even? %) "Food & Drink" "Shopping"))))
                                     (take 80)
                                     (mapv #(str "place:test:canonical-cap:" %)))]
          (is (= reversed-expected
                 (ids-for (vec (reverse places)) (vec (reverse rows)) group))
              (str (pr-str group) " reverses only the stable equivalent-name tie")))))))

(deftest unknown-symbol-name-order-is-distinct-and-source-order-independent
  ;; Unmapped Unicode symbols retain distinct fallback weights rather than
  ;; collapsing into one stable-sort tie when catalog input order changes.
  (let [labels ["A😀B" "A🛰B" "A🧭B" "A🪐B"]
        make-place (fn [i label]
                     {"id" (str "place:test:unicode-fallback:" i) "name" label
                      "lat" 0 "lon" 0 "category_group" "Food & Drink"})
        places (mapv (fn [[i label]] (make-place i label))
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        ordered-names (fn [ps rs]
                        (mapv #(get % "name")
                              (:results (view (assoc (catalog ps rs)
                                                     :state {:tab "explore" :query ""
                                                             :category ""})))))]
    (is (= 4 (count (set (ordered-names places rows))))
        "distinct unsupported symbols remain distinct search sort keys")
    (is (= (ordered-names places rows)
           (ordered-names (vec (reverse places)) (vec (reverse rows))))
        "unknown-symbol search ordering does not depend on source catalog order")))

(deftest synthetic-currency-symbol-order-matches-browser-localecompare
  ;; Keep the ICU order for previously unmapped currency symbols explicit;
  ;; native fallback weights must remain distinct and source-order independent.
  (let [labels ["A©B" "A®B" "A¤B" "A¢B" "A£B" "A¥B" "A₡B" "A₦B"
                "A₩B" "A₪B" "A₫B" "A₭B" "A₮B" "A₱B" "A₲B" "A₴B"
                "A₸B" "A₹B" "A₺B" "A₼B" "A₽B" "A₾B" "A₿B" "A™B"]
        make-place (fn [i group]
                     {"id" (str "place:test:currency:" i) "name" group
                      "lat" 0 "lon" 0 "category_group" group})
        places (mapv (fn [[i label]] (make-place i label))
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        search-names (fn [places rows]
                       (mapv #(get % "name")
                             (:results (view (assoc (catalog places rows)
                                                    :state {:tab "explore" :query ""
                                                            :category ""})))))]
    (is (= labels (:categories (catalog places rows))))
    (is (= labels
           (:categories (catalog (vec (reverse places)) (vec (reverse rows)))))
        "currency category ordering does not depend on source catalog order")
    (is (= labels (search-names places rows))
        "place search uses the same currency-symbol collation as the browser")
    (is (= labels (search-names (vec (reverse places)) (vec (reverse rows))))
        "currency place ordering does not depend on source catalog order")))

(deftest synthetic-digit-name-order-matches-browser-localecompare
  ;; Default localeCompare is lexical here, not numeric: "10" precedes "2".
  (let [labels ["2 cafe" "A cafe" "10 cafe"]
        places (mapv (fn [[i label]]
                       {"id" (str "place:test:digit-order:" i) "name" label
                        "lat" 0 "lon" 0 "category_group" "Food & Drink"})
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["cafe" "Food & Drink" "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        search-names (fn [ps rs]
                       (mapv #(get % "name")
                             (:results (view (assoc (catalog ps rs)
                                                    :state {:tab "explore" :query "cafe"
                                                            :category ""})))))]
    (is (= ["10 cafe" "2 cafe" "A cafe"] (search-names places rows)))
    (is (= (search-names places rows)
           (search-names (vec (reverse places)) (vec (reverse rows))))
        "digit-leading search names have canonical order independent of source order")))

(deftest synthetic-sharp-s-search-order-matches-browser-localecompare
  ;; ICU expands sharp-s at a different collation level than plain `ss`;
  ;; preserve the browser order and prove catalog insertion order cannot mask it.
  (let [labels ["ß cafe" "ss cafe"]
        places (mapv (fn [[i label]]
                       {"id" (str "place:test:sharp-s:" i) "name" label
                        "lat" 0 "lon" 0 "category_group" "Food & Drink"})
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["cafe" "Food & Drink" "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        search-names (fn [ps rs]
                       (mapv #(get % "name")
                             (:results (view (assoc (catalog ps rs)
                                                    :state {:tab "explore" :query "cafe"
                                                            :category ""})))))]
    (is (= ["ss cafe" "ß cafe"] (search-names places rows)))
    (is (= ["ss cafe" "ß cafe"]
           (search-names (vec (reverse places)) (vec (reverse rows))))
        "sharp-s search order is stable across catalog insertion order")))

(deftest synthetic-sharp-s-category-order-matches-browser-localecompare
  ;; Category chips share the browser name collation used for results: plain
  ;; `ss` sorts before sharp-s, regardless of catalog insertion order.
  (let [labels ["ß cafes" "ss cafes"]
        places (mapv (fn [[i label]]
                       {"id" (str "place:test:sharp-s-category:" i) "name" label
                        "lat" 0 "lon" 0 "category_group" label})
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        expected ["ss cafes" "ß cafes"]]
    (is (= expected (:categories (catalog places rows))))
    (is (= expected
           (:categories (catalog (vec (reverse places)) (vec (reverse rows)))))
        "sharp-s category chip order is stable across catalog insertion order")))

(deftest synthetic-digit-category-order-matches-browser-localecompare
  ;; Category labels use the same lexical (not numeric) collation after curated
  ;; groups: "10" precedes "2", and source order must not affect the chips.
  (let [labels ["2 Cafe" "A Cafe" "Food & Drink" "10 Cafe"]
        places (mapv (fn [[i label]]
                       {"id" (str "place:test:digit-category:" i) "name" label
                        "lat" 0 "lon" 0 "category_group" label})
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        expected ["Food & Drink" "10 Cafe" "2 Cafe" "A Cafe"]]
    (is (= expected (:categories (catalog places rows))))
    (is (= expected
           (:categories (catalog (vec (reverse places)) (vec (reverse rows)))))
        "digit-led category labels have canonical order independent of source order")))

(deftest digit-leading-search-order-survives-category-projection
  ;; Combine the lexical digit-leading localeCompare boundary with category
  ;; filtering: the visible chip result must be an ordered projection, not a
  ;; newly sorted subset.
  (let [labels ["2 cafe" "A cafe" "10 cafe"]
        groups ["Shopping" "Food & Drink" "Food & Drink"]
        places (mapv (fn [[i label group]]
                       {"id" (str "place:test:digit-projection:" i) "name" label
                        "lat" 0 "lon" 0 "category_group" group})
                     (map vector (range) labels groups))
        rows (mapv (fn [place]
                     ["cafe" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        results-for (fn [group]
                      (mapv #(get % "name")
                            (:results (view (assoc (catalog places rows)
                                                   :state {:tab "explore" :query "cafe"
                                                           :category group})))))]
    (is (= ["10 cafe" "2 cafe" "A cafe"] (results-for "")))
    (is (= ["10 cafe" "A cafe"] (results-for "Food & Drink"))
        "category projection preserves lexical digit-leading search order")))

(deftest punctuation-search-order-survives-category-projection
  ;; The browser's punctuation-sensitive name collation must remain intact
  ;; when a category filters a query result, including after source reversal.
  (let [labels ["A-best cafe" "A|X cafe" "A Cup Of Tea cafe" "Abacus cafe"]
        groups ["Shopping" "Food & Drink" "Food & Drink" "Shopping"]
        places (mapv (fn [[i label group]]
                       {"id" (str "place:test:punctuation-projection:" i)
                        "name" label "lat" 0 "lon" 0 "category_group" group})
                     (map vector (range) labels groups))
        rows (mapv (fn [place]
                     ["cafe" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        names-for (fn [ps rs group]
                    (mapv #(get % "name")
                          (:results (view (assoc (catalog ps rs)
                                                 :state {:tab "explore" :query "cafe"
                                                         :category group})))))]
    (is (= ["A Cup Of Tea cafe" "A-best cafe" "A|X cafe" "Abacus cafe"]
           (names-for places rows "")))
    (is (= ["A Cup Of Tea cafe" "A|X cafe"]
           (names-for places rows "Food & Drink")))
    (is (= (names-for places rows "Food & Drink")
           (names-for (vec (reverse places)) (vec (reverse rows)) "Food & Drink"))
        "filtered punctuation order is independent of catalog source order")))

(deftest mixed-punctuation-and-currency-order-survives-category-projection
  ;; Exercise category projection with both punctuation and currency symbols
  ;; in the renderer-facing search order.
  (let [labels ["A£ cafe" "A-best cafe" "A¢ cafe" "A Cup cafe" "A|X cafe" "A¥ cafe"]
        groups ["Shopping" "Food & Drink" "Shopping" "Food & Drink" "Food & Drink" "Shopping"]
        places (mapv (fn [[i label group]]
                       {"id" (str "place:test:mixed-variable:" i)
                        "name" label "lat" 0 "lon" 0 "category_group" group})
                     (map vector (range) labels groups))
        rows (mapv (fn [place]
                     ["cafe" (get place "category_group") "" "" (get place "id")]) places)
        group-by-name (zipmap labels groups)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        names-for (fn [ps rs group]
                    (mapv #(get % "name")
                          (:results (view (assoc (catalog ps rs)
                                                 :state {:tab "explore" :query "cafe"
                                                         :category group})))))]
    (let [all-names (names-for places rows "")
          expected (filterv #(= "Food & Drink" (group-by-name %)) all-names)
          filtered (names-for places rows "Food & Drink")]
      (is (= ["A Cup cafe" "A-best cafe" "A|X cafe" "A¢ cafe" "A£ cafe" "A¥ cafe"]
             all-names)
          "mixed-symbol search ordering matches the captured browser localeCompare oracle")
      (is (= expected filtered)
          "category projection retains the mixed-symbol search order")
      (is (= filtered
             (names-for (vec (reverse places)) (vec (reverse rows)) "Food & Drink"))
          "mixed-variable category projection is independent of catalog insertion order"))))

(deftest leading-and-trailing-punctuation-search-order-matches-browser
  ;; Browser localeCompare treats punctuation at either edge as a real
  ;; collation weight: leading space precedes hyphen, and the bare name precedes
  ;; trailing space/hyphen. Keep both search and category-chip projections pinned.
  (let [labels ["-Tea" " Tea" "Tea" "Tea-" "Tea "]
        places (mapv (fn [[i label]]
                       {"id" (str "place:test:edge-punctuation:" i) "name" label
                        "lat" 0 "lon" 0 "category_group" label})
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["tea" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        expected [" Tea" "-Tea" "Tea" "Tea " "Tea-"]
        names-for (fn [ps rs]
                    (mapv #(get % "name")
                          (:results (view (assoc (catalog ps rs)
                                                 :state {:tab "explore" :query "tea"
                                                         :category ""})))))]
    (is (= expected (:categories (catalog places rows))))
    (is (= expected (names-for places rows)))
    (is (= expected (names-for (vec (reverse places)) (vec (reverse rows))))
        "edge punctuation ordering is independent of source catalog order")))

(deftest accent-and-case-search-order-matches-browser-localecompare
  ;; Captured from the source runtime's default localeCompare: accent weights
  ;; are evaluated before tertiary case weights, with stable ties preserved.
  (let [labels ["cafe" "Café" "Cafe" "café" "CAFÉ" "cafè"]
        expected ["cafe" "Cafe" "café" "Café" "CAFÉ" "cafè"]
        places (mapv (fn [[i label]]
                       {"id" (str "place:test:accent-case:" i) "name" label
                        "lat" 0 "lon" 0 "category_group" "Food & Drink"})
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["cafe" "Food & Drink" "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        names-for (fn [ps rs]
                    (mapv #(get % "name")
                          (:results (view (assoc (catalog ps rs)
                                                 :state {:tab "explore" :query "cafe"
                                                         :category ""})))))]
    (is (= expected (names-for places rows))
        "search order matches accent-secondary, case-tertiary browser collation")
    (is (= expected (names-for (vec (reverse places)) (vec (reverse rows))))
        "accent and case ordering is independent of catalog insertion order")))

(deftest accent-and-case-category-order-matches-browser-localecompare
  ;; Category chips use the same accent-secondary, case-tertiary ordering as
  ;; place names, regardless of source catalog order.
  (let [labels ["cafe" "Café" "Cafe" "café" "CAFÉ" "cafè"]
        expected ["cafe" "Cafe" "café" "Café" "CAFÉ" "cafè"]
        places (mapv (fn [[i label]]
                       {"id" (str "place:test:accent-category:" i) "name" label
                        "lat" 0 "lon" 0 "category_group" label})
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)]
    (is (= expected (:categories (catalog places rows))))
    (is (= expected
           (:categories (catalog (vec (reverse places)) (vec (reverse rows)))))
        "accent and case chip order is independent of catalog insertion order")))

(deftest extended-latin-combining-mark-order-matches-browser
  ;; Captured from Node's default localeCompare. Keep this representative Latin
  ;; secondary-weight sequence explicit so unhandled marks cannot silently fall
  ;; back to Unicode code-point order.
  (let [labels ["A\u0301" "A\u0300" "A\u0302" "A\u0303" "A\u0304"
                "A\u0306" "A\u0307" "A\u0308" "A\u030A" "A\u030B"
                "A\u030C" "A\u0327" "A\u0328" "A\u0323" "A\u0331"]
        expected ["A\u0301" "A\u0300" "A\u0306" "A\u0302" "A\u030C"
                  "A\u030A" "A\u0308" "A\u030B" "A\u0303" "A\u0307"
                  "A\u0327" "A\u0328" "A\u0304" "A\u0323" "A\u0331"]
        name-key (var-get #'datom.maps.android-core/name-key)]
    (is (= expected (vec (sort-by name-key labels))))))

(deftest extended-latin-combining-mark-category-order-matches-browser
  ;; Exercise the captured combining-mark order through the public category
  ;; projection as well as the direct name-key fixture above.
  (let [labels ["A\u0301" "A\u0300" "A\u0302" "A\u0303" "A\u0304"
                "A\u0306" "A\u0307" "A\u0308" "A\u030A" "A\u030B"
                "A\u030C" "A\u0327" "A\u0328" "A\u0323" "A\u0331"]
        expected ["A\u0301" "A\u0300" "A\u0306" "A\u0302" "A\u030C"
                  "A\u030A" "A\u0308" "A\u030B" "A\u0303" "A\u0307"
                  "A\u0327" "A\u0328" "A\u0304" "A\u0323" "A\u0331"]
        places (mapv (fn [[i label]]
                       {"id" (str "place:test:combining-category:" i) "name" label
                        "lat" 0 "lon" 0 "category_group" label})
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)]
    (is (= expected (:categories (catalog places rows)))
        "combining-mark category chips match the captured browser collation")
    (is (= expected (:categories (catalog (vec (reverse places)) (vec (reverse rows)))))
        "combining-mark chip order is independent of catalog insertion order")))

(deftest collation-equivalent-category-labels-preserve-source-order
  ;; The web's stable sort keeps distinct category labels in first-seen order
  ;; when localeCompare considers their composed/decomposed spellings equal.
  (let [labels ["Café" "Cafe\u0301"]
        places (mapv (fn [[i label]]
                       {"id" (str "place:test:equivalent-category:" i) "name" label
                        "lat" 0 "lon" 0 "category_group" label})
                     (map-indexed vector labels))
        rows (mapv (fn [place]
                     ["" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)]
    (is (= labels (:categories (catalog places rows)))
        "equivalent category labels retain first-seen order")
    (is (= (vec (reverse labels))
           (:categories (catalog (vec (reverse places)) (vec (reverse rows)))))
        "equivalent category labels follow reversed source order")))

(deftest sharp-s-case-and-accent-search-order-matches-browser-localecompare
  ;; Captured from the source runtime's default localeCompare. Extend the sharp-S
  ;; fixture across case and accent weights, then verify category projection too.
  (let [labels ["ß cafe" "ss cafe" "ẞ cafe" "SS cafe" "sS cafe" "ẞ Café" "ss Café"]
        groups ["Shopping" "Food & Drink" "Shopping" "Food & Drink"
                "Shopping" "Food & Drink" "Shopping"]
        places (mapv (fn [[i label group]]
                       {"id" (str "place:test:sharp-s-case:" i) "name" label
                        "lat" 0 "lon" 0 "category_group" group})
                     (map vector (range) labels groups))
        rows (mapv (fn [place]
                     ["cafe" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        names-for (fn [ps rs group]
                    (mapv #(get % "name")
                          (:results (view (assoc (catalog ps rs)
                                                 :state {:tab "explore" :query "cafe"
                                                         :category group})))))]
    (is (= ["ss cafe" "sS cafe" "SS cafe" "ss Café" "ß cafe" "ẞ cafe" "ẞ Café"]
           (names-for places rows ""))
        "search follows browser sharp-S expansion, accent, and case ordering")
    (is (= ["ss cafe" "SS cafe" "ẞ Café"]
           (names-for places rows "Food & Drink"))
        "category projection preserves the combined collation ordering")
    (is (= (names-for places rows "")
           (names-for (vec (reverse places)) (vec (reverse rows)) ""))
        "distinct sharp-S collation weights do not depend on source order")))

(deftest latin-ligature-search-order-matches-browser-collation
  ;; Browser collation expands common Latin ligatures at the primary level.
  ;; Keep the search projection aligned with ordinary spellings and verify that
  ;; category filtering preserves that order, even when catalog input reverses.
  (let [labels ["ﬀ tea" "ff tea" "ﬁ tea" "fi tea" "ﬂ tea" "fl tea"]
        groups ["Shopping" "Food & Drink" "Shopping" "Food & Drink"
                "Shopping" "Food & Drink"]
        places (mapv (fn [[i label group]]
                       {"id" (str "place:test:latin-ligature:" i) "name" label
                        "lat" 0 "lon" 0 "category_group" group})
                     (map vector (range) labels groups))
        rows (mapv (fn [place]
                     ["tea" (get place "category_group") "" "" (get place "id")]) places)
        catalog (var-get #'datom.maps.android-core/catalog)
        view (var-get #'datom.maps.android-core/view)
        names-for (fn [ps rs group]
                    (mapv #(get % "name")
                          (:results (view (assoc (catalog ps rs)
                                                 :state {:tab "explore" :query "tea"
                                                         :category group})))))]
    (is (= ["ff tea" "ﬀ tea" "fi tea" "ﬁ tea" "fl tea" "ﬂ tea"]
           (names-for places rows ""))
        "Latin ligature expansions follow browser collation order")
    (is (= ["ff tea" "fi tea" "fl tea"] (names-for places rows "Food & Drink"))
        "category projection keeps plain-spelling entries in canonical order")
    (is (= ["ﬀ tea" "ﬁ tea" "ﬂ tea"] (names-for places rows "Shopping"))
        "category projection keeps ligature entries in canonical order")
    (is (= (names-for places rows "")
           (names-for (vec (reverse places)) (vec (reverse rows)) ""))
        "ligature order is independent of catalog source order")
    (is (= (names-for places rows "Shopping")
           (names-for (vec (reverse places)) (vec (reverse rows)) "Shopping"))
        "category filtering retains ligature ordering after catalog reversal")
    ;; Search normalization (trim/case/accent folding) must not disturb the
    ;; name-collation tie-break that orders plain spellings before ligatures.
    (doseq [query ["tea" "  TEA  " "TÉA"]
            group ["" "Food & Drink" "Shopping"]]
      (is (= (names-for places rows group)
             (mapv #(get % "name")
                   (:results (view (assoc (catalog places rows)
                                          :state {:tab "explore" :query query
                                                  :category group})))))
          (str (pr-str query) " preserves " (pr-str group)
               " ligature search ordering")))))

(defn -main [& _]
  (let [{:keys [fail error]} (run-tests 'datom.maps.android-core-test)]
    (System/exit (if (zero? (+ fail error)) 0 1))))
