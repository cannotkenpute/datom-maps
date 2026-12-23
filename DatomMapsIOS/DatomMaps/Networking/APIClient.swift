import Foundation

// MARK: - NewPlace
// Payload for POST /api/places. All fields optional except name/category/lat/lon.
// Encodes to the backend's snake_case wire shape.
struct NewPlace: Codable {
    let name: String
    let category: String
    let lat: Double
    let lon: Double
    let categoryGroup: String?
    let address: String?
    let phone: String?
    let website: String?
    let openingHours: String?
    let description: String?
    let photoUrls: [String]?
    let overtureId: String?

    init(
        name: String,
        category: String,
        lat: Double,
        lon: Double,
        categoryGroup: String? = nil,
        address: String? = nil,
        phone: String? = nil,
        website: String? = nil,
        openingHours: String? = nil,
        description: String? = nil,
        photoUrls: [String]? = nil,
        overtureId: String? = nil
    ) {
        self.name = name
        self.category = category
        self.lat = lat
        self.lon = lon
        self.categoryGroup = categoryGroup
        self.address = address
        self.phone = phone
        self.website = website
        self.openingHours = openingHours
        self.description = description
        self.photoUrls = photoUrls
        self.overtureId = overtureId
    }

    enum CodingKeys: String, CodingKey {
        case name
        case category
        case lat
        case lon
        case categoryGroup = "category_group"
        case address
        case phone
        case website
        case openingHours = "opening_hours"
        case description
        case photoUrls = "photo_urls"
        case overtureId = "overture_id"
    }
}

// MARK: - APIClient

/// `final class` networking layer. All requests are `URLSession` `async/await`
/// and decode into the shared `Models` types (`Place`, `City`, `CityDatoms`, `Account`).
/// Errors are surfaced as `ApiError`.
///
/// Conforms to `ObservableObject` + `AccountAPIClient` so it can be injected via
/// `@EnvironmentObject` (as the view agents expect) and consumed by `AuthStore`.
final class APIClient: ObservableObject {
    static let shared = APIClient()

    @Published var baseURL: URL
    let session: URLSession
    let decoder: JSONDecoder

    /// - Parameters:
    ///   - baseURL: Server root; production default `https://map.datom.world`.
    ///   - session: Injectable for testing; defaults to `.shared`.
    init(
        baseURL: URL = URL(string: "https://map.datom.world")!,
        session: URLSession = .shared
    ) {
        self.baseURL = baseURL
        self.session = session
        self.decoder = JSONDecoder()
    }

    /// Preview instance for SwiftUI previews.
    static var preview: APIClient { APIClient() }

    // MARK: Health

    /// `GET /health` -> `"ok"`.
    func health() async throws -> String {
        var request = try makeRequest(path: "/health")
        request.httpMethod = "GET"
        let (data, response) = try await session.data(for: request)
        try validate(response: response, data: data)
        return String(data: data, encoding: .utf8) ?? ""
    }

    // MARK: Places

    /// `GET /api/places` -> full catalog of places (not paginated).
    func places() async throws -> [Place] {
        try await get(path: "/api/places")
    }

    /// `GET /api/places/suggestions?lat=&lon=` -> `{"places":[...]}`.
    func suggestions(lat: Double, lon: Double) async throws -> [Place] {
        var components = URLComponents(url: baseURL.appendingPathComponent("api/places/suggestions"), resolvingAgainstBaseURL: false)!
        components.queryItems = [
            URLQueryItem(name: "lat", value: String(lat)),
            URLQueryItem(name: "lon", value: String(lon))
        ]
        let data = try await getData(url: components.url!)
        return try decoder.decode(PlacesEnvelope.self, from: data).places
    }

