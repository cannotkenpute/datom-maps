import SwiftUI
import UIKit
import CoreLocation

// MARK: - Web-styled Place Detail View (matches .detail panel in http_server.clj)

struct PlaceDetailView: View {
    let place: Place
    var referenceLocation: CLLocationCoordinate2D? = nil
    var onDirections: ((Place) -> Void)? = nil
    var onPlaceUpdated: ((Place) -> Void)? = nil
    var onClose: (() -> Void)? = nil

    @EnvironmentObject private var appModel: AppModel
    @EnvironmentObject private var client: APIClient

    @State private var activeTab: DetailTab = .overview
    @State private var showCustomize = false
    @State private var lightboxURL: String?
    @State private var copiedToast: String?
    @State private var showShareSheet = false

    enum DetailTab: String, CaseIterable {
        case overview = "Overview"
        case photos = "Photos"
        case about = "About"
    }

    private var distanceMeters: Double? {
        guard let ref = referenceLocation else { return nil }
        let a = CLLocation(latitude: ref.latitude, longitude: ref.longitude)
        let b = CLLocation(latitude: place.lat, longitude: place.lon)
        return a.distance(from: b)
    }

    private var photos: [String] {
        (place.photoUrls ?? []).filter { !$0.isEmpty }
    }

    private var isSaved: Bool {
        appModel.isSaved(place.id)
    }

