import ManagerCore
import SwiftUI

struct DetailView: View {
    let store: Store
    @Bindable var interface: Interface

    var body: some View {
        let list = store.selected()
        if let i = list.first, list.count == 1 {
            VStack(alignment: .leading, spacing: 14) {
                Text(i.name).font(.system(size: 19, weight: .semibold)).lineLimit(1).textSelection(.enabled)
                StatusBlock(store: store, interface: interface, instance: i)
                Picker("Mục", selection: $interface.tab) {
                    ForEach(Interface.DetailTab.allCases, id: \.self) { Text($0.title).tag($0) }
                }
                .labelsHidden()
                .pickerStyle(.segmented)
                // A log is read from its end, and followed there.
                ScrollView {
                    tab(i).frame(maxWidth: .infinity, alignment: .topLeading).padding(.bottom, 16)
                }
                .defaultScrollAnchor(interface.tab == .log ? .bottom : .top)
                .defaultScrollAnchor(.top, for: .alignment)
                .id(interface.tab)
            }
            .font(.system(size: 14))
            .padding([.horizontal, .top], 16)
            .id(i.id)
        } else {
            Text(list.isEmpty ? "Chọn một instance để xem chi tiết" : "\(list.count) instance đã chọn")
                .font(.system(size: 14))
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    @ViewBuilder private func tab(_ i: Instance) -> some View {
        switch interface.tab {
        case .overview: OverviewTab(store: store, instance: i)
        case .device: DeviceTab(store: store, instance: i)
        case .proxy: ProxyTab(store: store, instance: i)
        case .snapshots: BackupTab(store: store, interface: interface, instance: i)
        case .log: LogTab(instance: i)
        }
    }
}

/// The same height in every state: an icon, what is going on, why, and the one thing to do next.
struct StatusBlock: View {
    let store: Store
    let interface: Interface
    let instance: Instance

    var body: some View {
        let i = instance, failed = i.state == .failed
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: i.state.symbol).font(.system(size: 18)).foregroundStyle(Color(nsColor: i.state.color)).frame(width: 24)
            VStack(alignment: .leading, spacing: 4) {
                Text(i.fault?.title ?? (i.blocked && !i.state.isOpen ? "Có proxy, chưa mở được" : i.state.title)).font(.system(size: 15, weight: .semibold))
                Text(why(i))
                    .font(.system(size: 13))
                    .foregroundStyle(.secondary)
                    .lineLimit(3)
                    .fixedSize(horizontal: false, vertical: true)
                    .help(why(i))
            }
            Spacer(minLength: 0)
            action(i)
        }
        .padding(12)
        .frame(height: 98, alignment: .top)
        .background(failed ? Color(nsColor: .systemRed).opacity(0.16) : Color.primary.opacity(0.05), in: RoundedRectangle(cornerRadius: 10))
        .overlay(RoundedRectangle(cornerRadius: 10).strokeBorder(failed ? Color(nsColor: .systemRed).opacity(0.6) : .clear))
    }

    private func why(_ i: Instance) -> String {
        if let fault = i.fault { return [fault.explanation, fault.detail.map { CoreWords.said($0, of: i.id) }].compactMap { $0 }.joined(separator: " ") }
        if i.blocked && !i.state.isOpen {
            return "apksim chưa hỗ trợ proxy. Instance này không được mở bằng mạng trực tiếp của Mac."
        }
        return store.stateDetail(i)
    }

    @ViewBuilder private func action(_ i: Instance) -> some View {
        VStack(alignment: .trailing, spacing: 6) {
            if i.canStop || i.state == .stopping {
                Button("Dừng") { store.stop([i.id]) }.disabled(!i.canStop)
            } else {
                Button("Mở") { store.start([i.id]) }.disabled(!i.canOpen)
            }
            if i.state == .running { Button("Hiện cửa sổ") { store.showWindow(i.id) } }
        }
    }
}

struct Field: View {
    var title: String
    var value: String
    var color: Color = .primary

    init(_ title: String, _ value: String, color: Color = .primary) {
        self.title = title
        self.value = value
        self.color = color
    }

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 12) {
            Text(title).foregroundStyle(.secondary).frame(width: 118, alignment: .leading)
            Text(value).foregroundStyle(color).textSelection(.enabled).fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
        }
        .padding(.vertical, 5)
    }
}

private struct OverviewTab: View {
    let store: Store
    let instance: Instance
    @State private var name = ""
    @State private var note = ""
    @FocusState private var focus: String?

