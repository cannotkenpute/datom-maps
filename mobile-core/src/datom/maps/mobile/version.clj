(ns datom.maps.mobile.version
  "Version + self-update endpoint for the datom-maps-node CLI.

  The hub serves the current CLI script so nodes can update themselves
  without git. The script is read from a file on the server (the deploy
  copies the latest `datom-maps-node.mjs` there); its version is parsed from
  the `const VERSION = '…'` line.

    GET /api/version            -> {ok, version, sha256, size, script_url, bundle_url}
    GET /api/version/script     -> the raw script (text/plain, no-cache)
    GET /api/version/bundle     -> {ok, version, files: [{path, sha256, size, url}]}
    GET /api/version/file/<path>-> one bundle file (binary-safe, no-cache)
    GET /api/version/changelog  -> CHANGELOG.md (text/markdown, no-cache)
    GET /api/version/changelog/<version> -> one version's section (text/markdown)

  A node's update is the script plus the bundle files (dht.mjs, replica.mjs,
  vendor/…). Older nodes only fetch `script_url`; the new script is written so
  it runs without the optional modules and pulls them from the bundle on its
  next start. Paths are confined to the node dir (no traversal).

  Everything is read fresh per request so replacing the files on disk is
  enough to publish a new version (no restart)."
  (:require [clojure.string :as str]
            [clojure.data.json :as json]
            [clojure.java.io :as io])
  (:import (java.security MessageDigest)
           (java.nio.file Files)
           (java.io File)))

(def ^:private node-dir
  (delay (or (System/getenv "DATOM_NODE_DIR")
             "/opt/datom-maps/node")))

(def ^:private script-name "datom-maps-node.mjs")

(defn- script-path [] (io/file @node-dir script-name))

(def ^:private bundle-files
  "Files the node needs besides the main script, in stable order. `vendor/…`
  is the dao.jing bridge + its dependency."
  ["dht.mjs" "onboarding.mjs" "replica.mjs" "datom-sync.mjs" "CHANGELOG.md" "vendor/jing.js"])

(defn- bundle-dir
  "All files under the node dir to publish: the fixed list plus every file
  under vendor/ (recursively), as paths relative to the node dir."
  []
  (let [d (io/file @node-dir)
        prefix (str (.getPath d) File/separator)
        rel (fn [f] (subs (.getPath f) (count prefix)))
        vendor-files (for [f (file-seq (io/file d "vendor")) :when (.isFile f)] (rel f))]
    (->> (concat bundle-files vendor-files)
         distinct
         (filter (fn [p] (let [f (io/file d p)] (and (.exists f) (.isFile f)))))
         vec)))

(defn- read-script []
  (let [f (script-path)]
    (when (.exists f) (slurp f :encoding "UTF-8"))))

(defn- changelog-path [] (io/file @node-dir "CHANGELOG.md"))

(defn- read-changelog []
  (let [f (changelog-path)]
    (when (.exists f) (slurp f :encoding "UTF-8"))))

(defn- changelog-section
  "The `## [<version>]` section of a Keep-a-Changelog markdown: the header line
  through the next `## ` header (exclusive). nil when the version is absent."
  [md version]
  (when (seq md)
    (let [lines (vec (str/split-lines md))
          re (re-pattern (str "^##\\s+\\[?v?" (java.util.regex.Pattern/quote version) "\\]?\\b"))
          idx (first (keep-indexed (fn [i l] (when (re-find re l) i)) lines))]
      (when (some? idx)
        (let [end (or (first (keep-indexed (fn [i l] (when (and (> i idx) (str/starts-with? l "## ")) i)) lines))
                      (count lines))]
          (str/join "\n" (subvec lines idx end)))))))

(defn- read-bytes ^bytes [^File f]
  (Files/readAllBytes (.toPath f)))

