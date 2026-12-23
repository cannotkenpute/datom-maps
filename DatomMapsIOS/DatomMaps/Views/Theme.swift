import SwiftUI

// MARK: - Theme: Color tokens, category groups, and shared view primitives.
//
// Single source of truth for the iOS 16 SwiftUI app's visual language.
// Everything here is public and reusable so any view can stay consistent
// with the tokens below instead of hard-coding hex values or SF Symbols.

/// App-wide color tokens. Extend with `public extension Color` accessors
/// so call sites read like `Color.accent` / `Color.ok` instead of raw hex.
public enum Theme {
    // MARK: Core palette

    /// Primary brand accent (a confident blue, #0a5cd1).
    public static let accent = Color(hex: 0x0a5cd1)

    /// Primary body text.
    public static let ink = Color(hex: 0x1c1c1e)

    /// Secondary / de-emphasized text.
    public static let muted = Color(hex: 0x8e8e93)

    /// Positive status (open places, success).
    public static let ok = Color(hex: 0x1e8e3e)

    /// Negative status (closed places, errors).
    public static let danger = Color(hex: 0xd93025)

    /// Standout/rating accent (reviews, favourites).
    public static let star = Color(hex: 0xf9a825)
}

// MARK: - Color(hex:) convenience

public extension Color {
    /// Build a `Color` from a 0xRRGGBB Int literal (alpha implicit 1.0).
    init(hex: UInt32) {
        self.init(
            .sRGB,
            red: Double((hex >> 16) & 0xff) / 255.0,
            green: Double((hex >> 8) & 0xff) / 255.0,
            blue: Double(hex & 0xff) / 255.0,
            opacity: 1.0
        )
    }
}

// MARK: - Category groups

/// A display group that maps a place's `category_group` string (from the API)
/// to a tint color and an SF Symbol for compact filters, legends and markers.
///
/// Unknown groups fall through to `default` so the UI never drops a place
/// for lacking a recognized group.
public enum CategoryStyle {
    /// Display group -> (tint color, SF Symbol name).
    ///
    /// Groups match the API's `category_group` values verbatim. The backend
    /// overlay may emit richer names (e.g. "Parks & Recreation", "Groceries &
    /// Markets"); those are deliberately *not* enumerated here — the task
    /// contract pins exactly these five groups plus a default.
    public static let mapping: [String: (color: Color, symbol: String)] = [
        "Food & Drink": (Theme.accent, "fork.knife"),
        "Shopping": (Color(hex: 0xe91e63), "bag"),
        "Health & Wellness": (Color(hex: 0x00b894), "cross.case"),
        "Arts & Entertainment": (Color(hex: 0x8e44ad), "paintpalette"),
        "Parks/Nature": (Color(hex: 0x27ae60), "leaf"),
    ]

    /// Fallback used when a `category_group` is nil, empty, or unrecognized.
    public static let fallback: (color: Color, symbol: String) =
        (Theme.muted, "mappin.circle.fill")

    /// The SF Symbol for a category group (falls back to `mappin.circle.fill`).
    public static func symbol(for group: String?) -> String {
        guard let group, !group.isEmpty else { return fallback.symbol }
        return mapping[group]?.symbol ?? fallback.symbol
    }

    /// The tint color for a category group.
    public static func color(for group: String?) -> Color {
        guard let group, !group.isEmpty else { return fallback.color }
        return mapping[group]?.color ?? fallback.color
    }
}

// MARK: - Status

/// A place's opening status, normalized from the API's `status` string.
///
/// The backend emits `"open"`, `"closed"`, plus `"opening_soon"` and
/// `"closing_soon"` (both treated as effectively open). Any unrecognized,
/// empty, or absent value is treated as closed for display, matching the
/// reference implementations on the desktop/mobile-core side.
public enum PlaceStatus {
    case open, closed

    /// Parse an API status string. Case-insensitive, underscore/space tolerant.
    public init(_ raw: String?) {
        switch (raw ?? "").lowercased() {
        case "open", "opening_now", "open now", "opening_soon", "closing_soon":
            self = .open
        default:
            self = .closed
        }
    }

    /// Human label for the badge.
    public var label: String {
        switch self {
        case .open: return "Open"
        case .closed: return "Closed"
        }
    }

    /// Badge tint color.
    public var color: Color {
        switch self {
        case .open: return Theme.ok
        case .closed: return Theme.danger
        }
    }

    /// True when the place is considered open (including "soon" variants).
    public var isOpen: Bool { self == .open }
}

// MARK: - StatusBadge

/// A compact pill that renders a place's open/closed status.
public struct StatusBadge: View {
    let status: PlaceStatus

    public init(_ status: PlaceStatus) {
        self.status = status
    }

    public init(_ rawStatus: String?) {
        self.init(PlaceStatus(rawStatus))
    }

    public var body: some View {
        Text(status.label)
            .font(.caption2.weight(.semibold))
            .padding(.horizontal, 9)
            .padding(.vertical, 3)
            .foregroundColor(status.color)
            .background(status.color.opacity(0.14))
            .clipShape(Capsule())
    }
}

// MARK: - InfoRow

/// A label/value row used in place detail cards.
public struct InfoRow: View {
    let label: String
    let value: String

    public init(label: String, value: String) {
        self.label = label
        self.value = value
    }

    public var body: some View {
        HStack(alignment: .firstTextBaseline) {
            Text(label)
                .font(.footnote.weight(.medium))
                .foregroundColor(Theme.muted)
                .frame(width: 92, alignment: .leading)
            Text(value)
                .font(.footnote)
                .foregroundColor(Theme.ink)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

// MARK: - AsyncPhoto

/// A remote photo thumbnail loaded asynchronously via `AsyncImage`,
/// with a stable placeholder, category-tinted background, and rounded
/// clipping. Falls back gracefully when the photo fails or is missing.
public struct AsyncPhoto: View {
    let url: URL?
    let tint: Color

    public init(url: URL?, tint: Color = Theme.muted) {
        self.url = url
        self.tint = tint
    }

    public init(_ urlString: String?, tint: Color = Theme.muted) {
        self.url = urlString.flatMap(URL.init(string:))
        self.tint = tint
    }

    public var body: some View {
        Group {
            if let url {
                AsyncImage(url: url) { phase in
                    switch phase {
                    case .success(let image):
                        image
                            .resizable()
                            .scaledToFill()
                    case .failure:
                        placeholder
                    case .empty:
                        placeholder.overlay(ProgressView().tint(.white.opacity(0.9)))
                    @unknown default:
                        placeholder
                    }
                }
            } else {
                placeholder
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .clipped()
        .background(tint.opacity(0.18))
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
    }

    private var placeholder: some View {
        Image(systemName: "photo")
            .resizable()
            .scaledToFit()
            .padding(14)
            .foregroundColor(tint)
    }
}