    var body: some View {
        let i = instance
        VStack(alignment: .leading, spacing: 12) {
            labelled("Tên") {
                TextField("Tên", text: $name).focused($focus, equals: "name").onSubmit(save)
            }
            labelled("Category") {
                ChoiceField(store: store, key: .category, selection: Binding {
                    [i.categoryID ?? Catalog.none]
                } set: { new in store.setCategory([i.id], new.last.flatMap { $0 == Catalog.none ? nil : $0 }) },
                multiple: false, allowsNew: true, allowsNone: true)
            }
            .zIndex(2)
            labelled("Tag") {
                ChoiceField(store: store, key: .tag, selection: Binding { i.tags } set: { new in
                    store.setTags(i.id, new)
                }, allowsNew: true)
            }
            .zIndex(1)
            labelled("Ghi chú") {
                TextField("Ghi chú", text: $note, axis: .vertical).lineLimit(3...6).focused($focus, equals: "note").onSubmit(save)
            }
            if i.isEmulator {
                Text("Android CLI và adb luôn điều khiển được máy ảo Android khi nó đang mở.")
                    .font(.system(size: 12)).foregroundStyle(.secondary)
            } else if let adb = i.adb {
                VStack(alignment: .leading, spacing: 5) {
                    Toggle("Cho Android CLI/adb điều khiển", isOn: Binding { adb } set: { store.setAdb([i.id], $0) })
                        .toggleStyle(.switch)
                        .controlSize(.regular)
                    Text(adbNote(i, adb)).font(.system(size: 12)).foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            VStack(spacing: 0) {
                if let serial = i.adbSerial {
                    HStack {
                        Field("Serial adb", serial)
                        Button("Chép serial", systemImage: "doc.on.doc") { store.copySerials([i.id]) }
                            .labelStyle(.iconOnly)
                            .buttonStyle(.borderless)
                            .help("Chép \(serial)")
                    }
                }
                Field("App", i.appID)
                Field("File APK", (i.apk as NSString).lastPathComponent).help(i.apk)
                Field(i.isEmulator ? "Dữ liệu máy ảo" : "Slot dữ liệu", i.dataMB == 0 ? i.slot : "\(i.slot), \(Format.megabytes(i.dataMB))")
                Field("RAM", i.memoryMB == 0 ? "Không chạy" : Format.megabytes(Double(i.memoryMB)))
                if !i.isEmulator { Field("Cổng điều khiển", i.controlPort.map { "127.0.0.1:\($0)" } ?? "Không chạy") }
                Field("PID", i.pid.map(String.init) ?? "Không chạy")
                Field(i.isEmulator ? "App mở xong" : "Hình đầu tiên", i.firstFrameMs.map {
                    i.isEmulator ? "Sau \($0 / 1000) giây" : "Sau \($0) ms"
                } ?? "Chưa có")
                Field("Mở lần cuối", Format.ago(i.lastOpened))
                Field("Tạo lúc", i.created.map(Format.date) ?? "")
            }
        }
        .textFieldStyle(.roundedBorder)
        .controlSize(.large)
        .disabled(i.broken)
        .onAppear {
            (name, note) = (i.name, i.note)
            store.measure(i)
        }
        // Leaving a field keeps what was typed, as in the Finder.
        .onChange(of: focus) { save() }
        .onDisappear(perform: save)
        .onChange(of: i.name) { name = i.name }
        .onChange(of: i.note) { note = i.note }
    }

    /// What the switch means now: it is read when the instance opens, and the port has no password.
    private func adbNote(_ i: Instance, _ on: Bool) -> String {
        if i.state == .running, on != (i.adbSerial != nil) { return "Có hiệu lực từ lần mở sau." }
        if i.needsConnect { return "Đã hết chỗ emulator nên dùng cổng thường. Nếu adb không thấy: adb connect \(i.adbSerial!)" }
        return on ? "Mọi tiến trình trên máy này điều khiển được instance khi nó đang mở." : "adb không thấy instance này."
    }

    private func save() {
        let new = name.label(Labels.longestName)
        if new.isEmpty { name = instance.name }
        if !new.isEmpty, new != instance.name { store.rename(instance.id, new) }
        if note != instance.note { store.setNote(instance.id, note) }
    }

    private func labelled(_ title: String, @ViewBuilder _ content: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: 5) {
            Text(title).font(.system(size: 13, weight: .medium)).foregroundStyle(.secondary)
            content()
        }
    }
}

private struct DeviceTab: View {
    let store: Store
    let instance: Instance

    var body: some View {
        if instance.isEmulator { emulator } else { apksim }
    }

