import Foundation
import CoreLocation

// MARK: - ServedBy (datom shard provenance)

struct ServedBy: Codable, Equatable {
    let nodeId: String?
    let label: String?
    let shard: Int?
    let n: Int?

    enum CodingKeys: String, CodingKey {
        case nodeId = "node_id"
        case label
        case shard
        case n
    }
}

// MARK: - Place

struct Place: Codable, Identifiable, Equatable {
    let id: String
    let name: String
    let lat: Double
    let lon: Double
    let category: String
    let categoryGroup: String?
    let address: String?
    let phone: String?
    let website: String?
    let openingHours: String?
    let status: String?
    let source: String?
    let photoUrls: [String]?
    let description: String?
    let overtureId: String?
    let servedBy: ServedBy?

    init(
        id: String,
        name: String,
        lat: Double,
        lon: Double,
        category: String,
        categoryGroup: String? = nil,
        address: String? = nil,
        phone: String? = nil,
        website: String? = nil,
        openingHours: String? = nil,
        status: String? = nil,
        source: String? = nil,
        photoUrls: [String]? = nil,
        description: String? = nil,
        overtureId: String? = nil,
        servedBy: ServedBy? = nil
    ) {
        self.id = id
        self.name = name
        self.lat = lat
        self.lon = lon
        self.category = category
        self.categoryGroup = categoryGroup
        self.address = address
        self.phone = phone
        self.website = website
        self.openingHours = openingHours
        self.status = status
        self.source = source
        self.photoUrls = photoUrls
        self.description = description
        self.overtureId = overtureId
        self.servedBy = servedBy
    }

    enum CodingKeys: String, CodingKey {
        case id
        case name
        case lat
        case lon
        case lng
        case category
        case categoryGroup = "category_group"
        case address
        case phone
        case website
        case openingHours = "opening_hours"
        case status
        case source
        case photoUrls = "photo_urls"
        case description
        case overtureId = "overture_id"
        case servedBy = "served_by"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        name = try c.decode(String.self, forKey: .name)
        lat = try c.decode(Double.self, forKey: .lat)
        if let v = try c.decodeIfPresent(Double.self, forKey: .lon) {
            lon = v
        } else if let v = try c.decodeIfPresent(Double.self, forKey: .lng) {
            lon = v
        } else {
            throw DecodingError.keyNotFound(
                CodingKeys.lon,
                DecodingError.Context(codingPath: c.codingPath, debugDescription: "Missing lon/lng")
            )
        }
        category = try c.decodeIfPresent(String.self, forKey: .category) ?? ""
        categoryGroup = try c.decodeIfPresent(String.self, forKey: .categoryGroup)
        address = try c.decodeIfPresent(String.self, forKey: .address)
        phone = try c.decodeIfPresent(String.self, forKey: .phone)
        website = try c.decodeIfPresent(String.self, forKey: .website)
        openingHours = try c.decodeIfPresent(String.self, forKey: .openingHours)
        status = try c.decodeIfPresent(String.self, forKey: .status)
        source = try c.decodeIfPresent(String.self, forKey: .source)
        photoUrls = try c.decodeIfPresent([String].self, forKey: .photoUrls)
        description = try c.decodeIfPresent(String.self, forKey: .description)
        overtureId = try c.decodeIfPresent(String.self, forKey: .overtureId)
        servedBy = try c.decodeIfPresent(ServedBy.self, forKey: .servedBy)
    }

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(id, forKey: .id)
        try c.encode(name, forKey: .name)
        try c.encode(lat, forKey: .lat)
        try c.encode(lon, forKey: .lon)
        try c.encode(category, forKey: .category)
        try c.encodeIfPresent(categoryGroup, forKey: .categoryGroup)
        try c.encodeIfPresent(address, forKey: .address)
        try c.encodeIfPresent(phone, forKey: .phone)
        try c.encodeIfPresent(website, forKey: .website)
        try c.encodeIfPresent(openingHours, forKey: .openingHours)
        try c.encodeIfPresent(status, forKey: .status)
        try c.encodeIfPresent(source, forKey: .source)
        try c.encodeIfPresent(photoUrls, forKey: .photoUrls)
        try c.encodeIfPresent(description, forKey: .description)
        try c.encodeIfPresent(overtureId, forKey: .overtureId)
        try c.encodeIfPresent(servedBy, forKey: .servedBy)
    }

    var coordinate: CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: lat, longitude: lon)
    }

    var displayCategory: String {
        let raw = (categoryGroup?.isEmpty == false ? categoryGroup : nil) ?? category
        let cleaned = raw.replacingOccurrences(of: "_", with: " ").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleaned.isEmpty else { return "Place" }
        return cleaned.prefix(1).uppercased() + cleaned.dropFirst()
    }

    var isCommunity: Bool {
        (source ?? "").lowercased().contains("community") || id.hasPrefix("place:community:")
    }

    func withProvenance(_ provenance: ServedBy?) -> Place {
        Place(
            id: id,
            name: name,
            lat: lat,
            lon: lon,
            category: category,
            categoryGroup: categoryGroup,
            address: address,
            phone: phone,
            website: website,
            openingHours: openingHours,
            status: status,
            source: source,
            photoUrls: photoUrls,
            description: description,
            overtureId: overtureId,
            servedBy: provenance ?? servedBy
        )
    }
}

