import XCTest
@testable import DatomMaps

/// A minimal, self-contained stand-in for the yet-to-land `NewPlace` request
/// model. It mirrors the `POST /api/places` body contract documented in
/// API_REFERENCE.md (`name, category, lat, lon` required; the rest optional)
/// and is used only so the encoding round-trip can be asserted without
/// coupling to a model that another agent is still writing.
///
/// When the real `NewPlace` lands in Models.swift, delete this struct and
/// point the `NewPlaceEncodingTests` at the production type instead.
private struct NewPlace: Codable, Equatable {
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

// MARK: - Place decoding

final class PlaceDecodingTests: XCTestCase {

    func testDecodesFullSnakeCaseSample() throws {
        // EMei 峨嵋 — a realistic Food & Drink place carrying every optional field.
        let json = """
        {
          "id": "place:overture:emei-915-arch-st",
          "name": "EMei",
          "lat": 39.95175,
          "lon": -75.15927,
          "category": "chinese_restaurant",
          "category_group": "Food & Drink",
          "address": "915 Arch St",
          "phone": "+1215-555-0188",
          "website": "https://www.emeiphiladelphia.com",
          "opening_hours": "Mo-Su 11:30-22:00",
          "status": "open",
          "source": "overture",
          "photo_urls": [
            "https://images.example.com/emei-1.jpg",
            "https://images.example.com/emei-2.jpg"
          ],
          "description": "Sichuan classics in the heart of Chinatown.",
          "overture_id": "place:overture:emei-915-arch-st"
        }
        """

        let place = try JSONDecoder().decode(Place.self, from: Data(json.utf8))

        XCTAssertEqual(place.id, "place:overture:emei-915-arch-st")
        XCTAssertEqual(place.name, "EMei")
        XCTAssertEqual(place.lat, 39.95175, accuracy: 0.00001)
        XCTAssertEqual(place.lon, -75.15927, accuracy: 0.00001)
        XCTAssertEqual(place.category, "chinese_restaurant")
        XCTAssertEqual(place.categoryGroup, "Food & Drink")
        XCTAssertEqual(place.address, "915 Arch St")
        XCTAssertEqual(place.phone, "+1215-555-0188")
        XCTAssertEqual(place.website, "https://www.emeiphiladelphia.com")
        XCTAssertEqual(place.openingHours, "Mo-Su 11:30-22:00")
        XCTAssertEqual(place.status, "open")
        XCTAssertEqual(place.source, "overture")
        XCTAssertEqual(place.photoUrls, [
            "https://images.example.com/emei-1.jpg",
            "https://images.example.com/emei-2.jpg",
        ])
        XCTAssertEqual(
            place.description,
            "Sichuan classics in the heart of Chinatown."
        )
        XCTAssertEqual(place.overtureId, "place:overture:emei-915-arch-st")
    }

    func testDecodesMinimalPlaceWithoutOptionals() throws {
        // Only the required fields; every optional key is omitted.
        let json = """
        {
          "id": "place:community:abc",
          "name": "Corner Store",
          "lat": 40.0,
          "lon": -75.0,
          "category": "convenience_store"
        }
        """

        let place = try JSONDecoder().decode(Place.self, from: Data(json.utf8))

        XCTAssertEqual(place.id, "place:community:abc")
        XCTAssertEqual(place.name, "Corner Store")
        XCTAssertEqual(place.category, "convenience_store")
        XCTAssertNil(place.categoryGroup)
        XCTAssertNil(place.address)
        XCTAssertNil(place.phone)
        XCTAssertNil(place.website)
        XCTAssertNil(place.openingHours)
        XCTAssertNil(place.status)
        XCTAssertNil(place.source)
        XCTAssertNil(place.photoUrls)
        XCTAssertNil(place.description)
        XCTAssertNil(place.overtureId)
    }

