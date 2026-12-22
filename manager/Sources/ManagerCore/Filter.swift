import Foundation

/// The sidebar's selection.
public enum Scope: Hashable, Codable, Sendable {
    case all, running, failed, noProxy, sharedProxy, recent
    case category(String?)

    public static let smartLists: [Scope] = [.all, .running, .failed, .noProxy, .sharedProxy, .recent]

    public var title: String {
        switch self {
        case .all: "Tất cả"
        case .running: "Đang mở"
        case .failed: "Cần xử lý"
        case .noProxy: "Không có proxy"
        case .sharedProxy: "Proxy dùng trùng"
        case .recent: "Mở trong 24 giờ"
        case .category: "Category"
        }
    }

    public var symbol: String {
        switch self {
        case .all: "square.stack.3d.up"
        case .running: "play.circle"
        case .failed: "exclamationmark.triangle"
        case .noProxy: "network.slash"
        case .sharedProxy: "arrow.triangle.branch"
        case .recent: "clock"
        case .category(nil): "tray"
        case .category: "folder"
        }
    }
}

/// Instances that share each proxy, and the time "recent" is measured from.
public struct ScopeContext: Sendable {
    public var proxyUse: [String: Int]
    public var now: Date

    public init(_ instances: [Instance], now: Date = Date()) {
        proxyUse = Dictionary(instances.compactMap { $0.proxyID.map { ($0, 1) } }, uniquingKeysWith: +)
        self.now = now
    }
}

extension Scope {
    public func contains(_ i: Instance, _ context: ScopeContext) -> Bool {
        switch self {
        case .all: true
        case .running: [.running, .starting, .queued, .stopping].contains(i.state)
        case .failed: i.state == .failed
        case .noProxy: i.proxyID == nil
        case .sharedProxy: (i.proxyID.flatMap { context.proxyUse[$0] } ?? 0) > 1
        case .recent: i.lastOpened.map { context.now.timeIntervalSince($0) < 86_400 } ?? false
        case .category(let id): i.categoryID == id
        }
    }
}

/// The folded text free words are looked up in, kept per instance because folding is the slow part of a search.
public struct SearchIndex: Sendable {
    private var text: [String: String] = [:]

    public init() {}

    public mutating func forget(_ ids: some Sequence<String>) { for id in ids { text[id] = nil } }
    public mutating func forgetAll() { text = [:] }

    public mutating func text(of i: Instance, _ catalog: Catalog) -> String {
        if let known = text[i.id] { return known }
        let made = [i.name, catalog.apps[i.appID]?.name, i.appID, catalog.devices[i.deviceID]?.name, i.deviceID,
                    i.proxy?.name, i.categoryID, i.note, i.identity.serial, i.adbSerial, i.id]
            .compactMap { $0 }.joined(separator: "\n") + "\n" + i.tags.joined(separator: "\n")
        let folded = made.folded
        text[i.id] = folded
        return folded
    }
}

/// A query with its values resolved to ids, so testing an instance is a few set lookups.
public struct Filter: Sendable {
    struct Rule {
        var key: Key
        var ids: Set<String>
        var negated: Bool
    }

    let rules: [Rule]
    let words: [String]

    public init(_ query: Query, _ catalog: Catalog) {
        var rules: [Rule] = []
        for token in query.tokens where !token.values.isEmpty {
            let ids = token.values.reduce(into: Set<String>()) { $0.formUnion(catalog.resolve(token.key, $1)) }
            if token.key != .tag, !token.negated,
               let i = rules.firstIndex(where: { $0.key == token.key && !$0.negated }) {
                rules[i].ids.formUnion(ids)
            } else {
                rules.append(Rule(key: token.key, ids: ids, negated: token.negated))
            }
        }
        self.rules = rules
        words = query.text.folded.split(whereSeparator: \.isWhitespace).map(String.init)
    }

