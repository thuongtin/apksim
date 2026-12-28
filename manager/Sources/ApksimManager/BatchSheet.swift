import ManagerCore
import SwiftUI

/// One form for one instance or hundreds, of one app or several: everything it would create is listed before anything is.
struct BatchSheet: View {
    let store: Store
    /// What it opens with.
    let dropped: [URL]
    /// And of the library, by path.
    let picked: [String]
    /// What the window under it has: the sheet is no larger, and what is longer than that scrolls.
    var room = Self.size
    private static let size = CGSize(width: 1320, height: 780)
    @Environment(\.dismiss) private var dismiss
    @State private var spec = BatchSpec()
    @State private var category: [String] = []
    @FocusState private var typing: Typed?
    @State private var countText = "1"
    @State private var countTouched = false
    @State private var startsNow = false
    @State private var onlyProblems = false
    @State private var pane = Pane.devices
    @State private var deviceText = ""
    /// The line of the device list the keyboard is on.
    @State private var highlighted: Int?
    @State private var working = false
    /// How many times files were handed over by the file panel, a drop or a path: each closes the list of apps.
    @State private var handed = 0
    /// Files whose apps are still being told apart.
    @State private var reading = 0
    /// Why apksim made none of them, or what of the files is no app.
    @State private var refusal = ""

    private enum Typed { case count, pattern }

    private enum Pane: String, CaseIterable {
        case devices, preview

        var title: String { self == .devices ? "Thiết bị" : "Xem trước" }
    }

    var body: some View {
        let plan = BatchPlan(spec, store.library, reserved: store.adder.reserved)
        VStack(spacing: 0) {
            HStack(alignment: .top, spacing: 0) {
                form.frame(width: 430)
                Divider()
                side(plan)
            }
            Divider()
            HStack(spacing: Space.near) {
                Toggle("Mở ngay sau khi tạo", isOn: $startsNow)
                Spacer()
                Button("Hủy", role: .cancel) { dismiss() }.keyboardShortcut(.cancelAction)
                if reading > 0 {
                    ProgressView().controlSize(.small)
                    Text("Đang đọc \(reading) file").foregroundStyle(.secondary)
                }
                // The line about the file above may say the same by now.
                Text(plan.issues.contains { refusal.contains($0.message) } ? "" : refusal).foregroundStyle(Color(nsColor: .systemRed)).lineLimit(2).textSelection(.enabled)
                Button(working ? "Đang tạo" : "Tạo \(plan.rows.count) instance") {
                    working = true
                    Task {
                        let why = await store.create(spec, start: startsNow)
                        (refusal, working) = (why ?? "", false)
                        if why == nil { dismiss() }
                    }
                }
                .keyboardShortcut(.return, modifiers: .command)
                .buttonStyle(.borderedProminent)
                .disabled(!plan.canCreate || working || reading > 0)
            }
            .controlSize(.large)
            .padding(.horizontal, Space.margin)
            .padding(.vertical, Space.item)
        }
        .font(.main)
        .frame(width: min(Self.size.width, room.width), height: min(Self.size.height, room.height))
        .modifier(AppDrop(take: read))
        .onChange(of: spec.appIDs) {
            // A build of the library that is not the newest instance's, or else a file somebody typed instead of choosing.
            let unknown = spec.appIDs.filter { store.catalog.apps[$0] == nil }, builds = store.builds(in: unknown)
            let typed = unknown.filter { !builds.contains($0) }
            if !unknown.isEmpty { spec.appIDs.removeAll(where: unknown.contains) }
            if !builds.isEmpty { store.pick(builds) }
            spec = store.listed(spec, adding: builds)
            guard !typed.isEmpty else { return }
            read(typed.map { URL(filePath: ($0 as NSString).expandingTildeInPath) })
        }
        .onAppear {
            store.browser.open()
            store.readBrokenAppsAgain()
            store.readLibrary()
            if !picked.isEmpty {
                store.pick(picked)
                spec = store.listed(spec, adding: picked)
            }
            read(dropped)
        }
        // An earlier job may make instances of a file that is chosen here, and any instance may go.
        .onChange(of: store.library.apps.map { [$0.id, $0.apk] }) { spec = store.listed(spec) }
        .onChange(of: deviceText) {
            store.browser.search.text = deviceText
            if !deviceText.isEmpty { pane = .devices }
        }
        .onChange(of: spec.emulator) { pane = spec.emulator ? .preview : .devices }
        .onChange(of: category) { spec.category = category.first }
        .onChange(of: countText) { spec.count = Int(countText) ?? 0 }
        .onChange(of: spec.deviceIDs) { if !countTouched { countText = "\(max(1, spec.deviceIDs.count))" } }
    }

