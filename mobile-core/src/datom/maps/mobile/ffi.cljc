(ns datom.maps.mobile.ffi
  (:require [clojure.data.json :as json] [clojure.java.io :as io] [clojure.edn :as edn]
            [datom.maps.mobile.catalog :as catalog]
            [datom.maps.mobile.state :as state]
            [datom.maps.mobile.search :as search]
            [datom.maps.mobile.contributions :as contributions]
            [datom.maps.mobile.wallet :as wallet]
            [datom.maps.mobile.cities :as cities]
            ;; Jolt-only native FFI surface; on the JVM (dao.stream HTTP server)
            ;; the state machine runs without host callbacks.
            #?(:jolt [jolt.ffi :as ffi])))
;; Callback symbols are optional: applications may register through their native
;; adapter or export these names for Jolt symbol resolution.
#?(:jolt
   (do
     (ffi/defcfn callback-updated "view_model_updated" [:string] :void)
     (ffi/defcfn callback-open-url "open_url" [:string] :void)
     (ffi/defcfn callback-share "share_text" [:string] :void)
     (ffi/defcfn callback-photo "pick_photo" [] :void)
     (ffi/defcfn callback-location "request_location" [] :void)
     (ffi/defcfn register-handlers! "datom_mobile_register_handlers" [:pointer :pointer :pointer] :void))
   :clj
   (do
     (defn callback-updated [_] nil)
     (defn callback-open-url [_] nil)
     (defn callback-share [_] nil)
     (defn callback-photo [] nil)
     (defn callback-location [] nil)
     (defn register-handlers! [_ _ _] nil)))
(defonce runtime (atom nil))
(declare publish!)
(defn initialize! [catalog-path search-path storage-dir]
  (let [places (catalog/load-places catalog-path)
        cities-doc (try (cities/load-cities (or (System/getenv "DATOM_CITIES_PATH") "../ios/resources/cities.d5.json")) (catch Exception _ nil))
        _ (when search-path (datom.maps.mobile.search/load-index search-path))
        cfile (io/file storage-dir "contributions.edn")
        wfile (io/file storage-dir "wallet.edn")
        cs (if (.exists cfile) (contributions/load-store storage-dir) [])
        w (wallet/load-store storage-dir)
        saved-file (io/file storage-dir "saved.edn")
        recents-file (io/file storage-dir "recents.edn")
        settings-file (io/file storage-dir "settings.edn")
        read-vec (fn [f] (try (let [v (edn/read-string (slurp f :encoding "UTF-8"))] (if (vector? v) v [])) (catch Exception _ [])))
        read-map (fn [f default] (try (let [v (edn/read-string (slurp f :encoding "UTF-8"))] (if (map? v) (merge default v) default)) (catch Exception _ default)))
        initial (assoc state/initial
                       :saved_ids (read-vec saved-file)
                       :recent_searches (vec (take 10 (read-vec recents-file)))
                       :settings (read-map settings-file (:settings state/initial)))
        s (atom initial)]
    (.mkdirs (io/file storage-dir))
    (reset! runtime {:places places :cities cities-doc :search-path search-path :storage-dir storage-dir :contributions (atom cs) :wallet (atom w) :state s})
    (publish!) 0))
(defn publish! []
  (when-let [{:keys [places contributions wallet state]} @runtime]
    (let [model (state/view-model-json @state places @contributions @wallet)]
      (try (callback-updated model) (catch Exception _ nil)) model)))
(defn dispatch! [event-json]
  (try
    (if-let [{:keys [places state contributions wallet storage-dir]} @runtime]
      (let [event (json/read-str event-json)
            etype (get event "type")
            next (case etype
                   "submit-contribution"
                   (let [draft (:contribute_sheet @state)
                         selected (:selected_place_id @state)
                         elig (wallet/review-eligibility @wallet)]
                     (if-not (:ok elig)
                       (assoc @state :contribute_sheet (assoc draft :status nil :errors [(:error elig)]))
                       (let [author (:address @wallet)
                             result (contributions/submit (into #{} (map #(get % "id") places))
                                      @contributions
                                      {"place" selected "rating" (:rating draft) "text" (:text draft) "photo" (:photo draft)}
                                      (quot (System/currentTimeMillis) 1000) author)]
                         (if-let [row (:ok result)]
                           (let [tx-id (get event "tx_id")
                                 w2 (wallet/record-atls-payment @wallet wallet/review-cost-atls (str "review:" selected) tx-id)]
                             (swap! contributions conj (cond-> (assoc row :fee_atls wallet/review-cost-atls :treasury wallet/treasury-address)
                                                         (seq tx-id) (assoc :tx_id tx-id)))
                             (contributions/persist! storage-dir @contributions)
                             (reset! wallet w2)
                             (wallet/persist! storage-dir w2)
                             (assoc @state :contribute_sheet (assoc draft :status (if (seq tx-id) (str "Review posted (-5 ATLS · tx " (subs tx-id 0 (min 8 (count tx-id))) "...)") "Review posted (-5 ATLS)") :errors [])))
                           (assoc @state :contribute_sheet (assoc draft :status nil :errors [(:error result)]))))))

                   "wallet-connect-pera"
                   (-> @state
                       (assoc-in [:you_sheet :validation_errors] [])
                       (update :effects conj [:open-url "perawallet://"]))

                   "wallet-connect-address"
                   (try
                     (let [addr (or (get event "address") (get event "value"))
                           w2 (wallet/connect @wallet addr (or (get event "method") "pera"))]
                       (reset! wallet w2)
                       (wallet/persist! storage-dir w2)
                       (assoc-in @state [:you_sheet :validation_errors] []))
                     (catch Exception e
                       (assoc-in @state [:you_sheet :validation_errors] [(.getMessage e)])))

                   "wallet-disconnect"
                   (do (reset! wallet wallet/initial)
                       (wallet/persist! storage-dir wallet/initial)
                       (assoc-in @state [:you_sheet :validation_errors] []))

                   "wallet-balances"
                   (let [w2 (wallet/set-balances @wallet (get event "algo") (get event "atls"))]
                     (reset! wallet w2)
                     (wallet/persist! storage-dir w2)
                     @state)

                   "profile-update"
                   (try
                     (let [nm (if (contains? event "name") (get event "name") (when (contains? event "value") (get event "value")))
                           av (if (contains? event "avatar") (get event "avatar") :datom.maps.mobile.wallet/keep)
                           w2 (wallet/update-profile @wallet nm av)]
                       (reset! wallet w2)
                       (wallet/persist! storage-dir w2)
                       (assoc-in @state [:you_sheet :validation_errors] []))
                     (catch Exception e
                       (assoc-in @state [:you_sheet :validation_errors] [(.getMessage e)])))

                   "profile-avatar"
                   (try
                     (let [av (or (get event "avatar") (get event "value"))
                           w2 (wallet/update-avatar @wallet av)]
                       (reset! wallet w2)
                       (wallet/persist! storage-dir w2)
                       (assoc-in @state [:you_sheet :validation_errors] []))
                     (catch Exception e
                       (assoc-in @state [:you_sheet :validation_errors] [(.getMessage e)])))

                   "export-user-data"
                   (let [payload (wallet/user-datoms-json @wallet (:saved_ids @state) (:recent_searches @state) @contributions)]
                     (update @state :effects conj [:share-text payload]))

                   "clear-user-data"
                   (do (reset! wallet wallet/initial)
                       (reset! contributions [])
                       (wallet/persist! storage-dir wallet/initial)
                       (contributions/persist! storage-dir [])
                       (spit (io/file storage-dir "saved.edn") "[]")
                       (spit (io/file storage-dir "recents.edn") "[]")
                       (spit (io/file storage-dir "settings.edn") (pr-str (:settings state/initial)))
                       (-> @state
                           (assoc :saved_ids [] :recent_searches [] :settings (:settings state/initial))
                           (assoc-in [:you_sheet :validation_errors] [])))

                   (state/reduce-state @state event places))]
        (when (not= (:saved_ids @state) (:saved_ids next))
          (spit (io/file storage-dir "saved.edn") (pr-str (vec (:saved_ids next)))))
        (when (not= (:recent_searches @state) (:recent_searches next))
          (spit (io/file storage-dir "recents.edn") (pr-str (vec (:recent_searches next)))))
        (when (not= (:settings @state) (:settings next))
          (spit (io/file storage-dir "settings.edn") (pr-str (:settings next))))
        (when (and (= "sync-places" (get event "type")) (vector? (get event "places")) (seq (get event "places")))
          (swap! runtime update :places (fn [old]
                                          (->> (concat old (get event "places"))
                                               (reduce (fn [m p] (assoc m (get p "id") p)) {}) vals vec))))
        (reset! state (assoc next :effects []))
        (doseq [[effect arg] (:effects next)]
          (case effect
            :open-url (try (callback-open-url arg) (catch Exception _ nil))
            :share-text (try (callback-share arg) (catch Exception _ nil))
            :pick-photo (try (callback-photo) (catch Exception _ nil))
            :request-location (try (callback-location) (catch Exception _ nil)) nil))
        (publish!) 0)
      1)
    (catch Exception _ 1)))
(defn snapshot-json []
  (when-let [{:keys [places state contributions wallet]} @runtime]
    (state/view-model-json @state places @contributions @wallet)))
(defn places-json []
  (when-let [{:keys [places]} @runtime]
    (json/write-str places)))
(defn cities-json []
  (when-let [{:keys [cities]} @runtime]
    (cities/cities-json cities)))
;; Public C-facing names are intentionally simple so jolt_lookup can resolve them.
(defn datom_mobile_init [catalog-path search-path storage-dir]
  (try (initialize! catalog-path search-path storage-dir) (catch Exception _ 1)))
(defn datom_mobile_dispatch [event-json] (dispatch! event-json))
(defn datom_mobile_get_view_model_json [] (snapshot-json))
#?(:jolt
   (do
     (ffi/export! "datom_mobile_init" datom_mobile_init [:string :string :string] :int)
     (ffi/export! "datom_mobile_dispatch" datom_mobile_dispatch [:string] :int)
     (ffi/export! "datom_mobile_get_view_model_json"
                  (fn [] (ffi/string->ptr (or (datom_mobile_get_view_model_json) "{}")))
                  [] :pointer)
     (defonce registered-callables (atom nil))
     (defn register-into-host! []
       (let [init-cb (ffi/foreign-callable datom_mobile_init [:string :string :string] :int)
             dispatch-cb (ffi/foreign-callable datom_mobile_dispatch [:string] :int)
             snapshot-cb (ffi/foreign-callable
                           (fn [] (ffi/string->ptr (or (datom_mobile_get_view_model_json) "{}")))
                           [] :pointer)]
         (reset! registered-callables [init-cb dispatch-cb snapshot-cb])
         (register-handlers! init-cb dispatch-cb snapshot-cb)))
     (defn -main [& _] nil))
   :clj
   (do
     (defn register-into-host! [] nil)
     (defn -main [& _] nil)))
