(ns datom.maps.mobile.accounts-test
  "End-to-end smoke test for the accounts namespace, runnable without any
  external process: builds an Ed25519 keypair, encodes an Algorand-style
  address (base32(32-byte public key)), and drives every route."
  (:require [datom.maps.mobile.accounts :as acct]
            [clojure.data.json :as json])
  (:import (java.security KeyPairGenerator Signature)
           (java.util Base64)))

;; --- base32 encode (Algorand address = base32 of the 32-byte public key) ----
(def alphabet "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567")
(defn base32-enc [^bytes data]
  (let [n (alength data)
        total-bits (* n 8)
        sb (StringBuilder.)]
    (dotimes [ci (quot (+ total-bits 4) 5)]
      (let [bit-pos (* ci 5)]
        (loop [k 0 acc 0]
          (if (= k 5)
            (.append sb (.charAt alphabet (bit-and acc 0x1f)))
            (let [bp (+ bit-pos k)
                  bit (if (and (< bp total-bits)
                               (pos? (bit-and (aget data (quot bp 8))
                                              (bit-shift-left 1 (- 7 (mod bp 8))))))
                        1 0)]
              (recur (inc k) (bit-or (bit-shift-left acc 1) bit)))))))
    (.toString sb)))

(defn public-key-bytes [^java.security.PublicKey pub]
  ;; X.509 SPKI for Ed25519: 12-byte prefix, then 32-byte key
  (.getEncoded pub))

(defn pub32 [^java.security.PublicKey pub]
  (let [enc (.getEncoded pub)]
    (java.util.Arrays/copyOfRange enc (- (alength enc) 32) (alength enc))))

(defn address-of [pub]
  ;; Algorand address = base32(pubkey32 || checksum4) where
  ;; checksum4 = last 4 bytes of sha512/256(pubkey).  We do not need the
  ;; exact checksum algorithm for the test (the server only uses the first
  ;; 32 bytes), but the address must be 58 base32 chars -> 36 bytes.
  (let [pk (pub32 pub)
        md (java.security.MessageDigest/getInstance "SHA-256")
        ck (java.util.Arrays/copyOf (.digest md pk) 4)
        all (byte-array (concat (seq pk) (seq ck)))]
    (base32-enc all)))

(defn b64url [^bytes b]
  (.encodeToString (.withoutPadding (Base64/getUrlEncoder)) b))

(defn sign-b64 [^java.security.PrivateKey priv msg]
  (let [s (Signature/getInstance "Ed25519")]
    (.initSign s priv) (.update s (.getBytes ^String msg "UTF-8"))
    (b64url (.sign s))))

(defn run []
  (let [dir (str "/tmp/dm-acct-test-" (System/nanoTime))
        _ (.mkdirs (java.io.File. dir))
        store (atom (acct/load-store dir))
        kpg (KeyPairGenerator/getInstance "Ed25519")
        kp (.generateKeyPair kpg)
        addr (address-of (.getPublic kp))
        fail (atom 0)
        check (fn [name ok & [extra]]
                (println (if ok "PASS" "FAIL") name (or extra ""))
                (when-not ok (swap! fail inc)))]
    ;; 1. nonce
    (let [r1 (acct/routes store dir :get (str "/api/account/nonce?address=" addr) nil {})
          body1 (json/read-str (:body r1))]
      (check "nonce 200" (= 200 (:status r1)))
      (check "nonce present" (string? (get body1 "nonce")))
      (check "nonce message mentions address" (boolean (clojure.string/includes? (get body1 "message") addr)))
      ;; 2. bad signature rejected
      (let [r2bad (acct/routes store dir :post "/api/account/verify"
                               (json/write-str {"address" addr "nonce" (get body1 "nonce") "signature" "AAAA"}) {})]
        (check "bad signature -> 401" (= 401 (:status r2bad))))
      ;; 3. good signature -> session (fresh nonce: the bad attempt consumed the prior one)
      (let [r1b (acct/routes store dir :get (str "/api/account/nonce?address=" addr) nil {})
            body1b (json/read-str (:body r1b))
            msg (get body1b "message")
            sig (sign-b64 (.getPrivate kp) msg)
            r2 (acct/routes store dir :post "/api/account/verify"
                            (json/write-str {"address" addr "nonce" (get body1b "nonce") "signature" sig}) {})
            b2 (json/read-str (:body r2))
            token (get b2 "token")]
        (check "good signature -> 200" (= 200 (:status r2)) (str (:body r2)))
        (check "token issued" (string? token))
        (check "Set-Cookie present" (some? (get-in r2 [:headers "Set-Cookie"])))
        ;; 4. me
        (let [r3 (acct/routes store dir :get "/api/account/me" nil {"Cookie" (str "dm_session=" token)})
              b3 (json/read-str (:body r3))]
          (check "me 200" (= 200 (:status r3)))
          (check "me address matches" (= addr (get-in b3 ["account" "address"])))
          ;; 5. create key
          (let [r4 (acct/routes store dir :post "/api/account/keys" (json/write-str {"name" "dev"})
                                {"Cookie" (str "dm_session=" token)})
                b4 (json/read-str (:body r4))
                secret (get-in b4 ["key" "secret"])
                kid (get-in b4 ["key" "id"])]
            (check "create key 201" (= 201 (:status r4)) (str (:body r4)))
            (check "secret dm_ prefix" (and (string? secret) (clojure.string/starts-with? secret "dm_")))
            (check "secret not stored raw" (and (string? secret) (not (clojure.string/includes? (pr-str @store) secret))))
            ;; 6. list keys
            (let [r5 (acct/routes store dir :get "/api/account/keys" nil {"Cookie" (str "dm_session=" token)})
                  b5 (json/read-str (:body r5))]
              (check "list keys 200" (= 200 (:status r5)))
              (check "one key listed" (= 1 (count (get b5 "keys"))))
              (check "list does not leak secret" (not (clojure.string/includes? (:body r5) secret))))
            ;; 7. api key validates
            (check "key-valid? true" (some? (acct/key-valid? store secret)))
            ;; 8. revoke
            (let [r6 (acct/routes store dir :delete (str "/api/account/keys/" kid) nil
                                  {"Cookie" (str "dm_session=" token)})]
              (check "revoke 200" (= 200 (:status r6))))
            (check "key-valid? false after revoke" (nil? (acct/key-valid? store secret)))
            ;; 9. delete account
            (let [r7 (acct/routes store dir :post "/api/account/delete" (json/write-str {"confirm" "delete"})
                                  {"Cookie" (str "dm_session=" token)})]
              (check "delete 200" (= 200 (:status r7))))
            (check "account gone" (not (contains? (:accounts @store) addr)))
            (check "sessions gone" (empty? (filter #(= addr (:address (val %))) (:sessions @store))))
            (check "keys gone" (empty? (filter #(= addr (:address (val %))) (:keys @store))))
            ;; 10. me after delete -> 401
            (let [r8 (acct/routes store dir :get "/api/account/me" nil {"Cookie" (str "dm_session=" token)})]
              (check "me after delete 401" (= 401 (:status r8))))))
    (println "failures:" @fail)
    (when (pos? @fail) (System/exit 1)))
  nil)))

(defn -main [& _] (run))

(when (= *file* (System/getProperty "datom.accounts.test.file"))
  (run))