// MARK: - City & d5 Datoms

struct City: Codable, Identifiable, Equatable {
    let id: String
    let name: String?
    let key: String?
    let country: String?
    let region: String?
    let lat: Double?
    let lng: Double?
    let blurb: String?
    let photoUrl: String?
    let photoCredit: String?
    let photoPage: String?
    let photos: [String]?

    enum CodingKeys: String, CodingKey {
        case id
        case name
        case key
        case country
        case region
        case lat
        case lng
        case blurb
        case photoUrl = "photo_url"
        case photoCredit = "photo_credit"
        case photoPage = "photo_page"
        case photos
    }

    var slug: String {
        if let key, !key.isEmpty { return key }
        return id.replacingOccurrences(of: "city:", with: "")
    }

    var allPhotos: [String] {
        if let photos, !photos.isEmpty { return photos }
        if let photoUrl, !photoUrl.isEmpty { return [photoUrl] }
        return []
    }

    var subtitle: String {
        [region, country].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: ", ")
    }

    var coordinate: CLLocationCoordinate2D? {
        guard let lat, let lng else { return nil }
        return CLLocationCoordinate2D(latitude: lat, longitude: lng)
    }
}

/// Heterogeneous JSON value helper used to decode canonical `datom.world/d5`
/// 5-tuples `[entity, attribute, value, tx, metadata]` where `value` may be a
/// String, Number, or `[String]` array and `tx`/`metadata` are non-strings.
private enum AnyDatomAtom: Decodable {
    case string(String)
    case int(Int64)
    case double(Double)
    case bool(Bool)
    case stringArray([String])
    case ignored

    init(from decoder: Decoder) throws {
        let c = try decoder.singleValueContainer()
        if c.decodeNil() {
            self = .ignored
        } else if let s = try? c.decode(String.self) {
            self = .string(s)
        } else if let b = try? c.decode(Bool.self) {
            self = .bool(b)
        } else if let i = try? c.decode(Int64.self) {
            self = .int(i)
        } else if let d = try? c.decode(Double.self) {
            self = .double(d)
        } else if let arr = try? c.decode([String].self) {
            self = .stringArray(arr)
        } else {
            // Skip metadata objects or other trailing d5 fields cleanly.
            self = .ignored
        }
    }

    var asString: String? {
        switch self {
        case .string(let s): return s
        case .int(let i): return String(i)
        case .double(let d): return String(d)
        case .bool(let b): return b ? "true" : "false"
        case .stringArray(let arr):
            if let data = try? JSONEncoder().encode(arr),
               let json = String(data: data, encoding: .utf8) {
                return json
            }
            return nil
        case .ignored: return nil
        }
    }
}

struct CityDatoms: Codable {
    let `protocol`: String
    let version: Int
    let entity: String
    let count: Int
    let datoms: [[String?]]
    let head: String?