    /// Adds the apps in these files to the form.
    private func read(_ urls: [URL]) {
        let files = AppFiles(urls)
        refusal = files.leftOut
        if !urls.isEmpty { handed += 1 }
        guard files.count > 0 else { return }
        reading += files.count
        Task {
            defer { reading -= files.count }
            do {
                let added = try await store.addApps(in: files)
                spec = store.listed(spec, adding: added)
            } catch {
                refusal = "Không đọc được các file: \(error.localizedDescription)"
            }
        }
    }

    /// It opened with the apps chosen.
    private var hasApps: Bool { !dropped.isEmpty || !picked.isEmpty }

    private var form: some View {
        VStack(alignment: .leading, spacing: 0) {
            // In one line with what stands over the list beside it.
            Text("Tạo instance").font(.panelTitle).frame(height: Size.control).padding([.horizontal, .top], Space.margin).padding(.bottom, Space.near)
            // Many apps and devices take several rows of chips each, which is more than the sheet's height.
            MarginScroll { fields.padding(.top, Space.tight) }.scrollBounceBehavior(.basedOnSize)
                .environment(\.listsStayInView, true)
        }
    }

    private var fields: some View {
        VStack(alignment: .leading, spacing: Space.item) {
            field("App") {
                HStack(alignment: .top, spacing: Space.near) {
                    ChoiceField(store: store, key: .app, selection: $spec.appIDs, allowsNew: true,
                                placeholder: "Chọn app, dán đường dẫn, thả APK", offered: store.picks, listWidth: 390,
                                focus: hasApps ? 0 : 1, close: handed)
                    Button("Chọn APK...") { read(Interface.chooseApps()) }
                }
            }
            .fieldOrder(9)
            field("Loại") {
                Tabs(label: "Loại", selection: $spec.emulator, values: [(false, "App trong apksim"), (true, DeviceProfile.emulator.name)])
            }
            if spec.emulator {
                Text("Cỡ màn hình A56 (1080 x 2340). App chạy trong máy ảo Android của Google, nên hợp với app không mở được trong apksim. Mỗi máy cần khoảng 4,5 GB RAM và 5 đến 12 GB ổ đĩa, mỗi lúc mở được \(Fault.mostEmulators) máy. Điều khoản của app và đăng nhập do bạn tự làm trong cửa sổ máy ảo.")
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            } else {
                field("Thiết bị") {
                    deviceField
                }
                .fieldOrder(8)
            }
            field("Số lượng") {
                HStack(spacing: Space.near) {
                    TextField("Số lượng", text: Binding { countText } set: { text in
                        let digits = String(text.filter(\.isNumber).prefix(9))
                        if digits != countText { (countText, countTouched) = (digits, true) }
                    })
                    .labelsHidden()
                    .focused($typing, equals: .count)
                    .textFieldStyle(BoxFieldStyle(isFocused: typing == .count))
                    .frame(width: 72)
                    Stepper("Số lượng", value: Binding { spec.count } set: { (countText, countTouched) = ("\($0)", true) },
                            in: 1...max(1, BatchPlan.most / max(1, spec.appIDs.count)))
                        .labelsHidden()
                    Text([spec.appIDs.count > 1 ? "mỗi app" : nil, spec.emulator ? nil : "chia lần lượt cho các thiết bị"]
                        .compactMap(\.self).joined(separator: ", ")).foregroundStyle(.secondary)
                }
            }
            if !spec.emulator {
                field("Vùng") {
                    Picker("Vùng", selection: $spec.region) { ForEach(Region.all) { Text($0.name).tag($0) } }.labelsHidden()
                }
            }
            HStack(alignment: .firstTextBaseline, spacing: Space.item) {
                title("Proxy")
                Text("Chưa hỗ trợ: instance dùng mạng của Mac").foregroundStyle(.secondary)
            }
            field("Mẫu tên") {
                TextField("Mẫu tên", text: $spec.pattern).labelsHidden()
                    .focused($typing, equals: .pattern)
                    .textFieldStyle(BoxFieldStyle(isFocused: typing == .pattern))
                HStack(spacing: Space.near) {
                    ForEach(NamePattern.fields, id: \.self) { name in
                        Button(name) { spec.pattern += (spec.pattern.isEmpty || spec.pattern.hasSuffix(" ") ? "" : " ") + name }
                            .buttonStyle(.link)
                            .font(.system(size: 13, design: .monospaced))
                    }
                }
            }
            field("Category") { ChoiceField(store: store, key: .category, selection: $category, multiple: false, allowsNew: true, visibleRows: 4,
                                           closesOnTake: true) }
                .fieldOrder(6)
            field("Tag") {
                ChoiceField(store: store, key: .tag, selection: $spec.tags, allowsNew: true, visibleRows: 2)
            }
            .fieldOrder(5)
            if !spec.emulator {
                Toggle("Cho Android CLI/adb điều khiển", isOn: $spec.adb)
                    .help("Mọi tiến trình trên máy này điều khiển được instance khi nó đang mở")
            }
        }
        .controlSize(.large)
    }

