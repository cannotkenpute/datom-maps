//
//  MapView.swift
//  DatomMaps
//
//  Web-faithful OpenStreetMap shell:
//  - Top bar: ◈ datom.maps brand, search input + dropdown, gold Curated toggle, avatar button
//  - Category & Open Now pill strip
//  - Full-bleed pure-Swift OpenStreetMap tile engine (zero Apple MapKit)
//  - Floating Layers 3x2 popover, Measure Distance ruler, My Location pulsing dot, Zoom +/-
//  - In-app OSRM Directions panel (Drive / Walk / Bike)
//  - Responsive layout: Left Explore/Curated Rail + Right Detail Panel on iPad;
//    floating bottom Explore drawer & detail sheets on iPhone
//

import SwiftUI
import CoreLocation
import UIKit

// MARK: - Location Manager (When-In-Use, follow once + manual recenter)

@MainActor
final class LocationManager: NSObject, ObservableObject {
    @Published var lastLocation: CLLocation?
    @Published var authorizationStatus: CLAuthorizationStatus = .notDetermined
    @Published var isLocating = false

    var onFirstFix: ((CLLocation) -> Void)?

    private let manager = CLLocationManager()
    private var shouldCenterNextFix = true

    override init() {
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyBest
        manager.distanceFilter = 10
        authorizationStatus = manager.authorizationStatus
    }

    func start(explicit: Bool = false) {
        if explicit { shouldCenterNextFix = true }
        let status = manager.authorizationStatus
        authorizationStatus = status
        if status == .notDetermined {
            if explicit { isLocating = true }
            manager.requestWhenInUseAuthorization()
        } else if status == .authorizedWhenInUse || status == .authorizedAlways {
            isLocating = true
            manager.startUpdatingLocation()
            if explicit, let existing = lastLocation {
                isLocating = false
                shouldCenterNextFix = false
                onFirstFix?(existing)
            }
        }
    }

    func stop() {
        isLocating = false
        manager.stopUpdatingLocation()
    }
}

extension LocationManager: CLLocationManagerDelegate {
    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        let status = manager.authorizationStatus
        Task { @MainActor in
            self.authorizationStatus = status
            if status == .authorizedWhenInUse || status == .authorizedAlways {
                self.manager.startUpdatingLocation()
            } else if status == .denied || status == .restricted {
                self.isLocating = false
            }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let loc = locations.last else { return }
        Task { @MainActor in
            self.lastLocation = loc
            self.isLocating = false
            if self.shouldCenterNextFix {
                self.shouldCenterNextFix = false
                self.onFirstFix?(loc)
            }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        Task { @MainActor in
            self.isLocating = false
        }
    }
}

// MARK: - Main Web-Styled MapView Shell

struct MapView: View {
    @EnvironmentObject private var appModel: AppModel
    @EnvironmentObject private var client: APIClient
    @EnvironmentObject private var authStore: AuthStore
    @Environment(\.horizontalSizeClass) private var sizeClass

    @StateObject private var mapController = OSMMapController()
    @StateObject private var locationManager = LocationManager()

    // Data stores
    @State private var catalogPlaces: [Place] = []
    @State private var livePlaces: [String: Place] = [:]
    @State private var communityPlaces: [Place] = []
    @State private var citiesDocument: CityDatoms?
    @State private var cities: [City] = []
    @State private var isLoadingPlaces = false

    // Filters & search
    @State private var searchText = ""
    @FocusState private var searchFocused: Bool
    @State private var activeCategory = "All categories"
    @State private var openNowOnly = false
    @State private var curatedMode = false

    // Map layer & tools
    @State private var mapLayer: OSMMapLayer = .standard
    @State private var darkMap = false
    @State private var showLayersPopover = false
    @State private var measureMode = false
    @State private var measurePoints: [CLLocationCoordinate2D] = []

    // Routing & pins
    @State private var activeRoute: ActiveRoute?
    @State private var isLoadingRoute = false
    @State private var droppedPin: DroppedPin?

    // Selection & modals
    @State private var selectedPlace: Place?
    @State private var selectedCity: City?
    @State private var showExploreDrawer = false
    @State private var showAccountModal = false
    @State private var showAttributions = false
    @State private var addPlaceCoord: IdentifiableCoordinate?

    // Toast & debounced bbox task
    @State private var toastMessage: String?
    @State private var bboxQueryTask: Task<Void, Never>?

    private var isWideLayout: Bool { sizeClass == .regular }

    // Same editorial Chinatown Staff Picks list as Web http_server.clj
    private static let curatedNames: [String] = [
        "Lee How Fook",
        "Dim Sum Garden",
        "Elixr Coffee Roasters",
        "Ray's Cafe & Tea House",
        "Sang Kee Peking Duck House",
        "Terakawa Ramen",
        "Banh Mi Cali",
        "Bubblefish",
        "Paris Baguette",
        "Tiffany's Bakery",
        "Hong Kong Bakery Shop",
        "Pho Xe Lua Viet Thai Restaurant",
        "Vietnam House",
        "Ocean Harbor",
        "Spice C",
        "Kung Fu Tea",
        "Ocean City Restaurant",
        "Chinatown Beer Garden"
    ]

    // MARK: Derived Collections

    private var allMergedPlaces: [Place] {
        var map: [String: Place] = [:]
        var order: [String] = []
        for p in catalogPlaces {
            if map[p.id] == nil { order.append(p.id) }
            map[p.id] = p
        }
        for (_, p) in livePlaces {
            if map[p.id] == nil { order.append(p.id) }
            map[p.id] = p
        }
        for cp in communityPlaces {
            if map[cp.id] == nil { order.append(cp.id) }
            map[cp.id] = cp
        }
        return order.compactMap { map[$0] }
    }

