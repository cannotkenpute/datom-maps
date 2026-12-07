(ns datom.maps.mobile.contributions
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]))
(def max-text 2000)
(def max-photo-bytes 2000000)
(defn validate [place-ids data]
  (let [{:strs [place rating text photo]} data]
    (cond
      (not (map? data)) {:error "Invalid contribution"}
      (not (contains? place-ids place)) {:error "Unknown place"}
      (and (some? rating) (not (and (integer? rating) (<= 1 rating 5)))) {:error "Rating must be from 1 to 5"}
      (not (and (string? (or text "")) (<= (count (or text "")) max-text))) {:error "Review is too long"}
      (and (some? photo) (not (and (string? photo) (<= (count photo) (* 2 max-photo-bytes)) (re-matches #"data:image/(jpeg|png|webp);base64,[A-Za-z0-9+/]+=*" photo)))) {:error "Invalid photo"}
      (and (nil? rating) (nil? photo)) {:error "Provide a rating or photo"}
      (and (str/blank? (or text "")) (nil? rating) (nil? photo)) {:error "Contribution is empty"}
      :else {:ok {:place place :rating rating :text (str/trim (or text "")) :photo photo}})))
(defn submit [place-ids rows data now client]
  (let [v (validate place-ids data) recent (filter #(and (= client (:client %)) (< (- now (:created %)) 3600)) rows)]
    (cond (:error v) v (>= (count recent) 5) {:error "Rate limit exceeded"}
          :else {:ok (merge (:ok v) {:id (str "contrib-" now "-" (count rows)) :status (if (:photo (:ok v)) "quarantined" "pending") :created now :client client})})))
(defn moderate [rows id status]
  (if-not (contains? #{"approved" "rejected" "quarantined"} status)
    {:error "Invalid moderation status"}
    (if (some #(= id (:id %)) rows)
      (mapv #(if (= id (:id %)) (assoc % :status status) %) rows)
      {:error "Unknown contribution"})))
(defn read-for-place [rows place]
  (->> rows (filter #(and (= place (:place %)) (= "approved" (:status %)))) (sort-by :created >) vec))
(defn load-store [storage-dir]
  (let [f (io/file storage-dir "contributions.edn")]
    (if (.exists f) (edn/read-string (slurp f :encoding "UTF-8")) [])))
(defn persist! [storage-dir rows]
  (let [d (io/file storage-dir) f (io/file d "contributions.edn")]
    (.mkdirs d) (spit f (pr-str rows) :encoding "UTF-8") rows))
