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
        VStack(alignment: .leading, spacing: Space.card) {
            Text(key == .tag ? "Thêm tag cho \(count) instance" : "Đổi category của \(count) instance")
                .font(.panelTitle)
            ChoiceField(store: store, key: key, selection: $values, multiple: key != .category, allowsNew: true,
                        allowsNone: true, focus: 1, submit: apply)
                .zIndex(1)
            Spacer(minLength: 0)
            HStack(spacing: Space.near) {
                Spacer()
                Button("Hủy", role: .cancel) { dismiss() }.keyboardShortcut(.cancelAction)
                Button("Áp dụng", action: apply)
                    .keyboardShortcut(.return, modifiers: .command)
                    .buttonStyle(.borderedProminent)
                    .disabled(!canApply)
            }
            .controlSize(.large)
        }
        .font(.main)
        .padding(Space.margin)
        .frame(width: 560, height: 390)
    }

    private var canApply: Bool { !values.isEmpty && !assign.left(store).isEmpty }

    private func apply() {
        guard canApply else { return }
        assign.apply(values, store)
        dismiss()
    }
}
