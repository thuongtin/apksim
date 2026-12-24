import AppKit
import ManagerCore
import SwiftUI

@MainActor enum Style {
    static let body = NSFont.systemFont(ofSize: 14)
    static let number = NSFont.monospacedDigitSystemFont(ofSize: 14, weight: .regular)
    static let rowHeight: CGFloat = 32
    /// The screen of a device that is on.
    static let liveScreen = NSColor(srgbRed: 0.17, green: 0.2, blue: 0.26, alpha: 1)
    private static var symbols: [String: NSImage] = [:]

    static func symbol(_ name: String) -> NSImage? {
        if let image = symbols[name] { return image }
        let image = NSImage(systemSymbolName: name, accessibilityDescription: nil)?
            .withSymbolConfiguration(.init(pointSize: 13, weight: .regular))
        symbols[name] = image
        return image
    }

    private static var icons: [String: NSImage] = [:]

    /// Keeps an app's icon and answers the name to show it by, or nil when it is not a picture. It is drawn once, small:
    /// an adaptive icon is an SVG, which a list would draw again for each row.
    static func keep(_ icon: AppFile.Icon) -> String? {
        guard let picture = NSImage(data: icon.data), picture.size.width > 0, picture.size.height > 0,
              let bitmap = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: 96, pixelsHigh: 96, bitsPerSample: 8, samplesPerPixel: 4,
                                            hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0),
              let context = NSGraphicsContext(bitmapImageRep: bitmap) else { return nil }
        let scale = 96 / max(picture.size.width, picture.size.height)
        let size = NSSize(width: picture.size.width * scale, height: picture.size.height * scale)
        NSGraphicsContext.saveGraphicsState()
        NSGraphicsContext.current = context
        context.imageInterpolation = .high
        // As a launcher shows them: a store's icon is often a plain square.
        NSBezierPath(roundedRect: NSRect(x: 0, y: 0, width: 96, height: 96), xRadius: 21, yRadius: 21).addClip()
        picture.draw(in: NSRect(x: (96 - size.width) / 2, y: (96 - size.height) / 2, width: size.width, height: size.height))
        NSGraphicsContext.restoreGraphicsState()
        let image = NSImage(size: NSSize(width: 18, height: 18)), name = "icon \(icons.count)"
        image.addRepresentation(bitmap)
        (icons[name], symbols[name]) = (image, image)
        return name
    }

    /// An app's icon by the name `keep` gave it.
    static func icon(_ name: String) -> NSImage? { icons[name] }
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

    /// Which backups go: the five oldest with their dates, the others as a number.
    static func replaced(_ question: Question) -> String {
        let list = question.backups, all = question.going.count
        let named = list.sorted { $0.backup! < $1.backup! }.prefix(5).map { "\(question.name($0)): \(date($0.backup!))" }
        return "Mỗi máy ảo chỉ giữ một bản sao lưu. Bản đang có sẽ bị thay, không lấy lại được:\n"
            + named.joined(separator: "\n") + (list.count > 5 ? "\nvà \(list.count - 5) bản khác" : "")
            + (all > list.count ? "\n\(all - list.count) máy còn lại chưa có bản sao lưu nào." : "")
    }

    static func date(_ date: Date) -> String {
        date.formatted(Date.FormatStyle(locale: Locale(identifier: "vi_VN")).day().month(.twoDigits).year().hour().minute())
    }
}

@MainActor extension Store {
    /// What the state column says next to the icon: a time, a place or a cause, and the state only while it is changing.
    func stateDetail(_ i: Instance) -> String {
        switch i.state {
        case .running: i.stage?.title ?? Format.uptime(i.lastOpened)
        case .queued: queuePosition(i.id).map { $0 == 1 && isShortOfMemory ? "Chờ RAM trống" : "Thứ \($0) trong hàng" } ?? ""
        case .starting: i.stage?.title ?? i.state.title
        case .stopping: i.state.title
        case .failed: i.fault?.title ?? ""
        case .stopped: i.stage?.title ?? (i.blocked ? "Có proxy, chưa mở được" : Format.ago(i.lastOpened))
        }
    }

    func proxyName(_ i: Instance) -> String { i.proxyID.flatMap { catalog.proxies[$0]?.name } ?? "" }
    func categoryName(_ i: Instance) -> String { i.categoryID ?? "" }
}

/// A symbol, or an app's icon, at the start of a row.
struct RowSymbol: View {
    let name: String

    var body: some View {
        if let icon = Style.icon(name) {
            Image(nsImage: icon).resizable().interpolation(.high).frame(width: 20, height: 20)
        } else {
            Image(systemName: name).frame(width: 20).foregroundStyle(.secondary)
        }
    }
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
