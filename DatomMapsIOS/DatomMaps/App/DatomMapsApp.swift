import SwiftUI
import Combine

/// Production base URL for the Datom Maps backend.
let DatomMapsBaseURL = URL(string: "https://map.datom.world")!

/// App-level observable state: owns the shared `APIClient`, `AuthStore`,
/// saved place IDs, and distance unit preference.
@MainActor
final class AppModel: ObservableObject {
    @Published var apiClient: APIClient
    @Published var authStore: AuthStore
    @Published var isAuthenticated: Bool
    @Published var savedPlaceIds: Set<String>
    @Published var useMetricUnits: Bool

    private var cancellables = Set<AnyCancellable>()
    private static let savedKey = "datom_maps_saved_place_ids"
    private static let metricKey = "datom_maps_use_metric"

    init(baseURL: URL = DatomMapsBaseURL) {
        let api = APIClient(baseURL: baseURL)
        let auth = AuthStore(api: api)
        self.apiClient = api
        self.authStore = auth
        self.isAuthenticated = auth.isLoggedIn
        let storedSaved = UserDefaults.standard.stringArray(forKey: Self.savedKey) ?? []
        self.savedPlaceIds = Set(storedSaved)
        self.useMetricUnits = UserDefaults.standard.bool(forKey: Self.metricKey)

        auth.$isLoggedIn
            .receive(on: RunLoop.main)
            .assign(to: &$isAuthenticated)
    }

    func toggleSave(placeId: String) {
        if savedPlaceIds.contains(placeId) {
            savedPlaceIds.remove(placeId)
        } else {
            savedPlaceIds.insert(placeId)
        }
        UserDefaults.standard.set(Array(savedPlaceIds), forKey: Self.savedKey)
    }

    func isSaved(_ placeId: String) -> Bool {
        savedPlaceIds.contains(placeId)
    }

    func setMetric(_ metric: Bool) {
        useMetricUnits = metric
        UserDefaults.standard.set(metric, forKey: Self.metricKey)
    }
}

@main
struct DatomMapsApp: App {
    @StateObject private var appModel = AppModel()

    var body: some Scene {
        WindowGroup {
            MapView()
                .preferredColorScheme(.light)
                .tint(Theme.accent)
                .environmentObject(appModel)
                .environmentObject(appModel.apiClient)
                .environmentObject(appModel.authStore)
                .task {
                    await appModel.authStore.validateSession()
                }
        }
    }
}
