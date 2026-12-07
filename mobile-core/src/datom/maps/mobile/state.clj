(ns datom.maps.mobile.state
  (:require [clojure.data.json :as json] [clojure.string :as str]
            [datom.maps.mobile.catalog :as catalog] [datom.maps.mobile.search :as search]
            [datom.maps.mobile.contributions :as contributions]))
(def initial {:search_query "" :view_mode "map" :active_category "All categories" :active_tab "explore"
              :map {:center catalog/default-center :zoom 13} :selected_place_id nil
              :place_sheet {:visible false :detent "compact"} :you_sheet {:visible false}
              :settings_sheet {:visible false}
              :contribute_sheet {:visible false :errors [] :status nil :rating nil :text "" :photo nil} :effects []})
(defn reduce-state [s event places]
  (let [type (get event "type") value (get event "value") id (get event "id")]
    (case type
      "search" (assoc s :search_query (or value ""))
      "map-camera" (let [lat (get event "lat") lng (get event "lng") zoom (get event "zoom")]
                     (if (and (number? lat) (number? lng) (number? zoom))
                       (assoc s :map {:center {:lat lat :lng lng} :zoom (max 1 (min 22 zoom))}) s))
      "view-mode" (if (contains? #{"map" "list"} value) (assoc s :view_mode value) s)
      "category" (assoc s :active_category value)
      "tab" (-> s (assoc :active_tab value) (assoc :you_sheet {:visible (= value "you")}) (assoc :settings_sheet {:visible false}) (assoc :contribute_sheet {:visible (= value "contribute") :errors [] :status nil}))
      "settings" (assoc s :settings_sheet {:visible (not= value "close")} :you_sheet {:visible false} :contribute_sheet {:visible false :errors [] :status nil})
      "select-place" (if (catalog/by-id places id) (assoc s :selected_place_id id :place_sheet {:visible true :detent "compact"}) s)
      "dismiss-place" (assoc s :selected_place_id nil :place_sheet {:visible false :detent "compact"})
      "detent" (if (contains? #{"compact" "expanded"} value) (assoc-in s [:place_sheet :detent] value) s)
      "rating" (if (and (integer? value) (<= 1 value 5)) (assoc-in s [:contribute_sheet :rating] value) s)
      "review" (assoc-in s [:contribute_sheet :text] (or value ""))
      "photo" (assoc-in s [:contribute_sheet :photo] value)
      "open-directions" (update s :effects conj [:open-url (str "https://maps.google.com/?q=" (get-in (catalog/by-id places id) ["lat"]) "," (or (get (catalog/by-id places id) "lng") (get (catalog/by-id places id) "lon")))])
      "share" (update s :effects conj [:share-text (str "Check out " (get (catalog/by-id places (or id (:selected_place_id s))) "name" "this place"))])
      "pick-photo" (update s :effects conj [:pick-photo])
      "request-location" (update s :effects conj [:request-location])
      "deep-link" (if-let [pid (catalog/deep-link-id value)] (reduce-state s {"type" "select-place" "id" pid} places) s)
      s)))
(defn view-model [s places contributions wallet]
  (let [cat (:active_category s) q (:search_query s)
        res (search/matching places [] {:query q :category cat})
        matched (:places res)
        selected (catalog/by-id places (:selected_place_id s))
        markers (mapv (fn [p] {:id (get p "id") :lat (get p "lat") :lng (or (get p "lng") (get p "lon")) :name (get p "name")}) matched)
        search-results (if (str/blank? q)
                         []
                         (mapv (fn [p] {:id (get p "id")
                                        :name (get p "name")
                                        :category (or (get p "category_group") (get p "category") "")
                                        :address (or (get p "address") "")
                                        :lat (get p "lat")
                                        :lng (or (get p "lng") (get p "lon"))})
                               (take 25 matched)))
        approved (if selected (contributions/read-for-place contributions (get selected "id")) [])
        ratings (keep :rating approved) n (count ratings)]
    {:top_bar {:search_query q :view_mode (:view_mode s) :active_category cat :categories (catalog/categories places) :search_results search-results :profile_badge (if (= "connected" (:mode wallet)) "connected" "guest")}
     :map {:center (or (get-in s [:map :center]) (catalog/center places)) :zoom (get-in s [:map :zoom] 13) :markers markers :clusters [] :selected_place_id (:selected_place_id s)}
     :bottom_bar {:active_tab (:active_tab s)}
     :place_sheet (merge (:place_sheet s) {:place selected :rating_summary {:count n :average (when (pos? n) (/ (reduce + ratings) (double n)))}
       :actions {:directions (boolean selected) :share (boolean selected) :save (boolean selected) :contribute true} :contributions approved})
     :you_sheet (merge (:you_sheet s) {:wallet wallet :validation_errors []})
     :settings_sheet (or (:settings_sheet s) {:visible false})
     :contribute_sheet (dissoc (:contribute_sheet s) :photo) :effects (:effects s)}))
(defn view-model-json [s places contributions wallet] (json/write-str (view-model s places contributions wallet)))