    enum CodingKeys: String, CodingKey {
        case `protocol` = "protocol"
        case version
        case entity
        case count
        case datoms
        case head
    }

    init(
        protocol proto: String,
        version: Int,
        entity: String,
        count: Int,
        datoms: [[String?]],
        head: String?
    ) {
        self.protocol = proto
        self.version = version
        self.entity = entity
        self.count = count
        self.datoms = datoms
        self.head = head
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.protocol = try c.decodeIfPresent(String.self, forKey: .protocol) ?? "datom.world/d5"
        self.version = try c.decodeIfPresent(Int.self, forKey: .version) ?? 1
        self.entity = try c.decodeIfPresent(String.self, forKey: .entity) ?? "catalog:cities"
        self.count = try c.decodeIfPresent(Int.self, forKey: .count) ?? 0
        self.head = try c.decodeIfPresent(String.self, forKey: .head)

        if let rawRows = try? c.decode([[AnyDatomAtom]].self, forKey: .datoms) {
            self.datoms = rawRows.map { row in
                row.prefix(3).map { $0.asString }
            }
        } else {
            self.datoms = try c.decodeIfPresent([[String?]].self, forKey: .datoms) ?? []
        }
    }
}

extension CityDatoms {
    /// Fold `[entity, attribute, value]` datoms by entity into `City` values,
    /// preserving first-seen entity order.
    static func fromDatoms(_ datoms: [[String?]], count: Int) -> [City] {
        var order: [String] = []
        var accumulator: [String: [String: String]] = [:]

        for datom in datoms {
            guard datom.count >= 3, let entity = datom[0], let attribute = datom[1] else {
                continue
            }
            if accumulator[entity] == nil {
                order.append(entity)
            }
            let value = datom[2] ?? ""
            var entry = accumulator[entity] ?? [:]
            entry[attribute] = value
            accumulator[entity] = entry
        }

        return order.compactMap { entity in
            guard let attributes = accumulator[entity] else { return nil }
            return city(from: attributes, entity: entity)
        }
    }

    private static func city(from attributes: [String: String], entity: String) -> City? {
        let name = attributes["city/name"]
        let key = attributes["city/key"]
        let country = attributes["city/country"]
        let region = attributes["city/region"]
        let lat = attributes["city/lat"].flatMap(Double.init)
        let lng = attributes["city/lng"].flatMap(Double.init)
        let blurb = attributes["city/blurb"]
        let photoUrl = attributes["city/photo_url"]
        let photoCredit = attributes["city/photo_credit"]
        let photoPage = attributes["city/photo_page"]
        let photos = attributes["city/photos"]
            .flatMap(parseStringArray)

        guard name != nil || key != nil else {
            return nil
        }

        return City(
            id: entity,
            name: name,
            key: key,
            country: country,
            region: region,
            lat: lat,
            lng: lng,
            blurb: blurb,
            photoUrl: photoUrl,
            photoCredit: photoCredit,
            photoPage: photoPage,
            photos: photos
        )
    }

    private static func parseStringArray(_ value: String) -> [String]? {
        guard let data = value.data(using: .utf8) else { return nil }
        return try? JSONDecoder().decode([String].self, from: data)
    }
}

// MARK: - Map Layer & Routing Models

enum OSMMapLayer: String, CaseIterable, Identifiable {
    case standard
    case satellite
    case terrain
    case humanitarian
    case cycle

    var id: String { rawValue }

    var label: String {
        switch self {
        case .standard: return "Default"
        case .satellite: return "Satellite"
        case .terrain: return "Terrain"
        case .humanitarian: return "HOT"
        case .cycle: return "Cycle"
        }
    }

    var systemImage: String {
        switch self {
        case .standard: return "map"
        case .satellite: return "globe.americas"
        case .terrain: return "mountain.2"
        case .humanitarian: return "cross.square"
        case .cycle: return "bicycle"
        }
    }

