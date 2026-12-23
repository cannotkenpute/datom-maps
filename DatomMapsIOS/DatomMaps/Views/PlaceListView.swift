import SwiftUI
import CoreLocation

/// A list of places sorted by distance from a reference location.
/// Each row shows the place name, category group, and a status badge.
///
/// Fetches the full catalog from `GET /api/places` on appear and, when a
/// `userLocation` is provided, sorts nearest-first.
struct PlaceListView: View {
    @EnvironmentObject private var client: APIClient

    /// Reference coordinate for distance sorting. If nil, preserves catalog order.
    var userLocation: CLLocationCoordinate2D? = nil

    @State private var places: [Place] = []
    @State private var isLoading = false
    @State private var errorMessage: String?

    var body: some View {
        NavigationStack {
            content
                .navigationTitle("Places")
        }
    }

    @ViewBuilder
    private var content: some View {
        Group {
            if isLoading && places.isEmpty {
                ProgressView("Loading places…")
            } else if let errorMessage, places.isEmpty {
                VStack(spacing: 12) {
                    Text("Couldn't load places")
                        .font(.headline)
                    Text(errorMessage)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                    Button("Retry") { Task { await load() } }
                        .buttonStyle(.bordered)
                }
                .padding()
            } else {
                List(sortedPlaces) { place in
                    NavigationLink(value: place.id) {
                        PlaceRowView(place: place, distance: distanceText(for: place))
                    }
                }
                .listStyle(.plain)
            }
        }
        .navigationDestination(for: String.self) { id in
            if let place = places.first(where: { $0.id == id }) {
                PlaceDetailView(place: place)
            }
        }
        .task { await load() }
    }

    // MARK: - Loading & sorting

    private func load() async {
        isLoading = true
        errorMessage = nil
        do {
            places = try await client.places()
        } catch {
            errorMessage = (error as? ApiError)?.errorDescription ?? error.localizedDescription
        }
        isLoading = false
    }

    private var sortedPlaces: [Place] {
        guard let userLocation else { return places }
        return places.sorted {
            distance(from: userLocation, to: $0) < distance(from: userLocation, to: $1)
        }
    }

    private func distance(from origin: CLLocationCoordinate2D, to place: Place) -> CLLocationDistance {
        let a = CLLocation(latitude: origin.latitude, longitude: origin.longitude)
        let b = CLLocation(latitude: place.lat, longitude: place.lon)
        return a.distance(from: b)
    }

    private func distanceText(for place: Place) -> String? {
        guard let userLocation else { return nil }
        let formatter = MeasurementFormatter()
        formatter.unitOptions = .naturalScale
        formatter.numberFormatter.maximumFractionDigits = 1
        return formatter.string(from: Measurement(value: distance(from: userLocation, to: place), unit: UnitLength.meters))
    }
}

// MARK: - Row

private struct PlaceRowView: View {
    let place: Place
    var distance: String?

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                Text(place.name)
                    .font(.headline)
                    .lineLimit(2)

                if let group = place.categoryGroup, !group.isEmpty {
                    Text(group)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
            }

            Spacer()

            VStack(alignment: .trailing, spacing: 4) {
                StatusBadge(status: place.status)
                if let distance {
                    Text(distance)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
        }
        .padding(.vertical, 4)
    }
}