    /// Typed here, listed and chosen on the right: Up and Down move there, Return chooses and starts a new search.
    private var deviceField: some View {
        let items = store.browser.results.items
        return TokenField(
            label: "Thiết bị", placeholder: "Tìm theo hãng, tên, mã model, codename",
            chips: spec.deviceIDs.map { .init(id: $0, title: store.deviceName($0)) },
            text: $deviceText, rows: items.map { .init(id: $0.id, title: $0.title) }, preselects: !deviceText.isEmpty,
            // With the apps dropped, the devices are what is left to choose.
            focus: hasApps ? 1 : 0,
            elsewhere: { highlighted = $0.highlighted }, opened: { pane = .devices },
            accept: { id in
                guard store.browser.isCurrent, let item = items.first(where: { $0.id == id }), item.refusal == nil else { return }
                DevicePicker.toggle(item, item.id(typed: deviceText), &spec.deviceIDs, store)
                deviceText = ""
            },
            remove: { id in spec.deviceIDs.removeAll { $0 == id } })
    }

    private func field(_ title: String, @ViewBuilder _ content: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: Space.tight) {
            self.title(title)
            content()
        }
    }

    private func title(_ text: String) -> some View {
        Text(text).font(.fieldLabel).foregroundStyle(.secondary)
    }

    private func side(_ plan: BatchPlan) -> some View {
        VStack(alignment: .leading, spacing: Space.item) {
            HStack(spacing: Space.card) {
                Tabs(label: "Bảng bên phải", selection: $pane, values: Pane.allCases.map { ($0, $0.title) })
                    .frame(width: 260)
                    .disabled(spec.emulator)
                Spacer()
                Toggle("Chỉ dòng có vấn đề", isOn: $onlyProblems).opacity(pane == .preview ? 1 : 0).disabled(pane != .preview)
                count(plan.blockingRows, "không tạo được", "xmark.octagon.fill", .systemRed)
            }
            .controlSize(.large)
            .frame(height: Size.control)
            switch pane {
            case .devices: DevicePicker(store: store, browser: store.browser, chosen: $spec.deviceIDs, highlighted: highlighted)
            case .preview: preview(plan)
            }
            // Two lines are kept for messages about the whole form, so the table does not jump.
            VStack(alignment: .leading, spacing: Space.tight) {
                ForEach(plan.issues) { issue in
                    Label(issue.message, systemImage: issue.severity == .blocking ? "xmark.octagon.fill" : "exclamationmark.triangle.fill")
                }
            }
            .foregroundStyle(.secondary)
            .frame(height: 42, alignment: .topLeading)
        }
        .padding([.horizontal, .top], Space.margin)
        .padding(.bottom, Space.near)
    }

    private func preview(_ plan: BatchPlan) -> some View {
        // With the version: two builds of one app may be chosen.
        let titles = Dictionary(store.picks.map { ($0.id, $0.title) }) { first, _ in first }
        return Table(onlyProblems ? plan.rows.filter { !$0.issues.isEmpty } : plan.rows) {
            TableColumn("Tên") { Text($0.name) }.width(min: 150, ideal: 195)
            if spec.appIDs.count > 1 {
                TableColumn("App") { Text(titles[$0.appID] ?? store.catalog.apps[$0.appID]?.name ?? "") }.width(min: 110, ideal: 150)
            }
            TableColumn("Thiết bị") { Text(store.deviceName($0.deviceID)) }.width(min: 110, ideal: 150)
            TableColumn("Vấn đề") { row in
                if let worst = row.issues.max(by: { $0.severity.rawValue < $1.severity.rawValue }) {
                    HStack(spacing: Space.near) {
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
        HStack(spacing: Space.tight) {
            Image(systemName: symbol).foregroundStyle(n == 0 ? Color.secondary : Color(nsColor: color))
            Text("\(n)").monospacedDigit()
        }
        .help("\(n) dòng \(title)")
        .accessibilityElement()
        .accessibilityLabel("\(n) dòng \(title)")
    }
}