    public func matches(_ i: Instance, _ catalog: Catalog, _ index: inout SearchIndex) -> Bool {
        for rule in rules {
            let hit = switch rule.key {
            case .app: rule.ids.contains(i.appID)
            case .device: rule.ids.contains(i.deviceID)
            case .proxy: rule.ids.contains(i.proxyID ?? Catalog.none)
            case .state: rule.ids.contains(i.state.rawValue)
            case .category: rule.ids.contains(i.categoryID ?? Catalog.none)
            case .tag: i.tags.contains(where: rule.ids.contains)
            }
            if hit == rule.negated { return false }
        }
        guard !words.isEmpty else { return true }
        let text = index.text(of: i, catalog)
        return words.allSatisfy(text.contains)
    }
}

public enum SortField: String, CaseIterable, Codable, Sendable {
    case state, name, app, device, proxy, category, memory, data
}

public struct ListOrder: Hashable, Codable, Sendable {
    public var field: SortField
    public var ascending: Bool

    public init(_ field: SortField = .name, ascending: Bool = true) {
        self.field = field
        self.ascending = ascending
    }

    /// Ties fall back to the name, then the id, so equal rows keep their places when something else changes.
    public func sorted(_ list: [Instance], _ catalog: Catalog) -> [Instance] {
        func order(_ a: String, _ b: String) -> ComparisonResult { a.localizedStandardCompare(b) }
        func number<T: Comparable>(_ a: T, _ b: T) -> ComparisonResult {
            a == b ? .orderedSame : a < b ? .orderedAscending : .orderedDescending
        }
        let states = Dictionary(uniqueKeysWithValues: RunState.allCases.enumerated().map { ($1, $0) })
        let last = "\u{10FFFF}"  // no proxy, no category: after everything that has one
        return list.sorted { a, b in
            var r: ComparisonResult = switch field {
            case .name: .orderedSame
            case .state: number(states[a.state]!, states[b.state]!)
            case .app: a.appID == b.appID ? .orderedSame
                : order(catalog.apps[a.appID]?.name ?? "", catalog.apps[b.appID]?.name ?? "")
            case .device: a.deviceID == b.deviceID ? .orderedSame
                : order(catalog.devices[a.deviceID]?.name ?? "", catalog.devices[b.deviceID]?.name ?? "")
            case .proxy: a.proxyID == b.proxyID ? .orderedSame
                : order(a.proxy?.name ?? last, b.proxy?.name ?? last)
            case .category: a.categoryID == b.categoryID ? .orderedSame
                : order(a.categoryID ?? last, b.categoryID ?? last)
            case .memory: number(a.memoryMB, b.memoryMB)
            case .data: number(a.dataMB, b.dataMB)
            }
            if r == .orderedSame { r = order(a.name, b.name) }
            if r == .orderedSame { r = number(a.id, b.id) }
            return r == (ascending ? .orderedAscending : .orderedDescending)
        }
    }
}

/// How many instances each value would show: the numbers in the filter menus and the suggestions.
public struct Facets: Equatable, Sendable {
    public private(set) var counts: [Key: [String: Int]] = [:]

    public init() {}

    /// A key's own tokens do not narrow its counts, because another value of the same key widens the result. Tags are
    /// the exception: another `tag:` token narrows it.
    public init(_ instances: [Instance], _ query: Query, _ catalog: Catalog, _ index: inout SearchIndex) {
        let whole = Filter(query, catalog)
        let narrowed = instances.filter { whole.matches($0, catalog, &index) }
        for key in Key.allCases {
            var list = narrowed
            if key != .tag, query.tokens.contains(where: { $0.key == key && !$0.negated }) {
                let others = Query(tokens: query.tokens.filter { $0.key != key || $0.negated }, text: query.text)
                let filter = Filter(others, catalog)
                list = instances.filter { filter.matches($0, catalog, &index) }
            }
            var found: [String: Int] = [:]
            for i in list {
                switch key {
                case .app: found[i.appID, default: 0] += 1
                case .device: found[i.deviceID, default: 0] += 1
                case .proxy: found[i.proxyID ?? Catalog.none, default: 0] += 1
                case .state: found[i.state.rawValue, default: 0] += 1
                case .category: found[i.categoryID ?? Catalog.none, default: 0] += 1
                case .tag: for tag in i.tags { found[tag, default: 0] += 1 }
                }
            }
            counts[key] = found
        }
    }
}
