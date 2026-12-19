(ns datom.maps.mobile.accounts
  "Minimal, dependency-free API account system for datom.maps.

  Identity is self-custodied: an account is keyed by a 58-char Algorand
  address. Login is a challenge/response — the client signs a random nonce
  with its Algorand key and the server verifies the Ed25519 signature
  against the address (the address IS the public key). No passwords, no
  email, no external service.

  On login the server issues a random session token (browser cookie) and
  the account can mint API keys. API keys are random `dm_...` secrets; only
  their SHA-256 is stored, so a leaked store does not leak usable keys.
  Keys can be listed (metadata only), used to authenticate API calls,
  rotated and revoked. An account can delete itself — purging the record,
  its keys and its sessions.

  Persistence is a single EDN file (`accounts.edn`) in DATOM_STORAGE_DIR,
  following the wallet.edn pattern. All state is guarded by a lock atom and
  written atomically (temp file + rename).

  Routes (all JSON):
    GET  /api/account/nonce?address=<addr>    -> {nonce, message, expires_in}
    POST /api/account/verify  {address, signature, nonce}  -> {ok, token, address, ...}
    GET  /api/account/me                      (cookie token) -> {account, keys}
    POST /api/account/keys    {name}          -> {ok, key, ...} (secret shown once)
    GET  /api/account/keys                    -> {keys: [...metadata...]}
    DELETE /api/account/keys/:id              -> {ok, revoked}
    POST /api/account/delete                  -> {ok, deleted}
  API-key auth: `X-API-Key: dm_...` or `Authorization: Bearer dm_...`."
  (:require [clojure.string :as str]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.data.json :as json])
  (:import (java.security MessageDigest SecureRandom Signature KeyFactory
                          KeyPairGenerator)
           (java.security.spec X509EncodedKeySpec)
           (java.util Base64)))

(def ^:private ed25519-prefix
  "Ed25519 SubjectPublicKeyInfo DER prefix: SEQUENCE { SEQUENCE { OID 1.3.101.112 } BIT STRING (32 bytes) }."
  (byte-array [0x30 0x2a 0x30 0x05 0x06 0x03 0x2b 0x65 0x70 0x03 0x21 0x00]))

(def ^:private base32-alphabet "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567")

(defn- rng []
  (SecureRandom/getInstance "SHA1PRNG"))

(defn- rand-bytes ^bytes [n]
  (let [b (byte-array n)]
    (.nextBytes (rng) b)
    b))

(defn- b64url-enc [^bytes b]
  (-> (.encodeToString (.withoutPadding (Base64/getUrlEncoder)) b)))

(defn- b64url-dec [^String s]
  (.decode (Base64/getUrlDecoder) s))