    func testDecodesNullOptionalsAsNil() throws {
        // The API emits `null` (not absent) for unknown optionals in places.json.
        let json = """
        {
          "id": "place:overture:568db185-20a0-49e0-aefb-8556a712c4a7",
          "name": "MG Engineering",
          "lat": 39.95374483,
          "lon": -75.16043327,
          "category": "building_or_construction_service",
          "category_group": "Professional & Business Services",
          "address": "1216 Arch St #3a",
          "status": null,
          "phone": null,
          "website": null,
          "opening_hours": null,
          "source": "overture",
          "photo_urls": null,
          "description": null,
          "overture_id": null
        }
        """

        let place = try JSONDecoder().decode(Place.self, from: Data(json.utf8))

        XCTAssertEqual(place.id, "place:overture:568db185-20a0-49e0-aefb-8556a712c4a7")
        XCTAssertEqual(place.categoryGroup, "Professional & Business Services")
        XCTAssertNil(place.status)
        XCTAssertNil(place.phone)
        XCTAssertNil(place.website)
        XCTAssertNil(place.openingHours)
        XCTAssertNil(place.photoUrls)
        XCTAssertNil(place.description)
        XCTAssertNil(place.overtureId)
    }

    func testDecodingFailsWithoutRequiredName() {
        let json = """
        {
          "id": "place:overture:x",
          "lat": 1.0,
          "lon": 2.0,
          "category": "restaurant"
        }
        """

        XCTAssertThrowsError(try JSONDecoder().decode(Place.self, from: Data(json.utf8)))
    }
}

// MARK: - City / CityDatoms folding

final class CityDatomTests: XCTestCase {

    private let datoms: [[String?]] = [
        ["city:emei", "city/name", "Chengdu"],
        ["city:emei", "city/key", "chengdu"],
        ["city:emei", "city/country", "China"],
        ["city:emei", "city/region", "Sichuan"],
        ["city:emei", "city/lat", "30.5728"],
        ["city:emei", "city/lng", "103.9368"],
        ["city:emei", "city/blurb", "Home of the giant pandas."],
        ["city:emei", "city/photo_url", "https://images.example.com/chengdu.jpg"],
        ["city:emei", "city/photo_credit", "Unsplash"],
        ["city:emei", "city/photo_page", "https://unsplash.com/photos/chengdu"],
        // photos is stored as a JSON-encoded string array in the datom value.
        ["city:emei", "city/photos", "[\"https://images.example.com/a.jpg\",\"https://images.example.com/b.jpg\"]"],
        // A second entity folded in the same pass.
        ["city:la", "city/name", "Los Angeles"],
        ["city:la", "city/country", "United States"],
        ["city:la", "city/region", "California"],
        ["city:la", "city/lat", "34.0522"],
        ["city:la", "city/lng", "-118.2437"],
    ]

    func testFoldsDatomsByEntity() {
        let cities = CityDatoms.fromDatoms(datoms, count: 2)

        XCTAssertEqual(cities.count, 2)
        XCTAssertEqual(Set(cities.map(\.id)), Set(["city:emei", "city:la"]))
    }

    func testFoldsFullCityFields() throws {
        let cities = CityDatoms.fromDatoms(datoms, count: 2)
        let chengdu = try XCTUnwrap(cities.first { $0.id == "city:emei" })

        XCTAssertEqual(chengdu.name, "Chengdu")
        XCTAssertEqual(chengdu.key, "chengdu")
        XCTAssertEqual(chengdu.country, "China")
        XCTAssertEqual(chengdu.region, "Sichuan")
        XCTAssertEqual(chengdu.lat, 30.5728, accuracy: 0.0001)
        XCTAssertEqual(chengdu.lng, 103.9368, accuracy: 0.0001)
        XCTAssertEqual(chengdu.blurb, "Home of the giant pandas.")
        XCTAssertEqual(chengdu.photoUrl, "https://images.example.com/chengdu.jpg")
        XCTAssertEqual(chengdu.photoCredit, "Unsplash")
        XCTAssertEqual(chengdu.photoPage, "https://unsplash.com/photos/chengdu")
        XCTAssertEqual(chengdu.photos, [
            "https://images.example.com/a.jpg",
            "https://images.example.com/b.jpg",
        ])
    }

