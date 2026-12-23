import Foundation

/// Loads the catalog resources bundled into the app, if present.
///
/// The bundled files (`places.json` and `cities.d5.json`) are optional: they may not be
/// shipped with every build. Every load attempt therefore tolerates their absence and
/// returns `nil` rather than failing.
enum OfflineCatalog {

    /// Decodes the bundled `places.json` (a flat `[Place]` array) into `Place` values,
    /// or returns `nil` if the resource is absent or malformed.
    static func loadBundledPlaces() -> [Place]? {
        guard let url = Bundle.main.url(forResource: "places", withExtension: "json"),
              let data = try? Data(contentsOf: url) else {
            return nil
        }
        return try? JSONDecoder().decode([Place].self, from: data)
    }

    /// Decodes the bundled `cities.d5.json` (a `CityDatoms` envelope) into `City` values,
    /// or returns `nil` if the resource is absent or malformed.
    static func loadBundledCities() -> [City]? {
        guard let url = Bundle.main.url(forResource: "cities.d5", withExtension: "json"),
              let data = try? Data(contentsOf: url),
              let envelope = try? JSONDecoder().decode(CityDatoms.self, from: data) else {
            return nil
        }
        return CityDatoms.fromDatoms(envelope.datoms, count: envelope.count)
    }
}
