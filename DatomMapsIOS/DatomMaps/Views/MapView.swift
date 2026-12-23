//
//  MapView.swift
//  DatomMaps
//
//  Map centered on Philadelphia with place markers colored by category group,
//  plus a pulsing "you are here" dot (When In Use location, follow-once).
//
//  Min iOS 16.0: uses iOS 17 SwiftUI `Map` where available, else an
//  `MKMapView`-backed `UIViewRepresentable` fallback.
//

import SwiftUI
import MapKit
import CoreLocation

// MARK: - Place coordinate/group helpers (canonical model is Models.Place)

/// Convenience accessors so the map view can work with the canonical `Place`
/// model from `Models.swift` without a second, colliding type.
private extension Place {
    var coordinate: CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: lat, longitude: lon)
    }

    /// Stable display bucket for coloring; unmapped groups fall back to "Other".
    var displayGroup: String {
        let g = categoryGroup?.trimmingCharacters(in: .whitespacesAndNewlines)
        return (g == nil || g!.isEmpty) ? "Other" : g!
    }
}

// MARK: - Location manager (When-In-Use, follow once)

@MainActor
final class LocationManager: NSObject, ObservableObject {
    @Published var lastLocation: CLLocation?
    @Published var authorizationStatus: CLAuthorizationStatus = .notDetermined

    private let manager = CLLocationManager()
    /// "Follow once": zoom to the first usable fix, then stop updating.
    private var hasFollowed = false

    override init() {
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
    }

    func requestWhenInUseAuthorization() {
        manager.requestWhenInUseAuthorization()
    }

    /// Ask for permission (if needed) and start a single-fix update.
    func start() {
        let status = manager.authorizationStatus
        if status == .notDetermined {
            manager.requestWhenInUseAuthorization()
        } else if status == .authorizedWhenInUse || status == .authorizedAlways {
            manager.startUpdatingLocation()
        }
    }

    func stop() {
        manager.stopUpdatingLocation()
    }
}

extension LocationManager: CLLocationManagerDelegate {
    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        Task { @MainActor in
            self.authorizationStatus = manager.authorizationStatus
            if manager.authorizationStatus == .authorizedWhenInUse
                || manager.authorizationStatus == .authorizedAlways {
                if !hasFollowed { manager.startUpdatingLocation() }
            }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager,
                                     didUpdateLocations locations: [CLLocation]) {
        Task { @MainActor in
            guard let loc = locations.last else { return }
            lastLocation = loc
            if !hasFollowed {
                hasFollowed = true
                manager.stopUpdatingLocation() // follow once
            }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager,
                                     didFailWithError error: Error) {
        // Keep the map usable without a fix; do not surface a hard error here.
        Task { @MainActor in manager.stopUpdatingLocation() }
    }
}

// MARK: - MapView (platform branch)

/// Map of places centered on Philadelphia. Tapping a marker selects that place.
struct MapView: View {
    @EnvironmentObject private var client: APIClient

    @State private var places: [Place] = []
    @State private var selectedPlace: Place?
    @StateObject private var locationManager = LocationManager()

    private static let philly =
        CLLocationCoordinate2D(latitude: 39.9526, longitude: -75.1652)

    var body: some View {
        ZStack {
            if #available(iOS 17.0, *) {
                modernMap
            } else {
                legacyMap
            }
        }
        .task { await load() }
        .onAppear { locationManager.start() }
        .onDisappear { locationManager.stop() }
    }

    private func load() async {
        do {
            places = try await client.places()
            if let first = places.first { selectedPlace = first }
        } catch {
            places = []
        }
    }

    // MARK: iOS 17 SwiftUI Map

    @available(iOS 17.0, *)
    private var modernMap: some View {
        Map(initialPosition: .region(MKCoordinateRegion(
            center: Self.philly,
            span: MKCoordinateSpan(latitudeDelta: 0.05, longitudeDelta: 0.05)
        ))) {
            ForEach(places) { place in
                Annotation(place.name, coordinate: place.coordinate) {
                    PlaceMarker(group: place.displayGroup)
                        .onTapGesture {
                            selectedPlace = place
                        }
                }
                .annotationTitles(.hidden)
            }
            if let loc = locationManager.lastLocation {
                Annotation("You", coordinate: loc.coordinate) {
                    YouAreHereDot()
                }
                .annotationTitles(.hidden)
            }
        }
        .mapStyle(.standard)
    }

    // MARK: iOS 16 MKMapView fallback

    private var legacyMap: some View {
        LegacyMapView(
            places: places,
            userLocation: locationManager.lastLocation,
            onSelect: { selectedPlace = $0 }
        )
    }
}

