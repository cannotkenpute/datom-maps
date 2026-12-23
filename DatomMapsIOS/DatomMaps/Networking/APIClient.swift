import Foundation
import CoreLocation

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

/// `final class` networking layer. All requests use `URLSession` `async/await`
/// and decode into the shared `Models` types (`Place`, `City`, `CityDatoms`, `Account`).
final class APIClient: ObservableObject {
    static let shared = APIClient()

    static let atlsAssetId: Int64 = 3_804_567_837
    static let treasuryAddress = "57NTVFQXZ6TQCVK4QR6EGXLRXKUZEOYQRBCTYIOW2CPX6UV64YARV33734"

    @Published var baseURL: URL
    let session: URLSession
    let decoder: JSONDecoder

    init(
        baseURL: URL = URL(string: "https://map.datom.world")!,
        session: URLSession = .shared
    ) {
        self.baseURL = baseURL
        self.session = session
        self.decoder = JSONDecoder()
    }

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

    /// `GET /api/places` -> full catalog of places.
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
        guard let url = components.url else { throw ApiError.invalidURL }
        let data = try await getData(url: url)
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
        guard let url = components.url else { throw ApiError.invalidURL }
        let data = try await getData(url: url)
        return try decoder.decode(PlacesEnvelope.self, from: data).places
    }

    /// `GET /api/cities` -> `CityDatoms` (datom.world/d5 document) + folded `[City]`.
    func citiesDocument() async throws -> (document: CityDatoms, cities: [City]) {
        let datoms: CityDatoms = try await get(path: "/api/cities")
        let folded = CityDatoms.fromDatoms(datoms.datoms, count: datoms.count)
        return (datoms, folded)
    }

    /// `GET /api/cities` -> folded `[City]`.
    func cities() async throws -> [City] {
        try await citiesDocument().cities
    }

    /// `GET /api/datoms/query?bbox=south,west,north,east&limit=N` or `?id=<id>&limit=1`
    /// -> `{"places":[...]}`.
    func queryDatoms(bbox: String?, limit: Int, id: String? = nil, query: String? = nil) async throws -> [Place] {
        var components = URLComponents(url: baseURL.appendingPathComponent("api/datoms/query"), resolvingAgainstBaseURL: false)!
        var items: [URLQueryItem] = [URLQueryItem(name: "limit", value: String(limit))]
        if let bbox = bbox, !bbox.isEmpty {
            items.append(URLQueryItem(name: "bbox", value: bbox))
        }
        if let id = id, !id.isEmpty {
            items.append(URLQueryItem(name: "id", value: id))
        }
        if let query = query, !query.isEmpty {
            items.append(URLQueryItem(name: "q", value: query))
        }
        components.queryItems = items
        guard let url = components.url else { throw ApiError.invalidURL }
        let data = try await getData(url: url)
        if let direct = try? decoder.decode([Place].self, from: data) {
            return direct
        }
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

    // MARK: OpenStreetMap Routing & Geocoding (OSRM + Nominatim)

    /// In-app OSRM directions matching the Web app's `openDirections()`.
    func fetchRoute(
        from origin: CLLocationCoordinate2D,
        to destination: CLLocationCoordinate2D,
        destinationName: String,
        mode: RouteMode
    ) async throws -> ActiveRoute {
        let path = String(
            format: "https://router.project-osrm.org/route/v1/%@/%.6f,%.6f;%.6f,%.6f?overview=full&geometries=geojson&steps=true",
            mode.osrmProfile,
            origin.longitude, origin.latitude,
            destination.longitude, destination.latitude
        )
        guard let url = URL(string: path) else { throw ApiError.invalidURL }
        var req = URLRequest(url: url)
        req.setValue("DatomMaps/1.0 (iOS; OpenStreetMap)", forHTTPHeaderField: "User-Agent")
        let (data, response) = try await session.data(for: req)
        try validate(response: response, data: data)
        let decoded = try decoder.decode(OSRMResponse.self, from: data)
        guard let first = decoded.routes.first else {
            throw ApiError.server(message: "No route found between these points.")
        }
        let coords = first.geometry.coordinates.compactMap { pair -> CLLocationCoordinate2D? in
            guard pair.count >= 2 else { return nil }
            return CLLocationCoordinate2D(latitude: pair[1], longitude: pair[0])
        }
        let steps: [RouteStep] = (first.legs.first?.steps ?? []).prefix(20).map { step in
            let parts = [
                step.maneuver?.type,
                step.maneuver?.modifier,
                (step.name?.isEmpty == false) ? "onto \(step.name!)" : nil
            ].compactMap { $0 }.filter { !$0.isEmpty }
            let text = parts.isEmpty ? "Continue" : parts.joined(separator: " ")
            return RouteStep(instruction: text.prefix(1).uppercased() + text.dropFirst(), distanceMeters: step.distance ?? 0)
        }
        return ActiveRoute(
            destinationName: destinationName,
            destination: destination,
            mode: mode,
            durationSeconds: first.duration,
            distanceMeters: first.distance,
            coordinates: coords,
            steps: steps
        )
    }

    /// Viewbox-bounded Nominatim area search matching Web's `geocodeGlobal()`.
    func searchNominatim(query: String, south: Double, west: Double, north: Double, east: Double) async throws -> [NominatimPlace] {
        var comps = URLComponents(string: "https://nominatim.openstreetmap.org/search")!
        let vb = String(format: "%.4f,%.4f,%.4f,%.4f", west, north, east, south)
        comps.queryItems = [
            URLQueryItem(name: "format", value: "json"),
            URLQueryItem(name: "limit", value: "5"),
            URLQueryItem(name: "bounded", value: "1"),
            URLQueryItem(name: "viewbox", value: vb),
            URLQueryItem(name: "q", value: query)
        ]
        guard let url = comps.url else { throw ApiError.invalidURL }
        var req = URLRequest(url: url)
        req.setValue("DatomMaps/1.0 (iOS; OpenStreetMap)", forHTTPHeaderField: "User-Agent")
        let (data, response) = try await session.data(for: req)
        try validate(response: response, data: data)
        return try decoder.decode([NominatimPlace].self, from: data)
    }

    /// Nominatim reverse geocoding for dropped pins matching Web's `showDroppedPin()`.
    func reverseGeocode(lat: Double, lon: Double) async throws -> NominatimPlace {
        var comps = URLComponents(string: "https://nominatim.openstreetmap.org/reverse")!
        comps.queryItems = [
            URLQueryItem(name: "format", value: "json"),
            URLQueryItem(name: "lat", value: String(format: "%.6f", lat)),
            URLQueryItem(name: "lon", value: String(format: "%.6f", lon))
        ]
        guard let url = comps.url else { throw ApiError.invalidURL }
        var req = URLRequest(url: url)
        req.setValue("DatomMaps/1.0 (iOS; OpenStreetMap)", forHTTPHeaderField: "User-Agent")
        let (data, response) = try await session.data(for: req)
        try validate(response: response, data: data)
        return try decoder.decode(NominatimPlace.self, from: data)
    }

    /// Fetch live Algorand Mainnet ALGO & ATLS (ASA 3804567837) balances.
    func fetchAlgoBalances(address: String) async throws -> Balances {
        guard let encoded = address.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed),
              let url = URL(string: "https://mainnet-api.algonode.cloud/v2/accounts/\(encoded)") else {
            throw ApiError.invalidURL
        }
        let (data, response) = try await session.data(from: url)
        try validate(response: response, data: data)
        let acct = try decoder.decode(AlgoNodeAccount.self, from: data)
        let algo = Decimal(acct.amount ?? 0) / Decimal(1_000_000)
        let atlsAmount = acct.assets?.first(where: { $0.assetId == Self.atlsAssetId })?.amount ?? 0
        return Balances(atls: Decimal(atlsAmount), algo: algo)
    }

    // MARK: Account (Pera / Algorand)

    /// `GET /api/account/nonce?address=<addr>` -> `{"nonce":...,"message":...,"expires_in":...}`.
    func getNonce(address: String) async throws -> NonceResponse {
        var components = URLComponents(url: baseURL.appendingPathComponent("api/account/nonce"), resolvingAgainstBaseURL: false)!
        components.queryItems = [URLQueryItem(name: "address", value: address)]
        guard let url = components.url else { throw ApiError.invalidURL }
        let data = try await getData(url: url)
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
        if let wrapped = try? decoder.decode(CreateKeyEnvelope.self, from: data) {
            return wrapped.key
        }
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

    /// `POST /api/account/delete` `{"confirm":"delete"}` -> `{"ok":true,"deleted":true}`.
    func deleteAccount(token: String) async throws -> DeleteAccountResponse {
        var request = try makeRequest(path: "/api/account/delete", token: token)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(["confirm": "delete"])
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
        var request = try makeRequest(path: path, token: token)
        request.httpMethod = "GET"
        let (data, response) = try await session.data(for: request)
        try validate(response: response, data: data)
        return try decoder.decode(T.self, from: data)
    }

    private func getData(url: URL, token: String? = nil) async throws -> Data {
        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        if let token = token {
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        }
        let (data, response) = try await session.data(for: request)
        try validate(response: response, data: data)
        return data
    }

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

private struct CreateKeyEnvelope: Codable {
    let ok: Bool?
    let key: APIKey
}

private struct OSRMResponse: Decodable {
    let routes: [OSRMRoute]
}

private struct OSRMRoute: Decodable {
    let duration: Double
    let distance: Double
    let geometry: OSRMGeometry
    let legs: [OSRMLeg]
}

private struct OSRMGeometry: Decodable {
    let coordinates: [[Double]]
}

private struct OSRMLeg: Decodable {
    let steps: [OSRMStepDTO]
}

private struct OSRMStepDTO: Decodable {
    let name: String?
    let distance: Double?
    let maneuver: OSRMManeuver?
}

private struct OSRMManeuver: Decodable {
    let type: String?
    let modifier: String?
}

private struct AlgoNodeAccount: Decodable {
    let amount: Int64?
    let assets: [AlgoNodeAsset]?
}

private struct AlgoNodeAsset: Decodable {
    let assetId: Int64
    let amount: Int64

    enum CodingKeys: String, CodingKey {
        case assetId = "asset-id"
        case amount
    }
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
    let deleted: Bool?

    enum CodingKeys: String, CodingKey {
        case ok
        case deleted
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        ok = try c.decode(Bool.self, forKey: .ok)
        if let b = try? c.decodeIfPresent(Bool.self, forKey: .deleted) {
            deleted = b
        } else if let s = try? c.decodeIfPresent(String.self, forKey: .deleted) {
            deleted = !s.isEmpty
        } else {
            deleted = nil
        }
    }
}
