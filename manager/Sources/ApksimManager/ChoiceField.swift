import ManagerCore
import SwiftUI

/// A form field that takes one or many of a key's values, with suggestions.
struct ChoiceField: View {
    let store: Store
    let key: Key
    @Binding var selection: [String]
    var multiple = true
    /// Tags: Return on a word no suggestion matches adds it.
    var allowsNew = false
    /// Offers "Chưa xếp".
    var allowsNone = false
    var placeholder = ""
    var visibleRows = 7
    var focus = 0

    @State private var text = ""

    private var choices: [Choice] { store.catalog.choices[key] ?? [] }

    private var rows: [TokenField.Row] {
        let open = choices.filter { (allowsNone || $0.id != Catalog.none) && !selection.contains($0.id) }
        return Completion.rank(open, text).map { TokenField.Row(id: $0.id, title: $0.title, detail: $0.detail, symbol: $0.symbol) }
    }

    var body: some View {
        TokenField(
            label: key.title, placeholder: placeholder,
            chips: selection.map { id in .init(id: id, title: choices.first { $0.id == id }?.title ?? id) },
            text: $text, rows: rows, visibleRows: visibleRows, focus: focus,
            accept: { id in
                if multiple { selection.append(id) } else { selection = [id] }
                text = ""
            },
            remove: { id in selection.removeAll { $0 == id } },
            submit: {
                let new = text.trimmingCharacters(in: .whitespaces)
                if allowsNew, !new.isEmpty, !selection.contains(new) {
                    if multiple { selection.append(new) } else { selection = [new] }
                    text = ""
                }
            })
    }
}
