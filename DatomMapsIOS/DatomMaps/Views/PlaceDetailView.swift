import SwiftUI
import UIKit

/// Rich detail view for a single place: photo gallery, description, contact
/// links, opening hours, directions, and an add/edit form that persists via
/// `APIClient.createPlace`.
struct PlaceDetailView: View {
    let place: Place

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                header
                photoGallery
                descriptionSection
                detailsSection
                footer
                directionsButton
            }
            .padding(.vertical)
        }
        .navigationTitle(place.name)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                NavigationLink("Edit") {
                    PlaceFormView(place: place)
                }
            }
        }
    }

    // MARK: - Sections

    private var header: some View {
        VStack(alignment: .leading, spacing: 6) {
            if let group = place.categoryGroup, !group.isEmpty {
                Text(group)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
            }
            StatusBadge(status: place.status)
        }
        .padding(.horizontal)
    }

    @ViewBuilder
    private var photoGallery: some View {
        if let urls = place.photoUrls, !urls.isEmpty {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 12) {
                    ForEach(urls, id: \.self) { urlString in
                        if let url = URL(string: urlString) {
                            AsyncImage(url: url) { phase in
                                switch phase {
                                case .success(let image):
                                    image
                                        .resizable()
                                        .scaledToFill()
                                case .failure:
                                    placeholder
                                case .empty:
                                    ProgressView()
                                @unknown default:
                                    placeholder
                                }
                            }
                            .frame(width: 240, height: 160)
                            .clipShape(RoundedRectangle(cornerRadius: 12))
                        }
                    }
                }
                .padding(.horizontal)
            }
        }
    }

    private var placeholder: some View {
        ZStack {
            Rectangle().fill(Color(.secondarySystemBackground))
            Image(systemName: "photo")
                .foregroundStyle(.secondary)
        }
    }

    @ViewBuilder
    private var descriptionSection: some View {
        if let description = place.description, !description.isEmpty {
            VStack(alignment: .leading, spacing: 8) {
                Text("About")
                    .font(.headline)
                Text(description)
                    .font(.body)
                    .foregroundStyle(.primary)
            }
            .padding(.horizontal)
        }
    }

    private var detailsSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            if let address = place.address, !address.isEmpty {
                Label(address, systemImage: "mappin.and.ellipse")
            }
            if let phone = place.phone, !phone.isEmpty, let url = URL(string: "tel:\(phone.replacingOccurrences(of: " ", with: ""))") {
                Link(destination: url) {
                    Label(phone, systemImage: "phone")
                }
            }
            if let website = place.website, !website.isEmpty, let url = URL(string: website), url.scheme != nil {
                Link(destination: url) {
                    Label(website, systemImage: "globe")
                }
            }
            if let hours = place.openingHours, !hours.isEmpty {
                Label(hours, systemImage: "clock")
            }
        }
        .font(.body)
        .labelStyle(.titleAndIcon)
        .padding(.horizontal)
    }

    private var footer: some View {
        VStack(alignment: .leading, spacing: 4) {
            if let source = place.source, !source.isEmpty {
                Text("Source: \(source)")
            }
            Text("ID: \(place.id)")
        }
        .font(.caption)
        .foregroundStyle(.secondary)
        .padding(.horizontal)
    }

    private var directionsButton: some View {
        Button {
            openDirections()
        } label: {
            Label("Directions", systemImage: "arrow.triangle.turn.up.right.diamond.fill")
                .frame(maxWidth: .infinity)
        }
        .buttonStyle(.borderedProminent)
        .padding(.horizontal)
    }

    // MARK: - Directions

    private func openDirections() {
        let urlString = "http://maps.apple.com/?daddr=\(place.lat),\(place.lon)"
        guard let url = URL(string: urlString) else { return }
        UIApplication.shared.open(url)
    }
}

// MARK: - Add/Edit form

struct PlaceFormView: View {
    /// Place being edited; nil means "add new".
    let place: Place?

    @EnvironmentObject private var client: APIClient