    /// `GET /api/places/community?south=&west=&north=&east=` -> `{"places":[...]}`.
    func community(south: Double, west: Double, north: Double, east: Double) async throws -> [Place] {
        var components = URLComponents(url: baseURL.appendingPathComponent("api/places/community"), resolvingAgainstBaseURL: false)!
        components.queryItems = [
            URLQueryItem(name: "south", value: String(south)),
            URLQueryItem(name: "west", value: String(west)),
            URLQueryItem(name: "north", value: String(north)),
            URLQueryItem(name: "east", value: String(east))
        ]
        let data = try await getData(url: components.url!)
        return try decoder.decode(PlacesEnvelope.self, from: data).places
    }

    /// `GET /api/cities` -> `CityDatoms`, folded into `[City]`.
    func cities() async throws -> [City] {
        let datoms: CityDatoms = try await get(path: "/api/cities")
        return CityDatoms.fromDatoms(datoms.datoms, count: datoms.count)
    }

    /// `GET /api/datoms/query?bbox=south,west,north,east&limit=N` or `?id=<id>&limit=1`
    /// -> `{"places":[...]}`.
    func queryDatoms(bbox: String?, limit: Int, id: String?) async throws -> [Place] {
        var components = URLComponents(url: baseURL.appendingPathComponent("api/datoms/query"), resolvingAgainstBaseURL: false)!
        var items: [URLQueryItem] = [URLQueryItem(name: "limit", value: String(limit))]
        if let bbox = bbox, !bbox.isEmpty {
            items.append(URLQueryItem(name: "bbox", value: bbox))
        }
        if let id = id, !id.isEmpty {
            items.append(URLQueryItem(name: "id", value: id))
        }
        components.queryItems = items
        let data = try await getData(url: components.url!)
        return try decoder.decode(PlacesEnvelope.self, from: data).places
    }

    /// `POST /api/places` -> `201 {"place":{...}}`. Anonymous allowed.
    func createPlace(_ newPlace: NewPlace) async throws -> Place {
        var request = try makeRequest(path: "/api/places")
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(newPlace)
        let (data, response) = try await session.data(for: request)
        try validate(response: response, data: data)
        return try decoder.decode(PlaceEnvelope.self, from: data).place
    }

    // MARK: Account (Pera / Algorand)

    /// `GET /api/account/nonce?address=<addr>` -> `{"nonce":...,"message":...,"expires_in":...}`.
    func getNonce(address: String) async throws -> NonceResponse {
        var components = URLComponents(url: baseURL.appendingPathComponent("api/account/nonce"), resolvingAgainstBaseURL: false)!
        components.queryItems = [URLQueryItem(name: "address", value: address)]
        let data = try await getData(url: components.url!)
        return try decoder.decode(NonceResponse.self, from: data)
    }

    /// `POST /api/account/verify` -> `{"ok":true,"token":...,"address":...}`.
    func verify(address: String, signature: String, nonce: String) async throws -> VerifyResponse {
        var request = try makeRequest(path: "/api/account/verify")
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        let body = VerifyRequest(address: address, signature: signature, nonce: nonce)
        request.httpBody = try JSONEncoder().encode(body)
        let (data, response) = try await session.data(for: request)
        try validate(response: response, data: data)
        return try decoder.decode(VerifyResponse.self, from: data)
    }

    /// `GET /api/account/me` (Authorization: Bearer) -> the `Account` record.
    func me(token: String) async throws -> Account {
        let resp: AccountEnvelope = try await get(path: "/api/account/me", token: token)
        return resp.account
    }

    /// `POST /api/account/keys` `{name}` -> the minted key (secret shown once).
    func createKey(name: String, token: String) async throws -> APIKey {
        var request = try makeRequest(path: "/api/account/keys", token: token)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(CreateKeyRequest(name: name))
        let (data, response) = try await session.data(for: request)
        try validate(response: response, data: data)
        return try decoder.decode(APIKey.self, from: data)
    }

    /// `GET /api/account/keys` -> `[APIKey]` (metadata only).
    func listKeys(token: String) async throws -> [APIKey] {
        let resp: KeysEnvelope = try await get(path: "/api/account/keys", token: token)
        return resp.keys
    }