    private var availableCategories: [String] {
        var seen = Set<String>()
        var list = ["All categories"]
        let preferred = ["Food & Drink", "Shopping", "Health & Wellness", "Arts & Entertainment", "Parks/Nature"]
        for p in preferred {
            seen.insert(p)
            list.append(p)
        }
        for place in catalogPlaces {
            if let g = place.categoryGroup, !g.isEmpty, !seen.contains(g) {
                seen.insert(g)
                list.append(g)
            }
        }
        return list
    }

    private var curatedPlaces: [Place] {
        var byNorm: [String: Place] = [:]
        for p in allMergedPlaces {
            byNorm[normalize(p.name)] = p
        }
        var seen = Set<String>()
        var out: [Place] = []
        for name in Self.curatedNames {
            if let hit = byNorm[normalize(name)], !seen.contains(hit.id) {
                seen.insert(hit.id)
                out.append(hit)
            }
        }
        return out
    }

    private var filteredPlaces: [Place] {
        if curatedMode {
            return curatedPlaces
        }
        let q = normalize(searchText)
        return allMergedPlaces.filter { p in
            if activeCategory != "All categories" {
                let grp = p.categoryGroup ?? p.category
                if grp.caseInsensitiveCompare(activeCategory) != .orderedSame &&
                   !grp.localizedCaseInsensitiveContains(activeCategory) {
                    return false
                }
            }
            if openNowOnly && !PlaceStatus(p.status).isOpen {
                return false
            }
            if !q.isEmpty {
                let hay = normalize("\(p.name) \(p.category) \(p.categoryGroup ?? "") \(p.address ?? "")")
                if !hay.contains(q) { return false }
            }
            return true
        }
    }

    private var railPlaces: [Place] {
        if curatedMode { return curatedPlaces }
        let centerLoc = CLLocation(latitude: mapController.center.latitude, longitude: mapController.center.longitude)
        let q = searchText.trimmingCharacters(in: .whitespacesAndNewlines)
        let base: [Place]
        if !q.isEmpty {
            base = filteredPlaces
        } else {
            let inBounds = filteredPlaces.filter { mapController.bounds.contains($0.coordinate, pad: 0.15) }
            base = inBounds.isEmpty ? filteredPlaces : inBounds
        }
        return base
            .sorted {
                CLLocation(latitude: $0.lat, longitude: $0.lon).distance(from: centerLoc) <
                CLLocation(latitude: $1.lat, longitude: $1.lon).distance(from: centerLoc)
            }
            .prefix(150)
            .map { $0 }
    }

    private var searchDropdownResults: [Place] {
        let q = searchText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return [] }
        let centerLoc = CLLocation(latitude: mapController.center.latitude, longitude: mapController.center.longitude)
        return filteredPlaces
            .sorted {
                CLLocation(latitude: $0.lat, longitude: $0.lon).distance(from: centerLoc) <
                CLLocation(latitude: $1.lat, longitude: $1.lon).distance(from: centerLoc)
            }
            .prefix(12)
            .map { $0 }
    }

    private var savedPlaceModels: [Place] {
        allMergedPlaces.filter { appModel.isSaved($0.id) }
    }

    private var totalMeasuredMeters: Double {
        guard measurePoints.count >= 2 else { return 0 }
        var total = 0.0
        for i in 1..<measurePoints.count {
            let a = CLLocation(latitude: measurePoints[i - 1].latitude, longitude: measurePoints[i - 1].longitude)
            let b = CLLocation(latitude: measurePoints[i].latitude, longitude: measurePoints[i].longitude)
            total += a.distance(from: b)
        }
        return total
    }

    // MARK: Body

    var body: some View {
        VStack(spacing: 0) {
            topBar
            categoryStrip
            bodyLayout
        }
        .background(Theme.bg)
        .task { await boot() }
        .onAppear {
            locationManager.onFirstFix = { loc in
                mapController.flyTo(loc.coordinate, zoom: 16.0)
                showToast("Located (±\(Int(loc.horizontalAccuracy)) m)")
            }
            locationManager.start(explicit: false)
        }
        .onDisappear { locationManager.stop() }
        // iPhone sheets
        .sheet(isPresented: $showExploreDrawer) {
            PlaceRailView(
                places: railPlaces,
                cities: cities,
                citiesDocument: citiesDocument,
                curatedMode: curatedMode,
                selectedPlaceId: selectedPlace?.id,
                selectedCitySlug: selectedCity?.slug,
                referenceLocation: locationManager.lastLocation?.coordinate ?? mapController.center,
                isLoading: isLoadingPlaces,
                onSelectPlace: { place in
                    showExploreDrawer = false
                    selectPlace(place, fly: true)
                },
                onDirections: { place in
                    showExploreDrawer = false
                    requestDirections(to: place.coordinate, name: place.name, mode: activeRoute?.mode ?? .driving)
                },
                onSelectCity: { city in
                    showExploreDrawer = false
                    selectCity(city)
                },
                onRefresh: {
                    Task { await queryLiveArea(forceToast: true) }
                },
                onAddPlace: {
                    showExploreDrawer = false
                    addPlaceCoord = IdentifiableCoordinate(coordinate: mapController.center)
                }
            )
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
        }
        .sheet(item: Binding(
            get: { isWideLayout ? nil : selectedPlace },
            set: { if $0 == nil { selectedPlace = nil } }
        )) { place in
            PlaceDetailView(
                place: place,
                referenceLocation: locationManager.lastLocation?.coordinate ?? mapController.center,
                onDirections: { p in
                    selectedPlace = nil
                    requestDirections(to: p.coordinate, name: p.name, mode: activeRoute?.mode ?? .driving)
                },
                onPlaceUpdated: { saved in
                    handlePlaceSaved(saved)
                },
                onClose: { selectedPlace = nil }
            )
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
        }
        .sheet(item: Binding(
            get: { isWideLayout ? nil : selectedCity },
            set: { if $0 == nil { selectedCity = nil } }
        )) { city in
            CityDetailView(
                city: city,
                document: citiesDocument,
                onShowOnMap: { c in
                    selectedCity = nil
                    if let coord = c.coordinate {
                        mapController.flyTo(coord, zoom: 13.0)
                    }
                },
                onClose: { selectedCity = nil }
            )
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
        }
        .sheet(item: $droppedPin) { pin in
            droppedPinSheet(pin)
                .presentationDetents([.height(220), .medium])
                .presentationDragIndicator(.visible)
        }
        .sheet(item: $addPlaceCoord) { item in
            NavigationStack {
                PlaceFormView(
                    place: nil,
                    initialCoordinate: item.coordinate,
                    onSaved: { saved in
                        handlePlaceSaved(saved)
                    }
                )
            }
        }
        .sheet(isPresented: $showAccountModal) {
            AccountView(savedPlaces: savedPlaceModels) { place in
                selectPlace(place, fly: true)
            }
        }
        .sheet(isPresented: $showAttributions) {
            AttributionsView()
        }
    }

