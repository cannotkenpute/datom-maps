(ns datom.maps.mobile.version
  "Version + self-update endpoint for the datom-maps-node CLI.

  The hub serves the current CLI script so nodes can update themselves
  without git. The script is read from a file on the server (the deploy
  copies the latest `datom-maps-node.mjs` there); its version is parsed from
  the `const VERSION = '…'` line.

    GET /api/version         -> {ok, version, sha256, size, script_url}
    GET /api/version/script  -> the raw script (text/plain, no-cache)

  Everything is read fresh per request so replacing the file on disk is
  enough to publish a new version (no restart)."
  (:require [clojure.string :as str]
            [clojure.data.json :as json]
            [clojure.java.io :as io])
  (:import (java.security MessageDigest)))

(def ^:private script-path
  (delay (or (System/getenv "DATOM_NODE_SCRIPT")
             "/opt/datom-maps/node/datom-maps-node.mjs")))

(defn- read-script []
  (let [f (io/file @script-path)]
    (when (.exists f) (slurp f :encoding "UTF-8"))))

(defn- parse-version [src]
  (second (re-find #"const\s+VERSION\s*=\s*['\"]([0-9][^'\"]*)['\"]" (or src ""))))

(defn- sha256-hex ^String [^String s]
  (let [md (MessageDigest/getInstance "SHA-256")
        b (.digest md (.getBytes s "UTF-8"))]
    (apply str (map #(format "%02x" (bit-and % 0xff)) b))))

(defn- json-resp [status obj]
  {:status status
   :headers {"Content-Type" "application/json; charset=utf-8"
             "Cache-Control" "no-store"}
   :body (json/write-str obj)})

(defn version-info []
  (if-let [src (read-script)]
    (let [v (parse-version src)]
      (if (seq v)
        {:ok true :version v :sha256 (sha256-hex src) :size (count (.getBytes ^String src "UTF-8"))
         :script_url "/api/version/script"}
        {:ok false :error "could not parse VERSION from script"}))
    {:ok false :error "no node script on the hub"}))

(defn routes [method target]
  (let [path (first (.split (or target "/") "\\?"))]
    (cond
      (and (= method :get) (= path "/api/version"))
      (let [v (version-info)]
        (json-resp (if (:ok v) 200 503) v))

      (and (= method :get) (= path "/api/version/script"))
      (if-let [src (read-script)]
        {:status 200
         :headers {"Content-Type" "text/plain; charset=utf-8"
                   "Cache-Control" "no-store"}
         :body src}
        (json-resp 404 {:ok false :error "no node script on the hub"}))

      :else nil)))
