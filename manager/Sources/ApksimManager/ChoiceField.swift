import ManagerCore
import SwiftUI

/// A form field that takes one or many of a key's values, with suggestions.
struct ChoiceField: View {
    let store: Store
    let key: Key
    @Binding var selection: [String]
    var multiple = true
    /// What is typed can be taken as it is: Return does when nothing matches it, and else its own row under the best match.
    var allowsNew = false
    /// Offers "Chưa xếp".
    var allowsNone = false
    var placeholder = ""
    /// In place of the key's own values.
    var offered: [Choice]?
    /// The list of rows is at least this wide.
    var listWidth: CGFloat = 260
    var visibleRows = 7
    var focus = 0
    /// Return with nothing typed and no row to take.
    var submit: () -> Void = {}

    @State private var text = ""

    /// The id of the row that takes what is typed.
    private static let new = "\u{0}new"

    private var typed: String { text.trimmingCharacters(in: .whitespaces) }

    private var choices: [Choice] { offered ?? store.catalog.choices[key] ?? [] }

    /// The one of these that is typed. The path of a file is taken letter by letter.
    private func typed(in names: [String]) -> String? {
        key == .app ? names.first { $0 == typed } : typed.name(in: names)
    }

    private var rows: [TokenField.Row] {
        let open = choices.filter { (allowsNone || $0.id != Catalog.none) && !selection.contains($0.id) }
        var rows = Completion.rank(open, text).map { TokenField.Row(id: $0.id, title: $0.title, detail: $0.detail, symbol: $0.symbol) }
        // Words that find apps are no file: under the best match, the arrows would take that row for the second app.
        let canBeNew = key != .app || rows.isEmpty || AppFiles.canBePath(typed)
        if allowsNew, canBeNew, !typed.isEmpty, typed(in: selection) == nil, typed(in: choices.map(\.title)) == nil {
            let title = key == .app ? "Dùng file \(typed)" : "Tạo \"\(typed)\""
            rows.insert(TokenField.Row(id: Self.new, title: title, symbol: "plus"), at: min(rows.count, 1))
        }
        return rows
    }

    var body: some View {
        TokenField(
            label: key.title, placeholder: placeholder,
            chips: selection.map { id in .init(id: id, title: choices.first { $0.id == id }?.title ?? id) },
            text: $text, rows: rows, visibleRows: visibleRows, listWidth: listWidth, focus: focus,
            accept: { id in
                add(id == Self.new ? typed : id)
            },
            remove: { id in selection.removeAll { $0 == id } },
            submit: {
                if typed.isEmpty { submit() } else if typed(in: selection) != nil { text = "" } else if allowsNew { add(typed) }
            })
    }

    private func add(_ value: String) {
        if multiple { selection.append(value) } else { selection = [value] }
        text = ""
    }
}
