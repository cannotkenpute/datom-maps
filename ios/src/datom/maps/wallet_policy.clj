(ns datom.maps.wallet-policy
  (:require [clojure.string :as str]))

(defn- invalid! [message]
  (throw (ex-info message {:status 400})))

(def ^:private base32-alphabet "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567")
(def ^:private base32-values (zipmap base32-alphabet (range 32)))

(defn- address-bytes [address]
  ;; 58 symbols encode 36 octets followed by two zero padding bits.
  (when (and (string? address) (re-matches #"[A-Z2-7]{57}[AEIMQUY4]" address))
    (loop [chars (seq address) pending 0 bits 0 out []]
      (if-let [ch (first chars)]
        (let [value (+ (bit-shift-left pending 5) (get base32-values ch))
              width (+ bits 5)]
          (if (>= width 8)
            (let [left (- width 8)]
              (recur (next chars) (bit-and value (dec (bit-shift-left 1 left))) left
                     (conj out (bit-shift-right value left))))
            (recur (next chars) value width out)))
        out))))

(defn address-public-key
  "Return 32 unsigned octets, or reject the address with status 400.
   checksum receives the key octets and returns the last four octets of SHA-512/256.
   The crypto adapter is required; canonical Base32 alone does not validate an address."
  [checksum address]
  (if-let [raw (address-bytes address)]
    (let [key (subvec raw 0 32)]
      (if (= (subvec raw 32 36) (checksum key)) key (invalid! "Invalid address")))
    (invalid! "Invalid address")))

(defn- py-whitespace? [ch]
  (let [n (int ch)]
    (or (<= 9 n 13) (<= 28 n 32) (<= 8192 n 8202)
        (contains? #{133 160 5760 8232 8233 8239 8287 12288} n))))

(defn- trim-whitespace [s]
  (->> s (drop-while py-whitespace?) reverse
       (drop-while py-whitespace?) reverse (apply str)))

(defn profile-name
  "Validate the sole :name field (at most 100 code points before trim)."
  [data]
  (let [name (:name data)]
    (if (and (map? data) (= 1 (count data)) (string? name) (<= (count name) 100))
      (trim-whitespace name)
      (invalid! "Invalid profile"))))

(def ^:private decimal-amount
  #"[+-]?(?:[0-9](?:_?[0-9])*(?:\.(?:[0-9](?:_?[0-9])*)?)?|\.[0-9](?:_?[0-9])*)(?:[eE][+-]?[0-9](?:_?[0-9])*)?")

(defn- amount-double [amount]
  (cond
    (number? amount) (double amount)
    (string? amount) (let [s (trim-whitespace amount)]
                       (when (re-matches decimal-amount s)
                         (parse-double (apply str (remove #{\_} s)))))
    :else nil))

(defn micro-from-algo
  "Convert a finite ASCII decimal or numeric ALGO amount to positive uint64 microALGO.
   Multiply in binary64 and round ties to even, like the Python payment policy."
  [amount]
  (let [value (amount-double amount)]
    (when (nil? value) (invalid! "Invalid amount"))
    (when-not (< 0.0 value) (invalid! "Amount must be positive"))
    (let [scaled (* value 1000000.0)
          split 9223372036854775808.0]
      (when-not (< scaled (* 2.0 split)) (invalid! "Amount is too large"))
      ;; Doubles at or above 2^63 already have no fractional bits.
      (if (>= scaled split)
        (+ 9223372036854775808N (long (- scaled split)))
        (let [base (long scaled)
              fraction (- scaled (double base))
              micro (if (or (> fraction 0.5) (and (= fraction 0.5) (odd? base)))
                      (inc base) base)]
          (if (pos? micro) micro (invalid! "Amount is too small")))))))

(defn- utf8-width [ch]
  (let [n (int ch)]
    (cond (< n 128) 1 (< n 2048) 2 (< n 65536) 3 :else 4)))

(defn payment-input
  "Validate fields before passing them to an SDK adapter. Does not build a transaction.
   A missing note becomes an empty string (the SDK adapter encodes it as UTF-8)."
  [checksum to amount note]
  (when-not (string? to) (invalid! "Invalid recipient"))
  (address-public-key checksum to)
  (let [micro (micro-from-algo amount)]
    (when-not (or (nil? note) (string? note)) (invalid! "Invalid note"))
    (when (> (reduce + 0 (map utf8-width note)) 1000) (invalid! "Note is too long"))
    {:to to :micro micro :note (or note "")}))

(defn- algo [micro]
  (cond
    (number? micro) (/ (double micro) 1000000.0)
    (true? micro) 0.000001
    :else 0.0))

(defn- epoch-seconds [raw]
  (try
    (cond
      (true? raw) 1
      (false? raw) 0
      (number? raw) (when (and (<= -9223372036854775808.0 (double raw))
                              (< (double raw) 9223372036854775808.0)) (long raw))
      (string? raw) (let [s (trim-whitespace raw)]
                      (when (re-matches #"[+-]?[0-9](?:_?[0-9])*" s)
                        (parse-long (apply str (remove #{\_} s)))))
      :else nil)
    (catch Exception _ nil)))

(defn project-transaction
  "Project string-keyed Indexer JSON. utc-iso takes integer epoch seconds,
   returning an ISO UTC string or nil if the platform cannot represent it."
  [utc-iso tx]
  (let [raw-type (get tx "tx-type")
        type (if (or (not raw-type) (= "" raw-type)) "unknown" raw-type)
        detail (case type
                 "pay" (get tx "payment-transaction")
                 "axfer" (get tx "asset-transfer-transaction")
                 nil)
        seconds (epoch-seconds (get tx "round-time"))]
    {:id (get tx "id")
     :type type
     :amount (if (= "pay" type) (algo (get detail "amount")) 0.0)
     :sender (get tx "sender")
     :receiver (get detail "receiver")
     :timestamp_iso (when (some? seconds) (utc-iso seconds))}))

(defn project-account
  "Project two independently fetched results in the form {:data json} or
   {:error message}. Raw SDK JSON uses string keys; output uses keyword keys.
   Like the oracle, any upstream error is fatal if no transactions survived."
  [utc-iso address account indexer]
  (let [warnings (cond-> []
                   (:error account) (conj (str "balance: " (:error account)))
                   (:error indexer) (conj (str "transactions: " (:error indexer))))
        txs (if (:error indexer) []
                (mapv #(project-transaction utc-iso %) (get-in indexer [:data "transactions"])))
        balance (if (:error account) 0.0 (algo (get-in account [:data "amount"])))]
    (when (and (seq warnings) (empty? txs))
      (throw (ex-info (str/join "; " warnings) {:warnings warnings})))
    (cond-> {:address address :balance balance :transactions txs}
      (seq warnings) (assoc :warnings warnings))))
