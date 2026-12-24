import ManagerCore
import SwiftUI

/// One form for one instance or hundreds: everything it would create is listed before anything is.
struct BatchSheet: View {
    let store: Store
    @Environment(\.dismiss) private var dismiss
    @State private var spec: BatchSpec
    @State private var app: [String]
    @State private var category: [String] = []
    @State private var countText = "1"
    @State private var countTouched = false
    @State private var startsNow = false
    @State private var onlyProblems = false
    @State private var pane = Pane.devices
    @State private var deviceText = ""
    /// The line of the device list the keyboard is on.
    @State private var highlighted: Int?
    @State private var working = false
    /// Why apksim made none of them.
    @State private var refusal = ""

    private enum Pane: String, CaseIterable {
        case devices, preview

        var title: String { self == .devices ? "Thiết bị" : "Xem trước" }
    }

    init(store: Store, app: String? = nil) {
        self.store = store
        var spec = BatchSpec()
        spec.appID = app
        _spec = State(initialValue: spec)
        _app = State(initialValue: app.map { [$0] } ?? [])
    }

    var body: some View {
        let plan = BatchPlan(spec, store.library)
        VStack(spacing: 0) {
            HStack(alignment: .top, spacing: 0) {
                form.frame(width: 430)
                Divider()
                side(plan)
            }
            Divider()
            HStack(spacing: 14) {
                Toggle("Mở ngay sau khi tạo", isOn: $startsNow)
                Spacer()
                Button("Hủy", role: .cancel) { dismiss() }.keyboardShortcut(.cancelAction)
                Text(refusal).foregroundStyle(Color(nsColor: .systemRed)).lineLimit(2).textSelection(.enabled)
                Button(working ? "Đang tạo" : "Tạo \(plan.rows.count) instance") {
                    working = true
                    Task {
                        refusal = await store.create(spec, start: startsNow) ?? ""
                        working = false
                        if refusal.isEmpty { dismiss() }
                    }
                }
                .keyboardShortcut(.return, modifiers: .command)
                .buttonStyle(.borderedProminent)
                .disabled(!plan.canCreate || working)
            }
            .controlSize(.large)
            .padding(16)
        }
        .font(.system(size: 14))
        .frame(width: 1320, height: 780)
        .modifier(AppDrop(store: store) { app = [$0] })
        .onChange(of: app) {
            // What is typed instead of chosen is a file.
            if let typed = app.first, store.catalog.apps[typed] == nil {
                let path = (typed as NSString).expandingTildeInPath
                let isAPK = path.hasPrefix("/") && FileManager.default.isReadableFile(atPath: path)
                refusal = isAPK ? "" : "Không có file \(typed)"
                app = isAPK ? [store.addAPK(path)] : []
            }
            spec.appID = app.first
        }
        .onAppear { store.browser.open() }
        .onChange(of: deviceText) {
            store.browser.search.text = deviceText
            if !deviceText.isEmpty { pane = .devices }
        }
        .onChange(of: spec.emulator) { pane = spec.emulator ? .preview : .devices }
        .onChange(of: category) { spec.category = category.first }
        .onChange(of: countText) { spec.count = Int(countText) ?? 0 }
        .onChange(of: spec.deviceIDs) { if !countTouched { countText = "\(max(1, spec.deviceIDs.count))" } }
    }

    private var form: some View {
        VStack(alignment: .leading, spacing: 13) {
            Text("Tạo instance").font(.system(size: 20, weight: .semibold))
            field("App") {
                HStack(alignment: .top) {
                    ChoiceField(store: store, key: .app, selection: $app, multiple: false, allowsNew: true,
                                placeholder: "Chọn app, dán đường dẫn hoặc thả APK vào đây", focus: 1)
                    Button("Chọn APK...") { if let path = Interface.chooseAPK() { app = [store.addAPK(path)] } }
                }
            }
            .zIndex(9)
            field("Loại") {
                Picker("Loại", selection: $spec.emulator) {
                    Text("App trong apksim").tag(false)
                    Text(DeviceProfile.emulator.name).tag(true)
                }
                .labelsHidden()
                .pickerStyle(.segmented)
            }
            if spec.emulator {
                Text("Cỡ màn hình A56 (1080 x 2340). App chạy trong máy ảo Android của Google, nên hợp với app không mở được trong apksim. Mỗi máy cần khoảng 4,5 GB RAM và 5 đến 12 GB ổ đĩa, mỗi lúc mở được \(Fault.mostEmulators) máy. Điều khoản của app và đăng nhập do bạn tự làm trong cửa sổ máy ảo.")
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            } else {
                field("Thiết bị") {
                    deviceField
                }
                .zIndex(8)
            }
            field("Số lượng") {
                HStack(spacing: 8) {
                    TextField("Số lượng", text: Binding { countText } set: { text in
                        let digits = String(text.filter(\.isNumber).prefix(9))
                        if digits != countText { (countText, countTouched) = (digits, true) }
                    })
                    .labelsHidden()
                    .frame(width: 70)
                    Stepper("Số lượng", value: Binding { spec.count } set: { (countText, countTouched) = ("\($0)", true) },
                            in: 1...BatchPlan.most)
                        .labelsHidden()
                    if !spec.emulator { Text("chia lần lượt cho các thiết bị").foregroundStyle(.secondary) }
                }
            }
            if !spec.emulator {
                field("Vùng") {
                    Picker("Vùng", selection: $spec.region) { ForEach(Region.all) { Text($0.name).tag($0) } }.labelsHidden()
                }
            }
            field("Proxy") {
                Text("Chưa hỗ trợ: instance dùng mạng của Mac").foregroundStyle(.secondary)
            }
            field("Mẫu tên") {
                TextField("Mẫu tên", text: $spec.pattern).labelsHidden()
                HStack(spacing: 6) {
                    ForEach(NamePattern.fields, id: \.self) { name in
                        Button(name) { spec.pattern += (spec.pattern.isEmpty || spec.pattern.hasSuffix(" ") ? "" : " ") + name }
                            .buttonStyle(.link)
                            .font(.system(size: 13, design: .monospaced))
                    }
                }
            }
            field("Category") { ChoiceField(store: store, key: .category, selection: $category, multiple: false, allowsNew: true, visibleRows: 4) }
                .zIndex(6)
            field("Tag") {
                ChoiceField(store: store, key: .tag, selection: $spec.tags, allowsNew: true, visibleRows: 2)
            }
            .zIndex(5)
            if !spec.emulator {
                Toggle("Cho Android CLI/adb điều khiển", isOn: $spec.adb)
                    .help("Mọi tiến trình trên máy này điều khiển được instance khi nó đang mở")
            }
            Spacer(minLength: 0)
        }
        .textFieldStyle(.roundedBorder)
        .controlSize(.large)
        .padding(20)
    }

