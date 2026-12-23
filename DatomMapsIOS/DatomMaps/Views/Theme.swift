import SwiftUI
import UIKit

// MARK: - Theme: Exact Web CSS design tokens from http_server.clj (:root)

public enum Theme {
    // Core surfaces & text (matching Web :root variables)
    public static let bg = Color(hex: 0xf3f5f7)
    public static let panel = Color(hex: 0xffffff)
    public static let ink = Color(hex: 0x151a20)
    public static let muted = Color(hex: 0x5f6b78)
    public static let faint = Color(hex: 0x8b95a1)
    public static let line = Color(hex: 0xe2e7ec)
    public static let line2 = Color(hex: 0xd0d7de)
    public static let searchBg = Color(hex: 0xf1f3f5)
    public static let hoverBg = Color(hex: 0xf4f7fa)
    public static let cardBg = Color(hex: 0xf7f9fb)

    // Brand & semantic accents
    public static let accent = Color(hex: 0x0a5cd1)
    public static let accentSoft = Color(hex: 0xe7f0fd)
    public static let accentInk = Color(hex: 0x0a4cab)
    public static let accentBorder = Color(hex: 0xc9dcfa)
    public static let ok = Color(hex: 0x1a7f37)
    public static let okSoft = Color(hex: 0xe8f5ec)
    public static let danger = Color(hex: 0xc5221f)
    public static let dangerSoft = Color(hex: 0xfcecea)
    public static let star = Color(hex: 0xe0a01a)
    public static let darkSurface = Color(hex: 0x171b20)
    public static let communityGreen = Color(hex: 0x16a34a)
    public static let peraYellow = Color(hex: 0xffee55)
    public static let peraYellowBorder = Color(hex: 0xe5d22b)

    // Curated / Staff Picks gold tokens
    public static let curatedBg = Color(hex: 0xfff7e6)
    public static let curatedTagBg = Color(hex: 0xfff4dc)
    public static let curatedBorder = Color(hex: 0xf0c36b)
    public static let curatedInk = Color(hex: 0x7a4b00)
    public static let curatedSub = Color(hex: 0x8a6a1f)
    public static let curatedStar = Color(hex: 0xf0b429)
}

// MARK: - Color(hex:) convenience

public extension Color {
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

public extension UIColor {
    convenience init(hex: UInt32) {
        self.init(
            red: CGFloat((hex >> 16) & 0xff) / 255.0,
            green: CGFloat((hex >> 8) & 0xff) / 255.0,
            blue: CGFloat(hex & 0xff) / 255.0,
            alpha: 1.0
        )
    }
}

// MARK: - Category groups (exact Web poiColor() parity)

public enum CategoryStyle {
    public static let mapping: [String: (color: Color, symbol: String)] = [
        "Food & Drink": (Color(hex: 0xf97316), "fork.knife"),
        "Shopping": (Color(hex: 0x1a73e8), "bag"),
        "Health & Wellness": (Color(hex: 0xd93025), "cross.case"),
        "Arts & Entertainment": (Color(hex: 0x9333ea), "paintpalette"),
        "Parks/Nature": (Color(hex: 0x188038), "leaf"),
    ]

    public static let fallback: (color: Color, symbol: String) =
        (Color(hex: 0xea4335), "mappin.circle.fill")

    /// Exact hex color matching Web's `poiColor(cat)` in http_server.clj.
    public static func hex(for category: String?) -> UInt32 {
        let c = (category ?? "").lowercased()
        if c.contains("food") || c.contains("cafe") || c.contains("restaurant") || c.contains("drink") || c.contains("bar") || c.contains("bakery") {
            return 0xf97316
        }
        if c.contains("shop") || c.contains("market") || c.contains("grocer") || c.contains("store") || c.contains("retail") {
            return 0x1a73e8
        }
        if c.contains("park") || c.contains("nature") || c.contains("garden") {
            return 0x188038
        }
        if c.contains("health") || c.contains("doctor") || c.contains("hospital") || c.contains("clinic") || c.contains("pharmacy") || c.contains("dentist") {
            return 0xd93025
        }
        if c.contains("art") || c.contains("museum") || c.contains("entertain") {
            return 0x9333ea
        }
        return 0xea4335
    }

    public static func symbol(for group: String?) -> String {
        guard let group, !group.isEmpty else { return fallback.symbol }
        if let exact = mapping[group] { return exact.symbol }
        let c = group.lowercased()
        if c.contains("food") || c.contains("drink") || c.contains("cafe") || c.contains("restaurant") { return "fork.knife" }
        if c.contains("shop") || c.contains("market") || c.contains("grocer") { return "bag" }
        if c.contains("health") || c.contains("clinic") || c.contains("hospital") { return "cross.case" }
        if c.contains("art") || c.contains("museum") || c.contains("entertain") { return "paintpalette" }
        if c.contains("park") || c.contains("nature") { return "leaf" }
        return fallback.symbol
    }

    public static func color(for group: String?) -> Color {
        Color(hex: hex(for: group))
    }

    public static func uiColor(for group: String?) -> UIColor {
        UIColor(hex: hex(for: group))
    }
}

// MARK: - Status

public enum PlaceStatus {
    case open, closed

    public init(_ raw: String?) {
        switch (raw ?? "").lowercased() {
        case "open", "opening_now", "open now", "opening_soon", "closing_soon":
            self = .open
        default:
            self = .closed
        }
    }

    public var label: String {
        switch self {
        case .open: return "Open"
        case .closed: return "Hours vary"
        }
    }

    public var color: Color {
        switch self {
        case .open: return Theme.ok
        case .closed: return Theme.danger
        }
    }

    public var softBackground: Color {
        switch self {
        case .open: return Theme.okSoft
        case .closed: return Theme.dangerSoft
        }
    }

    public var isOpen: Bool { self == .open }
}

// MARK: - StatusBadge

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
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .foregroundColor(status.color)
            .background(status.softBackground)
            .clipShape(Capsule())
    }
}

// MARK: - InfoRow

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
                        placeholder.overlay(ProgressView().tint(Theme.muted))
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
        .background(Color(hex: 0xe8edf2))
        .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
    }

    private var placeholder: some View {
        Image(systemName: "photo")
            .resizable()
            .scaledToFit()
            .padding(18)
            .foregroundColor(Theme.faint)
    }
}

// MARK: - Distance & Duration Formatting

enum Formatters {
    static func distance(_ meters: Double, metric: Bool = false) -> String {
        if metric {
            if meters >= 1000 {
                return String(format: "%.2f km", meters / 1000.0)
            }
            return "\(Int(meters.rounded())) m"
        }
        return String(format: "%.2f mi", meters / 1609.344)
    }

    static func duration(_ seconds: Double) -> String {
        let mins = max(1, Int((seconds / 60.0).rounded()))
        if mins >= 60 {
            return "\(mins / 60) hr \(mins % 60) min"
        }
        return "\(mins) min"
    }
}
