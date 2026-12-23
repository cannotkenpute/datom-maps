//  AuthStore.swift
//  Datom Maps — authentication state + Pera / Algorand challenge-response flow.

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

struct PeraSignatureResponse: Decodable {
    let address: String
    let signature: String
    let nonce: String?

    init(address: String, signature: String, nonce: String?) {
        self.address = address
        self.signature = signature
        self.nonce = nonce
    }

    init?(callbackURL: URL) {
        if case .success(let parsed) = PeraConnect().parseResponse(url: callbackURL) {
            let comps = URLComponents(url: callbackURL, resolvingAgainstBaseURL: false)
            let rawNonce = comps?.queryItems?.first(where: { $0.name == "nonce" })?.value
            self.address = parsed.address
            self.signature = parsed.signature
            self.nonce = rawNonce
            return
        }

        guard let comps = URLComponents(url: callbackURL, resolvingAgainstBaseURL: false),
              let query = comps.queryItems else { return nil }

        func value(_ name: String) -> String? {
            query.first(where: { $0.name == name })?.value
        }

        guard let sig = value("sig") ?? value("signature") ?? value("data"),
              let addr = value("addr") ?? value("address"),
              !sig.isEmpty, !addr.isEmpty else { return nil }

        let rawNonce = value("nonce")
        self.address = addr
        self.signature = sig.removingPercentEncoding ?? sig
        self.nonce = rawNonce.map { $0.removingPercentEncoding ?? $0 }
    }
}

// MARK: - Keychain

struct KeychainStore {
    private let service: String

    init(service: String = "com.datom.maps.mobile") {
        self.service = service
    }

    @discardableResult
    func set(_ value: String, account: String) -> Bool {
        let data = Data(value.utf8)
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account
        ]

        SecItemDelete(query as CFDictionary)

        var attributes = query
        attributes[kSecValueData as String] = data
        attributes[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlock

        let status = SecItemAdd(attributes as CFDictionary, nil)
        return status == errSecSuccess
    }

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

@MainActor
final class AuthStore: ObservableObject {
    @Published private(set) var token: String?
    @Published private(set) var address: String?
    @Published private(set) var isLoggedIn: Bool = false
    @Published private(set) var isLoading: Bool = false
    @Published var errorMessage: String?

    /// Pending nonce for manual paste-signature verification (mirrors Web `/account`).
    @Published var pendingNonce: NonceResponse?
    @Published var manualAddressInput: String = ""

    private let api: APIClient
    private let keychain: KeychainStore
    private let peraConnect = PeraConnect()
    private let presentationProvider = PresentationContextProvider()

    private static let tokenAccount = "session_token"
    private static let addressAccount = "session_address"

    init(api: APIClient = APIClient.shared,
         keychain: KeychainStore = KeychainStore()) {
        self.api = api
        self.keychain = keychain
        restoreSession()
    }

    static var preview: AuthStore { AuthStore() }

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
        self.pendingNonce = nil
    }

    func validateSession() async {
        guard let token = self.token, !token.isEmpty else { return }
        do {
            _ = try await api.me(token: token)
            self.isLoggedIn = true
        } catch ApiError.unauthorized {
            self.logout()
        } catch {
            // Keep local session if offline; retry on next refresh.
        }
    }

    // MARK: Nonce + Paste-Signature Flow (mirrors Web `/account`)

    func requestNonce(for rawAddress: String) async throws -> NonceResponse {
        let trimmed = rawAddress.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        guard Self.isValidAddress(trimmed) else { throw AuthError.invalidAddress }
        isLoading = true
        errorMessage = nil
        defer { isLoading = false }
        let resp = try await api.getNonce(address: trimmed)
        manualAddressInput = trimmed
        pendingNonce = resp
        return resp
    }

    func verifyManualSignature(address rawAddress: String, signature rawSignature: String, nonce: String) async throws {
        let parts = rawSignature.components(separatedBy: "::")
        let cleanSig = parts.count > 1 ? parts[1] : rawSignature
        let normalized = peraConnect.manualFields(address: rawAddress.uppercased(), signature: cleanSig, nonce: nonce)
        let fields: (address: String, signature: String, nonce: String)
        switch normalized {
        case .success(let f): fields = f
        case .failure(let err): throw err
        }

        isLoading = true
        errorMessage = nil
        defer { isLoading = false }
        let verify = try await api.verify(address: fields.address, signature: fields.signature, nonce: fields.nonce)
        guard verify.ok, !verify.token.isEmpty else {
            throw AuthError.verificationFailed("Backend rejected the signature.")
        }
        persist(token: verify.token, address: verify.address ?? fields.address)
    }

    // MARK: Login — Pera

    func loginWithPera() async throws {
        guard !isLoading else { return }
        isLoading = true
        errorMessage = nil
        defer { isLoading = false }

        do {
            let address = try resolveAddress()
            let nonceResp = try await api.getNonce(address: address)
            pendingNonce = nonceResp

            let pera = try await requestPeraSignature(
                message: nonceResp.message,
                expectedAddress: address
            )
            guard !pera.signature.isEmpty else { throw AuthError.signatureMissing }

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

    func loginWithPera(address: String) async throws {
        let trimmed = address.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        guard Self.isValidAddress(trimmed) else { throw AuthError.invalidAddress }
        manualAddressInput = trimmed
        try await loginWithPera()
    }

    private func resolveAddress() throws -> String {
        let manual = manualAddressInput.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        if !manual.isEmpty {
            guard Self.isValidAddress(manual) else { throw AuthError.invalidAddress }
            return manual
        }
        if let known = address, Self.isValidAddress(known) {
            return known
        }
        throw AuthError.invalidAddress
    }

    private func requestPeraSignature(
        message: String,
        expectedAddress: String
    ) async throws -> PeraSignatureResponse {
        guard let webResult = await signViaWebSession(
            message: message,
            expectedAddress: expectedAddress
        ) else {
            throw AuthError.signatureMissing
        }
        return webResult
    }

    private func signViaWebSession(
        message: String,
        expectedAddress: String
    ) async -> PeraSignatureResponse? {
        let callbackScheme = "datom-maps"
        let requestURL: URL
        switch peraConnect.webRequest(message: message, address: expectedAddress) {
        case .success(let u):
            var comps = URLComponents(url: u, resolvingAgainstBaseURL: false)
            var items = comps?.queryItems ?? []
            items.append(URLQueryItem(name: "return", value: "\(callbackScheme)://login"))
            comps?.queryItems = items
            guard let final = comps?.url else { return nil }
            requestURL = final
        case .failure:
            return nil
        }

        return await withCheckedContinuation { continuation in
            let session = ASWebAuthenticationSession(
                url: requestURL,
                callbackURLScheme: callbackScheme
            ) { callbackURL, _ in
                if let callbackURL {
                    continuation.resume(returning: PeraSignatureResponse(callbackURL: callbackURL))
                } else {
                    continuation.resume(returning: nil)
                }
            }
            session.prefersEphemeralWebBrowserSession = false
            session.presentationContextProvider = self.presentationProvider
            session.start()
        }
    }

    static func isValidAddress(_ candidate: String) -> Bool {
        let trimmed = candidate.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        guard trimmed.count == 58 else { return false }
        let allowed = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567")
        return trimmed.unicodeScalars.allSatisfy { allowed.contains($0) }
    }

    func loginWithManualAddress(_ address: String) async throws {
        manualAddressInput = address
        try await loginWithPera()
    }

    func logout() {
        keychain.delete(Self.tokenAccount)
        keychain.delete(Self.addressAccount)
        token = nil
        address = nil
        isLoggedIn = false
        pendingNonce = nil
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