    /// `DELETE /api/account/keys/:id` -> `{"ok":true,"revoked":...}`.
    func revokeKey(id: String, token: String) async throws -> RevokeKeyResponse {
        var request = try makeRequest(path: "/api/account/keys/\(id)", token: token)
        request.httpMethod = "DELETE"
        let (data, response) = try await session.data(for: request)
        try validate(response: response, data: data)
        return try decoder.decode(RevokeKeyResponse.self, from: data)
    }

    /// `POST /api/account/delete` -> `{"ok":true,"deleted":...}`.
    func deleteAccount(token: String) async throws -> DeleteAccountResponse {
        var request = try makeRequest(path: "/api/account/delete", token: token)
        request.httpMethod = "POST"
        let (data, response) = try await session.data(for: request)
        try validate(response: response, data: data)
        return try decoder.decode(DeleteAccountResponse.self, from: data)
    }

    // MARK: - Private helpers

    private func makeRequest(path: String, token: String? = nil) throws -> URLRequest {
        guard let url = URL(string: path, relativeTo: baseURL) else {
            throw ApiError.invalidURL
        }
        var request = URLRequest(url: url)
        if let token = token {
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        }
        return request
    }

    private func get<T: Decodable>(path: String, token: String? = nil) async throws -> T {
        let data = try await getData(url: try makeRequest(path: path, token: token).url!)
        return try decoder.decode(T.self, from: data)
    }

    private func getData(url: URL) async throws -> Data {
        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        let (data, response) = try await session.data(for: request)
        try validate(response: response, data: data)
        return data
    }

    /// Validates the HTTP status and folds error bodies into `ApiError`.
    private func validate(response: URLResponse, data: Data) throws {
        guard let http = response as? HTTPURLResponse else {
            throw ApiError.invalidResponse
        }
        switch http.statusCode {
        case 200..<300:
            return
        case 401, 403:
            throw ApiError.unauthorized
        default:
            throw decodeError(from: data, statusCode: http.statusCode)
        }
    }

    private func decodeError(from data: Data, statusCode: Int) -> ApiError {
        struct ErrorEnvelope: Decodable {
            let error: String?
        }
        if let envelope = try? decoder.decode(ErrorEnvelope.self, from: data),
           let message = envelope.error, !message.isEmpty {
            return .server(message: message)
        }
        return .httpStatus(statusCode)
    }
}

// MARK: - Response envelopes

private struct PlacesEnvelope: Codable {
    let places: [Place]
}

private struct PlaceEnvelope: Codable {
    let place: Place
}

// MARK: - Account request/response DTOs

private struct VerifyRequest: Codable {
    let address: String
    let signature: String
    let nonce: String
}

/// `GET /api/account/nonce?address=` response.
struct NonceResponse: Codable {
    let nonce: String
    let message: String
    let expiresIn: Int

    enum CodingKeys: String, CodingKey {
        case nonce
        case message
        case expiresIn = "expires_in"
    }
}

/// `POST /api/account/verify` response.
struct VerifyResponse: Codable {
    let ok: Bool
    let token: String
    let address: String?
}

/// Envelope for `GET /api/account/me` (`{"account": {...}}`).
private struct AccountEnvelope: Codable {
    let account: Account
}

/// One API key's metadata (plus the one-time `secret` on create).
/// Decodes both the `POST /api/account/keys` create response and the
/// `GET /api/account/keys` metadata list.
struct APIKey: Codable, Identifiable, Hashable {
    let id: String
    let name: String?
    let prefix: String?
    let createdAt: Double?
    let lastUsedAt: Double?
    let secret: String?

    enum CodingKeys: String, CodingKey {
        case id
        case name
        case prefix
        case createdAt = "created_at"
        case lastUsedAt = "last_used_at"
        case secret
    }
}

private struct CreateKeyRequest: Codable {
    let name: String
}

/// Envelope for `GET /api/account/keys` (`{"keys": [...]}`).
private struct KeysEnvelope: Codable {
    let keys: [APIKey]
}

struct RevokeKeyResponse: Codable {
    let ok: Bool
    let revoked: String?
}

struct DeleteAccountResponse: Codable {
    let ok: Bool
    let deleted: String?
}
