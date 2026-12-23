import SwiftUI
import CoreLocation

// MARK: - Web-styled Explore & Curated Rail Content (matches .rail in http_server.clj)

struct PlaceRailView: View {
    let places: [Place]
    let cities: [City]
    let citiesDocument: CityDatoms?
    let curatedMode: Bool
    let selectedPlaceId: String?
    let selectedCitySlug: String?
    let referenceLocation: CLLocationCoordinate2D?
    let isLoading: Bool

    var onSelectPlace: (Place) -> Void
    var onDirections: (Place) -> Void
    var onSelectCity: (City) -> Void
    var onRefresh: () -> Void
    var onAddPlace: () -> Void

    @EnvironmentObject private var appModel: AppModel

    var body: some View {
        VStack(spacing: 0) {
            // Rail Header
            HStack(alignment: .firstTextBaseline) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(curatedMode ? "CURATED" : "EXPLORE")
                        .font(.system(size: 12, weight: .bold))
                        .tracking(0.5)
                        .foregroundColor(Theme.faint)
                    if curatedMode {
                        Text("Staff picks")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundColor(Theme.curatedSub)
                    }
                }
                Spacer()
                Text(curatedMode ? "\(places.count) staff picks" : "\(places.count) places")
                    .font(.system(size: 12))
                    .foregroundColor(Theme.muted)
            }
            .padding(.horizontal, 14)
            .padding(.top, 12)
            .padding(.bottom, 8)

            Divider().background(Theme.line)

