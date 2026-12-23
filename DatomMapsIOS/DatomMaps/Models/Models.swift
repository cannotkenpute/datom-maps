import Foundation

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

    enum CodingKeys: String, CodingKey {
        case id
        case name
        case lat
        case lon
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
    }
}

// MARK: - City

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
}

extension CityDatoms {
    /// Fold `[entity, attribute, value]` datoms by entity into `City` values.
    static func fromDatoms(_ datoms: [[String?]], count: Int) -> [City] {
        var accumulator: [String: [String: String]] = [:]

        for datom in datoms {
            guard datom.count >= 3, let entity = datom[0], let attribute = datom[1] else {
                continue
            }
            let value = datom[2] ?? ""
            let entityIndex = accumulator[entity] ?? [:]
            var entry = entityIndex
            entry[attribute] = value
            accumulator[entity] = entry
        }

        return accumulator.compactMap { entity, attributes in
            guard let city = city(from: attributes, entity: entity) else {
                return nil
            }
            return city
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

        // Guard against datoms from unrelated entities (e.g. metadata attributes).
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

    /// Parse a JSON-encoded string array (e.g. `["u1","u2"]`) stored as a datom value.
    private static func parseStringArray(_ value: String) -> [String]? {
        guard let data = value.data(using: .utf8) else { return nil }
        return try? JSONDecoder().decode([String].self, from: data)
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
