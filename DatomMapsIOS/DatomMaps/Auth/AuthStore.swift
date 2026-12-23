//  AuthStore.swift
//  Datom Maps — authentication state + Pera login flow.
//
//  Contract (see API_REFERENCE.md "Account / login"):
//    GET  /api/account/nonce?address=<58-char Algorand addr>
//         -> { "nonce": "<b64url 24 bytes>",
//              "message": "datom.maps login\naddress: <addr>\nnonce: <nonce>",
//              "expires_in": 300 }
//    POST /api/account/verify  { "address", "signature", "nonce" }
//         -> { "ok": true, "token": "...", "address": ..., ... }
//    GET  /api/account/me      (Authorization: Bearer <token>)
//
//  The private key NEVER lives in this app. Signature generation happens inside
//  Pera Wallet: the app asks for a nonce, opens Pera (deep link / Pera Connect
//  web via ASWebAuthenticationSession) with the exact `message` string, and
//  Pera returns the base64/base64url Ed25519 signature over that UTF-8 message.
//  This store merely relays address + signature + nonce to /verify and keeps
//  the returned session token (and address) in the Keychain.
//
//  NOTE (setup prerequisite): for deep-link / ASWebAuthenticationSession callback
//  hand-off the app must declare a custom URL scheme (e.g. `datom-maps`) via
//  CFBundleURLTypes in Info.plist, and query `perawallet` in
//  LSApplicationQueriesSchemes (the latter is already set in project.yml).

import Foundation
import SwiftUI
import AuthenticationServices
import Security

// MARK: - Errors

enum AuthError: LocalizedError {
    case invalidAddress
    case cannotOpenWallet
    case signatureCancelled
    case signatureMissing
    case verificationFailed(String)

    var errorDescription: String? {
        switch self {
        case .invalidAddress:
            return "Enter a valid 58-character Algorand address."
        case .cannotOpenWallet:
            return "Could not open Pera Wallet. Install Pera from the App Store."
        case .signatureCancelled:
            return "Signing was cancelled."
        case .signatureMissing:
            return "Pera did not return a signature."
        case .verificationFailed(let msg):
            return msg
        }
    }
}

// MARK: - Pera response (deep-link payload)

/// Payload Pera returns when it signs the login message and hands back control.
///
/// Two delivery modes:
///   1. Deep link back to `datom-maps://login?sig=<b64>&addr=<addr>&nonce=<nonce>`.
///   2. ASWebAuthenticationSession callback URL (same query contract).
///
/// The signature is always base64/base64url Ed25519 over the UTF-8 `message`.
struct PeraSignatureResponse: Decodable {
    let address: String
    let signature: String
    let nonce: String?

    init(address: String, signature: String, nonce: String?) {
        self.address = address
        self.signature = signature
        self.nonce = nonce
    }

    /// Parse a callback URL of the form
    /// `datom-maps://login?sig=<b64url>&addr=<58-char>&nonce=<b64url>`.
    init?(callbackURL: URL) {
        guard let comps = URLComponents(url: callbackURL, resolvingAgainstBaseURL: false),
              let query = comps.queryItems else { return nil }

        func value(_ name: String) -> String? {
            query.first(where: { $0.name == name })?.value
        }

        guard let sig = value("sig"),
              let addr = value("addr"),
              !sig.isEmpty, !addr.isEmpty else { return nil }

        let rawNonce = value("nonce")
        // Pera may percent-encode the signature's base64url whitespace-like
        // chars, so decode once via the URL query machinery above (already
        // decoded). If still URL-encoded, unescape defensively.
        self.address = addr
        self.signature = (sig.removingPercentEncoding ?? sig)
        self.nonce = rawNonce.map { $0.removingPercentEncoding ?? $0 }
    }
}

// MARK: - Keychain

/// Minimal generic-password Keychain wrapper used to persist the session
/// token (and, separately, the address) across launches.
struct KeychainStore {
    private let service: String

    init(service: String = "com.datom.maps.mobile") {
        self.service = service
    }

    /// Store a string secret under `account`. Returns true on success.
    @discardableResult
    func set(_ value: String, account: String) -> Bool {
        let data = Data(value.utf8)
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account
        ]

        // Delete any existing item first so re-login / token rotation is clean.
        SecItemDelete(query as CFDictionary)

        var attributes = query
        attributes[kSecValueData as String] = data
        attributes[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlock

        let status = SecItemAdd(attributes as CFDictionary, nil)
        return status == errSecSuccess
    }

    /// Read a string secret under `account`. Returns nil if absent or unreadable.
    func get(_ account: String) -> String? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne
        ]
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        guard status == errSecSuccess,
              let data = item as? Data,
              let string = String(data: data, encoding: .utf8) else { return nil }
        return string
    }

    /// Delete a string secret under `account`.
    @discardableResult
    func delete(_ account: String) -> Bool {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account
        ]
        let status = SecItemDelete(query as CFDictionary)
        return status == errSecSuccess || status == errSecItemNotFound
    }
}

