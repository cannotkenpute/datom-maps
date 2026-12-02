(ns datom.maps.native-contributions
  (:require [clojure.data.json :as json]
            [clojure.string :as str]
            [datom.maps.contribution-policy :as policy]
            [jolt.ffi :as ffi]))

(def ^:private path "/api/place-contributions")
(defn initial [ids] {:ids ids :serial 0 :phase :closed})

(defn- request [state method fields]
  (let [id (inc (:serial state))]
    (assoc state :serial id :pending id
           :request (merge {:id id :method method :path path} fields))))

(defn- load-approved [state]
  (-> state (assoc :phase :loading :message "Loading approved contributions…")
      (request "GET" {:place (:place state)})))

(defn- rating? [rating] (and (integer? rating) (<= 1 rating 5)))
(defn- photo-envelope? [photo]
  (and (string? photo) (<= (count photo) policy/max-body)
       (str/starts-with? photo "data:image/jpeg;base64,")))

(defn- public-view [body]
  (let [{:strs [reviews photos count average]} body]
    (when (and (vector? reviews) (vector? photos) (integer? count)
               (= count (clojure.core/count reviews))
               (if (zero? count) (nil? average) (and (number? average) (<= 1 average 5)))
               (every? #(and (string? (get % "id")) (rating? (get % "stars"))
                             (string? (get % "text"))) reviews)
               (every? #(and (string? (get % "id")) (photo-envelope? (get % "photo"))) photos))
      {:reviews (mapv #(select-keys % ["id" "stars" "text"]) reviews)
       :photos (mapv #(select-keys % ["id" "photo"]) photos)
       :count count :average average})))

(defn- result [state status body]
  (let [state (dissoc state :pending)]
    (case (:phase state)
      :loading (if-let [public (and (= status 200) (public-view body))]
                 (assoc state :phase :ready :public public :message nil)
                 (assoc state :phase :failed :message "Could not load approved contributions."))
      :sending (let [id (get body "id")]
                 (cond
                   (and (= status 201) (= "pending" (get body "status"))
                        (string? id) (not (str/blank? id)) (<= (count id) 128))
                   (-> state (dissoc :photo) (assoc :phase :accepted :receipt id
                          :message "Submitted for moderation. It will not appear publicly unless approved."))
                   (contains? #{400 403 404 405 413 415 429} status)
                   (assoc state :phase :ready :message (case status
                           429 "Too many submissions. Try again later."
                           403 "This server does not allow contributions from the app."
                           404 "The server does not recognize this place."
                           413 "The contribution is too large."
                           "The server rejected this contribution."))
                   :else (assoc state :phase :uncertain
                                :message "Submission could not be confirmed. It may already be pending; do not submit it again.")))
      state)))

(defn step
  "Reduce one UI/transport event. :request and :pick describe one-shot effects;
   request IDs suppress late and out-of-order results. No network here."
  [state event data]
  (let [state (dissoc state :request :pick)
        phase (:phase state)]
    (case event
      "open" (let [place (get data "place")
                   next (assoc (initial (:ids state)) :serial (:serial state) :place place)]
               (cond
                 (not (contains? (:ids state) place))
                 (assoc next :phase :unavailable :message "This place is not available for contributions.")
                 (not (true? (get data "available")))
                 (assoc next :phase :unavailable :message "Contributions are unavailable: no valid HTTPS API is configured.")
                 :else (load-approved next)))
      "close" (assoc (initial (:ids state)) :serial (:serial state))
      "reload" (if (= :failed phase) (load-approved state) state)
      "pick" (if (= :ready phase) (assoc state :phase :picking :pick true :message nil) state)
      "photo" (if (= :picking phase)
                (let [state (assoc state :phase :ready) uri (get data "uri")]
                  (cond
                    (true? (get data "cancelled")) state
                    (photo-envelope? uri) (assoc state :photo uri)
                    :else (assoc (dissoc state :photo) :message "This photo could not be prepared. Choose another photo.")))
                state)
      "remove" (if (= :ready phase) (dissoc state :photo :message) state)
      "submit" (if (= :ready phase)
                 (let [valid (policy/validate-submission
                               (:ids state)
                               {"place" (:place state) "stars" (get data "stars")
                                "text" (get data "text" "") "photo" (:photo state)}
                               ;; Only the trusted native picker can supply this re-encoded JPEG.
                               identity)]
                   (if-let [payload (:ok valid)]
                     (-> state (assoc :phase :sending :message "Submitting for moderation…")
                         (request "POST" {:payload payload}))
                     (assoc state :message (:error valid))))
                 state)
      "response" (if (and (:pending state) (= (:pending state) (get data "id")))
                   (result state (get data "status") (get data "body"))
                   state)
      state)))

(defn view [state]
  (merge (:public state)
         {:phase (name (:phase state)) :message (:message state) :receipt (:receipt state)
          :canEdit (= :ready (:phase state)) :canReload (= :failed (:phase state))
          :showForm (contains? #{:ready :picking :sending} (:phase state))
          :canClose (not= :sending (:phase state))
          :hasPhoto (some? (:photo state)) :pick (:pick state) :request (:request state)}))

(ffi/defcfn catalog-path "datom_maps_contributions_catalog_path" [] :string)
(ffi/defcfn set-handler "datom_maps_set_contributions_handler" [:pointer] :void)
(ffi/defcfn send-view "datom_maps_contributions_view" [:string] :void)

(defn install!
  "Register the synchronous JSON bridge on the main thread, before running UIKit."
  []
  (let [ids (try
              (->> (catalog-path) slurp json/read-str (keep #(get % "id")) (filter string?) set)
              (catch Exception _ #{}))
        state (atom (initial ids))]
    (set-handler
      (ffi/foreign-callable
        (fn [event payload]
          (try
            (let [before (:public @state)
                  next (swap! state step event (json/read-str payload))
                  model (view next)
                  model (if (identical? before (:public next))
                          (dissoc model :reviews :photos :count :average)
                          model)]
              (send-view (json/write-str model)))
            (catch Exception _
              (send-view "{\"phase\":\"unavailable\",\"canClose\":true,\"message\":\"Contributions could not be processed.\"}"))))
        [:string :string] :void))))