    var body: some View {
        VStack(spacing: 0) {
            header
            Divider().background(Theme.line)
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    actionChips
                        .padding(.horizontal, 16)
                        .padding(.top, 12)

                    if !photos.isEmpty {
                        photoStrip
                            .padding(.top, 12)
                    }

                    subtabsBar
                        .padding(.top, 12)

                    tabBody
                        .padding(.horizontal, 16)
                        .padding(.top, 10)
                        .padding(.bottom, 24)
                }
            }
        }
        .background(Theme.panel)
        .overlay(alignment: .bottom) {
            if let toast = copiedToast {
                Text(toast)
                    .font(.system(size: 12.5, weight: .medium))
                    .foregroundColor(.white)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 8)
                    .background(Theme.darkSurface)
                    .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
                    .padding(.bottom, 16)
                    .transition(.opacity)
            }
        }
        .sheet(isPresented: $showCustomize) {
            NavigationStack {
                PlaceFormView(
                    place: place,
                    initialCoordinate: place.coordinate,
                    onSaved: { saved in
                        onPlaceUpdated?(saved)
                    }
                )
            }
        }
        .sheet(isPresented: $showShareSheet) {
            ActivitySheet(items: [shareText])
        }
        .fullScreenCover(isPresented: Binding(
            get: { lightboxURL != nil },
            set: { if !$0 { lightboxURL = nil } }
        )) {
            if let src = lightboxURL {
                PhotoLightboxView(urlString: src) {
                    lightboxURL = nil
                }
            }
        }
    }

    private var shareText: String {
        var parts = [place.name]
        if let address = place.address, !address.isEmpty { parts.append(address) }
        parts.append(String(format: "%.5f, %.5f", place.lat, place.lon))
        parts.append("https://map.datom.world")
        return parts.joined(separator: " — ")
    }

    // MARK: Header

    private var header: some View {
        HStack(alignment: .top, spacing: 10) {
            VStack(alignment: .leading, spacing: 4) {
                Text(place.name)
                    .font(.system(size: 19, weight: .bold))
                    .foregroundColor(Theme.ink)
                    .fixedSize(horizontal: false, vertical: true)

                HStack(spacing: 6) {
                    Circle()
                        .fill(place.isCommunity ? Theme.communityGreen : CategoryStyle.color(for: place.categoryGroup ?? place.category))
                        .frame(width: 8, height: 8)
                    Text(place.displayCategory)
                        .font(.system(size: 12.5))
                        .foregroundColor(Theme.muted)
                    if place.status != nil {
                        Text("·").foregroundColor(Theme.faint)
                        StatusBadge(place.status)
                    }
                    if let d = distanceMeters {
                        Text("·").foregroundColor(Theme.faint)
                        Text(Formatters.distance(d, metric: appModel.useMetricUnits))
                            .font(.system(size: 12.5))
                            .foregroundColor(Theme.muted)
                    }
                }
            }

            Spacer(minLength: 8)

            if let onClose {
                Button(action: onClose) {
                    Image(systemName: "xmark")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(Theme.muted)
                        .frame(width: 30, height: 30)
                        .background(Theme.bg)
                        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                }
                .buttonStyle(.plain)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(Theme.panel)
    }

    // MARK: Action Chips (matching Web .actions / .chip)

    private var actionChips: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 7) {
                Button {
                    if let onDirections {
                        onDirections(place)
                    } else if let url = URL(string: "https://www.openstreetmap.org/directions?to=\(place.lat),\(place.lon)") {
                        UIApplication.shared.open(url)
                    }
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

                chipButton(
                    title: isSaved ? "Saved" : "Save",
                    systemImage: isSaved ? "bookmark.fill" : "bookmark",
                    highlighted: isSaved
                ) {
                    appModel.toggleSave(placeId: place.id)
                    flashToast(isSaved ? "Saved place" : "Removed from saved")
                }

                chipButton(title: "Share", systemImage: "square.and.arrow.up") {
                    showShareSheet = true
                }

                if let phone = place.phone, !phone.isEmpty,
                   let telURL = URL(string: "tel:\(phone.filter { $0.isNumber || $0 == "+" })") {
                    chipButton(title: "Call", systemImage: "phone") {
                        UIApplication.shared.open(telURL)
                    }
                }

                if let website = place.website, !website.isEmpty,
                   let webURL = normalizedURL(website) {
                    chipButton(title: "Website", systemImage: "globe") {
                        UIApplication.shared.open(webURL)
                    }
                }

                chipButton(title: "Customize", systemImage: "pencil") {
                    showCustomize = true
                }
            }
        }
    }

    private func chipButton(title: String, systemImage: String, highlighted: Bool = false, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Label(title, systemImage: systemImage)
                .font(.system(size: 12.5, weight: .semibold))
                .foregroundColor(highlighted ? Theme.accentInk : Theme.ink)
                .padding(.horizontal, 11)
                .padding(.vertical, 7)
                .background(highlighted ? Theme.accentSoft : Theme.panel)
                .overlay(
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .stroke(highlighted ? Theme.accentBorder : Theme.line2, lineWidth: 1)
                )
                .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
        }
        .buttonStyle(.plain)
    }

    // MARK: Photo Strip

    private var photoStrip: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(photos, id: \.self) { urlString in
                    Button {
                        lightboxURL = urlString
                    } label: {
                        AsyncPhoto(urlString)
                            .frame(width: 132, height: 94)
                            .overlay(
                                RoundedRectangle(cornerRadius: 10, style: .continuous)
                                    .stroke(Theme.line, lineWidth: 1)
                            )
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 16)
        }
    }

    // MARK: Subtabs (matching Web .subtabs)

    private var subtabsBar: some View {
        HStack(spacing: 4) {
            ForEach(DetailTab.allCases, id: \.self) { tab in
                let active = (activeTab == tab)
                let title = tab == .photos ? "Photos (\(photos.count))" : tab.rawValue
                Button {
                    activeTab = tab
                } label: {
                    VStack(spacing: 8) {
                        Text(title)
                            .font(.system(size: 12.5, weight: .semibold))
                            .foregroundColor(active ? Theme.accentInk : Theme.muted)
                            .padding(.horizontal, 10)
                            .padding(.top, 8)
                        Rectangle()
                            .fill(active ? Theme.accent : Color.clear)
                            .frame(height: 2.5)
                    }
                }
                .buttonStyle(.plain)
            }
            Spacer()
        }
        .padding(.horizontal, 12)
        .overlay(alignment: .bottom) {
            Divider().background(Theme.line)
        }
    }

    // MARK: Tab Body

    @ViewBuilder
    private var tabBody: some View {
        switch activeTab {
        case .overview:
            overviewTab
        case .photos:
            photosTab
        case .about:
            aboutTab
        }
    }

    private var overviewTab: some View {
        VStack(alignment: .leading, spacing: 0) {
            if let description = place.description, !description.isEmpty {
                Text(description)
                    .font(.system(size: 13.5))
                    .foregroundColor(Theme.ink)
                    .padding(.vertical, 10)
                Divider().background(Theme.line)
            }

            infoRow(
                icon: "mappin.and.ellipse",
                text: (place.address?.isEmpty == false) ? place.address! : "Address not listed",
                actionTitle: (place.address?.isEmpty == false) ? "Copy" : nil
            ) {
                if let addr = place.address {
                    UIPasteboard.general.string = addr
                    flashToast("Address copied")
                }
            }

            infoRow(
                icon: "clock",
                text: (place.openingHours?.isEmpty == false) ? place.openingHours! : (PlaceStatus(place.status).isOpen ? "Open now" : "Hours not listed"),
                actionTitle: nil,
                action: nil
            )

            if let phone = place.phone, !phone.isEmpty {
                infoRow(icon: "phone", text: phone, actionTitle: "Call") {
                    if let url = URL(string: "tel:\(phone.filter { $0.isNumber || $0 == "+" })") {
                        UIApplication.shared.open(url)
                    }
                }
            }

            if let website = place.website, !website.isEmpty {
                infoRow(icon: "globe", text: website.replacingOccurrences(of: "https://", with: "").replacingOccurrences(of: "http://", with: ""), actionTitle: "Open") {
                    if let url = normalizedURL(website) {
                        UIApplication.shared.open(url)
                    }
                }
            }

            let coordText = String(format: "%.5f, %.5f", place.lat, place.lon)
            let etaSuffix: String = {
                guard let d = distanceMeters else { return "" }
                let walkMin = max(1, Int(ceil(d / 80.0)))
                let driveMin = max(1, Int(ceil(d / 500.0)))
                return " · \(walkMin) min walk · \(driveMin) min drive"
            }()
            infoRow(icon: "scope", text: coordText + etaSuffix, actionTitle: "Copy") {
                UIPasteboard.general.string = String(format: "%.6f,%.6f", place.lat, place.lon)
                flashToast("Coordinates copied")
            }

            if let sb = place.servedBy {
                servedByRow(sb)
            }
        }
    }

    private func servedByRow(_ sb: ServedBy) -> some View {
        HStack(spacing: 10) {
            Circle()
                .fill(sb.label != nil ? Theme.ok : Theme.faint)
                .frame(width: 8, height: 8)
                .padding(3)
                .background((sb.label != nil ? Theme.okSoft : Theme.bg))
                .clipShape(Circle())

            if let label = sb.label, !label.isEmpty {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Served by \(label)")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(Theme.ink)
                    if let shard = sb.shard {
                        Text("shard \(shard)/\(sb.n ?? 16)")
                            .font(.system(size: 11.5))
                            .foregroundColor(Theme.muted)
                    }
                }
                Spacer()
                if let nodeId = sb.nodeId, !nodeId.isEmpty {
                    Button {
                        UIPasteboard.general.string = nodeId
                        flashToast("Node ID copied")
                    } label: {
                        Text(nodeId)
                            .font(.system(size: 11, weight: .semibold, design: .monospaced))
                            .foregroundColor(Theme.ink)
                            .padding(.horizontal, 8)
                            .padding(.vertical, 4)
                            .background(Theme.panel)
                            .overlay(
                                RoundedRectangle(cornerRadius: 6, style: .continuous)
                                    .stroke(Theme.line2, lineWidth: 1)
                            )
                    }
                    .buttonStyle(.plain)
                }
            } else if let shard = sb.shard {
                Text("shard \(shard)/\(sb.n ?? 16) — no online node holds this shard")
                    .font(.system(size: 12.5))
                    .foregroundColor(Theme.muted)
                Spacer()
            }
        }
        .padding(.vertical, 10)
        .overlay(alignment: .bottom) {
            Divider().background(Theme.line.opacity(0.6))
        }
    }

    private var photosTab: some View {
        VStack(alignment: .leading, spacing: 12) {
            if photos.isEmpty {
                Text("No photos listed yet. Tap Customize to add photo URLs to this place.")
                    .font(.system(size: 13))
                    .foregroundColor(Theme.muted)
                    .padding(.vertical, 12)
            } else {
                LazyVGrid(columns: [GridItem(.flexible(), spacing: 8), GridItem(.flexible(), spacing: 8)], spacing: 8) {
                    ForEach(photos, id: \.self) { src in
                        Button {
                            lightboxURL = src
                        } label: {
                            AsyncPhoto(src)
                                .frame(height: 124)
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        }
    }

    private var aboutTab: some View {
        VStack(alignment: .leading, spacing: 0) {
            kvRow("Category", place.displayCategory)
            kvRow("Source", place.source ?? "datom.maps")
            kvRow("Datom ID", place.id, mono: true)
            kvRow("Coordinates", String(format: "%.6f, %.6f", place.lat, place.lon), mono: true)
            if let ov = place.overtureId, !ov.isEmpty {
                kvRow("Overture ID", ov, mono: true)
            }

            Button {
                showCustomize = true
            } label: {
                Label("Suggest an edit / Customize place", systemImage: "pencil")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundColor(Theme.accentInk)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 10)
                    .background(Theme.accentSoft)
                    .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
            }
            .buttonStyle(.plain)
            .padding(.top, 14)
        }
    }

    private func infoRow(icon: String, text: String, actionTitle: String?, action: (() -> Void)?) -> some View {
        HStack(alignment: .center, spacing: 11) {
            Image(systemName: icon)
                .font(.system(size: 14, weight: .medium))
                .foregroundColor(Theme.accent)
                .frame(width: 20)
            Text(text)
                .font(.system(size: 13))
                .foregroundColor(Theme.ink)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 8)
            if let actionTitle, let action {
                Button(action: action) {
                    Text(actionTitle)
                        .font(.system(size: 11.5, weight: .semibold))
                        .foregroundColor(Theme.ink)
                        .padding(.horizontal, 9)
                        .padding(.vertical, 4)
                        .background(Theme.panel)
                        .overlay(
                            RoundedRectangle(cornerRadius: 6, style: .continuous)
                                .stroke(Theme.line2, lineWidth: 1)
                        )
                }
                .buttonStyle(.plain)
            }
        }
        .padding(.vertical, 10)
        .overlay(alignment: .bottom) {
            Divider().background(Theme.line.opacity(0.6))
        }
    }

    private func kvRow(_ key: String, _ value: String, mono: Bool = false) -> some View {
        HStack(alignment: .top, spacing: 12) {
            Text(key)
                .font(.system(size: 12.5))
                .foregroundColor(Theme.muted)
            Spacer()
            Text(value)
                .font(mono ? .system(size: 11.5, design: .monospaced) : .system(size: 12.5, weight: .medium))
                .foregroundColor(Theme.ink)
                .multilineTextAlignment(.trailing)
                .textSelection(.enabled)
        }
        .padding(.vertical, 9)
        .overlay(alignment: .bottom) {
            Divider().background(Theme.line.opacity(0.6))
        }
    }

    private func normalizedURL(_ raw: String) -> URL? {
        if raw.lowercased().hasPrefix("http://") || raw.lowercased().hasPrefix("https://") {
            return URL(string: raw)
        }
        return URL(string: "https://\(raw)")
    }

    private func flashToast(_ message: String) {
        withAnimation { copiedToast = message }
        DispatchQueue.main.asyncAfter(deadline: .now() + 2.0) {
            withAnimation {
                if copiedToast == message { copiedToast = nil }
            }
        }
    }
}

// MARK: - City Detail View (matches Web openCityDetail() for d5 cities)

struct CityDetailView: View {
    let city: City
    let document: CityDatoms?
    var onShowOnMap: (City) -> Void
    var onClose: () -> Void

    @State private var lightboxURL: String?
    @State private var copied = false

    private var shareURLString: String {
        "https://map.datom.world/curated?city=\(city.slug)"
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack(alignment: .top, spacing: 10) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(city.name ?? city.slug)
                        .font(.system(size: 19, weight: .bold))
                        .foregroundColor(Theme.ink)
                    HStack(spacing: 5) {
                        if !city.subtitle.isEmpty {
                            Text(city.subtitle)
                        }
                        if let lat = city.lat, let lng = city.lng {
                            Text("·")
                            Text(String(format: "%.4f, %.4f", lat, lng))
                                .monospacedDigit()
                        }
                    }
                    .font(.system(size: 12.5))
                    .foregroundColor(Theme.muted)
                }
                Spacer()
                Button(action: onClose) {
                    Image(systemName: "xmark")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(Theme.muted)
                        .frame(width: 30, height: 30)
                        .background(Theme.bg)
                        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                }
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 12)

            Divider().background(Theme.line)

            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    let photos = city.allPhotos
                    if let hero = photos.first {
                        Button { lightboxURL = hero } label: {
                            AsyncPhoto(hero)
                                .frame(height: 195)
                        }
                        .buttonStyle(.plain)
                    }

                    if photos.count > 1 {
                        LazyVGrid(columns: [GridItem(.flexible(), spacing: 6), GridItem(.flexible(), spacing: 6)], spacing: 6) {
                            ForEach(Array(photos.dropFirst()), id: \.self) { src in
                                Button { lightboxURL = src } label: {
                                    AsyncPhoto(src)
                                        .frame(height: 100)
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }

                    if let blurb = city.blurb, !blurb.isEmpty {
                        Text(blurb)
                            .font(.system(size: 14))
                            .foregroundColor(Theme.ink)
                            .lineSpacing(3)
                    }

                    HStack(spacing: 8) {
                        Button {
                            onShowOnMap(city)
                        } label: {
                            Label("Show on map", systemImage: "location.north.fill")
                                .font(.system(size: 12.5, weight: .semibold))
                                .foregroundColor(.white)
                                .padding(.horizontal, 12)
                                .padding(.vertical, 8)
                                .background(Theme.accent)
                                .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                        }
                        .buttonStyle(.plain)

                        Button {
                            UIPasteboard.general.string = shareURLString
                            copied = true
                            DispatchQueue.main.asyncAfter(deadline: .now() + 2) { copied = false }
                        } label: {
                            Label(copied ? "Copied link" : "Share link", systemImage: "square.and.arrow.up")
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

                        if let page = city.photoPage, let url = URL(string: page) {
                            Link(destination: url) {
                                Text("Photo page")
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
                        }
                    }

                    Text("DATOM.WORLD · D5")
                        .font(.system(size: 11, weight: .bold))
                        .foregroundColor(Theme.faint)
                        .padding(.top, 6)

                    VStack(spacing: 0) {
                        d5Row("entity", city.id)
                        d5Row("protocol", document?.protocol ?? "datom.world/d5")
                        if let head = document?.head, !head.isEmpty {
                            d5Row("head", String(head.prefix(34)) + "…")
                        }
                        if let count = document?.count {
                            d5Row("datoms", "\(count)")
                        }
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 4)
                    .background(Theme.cardBg)
                    .overlay(
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .stroke(Theme.line, lineWidth: 1)
                    )
                    .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))

                    if let credit = city.photoCredit, !credit.isEmpty {
                        Text("Photos: \(credit)")
                            .font(.system(size: 11.5))
                            .foregroundColor(Theme.muted)
                    }
                }
                .padding(16)
            }
        }
        .background(Theme.panel)
        .fullScreenCover(isPresented: Binding(
            get: { lightboxURL != nil },
            set: { if !$0 { lightboxURL = nil } }
        )) {
            if let src = lightboxURL {
                PhotoLightboxView(urlString: src) { lightboxURL = nil }
            }
        }
    }

    private func d5Row(_ key: String, _ value: String) -> some View {
        HStack {
            Text(key)
                .font(.system(size: 11.5, design: .monospaced))
                .foregroundColor(Theme.muted)
            Spacer()
            Text(value)
                .font(.system(size: 11.5, design: .monospaced))
                .foregroundColor(Theme.ink)
                .lineLimit(1)
                .truncationMode(.middle)
        }
        .padding(.vertical, 6)
        .overlay(alignment: .bottom) {
            Divider().background(Theme.line.opacity(0.6))
        }
    }
}

