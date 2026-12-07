(ns datom.maps.ios-uikit-osm
  (:require [datom.maps.mobile.ffi :as ffi]))

(jolt.ffi/defcfn run-native-app "datom_maps_app_main" [] :void)
(defn -main [& _]
  (ffi/register-into-host!)
  (run-native-app))