    // Draft state.
    @State private var name: String = ""
    @State private var category: String = "restaurant"
    @State private var categoryGroup: String = ""
    @State private var address: String = ""
    @State private var phone: String = ""
    @State private var website: String = ""
    @State private var openingHours: String = ""
    @State private var description: String = ""
    @State private var photoUrlsText: String = ""
    @State private var lat: Double = 0
    @State private var lon: Double = 0

    @State private var isSaving = false
    @State private var errorMessage: String?
    @State private var didSave = false

    @Environment(\.dismiss) private var dismiss

    private let categoryOptions = [
        "restaurant", "cafe", "bar", "pub",
        "hotel", "attraction", "museum", "park",
        "shopping", "grocery", "pharmacy", "hospital",
        "diagnostics_imaging_or_lab_service", "dentist", "clinic",
        "school", "library", "place_of_worship",
        "transportation", "other"
    ]

    private var isEditing: Bool { place != nil }

    var body: some View {
        Form {
            Section("Basic Info") {
                TextField("Name", text: $name)
                Picker("Category", selection: $category) {
                    ForEach(categoryOptions, id: \.self) { Text($0) }
                    if !categoryOptions.contains(category) {
                        Text(category).tag(category)
                    }
                }
                TextField("Category Group", text: $categoryGroup)
            }

            Section("Location") {
                TextField("Address", text: $address)
                HStack {
                    Text("Latitude")
                    Spacer()
                    TextField("lat", value: $lat, format: .number)
                        .keyboardType(.decimalPad)
                        .multilineTextAlignment(.trailing)
                }
                HStack {
                    Text("Longitude")
                    Spacer()
                    TextField("lon", value: $lon, format: .number)
                        .keyboardType(.decimalPad)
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
                    .frame(minHeight: 80)
                    .textInputAutocapitalization(.never)
                    .keyboardType(.URL)
            }

            if let errorMessage {
                Section {
                    Text(errorMessage)
                        .foregroundStyle(.red)
                }
            }

            Section {
                Button {
                    save()
                } label: {
                    if isSaving {
                        ProgressView()
                    } else {
                        Text(isEditing ? "Save Changes" : "Add Place")
                    }
                }
                .disabled(isSaving || name.trimmingCharacters(in: .whitespaces).isEmpty)
            }
        }
        .navigationTitle(isEditing ? "Edit Place" : "Add Place")
        .onAppear(perform: populate)
        .onChange(of: didSave) { saved in
            if saved { dismiss() }
        }
    }

    private func populate() {
        guard let place else { return }
        name = place.name
        category = place.category
        categoryGroup = place.categoryGroup ?? ""
        address = place.address ?? ""
        phone = place.phone ?? ""
        website = place.website ?? ""
        openingHours = place.openingHours ?? ""
        description = place.description ?? ""
        photoUrlsText = (place.photoUrls ?? []).joined(separator: "\n")
        lat = place.lat
        lon = place.lon
    }

    private func save() {
        let photoUrls = photoUrlsText
            .split(whereSeparator: \.isNewline)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }

        let payload = NewPlace(
            name: name.trimmingCharacters(in: .whitespacesAndNewlines),
            category: category,
            lat: lat,
            lon: lon,
            categoryGroup: categoryGroup.isEmpty ? nil : categoryGroup,
            address: address.isEmpty ? nil : address,
            phone: phone.isEmpty ? nil : phone,
            website: website.isEmpty ? nil : website,
            openingHours: openingHours.isEmpty ? nil : openingHours,
            description: description.isEmpty ? nil : description,
            photoUrls: photoUrls.isEmpty ? nil : photoUrls,
            overtureId: nil
        )

        isSaving = true
        errorMessage = nil

        Task {
            do {
                _ = try await client.createPlace(payload)
                didSave = true
            } catch {
                errorMessage = (error as? ApiError)?.errorDescription ?? error.localizedDescription
                isSaving = false
            }
        }
    }
}