    private var emulator: some View {
        let d = DeviceProfile.emulator
        return VStack(alignment: .leading, spacing: 0) {
            Field("Loại", d.name)
            Field("Màn hình", "\(d.width) x \(d.height), cỡ màn hình A56")
            Field("Model", "sdk_gphone64_arm64, máy ảo của Google")
            Text("Chỉ cỡ màn hình giống Galaxy A56. App vẫn thấy đây là máy ảo Android của Google. Ngôn ngữ và múi giờ đổi trong Cài đặt của máy ảo. Bluetooth và UWB đã tắt.")
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.top, 10)
        }
    }

    private var apksim: some View {
        let i = instance, fallback = "Theo mặc định của apksim"
        return VStack(alignment: .leading, spacing: 0) {
            Field("Thiết bị", store.deviceName(i.deviceID))
            let device = store.catalog.devices[i.deviceID]
            if let d = device {
                Field("Màn hình", "\(d.width) x \(d.height), tỉ lệ \(d.density.formatted())")
            }
            if let real = device?.real {
                Field("Hãng", real.maker)
                Field("Model", real.model ?? "Mã thường dùng của máy")
                Field("Codename", real.codename)
                Field("Mức dữ liệu", real.data.title)
                Field("Fingerprint", real.fingerprint ? "Có, đo từ máy thật" : "Chưa có")
                if real.android17Assumed { Field("Android 17", "Giả định: chưa thấy máy này chạy Android 17") }
            } else if DeviceProfile.own.contains(where: { $0.id == i.deviceID }) {
                Field("Máy thật", "Không, đây là máy của apksim")
            }
            Divider().padding(.vertical, 8)
            Text("Danh tính riêng của instance").font(.system(size: 13, weight: .medium)).foregroundStyle(.secondary)
            Field("Serial", i.identity.serial ?? "")
            Field("ANDROID_ID", i.identity.androidID ?? "")
            Field("Ngôn ngữ", i.identity.locale ?? fallback)
            Field("Múi giờ", i.identity.timezone ?? fallback)
        }
    }
}

/// One backup of the whole device, for an Android emulator. It goes back to the same instance only.
private struct BackupTab: View {
    let store: Store
    let interface: Interface
    let instance: Instance

    var body: some View {
        let i = instance
        if i.isEmulator {
            VStack(alignment: .leading, spacing: 12) {
                Field("Bản sao lưu", i.backup.map(Format.date) ?? "Chưa có")
                HStack {
                    Button("Sao lưu") { interface.backUp([i.id], store) }.disabled(!i.canBackUp)
                    Button("Khôi phục...") { interface.restore(i.id, store) }.disabled(!i.canRestore)
                }
                Text(i.state.isOpen ? "Dừng máy ảo trước khi sao lưu hoặc khôi phục."
                     : "Mỗi máy giữ một bản sao lưu, bản mới thay bản cũ. Chỉ khôi phục được vào chính máy ảo này.")
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .controlSize(.large)
        } else {
            Text("Hiện chỉ máy ảo Android sao lưu được").foregroundStyle(.secondary)
        }
    }
}

private struct ProxyTab: View {
    let store: Store
    let instance: Instance

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if let p = instance.proxy {
                Field("Proxy", "\(p.scheme)://\(p.name)")
                Field("Tình trạng", "Chưa hỗ trợ")
                Text("apksim chưa dùng được proxy, nên instance này không mở được. Nó không bao giờ được mở bằng mạng trực tiếp của Mac.")
                    .foregroundStyle(.secondary)
                    .padding(.top, 10)
            } else {
                Field("Proxy", "Không có, dùng mạng của Mac")
                Text("Gán proxy: chưa hỗ trợ").foregroundStyle(.secondary).padding(.top, 10)
            }
        }
    }
}

/// The end of the instance's log file, read again while it is shown.
private struct LogTab: View {
    let instance: Instance
    @State private var text = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(text.isEmpty ? "Chưa có log" : text)
                .font(.system(size: 12, design: .monospaced))
                .textSelection(.enabled)
            Button("Hiện file trong Finder") {
                NSWorkspace.shared.activateFileViewerSelecting([URL(filePath: instance.log)])
            }
            .disabled(text.isEmpty)
        }
        .task(id: instance.log) {
            while !Task.isCancelled {
                let path = instance.log
                let new = await Task.detached { LogText.end(of: Files.tail(path), most: 30_000) }.value
                if new != text { text = new }
                try? await Task.sleep(for: .seconds(1))
            }
        }
    }
}
