import SwiftUI
import UIKit

// MARK: - Web-styled Account Modal (matches .acct-modal + /account in http_server.clj & account_ui.clj)

struct AccountView: View {
    @EnvironmentObject var appModel: AppModel
    @EnvironmentObject var authStore: AuthStore
    @EnvironmentObject var client: APIClient
    @Environment(\.dismiss) private var dismiss

    var savedPlaces: [Place] = []
    var onSelectPlace: ((Place) -> Void)? = nil

    @State private var account: Account?
    @State private var liveBalances: Balances?
    @State private var keys: [APIKey] = []
    @State private var isLoading = false
    @State private var errorMessage: String?
    @State private var statusBanner: String?

    // Sign-in form (Pera Connect OR manual address + nonce + paste-signature)
    @State private var manualAddress: String = ""
    @State private var pastedSignature: String = ""
    @State private var isConnecting = false

    // Key creation
    @State private var newKeyName: String = ""
    @State private var freshlyCreatedSecret: String?

    // Delete confirmation
    @State private var confirmDeleteChecked = false
    @State private var showDeleteConfirm = false
    @State private var isDeleting = false

    // Secondary sheets
    @State private var showAttributions = false

    var body: some View {
        VStack(spacing: 0) {
            // Modal top header matching .acct-top
            HStack {
                Button { dismiss() } label: {
                    Image(systemName: "xmark")
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundColor(Theme.muted)
                        .frame(width: 30, height: 30)
                        .background(Theme.bg)
                        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                }
                .buttonStyle(.plain)

                Spacer()

                HStack(spacing: 6) {
                    Text("◈")
                        .font(.system(size: 12, weight: .heavy))
                        .foregroundColor(.white)
                        .frame(width: 22, height: 22)
                        .background(Theme.accent)
                        .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
                    Text("datom.maps")
                        .font(.system(size: 15, weight: .bold))
                        .foregroundColor(Theme.ink)
                }

                Spacer()

                Color.clear.frame(width: 30, height: 30)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
            .background(Theme.panel)

            Divider().background(Theme.line)

            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    heroCard

                    if let statusBanner {
                        Text(statusBanner)
                            .font(.system(size: 12.5, weight: .medium))
                            .foregroundColor(Theme.ok)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 9)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(Theme.okSoft)
                            .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                    }

                    if let errorMessage {
                        Text(errorMessage)
                            .font(.system(size: 12.5, weight: .medium))
                            .foregroundColor(Theme.danger)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 9)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(Theme.dangerSoft)
                            .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                    }

                    if authStore.isLoggedIn {
                        apiKeysCard
                        dangerCard
                    } else {
                        signInCard
                    }

                    preferencesCard
                    treasuryCard

                    if !savedPlaces.isEmpty {
                        savedPlacesCard
                    }

                    menuCard

                    Button {
                        showAttributions = true
                    } label: {
                        Text("Privacy · Terms · © datom.maps · OpenStreetMap")
                            .font(.system(size: 12))
                            .foregroundColor(Theme.muted)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 6)
                    }
                    .buttonStyle(.plain)
                }
                .padding(14)
            }
            .background(Theme.bg)
        }
        .task(id: authStore.isLoggedIn) {
            await loadIfNeeded()
        }
        .sheet(isPresented: $showAttributions) {
            AttributionsView()
        }
        .confirmationDialog(
            "Delete your account?",
            isPresented: $showDeleteConfirm,
            titleVisibility: .visible
        ) {
            Button("Delete Account", role: .destructive) {
                Task { await deleteAccount() }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This permanently removes your account, its API keys, and active sessions. This cannot be undone.")
        }
    }

    // MARK: Hero Card (matching .acct-hero)

    private var heroCard: some View {
        let connected = authStore.isLoggedIn
        let addr = account?.address ?? authStore.address
        let balances = liveBalances ?? account?.balances
        let atlsText = balances?.atls.map { "\($0) ATLS" } ?? "— ATLS"
        let algoText: String = {
            guard let algo = balances?.algo else { return "— ALGO" }
            let dbl = NSDecimalNumber(decimal: algo).doubleValue
            return String(format: "%.4f ALGO", dbl)
        }()

        return VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 12) {
                ZStack {
                    Circle()
                        .fill(connected ? Theme.ok : Theme.accent)
                        .frame(width: 52, height: 52)
                    Text(connected ? String((addr ?? "A").prefix(1)) : "U")
                        .font(.system(size: 20, weight: .bold))
                        .foregroundColor(.white)
                }
                .overlay(
                    Circle().stroke(connected ? Theme.okSoft : Theme.accentSoft, lineWidth: 3)
                )

                VStack(alignment: .leading, spacing: 3) {
                    Text(connected ? (account?.name ?? "Algorand Account") : "Guest Explorer")
                        .font(.system(size: 16, weight: .bold))
                        .foregroundColor(Theme.ink)
                    Text(connected && addr != nil ? shortAddress(addr!) : "Self-custodied · No passwords")
                        .font(.system(size: 12, design: connected ? .monospaced : .default))
                        .foregroundColor(Theme.muted)
                    Text("\(atlsText) · \(algoText)")
                        .font(.system(size: 12.5, weight: .semibold))
                        .foregroundColor(Theme.accent)
                }

                Spacer()
            }

            if connected, let addr {
                HStack(spacing: 8) {
                    Button {
                        Task { await refreshBalances(address: addr) }
                    } label: {
                        Text("Refresh ATLS")
                            .font(.system(size: 12.5, weight: .semibold))
                            .foregroundColor(Theme.ink)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 7)
                            .background(Theme.panel)
                            .overlay(
                                RoundedRectangle(cornerRadius: 8, style: .continuous)
                                    .stroke(Theme.line2, lineWidth: 1)
                            )
                    }
                    .buttonStyle(.plain)

                    Button {
                        UIPasteboard.general.string = addr
                        statusBanner = "Algorand address copied."
                    } label: {
                        Text("Copy Address")
                            .font(.system(size: 12.5, weight: .semibold))
                            .foregroundColor(Theme.ink)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 7)
                            .background(Theme.panel)
                            .overlay(
                                RoundedRectangle(cornerRadius: 8, style: .continuous)
                                    .stroke(Theme.line2, lineWidth: 1)
                            )
                    }
                    .buttonStyle(.plain)

                    Spacer()

                    Button {
                        authStore.logout()
                        resetState()
                    } label: {
                        Text("Sign out")
                            .font(.system(size: 12.5, weight: .semibold))
                            .foregroundColor(Theme.danger)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 7)
                            .background(Theme.panel)
                            .overlay(
                                RoundedRectangle(cornerRadius: 8, style: .continuous)
                                    .stroke(Theme.danger.opacity(0.35), lineWidth: 1)
                            )
                    }
                    .buttonStyle(.plain)
                }
            }
        }
        .padding(14)
        .background(Theme.panel)
        .overlay(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .stroke(Theme.line, lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
    }

    // MARK: Sign In Card (Pera Wallet + Nonce/Signature flow matching Web `/account`)

    private var signInCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Sign in with Algorand")
                .font(.system(size: 15, weight: .bold))
                .foregroundColor(Theme.ink)

            Text("Enter your 58-character Algorand address to request a login nonce, then sign with Pera Wallet or paste an Ed25519 signature.")
                .font(.system(size: 12.5))
                .foregroundColor(Theme.muted)

            TextField("58-character Algorand address", text: $manualAddress)
                .textInputAutocapitalization(.characters)
                .autocorrectionDisabled()
                .font(.system(size: 12.5, design: .monospaced))
                .padding(.horizontal, 11)
                .padding(.vertical, 9)
                .background(Theme.cardBg)
                .overlay(
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .stroke(Theme.line2, lineWidth: 1)
                )
                .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))

            HStack(spacing: 8) {
                Button {
                    Task { await connectPera() }
                } label: {
                    HStack(spacing: 6) {
                        if isConnecting {
                            ProgressView().scaleEffect(0.8)
                        } else {
                            Image(systemName: "wallet.pass.fill")
                        }
                        Text("Connect Pera Wallet")
                            .font(.system(size: 13, weight: .semibold))
                    }
                    .foregroundColor(Color(hex: 0x111111))
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 9)
                    .background(Theme.peraYellow)
                    .overlay(
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .stroke(Theme.peraYellowBorder, lineWidth: 1)
                    )
                    .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                }
                .buttonStyle(.plain)
                .disabled(!isValidAddressFormat(manualAddress) || isConnecting)
                .opacity(isValidAddressFormat(manualAddress) ? 1.0 : 0.55)

                Button {
                    Task { await requestNonce() }
                } label: {
                    Text("Request Nonce")
                        .font(.system(size: 12.5, weight: .semibold))
                        .foregroundColor(.white)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 9)
                        .background(Theme.accent)
                        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                }
                .buttonStyle(.plain)
                .disabled(!isValidAddressFormat(manualAddress) || isConnecting)
                .opacity(isValidAddressFormat(manualAddress) ? 1.0 : 0.55)
            }

            if let nonce = authStore.pendingNonce {
                VStack(alignment: .leading, spacing: 8) {
                    Text("MESSAGE TO SIGN")
                        .font(.system(size: 10.5, weight: .bold, design: .monospaced))
                        .foregroundColor(Theme.muted)

                    Text(nonce.message)
                        .font(.system(size: 11.5, design: .monospaced))
                        .foregroundColor(Color(hex: 0xe6edf3))
                        .padding(10)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(Color(hex: 0x0d1a2d))
                        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                        .textSelection(.enabled)

                    Button {
                        UIPasteboard.general.string = nonce.message
                        statusBanner = "Challenge message copied."
                    } label: {
                        Label("Copy message", systemImage: "doc.on.doc")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundColor(Theme.accentInk)
                    }
                    .buttonStyle(.plain)

                    TextField("Paste base64url Ed25519 signature", text: $pastedSignature)
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                        .font(.system(size: 12, design: .monospaced))
                        .padding(.horizontal, 10)
                        .padding(.vertical, 8)
                        .background(Theme.cardBg)
                        .overlay(
                            RoundedRectangle(cornerRadius: 8, style: .continuous)
                                .stroke(Theme.line2, lineWidth: 1)
                        )

                    Button {
                        Task { await verifyPastedSignature(nonce: nonce.nonce) }
                    } label: {
                        Text("Verify & Sign In")
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundColor(.white)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 9)
                            .background(Theme.accent)
                            .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                    }
                    .buttonStyle(.plain)
                    .disabled(pastedSignature.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || isConnecting)
                }
                .padding(.top, 4)
            }
        }
        .padding(14)
        .background(Theme.panel)
        .overlay(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .stroke(Theme.line, lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
    }

    // MARK: API Keys Card (matching Web /account)

    private var apiKeysCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("API Keys")
                    .font(.system(size: 15, weight: .bold))
                    .foregroundColor(Theme.ink)
                Spacer()
                if isLoading { ProgressView().scaleEffect(0.8) }
            }

            Text("Authenticate API requests with X-API-Key: dm_… or Authorization: Bearer dm_…")
                .font(.system(size: 12))
                .foregroundColor(Theme.muted)

            HStack(spacing: 8) {
                TextField("New key name (e.g. iphone)", text: $newKeyName)
                    .font(.system(size: 13))
                    .padding(.horizontal, 10)
                    .padding(.vertical, 8)
                    .background(Theme.cardBg)
                    .overlay(
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .stroke(Theme.line2, lineWidth: 1)
                    )

                Button {
                    Task { await createKey() }
                } label: {
                    Text("Create key")
                        .font(.system(size: 12.5, weight: .semibold))
                        .foregroundColor(.white)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 9)
                        .background(Theme.accent)
                        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                }
                .buttonStyle(.plain)
                .disabled(isLoading)
            }

            if let secret = freshlyCreatedSecret {
                VStack(alignment: .leading, spacing: 6) {
                    Text("NEW KEY SECRET (SHOWN ONCE)")
                        .font(.system(size: 10.5, weight: .bold, design: .monospaced))
                        .foregroundColor(Theme.muted)
                    Text(secret)
                        .font(.system(size: 12, design: .monospaced))
                        .foregroundColor(Color(hex: 0x9ecbff))
                        .padding(10)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(Color(hex: 0x0d1a2d))
                        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                        .textSelection(.enabled)
                    Button {
                        UIPasteboard.general.string = secret
                        statusBanner = "API key secret copied to clipboard."
                    } label: {
                        Label("Copy secret", systemImage: "doc.on.doc")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundColor(Theme.accentInk)
                    }
                    .buttonStyle(.plain)
                }
            }

            if keys.isEmpty && !isLoading {
                Text("No API keys yet.")
                    .font(.system(size: 12.5))
                    .foregroundColor(Theme.muted)
                    .padding(.vertical, 4)
            } else {
                ForEach(keys) { key in
                    HStack(spacing: 8) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text((key.name?.isEmpty == false) ? key.name! : "default")
                                .font(.system(size: 13.5, weight: .semibold))
                                .foregroundColor(Theme.ink)
                            Text("\(key.prefix ?? "dm_")…")
                                .font(.system(size: 11.5, design: .monospaced))
                                .foregroundColor(Theme.muted)
                        }
                        Spacer()
                        Button {
                            Task { await revokeKey(key) }
                        } label: {
                            Text("Revoke")
                                .font(.system(size: 12, weight: .semibold))
                                .foregroundColor(Theme.danger)
                                .padding(.horizontal, 9)
                                .padding(.vertical, 5)
                                .background(Theme.panel)
                                .overlay(
                                    RoundedRectangle(cornerRadius: 6, style: .continuous)
                                        .stroke(Theme.danger.opacity(0.35), lineWidth: 1)
                                )
                        }
                        .buttonStyle(.plain)
                    }
                    .padding(.vertical, 6)
                    .overlay(alignment: .bottom) {
                        Divider().background(Theme.line.opacity(0.7))
                    }
                }
            }
        }
        .padding(14)
        .background(Theme.panel)
        .overlay(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .stroke(Theme.line, lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
    }

    // MARK: Danger Zone

    private var dangerCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Delete Account")
                .font(.system(size: 15, weight: .bold))
                .foregroundColor(Theme.ink)

            Text("This is irreversible. Deleting the account also revokes every API key and ends every session.")
                .font(.system(size: 12.5))
                .foregroundColor(Theme.muted)

            Toggle(isOn: $confirmDeleteChecked) {
                Text("I understand this cannot be undone")
                    .font(.system(size: 12.5))
                    .foregroundColor(Theme.ink)
            }
            .tint(Theme.danger)

            Button {
                showDeleteConfirm = true
            } label: {
                HStack {
                    Spacer()
                    if isDeleting {
                        ProgressView()
                    } else {
                        Text("Delete Account")
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundColor(Theme.danger)
                    }
                    Spacer()
                }
                .padding(.vertical, 9)
                .background(Theme.dangerSoft)
                .overlay(
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .stroke(Theme.danger.opacity(0.35), lineWidth: 1)
                )
                .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
            }
            .buttonStyle(.plain)
            .disabled(!confirmDeleteChecked || isDeleting)
            .opacity(confirmDeleteChecked ? 1.0 : 0.5)
        }
        .padding(14)
        .background(Theme.panel)
        .overlay(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .stroke(Theme.line, lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
    }

    // MARK: Preferences & Treasury & Saved

    private var preferencesCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Preferences")
                .font(.system(size: 14, weight: .bold))
                .foregroundColor(Theme.ink)

            HStack(spacing: 8) {
                unitChip("Miles (mi)", selected: !appModel.useMetricUnits) {
                    appModel.setMetric(false)
                }
                unitChip("Kilometers (km)", selected: appModel.useMetricUnits) {
                    appModel.setMetric(true)
                }
            }
        }
        .padding(14)
        .background(Theme.panel)
        .overlay(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .stroke(Theme.line, lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
    }

    private func unitChip(_ title: String, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title)
                .font(.system(size: 12.5, weight: .semibold))
                .foregroundColor(selected ? Theme.accentInk : Theme.ink)
                .padding(.horizontal, 12)
                .padding(.vertical, 7)
                .background(selected ? Theme.accentSoft : Theme.panel)
                .overlay(
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .stroke(selected ? Theme.accentBorder : Theme.line2, lineWidth: 1)
                )
                .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
        }
        .buttonStyle(.plain)
    }

    private var treasuryCard: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("ATLS Treasury & Rewards Pool")
                .font(.system(size: 13.5, weight: .bold))
                .foregroundColor(Theme.ink)
            Text(APIClient.treasuryAddress)
                .font(.system(size: 11, design: .monospaced))
                .foregroundColor(Theme.muted)
                .textSelection(.enabled)
            Text("Native token: ATLS (ASA \(APIClient.atlsAssetId)). Payments & contributor rewards route here.")
                .font(.system(size: 12))
                .foregroundColor(Theme.muted)
            Button {
                UIPasteboard.general.string = APIClient.treasuryAddress
                statusBanner = "Treasury address copied."
            } label: {
                Text("Copy Treasury Address")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundColor(Theme.ink)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 5)
                    .background(Theme.cardBg)
                    .overlay(
                        RoundedRectangle(cornerRadius: 7, style: .continuous)
                            .stroke(Theme.line2, lineWidth: 1)
                    )
            }
            .buttonStyle(.plain)
            .padding(.top, 2)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(14)
        .background(Theme.panel)
        .overlay(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .stroke(Theme.line, lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
    }

    private var savedPlacesCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Saved Places (\(savedPlaces.count))")
                .font(.system(size: 14, weight: .bold))
                .foregroundColor(Theme.ink)

            ForEach(savedPlaces.prefix(12)) { place in
                Button {
                    dismiss()
                    onSelectPlace?(place)
                } label: {
                    HStack {
                        Circle()
                            .fill(CategoryStyle.color(for: place.categoryGroup ?? place.category))
                            .frame(width: 8, height: 8)
                        Text(place.name)
                            .font(.system(size: 13, weight: .medium))
                            .foregroundColor(Theme.ink)
                        Spacer()
                        Image(systemName: "chevron.right")
                            .font(.system(size: 11))
                            .foregroundColor(Theme.faint)
                    }
                    .padding(.vertical, 5)
                }
                .buttonStyle(.plain)
            }
        }
        .padding(14)
        .background(Theme.panel)
        .overlay(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .stroke(Theme.line, lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
    }

    private var menuCard: some View {
        VStack(spacing: 0) {
            Button {
                showAttributions = true
            } label: {
                HStack(spacing: 11) {
                    Image(systemName: "info.circle")
                        .foregroundColor(Theme.muted)
                    Text("Help & OpenStreetMap attributions")
                        .font(.system(size: 13.5, weight: .medium))
                        .foregroundColor(Theme.ink)
                    Spacer()
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 12)
            }
            .buttonStyle(.plain)

            Divider().background(Theme.line)

            Link(destination: URL(string: "https://github.com/cannotkenpute/datom-maps")!) {
                HStack(spacing: 11) {
                    Image(systemName: "chevron.left.forwardslash.chevron.right")
                        .foregroundColor(Theme.muted)
                    Text("datom.maps on GitHub")
                        .font(.system(size: 13.5, weight: .medium))
                        .foregroundColor(Theme.ink)
                    Spacer()
                    Image(systemName: "arrow.up.right")
                        .font(.system(size: 11))
                        .foregroundColor(Theme.faint)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 12)
            }
        }
        .background(Theme.panel)
        .overlay(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .stroke(Theme.line, lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
    }

    // MARK: Networking

    private func loadIfNeeded() async {
        guard authStore.isLoggedIn, let token = authStore.token else { return }
        isLoading = true
        defer { isLoading = false }
        errorMessage = nil
        do {
            account = try await client.me(token: token)
            keys = try await client.listKeys(token: token)
            if let addr = account?.address ?? authStore.address {
                await refreshBalances(address: addr)
            }
        } catch {
            errorMessage = (error as? ApiError)?.errorDescription ?? error.localizedDescription
        }
    }

    private func refreshBalances(address: String) async {
        if let bals = try? await client.fetchAlgoBalances(address: address) {
            liveBalances = bals
        }
    }

    private func connectPera() async {
        let addr = manualAddress.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        guard isValidAddressFormat(addr) else {
            errorMessage = "Enter a valid 58-character Algorand address."
            return
        }
        isConnecting = true
        defer { isConnecting = false }
        errorMessage = nil
        statusBanner = nil
        do {
            try await authStore.loginWithPera(address: addr)
            statusBanner = "Signed in with Pera Wallet."
            await loadIfNeeded()
        } catch {
            errorMessage = (error as? ApiError)?.errorDescription ?? error.localizedDescription
        }
    }

    private func requestNonce() async {
        isConnecting = true
        defer { isConnecting = false }
        errorMessage = nil
        statusBanner = nil
        do {
            let n = try await authStore.requestNonce(for: manualAddress)
            statusBanner = "Nonce issued (expires in \(n.expiresIn)s). Sign the message with your wallet and paste the signature below."
        } catch {
            errorMessage = (error as? ApiError)?.errorDescription ?? error.localizedDescription
        }
    }

    private func verifyPastedSignature(nonce: String) async {
        isConnecting = true
        defer { isConnecting = false }
        errorMessage = nil
        statusBanner = nil
        do {
            try await authStore.verifyManualSignature(
                address: manualAddress,
                signature: pastedSignature,
                nonce: nonce
            )
            pastedSignature = ""
            statusBanner = "Signed in."
            await loadIfNeeded()
        } catch {
            errorMessage = (error as? ApiError)?.errorDescription ?? error.localizedDescription
        }
    }

    private func createKey() async {
        guard let token = authStore.token else { return }
        isLoading = true
        defer { isLoading = false }
        errorMessage = nil
        do {
            let label = newKeyName.trimmingCharacters(in: .whitespacesAndNewlines)
            let key = try await client.createKey(name: label.isEmpty ? "default" : label, token: token)
            freshlyCreatedSecret = key.secret
            newKeyName = ""
            statusBanner = "Key created. Copy the secret now — it is shown only once."
            keys = try await client.listKeys(token: token)
        } catch {
            errorMessage = (error as? ApiError)?.errorDescription ?? error.localizedDescription
        }
    }

    private func revokeKey(_ key: APIKey) async {
        guard let token = authStore.token else { return }
        isLoading = true
        defer { isLoading = false }
        errorMessage = nil
        do {
            _ = try await client.revokeKey(id: key.id, token: token)
            statusBanner = "Key revoked."
            keys = try await client.listKeys(token: token)
        } catch {
            errorMessage = (error as? ApiError)?.errorDescription ?? error.localizedDescription
        }
    }

    private func deleteAccount() async {
        guard let token = authStore.token else { return }
        isDeleting = true
        defer { isDeleting = false }
        errorMessage = nil
        do {
            _ = try await client.deleteAccount(token: token)
            authStore.logout()
            resetState()
            statusBanner = "Account deleted."
        } catch {
            errorMessage = (error as? ApiError)?.errorDescription ?? error.localizedDescription
        }
    }

    private func resetState() {
        account = nil
        liveBalances = nil
        keys = []
        manualAddress = ""
        pastedSignature = ""
        freshlyCreatedSecret = nil
        confirmDeleteChecked = false
    }

    private func isValidAddressFormat(_ address: String) -> Bool {
        AuthStore.isValidAddress(address)
    }

    private func shortAddress(_ address: String) -> String {
        guard address.count > 16 else { return address }
        return "\(address.prefix(8))…\(address.suffix(6))"
    }
}
