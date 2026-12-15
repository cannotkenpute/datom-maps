(ns datom.maps.mobile.datom-http
  "Minimal JSON-over-HTTP API over datom.maps.mobile.datom-store (http-kit).

  Routes (JSON keys are strings; entity ids are integers as strings; attrs
  are \"shop/name\" style strings):
    GET  /health                         -> {\"ok\": true ...}
    POST /tx        {datoms: [[e a v] ...] }  or {entities: [{db/id 16 :shop/name ..}]}
                                         -> {\"tx\" n \"head\" .. \"count\" k}
    POST /retract   {e 16 a \"shop/name\" v \"x\"} -> {\"tx\" n \"head\" .. \"count\" k}
    GET  /entity/:e                      -> {attr: value ...}
    GET  /entity/:e/*attr                -> value (404 when absent)
    GET  /query?prefix=&attr=            -> {\"datoms\": [[e a v] ...]}
    GET  /q?q=<EDN query>                -> {\"rows\": [[...] ...]}  (Datalog)
    GET  /d5/:e                          -> d5 document

  Run: java -cp \"$CP\" clojure.main -m datom.maps.mobile.datom-http 8789
  Dir: env DATOM_STORE_DIR, or --dir arg, default ./datom-store."
  (:require [clojure.data.json :as json]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [datom.maps.mobile.datom-store :as ds]
            [org.httpkit.server :as http]))

(defn- body-str
  "Slurp the raw request body as UTF-8 text (http-kit :body is an InputStream)."
  [req]
  (let [b (:body req)]
    (cond
      (string? b) b
      (nil? b) ""
      :else (with-open [in b]
              (slurp in)))))

(defn- json-resp [status obj]
  {:status status
   :headers {"content-type" "application/json; charset=utf-8"}
   :body (json/write-str obj)})

(defn- parse-int [s]
  (or (try (Long/parseLong (str/trim (str s))) (catch Exception _ nil)) s))

(defn- err [status msg data] (json-resp status (merge {:error msg} data)))

(defn handler [{:keys [request-method uri query-string] :as req}]
  (let [body (when (= :post request-method) (or (body-str req) ""))
        jbody (when (and (string? body) (not (str/blank? body)))
                (try (json/read-str body) (catch Exception _ ::bad-json)))]
    (cond
      (and (= :post request-method) (= ::bad-json jbody))
      (err 400 "invalid JSON" {})

      (and (= :get request-method) (= uri "/health"))
      (json-resp 200 {"ok" true "protocol" "datom.world/d5" "head" (ds/head) "count" (ds/log-count)})

      (and (= :post request-method) (= uri "/tx"))
      (let [datoms (get jbody "datoms")
            ents (get jbody "entities")
            tx-items (cond (seq datoms) (vec (for [d datoms
                                                   :when (and (sequential? d) (>= (count d) 3))]
                                               [(parse-int (nth d 0)) (nth d 1) (nth d 2)]))
                           (seq ents) (vec ents)
                           :else nil)]
        (if (empty? tx-items)
          (err 400 "body needs {datoms: [[e a v] ...]} or {entities: [...]}" {})
          (try (json-resp 200 (let [r (ds/transact! tx-items)]
                                {"tx" (:tx r) "head" (:head r) "count" (:count r)}))
               (catch Exception e (err 422 (str e) {})))))

      (and (= :post request-method) (= uri "/retract"))
      (let [e (get jbody "e") a (get jbody "a") v (if (contains? jbody "v") (get jbody "v") ::missing)]
        (if (or (nil? e) (nil? a) (= ::missing v))
          (err 400 "body needs {e, a, v}" {})
          (try (json-resp 200 (let [r (ds/retract! (parse-int e) a v)]
                                {"tx" (:tx r) "head" (:head r) "count" (:count r)}))
               (catch Exception ex (err 422 (str ex) {})))))

      (and (= :get request-method) (str/starts-with? uri "/query"))
      (let [params (into {} (for [kv (str/split (or query-string "") #"&")
                                  :let [[k v] (str/split kv #"=" 2)]
                                  :when k]
                              [(java.net.URLDecoder/decode k "UTF-8")
                               (java.net.URLDecoder/decode (or v "") "UTF-8")]))
            ds' (ds/scan (let [p (get params "prefix")] (when (and p (seq p)) p))
                         (let [a (get params "attr")] (when (and a (seq a)) a)))]
        (json-resp 200 {"datoms" (vec ds')}))

      (and (= :get request-method) (= uri "/q"))
      (let [params (into {} (for [kv (str/split (or query-string "") #"&")
                                  :let [[k v] (str/split kv #"=" 2)]
                                  :when k]
                              [(java.net.URLDecoder/decode k "UTF-8")
                               (java.net.URLDecoder/decode (or v "") "UTF-8")]))
            qstr (get params "q")]
        (try (let [qf (edn/read-string qstr)
                   rows (ds/query qf)]
               (json-resp 200 {"rows" (vec rows)}))
             (catch Exception e (err 400 (str e) {}))))

      (and (= :get request-method) (str/starts-with? uri "/d5/"))
      (let [e (java.net.URLDecoder/decode (subs uri 4) "UTF-8")]
        (try (json-resp 200 (ds/d5-doc (parse-int e)))
             (catch Exception ex (err 404 (str ex) {}))))

      (and (= :get request-method) (str/starts-with? uri "/entity/"))
      (let [rest-path (subs uri 8)
            parts (str/split rest-path #"/" 2)
            e (java.net.URLDecoder/decode (first parts) "UTF-8")
            attr (second parts)]
        (if attr
          (let [a (java.net.URLDecoder/decode attr "UTF-8")
                v (ds/entity-attr (parse-int e) a)]
            (if (nil? v) (err 404 "no such attribute" {"entity" e "attr" a})
                (json-resp 200 {"value" v})))
          (try (json-resp 200 (ds/entity->map (parse-int e)))
               (catch Exception ex (err 400 (str ex) {})))))

      :else (err 404 "not found" {"uri" uri}))))

(defn -main
  "Start the datom HTTP API. Args: [port] or [--dir path] [port]
  Env: DATOM_STORE_DIR."
  [& args]
  (let [args (vec args)
        di (first (keep-indexed (fn [i a] (when (= "--dir" a) (inc i))) args))
        dir (or (when di (nth args di)) (System/getenv "DATOM_STORE_DIR") "./datom-store")
        port (or (some->> args (filter #(re-matches #"\d+" (str %))) last Long/parseLong) 8789)
        _ (ds/open-store! {:dir dir})
        server (http/run-server handler {:port (int port)})
        stop #(do (server) (ds/close-store!))]
    (println (str "datom HTTP API on :" port " dir=" dir " head=" (ds/head)))
    (flush)
    (.addShutdownHook (Runtime/getRuntime) (Thread. ^Runnable stop))
    (while true (Thread/sleep 60000))))
