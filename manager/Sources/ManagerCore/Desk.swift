import Foundation

/// The failures somebody has seen enough of: each of those is on the shelf, still marked, until something else happens to it.
public struct Dismissals: Equatable, Sendable {
    /// Which failure was dismissed, by the instance.
    public var marks: [String: String]

    public init(_ marks: [String: String] = [:]) { self.marks = marks }

    /// Only a closed one: an Android that is on keeps its screen, with its Stop button.
    public static func offers(_ i: Instance) -> Bool { i.didNotOpen && !i.state.isOpen }

    public func covers(_ i: Instance) -> Bool { Self.offers(i) && marks[i.id] == Self.mark(i) }

    public mutating func dismiss(_ i: Instance) {
        if Self.offers(i) { marks[i.id] = Self.mark(i) }
    }

    /// Lets go of those that are not in that failure any more, so that the next one is shown even if it reads the same.
    public mutating func forget(_ instances: [Instance]) {
        for i in instances where marks[i.id] != nil && !covers(i) { marks[i.id] = nil }
    }

    /// With when it was opened, which tells two runs that ended alike apart while nothing watched.
    private static func mark(_ i: Instance) -> String {
        "\(i.lastOpened?.timeIntervalSince1970 ?? 0) \(i.fault?.exitCode ?? -1) \(i.fault?.title ?? "")"
    }
}

/// What the desk, the window's first view, is laid out from: the apps that are on stand side by side as screens, the others
/// wait on a shelf under them.
public struct Desk: Equatable, Sendable {
    /// On the way, on, or broken: each has a screen. In the library's order, so that none jumps when another changes.
    public var screens: [Instance]
    /// The closed ones, by name.
    public var shelf: [Instance]

    public init(_ instances: [Instance], dismissed: Dismissals = Dismissals(), name: (Instance) -> String) {
        let isShelved = { (i: Instance) in i.mark == .stopped || dismissed.covers(i) }
        screens = instances.filter { !isShelved($0) }
        shelf = instances.filter(isShelved)
            .map { (name($0), $0) }
            .sorted { $0.0.localizedStandardCompare($1.0) == .orderedAscending }
            .map(\.1)
    }

    /// A later click of a double-click lands on whatever slid under the pointer, so it does nothing: only when a click
    /// of the same run really did something, so that one the window never got does not swallow the next.
    public static func repeats(clickCount: Int, at time: TimeInterval, actedAt: TimeInterval?, interval: TimeInterval) -> Bool {
        guard clickCount > 1, let actedAt else { return false }
        return time - actedAt <= interval * Double(clickCount - 1)
    }

    public enum Move: Sendable { case left, right, up, down }

    /// The one the arrow keys go to from `id`: screens are one line, the shelf under them has `columns` to a line.
    public func next(from id: String, _ move: Move, columns: Int) -> String? {
        let columns = max(columns, 1)
        if let at = screens.firstIndex(where: { $0.id == id }) {
            switch move {
            case .left: return screens[max(at - 1, 0)].id
            case .right: return screens[min(at + 1, screens.count - 1)].id
            case .up: return id
            case .down: return shelf.first?.id ?? id
            }
        }
        guard let at = shelf.firstIndex(where: { $0.id == id }) else { return (screens.first ?? shelf.first)?.id }
        switch move {
        case .left: return shelf[max(at - 1, 0)].id
        case .right: return shelf[min(at + 1, shelf.count - 1)].id
        case .up: return at >= columns ? shelf[at - columns].id : screens.first?.id ?? id
        case .down:
            // Into a last line that is shorter, its end.
            let lastLine = (shelf.count - 1) / columns
            return at / columns < lastLine ? shelf[min(at + columns, shelf.count - 1)].id : id
        }
    }

    /// The names that are shown without their number: "Clipbox 001" says "Clipbox" while it is the only one of its app.
    /// Only the name the form gave it; a name somebody chose stays, and nothing is saved.
    public static func shortNames(_ instances: [Instance], _ apps: [String: AppInfo]) -> [String: String] {
        let count = Dictionary(instances.map { ($0.appID, 1) }, uniquingKeysWith: +)
        var short: [String: String] = [:]
        for i in instances where count[i.appID] == 1 {
            guard let app = apps[i.appID] else { continue }
            if let name = [app.name, app.alias].first(where: { !$0.isEmpty && i.name == "\($0) 001" }) { short[i.id] = name }
        }
        return short
    }

    /// The pixels of a device given as a size, as apksim takes one (Device.java): `WxH[@density]` or `WxHpx@Ndpi`.
    public static func size(of device: String) -> (width: Int, height: Int)? {
        guard let match = device.wholeMatch(of: /([0-9]+)x([0-9]+)(@[0-9.]+|px@[0-9.]+dpi)?/),
              let width = Int(match.1), let height = Int(match.2), width > 0, height > 0 else { return nil }
        return (width, height)
    }

    /// A screen of a device `width` by `height`, as large as fits in the room given.
    public static func screen(width: Int, height: Int, within room: (width: Double, height: Double)) -> (width: Double, height: Double) {
        let aspect = width > 0 && height > 0 ? Double(width) / Double(height) : 0.46
        let tall = min(room.height, room.width / aspect)
        return ((tall * aspect).rounded(.down), tall.rounded(.down))
    }
}
