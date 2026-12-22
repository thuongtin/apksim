import Foundation

extension String {
    /// Lower case without diacritics, so "dien thoai" finds "Điện thoại". Foundation leaves "đ" alone.
    public var folded: String {
        folding(options: [.diacriticInsensitive, .caseInsensitive, .widthInsensitive], locale: nil)
            .replacingOccurrences(of: "đ", with: "d").replacingOccurrences(of: "Đ", with: "d")
    }
}

/// A field that can be filtered on: `app:`, `device:` and so on.
public enum Key: String, CaseIterable, Codable, Sendable {
    case app, device, proxy, state, tag, category

    public var title: String {
        switch self {
        case .app: "App"
        case .device: "Thiết bị"
        case .proxy: "Proxy"
        case .state: "Trạng thái"
        case .tag: "Tag"
        case .category: "Category"
        }
    }

    public var symbol: String {
        switch self {
        case .app: "square.grid.2x2"
        case .device: "iphone.gen3"
        case .proxy: "network"
        case .state: "circle.lefthalf.filled"
        case .tag: "tag"
        case .category: "folder"
        }
    }
}

/// One value a key, or a form field, can take.
public struct Choice: Identifiable, Hashable, Sendable {
    public var id: String
    public var title: String
    public var detail: String
    public var symbol: String
    public var folded: String
    public var aliases: [String]

    public init(id: String, title: String, detail: String = "", symbol: String = "", aliases: [String] = []) {
        self.id = id
        self.title = title
        self.detail = detail
        self.symbol = symbol
        self.folded = title.folded
        self.aliases = aliases.map(\.folded)
    }
}

/// Lookup tables and the values each key can take. Rebuilt when the library's reference data or tags change.
public struct Catalog: Sendable {
    /// The value for "has none": `proxy:none`, `category:none`.
    public static let none = ""

    public let apps: [String: AppInfo]
    public let devices: [String: DeviceProfile]
    public let proxies: [String: Proxy]
    public let categories: [String: Category]
    public let choices: [Key: [Choice]]

    public init(_ library: Library) {
        apps = Dictionary(library.apps.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        devices = Dictionary(library.devices.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        proxies = Dictionary(library.instances.compactMap { $0.proxy.map { ($0.id, $0) } }, uniquingKeysWith: { a, _ in a })
        categories = Dictionary(library.categories.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        let tags = Set(library.instances.flatMap(\.tags)).sorted { $0.folded < $1.folded }
        choices = [
            .app: library.apps.map {
                Choice(id: $0.id, title: $0.name, detail: $0.id, symbol: $0.symbol, aliases: [$0.id])
            },
            .device: library.devices.map {
                Choice(id: $0.id, title: $0.name, detail: "\($0.width) x \($0.height)", symbol: $0.form.symbol,
                       aliases: [$0.id])
            },
            .proxy: proxies.values.sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }.map {
                Choice(id: $0.id, title: $0.name, detail: $0.scheme, symbol: "network", aliases: [$0.host])
            } + [Choice(id: Catalog.none, title: "Không proxy", symbol: "network.slash", aliases: ["none"])],
            .state: RunState.allCases.map {
                Choice(id: $0.rawValue, title: $0.title, symbol: Key.state.symbol, aliases: [$0.rawValue])
            },
            .tag: tags.map { Choice(id: $0, title: $0, symbol: Key.tag.symbol) },
            .category: library.categories.map { Choice(id: $0.id, title: $0.name, symbol: Key.category.symbol) }
                + [Choice(id: Catalog.none, title: "Chưa xếp", symbol: "tray", aliases: ["none"])],
        ]
    }

    /// The ids a typed value means: the choice with exactly that title or id, else that alias, else every title that
    /// contains it. So `device:"galaxy s25"` is one device and `device:galaxy` is every Galaxy.
    public func resolve(_ key: Key, _ value: String) -> Set<String> {
        let wanted = value.folded, all = choices[key] ?? []
        guard !wanted.isEmpty else { return [] }
        let exact = all.filter { $0.folded == wanted || $0.id.folded == wanted }
        if !exact.isEmpty { return Set(exact.map(\.id)) }
        let alias = all.filter { $0.aliases.contains(wanted) }
        if !alias.isEmpty { return Set(alias.map(\.id)) }
        return Set(all.filter { $0.folded.contains(wanted) }.map(\.id))
    }
}

extension DeviceProfile.Form {
    public var symbol: String {
        switch self {
        case .phone: "iphone.gen3"
        case .fold: "book"
        case .tablet: "ipad"
        case .desktop: "desktopcomputer"
        case .tv: "tv"
        case .watch: "applewatch"
        case .car: "car"
        }
    }
}