(defn- hex-enc [^bytes b]
  (apply str (map #(format "%02x" (bit-and % 0xff)) b)))

(defn- sha256 [^bytes b]
  (let [md (MessageDigest/getInstance "SHA-256")]
    (.digest md b)))

(defn- const-eq? [^String a ^String b]
  (and a b (= (count a) (count b))
       (zero? (reduce bit-or (map bit-xor (map int a) (map int b))))))

(defn valid-address?
  "A 58-character base32 Algorand address (the Ed25519 public key)."
  [s]
  (and (string? s) (boolean (re-matches #"[A-Z2-7]{58}" (str/trim s)))))

(defn- base32-decode
  "Decode an unpadded base32 string (Algorand address) to bytes."
  [^String s]
  (let [s (str/upper-case (str/replace s "=" ""))
        n (count s)]
    (let [out (java.io.ByteArrayOutputStream.)
          buffer (atom 0) bits (atom 0)]
      (doseq [c s]
        (let [v (.indexOf base32-alphabet (int c))]
          (when (neg? v) (throw (ex-info "invalid base32" {})))
          (swap! buffer #(bit-or (bit-shift-left % 5) v))
          (swap! bits + 5)
          (when (>= @bits 8)
            (swap! bits - 8)
            (.write out (bit-and (bit-shift-right @buffer @bits) 0xff)))))
      (.toByteArray out))))

(defn verify-signature
  "Verify an Ed25519 signature (base64 / base64url string) over the raw UTF-8
  `message` string against the Algorand `address`. Returns true/false."
  [address message signature-b64]
  (try
    (let [addr (str/trim (str address))]
      (when (valid-address? addr)
        (let [pk (base32-decode (subs addr 0 58))
              ;; Algorand addresses encode the 32-byte public key, preceded by a
              ;; 1-byte version (0) in the 58-char string: base32 decode yields
              ;; 36 bytes, the last 4 being a checksum.
              pk32 (take 32 (seq (java.util.Arrays/copyOf pk 32)))
              der (byte-array (concat (seq ed25519-prefix) pk32))
              kf (KeyFactory/getInstance "Ed25519")
              pub (.generatePublic kf (X509EncodedKeySpec. der))
              norm (fn [s] (-> (str s) (str/replace "+" "-") (str/replace "/" "_") (str/replace "=" "")))
              sig (b64url-dec (norm signature-b64))
              msg (.getBytes (str message) "UTF-8")
              v (Signature/getInstance "Ed25519")]
          (.initVerify v pub)
          (.update v msg)
          (.verify v sig))))
    (catch Exception _ false)))

;; ---------------------------------------------------------------------------
;; persistence

(defn- state-file [dir] (io/file dir "accounts.edn"))

(defn- empty-store [] {:accounts {} :sessions {} :nonces {} :keys {} :seq 0})

(def ^:private lock (Object.))

(defn load-store [dir]
  (let [f (state-file dir)]
    (try
      (if (.exists f)
        (merge (empty-store) (edn/read-string (slurp f :encoding "UTF-8")))
        (empty-store))
      (catch Exception _ (empty-store)))))

(defn persist! [dir state]
  (let [d (io/file dir)]
    (.mkdirs d)
    (let [tmp (io/file d "accounts.edn.tmp")]
      (spit tmp (pr-str state) :encoding "UTF-8")
      (try
        (java.nio.file.Files/move (.toPath tmp) (.toPath (state-file dir))
                                   (into-array java.nio.file.CopyOption
                                               [java.nio.file.StandardCopyOption/REPLACE_EXISTING
                                                java.nio.file.StandardCopyOption/ATOMIC_MOVE]))
        (catch Exception _ (.renameTo tmp (state-file dir)))))
    state))

;; ---------------------------------------------------------------------------
;; domain operations (pure over a store map, with the dir passed in)

(def ^:private nonce-ttl 300)      ;; 5 minutes
(def ^:private session-ttl (* 60 60 24 30)) ;; 30 days

(defn- now [] (quot (System/currentTimeMillis) 1000))

(defn new-nonce [address]
  (let [n (b64url-enc (rand-bytes 24))]
    {:nonce n
     :message (str "datom.maps login\naddress: " (str/trim address) "\nnonce: " n)
     :expires_in nonce-ttl}))

(defn issue-session [address]
  (let [tok (b64url-enc (rand-bytes 32))]
    {:token tok :address (str/trim address) :created_at (now) :expires_at (+ (now) session-ttl)}))

(defn new-key-secret []
  (str "dm_" (b64url-enc (rand-bytes 24))))

(defn key-hash [secret]
  (hex-enc (sha256 (.getBytes ^String secret "UTF-8"))))

;; ---------------------------------------------------------------------------
;; store operations

(defn- prune [store]
  (let [t (now)
        live-nonces (into {} (filter (fn [[_ v]] (> (:expires_at v) t)) (:nonces store)))
        live-sessions (into {} (filter (fn [[_ v]] (> (:expires_at v) t)) (:sessions store)))]
    (assoc store :nonces live-nonces :sessions live-sessions)))

(defn store-nonce! [store address n]
  (swap! store (fn [s]
                 (let [s (prune s)]
                   (assoc-in s [:nonces (:nonce n)]
                             {:address (str/trim address) :message (:message n)
                              :expires_at (+ (now) nonce-ttl)})))))

(defn consume-nonce!
  "Atomically remove the nonce if it exists and matches the address.
  Returns the nonce record or nil."
  [store address nonce]
  (locking lock
    (let [s @store
          rec (get-in s [:nonces nonce])]
      (if (and rec (= (:address rec) (str/trim address)))
        (do (swap! store #(update % :nonces dissoc nonce))
            rec)
        nil))))

(defn create-account! [store address]
  (locking lock
    (let [s @store
          addr (str/trim address)]
      (cond
        (get-in s [:accounts addr]) (get-in s [:accounts addr])
        :else
        (let [t (now)
              acct {:address addr :created_at t :updated_at t}]
          (swap! store #(assoc-in % [:accounts addr] acct))
          acct)))))

(defn create-session! [store address]
  (let [tok (issue-session address)]
    (swap! store #(assoc-in % [:sessions (:token tok)] tok))
    tok))

(defn session->account [store token]
  (when (and token (string? token))
    (let [s @store
          sess (get-in s [:sessions token])]
      (when (and sess (> (:expires_at sess) (now)))
        sess))))

(defn create-key! [store address name]
  (locking lock
    (let [s @store
          secret (new-key-secret)
          id (str "key_" (b64url-enc (rand-bytes 9)))
          t (now)
          rec {:id id :address (str/trim address) :name (or name "") 
               :prefix (subs secret 0 11) :hash (key-hash secret)
               :created_at t :last_used_at nil :revoked_at nil}]
      (swap! store #(assoc-in % [:keys id] rec))
      (assoc rec :secret secret))))

(defn list-keys [store address]
  (->> (:keys @store)
       vals
       (filter #(= (:address %) (str/trim address)))
       (filter #(nil? (:revoked_at %)))
       (sort-by :created_at >)
       vec))

(defn key-valid? [store secret]
  (when (and secret (string? secret))
    (let [h (key-hash secret)
          rec (first (filter #(and (= (:hash %) h) (nil? (:revoked_at %)))
                             (vals (:keys @store))))]
      rec)))

(defn revoke-key! [store address key-id]
  (locking lock
    (let [rec (get-in @store [:keys key-id])]
      (if (and rec (= (:address rec) (str/trim address)) (nil? (:revoked_at rec)))
        (do (swap! store #(assoc-in % [:keys key-id :revoked_at] (now))) true)
        false))))

(defn touch-key! [store key-id]
  (swap! store #(assoc-in % [:keys key-id :last_used_at] (now))))

(defn delete-account! [store address]
  "Remove the account, its keys and its sessions. Returns number of things removed."
  (locking lock
    (let [a (str/trim address)
          s @store
          removed-keys (count (filter #(= (:address %) a) (vals (:keys s))))
          removed-sessions (count (filter #(= (:address %) a) (vals (:sessions s))))
          s' (-> s
                 (update :accounts dissoc a)
                 (update :keys (fn [ks] (into {} (filter #(not= (:address (val %)) a) ks))))
                 (update :sessions (fn [ss] (into {} (filter #(not= (:address (val %)) a) ss)))))]
      (swap! store (constantly s')))))

(defn public-account [acct]
  (when acct
    {:address (:address acct) :created_at (:created_at acct)}))

(defn public-key [k]
  (select-keys k [:id :name :prefix :created_at :last_used_at]))

;; ---------------------------------------------------------------------------
;; JSON helpers

(defn json-resp [status obj extra]
  {:status status
   :headers (merge {"Content-Type" "application/json; charset=utf-8"
                    "Cache-Control" "no-store"}
                   extra)
   :body (json/write-str obj)})

(defn- body-json [body]
  (cond
    (nil? body) {}
    (string? body) (try (json/read-str body) (catch Exception _ {}))
    (bytes? body) (try (json/read-str (String. ^bytes body "UTF-8")) (catch Exception _ {}))
    (map? body) body
    :else {}))

(defn- header [headers k]
  (some (fn [[hk hv]] (when (= (str/lower-case (str hk)) (str/lower-case k)) hv))
        headers))

(defn token-from-headers [headers]
  (let [auth (header headers "authorization")
        cookie (header headers "cookie")]
    (or (when auth (second (re-find #"(?i)^Bearer\s+(.+)$" (str/trim auth))))
        (when cookie (second (re-find #"(?:^|;\s*)dm_session=([^;]+)" cookie))))))

(defn api-key-from-headers [headers]
  (or (header headers "x-api-key")
      (let [auth (header headers "authorization")]
        (when (and auth (re-find #"(?i)^Bearer\s+dm_" (str/trim auth)))
          (second (re-find #"(?i)^Bearer\s+(.+)$" (str/trim auth)))))))

;; ---------------------------------------------------------------------------
;; route handlers
;;
;; `routes` takes the shared account store (an atom), the storage dir (for
;; persistence) and the request pieces, returning a response or nil when the
;; route is unmatched. Every mutating branch commits the store to disk.

(defn routes [store dir method target body headers]
  (let [path (first (.split (or target "/") "\\?"))
        commit! (fn [] (persist! dir @store))
        q (fn [k] (some (fn [[kk vv]] (when (= kk k) vv))
                        (for [kv (str/split (or (second (.split (or target "/") "\\?")) "") #"&")
                              :let [[kk vv] (str/split kv #"=" 2)]
                              :when kk]
                          [(java.net.URLDecoder/decode kk "UTF-8")
                           (java.net.URLDecoder/decode (or vv "") "UTF-8")])))]
    (cond
      ;; ---- login: nonce
      (and (= method :get) (= path "/api/account/nonce"))
      (let [address (str/trim (or (q "address") ""))]
        (if (valid-address? address)
          (let [n (new-nonce address)]
            (store-nonce! store address n)
            (commit!)
            (json-resp 200 (assoc n :ok true) nil))
          (json-resp 400 {:ok false :error "invalid Algorand address"} nil)))

      ;; ---- login: verify signature -> session cookie
      (and (= method :post) (= path "/api/account/verify"))
      (let [b (body-json body)
            address (str/trim (or (get b "address") ""))
            signature (or (get b "signature") "")
            nonce (or (get b "nonce") "")]
        (if-not (valid-address? address)
          (json-resp 400 {:ok false :error "invalid Algorand address"} nil)
          (let [rec (consume-nonce! store address nonce)]
            (if-not rec
              (json-resp 400 {:ok false :error "unknown or expired nonce — request a new one"} nil)
              (if (verify-signature address (get rec :message) signature)
                (let [acct (create-account! store address)
                      sess (create-session! store address)]
                  (commit!)
                  (json-resp 200 {:ok true :address address
                                  :account (public-account acct)
                                  :token (:token sess)} 
                             {"Set-Cookie" (str "dm_session=" (:token sess)
                                                "; Path=/; HttpOnly; SameSite=Lax; Max-Age=2592000")
                              "X-Account-Auth" "ok"}))
                (json-resp 401 {:ok false :error "signature verification failed"} nil))))))

      ;; ---- me
      (and (= method :get) (= path "/api/account/me"))
      (let [tok (token-from-headers headers)
            sess (session->account store tok)]
        (if-not sess
          (json-resp 401 {:ok false :error "not signed in"} nil)
          (let [acct (get-in @store [:accounts (:address sess)])]
            (json-resp 200 {:ok true
                            :account (public-account acct)
                            :keys (mapv public-key (list-keys store (:address sess)))} nil))))

      ;; ---- keys: create
      (and (= method :post) (= path "/api/account/keys"))
      (let [tok (token-from-headers headers)
            sess (session->account store tok)]
        (if-not sess
          (json-resp 401 {:ok false :error "not signed in"} nil)
          (let [b (body-json body)
                name (str/trim (or (get b "name") "default"))
                k (create-key! store (:address sess) name)]
            (commit!)
            (json-resp 201 {:ok true
                            :key (assoc (public-key k) :secret (:secret k))
                            :note "Store this secret now — it is only shown once."} nil))))

      ;; ---- keys: list
      (and (= method :get) (= path "/api/account/keys"))
      (let [tok (token-from-headers headers)
            sess (session->account store tok)]
        (if-not sess
          (json-resp 401 {:ok false :error "not signed in"} nil)
          (json-resp 200 {:ok true :keys (mapv public-key (list-keys store (:address sess)))} nil)))

      ;; ---- keys: revoke (DELETE /api/account/keys/<id> or POST .../revoke)
      (and (or (= method :delete) (= method :post))
           (str/starts-with? path "/api/account/keys/"))
      (let [tok (token-from-headers headers)
            sess (session->account store tok)
            id (-> path
                   (str/replace-first (str "/api/account/keys/") "")
                   (str/replace-first (str "/revoke") ""))]
        (if-not sess
          (json-resp 401 {:ok false :error "not signed in"} nil)
          (if (revoke-key! store (:address sess) id)
            (do (commit!)
                (json-resp 200 {:ok true :revoked id} nil))
            (json-resp 404 {:ok false :error "key not found"} nil))))

      ;; ---- account: delete (wipes account, keys, sessions)
      (and (= method :post) (= path "/api/account/delete"))
      (let [tok (token-from-headers headers)
            sess (session->account store tok)]
        (if-not sess
          (json-resp 401 {:ok false :error "not signed in"} nil)
          (let [b (body-json body)]
            (if (not= (str/lower-case (str (get b "confirm"))) "delete")
              (json-resp 400 {:ok false :error "pass {\"confirm\":\"delete\"} to confirm"} nil)
              (let [removed (delete-account! store (:address sess))]
                (commit!)
                (json-resp 200 {:ok true :deleted true}
                           {"Set-Cookie" "dm_session=; Path=/; HttpOnly; Max-Age=0"}))))))

      ;; ---- API-key authentication: verify a key and return its account
      (and (= method :get) (= path "/api/account/whoami"))
      (let [secret (api-key-from-headers headers)
            rec (when secret (key-valid? store secret))]
        (if-not rec
          (json-resp 401 {:ok false :error "invalid or missing API key"} nil)
          (do (touch-key! store (:id rec))
              (commit!)
              (json-resp 200 {:ok true
                              :account (public-account (get-in @store [:accounts (:address rec)]))
                              :key (public-key rec)} nil))))

      :else nil)))
