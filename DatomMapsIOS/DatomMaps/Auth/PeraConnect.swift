//
//  PeraConnect.swift
//  DatomMaps
//
//  Pure-Swift bridge to Pera Wallet (Algorand) for the datom.maps login
//  challenge/response flow. No external SDKs — builds and parses Pera
//  Connect deep-links using Foundation's URLComponents/URLQueryItem only.
//
//  Flow (see API_REFERENCE.md: "Account / login (Pera / Algorand)"):
//
//    1. App calls `GET /api/account/nonce?address=<addr>` and receives
//       a JSON body containing a verbatim `message` string of the form:
//
//           datom.maps login
//           address: <addr>
//           nonce: <nonce>
//
//       where `<nonce>` is a base64url-encoded 24-byte nonce and the
//       message expires after 300s.
//
//    2. App builds a Pera deep-link requesting an Ed25519 signature over
//       that exact UTF-8 `message` string, then opens the URL (via
//       UIApplication/open or ASWebAuthenticationSession).
//
//    3. Pera signs the message with the private key backing the address
//       and deep-links back into the app with `address` and the
//       base64/base64url-encoded `signature`.
//
//    4. App calls `parseResponse(url:)` to recover
//       `(address: String, signature: String)`.
//
//    5. App POSTs `{address, signature, nonce}` to `/api/account/verify`.
//
//  Manual-signature fallback: if the user has no Pera installed but holds
//  the key elsewhere, the app must still accept manual `address` and
//  `signature` entry (the caller is expected to hand those two strings to
//  the verify endpoint directly — no deep-link is involved).
//

import Foundation

/// Errors thrown while building or parsing a Pera Connect deep-link.
public enum PeraConnectError: Error, Equatable, LocalizedError {
    /// Could not resolve the Pera request URL — e.g. a malformed message
    /// or an address that is not a valid URL component.
    case invalidRequest(String)

    /// The callback URL carries an explicit Pera error or failure state.
    case rejected(String)

    /// The callback URL was missing a required `address` or `signature`
    /// component (empty or absent).
    case missingComponent(String)

    /// The callback URL does not look like a Pera Connect response at all.
    case malformedResponse

    public var errorDescription: String? {
        switch self {
        case .invalidRequest(let r):
            return "Could not build Pera request: \(r)"
        case .rejected(let r):
            return "Pera rejected the signature request: \(r)"
        case .missingComponent(let c):
            return "Pera response missing '\(c)'"
        case .malformedResponse:
            return "Not a recognizable Pera Connect response URL"
        }
    }
}

/// Builds and parses Pera Connect deep-links for signing the datom.maps
/// login message with the user's Algorand private key.
public struct PeraConnect {
    /// URL scheme used by the native Pera Wallet iOS app.
    public static let nativeScheme = "perawallet"

    /// HTTPS fallback when Pera is not installed (runs in Pera Connect web).
    public static let webBaseURL = URL(string: "https://connect.perawallet.app")!

    /// Query keys carried on the callback URL. Kept as a single source of
    /// truth so both building and parsing agree on the exact spelling.
    public enum QueryKey {
        public static let address = "address"
        public static let signature = "signature"
        public static let message = "message"
        public static let data = "data"        // Pera may return the signature under `data`
        public static let error = "error"
        public static let tx = "tx"            // Pera Connect transaction blob (unused for raw msg)
    }

    public init() {}

    // MARK: - Request building

    /// Builds the Pera Connect deep-link used to request an Ed25519
    /// signature over the login message.
    ///
    /// The message is the verbatim `message` string returned by
    /// `GET /api/account/nonce` (must NOT be re-encoded, re-wrapped or
    /// trimmed — the signature is verified against that exact UTF-8 byte
    /// sequence).
    ///
    /// - Parameters:
    ///   - message: The exact challenge message to sign, e.g.
    ///     `"datom.maps login\naddress: <addr>\nnonce: <nonce>"`.
    ///   - address: The 58-char base32 Algorand address that must sign.
    ///     Currently informational (used for the native request and
    ///     echoed back); the signed payload is what ultimately binds
    ///     address ↔ signature.
    ///
    /// - Returns: The URL to open. Prefer the native `perawallet://` form;
    ///   callers should fall back to the `https://connect.perawallet.app`
    ///   form only if the native app is not installed.
    public func requestSignature(message: String, address: String) -> Result<URL, PeraConnectError> {
        nativeRequest(message: message, address: address)
            .mapError { _ in .invalidRequest("message or address is not a valid URL component") }
    }

    /// Native `perawallet://` form. Returns `.failure` if the message or
    /// address cannot be represented as a URL query value.
    public func nativeRequest(message: String, address: String) -> Result<URL, PeraConnectError> {
        makeURL(scheme: Self.nativeScheme, host: nil,
                message: message, address: address)
    }

    /// HTTPS fallback (`https://connect.perawallet.app`) used when the
    /// native app is not installed and the request must run in the browser
    /// or Pera Connect web.
    public func webRequest(message: String, address: String) -> Result<URL, PeraConnectError> {
        makeURL(scheme: "https", host: "connect.perawallet.app",
                message: message, address: address)
    }

