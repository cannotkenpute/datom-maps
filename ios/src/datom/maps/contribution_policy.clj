(ns datom.maps.contribution-policy
  (:require [clojure.string :as str]))

(def max-body 3000000)
(def max-image 2000000)
(def max-pixels 16000000)
(def max-text 2000)

(defn- failure [status message] {:status status :error message})
(defn- known-place? [place-ids place]
  (and (string? place) (contains? place-ids place)))

(defn- python-space? [c]
  (let [n (int c)]
    (or (<= 9 n 13) (<= 28 n 32) (<= 8192 n 8202)
        (contains? #{133 160 5760 8232 8233 8239 8287 12288} n))))

(defn- trim-text [s]
  (apply str (reverse (drop-while python-space? (reverse (drop-while python-space? s))))))

(defn- supplied-photo? [x]
  ;; Match JSON/Python falsey values, without treating whitespace as absent.
  (not (or (nil? x) (false? x) (and (number? x) (zero? x))
           (and (or (string? x) (coll? x)) (empty? x)))))

(defn- image-envelope? [headers uri limit]
  (when (and (string? uri) (<= (count uri) max-body))
    (let [[header encoded] (str/split uri #"," 2)]
      (when (and (contains? headers header) (string? encoded))
        (let [n (count encoded)
              padding (cond (str/ends-with? encoded "==") 2
                            (str/ends-with? encoded "=") 1
                            :else 0)]
          (and (pos? n) (zero? (mod n 4)) (<= (- (* 3 (quot n 4)) padding) limit)
               (boolean (re-matches #"[A-Za-z0-9+/]+={0,2}" encoded))))))))

(def ^:private image-headers #{"data:image/jpeg;base64" "data:image/png;base64" "data:image/webp;base64"})
(def ^:private jpeg-header #{"data:image/jpeg;base64"})

(defn validate-submission
  "Validate a decoded JSON object (string keys), against a set of exact string IDs.
   clean-photo is a trusted codec callback taking a vetted data URI and returning
   a stripped, re-encoded JPEG data URI, or nil for invalid input. It must check
   actual format, pixel/frame limits, orientation, resize and flatten transparency.
   Returns {:ok <anonymous keyword-keyed payload>} or {:status n :error message}."
  [place-ids data clean-photo]
  (let [allowed #{"place" "stars" "text" "photo"}
        place (get data "place")
        stars (get data "stars")
        text (get data "text" "")
        original (get data "photo")]
    (cond
      (not (and (map? data) (every? allowed (keys data)))) (failure 400 "Invalid submission")
      (not (known-place? place-ids place)) (failure 404 "Unknown place")
      (not (or (nil? stars) (and (integer? stars) (<= 1 stars 5))))
      (failure 400 "Stars must be an integer from 1 to 5")
      (not (and (string? text) (<= (count text) max-text))) (failure 400 "Invalid text")
      :else
      (let [text (trim-text text)
            has-photo (supplied-photo? original)
            photo (when (and has-photo (image-envelope? image-headers original max-image))
                    (clean-photo original))]
        (cond
          (and has-photo (not (image-envelope? jpeg-header photo max-image))) (failure 400 "Invalid photo")
          (and (nil? stars) (or (seq text) (nil? photo)))
          (failure 400 "Provide a rating or photo; text requires a rating")
          :else {:ok {:place place :stars stars :text text :photo photo}})))))

(defn- audit-event [id event status timestamp]
  {:contribution_id id :event event :status status :timestamp timestamp})

(defn plan-submission
  "Return a write plan; nothing is persisted here. Use only server-derived client,
   time, ID, config, and rate events. Read rate events and apply all three writes
   inside one serialized transaction. Only :receipt is public."
  [place-ids data clean-photo {:keys [client now rate-events rate-limit rate-window id timestamp]
                              :or {rate-limit 10 rate-window 3600}}]
  (let [{payload :ok :as validated} (validate-submission place-ids data clean-photo)]
    (cond
      (nil? payload) validated
      (not (and (string? client) (<= 1 (count client) 256))) (failure 400 "Invalid client")
      (>= (count (filter #(and (= client (:client %)) (>= (:created %) (- now rate-window))) rate-events))
          rate-limit) (failure 429 "Rate limit exceeded")
      :else {:ok {:record (assoc payload :id id :status "pending" :created now)
                  :rate-event {:client client :created now}
                  :audit-event (audit-event id "submitted" "pending" timestamp)
                  :receipt {:id id :status "pending"}}})))

(defn project-public
  "Project trusted private rows at an exact place ID. :photo must already be a
   sanitized JPEG data URI from the trusted codec/storage adapter."
  [place-ids rows place]
  (if-not (known-place? place-ids place)
    (failure 404 "Unknown place")
    (let [approved (sort-by (juxt #(- (:created %)) :id)
                            (filter #(and (= place (:place %)) (= "approved" (:status %))) rows))
          reviews (mapv (fn [{:keys [id stars text created]}]
                          {:id id :stars stars :text text :created_at created})
                        (filter #(some? (:stars %)) approved))
          photos (mapv (fn [{:keys [id photo created]}]
                         {:id id :photo photo :created_at created})
                       (filter #(image-envelope? jpeg-header (:photo %) max-image) approved))
          n (count reviews)]
      {:ok {:reviews reviews :photos photos :count n
            :average (when (pos? n) (/ (double (reduce + (map :stars reviews))) n))}})))

(def ^:private statuses #{"pending" "approved" "rejected"})

(defn plan-moderation
  "Moderator-only. Apply :update and append :audit-event atomically, even for
   a repeated status. The adapter must authorize access and verify existence."
  [existing-ids id status timestamp]
  (cond
    (not (contains? statuses status)) (failure 400 "Invalid status")
    (not (contains? existing-ids id)) (failure 404 "Not found")
    :else {:ok {:update {:id id :status status}
                :audit-event (audit-event id "moderated" status timestamp)}}))

(defn plan-delete [_] (failure 405 "Deletion is disabled"))

(defn- private-summary [row]
  (select-keys row [:id :place :stars :text :status :created]))

(defn list-private
  "Moderator-only queue summary; never includes photo bytes or rate identity."
  ([rows] (list-private rows "pending"))
  ([rows status]
   (if-not (or (= "all" status) (contains? statuses status))
     (failure 400 "Invalid status")
     {:ok (mapv #(assoc (private-summary %) :has_photo (if (some? (:photo %)) 1 0))
                (sort-by :created (if (= "all" status) rows (filter #(= status (:status %)) rows))))})))

(defn inspect-private
  "Moderator-only inspection; :photo has the same trusted contract as project-public."
  [rows id]
  (if-let [row (first (filter #(= id (:id %)) rows))]
    {:ok (assoc (private-summary row) :photo (when (image-envelope? jpeg-header (:photo row) max-image) (:photo row)))}
    (failure 404 "Not found")))
