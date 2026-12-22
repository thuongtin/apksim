import AppKit
import ManagerCore
import SwiftUI

@MainActor enum Style {
    static let body = NSFont.systemFont(ofSize: 14)
    static let number = NSFont.monospacedDigitSystemFont(ofSize: 14, weight: .regular)
    static let rowHeight: CGFloat = 32
    private static var symbols: [String: NSImage] = [:]

    static func symbol(_ name: String) -> NSImage? {
        if let image = symbols[name] { return image }
        let image = NSImage(systemSymbolName: name, accessibilityDescription: nil)?
            .withSymbolConfiguration(.init(pointSize: 13, weight: .regular))
        symbols[name] = image
        return image
    }
}

extension RunState {
    var symbol: String {
        switch self {
        case .running: "circle.fill"
        case .starting: "circle.dotted"
        case .queued: "clock"
        case .stopping: "circle.bottomhalf.filled"
        case .failed: "exclamationmark.triangle.fill"
        case .stopped: "circle"
        }
    }

    /// Color only for what is on or broken; the shape alone tells every state apart.
    var color: NSColor {
        switch self {
        case .running: .systemGreen
        case .failed: .systemRed
        case .stopped: .tertiaryLabelColor
        default: .secondaryLabelColor
        }
    }
}

@MainActor enum Format {
    private static let relative: RelativeDateTimeFormatter = {
        let f = RelativeDateTimeFormatter()
        f.locale = Locale(identifier: "vi_VN")
        return f
    }()

    static func ago(_ date: Date?) -> String {
        guard let date else { return "Chưa mở" }
        return relative.localizedString(for: min(date, Date()), relativeTo: Date())
    }

    static func uptime(_ since: Date?) -> String {
        let minutes = Int(Date().timeIntervalSince(since ?? Date()) / 60)
        return minutes < 1 ? "Vừa mở" : minutes < 60 ? "\(minutes) phút" : "\(minutes / 60) giờ \(minutes % 60) phút"
    }

    static func megabytes(_ mb: Double) -> String {
        0 < mb && mb < 1 ? "< 1 MB" : mb >= 1000 ? String(format: "%.1f GB", locale: Locale(identifier: "vi_VN"), mb / 1000) : "\(Int(mb.rounded())) MB"
    }

    static func date(_ date: Date) -> String {
        date.formatted(Date.FormatStyle(locale: Locale(identifier: "vi_VN")).day().month(.twoDigits).year().hour().minute())
    }
}

@MainActor extension Store {
    /// What the state column says next to the icon: a time, a place or a cause, and the state only while it is changing.
    func stateDetail(_ i: Instance) -> String {
        switch i.state {
        case .running: Format.uptime(i.lastOpened)
        case .queued: queuePosition(i.id).map { "Thứ \($0) trong hàng" } ?? ""
        case .starting, .stopping: i.state.title
        case .failed: i.fault?.title ?? ""
        case .stopped: i.blocked ? "Có proxy, chưa mở được" : Format.ago(i.lastOpened)
        }
    }

    func proxyName(_ i: Instance) -> String { i.proxyID.flatMap { catalog.proxies[$0]?.name } ?? "" }
    func categoryName(_ i: Instance) -> String { i.categoryID ?? "" }
}

struct StateIcon: View {
    let state: RunState

    var body: some View {
        Image(systemName: state.symbol)
            .foregroundStyle(Color(nsColor: state.color))
            .help(state.title)
            .accessibilityLabel(state.title)
    }
}

/// An icon button of one fixed size, named by its tooltip.
struct IconButton: View {
    let title: String
    let symbol: String
    var action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: symbol).font(.system(size: 15)).frame(width: 30, height: 26).contentShape(Rectangle())
        }
        .buttonStyle(.borderless)
        .help(title)
        .accessibilityLabel(title)
    }
}
