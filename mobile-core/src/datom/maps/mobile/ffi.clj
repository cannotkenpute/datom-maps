(ns datom.maps.mobile.ffi
  (:require [clojure.data.json :as json] [clojure.java.io :as io]
            [datom.maps.mobile.catalog :as catalog]
            [datom.maps.mobile.state :as state]
            [datom.maps.mobile.search :as search]
            [datom.maps.mobile.contributions :as contributions]
            [datom.maps.mobile.wallet :as wallet]
            [jolt.ffi :as ffi]))
;; Callback symbols are optional: applications may register through their native
;; adapter or export these names for Jolt symbol resolution.
(ffi/defcfn callback-updated "view_model_updated" [:string] :void)
(ffi/defcfn callback-open-url "open_url" [:string] :void)
(ffi/defcfn callback-share "share_text" [:string] :void)
(ffi/defcfn callback-photo "pick_photo" [] :void)
(ffi/defcfn callback-location "request_location" [] :void)
(ffi/defcfn register-handlers! "datom_mobile_register_handlers" [:pointer :pointer :pointer] :void)
(defonce runtime (atom nil))
(declare publish!)
(defn initialize! [catalog-path search-path storage-dir]
  (let [places (catalog/load-places catalog-path)
        _ (when search-path (datom.maps.mobile.search/load-index search-path))
        cfile (io/file storage-dir "contributions.edn")
        wfile (io/file storage-dir "wallet.edn")
        cs (if (.exists cfile) (contributions/load-store storage-dir) [])
        w (wallet/load-store storage-dir)
        s (atom state/initial)]
    (reset! runtime {:places places :search-path search-path :storage-dir storage-dir :contributions (atom cs) :wallet (atom w) :state s})
    (publish!) 0))
(defn publish! []
  (when-let [{:keys [places contributions wallet state]} @runtime]
    (let [model (state/view-model-json @state places @contributions @wallet)]
      (try (callback-updated model) (catch Exception _ nil)) model)))
(defn dispatch! [event-json]
  (try
    (if-let [{:keys [places state contributions wallet storage-dir]} @runtime]
      (let [event (json/read-str event-json)
            next (if (= "submit-contribution" (get event "type"))
                   (let [draft (:contribute_sheet @state)
                         selected (:selected_place_id @state)
                         result (contributions/submit (into #{} (map #(get % "id") places))
                                  @contributions
                                  {"place" selected "rating" (:rating draft) "text" (:text draft) "photo" (:photo draft)}
                                  (quot (System/currentTimeMillis) 1000) "ios-local")]
                     (if-let [row (:ok result)]
                       (do (swap! contributions conj row) (contributions/persist! storage-dir @contributions)
                           (assoc @state :contribute_sheet (assoc draft :status "Submitted for review" :errors [])))
                       (assoc @state :contribute_sheet (assoc draft :status nil :errors [(:error result)]))))
                   (state/reduce-state @state event places))]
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
;; Public C-facing names are intentionally simple so jolt_lookup can resolve them.
(defn datom_mobile_init [catalog-path search-path storage-dir]
  (try (initialize! catalog-path search-path storage-dir) (catch Exception _ 1)))
(defn datom_mobile_dispatch [event-json] (dispatch! event-json))
(defn datom_mobile_get_view_model_json [] (snapshot-json))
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
(defn -main [& _] nil)
