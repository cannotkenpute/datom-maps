(require '[clojure.edn :as edn] '[datom.maps.contribution-policy :as p])

(def places #{"place:one" "place:二"})
(def empty-rating {"place" "place:one" "stars" 4})
(defn check [label expected actual]
  (when-not (= expected actual)
    (throw (ex-info label {:expected expected :actual actual}))))

(let [clean (fn [_] nil)]
  (check "anonymous multilingual review"
         {:ok {:place "place:二" :stars 4 :text "你好 🍜" :photo nil}}
         (p/validate-submission places {"place" "place:二" "stars" 4 "text" "\u3000你好 🍜\u00a0"} clean))
  (doseq [[label data status message]
          [["reject metadata" (assoc empty-rating "wallet" "private") 400 "Invalid submission"]
           ["reject non-object" [] 400 "Invalid submission"]
           ["exact place" (assoc empty-rating "place" "place:one ") 404 "Unknown place"]
           ["boolean stars" (assoc empty-rating "stars" true) 400 "Stars must be an integer from 1 to 5"]
           ["float stars" (assoc empty-rating "stars" 4.0) 400 "Stars must be an integer from 1 to 5"]
           ["out of range" (assoc empty-rating "stars" 6) 400 "Stars must be an integer from 1 to 5"]
           ["explicit null text" (assoc empty-rating "text" nil) 400 "Invalid text"]
           ["length before trim" (assoc empty-rating "text" (apply str (repeat 2001 " "))) 400 "Invalid text"]
           ["bad photo" (assoc empty-rating "photo" "data:image/png;base64,AAAA") 400 "Invalid photo"]
           ["rating required for text" {"place" "place:one" "text" "abc"} 400 "Provide a rating or photo; text requires a rating"]]]
    (check label {:status status :error message} (p/validate-submission places data clean)))
  (let [text (apply str (repeat 2000 "🍜"))]
    (check "Unicode code point limit" text (get-in (p/validate-submission places (assoc empty-rating "text" text) clean) [:ok :text])))
  (check "photo-only via codec" {:ok {:place "place:one" :stars nil :text "" :photo "data:image/jpeg;base64,/9j/"}}
         (p/validate-submission places {"place" "place:one" "photo" "data:image/png;base64,AAAA"}
                                (constantly "data:image/jpeg;base64,/9j/")))
  (check "photo adapter cannot return original PNG" {:status 400 :error "Invalid photo"}
         (p/validate-submission places (assoc empty-rating "photo" "data:image/png;base64,AAAA")
                                (constantly "data:image/png;base64,AAAA"))))

(defn submit [data client events]
  (p/plan-submission places data (constantly nil)
    {:client client :now 100 :rate-events events :rate-limit 2 :rate-window 10
     :id "new" :timestamp "2026-12-02T00:00:00Z"}))

(let [events [{:client "same" :created 89} {:client "same" :created 90}
              {:client "other" :created 100}]]
  (check "pending anonymous record and separate rate event"
    {:ok {:receipt {:id "new" :status "pending"}
          :record {:id "new" :place "place:one" :stars 4 :text "" :photo nil :status "pending" :created 100}
          :rate-event {:client "same" :created 100}
          :audit-event {:contribution_id "new" :event "submitted" :status "pending" :timestamp "2026-12-02T00:00:00Z"}}}
    (submit empty-rating "same" events))
  (check "inclusive rate window" {:status 429 :error "Rate limit exceeded"}
         (submit empty-rating "same" (conj events {:client "same" :created 100})))
  (check "invalid client" {:status 400 :error "Invalid client"} (submit empty-rating "" events))
  (check "invalid payload precedes rate check" {:status 404 :error "Unknown place"}
         (submit {} "same" (conj events {:client "same" :created 100}))))

(def rows
  [{:id "b" :place "place:one" :status "approved" :created 30 :stars 5 :text "汤" :photo nil :client "never public"}
   {:id "a" :place "place:one" :status "approved" :created 30 :stars 4 :text "茶" :photo "data:image/jpeg;base64,/9j/"}
   {:id "photo" :place "place:one" :status "approved" :created 20 :stars nil :text "" :photo "data:image/jpeg;base64,/9j/"}
   {:id "private" :place "place:one" :status "pending" :created 40 :stars 1 :text "secret"}
   {:id "rejected" :place "place:one" :status "rejected" :created 50 :stars 1 :text "secret"}
   {:id "other" :place "place:二" :status "approved" :created 80 :stars 1 :text "other"}])

(check "approved exact place, order, allowlist, photo-only not a review"
  {:ok {:reviews [{:id "a" :stars 4 :text "茶" :created_at 30}
                  {:id "b" :stars 5 :text "汤" :created_at 30}]
        :photos [{:id "a" :photo "data:image/jpeg;base64,/9j/" :created_at 30}
                 {:id "photo" :photo "data:image/jpeg;base64,/9j/" :created_at 20}]
        :average 4.5 :count 2}}
  (p/project-public places rows "place:one"))
(check "empty projection" {:ok {:reviews [] :photos [] :average nil :count 0}}
       (p/project-public places [] "place:one"))
(check "unknown public place" {:status 404 :error "Unknown place"}
       (p/project-public places rows "place:二 "))

(doseq [status ["approved" "rejected" "pending"]]
  (check "all moderation transitions, including no-op, append an event"
    {:ok {:update {:id "private" :status status}
          :audit-event {:contribution_id "private" :event "moderated" :status status :timestamp "stamp"}}}
    (p/plan-moderation #{"private"} "private" status "stamp")))
(check "bad status precedes lookup" {:status 400 :error "Invalid status"}
       (p/plan-moderation #{} "missing" "all" "stamp"))
(check "unknown moderation target" {:status 404 :error "Not found"}
       (p/plan-moderation #{} "missing" "rejected" "stamp"))
(check "deletion prohibited" {:status 405 :error "Deletion is disabled"} (p/plan-delete "private"))
(check "private queue defaults to pending without exposing photo or client"
       {:ok [{:id "private" :place "place:one" :status "pending" :created 40 :stars 1 :text "secret" :has_photo 0}]}
       (p/list-private rows))
(check "moderator list includes all statuses in creation order" ["photo" "b" "a" "private" "rejected" "other"]
       (mapv :id (:ok (p/list-private rows "all"))))
(check "moderator list rejects invalid status" {:status 400 :error "Invalid status"} (p/list-private rows nil))
(check "moderator can inspect sanitized photo without client"
       {:ok {:id "b" :place "place:one" :status "approved" :created 30 :stars 5 :text "汤" :photo nil}}
       (p/inspect-private rows "b"))
(check "moderator inspect rejects unknown ID" {:status 404 :error "Not found"} (p/inspect-private rows "unknown"))
(println "Jolt contribution policy checks passed")

;; Optional EDN fixture generated by running Python ContributionStore in an
;; isolated temporary directory. Expected values are oracle outputs, not inputs
;; to the policy under test (except codec bytes supplied by the oracle adapter).
(when-let [path (first *command-line-args*)]
  (let [{:keys [checks codec]} (edn/read-string (slurp path))]
    (doseq [{:keys [op data client events rows id status expected]} checks]
      (check (str "Python oracle: " op)
             expected
             (case op
               :submit (let [result (p/plan-submission places data #(get codec %)
                                      {:client client :now 100 :rate-events events :rate-limit 2 :rate-window 10
                                       :id "oracle" :timestamp "oracle"})]
                         (if-let [receipt (get-in result [:ok :receipt])]
                           (dissoc receipt :id) result))
               :project (p/project-public places rows id)
               :list (p/list-private rows status)
               :inspect (p/inspect-private rows id)
               :moderate (let [result (p/plan-moderation (set (map :id rows)) id status "oracle")]
                           (if-let [event (get-in result [:ok :audit-event])]
                             (dissoc event :timestamp) result)))))
    (println "Python ContributionStore comparisons passed:" (count checks))))
