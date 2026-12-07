(ns datom.maps.ios-uikit-osm
  (:require [datom.maps.mobile.ffi :as ffi]))

(jolt.ffi/defcfn log-native "datom_mobile_log" [:string] :void)
(jolt.ffi/defcfn run-native-app "datom_maps_app_main" [] :void)

(defn -main [& _]
  (try
    (log-native "jolt: registering handlers into UIKit host")
    (ffi/register-into-host!)
    (log-native "jolt: handlers registered")
    (catch Exception e
      (try (log-native (str "jolt: register-into-host! error: " (.getMessage e)))
           (catch Exception _ nil))))
  (run-native-app))
