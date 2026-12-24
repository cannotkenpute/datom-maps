package world.datom.maps;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.PointF;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.maplibre.android.MapLibre;
import org.maplibre.android.camera.CameraPosition;
import org.maplibre.android.camera.CameraUpdateFactory;
import org.maplibre.android.geometry.LatLng;
import org.maplibre.android.geometry.LatLngBounds;
import org.maplibre.android.maps.MapLibreMap;
import org.maplibre.android.maps.MapLibreMapOptions;
import org.maplibre.android.maps.MapView;
import org.maplibre.android.maps.Style;
import org.maplibre.android.style.sources.GeoJsonSource;
import org.maplibre.android.tile.TileOperation;
import org.maplibre.geojson.Feature;
import org.maplibre.geojson.FeatureCollection;
import org.maplibre.geojson.Point;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MapsActivity extends Activity {
    private static final int PAPER = Color.WHITE, INK = 0xff202124, MUTED = 0xff5f6368;
    private static final int BLUE = 0xff0b57d0, SOFT = 0xffd3e3fd, LINE = 0xffdadce0;
    private static final int PALE = 0xfff1f3f4, MAP_BG = 0xffe6ecdf;
    private static final int MATCH = -1, WRAP = -2;
    private static final LatLng HOME = new LatLng(39.9552, -75.1560);
    private static final double HOME_ZOOM = 16;
    private static final String[] TABS = {"explore", "you", "contribute"};
    private static final String[] TAB_LABELS = {"Explore", "You", "Contribute"};
    private static final String[] TAB_ICONS = {"ic_explore", "ic_person", "ic_contribute"};
    // NativeCore and its session live for the process, not for a single Activity.
    private static final ExecutorService CORE = Executors.newSingleThreadExecutor();
    private static boolean coreStarted; // Only accessed on CORE.

    private FrameLayout root, explore, modal;
    private LinearLayout header, chips, controls, nav, rows, sheet, panel, notices;
    private EditText search;
    private Button clear;
    private TextView attribution, coreNotice, mapNotice;
    private CappedScroll results;
    private MapView mapView;
    private MapLibreMap map;
    private GeoJsonSource pinSource;
    private GeoJsonSource clusterSource;
    private JSONObject snapshot;
    private String rowKey = "", pinKey = "", sheetKey = "";
    // Category chips are rendered lazily: renderChips records the desired state
    // and posts the view work, so bursts of state updates coalesce into a single
    // rebuild and the frame never stalls on chip construction (mirrors the web's
    // schedule() + microtask deferral). chipCategories/chipSelected are the
    // desired state; chipRenderedKey is what the rail actually shows.
    private List<String> chipCategories = new ArrayList<>();
    private String chipSelected = "", chipRenderedKey = "";
    private boolean bound, updatingText, showResults, destroyed;
    private int safeLeft, safeTop, safeRight, safeBottom, imeBottom;
    private int searchGeneration;
    private Uri pendingLink;
    private LatLng pendingCamera;
    private String visibleTab = "explore";
    private final Runnable searchDispatch = this::sendSearch;
    private final Runnable viewportDispatch = this::sendViewport;
    private final Runnable chipDispatch = this::rebuildChips;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            getWindow().setStatusBarColor(Color.TRANSPARENT);
            getWindow().setNavigationBarColor(Color.TRANSPARENT);
            getWindow().getInsetsController().setSystemBarsAppearance(24, 24);
        } else {
            getWindow().setStatusBarColor(PAPER);
            getWindow().setNavigationBarColor(PAPER);
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        root = new FrameLayout(this);
        root.setFocusableInTouchMode(true);
        root.setBackgroundColor(MAP_BG);
        explore = new FrameLayout(this);
        root.addView(explore, frame(MATCH, MATCH, Gravity.FILL));
        createExplore(saved);
        panel = column();
        panel.setBackgroundColor(PAPER);
        panel.setVisibility(View.GONE);
        root.addView(panel, frame(MATCH, MATCH, Gravity.FILL));
        createNav();
        createSheet();
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout());
                safeLeft = safe.left;
                safeTop = safe.top;
                safeRight = safe.right;
                safeBottom = safe.bottom;
                imeBottom = insets.getInsets(WindowInsets.Type.ime()).bottom;
                layoutOverlays();
                return insets;
            });
        }
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) {
                layoutOverlays();
                scheduleViewport();
            }
        });
        layoutOverlays();
        setContentView(root);
        root.requestFocus();
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::handleBack);
        }
        if (saved == null) {
            pendingLink = incomingLink(getIntent());
        }
        bindCore();
    }

    private void createExplore(Bundle saved) {
        try {
            MapLibre.getInstance(getApplicationContext());
            mapView = new MapView(this, MapLibreMapOptions.createFromAttributes(this)
                    .textureMode(true).foregroundLoadColor(MAP_BG)
                    .camera(new CameraPosition.Builder().target(HOME).zoom(HOME_ZOOM).build())
                    .attributionEnabled(false).logoEnabled(false).compassEnabled(false)
                    .rotateGesturesEnabled(false).tiltGesturesEnabled(false).maxZoomPreference(19)
                    .setPrefetchesTiles(false));
            explore.addView(mapView, frame(MATCH, MATCH, Gravity.FILL));
            mapView.onCreate(saved);
        } catch (RuntimeException | LinkageError e) {
            if (mapView != null) explore.removeView(mapView);
            mapView = null;
        }

        header = column();
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout searchBox = new LinearLayout(this);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setBackground(shape(PAPER, 28, 0));
        searchBox.setElevation(dp(3));
        top.addView(searchBox, new LinearLayout.LayoutParams(0, dp(50), 1));
        TextView magnifier = icon("ic_search", MUTED);
        magnifier.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        searchBox.addView(magnifier, new LinearLayout.LayoutParams(dp(44), dp(48)));
        magnifier.setOnClickListener(v -> {
            if (bound) {
                search.requestFocus();
                getSystemService(InputMethodManager.class).showSoftInput(search, InputMethodManager.SHOW_IMPLICIT);
            }
        });
        search = new EditText(this);
        search.setContentDescription("Search places");
        search.setHint("Search Chinatown");
        search.setTextSize(16);
        search.setTextColor(INK);
        search.setHintTextColor(MUTED);
        search.setBackgroundColor(Color.TRANSPARENT);
        search.setPadding(0, 0, 0, 0);
        search.setSingleLine(true);
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setEnabled(false);
        searchBox.addView(search, new LinearLayout.LayoutParams(0, MATCH, 1));
        clear = iconButton("ic_close", "Clear search", MUTED, PAPER);
        clear.setVisibility(View.INVISIBLE);
        clear.setOnClickListener(v -> {
            showResults = true;
            search.setText("");
            flushSearch();
        });
        searchBox.addView(clear, new LinearLayout.LayoutParams(dp(46), dp(46)));
        Button profile = iconButton("ic_person", "You", BLUE, PAPER);
        LinearLayout.LayoutParams profileParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        profileParams.leftMargin = dp(8);
        top.addView(profile, profileParams);
        profile.setElevation(dp(3));
        profile.setOnClickListener(v -> goToTab("you"));
        header.addView(top);

        HorizontalScrollView rail = new HorizontalScrollView(this);
        rail.setHorizontalScrollBarEnabled(false);
        rail.setClipToPadding(false);
        chips = new LinearLayout(this);
        chips.setPadding(0, dp(3), 0, dp(4));
        rail.addView(chips);
        LinearLayout.LayoutParams railParams = new LinearLayout.LayoutParams(MATCH, WRAP);
        railParams.topMargin = dp(6);
        header.addView(rail, railParams);
        notices = column();
        mapNotice = notice();
        coreNotice = notice();
        notices.addView(mapNotice);
        notices.addView(coreNotice);
        header.addView(notices);
        message(coreNotice, "Loading offline catalog…");
        results = new CappedScroll();
        results.setBackground(shape(PAPER, 18, LINE));
        results.setClipToOutline(true);
        results.setElevation(dp(4));
        results.setVisibility(View.GONE);
        rows = column();
        results.addView(rows);
        header.addView(results, new LinearLayout.LayoutParams(MATCH, WRAP));
        explore.addView(header, frame(MATCH, WRAP, Gravity.TOP));

        controls = column();
        addMapControl("ic_recenter", "Recenter on Chinatown", () -> {
            hideResults();
            if (map != null) map.animateCamera(CameraUpdateFactory.newLatLngZoom(HOME, HOME_ZOOM), 300);
        });
        addMapControl("ic_plus", "Zoom in", () -> zoom(true));
        addMapControl("ic_minus", "Zoom out", () -> zoom(false));
        explore.addView(controls, frame(WRAP, WRAP, Gravity.BOTTOM | Gravity.RIGHT));
        attribution = button("© OpenStreetMap contributors", 11, MUTED, 0xeaffffff, 5, 0);
        attribution.setMinHeight(dp(28));
        attribution.setPadding(dp(7), 0, dp(7), 0);
        attribution.setOnClickListener(v -> launch(new Intent(Intent.ACTION_VIEW,
                Uri.parse("https://www.openstreetmap.org/copyright"))));
        explore.addView(attribution, frame(WRAP, WRAP, Gravity.BOTTOM | Gravity.LEFT));
        header.bringToFront();

        search.setOnFocusChangeListener((v, focused) -> {
            if (focused) {
                showResults = true;
                updateResultsVisibility();
            }
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                clear.setVisibility(s.length() == 0 ? View.INVISIBLE : View.VISIBLE);
                if (!updatingText) {
                    searchGeneration++;
                    showResults = true;
                    updateResultsVisibility();
                    root.removeCallbacks(searchDispatch);
                    root.postDelayed(searchDispatch, 120);
                }
            }
            @Override public void afterTextChanged(Editable s) { }
        });
        search.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            flushSearch();
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(search.getWindowToken(), 0);
            return true;
        });
        if (mapView == null) {
            message(mapNotice, "Map renderer unavailable");
            controls.setVisibility(View.GONE);
        } else {
            mapView.addOnDidFailLoadingMapListener(error -> message(mapNotice, "Map style couldn’t load"));
            mapView.addOnTileActionListener((operation, x, y, z, wrap, overscaledZ, source) -> {
                if (!"osm".equals(source)) return;
                if (operation == TileOperation.Error) message(mapNotice, "Some map tiles couldn’t load");
                if (operation == TileOperation.EndParse) message(mapNotice, "");
            });
            mapView.getMapAsync(this::configureMap);
        }
    }

    private void configureMap(MapLibreMap readyMap) {
        map = readyMap;
        map.addOnCameraIdleListener(this::scheduleViewport);
        map.addOnMapClickListener(position -> {
            PointF p = map.getProjection().toScreenLocation(position);
            int hit = dp(14);
            if (clusterSource != null) {
                List<Feature> clusterHits = map.queryRenderedFeatures(
                        new RectF(p.x - hit, p.y - hit, p.x + hit, p.y + hit), "clusters");
                for (Feature f : clusterHits) {
                    Point pt = (Point) f.geometry();
                    if (pt == null) continue;
                    // A cluster tap zooms in one level so its members resolve
                    // into individual pins; selection requires a real pin.
                    LatLng target = new LatLng(pt.latitude(), pt.longitude());
                    map.animateCamera(CameraUpdateFactory.newLatLngZoom(
                            target, Math.min(map.getCameraPosition().zoom + 1, 19)), 240);
                    return true;
                }
            }
            if (pinSource != null) {
                List<Feature> hits = map.queryRenderedFeatures(
                        new RectF(p.x - hit, p.y - hit, p.x + hit, p.y + hit), "places");
                for (Feature f : hits) {
                    String id = f.getStringProperty("place_id");
                    if (id != null && !id.isEmpty()) {
                        select(id);
                        return true;
                    }
                }
            }
            hideResults();
            // A blank-map tap closes the active place sheet through the same
            // Jolt state transition used by the web app's dismiss action.
            send("dismiss", new JSONObject(), false);
            return true;
        });
        String tile = JSONObject.quote(getString(R.string.maps_tile_url));
        String style = "{\"version\":8,\"glyphs\":\"https://demotiles.maplibre.org/font/{fontstack}/{range}.pbf\","
                + "\"sources\":{\"osm\":{\"type\":\"raster\",\"tileSize\":256,"
                + "\"maxzoom\":19,\"tiles\":[" + tile + "],\"attribution\":\"© OpenStreetMap contributors\"},"
                + "\"pins\":{\"type\":\"geojson\",\"data\":{\"type\":\"FeatureCollection\",\"features\":[]}},"
                + "\"clusters\":{\"type\":\"geojson\",\"data\":{\"type\":\"FeatureCollection\",\"features\":[]}}},"
                + "\"layers\":[{\"id\":\"background\",\"type\":\"background\",\"paint\":{\"background-color\":\"#e6ecdf\"}},"
                + "{\"id\":\"basemap\",\"type\":\"raster\",\"source\":\"osm\"},"
                + "{\"id\":\"clusters\",\"type\":\"circle\",\"source\":\"clusters\",\"paint\":{"
                + "\"circle-radius\":[\"interpolate\",[\"linear\"],[\"get\",\"count\"],2,9,10,15,100,20],"
                + "\"circle-color\":\"#0b57d0\",\"circle-opacity\":0.85,"
                + "\"circle-stroke-width\":2,\"circle-stroke-color\":\"#fff\"}},"
                + "{\"id\":\"cluster-count\",\"type\":\"symbol\",\"source\":\"clusters\",\"layout\":{"
                + "\"text-field\":[\"to-string\",[\"get\",\"count\"]],\"text-font\":[\"Noto Sans Regular\"],"
                + "\"text-size\":12,\"text-allow-overlap\":true,"
                + "\"text-ignore-placement\":true},\"paint\":{\"text-color\":\"#fff\"}},"
                + "{\"id\":\"places\",\"type\":\"circle\",\"source\":\"pins\",\"paint\":{"
                + "\"circle-radius\":[\"case\",[\"get\",\"selected\"],9,6],\"circle-color\":\"#0b57d0\","
                + "\"circle-stroke-width\":2,\"circle-stroke-color\":\"#fff\"}}]}";
        map.setStyle(new Style.Builder().fromJson(style), loaded -> {
            pinSource = loaded.getSourceAs("pins");
            clusterSource = loaded.getSourceAs("clusters");
            renderPins();
            scheduleViewport();
        });
        if (pendingCamera != null) focusPlace();
    }

    private void scheduleViewport() {
        root.removeCallbacks(viewportDispatch);
        root.postDelayed(viewportDispatch, 100);
    }

    private void sendViewport() {
        if (!bound || map == null || map.getWidth() <= 0 || map.getHeight() <= 0
                || !"explore".equals(visibleTab)) return;
        LatLngBounds bounds = map.getProjection().getVisibleRegion(true).latLngBounds;
        double west = bounds.getLonWest(), east = bounds.getLonEast();
        // Preserve MapLibre's west > east representation for a viewport crossing
        // the antimeridian; the Jolt core accepts wrapped bounds and clusters them
        // in the short longitude interval. Only unwrapped coordinates need widening.
        if (west < -180 || east > 180) { west = -180; east = 180; }
        send("viewport", payload("south", Math.max(-90, bounds.getLatSouth()),
                "west", west, "north", Math.min(90, bounds.getLatNorth()), "east", east), false);
    }

    private void bindCore() {
        final byte[] placesAsset;
        final byte[] searchAsset;
        try {
            placesAsset = readAsset("places.json");
            searchAsset = readAsset("search.edn");
        } catch (IOException e) {
            message(coreNotice, "Offline catalog couldn’t load");
            return;
        }
        CORE.execute(() -> {
            try {
                if (!coreStarted) {
                    File places = writeAsset("places.json", placesAsset);
                    File searchIndex = writeAsset("search.edn", searchAsset);
                    if (NativeCore.start(places.getAbsolutePath(), searchIndex.getAbsolutePath()) != 0) {
                        throw new IOException("Native catalog rejected");
                    }
                    coreStarted = true;
                }
                JSONObject state = readState("start", "{}");
                runOnUiThread(() -> {
                    if (destroyed) return;
                    if (state.has("error")) {
                        message(coreNotice, "Offline catalog couldn’t start");
                        return;
                    }
                    bound = true;
                    search.setEnabled(true);
                    render(state, true, false);
                    openPendingLink();
                    scheduleViewport();
                });
            } catch (IOException | JSONException | RuntimeException | LinkageError e) {
                runOnUiThread(() -> { if (!destroyed) message(coreNotice, "Offline catalog couldn’t load"); });
            }
        });
    }

    private byte[] readAsset(String name) throws IOException {
        try (InputStream input = getAssets().open(name);
             java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return output.toByteArray();
        }
    }

    private File writeAsset(String name, byte[] contents) throws IOException {
        File file = new File(getFilesDir(), name);
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(contents);
        }
        return file;
    }

    private static JSONObject readState(String type, String json) throws JSONException {
        String result = NativeCore.event(type, json);
        if (result == null) throw new JSONException("No core response");
        JSONObject state = new JSONObject(result);
        state.getString("tab");
        state.getString("query");
        state.getString("category");
        state.getJSONArray("categories");
        state.getJSONArray("results");
        state.getJSONArray("pins");
        state.getJSONArray("clusters");
        state.get("selected");
        return state;
    }

    private void send(String type, JSONObject data, boolean centerSelection) {
        if (!bound || destroyed) return;
        int generation = searchGeneration;
        CORE.execute(() -> {
            try {
                JSONObject state = readState(type, data.toString());
                runOnUiThread(() -> {
                    if (destroyed) return;
                    boolean currentSearch = !"search".equals(type) || searchGeneration == generation;
                    if (!currentSearch) return; // A stale query must not replace newer results.
                    render(state, "search".equals(type), centerSelection);
                    if (state.has("error") && centerSelection) announceError("Place not found in the offline catalog");
                });
            } catch (JSONException | RuntimeException | LinkageError e) {
                runOnUiThread(() -> { if (!destroyed) announceError("Offline catalog stopped responding"); });
            }
        });
    }

    private void announceError(String text) {
        message(coreNotice, text);
        if (modal.getVisibility() == View.VISIBLE || explore.getVisibility() != View.VISIBLE) {
            android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    private static JSONObject payload(Object... entries) {
        JSONObject json = new JSONObject();
        try {
            for (int i = 0; i < entries.length; i += 2) json.put((String) entries[i], entries[i + 1]);
        } catch (JSONException e) { throw new IllegalArgumentException(e); }
        return json;
    }

    private void sendSearch() { send("search", payload("query", search.getText().toString()), false); }

    private void flushSearch() {
        root.removeCallbacks(searchDispatch);
        if (snapshot == null || !search.getText().toString().equals(text(snapshot, "query"))) sendSearch();
        else if (searchGeneration != 0) sendSearch(); // A different query may already be in flight.
    }

    private void hideResults() {
        if (root == null) return;
        flushSearch();
        showResults = false;
        if (search.hasFocus()) {
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(search.getWindowToken(), 0);
            root.requestFocus();
        }
        updateResultsVisibility();
    }

    private void select(String id) {
        hideResults();
        send("select", payload("id", id), true);
    }

    private void goToTab(String tab) {
        hideResults();
        send("nav", payload("tab", tab), false);
    }

    private void render(JSONObject state, boolean syncSearch, boolean centerSelection) {
        snapshot = state;
        boolean success = !state.has("error");
        if (!success) message(coreNotice, "Catalog request failed: " + text(state, "error"));
        else message(coreNotice, "");
        if (syncSearch) {
            String query = text(state, "query");
            if (!query.contentEquals(search.getText())) {
                updatingText = true;
                search.setText(query);
                search.setSelection(search.length());
                updatingText = false;
            }
        }
        String tab = text(state, "tab");
        if (!tab.equals(visibleTab)) {
            visibleTab = tab;
            if ("explore".equals(tab)) scheduleViewport();
        }
        boolean exploring = "explore".equals(tab);
        explore.setVisibility(exploring ? View.VISIBLE : View.INVISIBLE);
        updateNav();
        updatePanel(tab, exploring);
        renderChips(state.optJSONArray("categories"), text(state, "category"));
        renderResults(state.optJSONArray("results"));
        JSONObject selected = exploring ? state.optJSONObject("selected") : null;
        renderSheet(selected);
        renderPins();
        if (success && centerSelection && selected != null) {
            pendingCamera = coordinates(selected);
            focusPlace();
        }
    }

    private void renderChips(JSONArray groups, String selected) {
        List<String> next = new ArrayList<>();
        if (groups != null) for (int i = 0; i < groups.length(); i++) next.add(groups.optString(i));
        boolean categoriesChanged = !next.equals(chipCategories);
        boolean selectionChanged = !selected.equals(chipSelected);
        if (!categoriesChanged && !selectionChanged) return;
        chipCategories = next;
        chipSelected = selected;
        // Defer chip construction off the render path and coalesce bursts so a
        // rapid sequence of state updates lands as one pass (web: schedule()).
        root.removeCallbacks(chipDispatch);
        root.post(chipDispatch);
    }

    private void rebuildChips() {
        List<String> groups = chipCategories;
        String selected = chipSelected;
        String key = groups.toString();
        if (!key.equals(chipRenderedKey)) {
            // The category set changed: rebuild the rail once.
            chipRenderedKey = key;
            chips.removeAllViews();
            for (String group : groups) {
                boolean active = selected.equals(group);
                Button chip = button(group, 14, active ? BLUE : INK, active ? SOFT : PAPER, 23, active ? 0 : LINE);
                chip.setTag(group);
                chip.setSelected(active);
                chip.setContentDescription(group + (active ? ", selected" : ""));
                chip.setElevation(dp(2));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP, dp(44));
                lp.rightMargin = dp(6);
                chips.addView(chip, lp);
                chip.setOnClickListener(v -> {
                    hideResults();
                    showResults = true;
                    send("category", payload("group", group.equals(chipSelected) ? "" : group), false);
                });
            }
        } else {
            // Only the selection changed: re-tint the existing chips in place
            // instead of recreating every view (lazy differential update).
            for (int i = 0; i < chips.getChildCount(); i++) {
                View child = chips.getChildAt(i);
                if (!(child instanceof Button)) continue;
                Button chip = (Button) child;
                boolean active = selected.equals(chip.getTag());
                chip.setSelected(active);
                chip.setContentDescription(String.valueOf(chip.getTag()) + (active ? ", selected" : ""));
                chip.setTextColor(active ? BLUE : INK);
                chip.setBackground(ripple(active ? SOFT : PAPER, 23, active ? 0 : LINE));
            }
        }
    }

    private void renderResults(JSONArray list) {
        String key = list.toString();
        if (!key.equals(rowKey)) {
            rowKey = key;
            rows.removeAllViews();
            if (list.length() == 0) {
                TextView empty = label("No matching places", 15, MUTED, false);
                empty.setPadding(dp(16), dp(16), dp(16), dp(16));
                rows.addView(empty);
            }
            for (int i = 0; i < list.length(); i++) {
                JSONObject place = list.optJSONObject(i);
                if (place == null || text(place, "id").isEmpty()) continue;
                LinearLayout row = column();
                row.setPadding(dp(16), dp(10), dp(16), dp(10));
                row.setMinimumHeight(dp(52));
                row.setBackground(ripple(PAPER, 0, 0));
                row.addView(label(text(place, "name"), 16, INK, true));
                String subtitle = subtitle(place);
                if (!subtitle.isEmpty()) row.addView(label(subtitle, 13, MUTED, false));
                row.setFocusable(true);
                row.setOnClickListener(v -> select(text(place, "id")));
                rows.addView(row);
                divider(rows);
            }
            results.scrollTo(0, 0);
        }
        updateResultsVisibility();
    }

    private void updateResultsVisibility() {
        boolean active = search.hasFocus() || search.length() != 0
                || (snapshot != null && !text(snapshot, "category").isEmpty());
        results.setVisibility(bound && showResults && active ? View.VISIBLE : View.GONE);
        controls.setVisibility(results.getVisibility() == View.VISIBLE || mapView == null ? View.GONE : View.VISIBLE);
    }

    private void renderPins() {
        if (pinSource == null || clusterSource == null || snapshot == null) return;
        JSONArray pins = snapshot.optJSONArray("pins");
        JSONArray clusters = snapshot.optJSONArray("clusters");
        JSONObject selected = snapshot.optJSONObject("selected");
        String selectedId = selected == null ? "" : text(selected, "id");
        String key = pins + "\n" + clusters + "\n" + selected;
        if (key.equals(pinKey)) return;
        pinKey = key;
        // A pin that a cluster represents must not also render as a lone marker,
        // or the same place appears twice. Build the set of clustered ids first.
        java.util.HashSet<String> clustered = new java.util.HashSet<>();
        List<Feature> clusterFeatures = new ArrayList<>();
        for (int i = 0; i < clusters.length(); i++) {
            JSONObject cluster = clusters.optJSONObject(i);
            if (cluster == null) continue;
            int count = cluster.optInt("count");
            LatLng pos = coordinates(cluster);
            if (pos == null || count < 2) continue;
            JSONArray ids = cluster.optJSONArray("ids");
            if (ids != null) for (int j = 0; j < ids.length(); j++) clustered.add(ids.optString(j));
            Feature f = Feature.fromGeometry(Point.fromLngLat(pos.getLongitude(), pos.getLatitude()));
            f.addNumberProperty("count", count);
            clusterFeatures.add(f);
        }
        List<Feature> points = new ArrayList<>();
        for (int i = 0; i < pins.length(); i++) {
            JSONObject pin = pins.optJSONObject(i);
            if (pin == null || text(pin, "id").equals(selectedId)) continue;
            if (clustered.contains(text(pin, "id"))) continue;
            addPin(points, pin, false);
        }
        if (selected != null) addPin(points, selected, true);
        pinSource.setGeoJson(FeatureCollection.fromFeatures(points));
        clusterSource.setGeoJson(FeatureCollection.fromFeatures(clusterFeatures));
    }

    private static void addPin(List<Feature> points, JSONObject place, boolean selected) {
        LatLng pos = coordinates(place);
        String id = text(place, "id");
        if (pos == null || id.isEmpty()) return;
        Feature f = Feature.fromGeometry(Point.fromLngLat(pos.getLongitude(), pos.getLatitude()));
        f.addStringProperty("place_id", id);
        f.addBooleanProperty("selected", selected);
        points.add(f);
    }

    private static LatLng coordinates(JSONObject place) {
        double lat = place.optDouble("lat"), lon = place.optDouble("lon");
        return Double.isFinite(lat) && Double.isFinite(lon) && Math.abs(lat) <= 90 && Math.abs(lon) <= 180
                ? new LatLng(lat, lon) : null;
    }

    private void focusPlace() {
        if (map == null || pendingCamera == null) return;
        // Center the place in the uncovered portion of the map, not behind the sheet.
        CameraPosition target = new CameraPosition.Builder().target(pendingCamera)
                .zoom(Math.max(17, map.getCameraPosition().zoom))
                .padding(0, safeTop + dp(104), 0, sheetHeight()).build();
        pendingCamera = null;
        map.animateCamera(CameraUpdateFactory.newCameraPosition(target), 300);
    }

    private void zoom(boolean in) {
        if (map != null) map.animateCamera(in ? CameraUpdateFactory.zoomIn() : CameraUpdateFactory.zoomOut(), 180);
    }

    private void createNav() {
        nav = new LinearLayout(this);
        nav.setBackgroundColor(PAPER);
        nav.setElevation(dp(4));
        for (int i = 0; i < TABS.length; i++) {
            String tab = TABS[i];
            LinearLayout item = column();
            item.setGravity(Gravity.CENTER);
            item.setBackground(ripple(PAPER, 0, 0));
            item.setFocusable(true);
            item.setContentDescription(TAB_LABELS[i]);
            TextView glyph = icon(TAB_ICONS[i], MUTED);
            glyph.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            item.addView(glyph, new LinearLayout.LayoutParams(dp(52), dp(27)));
            TextView label = label(TAB_LABELS[i], 12, MUTED, true);
            label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            item.addView(label);
            item.setOnClickListener(v -> goToTab(tab));
            nav.addView(item, new LinearLayout.LayoutParams(0, dp(59), 1));
        }
        root.addView(nav, frame(MATCH, WRAP, Gravity.BOTTOM));
        updateNav();
    }

    private void updateNav() {
        for (int i = 0; i < TABS.length; i++) {
            LinearLayout item = (LinearLayout) nav.getChildAt(i);
            boolean selected = TABS[i].equals(visibleTab);
            item.setSelected(selected);
            item.setContentDescription(TAB_LABELS[i] + (selected ? ", selected" : ""));
            TextView glyph = (TextView) item.getChildAt(0);
            glyph.setBackground(shape(selected ? SOFT : PAPER, 18, 0));
            if (glyph.getCompoundDrawables()[1] != null) {
                glyph.getCompoundDrawables()[1].setTint(selected ? BLUE : MUTED);
            }
            ((TextView) item.getChildAt(1)).setTextColor(selected ? BLUE : MUTED);
        }
    }

    private void updatePanel(String tab, boolean exploring) {
        if (exploring) {
            panel.setVisibility(View.GONE);
            return;
        }
        if (panel.getVisibility() == View.VISIBLE && tab.equals(panel.getTag())) return;
        panel.setTag(tab);
        panel.setVisibility(View.VISIBLE);
        panel.removeAllViews();
        boolean you = "you".equals(tab);
        panel.addView(label(you ? "You" : "Contribute", 26, INK, true));
        TextView note = label(you ? "Profile and wallet are not available in this build."
                : "Contributions are not available in this build.", 15, MUTED, false);
        note.setPadding(0, dp(12), 0, 0);
        note.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        panel.addView(note);
    }

    private void createSheet() {
        modal = new FrameLayout(this);
        modal.setVisibility(View.GONE);
        modal.setElevation(dp(12));
        View backdrop = new View(this);
        backdrop.setBackgroundColor(0x52202124);
        backdrop.setContentDescription("Dismiss place details");
        backdrop.setOnClickListener(v -> dismiss());
        modal.addView(backdrop, frame(MATCH, MATCH, Gravity.FILL));
        sheet = column();
        GradientDrawable shape = shape(PAPER, 0, 0);
        shape.setCornerRadii(new float[]{dp(20), dp(20), dp(20), dp(20), 0, 0, 0, 0});
        sheet.setBackground(shape);
        sheet.setClickable(true); // Do not let taps on the sheet reach the backdrop.
        sheet.setAccessibilityPaneTitle("Place details");
        modal.addView(sheet, frame(MATCH, dp(300), Gravity.BOTTOM));
        root.addView(modal, frame(MATCH, MATCH, Gravity.FILL));
    }

    private void renderSheet(JSONObject place) {
        String key = place == null ? "" : place.toString();
        if (key.equals(sheetKey)) return;
        sheetKey = key;
        if (place == null) {
            modal.setVisibility(View.GONE);
            explore.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            nav.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            if (map != null) {
                CameraPosition cam = map.getCameraPosition();
                map.moveCamera(CameraUpdateFactory.newCameraPosition(new CameraPosition.Builder(cam)
                        .padding(0, 0, 0, 0).build()));
            }
            pendingCamera = null;
            return;
        }
        sheet.removeAllViews();
        FrameLayout handleArea = new FrameLayout(this);
        handleArea.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        View handle = new View(this);
        handle.setBackground(shape(LINE, 2, 0));
        handleArea.addView(handle, frame(dp(38), dp(4), Gravity.CENTER));
        sheet.addView(handleArea, new LinearLayout.LayoutParams(MATCH, dp(20)));
        handleArea.setOnTouchListener(new View.OnTouchListener() {
            float down;
            @Override public boolean onTouch(View v, android.view.MotionEvent e) {
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                    down = e.getRawY();
                    return true;
                }
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_UP && e.getRawY() - down > dp(32)) dismiss();
                return true;
            }
        });
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout content = column();
        content.setPadding(dp(20) + safeLeft, 0, dp(16) + safeRight, dp(18));
        scroll.addView(content);
        sheet.addView(scroll, new LinearLayout.LayoutParams(MATCH, 0, 1));
        LinearLayout title = new LinearLayout(this);
        title.setGravity(Gravity.TOP);
        TextView name = label(text(place, "name"), 24, INK, true);
        name.setAccessibilityHeading(true);
        title.addView(name, new LinearLayout.LayoutParams(0, WRAP, 1));
        Button close = iconButton("ic_close", "Close place details", MUTED, PALE);
        title.addView(close, new LinearLayout.LayoutParams(dp(44), dp(44)));
        close.setOnClickListener(v -> dismiss());
        content.addView(title);
        String subtitle = subtitle(place);
        if (!subtitle.isEmpty()) content.addView(label(subtitle, 14, MUTED, false));

        String status = text(place, "status");
        if ("open".equals(status)) rowText(content, "Open", 14, 0xff188038, 10);
        else if ("permanently_closed".equals(status)) rowText(content, "Permanently closed", 14, 0xffb3261e, 10);
        rowText(content, "Rating unavailable", 14, MUTED, status.isEmpty() ? 10 : 2);
        LinearLayout actions = new LinearLayout(this);
        Button share = button("Share", 14, BLUE, PAPER, 18, LINE);
        share.setOnClickListener(v -> share(place));
        actions.addView(share, new LinearLayout.LayoutParams(0, dp(44), 1));
        LinearLayout.LayoutParams actionsParams = new LinearLayout.LayoutParams(MATCH, WRAP);
        actionsParams.topMargin = dp(14);
        content.addView(actions, actionsParams);
        heading(content, "Photos");
        rowText(content, "Photos unavailable in this build", 14, MUTED, 0);
        heading(content, "Reviews");
        rowText(content, "Reviews unavailable in this build", 14, MUTED, 0);
        heading(content, "Details");
        detail(content, "Hours", text(place, "opening_hours"));
        detail(content, "Phone", text(place, "phone"));
        detail(content, "Website", text(place, "website"));
        detail(content, "Address", text(place, "address"));
        String source = text(place, "origin");
        if (source.isEmpty()) source = text(place, "source");
        if ("osm".equalsIgnoreCase(source)) source = "OpenStreetMap";
        if ("overture".equalsIgnoreCase(source)) source = "Overture";
        detail(content, "Source", source);
        modal.setVisibility(View.VISIBLE);
        explore.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        nav.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        layoutOverlays();
    }

    private void heading(LinearLayout content, String title) {
        TextView h = rowText(content, title, 13, MUTED, 16);
        h.setAccessibilityHeading(true);
        h.setTypeface(null, Typeface.BOLD);
    }

    private void detail(LinearLayout content, String key, String value) {
        if (value.isEmpty()) return;
        divider(content);
        LinearLayout row = new LinearLayout(this);
        row.setPadding(0, dp(9), 0, dp(9));
        row.addView(label(key, 14, MUTED, false), new LinearLayout.LayoutParams(dp(85), WRAP));
        TextView detailValue = label(value, 14, INK, false);
        row.addView(detailValue, new LinearLayout.LayoutParams(0, WRAP, 1));
        if ("Phone".equals(key)) {
            detailValue.setTextColor(BLUE);
            detailValue.setContentDescription("Call " + value);
            detailValue.setOnClickListener(v -> launch(new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", value, null))));
        } else if ("Website".equals(key)) {
            String url = value.matches("(?i)^https?://.*") ? value : "https://" + value;
            detailValue.setTextColor(BLUE);
            detailValue.setContentDescription("Open website " + value);
            detailValue.setOnClickListener(v -> launch(new Intent(Intent.ACTION_VIEW, Uri.parse(url))));
        }
        content.addView(row);
    }

    private void dismiss() { send("dismiss", new JSONObject(), false); }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        Uri link = incomingLink(intent);
        if (link != null || Intent.ACTION_VIEW.equals(intent.getAction())
                || Intent.ACTION_SEND.equals(intent.getAction())) {
            // Do not leave the previously opened place active when a new, invalid
            // share/VIEW intent arrives; every incoming link starts from a clean sheet.
            pendingLink = null;
            send("dismiss", new JSONObject(), false);
            pendingLink = link;
            openPendingLink();
        }
    }

    private static Uri incomingLink(Intent intent) {
        if (Intent.ACTION_VIEW.equals(intent.getAction())) return intent.getData();
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            String text = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (text == null) return null;
            try { return Uri.parse(text.trim()); }
            catch (RuntimeException e) { return null; }
        }
        return null;
    }

    private void openPendingLink() {
        if (!bound || pendingLink == null) return;
        String id = linkId(pendingLink, Uri.parse(getString(R.string.maps_web_origin)));
        pendingLink = null;
        if (id == null) {
            announceError("Unrecognized datom.maps place link");
            return;
        }
        goToTab("explore");
        select(id);
    }

    static String linkId(Uri uri, Uri origin) {
        if (!origin.getScheme().equalsIgnoreCase(uri.getScheme())
                || !origin.getHost().equalsIgnoreCase(uri.getHost()) || origin.getPort() != uri.getPort()
                || uri.getUserInfo() != null) return null;
        String route = uri.getEncodedPath();
        if (route == null || !route.startsWith("/maps/")) return null;
        String encoded = route.substring("/maps/".length());
        if (encoded.startsWith("mobile/")) encoded = encoded.substring("mobile/".length());
        if (encoded.endsWith("/")) encoded = encoded.substring(0, encoded.length() - 1);
        if (encoded.isEmpty() || encoded.contains("/") || encoded.equals("index.html")
                || encoded.equals("mobile")) return null;
        try {
            // URLDecoder silently replaces malformed UTF-8. Reject malformed escapes
            // and byte sequences so an invalid shared URL cannot resolve as a repaired ID.
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            for (int i = 0; i < encoded.length();) {
                char c = encoded.charAt(i);
                if (c == '%') {
                    if (i + 2 >= encoded.length()) return null;
                    int high = Character.digit(encoded.charAt(i + 1), 16);
                    int low = Character.digit(encoded.charAt(i + 2), 16);
                    if (high < 0 || low < 0) return null;
                    bytes.write((high << 4) | low);
                    i += 3;
                } else {
                    int codePoint = encoded.codePointAt(i);
                    byte[] literal = new String(Character.toChars(codePoint)).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    bytes.write(literal, 0, literal.length);
                    i += Character.charCount(codePoint);
                }
            }
            return java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes.toByteArray())).toString();
        } catch (java.nio.charset.CharacterCodingException | IllegalArgumentException e) { return null; }
    }

    private void share(JSONObject place) {
        // Route construction belongs to the on-device Jolt core; Java only adapts
        // its canonical path into a platform share intent.
        String id = text(place, "id");
        CORE.execute(() -> {
            try {
                JSONObject state = readState("share", payload("id", id).toString());
                String path = state.getString("share");
                if (!path.startsWith("/maps/mobile/")) throw new JSONException("Invalid share path");
                Uri url = Uri.parse(getString(R.string.maps_web_origin) + path);
                Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, text(place, "name"))
                        .putExtra(Intent.EXTRA_TEXT, url.toString());
                runOnUiThread(() -> { if (!destroyed) launch(Intent.createChooser(send, "Share place")); });
            } catch (JSONException | RuntimeException | LinkageError e) {
                runOnUiThread(() -> { if (!destroyed) announceError("Place link couldn’t be created"); });
            }
        });
    }

    private void launch(Intent intent) {
        try { startActivity(intent); }
        catch (ActivityNotFoundException | SecurityException e) { announceError("No app is available for this action"); }
    }

    @Override public void onBackPressed() { handleBack(); }
    private void handleBack() {
        if (modal.getVisibility() == View.VISIBLE) dismiss();
        else if (search.hasFocus() || showResults) hideResults();
        else if (!"explore".equals(visibleTab)) goToTab("explore");
        else finish();
    }

    private int sheetHeight() { return Math.max(dp(120), Math.round((root.getHeight() - safeTop - safeBottom) * .55f)) + safeBottom; }

    private void layoutOverlays() {
        if (modal == null) return;
        int bottom = Math.max(safeBottom, imeBottom);
        place(header, MATCH, WRAP, Gravity.TOP, dp(12) + safeLeft, safeTop + dp(8), dp(12) + safeRight, 0);
        place(controls, WRAP, WRAP, Gravity.BOTTOM | Gravity.RIGHT, 0, 0, dp(12) + safeRight, bottom + dp(76));
        place(attribution, WRAP, WRAP, Gravity.BOTTOM | Gravity.LEFT, safeLeft + dp(4), 0, 0, bottom + dp(61));
        nav.setPadding(safeLeft, 0, safeRight, safeBottom);
        nav.setVisibility(imeBottom > safeBottom ? View.GONE : View.VISIBLE);
        panel.setPadding(dp(20) + safeLeft, safeTop + dp(24), dp(20) + safeRight, bottom + dp(59));
        place(sheet, MATCH, sheetHeight(), Gravity.BOTTOM, 0, 0, 0, 0);
        sheet.setPadding(0, 0, 0, safeBottom);
        // Preserve readable OSM credit in the uncovered map area when the sheet is open.
        int extra = modal.getVisibility() == View.VISIBLE ? sheetHeight() : bottom + dp(61);
        place(attribution, WRAP, WRAP, Gravity.BOTTOM | Gravity.LEFT, safeLeft + dp(4), 0, 0, extra + dp(2));
    }

    private void place(View view, int width, int height, int gravity, int l, int t, int r, int b) {
        FrameLayout.LayoutParams old = (FrameLayout.LayoutParams) view.getLayoutParams();
        if (old.width == width && old.height == height && old.gravity == gravity
                && old.leftMargin == l && old.topMargin == t && old.rightMargin == r && old.bottomMargin == b) return;
        FrameLayout.LayoutParams p = frame(width, height, gravity);
        p.setMargins(l, t, r, b);
        view.setLayoutParams(p);
    }

    private void addMapControl(String image, String description, Runnable click) {
        Button b = iconButton(image, description, INK, PAPER);
        b.setOnClickListener(v -> click.run());
        b.setElevation(dp(3));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(46), dp(46));
        lp.topMargin = dp(5);
        controls.addView(b, lp);
    }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private FrameLayout.LayoutParams frame(int w, int h, int gravity) { return new FrameLayout.LayoutParams(w, h, gravity); }
    private LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }
    private TextView label(String text, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(null, Typeface.BOLD);
        return view;
    }
    private TextView rowText(LinearLayout parent, String text, int size, int color, int top) {
        TextView view = label(text, size, color, false);
        view.setPadding(0, dp(top), 0, dp(5));
        parent.addView(view);
        return view;
    }
    private TextView notice() {
        TextView view = label("", 13, INK, false);
        view.setPadding(dp(10), dp(4), dp(10), dp(4));
        view.setBackground(shape(PALE, 10, 0));
        view.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        view.setVisibility(View.GONE);
        return view;
    }
    private void message(TextView view, String text) {
        view.setText(text);
        view.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }
    private void divider(LinearLayout parent) {
        View line = new View(this);
        line.setBackgroundColor(PALE);
        parent.addView(line, new LinearLayout.LayoutParams(MATCH, dp(1)));
    }
    private GradientDrawable shape(int color, int radius, int border) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        if (border != 0) d.setStroke(dp(1), border);
        return d;
    }
    private RippleDrawable ripple(int color, int radius, int border) {
        return new RippleDrawable(ColorStateList.valueOf(0x240b57d0), shape(color, radius, border), null);
    }
    private Button button(String value, int size, int color, int background, int radius, int border) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText(value);
        b.setTextSize(size);
        b.setTextColor(color);
        b.setMinWidth(0);
        b.setMinHeight(0);
        b.setMinimumWidth(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(13), 0, dp(13), 0);
        b.setStateListAnimator(null);
        b.setBackground(ripple(background, radius, border));
        return b;
    }
    private TextView icon(String image, int color) {
        TextView view = label("", 14, color, false);
        setIcon(view, image, color);
        return view;
    }
    private Button iconButton(String image, String description, int color, int background) {
        Button b = button("", 14, color, background, 28, 0);
        b.setPadding(0, 0, 0, 0);
        b.setContentDescription(description);
        setIcon(b, image, color);
        return b;
    }
    private void setIcon(TextView view, String image, int color) {
        int id;
        switch (image) {
            case "ic_search": id = R.drawable.ic_search; break;
            case "ic_close": id = R.drawable.ic_close; break;
            case "ic_recenter": id = R.drawable.ic_recenter; break;
            case "ic_plus": id = R.drawable.ic_plus; break;
            case "ic_minus": id = R.drawable.ic_minus; break;
            case "ic_explore": id = R.drawable.ic_explore; break;
            case "ic_person": id = R.drawable.ic_person; break;
            case "ic_contribute": id = R.drawable.ic_contribute; break;
            default: throw new IllegalArgumentException(image);
        }
        android.graphics.drawable.Drawable glyph = getDrawable(id).mutate();
        glyph.setTint(color);
        glyph.setBounds(0, 0, dp(21), dp(21));
        view.setGravity(Gravity.CENTER);
        view.setIncludeFontPadding(false);
        view.setCompoundDrawables(null, glyph, null, null);
    }
    private static String text(JSONObject object, String key) {
        return object.isNull(key) ? "" : object.optString(key, "");
    }
    private static String subtitle(JSONObject place) {
        String category = text(place, "category_group");
        if (category.isEmpty()) category = text(place, "category").replace('_', ' ');
        String address = text(place, "address");
        return category.isEmpty() ? address : address.isEmpty() ? category : category + " · " + address;
    }
    private final class CappedScroll extends ScrollView {
        CappedScroll() { super(MapsActivity.this); }
        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int height = Math.max(dp(72), root.getHeight() - safeTop - Math.max(safeBottom, imeBottom) - dp(177));
            super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(Math.min(dp(375), height), MeasureSpec.AT_MOST));
        }
    }

    @Override protected void onStart() { super.onStart(); if (mapView != null) mapView.onStart(); }
    @Override protected void onResume() { super.onResume(); if (mapView != null) mapView.onResume(); }
    @Override protected void onPause() { if (mapView != null) mapView.onPause(); super.onPause(); }
    @Override protected void onStop() { if (mapView != null) mapView.onStop(); super.onStop(); }
    @Override public void onLowMemory() { super.onLowMemory(); if (mapView != null) mapView.onLowMemory(); }
    @Override protected void onSaveInstanceState(Bundle out) {
        flushSearch();
        super.onSaveInstanceState(out);
        if (mapView != null) mapView.onSaveInstanceState(out);
    }
    @Override protected void onDestroy() {
        destroyed = true;
        root.removeCallbacks(searchDispatch);
        root.removeCallbacks(viewportDispatch);
        root.removeCallbacks(chipDispatch);
        if (mapView != null) mapView.onDestroy();
        super.onDestroy();
    }
}
