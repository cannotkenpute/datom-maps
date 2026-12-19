(ns datom.maps.mobile.state
  (:require [clojure.data.json :as json] [clojure.string :as str]
            [datom.maps.mobile.catalog :as catalog] [datom.maps.mobile.search :as search]
            [datom.maps.mobile.contributions :as contributions]))
(def initial {:search_query "" :recent_searches [] :saved_ids [] :open_now false :map_layer "standard"
              :view_mode "map" :active_category "All categories" :active_tab "explore"
              :map {:center catalog/default-center :zoom 2} :selected_place_id nil
              :place_sheet {:visible false :detent "compact"} :you_sheet {:visible false}
              :settings_sheet {:visible false}
              :settings {:distance_unit "mi" :auto_center true :haptics true :show_atls_badge true}
              :contribute_sheet {:visible false :errors [] :status nil :rating nil :text "" :photo nil} :effects []})
(defn- remember [s value]
  (let [q (str/trim (str (or value "")))]
    (if (str/blank? q) s (update s :recent_searches #(vec (take 10 (cons q (remove #{q} %))))))))
(defn reduce-state [s event places]
  (let [type (get event "type") value (get event "value") id (get event "id")]
    (case type
      "search" (assoc s :search_query (or value ""))
      "search-submit" (remember (assoc s :search_query (or value (:search_query s) "")) value)
      "sync-places" (let [incoming (get event "places")
                          lat (get event "lat") lng (get event "lng") zoom (get event "zoom")
                          s1 (if (and (number? lat) (number? lng) (number? zoom))
                               (assoc s :map {:center {:lat lat :lng lng} :zoom (max 1 (min 22 zoom))})
                               s)]
                      (if (and (vector? incoming) (every? #(and (map? %) (string? (get % "id"))) incoming)
                               (seq incoming))
                        (assoc s1 :synced_places (->> (concat (or (:synced_places s1) places) incoming)
                                                      (reduce (fn [m p] (assoc m (get p "id") p)) {}) vals vec)) s1))
      "clear-recents" (assoc s :recent_searches [])
      "map-camera" (let [lat (get event "lat") lng (get event "lng") zoom (get event "zoom")]
                     (if (and (number? lat) (number? lng) (number? zoom))
                       (assoc s :map {:center {:lat lat :lng lng} :zoom (max 1 (min 22 zoom))}) s))
      "view-mode" (if (contains? #{"map" "list"} value) (assoc s :view_mode value) s)
      "category" (assoc s :active_category value)
      "open-now" (update s :open_now not)
      "map-layer" (if (contains? #{"standard" "humanitarian" "cycle"} value) (assoc s :map_layer value) s)
      "tab" (-> s (assoc :active_tab value) (assoc :you_sheet {:visible (= value "you")}) (assoc :settings_sheet {:visible false}) (assoc :contribute_sheet {:visible (= value "contribute") :errors [] :status nil}))
      "settings" (assoc s :settings_sheet {:visible (not= value "close")} :you_sheet {:visible false} :contribute_sheet {:visible false :errors [] :status nil})
      "settings-update" (let [cur (or (:settings s) {:distance_unit "mi" :auto_center true :haptics true :show_atls_badge true})
                              u (get event "distance_unit")
                              ac (get event "auto_center")
                              hp (get event "haptics")
                              ab (get event "show_atls_badge")]
                          (assoc s :settings
                                 (cond-> cur
                                   (contains? #{"mi" "km"} u) (assoc :distance_unit u)
                                   (boolean? ac) (assoc :auto_center ac)
                                   (boolean? hp) (assoc :haptics hp)
                                   (boolean? ab) (assoc :show_atls_badge ab))))
      "select-place" (if (catalog/by-id places id) (-> s (assoc :selected_place_id id :place_sheet {:visible true :detent "compact"}) (remember (get (catalog/by-id places id) "name"))) s)
      "toggle-save" (if (catalog/by-id places id) (update s :saved_ids (fn [ids] (let [ids (vec (or ids []))] (if (some #{id} ids) (vec (remove #{id} ids)) (conj ids id))))) s)
      "dismiss-place" (assoc s :selected_place_id nil :place_sheet {:visible false :detent "compact"})
      "detent" (if (contains? #{"compact" "expanded"} value) (assoc-in s [:place_sheet :detent] value) s)
      "rating" (if (and (integer? value) (<= 1 value 5)) (assoc-in s [:contribute_sheet :rating] value) s)
      "review" (assoc-in s [:contribute_sheet :text] (or value ""))
      "photo" (assoc-in s [:contribute_sheet :photo] value)
      "open-directions" (update s :effects conj [:open-url (str "https://maps.google.com/?q=" (get (catalog/by-id places id) "lat") "," (or (get (catalog/by-id places id) "lng") (get (catalog/by-id places id) "lon")))])
      "open-contact" (let [p (catalog/by-id places id) phone (get p "phone") website (get p "website") kind (get event "value")]
                       (if (and p (or phone website)) (update s :effects conj [:open-url (if (and phone (not= kind "website")) (str "tel:" (str/replace phone #"[^+0-9]" "")) (str "https://" (str/replace website #"^https?://" "")))]) s))
      "share" (update s :effects conj [:share-text (str "Check out " (get (catalog/by-id places (or id (:selected_place_id s))) "name" "this place"))])
      "pick-photo" (update s :effects conj [:pick-photo])
      "request-location" (update s :effects conj [:request-location])
      "deep-link" (if-let [pid (catalog/deep-link-id value)] (reduce-state s {"type" "select-place" "id" pid} places) s)
      s)))
(defn- radians [n] (* n (/ Math/PI 180.0)))
(defn- distance-m [a b]
  (let [lat1 (radians (double (:lat a))) lat2 (radians (double (:lat b)))
        dlat (- lat2 lat1) dlon (radians (- (double (:lng b)) (double (:lng a))))
        h (+ (Math/pow (Math/sin (/ dlat 2)) 2) (* (Math/cos lat1) (Math/cos lat2) (Math/pow (Math/sin (/ dlon 2)) 2)))]
    (* 6371000.0 2 (Math/asin (Math/sqrt h)))))
(defn- open-now? [p]
  (let [status (str/lower-case (str (or (get p "status") ""))) hours (get p "opening_hours")]
    (or (contains? #{"open" "opening_now" "open now"} status)
        (true? (get p "open_now"))
        (and (map? hours) (true? (or (get hours "open_now") (get hours "open"))))
        (and (string? hours) (not (str/blank? hours))))))
(defn view-model [s places contributions wallet]
  (let [cat (:active_category s) q (:search_query s)
        res (search/matching places [] {:query q :category cat})
        matched (cond-> (:places res) (:open_now s) (->> (filter open-now?)))
        ;; the place's datom provenance (`served_by`: the node holding the shard
        ;; of the segment its datom lives in) comes from the live query
        ;; (`sync-places` -> :synced_places), not the static places list.
        synced-by-id (into {} (map (fn [p] [(get p "id") p])) (:synced_places s))
        selected (when-let [p (catalog/by-id places (:selected_place_id s))]
                   (let [sy (get synced-by-id (get p "id"))
                         sb (get sy "served_by")
                         seg (get sy "segment")]
                     (cond-> p
                       sb (assoc "served_by" sb)
                       (and seg (not (get p "segment"))) (assoc "segment" seg))))
        center (or (get-in s [:map :center]) (catalog/center places))
        near-markers (let [ms (if (> (count matched) 350)
                                (take 350 (sort-by (fn [p]
                                                     (let [la (double (or (get p "lat") 0))
                                                           lo (double (or (get p "lng") (get p "lon") 0))
                                                           dla (- la (double (:lat center)))
                                                           dlo (- lo (double (:lng center)))]
                                                       (+ (* dla dla) (* dlo dlo))))
                                                   matched))
                                matched)]
                       (mapv (fn [p] {:id (get p "id") :lat (get p "lat") :lng (or (get p "lng") (get p "lon")) :name (get p "name")}) ms))
        markers near-markers
        zoom (get-in s [:map :zoom] 13)
        area-matched (if (and (number? zoom) (>= zoom 4) (number? (:lat center)) (number? (:lng center)))
                       (let [max-m (if (>= zoom 11) 25000.0 80000.0)]
                         (->> matched
                              (keep (fn [p]
                                      (let [la (get p "lat") lo (or (get p "lng") (get p "lon"))]
                                        (when (and (number? la) (number? lo))
                                          (let [dm (distance-m center {:lat la :lng lo})]
                                            (when (<= dm max-m) [dm p]))))))
                              (sort-by first)
                              (map second)))
                       matched)
        search-results (if (str/blank? q) [] (mapv (fn [p] {:id (get p "id") :name (get p "name") :category (or (get p "category_group") (get p "category") "") :address (or (get p "address") "") :lat (get p "lat") :lng (or (get p "lng") (get p "lon"))}) (take 25 area-matched)))
        d (when (and selected (number? (get selected "lat")) (number? (or (get selected "lng") (get selected "lon")))) (distance-m center {:lat (get selected "lat") :lng (or (get selected "lng") (get selected "lon"))}))
        approved (if selected (contributions/read-for-place contributions (get selected "id")) [])
        ratings (keep :rating approved) n (count ratings)
        saved (vec (filter #(contains? (set (:saved_ids s)) (get % "id")) places))]
    {:top_bar {:search_query q :recent_searches (:recent_searches s) :view_mode (:view_mode s) :active_category cat :categories (catalog/categories places) :search_results search-results :open_now (:open_now s) :map_layer (:map_layer s) :map_layers ["standard" "humanitarian" "cycle"] :profile_badge (if (= "connected" (:mode wallet)) "connected" "guest")}
     :map {:center center :zoom (get-in s [:map :zoom] 13) :markers markers :clusters [] :selected_place_id (:selected_place_id s) :layer (:map_layer s)}
     :bottom_bar {:active_tab (:active_tab s)}
     :place_sheet (merge (:place_sheet s) {:place selected :saved (boolean (and selected (some #{(get selected "id")} (:saved_ids s)))) :distance_meters d :walk_minutes (when d (long (Math/ceil (/ d 80.0)))) :drive_minutes (when d (long (Math/ceil (/ d 500.0)))) :rating_summary {:count n :average (when (pos? n) (/ (reduce + ratings) (double n)))} :actions {:directions (boolean selected) :share (boolean selected) :save (boolean selected) :contribute true :phone (boolean (seq (get selected "phone"))) :website (boolean (seq (get selected "website")))} :contributions approved})
     :you_sheet (merge {:validation_errors []} (:you_sheet s) {:wallet wallet :saved_ids (:saved_ids s) :saved_places saved :user_stats {:saved (count (:saved_ids s)) :recent (count (:recent_searches s)) :contributions (count contributions)}})
     :settings (or (:settings s) {:distance_unit "mi" :auto_center true :haptics true :show_atls_badge true})
     :settings_sheet (merge {:visible false} (:settings_sheet s) {:wallet wallet :settings (or (:settings s) {:distance_unit "mi" :auto_center true :haptics true :show_atls_badge true})})
     :contribute_sheet (dissoc (:contribute_sheet s) :photo) :effects (:effects s)}))
(defn view-model-json [s places contributions wallet] (json/write-str (view-model s places contributions wallet)))
