import ManagerCore
import SwiftUI

/// Another device for a closed instance, chosen as when it is made.
struct DeviceSheet: View {
    let store: Store
    let instance: Instance
    @Environment(\.dismiss) private var dismiss
    /// One at most: the newest choice takes the place of the one before.
    @State private var chosen: [String] = []
    @State private var text = ""
    /// The line of the device list the keyboard is on.
    @State private var highlighted: Int?

    var body: some View {
        VStack(alignment: .leading, spacing: Space.item) {
            Text("Đổi kiểu máy của \(store.shownName(instance))").font(.panelTitle)
            Text("Đang dùng: \(store.deviceName(instance.deviceID))").foregroundStyle(.secondary)
            field.zIndex(1)
            DevicePicker(store: store, browser: store.browser, chosen: one, highlighted: highlighted, isSingle: true)
            Text("Dữ liệu app được giữ nguyên, nhưng app có thể coi đây là máy mới và yêu cầu đăng nhập lại.")
                .fixedSize(horizontal: false, vertical: true)
            HStack(spacing: Space.near) {
                if !isClosed { Text("Instance đang mở, hãy dừng trước").foregroundStyle(Color(nsColor: .systemRed)) }
                Spacer()
                Button("Hủy", role: .cancel) { dismiss() }.keyboardShortcut(.cancelAction)
                Button("Lưu", action: save)
                    .keyboardShortcut(.return, modifiers: .command)
                    .buttonStyle(.borderedProminent)
                    .disabled(!canSave)
            }
            .controlSize(.large)
        }
        .font(.main)
        .padding(Space.margin)
        .frame(width: 820, height: 600)
        .onAppear { store.browser.open() }
        .onChange(of: text) { store.browser.search.text = text }
    }

    private var one: Binding<[String]> { Binding { chosen } set: { chosen = Array($0.suffix(1)) } }

    private var field: some View {
        let items = store.browser.results.items
        return TokenField(
            label: "Thiết bị", placeholder: "Tìm theo hãng, tên, mã model, codename",
            chips: chosen.map { .init(id: $0, title: store.deviceName($0)) },
            text: $text, rows: items.map { .init(id: $0.id, title: $0.title) }, preselects: !text.isEmpty, focus: 1,
            elsewhere: { highlighted = $0.highlighted }, opened: {},
            accept: { id in
                guard store.browser.isCurrent, let item = items.first(where: { $0.id == id }), item.refusal == nil else { return }
                var now = chosen
                DevicePicker.toggle(item, item.id(typed: text), &now, store)
                one.wrappedValue = now
                text = ""
            },
            remove: { _ in chosen = [] })
    }

    private var isClosed: Bool { store.byID[instance.id]?.canChangeDevice == true }

    private var canSave: Bool { isClosed && chosen.first.map { $0 != store.byID[instance.id]?.deviceID } == true }

    private func save() {
        guard canSave, let device = chosen.first else { return }
        store.changeDevice(instance.id, device)
        dismiss()
    }
}
