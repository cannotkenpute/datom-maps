import SwiftUI

// MARK: - AccountView

/// Account screen: connect via Pera Wallet (or manual address entry) when
/// logged out; account balances, API-key management and account deletion when
/// logged in.
struct AccountView: View {
    @EnvironmentObject var authStore: AuthStore
    @EnvironmentObject var client: APIClient

    // Logged-in state: account + balances + keys, refreshed from `me`.
    @State private var account: Account?
    @State private var keys: [APIKey] = []
    @State private var isLoading = false
    @State private var errorMessage: String?

    // Logged-out state (manual "Enter Address" fallback path).
    @State private var manualAddress: String = ""
    @State private var isConnecting = false

    // Key creation.
    @State private var newKeyName: String = ""
    @State private var showCreateKey = false
    @State private var freshlyCreatedSecret: String?

    // Delete-account confirmation.
    @State private var showDeleteConfirm = false
    @State private var isDeleting = false

    var body: some View {
        Group {
            if authStore.isLoggedIn {
                loggedInContent
            } else {
                loggedOutContent
            }
        }
        .navigationTitle("Account")
        .navigationBarTitleDisplayMode(.large)
        .task(id: authStore.isLoggedIn) {
            await loadIfNeeded()
        }
        .alert("Something went wrong", isPresented: errorAlertBinding) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(errorMessage ?? "An unknown error occurred.")
        }
    }

    // MARK: Logged out

    private var loggedOutContent: some View {
        Form {
            Section {
                VStack(alignment: .leading, spacing: 12) {
                    Label("Connect your Algorand wallet", systemImage: "person.badge.key")
                        .font(.headline)
                    Text("Sign in is self-custodied — your private key never leaves your wallet. Use Pera Wallet to sign a challenge message.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
                .padding(.vertical, 4)

                Button {
                    Task { await connectPera() }
                } label: {
                    HStack {
                        Spacer()
                        if isConnecting {
                            ProgressView()
                                .tint(.white)
                        } else {
                            Image(systemName: "link")
                            Text("Connect Pera")
                                .fontWeight(.semibold)
                        }
                        Spacer()
                    }
                }
                .buttonStyle(.borderedProminent)
                .disabled(isConnecting)
                .controlSize(.large)
            } footer: {
                Text("Opens Pera Wallet to sign in. Requires the Pera app to be installed.")
            }

            Section {
                TextField("58-character Algorand address", text: $manualAddress)
                    .textInputAutocapitalization(.characters)
                    .autocorrectionDisabled()
                    .font(.callout.monospaced())
                    .submitLabel(.done)

                Button {
                    Task { await connectManualAddress() }
                } label: {
                    Label("Use This Address", systemImage: "keyboard")
                }
                .disabled(!isValidAddressFormat(manualAddress) || isConnecting)
            } header: {
                Text("Enter Address")
            } footer: {
                Text("If you hold your key outside Pera, enter your address. You'll still sign a challenge with your wallet.")
            }
        }
    }

    // MARK: Logged in

    private var loggedInContent: some View {
        List {
            // Identity + balances.
            Section {
                if isLoading {
                    HStack {
                        Spacer()
                        ProgressView()
                        Spacer()
                    }
                    .padding(.vertical, 12)
                } else {
                    if let address = account?.address ?? authStore.address {
                        LabeledContent("Address") {
                            Text(shortAddress(address))
                                .font(.callout.monospaced())
                                .textSelection(.enabled)
                        }
                    }

                    if let balances = account?.balances {
                        if let atls = balances.atls {
                            LabeledContent("ATLS") {
                                Text(atls, format: .number.precision(.fractionLength(0...4)))
                                    .fontWeight(.semibold)
                            }
                        }
                        if let algo = balances.algo {
                            LabeledContent("ALGO") {
                                Text(algo, format: .number.precision(.fractionLength(0...4)))
                                    .fontWeight(.semibold)
                            }
                        }
                    }
                }
            } header: {
                Text("Account")
            } footer: {
                if let errorMessage {
                    Text(errorMessage).foregroundStyle(.red)
                }
            }

            // API keys.
            Section {
                if keys.isEmpty && !isLoading {
                    Text("No API keys yet.")
                        .foregroundStyle(.secondary)
                }
                ForEach(keys) { key in
                    keyRow(key)
                }
                Button {
                    newKeyName = ""
                    showCreateKey = true
                } label: {
                    Label("Create API Key", systemImage: "plus.circle")
                }
            } header: {
                Text("API Keys")
            } footer: {
                Text("Keys authenticate requests to the datom.maps API via the X-API-Key header. The secret is shown only once.")
            }
            .sheet(isPresented: $showCreateKey) {
                NavigationStack {
                    createKeyForm
                }
            }
            .alert("New API key created", isPresented: secretAlertBinding) {
                Button("Copy") {
                    UIPasteboard.general.string = freshlyCreatedSecret
                }
                Button("Done", role: .cancel) {}
            } message: {
                Text("Store this secret now — it will not be shown again.\n\n\(freshlyCreatedSecret ?? "")")
            }

            // Danger zone.
            Section {
                Button(role: .destructive) {
                    showDeleteConfirm = true
                } label: {
                    HStack {
                        Spacer()
                        if isDeleting {
                            ProgressView()
                        } else {
                            Label("Delete Account", systemImage: "trash")
                        }
                        Spacer()
                    }
                }
                .disabled(isDeleting)
            } footer: {
                Text("Permanently removes your account, its API keys and sessions.")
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
                Text("This permanently removes your account, its API keys and sessions. This cannot be undone.")
            }
        }
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button {
                    Task {
                        authStore.logout()
                        resetState()
                    }
                } label: {
                    Label("Sign Out", systemImage: "rectangle.portrait.and.arrow.right")
                }
            }
            ToolbarItem(placement: .navigationBarTrailing) {
                if isLoading {
                    ProgressView()
                } else {
                    Button {
                        Task { await loadIfNeeded() }
                    } label: {
                        Label("Refresh", systemImage: "arrow.clockwise")
                    }
                }
            }
        }
        .refreshable { await loadIfNeeded() }
    }

    // MARK: Create-key form

    private var createKeyForm: some View {
        Form {
            Section {
                TextField("Name (optional)", text: $newKeyName)
                    .submitLabel(.done)
            } footer: {
                Text("A label to help you recognise this key later.")
            }

            Section {
                Button {
                    Task { await createKey() }
                } label: {
                    Label("Create Key", systemImage: "key")
                }
                .disabled(isLoading)
            }
        }
        .navigationTitle("New API Key")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { showCreateKey = false }
            }
        }
        .interactiveDismissDisabled(isLoading)
    }

    // MARK: Rows

    private func keyRow(_ key: APIKey) -> some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text(key.name ?? "Untitled")
                    .font(.body)
                Text(key.prefix.map { "\($0)…" } ?? "dm_…")
                    .font(.caption.monospaced())
                    .foregroundStyle(.secondary)
            }
            Spacer()
            if key.lastUsedAt != nil {
                Text("used")
                    .font(.caption2)
                    .foregroundStyle(.tertiary)
            }
        }
        .swipeActions(edge: .trailing, allowsFullSwipe: true) {
            Button(role: .destructive) {
                Task { await revokeKey(key) }
            } label: {
                Label("Revoke", systemImage: "xmark.circle")
            }
        }
        .contextMenu {
            if let secret = key.secret {
                Button {
                    UIPasteboard.general.string = secret
                } label: {
                    Label("Copy Secret", systemImage: "doc.on.doc")
                }
            }
            Button(role: .destructive) {
                Task { await revokeKey(key) }
            } label: {
                Label("Revoke Key", systemImage: "xmark.circle")
            }
        }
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
        } catch {
            errorMessage = (error as? ApiError)?.errorDescription ?? error.localizedDescription
        }
    }

    private func connectPera() async {
        isConnecting = true
        defer { isConnecting = false }
        errorMessage = nil
        do {
            try await authStore.loginWithPera()
            await loadIfNeeded()
        } catch {
            errorMessage = (error as? ApiError)?.errorDescription ?? error.localizedDescription
        }
    }

    private func connectManualAddress() async {
        let address = manualAddress.trimmingCharacters(in: .whitespacesAndNewlines)
        guard isValidAddressFormat(address) else {
            errorMessage = "Enter a valid 58-character Algorand address."
            return
        }
        isConnecting = true
        defer { isConnecting = false }
        errorMessage = nil
        do {
            try await authStore.loginWithPera(address: address)
            await loadIfNeeded()
        } catch {
            errorMessage = (error as? ApiError)?.errorDescription ?? error.localizedDescription
        }
    }

    private func createKey() async {
        guard let token = authStore.token else { return }
        isLoading = true
        defer { isLoading = false }
        do {
            let key = try await client.createKey(name: newKeyName, token: token)
            showCreateKey = false
            freshlyCreatedSecret = key.secret
            keys = try await client.listKeys(token: token)
        } catch {
            errorMessage = (error as? ApiError)?.errorDescription ?? error.localizedDescription
        }
    }

    private func revokeKey(_ key: APIKey) async {
        guard let token = authStore.token else { return }
        isLoading = true
        defer { isLoading = false }
        do {
            try await client.revokeKey(id: key.id, token: token)
            keys = try await client.listKeys(token: token)
        } catch {
            errorMessage = (error as? ApiError)?.errorDescription ?? error.localizedDescription
        }
    }

    private func deleteAccount() async {
        guard let token = authStore.token else { return }
        isDeleting = true
        defer { isDeleting = false }
        do {
            try await client.deleteAccount(token: token)
            authStore.logout()
            resetState()
        } catch {
            errorMessage = (error as? ApiError)?.errorDescription ?? error.localizedDescription
        }
    }

    // MARK: Helpers

    private func resetState() {
        account = nil
        keys = []
        errorMessage = nil
        manualAddress = ""
        freshlyCreatedSecret = nil
    }

    /// 58-char base32 (A–Z, 2–7) Algorand address — mirrors the backend check.
    private func isValidAddressFormat(_ address: String) -> Bool {
        let trimmed = address.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.count == 58 else { return false }
        let allowed = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567")
        return trimmed.unicodeScalars.allSatisfy { allowed.contains($0) }
    }

    private func shortAddress(_ address: String) -> String {
        guard address.count > 12 else { return address }
        let start = address.prefix(8)
        let end = address.suffix(4)
        return "\(start)…\(end)"
    }

    // MARK: Alert bindings

    private var errorAlertBinding: Binding<Bool> {
        Binding(
            get: { errorMessage != nil },
            set: { if !$0 { errorMessage = nil } }
        )
    }

    private var secretAlertBinding: Binding<Bool> {
        Binding(
            get: { freshlyCreatedSecret != nil },
            set: { if !$0 { freshlyCreatedSecret = nil } }
        )
    }
}

// MARK: - Preview

struct AccountView_Previews: PreviewProvider {
    static var previews: some View {
        NavigationStack {
            AccountView()
        }
        .environmentObject(AuthStore.preview)
        .environmentObject(APIClient.preview)
    }
}