    // MARK: Top Bar (exact Web .topbar look)

    private var topBar: some View {
        HStack(spacing: 10) {
            // Brand mark
            HStack(spacing: 7) {
                Text("◈")
                    .font(.system(size: 13, weight: .heavy))
                    .foregroundColor(.white)
                    .frame(width: 26, height: 26)
                    .background(Theme.accent)
                    .clipShape(RoundedRectangle(cornerRadius: 7, style: .continuous))
                if isWideLayout {
                    Text("datom.maps")
                        .font(.system(size: 15.5, weight: .bold))
                        .foregroundColor(Theme.ink)
                }
            }
            .onTapGesture {
                if curatedMode { toggleCurated() }
            }

            // Search input matching .top-search
            HStack(spacing: 7) {
                Image(systemName: "magnifyingglass")
                    .font(.system(size: 14, weight: .medium))
                    .foregroundColor(Theme.faint)

                TextField("Search places worldwide…", text: $searchText)
                    .font(.system(size: 14))
                    .foregroundColor(Theme.ink)
                    .autocorrectionDisabled()
                    .submitLabel(.search)
                    .focused($searchFocused)
                    .onSubmit {
                        Task { await searchAreaWithNominatim(searchText) }
                    }

                if !searchText.isEmpty {
                    Button {
                        searchText = ""
                    } label: {
                        Image(systemName: "xmark.circle.fill")
                            .font(.system(size: 14))
                            .foregroundColor(Theme.faint)
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 11)
            .frame(height: 38)
            .background(searchFocused ? Theme.panel : Theme.searchBg)
            .overlay(
                RoundedRectangle(cornerRadius: 9, style: .continuous)
                    .stroke(searchFocused ? Theme.accent : Color.clear, lineWidth: 1.5)
            )
            .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))

            // Gold Curated button matching .curated-btn
            Button {
                toggleCurated()
            } label: {
                HStack(spacing: 5) {
                    Image(systemName: curatedMode ? "star.fill" : "star")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(curatedMode ? Theme.curatedStar : Color(hex: 0xb7791f))
                    Text("Curated")
                        .font(.system(size: 12.5, weight: .bold))
                        .foregroundColor(curatedMode ? Theme.curatedInk : Theme.ink)
                }
                .padding(.horizontal, 10)
                .frame(height: 36)
                .background(curatedMode ? Theme.curatedBg : Theme.panel)
                .overlay(
                    RoundedRectangle(cornerRadius: 9, style: .continuous)
                        .stroke(curatedMode ? Theme.curatedBorder : Theme.line2, lineWidth: 1)
                )
                .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
            }
            .buttonStyle(.plain)

            // Profile avatar circle matching .avatar-btn
            Button {
                showAccountModal = true
            } label: {
                let initial = authStore.isLoggedIn ? String((authStore.address ?? "A").prefix(1)) : "U"
                Text(initial)
                    .font(.system(size: 13, weight: .bold))
                    .foregroundColor(authStore.isLoggedIn ? Theme.ok : Theme.accentInk)
                    .frame(width: 34, height: 34)
                    .background(authStore.isLoggedIn ? Theme.okSoft : Theme.accentSoft)
                    .clipShape(Circle())
                    .overlay(
                        Circle()
                            .stroke(authStore.isLoggedIn ? Theme.ok : Color.clear, lineWidth: 2)
                    )
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Account")
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 9)
        .background(Theme.panel)
        .overlay(alignment: .bottom) {
            Divider().background(Theme.line)
        }
    }

    // MARK: Category & Open Now Pills (matching .chips / .pill)

    private var categoryStrip: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                pillButton(title: "Open now", active: openNowOnly) {
                    openNowOnly.toggle()
                    if curatedMode { curatedMode = false }
                }

                ForEach(availableCategories, id: \.self) { category in
                    let active = (!curatedMode && activeCategory == category)
                    pillButton(title: category, active: active) {
                        if curatedMode { curatedMode = false }
                        activeCategory = category
                    }
                }
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 7)
        }
        .background(Theme.panel)
        .overlay(alignment: .bottom) {
            Divider().background(Theme.line)
        }
    }

    private func pillButton(title: String, active: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title)
                .font(.system(size: 12.5, weight: active ? .semibold : .medium))
                .foregroundColor(active ? Theme.accentInk : Theme.ink)
                .padding(.horizontal, 11)
                .frame(height: 30)
                .background(active ? Theme.accentSoft : Theme.panel)
                .overlay(
                    Capsule()
                        .stroke(active ? Color.clear : Theme.line2, lineWidth: 1)
                )
                .clipShape(Capsule())
        }
        .buttonStyle(.plain)
    }

    // MARK: Body Layout (3-column on iPad, full-bleed map + drawer on iPhone)

    private var bodyLayout: some View {
        HStack(spacing: 0) {
            if isWideLayout {
                PlaceRailView(
                    places: railPlaces,
                    cities: cities,
                    citiesDocument: citiesDocument,
                    curatedMode: curatedMode,
                    selectedPlaceId: selectedPlace?.id,
                    selectedCitySlug: selectedCity?.slug,
                    referenceLocation: locationManager.lastLocation?.coordinate ?? mapController.center,
                    isLoading: isLoadingPlaces,
                    onSelectPlace: { selectPlace($0, fly: true) },
                    onDirections: { requestDirections(to: $0.coordinate, name: $0.name, mode: activeRoute?.mode ?? .driving) },
                    onSelectCity: { selectCity($0) },
                    onRefresh: { Task { await queryLiveArea(forceToast: true) } },
                    onAddPlace: { addPlaceCoord = IdentifiableCoordinate(coordinate: mapController.center) }
                )
                .frame(width: 340)
                .overlay(alignment: .trailing) {
                    Divider().background(Theme.line)
                }
            }

            mapCanvasWithOverlays

            if isWideLayout {
                if let place = selectedPlace {
                    PlaceDetailView(
                        place: place,
                        referenceLocation: locationManager.lastLocation?.coordinate ?? mapController.center,
                        onDirections: { requestDirections(to: $0.coordinate, name: $0.name, mode: activeRoute?.mode ?? .driving) },
                        onPlaceUpdated: { handlePlaceSaved($0) },
                        onClose: { selectedPlace = nil }
                    )
                    .frame(width: 380)
                    .overlay(alignment: .leading) {
                        Divider().background(Theme.line)
                    }
                } else if let city = selectedCity {
                    CityDetailView(
                        city: city,
                        document: citiesDocument,
                        onShowOnMap: { c in
                            if let coord = c.coordinate {
                                mapController.flyTo(coord, zoom: 13.0)
                            }
                        },
                        onClose: { selectedCity = nil }
                    )
                    .frame(width: 380)
                    .overlay(alignment: .leading) {
                        Divider().background(Theme.line)
                    }
                }
            }
        }
    }

    // MARK: OpenStreetMap Canvas & Floating Web Overlays

    private var mapCanvasWithOverlays: some View {
        ZStack {
            OSMMapView(
                controller: mapController,
                places: filteredPlaces,
                communityPlaces: curatedMode ? [] : communityPlaces,
                selectedPlaceId: selectedPlace?.id,
                mapLayer: mapLayer,
                darkMap: darkMap,
                userLocation: locationManager.lastLocation,
                routeCoordinates: activeRoute?.coordinates ?? [],
                measureCoordinates: measurePoints,
                droppedPin: droppedPin?.coordinate,
                onSelectPlace: { place in
                    searchFocused = false
                    showLayersPopover = false
                    selectPlace(place, fly: false)
                },
                onMapTap: { coord in
                    searchFocused = false
                    if showLayersPopover {
                        showLayersPopover = false
                        return
                    }
                    if measureMode {
                        measurePoints.append(coord)
                        return
                    }
                    dropPin(at: coord)
                },
                onMapLongPress: { coord in
                    addPlaceCoord = IdentifiableCoordinate(coordinate: coord)
                },
                onCameraIdle: { _, _, _ in
                    scheduleLiveAreaQuery()
                },
                onAttributionTap: {
                    showAttributions = true
                }
            )
            .ignoresSafeArea(edges: .bottom)

            // Search results dropdown (matching .search-drop)
            if searchFocused && !searchText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                VStack {
                    searchDropdown
                    Spacer()
                }
                .padding(.top, 8)
                .padding(.horizontal, 12)
            }

            // Measure distance bar at top center (matching .measure-bar)
            if measureMode {
                VStack {
                    measureBar
                    Spacer()
                }
                .padding(.top, 12)
            }

            // Floating Directions card (matching .dir-panel)
            if activeRoute != nil || isLoadingRoute {
                VStack {
                    HStack {
                        directionsPanel
                        Spacer()
                    }
                    Spacer()
                }
                .padding(.top, measureMode ? 58 : 12)
                .padding(.leading, 12)
                .padding(.trailing, 64)
            }

            // Right-edge floating controls + Layers 3x2 Popover (matching .fab-col & .layers-pop)
            VStack {
                Spacer()
                HStack(alignment: .bottom, spacing: 8) {
                    Spacer()
                    if showLayersPopover {
                        layersPopover
                    }
                    fabColumn
                }
                .padding(.trailing, 12)
                .padding(.bottom, isWideLayout ? 36 : 86)
            }

            // Compact iPhone floating Explore bar at bottom
            if !isWideLayout {
                VStack {
                    Spacer()
                    compactBottomBar
                }
                .padding(.horizontal, 12)
                .padding(.bottom, 28)
            }

            // Toast notification (matching .toast)
            if let toastMessage {
                VStack {
                    Spacer()
                    Text(toastMessage)
                        .font(.system(size: 13, weight: .medium))
                        .foregroundColor(.white)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 9)
                        .background(Theme.darkSurface)
                        .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
                        .shadow(color: .black.opacity(0.22), radius: 12, y: 4)
                        .padding(.bottom, isWideLayout ? 24 : 92)
                }
                .allowsHitTesting(false)
                .transition(.opacity)
            }
        }
    }

    // MARK: Floating Subviews

    private var searchDropdown: some View {
        VStack(alignment: .leading, spacing: 2) {
            ScrollView {
                VStack(alignment: .leading, spacing: 2) {
                    if searchDropdownResults.isEmpty {
                        Text("No matching places in loaded catalog.")
                            .font(.system(size: 12.5))
                            .foregroundColor(Theme.muted)
                            .padding(.horizontal, 10)
                            .padding(.vertical, 8)
                    } else {
                        ForEach(searchDropdownResults) { place in
                            Button {
                                searchFocused = false
                                selectPlace(place, fly: true)
                            } label: {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(place.name)
                                        .font(.system(size: 13.5, weight: .semibold))
                                        .foregroundColor(Theme.ink)
                                    Text([place.displayCategory, place.address].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · "))
                                        .font(.system(size: 12))
                                        .foregroundColor(Theme.muted)
                                        .lineLimit(1)
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .padding(.horizontal, 10)
                                .padding(.vertical, 8)
                                .background(Theme.panel)
                                .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                            }
                            .buttonStyle(.plain)
                        }
                    }

                    Divider().background(Theme.line)

                    Button {
                        searchFocused = false
                        Task { await searchAreaWithNominatim(searchText) }
                    } label: {
                        HStack(spacing: 8) {
                            Image(systemName: "magnifyingglass")
                                .font(.system(size: 13, weight: .semibold))
                            Text("Search OpenStreetMap in this area for \"\(searchText)\"")
                                .font(.system(size: 13, weight: .semibold))
                                .lineLimit(1)
                        }
                        .foregroundColor(Theme.accent)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 9)
                    }
                    .buttonStyle(.plain)
                }
            }
            .frame(maxHeight: 280)
        }
        .padding(6)
        .background(Theme.panel)
        .overlay(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .stroke(Theme.line, lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
        .shadow(color: .black.opacity(0.16), radius: 18, y: 6)
        .frame(maxWidth: 520)
    }

    private var fabColumn: some View {
        VStack(spacing: 6) {
            // Zoom +/- stacked card like Leaflet zoom control
            VStack(spacing: 0) {
                Button { mapController.zoomBy(1.0) } label: {
                    Image(systemName: "plus")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundColor(Theme.ink)
                        .frame(width: 38, height: 35)
                }
                .buttonStyle(.plain)
                Divider().frame(width: 38).background(Theme.line)
                Button { mapController.zoomBy(-1.0) } label: {
                    Image(systemName: "minus")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundColor(Theme.ink)
                        .frame(width: 38, height: 35)
                }
                .buttonStyle(.plain)
            }
            .background(Theme.panel)
            .overlay(
                RoundedRectangle(cornerRadius: 9, style: .continuous)
                    .stroke(Theme.line, lineWidth: 1)
            )
            .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
            .shadow(color: .black.opacity(0.10), radius: 6, y: 2)

            fabButton(systemImage: "square.3.layers.3d", active: showLayersPopover, label: "Map Layers") {
                withAnimation(.easeInOut(duration: 0.15)) {
                    showLayersPopover.toggle()
                }
            }

            fabButton(systemImage: "ruler", active: measureMode, label: "Measure Distance") {
                measureMode.toggle()
                if !measureMode {
                    measurePoints.removeAll()
                } else {
                    showToast("Tap anywhere on the map to measure distance")
                }
            }

            fabButton(systemImage: locationManager.isLocating ? "location.fill" : "location", active: locationManager.isLocating, label: "My Location") {
                locationManager.start(explicit: true)
            }
        }
    }

    private func fabButton(systemImage: String, active: Bool, label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.system(size: 16, weight: .medium))
                .foregroundColor(active ? Theme.accentInk : Theme.muted)
                .frame(width: 38, height: 38)
                .background(active ? Theme.accentSoft : Theme.panel)
                .overlay(
                    RoundedRectangle(cornerRadius: 9, style: .continuous)
                        .stroke(active ? Theme.accentBorder : Theme.line, lineWidth: 1)
                )
                .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
                .shadow(color: .black.opacity(0.10), radius: 6, y: 2)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }

    // 3x2 Map Type popover matching Web .layers-pop
    private var layersPopover: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("Map type")
                    .font(.system(size: 13, weight: .bold))
                    .foregroundColor(Theme.ink)
                Spacer()
                Button { showLayersPopover = false } label: {
                    Image(systemName: "xmark")
                        .font(.system(size: 11, weight: .semibold))
                        .foregroundColor(Theme.muted)
                        .frame(width: 24, height: 24)
                }
                .buttonStyle(.plain)
            }

            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 6), count: 3), spacing: 6) {
                ForEach(OSMMapLayer.allCases) { layer in
                    let active = (mapLayer == layer)
                    Button {
                        mapLayer = layer
                        showLayersPopover = false
                    } label: {
                        VStack(spacing: 4) {
                            Image(systemName: layer.systemImage)
                                .font(.system(size: 15, weight: .medium))
                            Text(layer.label)
                                .font(.system(size: 11, weight: .semibold))
                        }
                        .foregroundColor(active ? Theme.accentInk : Theme.muted)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 8)
                        .background(active ? Theme.accentSoft : Color(hex: 0xfafbfc))
                        .overlay(
                            RoundedRectangle(cornerRadius: 9, style: .continuous)
                                .stroke(active ? Theme.accent : Theme.line, lineWidth: 1.5)
                        )
                        .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
                    }
                    .buttonStyle(.plain)
                }

                Button {
                    darkMap.toggle()
                } label: {
                    VStack(spacing: 4) {
                        Image(systemName: "moon.fill")
                            .font(.system(size: 15, weight: .medium))
                        Text("Dark")
                            .font(.system(size: 11, weight: .semibold))
                    }
                    .foregroundColor(darkMap ? Theme.accentInk : Theme.muted)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 8)
                    .background(darkMap ? Theme.accentSoft : Color(hex: 0xfafbfc))
                    .overlay(
                        RoundedRectangle(cornerRadius: 9, style: .continuous)
                            .stroke(darkMap ? Theme.accent : Theme.line, lineWidth: 1.5)
                    )
                    .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
                }
                .buttonStyle(.plain)
            }
        }
        .padding(12)
        .frame(width: 232)
        .background(Theme.panel)
        .overlay(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .stroke(Theme.line, lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
        .shadow(color: .black.opacity(0.18), radius: 18, y: 6)
    }

    private var measureBar: some View {
        HStack(spacing: 10) {
            Text(measurePoints.count > 1
                 ? "Total: \(Formatters.distance(totalMeasuredMeters, metric: appModel.useMetricUnits))"
                 : (measurePoints.count == 1 ? "Tap next point…" : "Tap map to measure"))
                .font(.system(size: 12.5, weight: .semibold))
                .foregroundColor(.white)

            Button("Clear") {
                measurePoints.removeAll()
            }
            .font(.system(size: 11.5, weight: .semibold))
            .foregroundColor(.white)
            .padding(.horizontal, 8)
            .padding(.vertical, 4)
            .background(Color.white.opacity(0.14))
            .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))

            Button("Done") {
                measureMode = false
                measurePoints.removeAll()
            }
            .font(.system(size: 11.5, weight: .semibold))
            .foregroundColor(.white)
            .padding(.horizontal, 8)
            .padding(.vertical, 4)
            .background(Color.white.opacity(0.14))
            .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .background(Theme.darkSurface)
        .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
        .shadow(color: .black.opacity(0.24), radius: 14, y: 4)
    }

    private var directionsPanel: some View {
        VStack(alignment: .leading, spacing: 8) {
            if isLoadingRoute && activeRoute == nil {
                HStack {
                    ProgressView().scaleEffect(0.8)
                    Text("Calculating OSRM route…")
                        .font(.system(size: 13, weight: .medium))
                        .foregroundColor(Theme.muted)
                    Spacer()
                    Button {
                        isLoadingRoute = false
                        activeRoute = nil
                    } label: {
                        Image(systemName: "xmark")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundColor(Theme.muted)
                    }
                    .buttonStyle(.plain)
                }
            } else if let route = activeRoute {
                HStack(alignment: .center) {
                    VStack(alignment: .leading, spacing: 2) {
                        HStack(spacing: 6) {
                            Text(Formatters.duration(route.durationSeconds))
                                .font(.system(size: 16, weight: .bold))
                                .foregroundColor(Theme.ink)
                            Text("(\(Formatters.distance(route.distanceMeters, metric: appModel.useMetricUnits)))")
                                .font(.system(size: 12.5))
                                .foregroundColor(Theme.muted)
                        }
                        Text("\(locationManager.lastLocation != nil ? "Your Location" : "Map Center") → \(route.destinationName)")
                            .font(.system(size: 12))
                            .foregroundColor(Theme.muted)
                            .lineLimit(1)
                    }
                    Spacer()
                    Button {
                        activeRoute = nil
                    } label: {
                        Image(systemName: "xmark")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundColor(Theme.muted)
                            .frame(width: 26, height: 26)
                            .background(Theme.bg)
                            .clipShape(RoundedRectangle(cornerRadius: 7, style: .continuous))
                    }
                    .buttonStyle(.plain)
                }

                HStack(spacing: 6) {
                    ForEach(RouteMode.allCases) { mode in
                        let selected = (route.mode == mode)
                        Button {
                            requestDirections(to: route.destination, name: route.destinationName, mode: mode)
                        } label: {
                            Label(mode.label, systemImage: mode.systemImage)
                                .font(.system(size: 12, weight: .semibold))
                                .foregroundColor(selected ? .white : Theme.ink)
                                .padding(.horizontal, 10)
                                .padding(.vertical, 6)
                                .background(selected ? Theme.accent : Theme.panel)
                                .overlay(
                                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                                        .stroke(selected ? Color.clear : Theme.line2, lineWidth: 1)
                                )
                                .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                        }
                        .buttonStyle(.plain)
                    }
                }

                if !route.steps.isEmpty {
                    Divider().background(Theme.line)
                    ScrollView {
                        VStack(spacing: 0) {
                            ForEach(route.steps.prefix(12)) { step in
                                HStack {
                                    Text(step.instruction)
                                        .font(.system(size: 12))
                                        .foregroundColor(Theme.ink)
                                        .lineLimit(2)
                                    Spacer(minLength: 8)
                                    Text(Formatters.distance(step.distanceMeters, metric: appModel.useMetricUnits))
                                        .font(.system(size: 11.5))
                                        .foregroundColor(Theme.muted)
                                }
                                .padding(.vertical, 6)
                                .overlay(alignment: .bottom) {
                                    Divider().background(Theme.line.opacity(0.6))
                                }
                            }
                        }
                    }
                    .frame(maxHeight: 165)
                }
            }
        }
        .padding(12)
        .frame(maxWidth: 320)
        .background(Theme.panel)
        .overlay(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .stroke(Theme.line, lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
        .shadow(color: .black.opacity(0.18), radius: 16, y: 6)
    }

    private var compactBottomBar: some View {
        HStack(spacing: 8) {
            Button {
                showExploreDrawer = true
            } label: {
                HStack(spacing: 8) {
                    Image(systemName: curatedMode ? "star.fill" : "list.bullet")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(curatedMode ? Theme.curatedStar : Theme.accent)
                    Text(curatedMode ? "\(railPlaces.count) staff picks · \(cities.count) cities" : "\(railPlaces.count) places in view")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(Theme.ink)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 10)
                .background(Theme.panel)
                .overlay(
                    RoundedRectangle(cornerRadius: 11, style: .continuous)
                        .stroke(Theme.line, lineWidth: 1)
                )
                .clipShape(RoundedRectangle(cornerRadius: 11, style: .continuous))
                .shadow(color: .black.opacity(0.12), radius: 10, y: 3)
            }
            .buttonStyle(.plain)

            Spacer()

            Button {
                addPlaceCoord = IdentifiableCoordinate(coordinate: mapController.center)
            } label: {
                Label("Add", systemImage: "plus")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundColor(.white)
                    .padding(.horizontal, 13)
                    .padding(.vertical, 10)
                    .background(Theme.accent)
                    .clipShape(RoundedRectangle(cornerRadius: 11, style: .continuous))
                    .shadow(color: .black.opacity(0.14), radius: 10, y: 3)
            }
            .buttonStyle(.plain)
        }
    }

    private func droppedPinSheet(_ pin: DroppedPin) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .top) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(pin.title)
                        .font(.system(size: 18, weight: .bold))
                        .foregroundColor(Theme.ink)
                    Text(pin.subtitle)
                        .font(.system(size: 12.5))
                        .foregroundColor(Theme.muted)
                        .lineLimit(2)
                }
                Spacer()
                Button { droppedPin = nil } label: {
                    Image(systemName: "xmark")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(Theme.muted)
                        .frame(width: 28, height: 28)
                        .background(Theme.bg)
                        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                }
                .buttonStyle(.plain)
            }

            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    Button {
                        let target = pin
                        droppedPin = nil
                        requestDirections(to: target.coordinate, name: target.title, mode: activeRoute?.mode ?? .driving)
                    } label: {
                        Label("Directions", systemImage: "location.north.fill")
                            .font(.system(size: 12.5, weight: .semibold))
                            .foregroundColor(.white)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 8)
                            .background(Theme.accent)
                            .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                    }
                    .buttonStyle(.plain)

                    Button {
                        let coord = pin.coordinate
                        droppedPin = nil
                        measureMode = true
                        measurePoints = [coord]
                    } label: {
                        Label("Measure", systemImage: "ruler")
                            .font(.system(size: 12.5, weight: .semibold))
                            .foregroundColor(Theme.ink)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 8)
                            .background(Theme.panel)
                            .overlay(
                                RoundedRectangle(cornerRadius: 8, style: .continuous)
                                    .stroke(Theme.line2, lineWidth: 1)
                            )
                    }
                    .buttonStyle(.plain)

                    Button {
                        let coord = pin.coordinate
                        droppedPin = nil
                        addPlaceCoord = IdentifiableCoordinate(coordinate: coord)
                    } label: {
                        Label("Add Place", systemImage: "plus")
                            .font(.system(size: 12.5, weight: .semibold))
                            .foregroundColor(Theme.ink)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 8)
                            .background(Theme.panel)
                            .overlay(
                                RoundedRectangle(cornerRadius: 8, style: .continuous)
                                    .stroke(Theme.line2, lineWidth: 1)
                            )
                    }
                    .buttonStyle(.plain)

                    Button {
                        UIPasteboard.general.string = String(format: "%.6f,%.6f", pin.coordinate.latitude, pin.coordinate.longitude)
                        showToast("Coordinates copied")
                    } label: {
                        Label("Copy Coords", systemImage: "doc.on.doc")
                            .font(.system(size: 12.5, weight: .semibold))
                            .foregroundColor(Theme.ink)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 8)
                            .background(Theme.panel)
                            .overlay(
                                RoundedRectangle(cornerRadius: 8, style: .continuous)
                                    .stroke(Theme.line2, lineWidth: 1)
                            )
                    }
                    .buttonStyle(.plain)
                }
            }

            Text(String(format: "%.5f, %.5f", pin.coordinate.latitude, pin.coordinate.longitude))
                .font(.system(size: 12, design: .monospaced))
                .foregroundColor(Theme.muted)

            Spacer()
        }
        .padding(16)
        .background(Theme.panel)
    }

    // MARK: Actions & Data Loading

    private func boot() async {
        // Instant offline first-load if bundled resources are present
        if let offline = OfflineCatalog.loadBundledPlaces(), !offline.isEmpty {
            catalogPlaces = offline
        }
        if let offlineCities = OfflineCatalog.loadBundledCities(), !offlineCities.isEmpty {
            cities = offlineCities
        }

        isLoadingPlaces = true
        do {
            let remote = try await client.places()
            if !remote.isEmpty {
                catalogPlaces = remote
                if locationManager.lastLocation == nil {
                    let coords = remote.prefix(60).map(\.coordinate)
                    mapController.fitBounds(coords, maxZoom: 15.5)
                }
            }
        } catch {
            if catalogPlaces.isEmpty {
                showToast("Could not load places catalog")
            }
        }
        isLoadingPlaces = false
        await queryLiveArea(forceToast: false)
    }

    private func scheduleLiveAreaQuery() {
        bboxQueryTask?.cancel()
        bboxQueryTask = Task {
            try? await Task.sleep(nanoseconds: 350_000_000)
            if Task.isCancelled { return }
            await queryLiveArea(forceToast: false)
        }
    }

    private func queryLiveArea(forceToast: Bool) async {
        let b = mapController.bounds
        let q = searchText.trimmingCharacters(in: .whitespacesAndNewlines)

        async let liveTask: [Place] = (try? await client.queryDatoms(
            bbox: b.bboxQuery,
            limit: 300,
            id: nil,
            query: q.isEmpty ? nil : q
        )) ?? []

        async let commTask: [Place] = (try? await client.community(
            south: b.south,
            west: b.west,
            north: b.north,
            east: b.east
        )) ?? []

        let (fetchedLive, fetchedComm) = await (liveTask, commTask)
        if !fetchedLive.isEmpty {
            var updated = false
            var nextLive = livePlaces
            for p in fetchedLive {
                if nextLive[p.id] != p {
                    nextLive[p.id] = p
                    updated = true
                }
            }
            if updated {
                if nextLive.count > 2500 {
                    nextLive = Dictionary(uniqueKeysWithValues: Array(nextLive.prefix(1800)))
                }
                livePlaces = nextLive
            }
        }
        if fetchedComm != communityPlaces {
            communityPlaces = fetchedComm
        }
        if forceToast {
            showToast("Loaded \(fetchedLive.count + fetchedComm.count) places in view")
        }
    }

    private func selectPlace(_ place: Place, fly: Bool) {
        selectedCity = nil
        droppedPin = nil
        selectedPlace = place
        if fly {
            mapController.flyTo(place.coordinate, zoom: max(mapController.zoom, 16.5))
        }
        // Mirror Web's fillPlaceProvenance(id): fetch served_by shard provenance
        if place.servedBy?.label == nil {
            let pid = place.id
            Task {
                if let hits = try? await client.queryDatoms(bbox: nil, limit: 1, id: pid),
                   let hit = hits.first(where: { $0.id == pid }),
                   let sb = hit.servedBy {
                    livePlaces[pid] = place.withProvenance(sb)
                    if selectedPlace?.id == pid {
                        selectedPlace = place.withProvenance(sb)
                    }
                }
            }
        }
    }

    private func selectCity(_ city: City) {
        selectedPlace = nil
        droppedPin = nil
        selectedCity = city
        if let coord = city.coordinate {
            mapController.flyTo(coord, zoom: 12.5)
        }
    }

    private func toggleCurated() {
        curatedMode.toggle()
        if curatedMode {
            searchText = ""
            activeCategory = "All categories"
            openNowOnly = false
            Task {
                if cities.isEmpty {
                    if let res = try? await client.citiesDocument() {
                        citiesDocument = res.document
                        cities = res.cities
                    }
                }
                let coords = curatedPlaces.map(\.coordinate)
                if coords.count >= 2 {
                    mapController.fitBounds(coords, maxZoom: 16.0)
                }
                showToast("Showing \(curatedPlaces.count) staff picks")
                if !isWideLayout {
                    showExploreDrawer = true
                }
            }
        } else {
            selectedCity = nil
            showToast("Curated view off")
        }
    }

    private func requestDirections(to destination: CLLocationCoordinate2D, name: String, mode: RouteMode) {
        let origin = locationManager.lastLocation?.coordinate ?? mapController.center
        isLoadingRoute = true
        Task {
            do {
                let route = try await client.fetchRoute(from: origin, to: destination, destinationName: name, mode: mode)
                activeRoute = route
                isLoadingRoute = false
                if !route.coordinates.isEmpty {
                    mapController.fitBounds(route.coordinates, maxZoom: 16.0)
                }
            } catch {
                isLoadingRoute = false
                showToast("Routing failed: \(error.localizedDescription)")
            }
        }
    }

    private func searchAreaWithNominatim(_ rawQuery: String) async {
        let q = rawQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return }
        showToast("Searching OpenStreetMap…")
        let b = mapController.bounds
        do {
            let hits = try await client.searchNominatim(query: q, south: b.south, west: b.west, north: b.north, east: b.east)
            if let best = hits.first, let coord = best.coordinate {
                mapController.flyTo(coord, zoom: 16.0)
                droppedPin = DroppedPin(coordinate: coord, title: best.shortName, subtitle: best.displayName)
            } else {
                showToast("No match in this area.")
            }
        } catch {
            showToast("Area search failed")
        }
    }

    private func dropPin(at coord: CLLocationCoordinate2D) {
        let pin = DroppedPin(
            coordinate: coord,
            title: "Dropped Pin",
            subtitle: String(format: "%.5f, %.5f", coord.latitude, coord.longitude)
        )
        droppedPin = pin
        let pinId = pin.id
        Task {
            if let rev = try? await client.reverseGeocode(lat: coord.latitude, lon: coord.longitude),
               droppedPin?.id == pinId {
                droppedPin = DroppedPin(coordinate: coord, title: rev.shortName, subtitle: rev.displayName)
            }
        }
    }

    private func handlePlaceSaved(_ saved: Place) {
        livePlaces[saved.id] = saved
        communityPlaces.removeAll { $0.id == saved.id }
        communityPlaces.append(saved)
        selectedPlace = saved
        mapController.flyTo(saved.coordinate, zoom: max(mapController.zoom, 16.0))
        showToast("Place saved to datom.maps")
    }

    private func normalize(_ input: String) -> String {
        input.folding(options: [.diacriticInsensitive, .caseInsensitive], locale: .current)
            .components(separatedBy: CharacterSet.alphanumerics.inverted)
            .filter { !$0.isEmpty }
            .joined(separator: " ")
    }

    private func showToast(_ message: String) {
        withAnimation(.easeInOut(duration: 0.18)) {
            toastMessage = message
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 2.6) {
            withAnimation(.easeInOut(duration: 0.18)) {
                if toastMessage == message {
                    toastMessage = nil
                }
            }
        }
    }
}

private struct IdentifiableCoordinate: Identifiable {
    let id = UUID()
    let coordinate: CLLocationCoordinate2D
}