    func tileURL(z: Int, x: Int, y: Int) -> URL? {
        let urlString: String
        switch self {
        case .standard:
            urlString = "https://tile.openstreetmap.org/\(z)/\(x)/\(y).png"
        case .satellite:
            urlString = "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/\(z)/\(y)/\(x)"
        case .terrain:
            urlString = "https://tile.opentopomap.org/\(z)/\(x)/\(y).png"
        case .humanitarian:
            urlString = "https://tile.openstreetmap.fr/hot/\(z)/\(x)/\(y).png"
        case .cycle:
            urlString = "https://tile.openstreetmap.fr/cycle/\(z)/\(x)/\(y).png"
        }
        return URL(string: urlString)
    }
}

enum RouteMode: String, CaseIterable, Identifiable {
    case driving
    case foot
    case cycling

    var id: String { rawValue }

    var label: String {
        switch self {
        case .driving: return "Drive"
        case .foot: return "Walk"
        case .cycling: return "Bike"
        }
    }

    var systemImage: String {
        switch self {
        case .driving: return "car.fill"
        case .foot: return "figure.walk"
        case .cycling: return "bicycle"
        }
    }

    var osrmProfile: String {
        switch self {
        case .driving: return "driving"
        case .foot: return "foot"
        case .cycling: return "bike"
        }
    }
}

struct RouteStep: Identifiable, Equatable {
    let id = UUID()
    let instruction: String
    let distanceMeters: Double
}

struct ActiveRoute: Equatable {
    let destinationName: String
    let destination: CLLocationCoordinate2D
    let mode: RouteMode
    let durationSeconds: Double
    let distanceMeters: Double
    let coordinates: [CLLocationCoordinate2D]
    let steps: [RouteStep]

    static func == (lhs: ActiveRoute, rhs: ActiveRoute) -> Bool {
        lhs.destinationName == rhs.destinationName &&
        lhs.mode == rhs.mode &&
        lhs.distanceMeters == rhs.distanceMeters &&
        lhs.durationSeconds == rhs.durationSeconds
    }
}

struct DroppedPin: Identifiable, Equatable {
    let id = UUID()
    let coordinate: CLLocationCoordinate2D
    var title: String
    var subtitle: String

    static func == (lhs: DroppedPin, rhs: DroppedPin) -> Bool {
        lhs.id == rhs.id && lhs.title == rhs.title && lhs.subtitle == rhs.subtitle
    }
}

struct NominatimPlace: Identifiable, Decodable {
    let placeId: Int?
    let displayName: String
    let lat: String
    let lon: String
    let name: String?

    var id: String { "\(placeId ?? 0)-\(lat)-\(lon)" }

    var coordinate: CLLocationCoordinate2D? {
        guard let la = Double(lat), let lo = Double(lon) else { return nil }
        return CLLocationCoordinate2D(latitude: la, longitude: lo)
    }

    var shortName: String {
        if let name, !name.isEmpty { return name }
        return displayName.split(separator: ",").first.map(String.init) ?? displayName
    }

    enum CodingKeys: String, CodingKey {
        case placeId = "place_id"
        case displayName = "display_name"
        case lat
        case lon
        case name
    }
}

// MARK: - Account

struct Account: Codable, Equatable {
    let address: String?
    let name: String?
    let avatar: String?
    let balances: Balances?

    enum CodingKeys: String, CodingKey {
        case address
        case name
        case avatar
        case balances
    }
}

struct Balances: Codable, Equatable {
    let atls: Decimal?
    let algo: Decimal?

    enum CodingKeys: String, CodingKey {
        case atls
        case algo
    }
}

// MARK: - ApiError

enum ApiError: Error, LocalizedError, Equatable {
    case invalidURL
    case invalidResponse
    case httpStatus(Int)
    case decodingFailed(String)
    case server(message: String)
    case network(underlying: String)
    case unauthorized

    var errorDescription: String? {
        switch self {
        case .invalidURL:
            return "The request URL is invalid."
        case .invalidResponse:
            return "The server returned an invalid response."
        case .httpStatus(let code):
            return "The server returned HTTP status \(code)."
        case .decodingFailed(let detail):
            return "Failed to decode the response: \(detail)"
        case .server(let message):
            return message
        case .network(let detail):
            return "A network error occurred: \(detail)"
        case .unauthorized:
            return "You are not authorized to perform this action."
        }
    }
}
