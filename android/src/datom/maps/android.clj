(ns datom.maps.android
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [datom.maps.query :as query]
            [jolt.ffi :as ffi]
            [raylib.host :as rl]))

(def searches ["noodle" "tea" "bakery" "duck"])

(defn- catalog []
  (let [rows (edn/read-string (slurp (io/resource "search.edn")))
        places (edn/read-string (slurp (io/resource "android-places.edn")))]
    {:rows rows :names places}))

(defn- init [m]
  (let [data (catalog)]
    (rl/log "datom.maps catalog loaded:" (count (:rows data)))
    (assoc data :screen (:screen m) :prior false :search nil :hits [])))

(defn- frame [{:keys [rows names prior search hits screen] :as state}]
  (let [width (rl/get-screen-width)
        unit (max 1 (quot width 360))
        down (pos? (rl/get-touch-point-count))
        x (rl/get-touch-x)
        y (rl/get-touch-y)
        index (when (and down (not prior) (<= (* 92 unit) y) (< y (* 140 unit))
                         (<= 0 x) (< x width))
                (quot (* 4 x) width))
        selected (if (some? index) (nth searches index) search)
        visible (if (some? index) (query/place-ids rows selected) hits)]
    (when (rl/back-pressed?) (rl/finish!))
    (rl/clear-background rl/RAYWHITE)
    (rl/draw-text "datom.maps" (* 16 unit) (* 22 unit) (* 32 unit) rl/DARKGRAY)
    (rl/draw-text "Philadelphia Chinatown - offline catalog" (* 16 unit) (* 65 unit) (* 15 unit) rl/DARKGRAY)
    (doseq [[i label] (map-indexed vector searches)]
      (let [left (+ 2 (quot (* i width) 4))]
        (rl/draw-rectangle left (* 92 unit) (- (quot width 4) 4) (* 45 unit) rl/LIGHTGRAY)
        (rl/draw-text label (+ left (* 7 unit)) (* 105 unit) (* 17 unit) rl/DARKGRAY)))
    (rl/draw-text (if selected (str (count visible) " matches (up to 80)") "Tap a category to search")
                  (* 16 unit) (* 155 unit) (* 17 unit) rl/DARKGRAY)
    (let [slots (max 0 (quot (- (rl/get-screen-height) (* 200 unit)) (* 34 unit)))]
      (doseq [[i id] (map-indexed vector (take slots visible))]
        (rl/draw-text (get names id id) (* 16 unit) (* (+ 190 (* 34 i)) unit) (* 16 unit) rl/DARKGRAY)))
    (assoc state :prior down :search selected :hits visible)))

(defn run [] (rl/run! {:title "datom.maps" :init init :frame frame}))
(defn -main [& _] (run))
(ffi/export! "raylib_main" run [] :int)
(ffi/export! "raylib_main_debug" run [] :int)
