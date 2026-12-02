(ns datom.maps.test-basemap)

(defn -main [& _]
  (let [config (try
                 (require 'datom.maps.basemap)
                 @(resolve 'datom.maps.basemap/config)
                 (catch Exception _ nil))]
    (assert (= "https://tile.openstreetmap.org/{z}/{x}/{y}.png" (:tile-template config)))
    (assert (= "© OpenStreetMap contributors" (:attribution config)))
    (assert (= "https://www.openstreetmap.org/copyright" (:attribution-url config)))
    (assert (= "DatomMaps/1.0 (iOS; world.datom.maps)" (:user-agent config)))
    (println "Native basemap configuration verified")))
