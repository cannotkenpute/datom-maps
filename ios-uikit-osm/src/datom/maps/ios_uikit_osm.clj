(ns datom.maps.ios-uikit-osm
  (:require [datom.maps.mobile.ffi]))

(jolt.ffi/defcfn run-native-app "datom_maps_app_main" [] :void)
(defn -main [& _] (run-native-app))