    /// Shared URL construction. A Pera Connect request is query-encoded:
    ///
    ///   perawallet://?message=<urlencoded message>&address=<addr>
    ///         or
    ///   https://connect.perawallet.app/?message=<...>&address=<addr>
    ///
    /// `message` is the raw UTF-8 challenge text; `address` is carried so
    /// Pera can confirm which account will sign and is echoed back on the
    /// response for the caller to cross-check.
    private func makeURL(scheme: String,
                         host: String?,
                         message: String,
                         address: String) -> Result<URL, PeraConnectError> {
        // FIXME(pera-connect): Pera Connect's official message-signing URI
        // is evolving. The `?message=` + `?address=` shape is the current
        // intent; if the official endpoint settles on a `?tx=` blob or a
        // `data=` payload instead, adjust the query keys here — the
        // `QueryKey` constants isolate that change.
        var comps = URLComponents()
        comps.scheme = scheme
        comps.host = host

        // The message contains `:` (address line) and `\n`/space, so it
        // MUST be RFC 3986 percent-encoded for a query value. Do not rely
        // on .urlQueryAllowed — that set leaves `&`, `=`, `?`, `+` and `:`
        // unescaped, which would corrupt the query or let `+` stand for a
        // space on the wire. Addresses are strict base32 (A-Z, 2-7), so
        // the alphanumerics set is sufficient there.
        guard let messageValue = percentEncode(message),
              let addressValue = address.addingPercentEncoding(withAllowedCharacters: .alphanumerics)
        else {
            return .failure(.invalidRequest("message or address could not be percent-encoded"))
        }
        var items: [URLQueryItem] = []
        items.append(URLQueryItem(name: QueryKey.message, value: messageValue))
        items.append(URLQueryItem(name: QueryKey.address, value: addressValue))
        comps.queryItems = items

        guard let url = comps.url else {
            return .failure(.invalidRequest("URLComponents produced no URL"))
        }
        return .success(url)
    }

    // MARK: - Response parsing

    /// Parses the callback URL Pera deep-links back into the app after the
    /// user (dis)approves the signature request.
    ///
    /// Expected response shape:
    ///
    ///   datommaps://?address=<addr>&signature=<base64sig>[&data=<base64sig>]
    ///     — success. `signature` is preferred; `data` is accepted as a
    ///       fallback because some Pera Connect builds return the signed
    ///       payload under `data`.
    ///
    ///   datommaps://?error=<message>
    ///     — the user declined, or Pera reports a failure.
    ///
    /// - Parameter url: The full callback URL received by the app.
    /// - Returns: `.success((address, signature))` on success, otherwise
    ///   a `.failure(PeraConnectError)`.
    public func parseResponse(url: URL) -> Result<(address: String, signature: String), PeraConnectError> {
        guard let comps = URLComponents(url: url, resolvingAgainstBaseURL: false),
              let items = comps.queryItems,
              !items.isEmpty else {
            return .failure(.malformedResponse)
        }

        let values = Dictionary(
            items.compactMap { item in item.value.map { (item.name, $0) } },
            uniquingKeysWith: { first, _ in first }
        )

        // Declined / errored.
        if let err = values[QueryKey.error], !err.isEmpty {
            return .failure(.rejected(err))
        }

        // Signature: prefer `signature`, fall back to `data`.
        // NOTE: Pera Connect historically returns base64url *without*
        // padding; we pass it through verbatim. The verify endpoint
        // accepts base64 or base64url, so no re-encoding is done here.
        let signature: String
        if let s = values[QueryKey.signature], !s.isEmpty {
            signature = s
        } else if let d = values[QueryKey.data], !d.isEmpty {
            signature = d
        } else {
            return .failure(.missingComponent(QueryKey.signature))
        }

        guard let address = values[QueryKey.address], !address.isEmpty else {
            return .failure(.missingComponent(QueryKey.address))
        }

        return .success((address: address, signature: signature))
    }

    // MARK: - Manual fallback

    /// Builds the `{address, signature, nonce}` fields for the manual
    /// "Enter Address" path, where the user pastes a signature produced
    /// out-of-band (no Pera installed). This does not touch deep-links;
    /// it only normalizes the inputs for `POST /api/account/verify`:
    ///
    ///   - Trims surrounding whitespace from `address`.
    ///   - Strips `"` and `'` from `signature` (common paste artifacts)
    ///     and removes whitespace/newlines.
    ///
    /// - Returns: `.failure` if either field is empty after normalization.
    public func manualFields(address: String,
                             signature: String,
                             nonce: String) -> Result<(address: String, signature: String, nonce: String), PeraConnectError> {
        let addr = address.trimmingCharacters(in: .whitespacesAndNewlines)
        let sig = signature
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .filter { !$0.isWhitespace && $0 != "\"" && $0 != "'" }
        guard !addr.isEmpty else { return .failure(.missingComponent(QueryKey.address)) }
        guard !sig.isEmpty else { return .failure(.missingComponent(QueryKey.signature)) }
        return .success((address: addr, signature: sig, nonce: nonce))
    }

    // MARK: - Helpers

    /// Percent-encodes a value for a URL query string using the RFC 3986
    /// unreserved set only (`A-Z a-z 0-9 - . _ ~`). This is stricter than
    /// `.urlQueryAllowed`, which leaves `&`, `=`, `?`, `+`, `:` and `#`
    /// unescaped and would corrupt multi-line challenge messages. Returns
    /// `nil` only for text containing invalid Unicode scalar sequences.
    private func percentEncode(_ string: String) -> String? {
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-._~")
        return string.addingPercentEncoding(withAllowedCharacters: allowed)
    }
}