    func testFoldsCityWithOnlyRequiredFields() throws {
        let sparse: [[String?]] = [
            ["city:paris", "city/name", "Paris"],
        ]

        let cities = CityDatoms.fromDatoms(sparse, count: 1)
        let paris = try XCTUnwrap(cities.first)

        XCTAssertEqual(paris.id, "city:paris")
        XCTAssertEqual(paris.name, "Paris")
        XCTAssertNil(paris.key)
        XCTAssertNil(paris.country)
        XCTAssertNil(paris.region)
        XCTAssertNil(paris.lat)
        XCTAssertNil(paris.lng)
        XCTAssertNil(paris.blurb)
        XCTAssertNil(paris.photoUrl)
        XCTAssertNil(paris.photoCredit)
        XCTAssertNil(paris.photoPage)
        XCTAssertNil(paris.photos)
    }

    func testIgnoredMalformedAndMissingDatoms() {
        let messy: [[String?]] = [
            ["city:good", "city/name", "Good"],
            ["city:bad-no-name", "city/country", "Nowhere"],
            ["too-short"],
            [],
            [nil, nil, nil],
        ]

        let cities = CityDatoms.fromDatoms(messy, count: 2)

        XCTAssertEqual(cities.count, 1)
        XCTAssertEqual(cities.first?.id, "city:good")
    }

    func testDecodingCityDatomsEnvelope() throws {
        // The GET /api/cities envelope: datoms are 3-element [entity, attr, value].
        let json = """
        {
          "protocol": "datom.world/d5",
          "version": 1,
          "entity": "catalog:cities",
          "count": 1,
          "head": "sha256-abc",
          "datoms": [
            ["city:kyoto", "city/name", "Kyoto"],
            ["city:kyoto", "city/country", "Japan"]
          ]
        }
        """

        let envelope = try JSONDecoder().decode(CityDatoms.self, from: Data(json.utf8))
        let cities = CityDatoms.fromDatoms(envelope.datoms, count: envelope.count)

        XCTAssertEqual(envelope.protocol, "datom.world/d5")
        XCTAssertEqual(envelope.version, 1)
        XCTAssertEqual(envelope.entity, "catalog:cities")
        XCTAssertEqual(envelope.head, "sha256-abc")
        XCTAssertEqual(envelope.count, 1)
        XCTAssertEqual(cities.count, 1)
        XCTAssertEqual(cities.first?.name, "Kyoto")
    }

    func testDecodingRealFiveTupleD5CityDatoms() throws {
        // Real GET /api/cities format: 5-tuples [e, a, v, tx, meta] with numeric coords & array photos.
        let json = """
        {
          "protocol": "datom.world/d5",
          "version": 1,
          "entity": "catalog:cities",
          "count": 4,
          "head": "sha256-real",
          "datoms": [
            ["city:shanghai", "city/name", "Shanghai", 1765785600, {"protocol": "datom.world/d5"}],
            ["city:shanghai", "city/lat", 31.2304, 1765785600, {"protocol": "datom.world/d5"}],
            ["city:shanghai", "city/lng", 121.4737, 1765785600, {"protocol": "datom.world/d5"}],
            ["city:shanghai", "city/photos", ["https://images.example.com/1.jpg", "https://images.example.com/2.jpg"], 1765785600, {"protocol": "datom.world/d5"}]
          ]
        }
        """

        let envelope = try JSONDecoder().decode(CityDatoms.self, from: Data(json.utf8))
        let cities = CityDatoms.fromDatoms(envelope.datoms, count: envelope.count)
        let shanghai = try XCTUnwrap(cities.first)

        XCTAssertEqual(shanghai.id, "city:shanghai")
        XCTAssertEqual(shanghai.name, "Shanghai")
        XCTAssertEqual(shanghai.lat ?? 0, 31.2304, accuracy: 0.0001)
        XCTAssertEqual(shanghai.lng ?? 0, 121.4737, accuracy: 0.0001)
        XCTAssertEqual(shanghai.photos, [
            "https://images.example.com/1.jpg",
            "https://images.example.com/2.jpg",
        ])
    }
}

// MARK: - NewPlace encoding

final class NewPlaceEncodingTests: XCTestCase {