(defn- sha256-hex ^String [^bytes b]
  (let [md (MessageDigest/getInstance "SHA-256")]
    (apply str (map #(format "%02x" (bit-and % 0xff)) (.digest md b)))))

(defn- parse-version [src]
  (second (re-find #"const\s+VERSION\s*=\s*['\"]([0-9][^'\"]*)['\"]" (or src ""))))

(defn- json-resp [status obj]
  {:status status
   :headers {"Content-Type" "application/json; charset=utf-8"
             "Cache-Control" "no-store"}
   :body (json/write-str obj)})

(defn- safe-rel?
  "A bundle-relative path: no leading slash, no `..`, no absolute segments."
  [p]
  (and (string? p) (seq p)
       (not (str/starts-with? p "/"))
       (not (some #(= ".." %) (str/split p #"/")))
       (not (str/includes? p "\\"))
       (every? (complement str/blank?) (str/split p #"/"))))

(defn- bundle-manifest
  "The manifest for the node bundle at the node dir: each file with its
  sha256 + size + url."
  []
  (let [d (io/file @node-dir)
        files (for [p (concat [script-name] (bundle-dir))
                    :let [f (io/file d p)]
                    :when (and (.exists f) (.isFile f))]
                (let [b (read-bytes f)]
                  {:path p
                   :sha256 (sha256-hex b)
                   :size (alength b)
                   :url (str "/api/version/file/" p)}))]
    (vec files)))

(defn version-info []
  (if-let [src (read-script)]
    (let [v (parse-version src)]
      (if (seq v)
        {:ok true
         :version v
         :sha256 (sha256-hex (.getBytes ^String src "UTF-8"))
         :size (count (.getBytes ^String src "UTF-8"))
         :script_url "/api/version/script"
         :bundle_url "/api/version/bundle"
         :changelog_url "/api/version/changelog"}
        {:ok false :error "could not parse VERSION from script"}))
    {:ok false :error "no node script on the hub"}))

(defn- contentType [p]
  (cond
    (str/ends-with? p ".mjs") "text/javascript; charset=utf-8"
    (str/ends-with? p ".js") "text/javascript; charset=utf-8"
    (str/ends-with? p ".json") "application/json; charset=utf-8"
    (str/ends-with? p ".md") "text/markdown; charset=utf-8"
    :else "application/octet-stream"))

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

      (and (= method :get) (= path "/api/version/bundle"))
      (let [v (version-info)]
        (json-resp 200 {:ok true
                        :version (:version v)
                        :files (bundle-manifest)}))

      (and (= method :get) (str/starts-with? path "/api/version/file/"))
      (let [rel (java.net.URLDecoder/decode (subs path (count "/api/version/file/")) "UTF-8")
            f (io/file @node-dir rel)]
        (if (and (safe-rel? rel) (.exists f) (.isFile f)
                 ;; confine to the node dir after resolution
                 (str/starts-with? (.getCanonicalPath f) (str (.getCanonicalPath (io/file @node-dir)) File/separator)))
          {:status 200
           :headers {"Content-Type" (contentType rel)
                     "Cache-Control" "no-store"}
           :body (read-bytes f)}
          (json-resp 404 {:ok false :error "not found"})))

      (and (= method :get) (= path "/api/version/changelog"))
          (if-let [md (read-changelog)]
            {:status 200
             :headers {"Content-Type" "text/markdown; charset=utf-8"
                       "Cache-Control" "no-store"}
             :body md}
            (json-resp 404 {:ok false :error "no changelog on the hub"}))

          (and (= method :get) (str/starts-with? path "/api/version/changelog/"))
          (let [want (-> (subs path (count "/api/version/changelog/"))
                         (java.net.URLDecoder/decode "UTF-8")
                         (str/replace #"^v" ""))]
            (if-let [sec (and (re-find #"^[0-9][0-9A-Za-z.+-]*$" want)
                              (changelog-section (read-changelog) want))]
              {:status 200
               :headers {"Content-Type" "text/markdown; charset=utf-8"
                         "Cache-Control" "no-store"}
               :body sec}
              (json-resp 404 {:ok false :error "no changelog entry for that version"})))

          :else nil)))