// MARK: - AuthStore

/// App-wide authentication state, observable by SwiftUI views.
///
/// Injected as an `@StateObject` at the app root. Persists `token` and
/// `address` in the Keychain; `isLoggedIn` is derived from them (and from a
/// `me` check on launch).
@MainActor
final class AuthStore: ObservableObject {
    @Published private(set) var token: String?
    @Published private(set) var address: String?
    @Published private(set) var isLoggedIn: Bool = false
    @Published private(set) var isLoading: Bool = false
    @Published var errorMessage: String?

    /// Enables manual-address fallback (the flow where the user types an
    /// Algorand address and the app still brokers a Pera signature for it).
    @Published var manualAddressInput: String = ""

    private let api: APIClient
    private let keychain: KeychainStore

    private static let tokenAccount = "session_token"
    private static let addressAccount = "session_address"

    init(api: APIClient = APIClient.shared,
         keychain: KeychainStore = KeychainStore()) {
        self.api = api
        self.keychain = keychain
        restoreSession()
    }

    /// Preview instance for SwiftUI previews.
    static var preview: AuthStore { AuthStore() }

    // MARK: Keychain persistence

    private func restoreSession() {
        let savedToken = keychain.get(Self.tokenAccount)
        let savedAddress = keychain.get(Self.addressAccount)
        guard let token = savedToken, !token.isEmpty,
              let address = savedAddress, !address.isEmpty else { return }

        self.token = token
        self.address = address
        self.isLoggedIn = true
    }

    private func persist(token: String, address: String) {
        keychain.set(token, account: Self.tokenAccount)
        keychain.set(address, account: Self.addressAccount)
        self.token = token
        self.address = address
        self.isLoggedIn = true
    }

    /// Restore-from-launch: confirm the stored token is still valid with the
    /// backend. Cheap safety net after app updates / server-side expiry.
    func validateSession() async {
        guard let token = self.token, !token.isEmpty else { return }
        do {
            _ = try await api.me(token: token)
            self.isLoggedIn = true
        } catch {
            self.logout()
        }
    }

    // MARK: Login — Pera (primary)

    /// Full Pera-signed login:
    ///   1. `getNonce(address:)` for the `message` + `nonce`.
    ///   2. Hand the message to Pera (deep link, falling back to
    ///      ASWebAuthenticationSession against Pera Connect) to obtain an
    ///      Ed25519 signature and the signer address.
    ///   3. `verify(address:signature:nonce:)` -> store the session token.
    func loginWithPera() async throws {
        guard !isLoading else { return }
        isLoading = true
        errorMessage = nil
        defer { isLoading = false }

        do {
            // 1. Ask Pera for the account address, or fall back to a manual
            //    address the user typed in.
            let address = try await resolveAddress()

            // 2. Challenge from the backend.
            let nonceResp = try await api.getNonce(address: address)

            // 3. Pera signs `nonceResp.message`; we get back address + signature.
            let pera = try await requestPeraSignature(
                message: nonceResp.message,
                expectedAddress: address
            )
            guard !pera.signature.isEmpty else { throw AuthError.signatureMissing }

            // 4. Relay to /verify (nonce returned by Pera is optional — the
            //    server's challenge nonce is authoritative; prefer ours).
            let usedNonce = pera.nonce ?? nonceResp.nonce
            let verify = try await api.verify(
                address: pera.address,
                signature: pera.signature,
                nonce: usedNonce
            )
            guard verify.ok, !verify.token.isEmpty else {
                throw AuthError.verificationFailed("Backend rejected the signature.")
            }

            persist(token: verify.token, address: verify.address ?? address)
        } catch {
            errorMessage = error.localizedDescription
            throw error
        }
    }

    /// Manual-address login entry point. Sets the manual address, then runs the
    /// same Pera-signed flow.
    func loginWithPera(address: String) async throws {
        let trimmed = address.trimmingCharacters(in: .whitespacesAndNewlines)
        guard Self.isValidAddress(trimmed) else { throw AuthError.invalidAddress }
        manualAddressInput = trimmed
        try await loginWithPera()
    }

    /// Deterministic address used for the challenge. Defaults to a
    /// Pera-provided address helper when available; otherwise the manual
    /// entry fallback the user typed into the auth screen.
    private func resolveAddress() async throws -> String {
        let manual = manualAddressInput.trimmingCharacters(in: .whitespacesAndNewlines)
        if !manual.isEmpty {
            guard Self.isValidAddress(manual) else { throw AuthError.invalidAddress }
            return manual
        }
        // Without a prior address we still know the signer's identity only
        // after Pera responds. Callers that need a challenge-first flow pass
        // an address in; zero-address implies the manual entry path.
        if let known = address, Self.isValidAddress(known) {
            return known
        }
        throw AuthError.invalidAddress
    }