    /// Typed here, listed and chosen on the right: Up and Down move there, Return chooses and starts a new search.
    private var deviceField: some View {
        let items = store.browser.results.items
        return TokenField(
            label: "Thiết bị", placeholder: "Tìm theo hãng, tên, mã model, codename",
            chips: spec.deviceIDs.map { .init(id: $0, title: store.deviceName($0)) },
            text: $deviceText, rows: items.map { .init(id: $0.id, title: $0.title) }, preselects: !deviceText.isEmpty,
            elsewhere: { highlighted = $0.highlighted }, opened: { pane = .devices },
            accept: { id in
                guard store.browser.isCurrent, let item = items.first(where: { $0.id == id }), item.refusal == nil else { return }
                DevicePicker.toggle(item, item.id(typed: deviceText), &spec.deviceIDs, store)
                deviceText = ""
            },
            remove: { id in spec.deviceIDs.removeAll { $0 == id } })
    }

    private func field(_ title: String, @ViewBuilder _ content: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: 5) {
            Text(title).font(.system(size: 13, weight: .medium)).foregroundStyle(.secondary)
            content()
        }
    }

    private func side(_ plan: BatchPlan) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 18) {
                Picker("Bảng bên phải", selection: $pane) { ForEach(Pane.allCases, id: \.self) { Text($0.title).tag($0) } }
                    .labelsHidden()
                    .pickerStyle(.segmented)
                    .frame(width: 260)
                    .disabled(spec.emulator)
                Spacer()
                count(plan.blockingRows, "không tạo được", "xmark.octagon.fill", .systemRed)
                Toggle("Chỉ dòng có vấn đề", isOn: $onlyProblems).opacity(pane == .preview ? 1 : 0).disabled(pane != .preview)
            }
            .frame(height: 26)
            switch pane {
            case .devices: DevicePicker(store: store, browser: store.browser, chosen: $spec.deviceIDs, highlighted: highlighted)
            case .preview: preview(plan)
            }
            // Two lines are kept for messages about the whole form, so the table does not jump.
            VStack(alignment: .leading, spacing: 4) {
                ForEach(plan.issues) { issue in
                    Label(issue.message, systemImage: issue.severity == .blocking ? "xmark.octagon.fill" : "exclamationmark.triangle.fill")
                }
            }
            .foregroundStyle(.secondary)
            .frame(height: 42, alignment: .topLeading)
        }
        .padding(20)
    }

    private func preview(_ plan: BatchPlan) -> some View {
        Table(onlyProblems ? plan.rows.filter { !$0.issues.isEmpty } : plan.rows) {
            TableColumn("Tên") { Text($0.name) }.width(min: 150, ideal: 195)
            TableColumn("Thiết bị") { Text(store.deviceName($0.deviceID)) }.width(min: 110, ideal: 150)
            TableColumn("Vấn đề") { row in
                if let worst = row.issues.max(by: { $0.severity.rawValue < $1.severity.rawValue }) {
                    HStack(spacing: 6) {
                        Image(systemName: worst.severity == .blocking ? "xmark.octagon.fill" : "exclamationmark.triangle.fill")
                            .foregroundStyle(Color(nsColor: worst.severity == .blocking ? .systemRed : .systemYellow))
                            .accessibilityLabel(worst.severity == .blocking ? "Không tạo được" : "Cảnh báo")
                        Text(worst.message + (row.issues.count > 1 ? " (+\(row.issues.count - 1))" : ""))
                    }
                    .help(row.issues.map(\.message).joined(separator: "\n"))
                }
            }
            .width(min: 180, ideal: 325)
        }
        .overlay {
            if plan.rows.isEmpty { Text(spec.emulator ? "Chọn app để xem trước" : "Chọn app và thiết bị để xem trước").foregroundStyle(.secondary) }
        }
    }

    private func count(_ n: Int, _ title: String, _ symbol: String, _ color: NSColor) -> some View {
        HStack(spacing: 5) {
            Image(systemName: symbol).foregroundStyle(n == 0 ? Color.secondary : Color(nsColor: color))
            Text("\(n)").monospacedDigit()
        }
        .help("\(n) dòng \(title)")
        .accessibilityElement()
        .accessibilityLabel("\(n) dòng \(title)")
    }
}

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