// MARK: - Marker (SwiftUI)

private struct PlaceMarker: View {
    let group: String

    var body: some View {
        Image(systemName: "mappin.circle.fill")
            .font(.system(size: 28, weight: .medium))
            .foregroundStyle(.white, CategoryStyle.color(for: group))
            .shadow(color: .black.opacity(0.25), radius: 3, y: 1)
    }
}

private struct YouAreHereDot: View {
    @State private var pulse = false

    var body: some View {
        ZStack {
            Circle()
                .fill(Color.blue.opacity(0.3))
                .frame(width: 36, height: 36)
                .scaleEffect(pulse ? 1.8 : 0.6)
                .opacity(pulse ? 0.0 : 0.9)
            Circle()
                .fill(Color.blue)
                .frame(width: 14, height: 14)
                .overlay(Circle().stroke(.white, lineWidth: 2))
        }
        .onAppear {
            withAnimation(.easeOut(duration: 1.4).repeatForever(autoreverses: false)) {
                pulse = true
            }
        }
    }
}

// MARK: - Legacy MKMapView representable

private struct LegacyMapView: UIViewRepresentable {
    let places: [Place]
    let userLocation: CLLocation?
    let onSelect: (Place) -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(self)
    }

    func makeUIView(context: Context) -> MKMapView {
        let map = MKMapView()
        map.delegate = context.coordinator
        map.showsUserLocation = true
        map.setRegion(
            MKCoordinateRegion(
                center: CLLocationCoordinate2D(latitude: 39.9526, longitude: -75.1652),
                span: MKCoordinateSpan(latitudeDelta: 0.05, longitudeDelta: 0.05)
            ),
            animated: false
        )
        return map
    }

    func updateUIView(_ map: MKMapView, context: Context) {
        reconcileAnnotations(on: map)
        if let loc = userLocation,
           !context.coordinator.hasCenteredOnUser,
           CLLocationCoordinate2DIsValid(loc.coordinate) {
            context.coordinator.hasCenteredOnUser = true
            map.setCenter(loc.coordinate, animated: true)
        }
    }

    private func reconcileAnnotations(on map: MKMapView) {
        let desired = Set(places.map(\.id))
        let existing = map.annotations.compactMap { $0 as? PlaceAnnotation }

        let toRemove = existing.filter { !desired.contains($0.placeID) }
        map.removeAnnotations(toRemove)

        let have = Set(map.annotations.compactMap { ($0 as? PlaceAnnotation)?.placeID })
        let toAdd = places.filter { !have.contains($0.id) }
        map.addAnnotations(toAdd.map(PlaceAnnotation.init))
    }

    static func dismantleUIView(_ map: MKMapView, coordinator: Coordinator) {
        map.delegate = nil
    }

    // MARK: Coordinator

    final class Coordinator: NSObject, MKMapViewDelegate {
        private let parent: LegacyMapView
        var hasCenteredOnUser = false

        init(_ parent: LegacyMapView) {
            self.parent = parent
        }

        func mapView(_ mapView: MKMapView, viewFor annotation: MKAnnotation) -> MKAnnotationView? {
            if annotation is MKUserLocation { return nil } // system blue dot
            guard let placeAnn = annotation as? PlaceAnnotation else { return nil }

            let reuse = "PlaceAnnotation"
            let view = mapView.dequeueReusableAnnotationView(
                withIdentifier: reuse
            ) as? MKMarkerAnnotationView ?? MKMarkerAnnotationView(
                annotation: placeAnn,
                reuseIdentifier: reuse
            )

            let color = CategoryStyle.color(for: placeAnn.group)
            view.markerTintColor = UIColor(color)
            view.glyphImage = UIImage(systemName: "mappin")
            view.glyphTintColor = .white
            view.titleVisibility = .visible
            view.canShowCallout = false // selection handled by tap below
            return view
        }

        func mapView(_ mapView: MKMapView, didSelect view: MKAnnotationView) {
            if let placeAnn = view.annotation as? PlaceAnnotation {
                parent.onSelect(placeAnn.place)
            }
        }
    }
}

/// MKAnnotation wrapper carrying the model so tap→`selectedPlace` is lossless.
private final class PlaceAnnotation: NSObject, MKAnnotation {
    let place: Place
    var coordinate: CLLocationCoordinate2D { place.coordinate }

    var title: String? { place.name }
    var subtitle: String? { place.displayGroup }

    var placeID: String { place.id }
    var group: String { place.displayGroup }

    init(place: Place) {
        self.place = place
        super.init()
    }
}
