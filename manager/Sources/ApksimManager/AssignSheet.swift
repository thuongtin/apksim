import ManagerCore
import SwiftUI

/// Changes the category or tags of every selected instance.
struct AssignSheet: View {
    let store: Store
    let key: Key
    @Environment(\.dismiss) private var dismiss
    @State private var values: [String] = []

    private var ids: Set<String> { store.selection }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text(key == .tag ? "Thêm tag cho \(ids.count) instance" : "Đổi category của \(ids.count) instance")
                .font(.system(size: 17, weight: .semibold))
            ChoiceField(store: store, key: key, selection: $values, multiple: key != .category, allowsNew: true,
                        allowsNone: true, focus: 1)
                .zIndex(1)
            Spacer(minLength: 0)
            HStack {
                Spacer()
                Button("Hủy", role: .cancel) { dismiss() }.keyboardShortcut(.cancelAction)
                Button("Áp dụng") {
                    switch key {
                    case .category: store.setCategory(ids, values.first.flatMap { $0 == Catalog.none ? nil : $0 })
                    default: store.addTags(ids, values)
                    }
                    dismiss()
                }
                .keyboardShortcut(.return, modifiers: .command)
                .buttonStyle(.borderedProminent)
                .disabled(values.isEmpty)
            }
            .controlSize(.large)
        }
        .font(.system(size: 14))
        .padding(20)
        .frame(width: 560, height: 390)
    }
}
