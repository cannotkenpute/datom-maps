(require '[datom.maps.navigation :as nav])

(let [id " Đà/東京+%2F?#😀 "
      escaped "%20%C4%90%C3%A0%2F%E6%9D%B1%E4%BA%AC%2B%252F%3F%23%F0%9F%98%80%20"]
  (assert (= (str "/maps/mobile/" escaped) (nav/share-path id)))
  (assert (= id (nav/place-id-from-path (str "/maps/" escaped))))
  (assert (= id (nav/place-id-from-path (str (nav/share-path id) "/"))))
  (assert (= "a+b" (nav/place-id-from-path "/maps/a+b")))
  (assert (= "%FF" (nav/place-id-from-path "/maps/%25FF")))
  (doseq [path [nil "/maps" "/maps/" "/maps/mobile" "/maps/mobile/"
                "/maps/a/b" "/maps/a//" "/maps/%" "/maps/%GG" "/maps/%FF"
                "/maps/%ED%A0%80" "/maps/a?x=1" "/maps/a#here" "/else/a"]]
    (assert (nil? (nav/place-id-from-path path)) path))
  (doseq [bad [nil 42 "" "." ".."]]
    (assert (nil? (nav/share-path bad)))))
(println "Navigation route tests passed")

(let [catalog #{"Đà/Nẵng" "abc" "ABC"}
      step (fn [state event] (nav/transition catalog state event))
      initial nav/initial-state
      edited (step initial {:type :edit-query :query "  ĐÀ  "})
      submit (fn [state available?]
               (step state {:type :submit-search :available? available?}))
      pending (submit edited true)
      request (:request pending)
      completed (fn [state ids]
                  (step state {:type :search-results :token (:token request) :ids ids}))
      results (completed pending ["ABC" "abc" "missing" "ABC" "Đà/Nẵng"])
      changed (step pending {:type :edit-query :query "abc"})]
  (assert (= {:token 1 :query "ĐÀ"} request))
  (assert (= pending (submit pending true)))
  (assert (= initial (submit initial true)))
  (assert (= :search-unavailable (:status (submit edited false))))
  (assert (= :search-unavailable (:status (completed pending nil))))
  (assert (= :no-matches (:status (completed pending []))))
  (assert (= :catalog-mismatch (:status (completed pending ["đà/nẵng"]))))
  (assert (= ["ABC" "abc" "Đà/Nẵng"] (:result-ids results)))
  (assert (nil? (:request results)))
  (assert (= changed (completed changed ["ABC"])))
  (assert (= 2 (get-in (submit changed true) [:request :token])))
  (assert (= [] (:result-ids (step results {:type :edit-query :query ""})))))
(println "Navigation search tests passed")

(let [catalog #{"Đà/Nẵng" "abc" "ABC"}
      step (fn [state event] (nav/transition catalog state event))
      initial nav/initial-state
      pending (-> initial
                  (step {:type :edit-query :query "a"})
                  (step {:type :submit-search :available? true}))
      reply {:type :search-results :token 1 :ids ["abc"]}
      results (step pending reply)
      selected (step results {:type :select-result :id "abc"})
      linked (step pending {:type :open-link :path (nav/share-path "Đà/Nẵng")})
      missing (step selected {:type :open-link :path "/maps/Abc"})
      invalid (step selected {:type :open-link :path "/maps/%FF"})]
  (assert (= results (step results {:type :select-result :id "ABC"})))
  (assert (= "abc" (:selected-id selected)))
  (assert (= "a" (:query selected)))
  (assert (empty? (:result-ids selected)))
  (assert (= "ABC" (:selected-id (step selected {:type :select-pin :id "ABC"}))))
  (assert (= selected (step selected {:type :select-pin :id "Abc"})))
  (assert (nil? (:selected-id (step selected {:type :dismiss-place}))))
  (assert (= "abc" (:selected-id (step selected {:type :edit-query :query "new"}))))
  (assert (= "Đà/Nẵng" (:selected-id linked)))
  (assert (nil? (:request linked)))
  (assert (= linked (step linked reply)))
  (assert (= [:place-not-found "abc"] ((juxt :link-status :selected-id) missing)))
  (assert (= [:invalid-link "abc"] ((juxt :link-status :selected-id) invalid)))
  (assert (nil? (:link-status (step invalid {:type :open-link :path "/maps/abc"})))))
(println "Navigation selection tests passed")
