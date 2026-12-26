(ns datom.maps.basemap)

(def config
  {:tile-template "https://tile.openstreetmap.org/{z}/{x}/{y}.png"
   :attribution "© OpenStreetMap contributors"
   :attribution-url "https://www.openstreetmap.org/copyright"
   :user-agent "DatomMaps/1.0 (iOS; world.datom.maps)"
   ;; OSM tile caching/retry tuning. Policy lives here (Jolt); the platform
   ;; renderer is a thin adapter that applies these numbers to its URL session.
   :tile-max-zoom 19
   :tile-retry-count 2
   :tile-retry-base-delay-ms 250
   :tile-timeout-seconds 15
   :tile-cache-memory-mb 8
   :tile-cache-disk-mb 64})

(defn retryable-failure?
  "A tile fetch is worth retrying only for transient failures: a network error
  (timeout, dropped connection), a server error (5xx), or a rate-limit (429).
  Client errors (other 4xx) are permanent and must not be retried."
  [status error?]
  (boolean (if status
             (or (<= 500 status 599) (= 429 status))
             error?)))

(defn retry-delay-ms
  "Exponential backoff starting at :tile-retry-base-delay-ms, doubling each
  attempt and clamped at 2s. `attempt` is 1-based (the first retry is 1)."
  [config attempt]
  (let [base (get config :tile-retry-base-delay-ms 250)
        cap-attempt (if (>= base 2000)
                      1
                      (inc (long (Math/ceil (/ (Math/log (/ 2000 base))
                                                (Math/log 2))))))]
    ;; Once the cap is reached, stop before exponentiation/casting can overflow
    ;; for a long-lived or malformed retry counter.
    (if (>= attempt cap-attempt)
      2000
      (min (* base (long (Math/pow 2 (dec attempt)))) 2000))))

(defn tile-retry-policy
  "Decide whether to retry a failed tile load. `attempt` is the 1-based retry
  number. Returns nil when no retry is allowed, else {:retry? true :delay-ms n}.
  A nil status with error? false (or a missing status) is treated as non-retryable
  rather than guessed, so the adapter never re-fetches a definite 4xx."
  [config attempt status error?]
  (when (and (integer? attempt) (pos? attempt)
             (<= attempt (get config :tile-retry-count 2))
             (retryable-failure? status error?))
    {:retry? true :delay-ms (retry-delay-ms config attempt)}))
