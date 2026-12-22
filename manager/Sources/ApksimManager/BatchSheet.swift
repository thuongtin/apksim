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
    @State private var working = false
    /// Why apksim made none of them.
    @State private var refusal = ""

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
                preview(plan)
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
            field("Thiết bị") {
                ChoiceField(store: store, key: .device, selection: $spec.deviceIDs, placeholder: "Chọn một hoặc nhiều")
            }
            .zIndex(8)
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
                    Text("chia lần lượt cho các thiết bị").foregroundStyle(.secondary)
                }
            }
            field("Vùng") {
                Picker("Vùng", selection: $spec.region) { ForEach(Region.all) { Text($0.name).tag($0) } }.labelsHidden()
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
            Toggle("Cho Android CLI/adb điều khiển", isOn: $spec.adb)
                .help("Mọi tiến trình trên máy này điều khiển được instance khi nó đang mở")
            Spacer(minLength: 0)
        }
        .textFieldStyle(.roundedBorder)
        .controlSize(.large)
        .padding(20)
    }

    private func field(_ title: String, @ViewBuilder _ content: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: 5) {
            Text(title).font(.system(size: 13, weight: .medium)).foregroundStyle(.secondary)
            content()
        }
    }

    private func preview(_ plan: BatchPlan) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 18) {
                Text("Xem trước").font(.system(size: 16, weight: .semibold))
                Spacer()
                count(plan.blockingRows, "không tạo được", "xmark.octagon.fill", .systemRed)
                Toggle("Chỉ dòng có vấn đề", isOn: $onlyProblems)
            }
            .frame(height: 26)
            Table(onlyProblems ? plan.rows.filter { !$0.issues.isEmpty } : plan.rows) {
                TableColumn("Tên") { Text($0.name) }.width(min: 150, ideal: 195)
                TableColumn("Thiết bị") { Text(store.catalog.devices[$0.deviceID]?.name ?? "") }.width(min: 110, ideal: 150)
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
                if plan.rows.isEmpty { Text("Chọn app và thiết bị để xem trước").foregroundStyle(.secondary) }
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
