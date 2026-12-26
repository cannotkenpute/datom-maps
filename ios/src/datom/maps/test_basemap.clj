(ns datom.maps.test-basemap
  (:require [datom.maps.basemap :as basemap]))

(defn -main [& _]
  (let [config basemap/config]
    (assert (= "https://tile.openstreetmap.org/{z}/{x}/{y}.png" (:tile-template config)))
    (assert (= "© OpenStreetMap contributors" (:attribution config)))
    (assert (= "https://www.openstreetmap.org/copyright" (:attribution-url config)))
    (assert (= "DatomMaps/1.0 (iOS; world.datom.maps)" (:user-agent config)))
    ;; Tile caching/retry tuning keys present and sane.
    (assert (= 19 (:tile-max-zoom config)))
    (assert (= 2 (:tile-retry-count config)))
    (assert (= 250 (:tile-retry-base-delay-ms config)))
    (assert (= 15 (:tile-timeout-seconds config)))
    (assert (= 8 (:tile-cache-memory-mb config)))
    (assert (= 64 (:tile-cache-disk-mb config)))
    ;; Retry classification: transient only.
    (assert (true? (basemap/retryable-failure? nil true)))          ; network error
    (assert (true? (basemap/retryable-failure? 500 false)))         ; server error
    (assert (true? (basemap/retryable-failure? 429 false)))         ; rate limit
    (assert (true? (basemap/retryable-failure? 503 false)))         ; server error
    (assert (false? (basemap/retryable-failure? 404 false)))        ; permanent
    (assert (false? (basemap/retryable-failure? 404 true)))         ; HTTP response overrides transport flag
    (assert (true? (basemap/retryable-failure? 429 true)))          ; transient response
    (assert (true? (basemap/retryable-failure? 500 true)))          ; transient response
    (assert (false? (basemap/retryable-failure? 400 false)))        ; permanent
    (assert (false? (basemap/retryable-failure? nil false)))        ; unknown -> no retry
    ;; Backoff: 250, 500, clamped at 2000.
    (assert (= 250 (basemap/retry-delay-ms config 1)))
    (assert (= 500 (basemap/retry-delay-ms config 2)))
    (assert (= 2000 (basemap/retry-delay-ms config 4)))
    ;; Large retry counters must saturate without integer overflow.
    (assert (= 2000 (basemap/retry-delay-ms config 100000)))
    (assert (= 2000 (basemap/retry-delay-ms (assoc config :tile-retry-base-delay-ms 3000) 1)))
    ;; Policy: retries bounded by :tile-retry-count; permanent failures never retried.
    (assert (= {:retry? true :delay-ms 250} (basemap/tile-retry-policy config 1 503 false)))
    (assert (= {:retry? true :delay-ms 500} (basemap/tile-retry-policy config 2 nil true)))
    (assert (nil? (basemap/tile-retry-policy config 1 404 true))) ; status is authoritative
    (assert (= {:retry? true :delay-ms 250} (basemap/tile-retry-policy config 1 429 true)))
    (assert (= {:retry? true :delay-ms 250} (basemap/tile-retry-policy config 1 500 true)))
    (assert (nil? (basemap/tile-retry-policy config 3 503 false)))  ; exceeded count
    (assert (nil? (basemap/tile-retry-policy config 1 404 false)))  ; permanent 4xx
    (assert (nil? (basemap/tile-retry-policy config 0 503 false)))  ; non-positive attempt
    (assert (nil? (basemap/tile-retry-policy config 1 nil false)))  ; unknown status
    ;; A server-provided status at the edge of HTTP 5xx remains transient;
    ;; the retry budget is controlled solely by the configured attempt count.
    (assert (= {:retry? true :delay-ms 1000}
               (basemap/tile-retry-policy (assoc config :tile-retry-count 3) 3 599 false)))
    ;; Longer configured retry budgets still honor the hard 2-second backoff cap.
    (assert (= {:retry? true :delay-ms 2000}
               (basemap/tile-retry-policy (assoc config :tile-retry-count 5) 5 503 false)))
    (assert (false? (basemap/retryable-failure? 600 false)))
    (assert (false? (basemap/retryable-failure? 499 false)))
    (assert (true? (basemap/retryable-failure? 429 false)))
    (assert (true? (basemap/retryable-failure? 500 false)))
    (assert (nil? (basemap/tile-retry-policy (assoc config :tile-retry-count 0)
                                             1 503 false)))
    (println "Native basemap configuration and tile retry policy verified")))
