import ManagerCore
import SwiftUI

/// A form field that takes one or many of a key's values, with suggestions.
struct ChoiceField: View {
    let store: Store
    let key: Key
    @Binding var selection: [String]
    var multiple = true
    /// What is typed can be taken as it is: Return does when nothing matches it, and else its own row under the best match,
    /// or above a best match that differs from it only in accents.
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
    /// The list closes once a row is taken, as the App field's always does.
    var closesOnTake = false
    /// Each new number closes the list and drops what was typed: the value came from somewhere else.
    var close = 0
    /// Return with nothing typed and no row to take.
    var submit: () -> Void = {}

    @State private var text = ""

    /// The id of the row that takes what is typed, and of the one that says it is chosen already.
    private static let new = "\u{0}new", kept = "\u{0}kept"

    private var typed: String { Self.typed(text) }

    private static func typed(_ text: String) -> String { text.trimmingCharacters(in: .whitespaces) }

    private var choices: [Choice] { offered ?? store.catalog.choices[key] ?? [] }

    /// The one of these that is typed. The path of a file is taken letter by letter.
    private func own(_ typed: String, in names: [String]) -> String? {
        key == .app ? names.first { $0 == typed } : typed.name(in: names)
    }

    /// As it would be written: a no-break space is a space by then, and a zero width space is gone.
    private func isNone(_ typed: String) -> Bool { key == .category && typed.label(Labels.longestCategory).namesNoCategory }

    /// The list's rows with `text` in the field.
    func rows(_ text: String) -> [TokenField.Row] {
        let typed = Self.typed(text)
        let open = choices.filter { (allowsNone || $0.id != Catalog.none) && !selection.contains($0.id) }
        var rows = Completion.rank(open, text).map { TokenField.Row(id: $0.id, title: $0.title, detail: $0.detail, symbol: $0.symbol) }
        guard allowsNew, !typed.isEmpty else { return rows }
        // Its own name before one that differs only in accents, which ranks the same.
        if let own = own(typed, in: open.map(\.title)), let at = rows.firstIndex(where: { $0.title == own }) {
            rows.insert(rows.remove(at: at), at: 0)
        }
        // Another accent is another name ("Ma", "Mã"): Return straight after typing must not take it for what was typed.
        // The row of having none ("Chưa xếp") is no name of that kind.
        let accented = key != .app && rows.first.map {
            $0.id != Catalog.none && $0.title.folded == typed.folded && own(typed, in: [$0.title]) == nil
        } == true
        // Words that find apps are no file: under the best match, the arrows would take that row for the second app.
        let canBeNew = key != .app || rows.isEmpty || AppFiles.canBePath(typed)
        if let chosen = own(typed, in: selection) {
            let name = choices.first { $0.id == chosen }?.title ?? chosen
            if accented { rows.insert(TokenField.Row(id: Self.kept, title: "Đã chọn \"\(name)\"", symbol: "checkmark"), at: 0) }
        } else if canBeNew, !isNone(typed), own(typed, in: choices.map(\.title)) == nil {
            let title = key == .app ? "Dùng file \(typed)" : "Tạo \"\(typed)\""
            rows.insert(TokenField.Row(id: Self.new, title: title, symbol: "plus"), at: accented ? 0 : min(rows.count, 1))
        }
        return rows
    }

    var body: some View {
        TokenField(
            label: key.title, placeholder: placeholder,
            chips: selection.map { id in .init(id: id, title: choices.first { $0.id == id }?.title ?? id) },
            text: $text, rows: rows(text), visibleRows: visibleRows, listWidth: listWidth, focus: focus,
            closesOnTake: closesOnTake || key == .app, close: close,
            accept: { id in
                if id == Self.kept { text = "" } else { add(id == Self.new ? typed : id) }
            },
            remove: { id in selection.removeAll { $0 == id } },
            submit: {
                if typed.isEmpty { submit() } else if own(typed, in: selection) != nil || isNone(typed) { text = "" } else if allowsNew { add(typed) }
            })
        // Left in the field, words that filtered the list would be taken by Return for the path of a file.
        .onChange(of: close) { text = "" }
    }

    private func add(_ value: String) {
        if multiple { selection.append(value) } else { selection = [value] }
        text = ""
    }
}