// MARK: - Add / Customize Place Form (with Overture Autofill matching map_contribution.js)

struct PlaceFormView: View {
    let place: Place?
    var initialCoordinate: CLLocationCoordinate2D? = nil
    var onSaved: ((Place) -> Void)? = nil

    @EnvironmentObject private var client: APIClient
    @Environment(\.dismiss) private var dismiss

    @State private var suggestions: [Place] = []
    @State private var selectedSuggestionId: String = ""
    @State private var suggestionsStatus: String = "Looking for nearby Overture places…"

    @State private var name: String = ""
    @State private var category: String = "restaurant"
    @State private var categoryGroup: String = ""
    @State private var address: String = ""
    @State private var phone: String = ""
    @State private var website: String = ""
    @State private var openingHours: String = ""
    @State private var description: String = ""
    @State private var photoUrlsText: String = ""
    @State private var lat: Double = 39.9526
    @State private var lon: Double = -75.1592
    @State private var overtureId: String? = nil

    @State private var isSaving = false
    @State private var errorMessage: String?

    private let categoryOptions = [
        "restaurant", "cafe", "bar", "bakery",
        "hotel", "attraction", "museum", "park",
        "shopping", "grocery", "pharmacy", "hospital",
        "diagnostics_imaging_or_lab_service", "dentist", "clinic",
        "school", "library", "place_of_worship",
        "transportation", "other"
    ]

