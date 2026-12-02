(require '[clojure.data.json :as json]
         '[datom.maps.native-contributions :as flow])

(defn check [label expected actual]
  (when-not (= expected actual)
    (throw (ex-info label {:expected expected :actual actual}))))
(defn event [state name & [data]] (flow/step state name data))
(def ids #{"a+ 福&" "other"})
(defn open [place available]
  (event (flow/initial ids) "open" {"place" place "available" available}))
(defn response [state effect status body]
  (event state "response" {"id" (get-in state [:request :id]) "status" status "body" body}))
(def ready (response (open "a+ 福&" true) "get" 200 {"count" 0 "reviews" [] "photos" []}))
(def jpeg "data:image/jpeg;base64,/9j/2Q==")

(check "missing API does not request" nil (:request (open "a+ 福&" false)))
(check "unknown exact place does not request" nil (:request (open "A+ 福&" true)))
(check "GET contract carries literal ID" {:id 1 :method "GET" :path "/api/place-contributions" :place "a+ 福&"}
       (:request (open "a+ 福&" true)))
(check "do not display a successful empty state for malformed responses" :failed
       (:phase (response (open "a+ 福&" true) "get" 200 {})))
(check "load error supports retry" "GET" (get-in (event (response (open "a+ 福&" true) "get" 403 nil) "reload") [:request :method]))
(check "text-only does not write" nil (:request (event ready "submit" {"text" "hi"})))
(check "invalid stars do not write" nil (:request (event ready "submit" {"stars" 6 "text" "hi"})))
(def picking (event ready "pick"))
(check "picker is a Jolt effect" true (:pick (flow/view picking)))
(check "failed picker cannot turn a rating into a photo post" false
       (:hasPhoto (flow/view (event (event (event picking "photo" {"uri" jpeg}) "pick") "photo" {"failed" true}))))
(def photo-ready (event picking "photo" {"uri" jpeg}))
(def submitting-photo (event photo-ready "submit" {"text" "  "}))
(check "photo-only exact anonymous payload" {:place "a+ 福&" :stars nil :text "" :photo jpeg}
       (get-in submitting-photo [:request :payload]))
(def sending (event ready "submit" {"stars" 4 "text" "　好吃 🍜　"}))
(check "POST contract" {:id 2 :method "POST" :path "/api/place-contributions"
                        :payload {:place "a+ 福&" :stars 4 :text "好吃 🍜" :photo nil}}
       (:request sending))
(check "duplicate tap emits no POST" nil (:request (event sending "submit" {"stars" 4})))
(check "stale results ignored" :sending (:phase (event sending "response" {"id" 1 "status" 403})))
(check "rate limit safely permits correction / explicit retry" :ready (:phase (response sending "post" 429 {})))
(check "transport failure might already have written" :uncertain (:phase (response sending "post" 0 nil)))
(check "uncertain submission cannot be immediately duplicated" nil (:request (event (response sending "post" 500 nil) "submit" {"stars" 4})))
(check "only a real pending receipt is success" :uncertain (:phase (response sending "post" 201 {"id" "a" "status" "approved"})))
(def accepted (response sending "post" 201 {"id" "abc" "status" "pending"}))
(check "receipt is shown, not appended to approved content" ["abc" []] ((juxt :receipt :reviews) (flow/view accepted)))
(def public-data {"reviews" [{"id" "r" "stars" 4 "text" "好吃" "created_at" 10}]
                  "photos" [{"id" "p" "photo" jpeg "created_at" 11}]
                  "count" 1 "average" 4.0})
(def displayed (flow/view (response (open "a+ 福&" true) "get" 200 public-data)))
(check "approved API response renders multilingual content and photo" ["好吃" jpeg]
       [(get-in displayed [:reviews 0 "text"]) (get-in displayed [:photos 0 "photo"])])
(check "JSON bridge transport preserves exact input" "a+ 福&" (get (json/read-str (json/write-str (:request (open "a+ 福&" true)))) "place"))
(println "Native contribution workflow tests passed")