    private func makeNewPlace(
        categoryGroup: String? = "Food & Drink",
        address: String? = "915 Arch St",
        phone: String? = "+1215-555-0188",
        website: String? = "https://www.emeiphiladelphia.com",
        openingHours: String? = "Mo-Su 11:30-22:00",
        description: String? = "Sichuan classics.",
        photoUrls: [String]? = ["https://images.example.com/1.jpg"],
        overtureId: String? = "place:overture:emei-915-arch-st"
    ) -> NewPlace {
        NewPlace(
            name: "EMei",
            category: "chinese_restaurant",
            lat: 39.95175,
            lon: -75.15927,
            categoryGroup: categoryGroup,
            address: address,
            phone: phone,
            website: website,
            openingHours: openingHours,
            description: description,
            photoUrls: photoUrls,
            overtureId: overtureId
        )
    }

    func testEncodesToSnakeCaseKeys() throws {
        let jsonData = try JSONEncoder().encode(makeNewPlace())
        let json = try JSONSerialization.jsonObject(with: jsonData) as? [String: Any]

        let object = try XCTUnwrap(json)
        XCTAssertNil(object["category_group_flattened"])
        XCTAssertEqual(object["name"] as? String, "EMei")
        XCTAssertEqual(object["category"] as? String, "chinese_restaurant")
        XCTAssertEqual(object["category_group"] as? String, "Food & Drink")
        XCTAssertEqual(object["address"] as? String, "915 Arch St")
        XCTAssertEqual(object["opening_hours"] as? String, "Mo-Su 11:30-22:00")
        XCTAssertEqual(object["overture_id"] as? String, "place:overture:emei-915-arch-st")

        // camelCase names must not leak into the wire format.
        XCTAssertNil(object["categoryGroup"])
        XCTAssertNil(object["openingHours"])
        XCTAssertNil(object["overtureId"])
        XCTAssertNil(object["photoUrls"])
    }

    func testEncodingOmitsNilOptionals() throws {
        let jsonData = try JSONEncoder().encode(
            makeNewPlace(categoryGroup: nil, address: nil, phone: nil, website: nil,
                         openingHours: nil, description: nil, photoUrls: nil, overtureId: nil)
        )
        let object = try XCTUnwrap(
            try JSONSerialization.jsonObject(with: jsonData) as? [String: Any]
        )

        XCTAssertEqual(Set(object.keys), Set(["name", "category", "lat", "lon"]))
        XCTAssertEqual(object["name"] as? String, "EMei")
        XCTAssertEqual(object["category"] as? String, "chinese_restaurant")
        XCTAssertEqual(object["lat"] as? Double, 39.95175)
        XCTAssertEqual(object["lon"] as? Double, -75.15927)
    }

    func testEncodingPreservesPhotoUrlsInOrder() throws {
        let jsonData = try JSONEncoder().encode(
            makeNewPlace(photoUrls: ["https://images.example.com/one.jpg",
                                     "https://images.example.com/two.jpg"])
        )
        let object = try XCTUnwrap(
            try JSONSerialization.jsonObject(with: jsonData) as? [String: Any]
        )

        XCTAssertEqual(
            object["photo_urls"] as? [String],
            ["https://images.example.com/one.jpg", "https://images.example.com/two.jpg"]
        )
    }

    func testEncodingRoundTripsThroughNewPlace() throws {
        let original = makeNewPlace()
        let data = try JSONEncoder().encode(original)

        let decoded = try JSONDecoder().decode(NewPlace.self, from: data)
        XCTAssertEqual(decoded, original)
    }
}
