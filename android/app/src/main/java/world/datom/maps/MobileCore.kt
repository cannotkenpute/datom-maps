package world.datom.maps

object MobileCore {
    init { System.loadLibrary("datom_mobile_jni") }
    interface Listener { fun onCoreCallback(kind: String, value: String) }
    external fun nativeSetListener(listener: Listener?)
    external fun nativeInit(catalog: String, search: String, storage: String, library: String): Int
    external fun nativeDispatch(event: String): Int
    external fun nativeSnapshot(): String
}