            // List Body
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 4) {
                    if curatedMode && !cities.isEmpty {
                        citiesSection
                        HStack {
                            Text("STAFF PICKS")
                                .font(.system(size: 11.5, weight: .bold))
                                .tracking(0.5)
                                .foregroundColor(Theme.faint)
                            Spacer()
                            Text("Chinatown · Philadelphia")
                                .font(.system(size: 11))
                                .foregroundColor(Theme.faint)
                        }
                        .padding(.horizontal, 6)
                        .padding(.top, 8)
                        .padding(.bottom, 2)
                    }

                    if isLoading && places.isEmpty {
                        HStack {
                            Spacer()
                            ProgressView("Loading places…")
                                .font(.system(size: 13))
                                .padding(.vertical, 30)
                            Spacer()
                        }
                    } else if places.isEmpty {
                        VStack(spacing: 6) {
                            Text("Nothing here yet")
                                .font(.system(size: 14, weight: .semibold))
                                .foregroundColor(Theme.ink)
                            Text("Pan the OpenStreetMap view, change filters, or tap Refresh in view.")
                                .font(.system(size: 12.5))
                                .foregroundColor(Theme.muted)
                                .multilineTextAlignment(.center)
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 30)
                        .padding(.horizontal, 16)
                    } else {
                        ForEach(places) { place in
                            placeCard(place)
                        }
                    }
                }
                .padding(.horizontal, 8)
                .padding(.vertical, 8)
            }

            Divider().background(Theme.line)

            // Rail Footer (matching .rail-foot)
            HStack(spacing: 8) {
                Button(action: onRefresh) {
                    Label("Refresh in view", systemImage: "arrow.clockwise")
                        .font(.system(size: 11.5, weight: .semibold))
                        .foregroundColor(Theme.ink)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 6)
                        .background(Theme.panel)
                        .overlay(
                            RoundedRectangle(cornerRadius: 7, style: .continuous)
                                .stroke(Theme.line2, lineWidth: 1)
                        )
                }
                .buttonStyle(.plain)

                Button(action: onAddPlace) {
                    Label("Add place", systemImage: "plus")
                        .font(.system(size: 11.5, weight: .semibold))
                        .foregroundColor(.white)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 6)
                        .background(Theme.accent)
                        .clipShape(RoundedRectangle(cornerRadius: 7, style: .continuous))
                }
                .buttonStyle(.plain)

                Spacer()
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 9)
            .background(Color(hex: 0xfbfcfd))
        }
        .background(Theme.panel)
    }

    // MARK: Cities Section (matching .cities-block in http_server.clj)

    private var citiesSection: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text("CITIES")
                    .font(.system(size: 11.5, weight: .bold))
                    .tracking(0.5)
                    .foregroundColor(Theme.faint)
                Spacer()
                let headShort = citiesDocument?.head.map { " · \(String($0.prefix(14)))…" } ?? ""
                Text("d5 datom\(headShort)")
                    .font(.system(size: 10, weight: .semibold, design: .monospaced))
                    .foregroundColor(Theme.accentInk)
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background(Theme.accentSoft)
                    .overlay(
                        RoundedRectangle(cornerRadius: 5, style: .continuous)
                            .stroke(Theme.accentBorder, lineWidth: 1)
                    )
                    .clipShape(RoundedRectangle(cornerRadius: 5, style: .continuous))
            }
            .padding(.horizontal, 4)

            ForEach(cities) { city in
                let isSelected = (city.slug == selectedCitySlug)
                Button {
                    onSelectCity(city)
                } label: {
                    HStack(spacing: 10) {
                        AsyncPhoto(city.photoUrl)
                            .frame(width: 82, height: 70)
                            .clipped()

                        VStack(alignment: .leading, spacing: 2) {
                            Text(city.name ?? city.slug)
                                .font(.system(size: 13, weight: .bold))
                                .foregroundColor(Theme.ink)
                                .lineLimit(1)
                            if !city.subtitle.isEmpty {
                                Text(city.subtitle)
                                    .font(.system(size: 11))
                                    .foregroundColor(Theme.muted)
                                    .lineLimit(1)
                            }
                            if let blurb = city.blurb, !blurb.isEmpty {
                                Text(blurb)
                                    .font(.system(size: 11.5))
                                    .foregroundColor(Theme.muted)
                                    .lineLimit(2)
                            }
                        }
                        .padding(.vertical, 6)
                        .padding(.trailing, 8)
                        Spacer(minLength: 0)
                    }
                    .background(Theme.panel)
                    .overlay(
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .stroke(isSelected ? Theme.accent : Theme.line, lineWidth: isSelected ? 1.5 : 1)
                    )
                    .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                }
                .buttonStyle(.plain)
            }
        }
        .padding(.bottom, 8)
        .overlay(alignment: .bottom) {
            Divider().background(Theme.line)
        }
    }

    // MARK: Result Card (matching .card in http_server.clj)

    private func placeCard(_ place: Place) -> some View {
        let isSelected = (place.id == selectedPlaceId)
        let dotColor = place.isCommunity ? Theme.communityGreen : CategoryStyle.color(for: place.categoryGroup ?? place.category)

        return HStack(alignment: .center, spacing: 8) {
            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 6) {
                    Text(place.name)
                        .font(.system(size: 13.5, weight: .semibold))
                        .foregroundColor(Theme.ink)
                        .lineLimit(2)
                    if curatedMode {
                        Text("★ Staff pick")
                            .font(.system(size: 10, weight: .bold))
                            .foregroundColor(Theme.curatedInk)
                            .padding(.horizontal, 5)
                            .padding(.vertical, 2)
                            .background(Theme.curatedTagBg)
                            .overlay(
                                RoundedRectangle(cornerRadius: 5, style: .continuous)
                                    .stroke(Theme.curatedBorder, lineWidth: 1)
                            )
                            .clipShape(RoundedRectangle(cornerRadius: 5, style: .continuous))
                    }
                }

                HStack(spacing: 5) {
                    Circle()
                        .fill(dotColor)
                        .frame(width: 7, height: 7)
                    Text(place.displayCategory)
                        .lineLimit(1)
                    if let distText = distanceLabel(for: place) {
                        Text("·")
                        Text(distText)
                    } else {
                        Text("·")
                        Text(String(format: "%.4f, %.4f", place.lat, place.lon))
                            .monospacedDigit()
                    }
                }
                .font(.system(size: 12))
                .foregroundColor(Theme.muted)
            }

            Spacer(minLength: 4)

            Button {
                onDirections(place)
            } label: {
                Image(systemName: "location.north.fill")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundColor(Theme.accentInk)
                    .frame(width: 28, height: 28)
                    .background(Theme.accentSoft)
                    .clipShape(RoundedRectangle(cornerRadius: 7, style: .continuous))
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Directions to \(place.name)")
        }
        .padding(.horizontal, 11)
        .padding(.vertical, 9)
        .background(isSelected ? Theme.accentSoft : Theme.panel)
        .overlay(
            RoundedRectangle(cornerRadius: 9, style: .continuous)
                .stroke(isSelected ? Theme.accentBorder : Color.clear, lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
        .contentShape(Rectangle())
        .onTapGesture {
            onSelectPlace(place)
        }
    }

    private func distanceLabel(for place: Place) -> String? {
        guard let ref = referenceLocation else { return nil }
        let a = CLLocation(latitude: ref.latitude, longitude: ref.longitude)
        let b = CLLocation(latitude: place.lat, longitude: place.lon)
        return Formatters.distance(a.distance(from: b), metric: appModel.useMetricUnits)
    }
}

/// Standalone list view kept for compatibility with previews/tests.
struct PlaceListView: View {
    @EnvironmentObject private var client: APIClient
    @State private var places: [Place] = []
    @State private var isLoading = false

    var body: some View {
        NavigationStack {
            PlaceRailView(
                places: places,
                cities: [],
                citiesDocument: nil,
                curatedMode: false,
                selectedPlaceId: nil,
                selectedCitySlug: nil,
                referenceLocation: nil,
                isLoading: isLoading,
                onSelectPlace: { _ in },
                onDirections: { _ in },
                onSelectCity: { _ in },
                onRefresh: { Task { await load() } },
                onAddPlace: {}
            )
            .navigationTitle("Places")
            .task { await load() }
        }
    }

    private func load() async {
        isLoading = true
        places = (try? await client.places()) ?? OfflineCatalog.loadBundledPlaces() ?? []
        isLoading = false
    }
}
