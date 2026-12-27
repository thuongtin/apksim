import AppKit
import ManagerCore
import SwiftUI

/// The gaps between things, in points, on a grid of 4. Every screen takes its gaps from here.
enum Space {
    /// A label and its field, a heading and what is under it, two lines about one thing.
    static let tight: CGFloat = 4
    /// Controls side by side, an icon and its words.
    static let near: CGFloat = 8
    /// Things of one group, one under the other.
    static let item: CGFloat = 12
    /// Inside a card, and under the last thing of a page.
    static let card: CGFloat = 16
    /// Between groups.
    static let group: CGFloat = 20
    /// From the edge of a window, a panel or a sheet to what is in it. An always shown scroll bar fits in it.
    static let margin: CGFloat = 20
}

/// The sizes of things. What is of one kind is of one size on every screen.
enum Size {
    /// A button, a field and a set of tabs: what macOS gives a large control.
    static let control: CGFloat = 28
    /// A line of a list. In the sidebar the system adds the rest of it.
    static let row: CGFloat = 32, sidebarRow: CGFloat = 24
    /// A line of a list with a second line of words.
    static let tallRow: CGFloat = 44
    /// A name and its value.
    static let fact: CGFloat = 28
    static let heading: CGFloat = 24
    /// Every icon stands in the middle of a square of this side, so the words after it begin in one place, and those at
    /// the end of a line have one axis.
    static let icon: CGFloat = 20
    /// How big a symbol is drawn in that square.
    static let symbol: CGFloat = 14
    /// The small sign of a state, in the middle of a narrower square, beside words of its own size.
    static let mark: CGFloat = 14, markSymbol: CGFloat = 11
    /// The names of facts, whose values begin in one place.
    static let factName: CGFloat = 120
    static let controlRadius: CGFloat = 6, cardRadius: CGFloat = 10, sheetRadius: CGFloat = 16
}

extension Font {
    /// The name of a panel, a sheet, or what is selected.
    static let panelTitle = Font.system(size: 18, weight: .semibold)
    /// What an empty page says, and a drop.
    static let pageMessage = Font.system(size: 17, weight: .medium)
    /// Over a group.
    static let groupTitle = Font.system(size: 13, weight: .semibold)
    /// Over a field.
    static let fieldLabel = Font.system(size: 13, weight: .medium)
    static let main = Font.system(size: 14)
    /// Beside or under the main words.
    static let detail = Font.system(size: 13)
    /// Explains a control.
    static let note = Font.system(size: 12)
}

@MainActor enum Style {
    static let body = NSFont.systemFont(ofSize: 14)
    static let number = NSFont.monospacedDigitSystemFont(ofSize: 14, weight: .regular)
    /// The screen of a device that is on.
    static let liveScreen = NSColor(srgbRed: 0.17, green: 0.2, blue: 0.26, alpha: 1)
    private static var symbols: [String: NSImage] = [:]

    static func symbol(_ name: String) -> NSImage? {
        if let image = symbols[name] ?? icon(name) { return image }
        let image = NSImage(systemSymbolName: name, accessibilityDescription: nil)?
            .withSymbolConfiguration(.init(pointSize: Size.symbol, weight: .regular))
        symbols[name] = image
        return image
    }

    private static var icons: [String: NSImage] = [:]

    /// Keeps an app's icon and answers the name to show it by, or nil when it is not a picture. It is drawn once, as large as the desk shows it:
    /// an adaptive icon is an SVG, which a list would draw again for each row.
    static func keep(_ icon: AppFile.Icon) -> String? {
        let name = "icon \(icons.count)"
        return keep(icon.data, as: name) ? name : nil
    }