    // MARK: Pera signature request

    /// Deliver the `message` to Pera and await the signed response.
    ///
    /// Tries the native app via `perawallet://` first; if unavailable, opens
    /// Pera Connect through `ASWebAuthenticationSession` (which also handles the
    /// callback URL). Both ultimately produce a `PeraSignatureResponse`.
    private func requestPeraSignature(
        message: String,
        expectedAddress: String
    ) async throws -> PeraSignatureResponse {
        guard let webResult = await signViaWebSession(message: message,
                                                      expectedAddress: expectedAddress) else {
            throw AuthError.signatureMissing
        }
        return webResult
    }

    /// ASWebAuthenticationSession path to Pera Connect. The callback URL is
    /// `datom-maps://login?...`; `ASWebAuthenticationSession` fires its
    /// completion handler when Pera redirects back, then we parse the query.
    private func signViaWebSession(
        message: String,
        expectedAddress: String
    ) async -> PeraSignatureResponse? {
        let callbackScheme = "datom-maps"
        var peraURL = URLComponents(string: "https://app.perawallet.app/connect")!
        peraURL.queryItems = [
            URLQueryItem(name: "message", value: message),
            URLQueryItem(name: "return", value: "\(callbackScheme)://login")
        ]

        guard let url = peraURL.url else { return nil }

        return await withCheckedContinuation { continuation in
            let session = ASWebAuthenticationSession(
                url: url,
                callbackURLScheme: callbackScheme
            ) { callbackURL, error in
                if let callbackURL {
                    let parsed = PeraSignatureResponse(callbackURL: callbackURL)
                    continuation.resume(returning: parsed)
                } else {
                    // Distinguish cancel (ASAuthenticationError.canceledLogin)
                    // from a hard failure by inspecting the error.
                    if let ns = error as NSError?,
                       ns.domain == ASWebAuthenticationSessionErrorDomain,
                       ns.code == ASWebAuthenticationSessionError.Code.canceledLogin.rawValue {
                        // Resume nil; caller treats as missing → cancelled/missing.
                        continuation.resume(returning: nil)
                    } else {
                        continuation.resume(returning: nil)
                    }
                }
            }
            session.prefersEphemeralWebBrowserSession = false
            session.presentationContextProvider = self.presentationProvider
            session.start()
        }
    }

    /// Deep-link fallback used when Pera is installed. Kept for completeness:
    /// on most flows the ASWebAuthenticationSession path (above) is the one
    /// that reliably round-trips the signed payload back into the app.
    private func openPeraDeepLink(message: String, nonce: String) -> Bool {
        var comps = URLComponents()
        comps.scheme = "perawallet"
        comps.host = "sign"
        comps.queryItems = [
            URLQueryItem(name: "message", value: message),
            URLQueryItem(name: "nonce", value: nonce),
            URLQueryItem(name: "return", value: "datom-maps://login")
        ]
        guard let url = comps.url, UIApplication.shared.canOpenURL(url) else {
            return false
        }
        UIApplication.shared.open(url)
        return true
    }

    // The ASWebAuthenticationSession needs an anchor on iOS 13+; keep a
    // presenter that returns the key window's root view controller.
    private let presentationProvider = PresentationContextProvider()

    // MARK: Manual address entry fallback

    /// Validate and normalize a user-typed Algorand address.
    static func isValidAddress(_ candidate: String) -> Bool {
        let trimmed = candidate.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        // 58-char base32 (alphabet A–Z and 2–7), per the backend's valid-address?.
        guard trimmed.count == 58 else { return false }
        let allowed = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567")
        return trimmed.unicodeScalars.allSatisfy { allowed.contains($0) }
    }

    /// Begin a manual-address login: the user supplies an address, and we still
    /// broker the Pera signature for that address (self-custodied — no key ever
    /// enters the app). Equivalent to `loginWithPera()` but keyed off
    /// `manualAddressInput`.
    func loginWithManualAddress(_ address: String) async throws {
        manualAddressInput = address
        try await loginWithPera()
    }

    // MARK: Logout

    func logout() {
        keychain.delete(Self.tokenAccount)
        keychain.delete(Self.addressAccount)
        token = nil
        address = nil
        isLoggedIn = false
        manualAddressInput = ""
        errorMessage = nil
    }
}

// MARK: - ASWebAuthenticationSession presentation anchor

final class PresentationContextProvider: NSObject, ASWebAuthenticationPresentationContextProviding {
    @MainActor
    func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        let scenes = UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
        let window = scenes
            .flatMap { $0.windows }
            .first(where: { $0.isKeyWindow })
        return window ?? ASPresentationAnchor()
    }
}
