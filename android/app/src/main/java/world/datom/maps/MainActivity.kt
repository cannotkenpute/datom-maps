package world.datom.maps

import android.Manifest
import android.content.Intent
import androidx.appcompat.app.AlertDialog
import android.content.Context
import android.location.LocationManager
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONObject
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapListener
import org.osmdroid.events.ScrollEvent
import org.osmdroid.events.ZoomEvent
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.util.MapTileIndex
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import java.io.File
import java.net.URLEncoder

class MainActivity : AppCompatActivity(), MobileCore.Listener {
    private lateinit var map: MapView
    private lateinit var root: FrameLayout
    private lateinit var renderer: ViewModelRenderer
    private lateinit var placeSheet: PlaceBottomSheet
    private var model = JSONObject()
    private var lastTab = ""
    private var activeTileLayer = ""
    private var applyingModel = false
    private val markerMap = mutableMapOf<String, Marker>()
    private val queryHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var queryRunnable: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.TRANSPARENT; window.navigationBarColor = Color.TRANSPARENT
        window.setFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        Configuration.getInstance().userAgentValue = packageName
        Configuration.getInstance().osmdroidBasePath = File(cacheDir, "osm"); Configuration.getInstance().osmdroidTileCache = File(cacheDir, "osm/tiles")
        root = FrameLayout(this)
        map = MapView(this).apply { setTileSource(TileSourceFactory.MAPNIK); setMultiTouchControls(true); controller.setZoom(2.0); controller.setCenter(GeoPoint(0.0, 0.0)) }
        root.addView(map, FrameLayout.LayoutParams(-1, -1))
        map.addMapListener(object : MapListener {
            override fun onScroll(event: ScrollEvent?): Boolean { if (!applyingModel) syncCamera(); return false }
            override fun onZoom(event: ZoomEvent?): Boolean { if (!applyingModel) syncCamera(); return false }
        })
        renderer = ViewModelRenderer(this) { dispatch(it) }; placeSheet = PlaceBottomSheet(this, renderer, ::dispatch)
        drawOverlays()
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            (root.getChildAt(1) as? LinearLayout)?.setPadding(12, bars.top + 8, 12, 0)
            (root.getChildAt(root.childCount - 1) as? LinearLayout)?.setPadding(10, 8, 10, bars.bottom + 8)
            render(model); insets
        }
        MobileCore.nativeSetListener(this)
        val assets = File(filesDir, "mobile").apply { mkdirs() }
        val catalog = copyAsset("places.json", File(assets, "places.json")); val search = copyAsset("search.edn", File(assets, "search.edn"))
        val rc = MobileCore.nativeInit(catalog.absolutePath, search.absolutePath, File(filesDir, "state").apply { mkdirs() }.absolutePath, "${applicationInfo.nativeLibraryDir}/libdatom_mobile.so")
        if (rc != 0) Toast.makeText(this, "Could not start map core ($rc)", Toast.LENGTH_LONG).show()
        handleIntent(intent)
    }
    private fun copyAsset(name: String, target: File): File { assets.open(name).use { input -> target.outputStream().use { output -> input.copyTo(output) } }; return target }
    private fun dispatch(event: JSONObject) { if (event.optString("type") == "global-refresh") { queryGlobal(""); return }; MobileCore.nativeDispatch(event.toString()) }
    override fun onCoreCallback(kind: String, value: String) {
        runOnUiThread {
            when (kind) {
                "view-model" -> try { model = JSONObject(value); render(model); if (model.optString("refresh_global") == "true") queryGlobal("") } catch (_: Exception) {}
                "open-url" -> try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(value))) } catch (_: Exception) {}
                "share-text" -> startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, value), "Share place"))
                "request-location" -> {
                    if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED || ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) recenterLocation()
                    else ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 41)
                }
                "pick-photo" -> startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), 42)
                "error" -> Toast.makeText(this, value, Toast.LENGTH_LONG).show()
            }
        }
    }
    private fun drawOverlays() {
        val top = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(12, 36, 12, 0) }
        val search = EditText(this).apply { hint = "Search places"; setSingleLine(true); setTextColor(Color.BLACK); setPadding(18, 8, 18, 8); background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = 36f }; elevation = 6f }
        search.layoutParams = LinearLayout.LayoutParams(0, 52, 1f)
        search.hint = "Search places worldwide"
        search.setOnEditorActionListener { v, _, _ -> dispatch(JSONObject().put("type", "search-submit").put("value", v.text.toString())); queryGlobal(v.text.toString()); true }
        search.setOnFocusChangeListener { _, focused -> if (focused) { val recents = model.optJSONObject("top_bar")?.optJSONArray("recent_searches") ?: org.json.JSONArray(); if (recents.length() > 0) { val items = Array(recents.length()) { i -> recents.optString(i) } + "Clear recent searches"; AlertDialog.Builder(this).setTitle("Recent searches").setItems(items) { _, which -> if (which == recents.length()) dispatch(JSONObject().put("type", "clear-recents")) else { search.setText(items[which]); search.setSelection(search.text.length); dispatch(JSONObject().put("type", "search-submit").put("value", items[which])) } }.show() } } }
        val profile = TextView(this).apply { text = "◉"; textSize = 24f; gravity = Gravity.CENTER; background = GradientDrawable().apply { setColor(Color.WHITE); shape = GradientDrawable.OVAL }; elevation = 6f; setOnClickListener { dispatch(JSONObject().put("type", "tab").put("value", "you")) } }
        profile.layoutParams = LinearLayout.LayoutParams(52, 52)
        top.addView(renderer.row(search, profile)); top.addView(renderer.renderCategories(model))
        root.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        val zoom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        zoom.addView(renderer.button("+", JSONObject()).apply { setOnClickListener { map.controller.zoomIn(); syncCamera() } })
        zoom.addView(renderer.button("−", JSONObject()).apply { setOnClickListener { map.controller.zoomOut(); syncCamera() } })
        zoom.addView(renderer.button("◎", JSONObject().put("type", "request-location")).apply { setOnClickListener { dispatch(JSONObject().put("type", "request-location")) } })
        root.addView(zoom, FrameLayout.LayoutParams(-2, -2, Gravity.RIGHT or Gravity.BOTTOM).apply { rightMargin = dp(14); bottomMargin = dp(86) })
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setBackgroundColor(Color.WHITE); setPadding(10, 8, 10, 18) }
        listOf("Explore" to "explore", "You" to "you", "Contribute" to "contribute").forEach { (label, value) ->
            tabs.addView(renderer.button(label, JSONObject().put("type", "tab").put("value", value)).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        }
        root.addView(tabs, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
    }
    private fun render(m: JSONObject) {
        val mapModel = m.optJSONObject("map") ?: return
        val layer = mapModel.optString("layer", "standard")
        val source = when (layer) {
            "humanitarian" -> "https://tile.openstreetmap.fr/hot/"
            "cycle" -> "https://tile.openstreetmap.fr/cycle/"
            else -> null
        }
        if (layer != activeTileLayer) {
          activeTileLayer = layer
          if (source == null) map.setTileSource(TileSourceFactory.MAPNIK)
          else map.setTileSource(object : OnlineTileSourceBase("Datom-$layer", 0, 19, 256, ".png", arrayOf(source)) {
            override fun getTileURLString(pMapTileIndex: Long): String = baseUrl + MapTileIndex.getZoom(pMapTileIndex) + "/" + MapTileIndex.getX(pMapTileIndex) + "/" + MapTileIndex.getY(pMapTileIndex) + ".png"
          })
        }
        val center = mapModel.optJSONObject("center")
        applyingModel = true
        if (center != null) map.controller.setCenter(GeoPoint(center.optDouble("lat"), center.optDouble("lon", center.optDouble("lng"))))
        map.controller.setZoom(mapModel.optDouble("zoom", 13.0))
        applyingModel = false
        map.overlays.removeAll { it is Marker }; markerMap.clear()
        val markers = mapModel.optJSONArray("markers")
        val projected = mutableListOf<Pair<JSONObject, android.graphics.Point>>()
        if (markers != null) for (i in 0 until markers.length()) {
            val p = markers.optJSONObject(i) ?: continue
            val pixel = android.graphics.Point(); map.projection.toPixels(GeoPoint(p.optDouble("lat"), p.optDouble("lng")), pixel)
            projected.add(p to pixel)
        }
        val clusters = projected.groupBy { (_, pixel) -> "${pixel.x / 64}:${pixel.y / 64}" }
        for (group in clusters.values) {
            val p = group.first().first
            val marker = Marker(map).apply {
                position = GeoPoint(p.optDouble("lat"), p.optDouble("lng"))
                title = if (group.size > 1) "${group.size} places" else p.optString("name")
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                setOnMarkerClickListener { _, _ ->
                    if (group.size > 1) { map.controller.setCenter(position); map.controller.zoomIn(); syncCamera() }
                    else dispatch(JSONObject().put("type", "select-place").put("id", p.optString("id")))
                    true
                }
            }
            map.overlays.add(marker); if (group.size == 1) markerMap[p.optString("id")] = marker
        }
        map.invalidate()
        val tab = m.optJSONObject("bottom_bar")?.optString("active_tab", "explore") ?: "explore"
        if (tab != lastTab) {
            lastTab = tab
            if (tab == "you") YouSheet(this).show(m) { lastTab = "" }
            if (tab == "contribute") ContributeSheet(this, ::dispatch).show(m) { lastTab = "" }
        }
        val sheet = m.optJSONObject("place_sheet")
        if (sheet?.optBoolean("visible") == true && sheet.optJSONObject("place") != null) placeSheet.show(m) else placeSheet.dismiss()
        val top = root.getChildAt(1) as? LinearLayout
        if (top != null && top.childCount > 1) { top.removeViewAt(1); top.addView(renderer.renderCategories(m)) }
    }
    private fun handleIntent(intent: Intent?) { val data = intent?.data ?: return; if (data.path?.startsWith("/maps/") == true) dispatch(JSONObject().put("type", "deep-link").put("value", data.path)) }
    private fun recenterLocation() {
        try {
            val manager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val location = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).firstNotNullOfOrNull { provider -> try { manager.getLastKnownLocation(provider) } catch (_: SecurityException) { null } }
            if (location != null) {
                map.controller.animateTo(GeoPoint(location.latitude, location.longitude))
                dispatch(JSONObject().put("type", "map-camera").put("lat", location.latitude).put("lng", location.longitude).put("zoom", map.zoomLevelDouble))
            } else Toast.makeText(this, "Current location is not available yet", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) { Toast.makeText(this, "Current location is not available", Toast.LENGTH_SHORT).show() }
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun syncCamera() {
        val center = map.mapCenter
        val current = model.optJSONObject("map")?.optJSONObject("center")
        val currentZoom = model.optJSONObject("map")?.optDouble("zoom", map.zoomLevelDouble) ?: map.zoomLevelDouble
        if (current != null && kotlin.math.abs(current.optDouble("lat") - center.latitude) < 0.000001 && kotlin.math.abs(current.optDouble("lng") - center.longitude) < 0.000001 && kotlin.math.abs(currentZoom - map.zoomLevelDouble) < 0.05) return
        dispatch(JSONObject().put("type", "map-camera").put("lat", center.latitude).put("lng", center.longitude).put("zoom", map.zoomLevelDouble))
        queryRunnable?.let { queryHandler.removeCallbacks(it) }; queryRunnable = Runnable { queryGlobal(model.optJSONObject("top_bar")?.optString("search_query", "") ?: "") }; queryHandler.postDelayed(queryRunnable!!, 400)
    }
    private fun queryGlobal(q: String) {
        val box = map.boundingBox
        val bbox = "${box.latSouth},${box.lonWest},${box.latNorth},${box.lonEast}"
        Thread { try {
            val url = "https://68.183.229.229:8791/datoms/query?bbox=${URLEncoder.encode(bbox, "UTF-8")}" + if (q.isBlank()) "" else "&q=${URLEncoder.encode(q, "UTF-8")}"
            val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            val json = conn.inputStream.bufferedReader().readText(); conn.disconnect()
            val root = org.json.JSONTokener(json).nextValue(); val places = if (root is org.json.JSONArray) root else (root as? JSONObject)?.optJSONArray("places") ?: (root as? JSONObject)?.optJSONArray("results")
            if (places != null && places.length() > 0) runOnUiThread { dispatch(JSONObject().put("type", "sync-places").put("places", places)) }
        } catch (_: Exception) {} }.start()
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); handleIntent(intent) }
    override fun onResume() { super.onResume(); map.onResume() }
    override fun onPause() { map.onPause(); super.onPause() }
    override fun onDestroy() { MobileCore.nativeSetListener(null); map.onDetach(); super.onDestroy() }
}