    private static func keep(_ data: Data, as name: String) -> Bool {
        guard let picture = NSImage(data: data), picture.size.width > 0, picture.size.height > 0,
              let bitmap = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: 192, pixelsHigh: 192, bitsPerSample: 8, samplesPerPixel: 4,
                                            hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0),
              let context = NSGraphicsContext(bitmapImageRep: bitmap) else { return false }
        let scale = 192 / max(picture.size.width, picture.size.height)
        let size = NSSize(width: picture.size.width * scale, height: picture.size.height * scale)
        NSGraphicsContext.saveGraphicsState()
        NSGraphicsContext.current = context
        context.imageInterpolation = .high
        // As a launcher shows them: a store's icon is often a plain square.
        NSBezierPath(roundedRect: NSRect(x: 0, y: 0, width: 192, height: 192), xRadius: 42, yRadius: 42).addClip()
        picture.draw(in: NSRect(x: (192 - size.width) / 2, y: (192 - size.height) / 2, width: size.width, height: size.height))
        NSGraphicsContext.restoreGraphicsState()
        let image = NSImage(size: NSSize(width: Size.icon, height: Size.icon))
        image.addRepresentation(bitmap)
        (icons[name], symbols[name]) = (image, image)
        return true
    }

    /// An app's icon by the name `keep` gave it, or by the path of the picture in apksim's library, which is read when it is
    /// first shown: a form that opens with hundreds of APKs draws the few in sight.
    static func icon(_ name: String) -> NSImage? {
        if let image = icons[name] { return image }
        guard name.hasPrefix("/") else { return nil }
        if FileManager.default.contents(atPath: name).map({ keep($0, as: name) }) != true { icons[name] = symbol("app") }
        return icons[name]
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

    /// Which backups go: the five oldest with their dates, the others as a number.
    static func replaced(_ question: Question) -> String {
        let list = question.backups, all = question.going.count
        let named = list.sorted { $0.backup! < $1.backup! }.prefix(5).map { "\(question.name($0)): \(date($0.backup!))" }
        let each = question.going.allSatisfy(\.isEmulator) ? "máy ảo" : "instance"
        return "Mỗi \(each) chỉ giữ một bản sao lưu. Bản đang có sẽ bị thay, không lấy lại được:\n"
            + named.joined(separator: "\n") + (list.count > 5 ? "\nvà \(list.count - 5) bản khác" : "")
            + (all > list.count ? "\n\(all - list.count) \(each) còn lại chưa có bản sao lưu nào." : "")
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

extension Image {
    /// A symbol in the square every icon has. Symbols differ in width and height; the square does not.
    func inIconSquare(_ size: CGFloat = Size.symbol, weight: Font.Weight = .regular) -> some View {
        font(.system(size: size, weight: weight)).frame(width: Size.icon, height: Size.icon)
    }
}

/// The box of a field and of the controls in the toolbar.
struct ControlBox: ViewModifier {
    var isFocused = false, isShown = true

    func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: Size.controlRadius)
        content
            .background(.quaternary.opacity(isShown ? 0.5 : 0), in: shape)
            .overlay(shape.strokeBorder(isFocused ? AnyShapeStyle(Color.accentColor) : AnyShapeStyle(.quaternary)).opacity(isShown ? 1 : 0))
    }
}

/// A text field of the same height and box as the one with chips, which the system's own is not.
struct BoxFieldStyle: TextFieldStyle {
    var isFocused = false

    func _body(configuration: TextField<_Label>) -> some View {
        configuration
            .textFieldStyle(.plain)
            .font(.main)
            .padding(.horizontal, Space.near)
            .padding(.vertical, 5)
            .frame(minHeight: Size.control)
            .modifier(ControlBox(isFocused: isFocused))
    }
}

/// A symbol, or an app's icon, at the start of a row.
struct RowSymbol: View {
    let name: String

    var body: some View {
        if let icon = Style.icon(name) {
            Image(nsImage: icon).resizable().interpolation(.high).frame(width: Size.icon, height: Size.icon)
        } else {
            Image(systemName: name).inIconSquare().foregroundStyle(.secondary)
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

/// An icon button of one fixed size, named by its tooltip. At the end of a line its icon is on the axis of the others there.
struct IconButton: View {
    let title: String
    let symbol: String
    var action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: symbol).inIconSquare()
                .frame(width: Size.control, height: Size.control).contentShape(Rectangle())
        }
        .buttonStyle(.borderless)
        .padding(.horizontal, (Size.icon - Size.control) / 2)
        .help(title)
        .accessibilityLabel(title)
    }
}

/// A button in a box of the toolbar: lit while it is on, pressed or under the pointer.
struct BoxButtonStyle: ButtonStyle {
    var isOn = false
    @State private var isUnder = false

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .foregroundStyle(isOn ? .primary : .secondary)
            .background(Color.primary.opacity(configuration.isPressed ? 0.2 : isOn ? 0.14 : isUnder ? 0.07 : 0),
                        in: RoundedRectangle(cornerRadius: Size.controlRadius))
            .onHover { isUnder = $0 }
    }
}

/// One of a few, side by side. The system's segmented control rounds its width by itself, so that it ends up to a point
/// before or after the fields around it; to VoiceOver it still is one.
struct Tabs<Value: Hashable>: View {
    var label: String
    @Binding var selection: Value
    var values: [(value: Value, title: String)]

    var body: some View {
        HStack(spacing: 0) {
            ForEach(values, id: \.value) { value, title in
                Button { selection = value } label: {
                    Text(title)
                        .fixedSize()
                        .padding(.horizontal, Space.tight)
                        .frame(maxWidth: .infinity, minHeight: Size.control)
                        .contentShape(Rectangle())
                }
                .buttonStyle(BoxButtonStyle(isOn: value == selection))
            }
        }
        .font(.detail)
        .modifier(ControlBox())
        .accessibilityRepresentation {
            Picker(label, selection: $selection) { ForEach(values, id: \.value) { Text($0.title).tag($0.value) } }
                .pickerStyle(.segmented)
        }
    }
}
