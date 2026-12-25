import Foundation

/// One line of the command palette.
public struct PaletteItem: Identifiable, Equatable, Sendable {
    public enum Group: Int, CaseIterable, Sendable { case selection, commands, places, instances, apks }

    public var id: String
    public var group: Group
    public var title: String
    public var detail: String
    public var symbol: String
    /// As it is shown, "⌘L".
    public var shortcut: String
    /// One that does not apply now is found, and says so, but is never run.
    public var isEnabled: Bool
    /// There before anything is typed.
    public var isSuggested: Bool
    let name: String
    /// What else it is found by.
    let also: String

    public init(id: String, group: Group, title: String, detail: String = "", symbol: String = "", shortcut: String = "",
                isEnabled: Bool = true, isSuggested: Bool = false, also: [String] = []) {
        self.id = id
        self.group = group
        self.title = title
        self.detail = detail
        self.symbol = symbol
        self.shortcut = shortcut
        self.isEnabled = isEnabled
        self.isSuggested = isSuggested
        name = title.folded
        self.also = also.map(\.folded).joined(separator: " ")
    }
}

public struct PaletteSection: Identifiable, Equatable, Sendable {
    public var group: PaletteItem.Group
    public var items: [PaletteItem]
    public var id: Int { group.rawValue }
}

public enum Palette {
    /// How well a line answers what was typed, 0 the best, nil not at all: the name itself, its start, the start of a word
    /// in it, every word typed at the start of some word, then anywhere.
    static func rank(_ item: PaletteItem, _ typed: String) -> Int? {
        if item.name == typed { return 0 }
        if item.name.hasPrefix(typed) { return 1 }
        if item.name.contains(" " + typed) { return 2 }
        let words = typed.split(separator: " "), known = (item.name + " " + item.also).split(separator: " ")
        if words.allSatisfy({ word in known.contains { $0.hasPrefix(word) } }) { return 3 }
        return item.name.contains(typed) ? 4 : nil
    }

    /// What is listed for what was typed, marks of Vietnamese or not. Nothing typed: what is suggested. Otherwise the group
    /// with the best line comes first, and in a group what can be run comes before what cannot.
    public static func find(_ items: [PaletteItem], _ typed: String, most: Int = 8) -> [PaletteSection] {
        let wanted = typed.folded.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        guard !wanted.isEmpty else {
            return PaletteItem.Group.allCases.compactMap { group in
                let items = items.filter { $0.group == group && $0.isSuggested && $0.isEnabled }
                return items.isEmpty ? nil : PaletteSection(group: group, items: items)
            }
        }
        var found: [PaletteItem.Group: [(rank: Int, item: PaletteItem)]] = [:]
        for item in items {
            if let rank = rank(item, wanted) { found[item.group, default: []].append((item.isEnabled ? rank : rank + 10, item)) }
        }
        return found.map { group, hits in
            // Sorting keeps no order among equals, so the place in the list decides those.
            let sorted = hits.enumerated().sorted { ($0.element.rank, $0.offset) < ($1.element.rank, $1.offset) }.map(\.element)
            return (best: sorted[0].rank, section: PaletteSection(group: group, items: sorted.prefix(most).map(\.item)))
        }
        .sorted { ($0.best, $0.section.id) < ($1.best, $1.section.id) }
        .map(\.section)
    }

    /// The line that Up (-1) or Down (1) goes to, around the ends and past what cannot be run. With `now` nil, the first or the last.
    public static func step(_ items: [PaletteItem], from now: String?, by step: Int) -> String? {
        let ids = items.filter(\.isEnabled).map(\.id)
        guard !ids.isEmpty else { return nil }
        guard let at = now.flatMap(ids.firstIndex(of:)) else { return step > 0 ? ids.first : ids.last }
        return ids[(at + step + ids.count) % ids.count]
    }
}
