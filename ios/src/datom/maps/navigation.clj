(ns datom.maps.navigation
  (:require [clojure.string :as str]))

(def ^:private mobile-prefix "/maps/mobile/")
(def ^:private hex "0123456789ABCDEF")

(defn- place-id? [id]
  (and (string? id) (not (empty? id)) (not (#{"." ".."} id))))

(defn- utf8 [s] (.getBytes s "UTF-8"))

(defn- escape-byte [b]
  (let [n (bit-and b 255)]
    (if (or (<= 65 n 90) (<= 97 n 122) (<= 48 n 57) (#{45 46 95 126} n))
      (char n)
      (str "%" (nth hex (quot n 16)) (nth hex (mod n 16))))))

(defn share-path
  "Canonical mobile share path for an exact ID. The trusted origin is supplied by the adapter."
  [id]
  (when (place-id? id)
    (let [bytes (utf8 id)]
      (when (= id (String. bytes "UTF-8"))
        (str mobile-prefix (apply str (map escape-byte bytes)))))))

(defn- decode-segment [segment]
  (when (re-matches #"(?:%[0-9A-Fa-f]{2}|[^%])+" segment)
    (let [bytes (vec (mapcat (fn [token]
                               (if (= \% (first token))
                                 (let [n (Integer/parseInt (subs token 1) 16)]
                                   [(if (< n 128) n (- n 256))])
                                 (seq (utf8 token))))
                             (re-seq #"%[0-9A-Fa-f]{2}|[^%]+" segment)))
          decoded (String. (byte-array bytes) "UTF-8")]
      (when (and (= bytes (vec (utf8 decoded))) (place-id? decoded))
        decoded))))

(defn place-id-from-path
  "Parse a raw, still-escaped URL path, not a URL or decoded platform path. Decode exactly once."
  [path]
  (when (and (string? path) (not (#{"/maps/mobile" "/maps/mobile/"} path)))
    (when-let [[_ segment] (re-matches #"/maps/(?:mobile/)?([^/?#]+)/?" path)]
      (decode-segment segment))))

(def initial-state
  {:query "" :result-ids [] :status nil :request nil :revision 0
   :selected-id nil :link-status nil})

(defn- clear-search [state]
  (assoc state :result-ids [] :status nil :request nil))

(defn- submit-search [state available?]
  (let [query (str/trim (:query state))]
    (cond
      (or (:request state) (empty? query)) state
      (not available?) (assoc (clear-search state) :status :search-unavailable)
      :else (let [token (inc (:revision state))]
              (assoc (clear-search state)
                     :revision token :request {:token token :query query})))))

(defn- receive-results [catalog state token ids]
  (if (and (:request state) (= token (get-in state [:request :token])))
    (let [available? (sequential? ids)
          results (if available? (into [] (comp (filter #(contains? catalog %)) (distinct)) ids) [])]
      (assoc state :request nil :result-ids results
             :status (cond
                       (not available?) :search-unavailable
                       (seq results) nil
                       (seq ids) :catalog-mismatch
                       :else :no-matches)))
    state))

(defn- select-place [state id]
  (assoc (clear-search state) :selected-id id :link-status nil))

(defn- open-link [catalog state path]
  (if-let [id (place-id-from-path path)]
    (if (contains? catalog id)
      (select-place state id)
      (assoc state :link-status :place-not-found))
    (assoc state :link-status :invalid-link)))

(defn transition
  "Reduce a navigation event. Catalog is a set of exact IDs for displayable places.
   Submit with :available? and execute each new :request token once. Return that
   token with ordered :ids in :search-results (nil means transport failure).
   Row and pin events carry :id, and :open-link carries trusted raw :path."
  [catalog state {:keys [type query available? token ids id path]}]
  (case type
    :edit-query (assoc (clear-search state) :query (if (string? query) query ""))
    :submit-search (submit-search state available?)
    :search-results (receive-results catalog state token ids)
    :select-result (if (and (contains? catalog id) (some #(= id %) (:result-ids state)))
                     (select-place state id) state)
    :select-pin (if (contains? catalog id) (select-place state id) state)
    :dismiss-place (assoc state :selected-id nil :link-status nil)
    :open-link (open-link catalog state path)
    state))
