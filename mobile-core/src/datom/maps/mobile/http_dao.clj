(ns datom.maps.mobile.http-dao
  "datom.maps on the JVM: serves the same `http-server/handler` through the
   datom.world `dao.stream.http` boundary (vendored under
   `vendor/dao-stream`). Requests land as `:http/request` events in an ingress
   ringbuffer; a single owner thread answers each by appending `:http/head`,
   `:http/chunk` and `:http/end` effects to the egress ringbuffer, and
   `dao.stream.http/egress-step` writes them to http-kit sockets.

   Run:  clojure -M:dao-stream -m datom.maps.mobile.http-dao [port]"
  (:require [clojure.string :as str]
            [dao.stream :as stream]
            [dao.stream.http :as http]
            [dao.stream.http.jvm :as jvm]
            [dao.stream.ringbuffer :as ring]
            [datom.maps.mobile.ffi :as ffi]
            [datom.maps.mobile.http-server :as server]
            [datom.maps.mobile.storefronts :as storefronts]))

(defn- medium [capacity]
  (:dao.stream/handle
    (ring/create! {:dao.stream/type :dao.stream/ringbuffer
                   :dao.stream.ringbuffer/capacity capacity})))

(def ^:private admission
  {:retention :evict-oldest :capacity 256 :value-domain :portable-values
   :lifetime :outlives-boundary})

(defn- make-boundary
  ([ingress egress] (make-boundary ingress egress {}))
  ([ingress egress {:keys [max-open max-body]
                    :or {max-open 128 max-body (* 4 1024 1024)}}]
   (http/make-boundary
     {:ingress {:dao.stream/handle ingress :dao.stream/surface #{:writer}}
      :ingress-admission admission
      :egress {:dao.stream/handle egress :dao.stream/surface #{:reader}}
      :http/max-open max-open
      :http/max-body-bytes max-body})))

(defn- request->handler-input [ev]
  (let [path (or (:http/path ev) "/")
        query (:http/query ev)
        target (str path (when (and query (pos? (count (str query)))) (str "?" query)))]
    {:method (:http/method ev)
     :target target
     :headers (or (:http/headers ev) {})
     :body (:http/body ev)}))

(defn- respond! [egress exchange {:keys [status headers body]}]
  (stream/append! egress {:http/exchange exchange :http/effect :http/head
                          :http/status (or status 200)
                          :http/headers (or headers {"content-type" "text/plain"})})
  (when (and body (pos? (count (str body))))
    (stream/append! egress {:http/exchange exchange :http/effect :http/chunk
                            :http/body (if (bytes? body) body (str body))}))
  (stream/append! egress {:http/exchange exchange :http/effect :http/end}))

(defn- answer! [egress ev]
  (let [exchange (:http/exchange ev)
        resp (try
               (server/handler (request->handler-input ev))
               (catch Throwable e
                 {:status 500
                  :headers {"content-type" "text/plain"}
                  :body (str "internal error: " (.getMessage e))}))]
    (try
      (respond! egress exchange resp)
      (catch Throwable e
        (try
          (respond! egress exchange {:status 500
                                     :headers {"content-type" "text/plain"}
                                     :body (str "egress error: " (.getMessage e))})
          (catch Throwable _ nil))))))

(defn- drain! [ingress cursor egress]
  (loop [c cursor]
    (let [r (stream/next ingress c)
          outcome (:dao.stream/outcome r)]
      (if (= :dao.stream/ok outcome)
        (let [ev (:dao.stream/value r)
              c' (:dao.stream/cursor r)]
          (when (= :http/request (:http/event ev))
            (answer! egress ev))
          (recur c'))
        c))))

(defn serve!
  "Start the dao.stream.http boundary listener and block in the owner loop.
   Returns the listener map when `:block?` is false (used by tests)."
  [port & [{:keys [host block?] :or {host "0.0.0.0" block? true}}]]
  (let [ingress (medium 256)
        egress (medium 256)
        boundary (make-boundary ingress egress)
        listener (jvm/listen! boundary {:host host :port port})
        running (atom true)
        cursor (atom (:dao.stream/cursor (stream/cursor ingress :dao.stream/oldest)))]
    (println (str "datom.maps mobile-core + dao.stream.http listening on http://"
                  host ":" (:http.jvm/port listener)))
    (flush)
    (let [loop! (fn []
                  (while @running
                    (let [c (drain! ingress @cursor egress)]
                      (reset! cursor c))
                    (http/egress-step boundary)
                    (Thread/sleep 1)))]
      (if block?
        (do
          (.addShutdownHook (Runtime/getRuntime)
                            (Thread. (fn [] (reset! running false) (http/stop! boundary) (jvm/stop-listening! listener))))
          (loop!)
          nil)
        {:listener listener :boundary boundary :ingress ingress :egress egress
         :step! (fn []
                  (let [c (drain! ingress @cursor egress)]
                    (reset! cursor c)
                    (http/egress-step boundary)))
         :stop! (fn [] (reset! running false) (http/stop! boundary) (jvm/stop-listening! listener))}))))

(defn initialize! [storage-dir]
  (.mkdirs (java.io.File. ^String storage-dir))
  (ffi/initialize! (or (System/getenv "DATOM_PLACES_PATH") "../ios/resources/places.json")
                   "../ios/resources/search.edn"
                   storage-dir)
  (storefronts/init! storage-dir))

(defn -main [& args]
  (let [port (if-let [p (first args)] (Integer/parseInt p) 8788)
        storage-dir (or (System/getenv "DATOM_STORAGE_DIR") "/tmp/datom-mobile-dao-stream")]
    (initialize! storage-dir)
    (serve! port {:host (or (System/getenv "DATOM_MAPS_HOST") "0.0.0.0")})))