    private var isEditing: Bool { place != nil }

    var body: some View {
        Form {
            Section {
                Picker("Nearby Overture places", selection: $selectedSuggestionId) {
                    Text("Manual entry").tag("")
                    ForEach(suggestions) { item in
                        Text("\(item.name) · \(item.displayCategory)").tag(item.id)
                    }
                }
                .onChange(of: selectedSuggestionId) { pickedId in
                    if let hit = suggestions.first(where: { $0.id == pickedId }) {
                        applySuggestion(hit)
                    } else {
                        overtureId = nil
                    }
                }
            } header: {
                Text("Overture Autofill")
            } footer: {
                Text(suggestionsStatus)
            }

            Section("Basic Info") {
                TextField("Name", text: $name)
                Picker("Category", selection: $category) {
                    ForEach(categoryOptions, id: \.self) { Text($0) }
                    if !categoryOptions.contains(category) {
                        Text(category).tag(category)
                    }
                }
                TextField("Category Group (e.g. Food & Drink)", text: $categoryGroup)
            }

            Section("Location") {
                TextField("Address", text: $address)
                HStack {
                    Text("Latitude")
                    Spacer()
                    TextField("lat", value: $lat, format: .number)
                        .keyboardType(.numbersAndPunctuation)
                        .multilineTextAlignment(.trailing)
                }
                HStack {
                    Text("Longitude")
                    Spacer()
                    TextField("lon", value: $lon, format: .number)
                        .keyboardType(.numbersAndPunctuation)
                        .multilineTextAlignment(.trailing)
                }
            }

            Section("Contact & Details") {
                TextField("Phone", text: $phone)
                    .keyboardType(.phonePad)
                TextField("Website", text: $website)
                    .keyboardType(.URL)
                    .textInputAutocapitalization(.never)
                TextField("Opening Hours", text: $openingHours)
                TextField("Description", text: $description, axis: .vertical)
                    .lineLimit(3...6)
            }

            Section("Photos (one URL per line, max 6)") {
                TextEditor(text: $photoUrlsText)
                    .frame(minHeight: 72)
                    .textInputAutocapitalization(.never)
                    .keyboardType(.URL)
            }

            if let errorMessage {
                Section {
                    Text(errorMessage)
                        .foregroundColor(Theme.danger)
                }
            }

            Section {
                Button {
                    save()
                } label: {
                    HStack {
                        Spacer()
                        if isSaving {
                            ProgressView()
                        } else {
                            Text(isEditing ? "Save Place" : "Publish Place")
                                .fontWeight(.semibold)
                        }
                        Spacer()
                    }
                }
                .disabled(isSaving || name.trimmingCharacters(in: .whitespaces).isEmpty)
            } footer: {
                Text("Saving publishes this place as datom.world/d5 datoms.")
            }
        }
        .navigationTitle(isEditing ? "Customize Place" : "Add a Place")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { dismiss() }
            }
        }
        .onAppear(perform: populate)
        .task { await loadSuggestions() }
    }

    private func populate() {
        if let place {
            name = place.name
            category = place.category.isEmpty ? "other" : place.category
            categoryGroup = place.categoryGroup ?? ""
            address = place.address ?? ""
            phone = place.phone ?? ""
            website = place.website ?? ""
            openingHours = place.openingHours ?? ""
            description = place.description ?? ""
            photoUrlsText = (place.photoUrls ?? []).joined(separator: "\n")
            lat = place.lat
            lon = place.lon
            overtureId = place.overtureId
        } else if let coord = initialCoordinate {
            lat = coord.latitude
            lon = coord.longitude
        }
    }

    private func loadSuggestions() async {
        let targetLat = place?.lat ?? initialCoordinate?.latitude ?? lat
        let targetLon = place?.lon ?? initialCoordinate?.longitude ?? lon
        do {
            let found = try await client.suggestions(lat: targetLat, lon: targetLon)
            suggestions = found
            suggestionsStatus = found.isEmpty
                ? "No nearby Overture suggestions. Enter details manually."
                : "Pick a nearby Overture place to autofill fields."
        } catch {
            suggestionsStatus = "Suggestions unavailable. You can still enter a place."
        }
    }

    private func applySuggestion(_ p: Place) {
        name = p.name
        category = p.category.isEmpty ? "other" : p.category
        categoryGroup = p.categoryGroup ?? ""
        address = p.address ?? ""
        phone = p.phone ?? ""
        website = p.website ?? ""
        openingHours = p.openingHours ?? ""
        if description.isEmpty { description = p.description ?? "" }
        lat = p.lat
        lon = p.lon
        overtureId = p.id
    }

    private func save() {
        let photoUrls = photoUrlsText
            .split(whereSeparator: \.isNewline)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
            .prefix(6)

        let payload = NewPlace(
            name: name.trimmingCharacters(in: .whitespacesAndNewlines),
            category: category,
            lat: lat,
            lon: lon,
            categoryGroup: categoryGroup.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : categoryGroup.trimmingCharacters(in: .whitespacesAndNewlines),
            address: address.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : address.trimmingCharacters(in: .whitespacesAndNewlines),
            phone: phone.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : phone.trimmingCharacters(in: .whitespacesAndNewlines),
            website: website.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : website.trimmingCharacters(in: .whitespacesAndNewlines),
            openingHours: openingHours.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : openingHours.trimmingCharacters(in: .whitespacesAndNewlines),
            description: description.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : description.trimmingCharacters(in: .whitespacesAndNewlines),
            photoUrls: photoUrls.isEmpty ? nil : Array(photoUrls),
            overtureId: overtureId
        )

        isSaving = true
        errorMessage = nil

        Task {
            do {
                let saved = try await client.createPlace(payload)
                onSaved?(saved)
                dismiss()
            } catch {
                errorMessage = (error as? ApiError)?.errorDescription ?? error.localizedDescription
                isSaving = false
            }
        }
    }
}

