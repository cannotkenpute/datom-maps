import SwiftUI

/// Production base URL for the Datom Maps backend.
/// See API_REFERENCE.md — configurable; production default https://map.datom.world.
let DatomMapsBaseURL = URL(string: "https://map.datom.world")!

/// App-level observable state: owns the shared `APIClient` and `AuthStore`
/// instances and exposes the current authentication state to the view tree.
///
/// Injected as a `@StateObject` at the root and passed down to child views via
/// `@EnvironmentObject` (see `DatomMapsApp`).
@MainActor
final class AppModel: ObservableObject {
    /// Shared API client (Networking/APIClient.swift). `@Published` so views
    /// can observe client identity/configuration changes.
    @Published let apiClient: APIClient

    /// Shared authentication store (Auth/AuthStore.swift). `@Published` so the
    /// account UI reacts to login/logout as soon as `AuthStore` publishes.
    @Published let authStore: AuthStore

    /// True when a wallet session is authenticated (token present).
    /// Mirrors `authStore` so `AccountView` and friends can bind to `AppModel`
    /// directly without reaching into the store.
    @Published var isAuthenticated: Bool

    /// - Parameters:
    ///   - baseURL: backend base URL (defaults to `DatomMapsBaseURL`).
    init(baseURL: URL = DatomMapsBaseURL) {
        let api = APIClient(baseURL: baseURL)
        let auth = AuthStore()
        self.apiClient = api
        self.authStore = auth
        self.isAuthenticated = auth.isAuthenticated
    }
}

@main
struct DatomMapsApp: App {
    /// Root application state. Owned here and injected into every tab.
    @StateObject private var appModel = AppModel()

    var body: some Scene {
        WindowGroup {
            RootTabView()
                .environmentObject(appModel)
                .environmentObject(appModel.apiClient)
                .environmentObject(appModel.authStore)
        }
    }
}

/// Root `TabView` with the three primary destinations.
/// Shared `APIClient` and `AuthStore` are supplied via `@EnvironmentObject`
/// (injected by `DatomMapsApp`) so each tab view stays decoupled from
/// `AppModel` and only depends on the surface it actually uses.
struct RootTabView: View {
    @EnvironmentObject private var appModel: AppModel
    @EnvironmentObject private var apiClient: APIClient
    @EnvironmentObject private var authStore: AuthStore

    var body: some View {
        TabView {
            MapView()
                .tabItem { Label("Explore", systemImage: "map") }
                .environmentObject(apiClient)

            PlaceListView()
                .tabItem { Label("Places", systemImage: "list.bullet") }
                .environmentObject(apiClient)

            AccountView()
                .tabItem { Label("Account", systemImage: "person.crop.circle") }
                .environmentObject(apiClient)
                .environmentObject(authStore)
        }
    }
}
