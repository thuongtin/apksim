import ManagerCore
import SwiftUI

/// Changes the category or tags of the instances it was opened for.
struct AssignSheet: View {
    let store: Store
    let assign: Interface.Assign
    @Environment(\.dismiss) private var dismiss
    @State private var values: [String] = []

    var body: some View {
        let key = assign.key, count = assign.left(store).count
        return VStack(alignment: .leading, spacing: 14) {
            Text(key == .tag ? "Thêm tag cho \(count) instance" : "Đổi category của \(count) instance")
                .font(.system(size: 17, weight: .semibold))
            ChoiceField(store: store, key: key, selection: $values, multiple: key != .category, allowsNew: true,
                        allowsNone: true, focus: 1)
                .zIndex(1)
            Spacer(minLength: 0)
            HStack {
                Spacer()
                Button("Hủy", role: .cancel) { dismiss() }.keyboardShortcut(.cancelAction)
                Button("Áp dụng") {
                    assign.apply(values, store)
                    dismiss()
                }
                .keyboardShortcut(.return, modifiers: .command)
                .buttonStyle(.borderedProminent)
                .disabled(values.isEmpty || count == 0)
            }
            .controlSize(.large)
        }
        .font(.system(size: 14))
        .padding(20)
        .frame(width: 560, height: 390)
    }
}