// MARK: - Full-Screen Photo Lightbox & Share Sheet & Attributions

struct PhotoLightboxView: View {
    let urlString: String
    let onDismiss: () -> Void

    var body: some View {
        ZStack(alignment: .topTrailing) {
            Color.black.opacity(0.94).ignoresSafeArea()
                .onTapGesture { onDismiss() }

            if let url = URL(string: urlString) {
                AsyncImage(url: url) { phase in
                    switch phase {
                    case .success(let img):
                        img.resizable().scaledToFit().padding(16)
                    case .failure:
                        Image(systemName: "photo").foregroundColor(.white.opacity(0.6))
                    case .empty:
                        ProgressView().tint(.white)
                    @unknown default:
                        EmptyView()
                    }
                }
            }

            Button(action: onDismiss) {
                Image(systemName: "xmark")
                    .font(.system(size: 16, weight: .bold))
                    .foregroundColor(.white)
                    .frame(width: 36, height: 36)
                    .background(Color.white.opacity(0.18))
                    .clipShape(Circle())
            }
            .padding(20)
        }
    }
}

struct ActivitySheet: UIViewControllerRepresentable {
    let items: [Any]

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }

    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}
}

struct AttributionsView: View {
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 10) {
                    attribCard("datom.maps", "Global decentralized map datoms & community contributions (datom.world/d5).")
                    attribCard("OpenStreetMap", "© OpenStreetMap contributors (ODbL). Default, Humanitarian (HOT), and Cycle tile layers.")
                    attribCard("Overture Maps", "Open place & map datasets by the Overture Maps Foundation.")
                    attribCard("Public Tiles, Routing & Geocoding", "Esri World Imagery (Satellite), OpenTopoMap (Terrain), OSRM turn-by-turn routing, and Nominatim geocoding.")
                    attribCard("Unsplash", "Editorial city photography in Curated mode.")
                }
                .padding(16)
            }
            .background(Theme.bg)
            .navigationTitle("Data & Map Attributions")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
    }

    private func attribCard(_ title: String, _ detail: String) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title)
                .font(.system(size: 13.5, weight: .bold))
                .foregroundColor(Theme.ink)
            Text(detail)
                .font(.system(size: 12.5))
                .foregroundColor(Theme.muted)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(12)
        .background(Theme.panel)
        .overlay(
            RoundedRectangle(cornerRadius: 9, style: .continuous)
                .stroke(Theme.line, lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
    }
}
