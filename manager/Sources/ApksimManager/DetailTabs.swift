import ManagerCore
import SwiftUI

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
        HStack(alignment: .firstTextBaseline, spacing: Space.item) {
            Text(title).foregroundStyle(.secondary).frame(width: Size.factName, alignment: .leading)
            Text(value).foregroundStyle(color).textSelection(.enabled).fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
        }
        .padding(.vertical, 5)
        .frame(minHeight: Size.fact)
    }
}

struct OverviewTab: View {
    let store: Store
    let instance: Instance
    @State private var name = ""
    @State private var note = ""
    @FocusState private var focus: String?

    var body: some View {
        let i = instance
        VStack(alignment: .leading, spacing: Space.item) {
            labelled("Tên") {
                TextField("Tên", text: $name).focused($focus, equals: "name").onSubmit(save)
                    .textFieldStyle(BoxFieldStyle(isFocused: focus == "name"))
            }
            labelled("Category") {
                ChoiceField(store: store, key: .category, selection: Binding {
                    [i.categoryID ?? Catalog.none]
                } set: { new in store.setCategory([i.id], new.last.flatMap { $0 == Catalog.none ? nil : $0 }) },
                multiple: false, allowsNew: true, allowsNone: true)
            }
            .fieldOrder(2)
            labelled("Tag") {
                ChoiceField(store: store, key: .tag, selection: Binding { i.tags } set: { new in
                    store.setTags(i.id, new)
                }, allowsNew: true)
            }
            .fieldOrder(1)
            labelled("Ghi chú") {
                TextField("Ghi chú", text: $note, axis: .vertical).lineLimit(1...6).focused($focus, equals: "note").onSubmit(save)
                    .textFieldStyle(BoxFieldStyle(isFocused: focus == "note"))
            }
            if i.isEmulator {
                Text("Android CLI và adb luôn điều khiển được máy ảo Android khi nó đang mở.")
                    .font(.note).foregroundStyle(.secondary)
            } else if let adb = i.adb {
                VStack(alignment: .leading, spacing: Space.tight) {
                    HStack(spacing: Space.near) {
                        Text("Cho Android CLI/adb điều khiển").accessibilityHidden(true)
                        Spacer(minLength: 0)
                        Toggle("Cho Android CLI/adb điều khiển", isOn: Binding { adb } set: { store.setAdb([i.id], $0) })
                            .labelsHidden()
                            .toggleStyle(.switch)
                            .controlSize(.regular)
                    }
                    .frame(height: Size.control)
                    Text(adbNote(i, adb)).font(.note).foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            VStack(spacing: 0) {
                if let serial = i.adbSerial {
                    HStack(spacing: Space.near) {
                        Field("Serial adb", serial)
                        IconButton(title: "Chép \(serial)", symbol: "doc.on.doc") { store.copySerials([i.id]) }
                    }
                }
                Field("App", i.appID)
                Field("File APK", i.apkName).help(i.apk)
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
        VStack(alignment: .leading, spacing: Space.tight) {
            Text(title).font(.fieldLabel).foregroundStyle(.secondary)
            content()
        }
    }
}

struct DeviceTab: View {
    let store: Store
    let interface: Interface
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
                .padding(.top, Space.near)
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
            Button("Đổi kiểu máy...") { interface.changingDevice = i }
                .disabled(!i.canChangeDevice)
                .controlSize(.large)
                .padding(.top, Space.near)
            if i.state.isOpen {
                Text("Dừng instance rồi mới đổi được kiểu máy.")
                    .foregroundStyle(.secondary)
                    .padding(.top, Space.tight)
            }
            Divider().padding(.vertical, Space.near)
            Text("Danh tính riêng của instance").font(.groupTitle).frame(height: Size.heading).foregroundStyle(.secondary)
            Field("Serial", i.identity.serial ?? "")
            Field("ANDROID_ID", i.identity.androidID ?? "")
            Field("Ngôn ngữ", i.identity.locale ?? fallback)
            Field("Múi giờ", i.identity.timezone ?? fallback)
        }
    }
}

/// One backup of an instance's data (an Android emulator's whole device). It goes back to the same instance only.
struct BackupTab: View {
    let store: Store
    let interface: Interface
    let instance: Instance

    var body: some View {
        let i = instance
        VStack(alignment: .leading, spacing: Space.item) {
            Field("Bản sao lưu", i.backup.map(Format.date) ?? "Chưa có")
            HStack(spacing: Space.near) {
                Button("Sao lưu") { interface.backUp([i.id], store) }.disabled(!i.canBackUp)
                Button("Khôi phục...") { interface.restore(i.id, store) }.disabled(!i.canRestore)
            }
            Text(i.backupNote)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .controlSize(.large)
    }
}

struct ProxyTab: View {
    let store: Store
    let instance: Instance

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if let p = instance.proxy {
                Field("Proxy", "\(p.scheme)://\(p.name)")
                Field("Tình trạng", "Chưa hỗ trợ")
                Text("apksim chưa dùng được proxy, nên instance này không mở được. Nó không bao giờ được mở bằng mạng trực tiếp của Mac.")
                    .foregroundStyle(.secondary)
                    .padding(.top, Space.near)
            } else {
                Field("Proxy", "Không có, dùng mạng của Mac")
            }
        }
    }
}

/// The end of the instance's log file, read again while it is shown.
struct LogTab: View {
    let instance: Instance
    @State private var text = ""

    var body: some View {
        VStack(alignment: .leading, spacing: Space.item) {
            Text(text.isEmpty ? "Chưa có log" : text)
                .font(.note.monospaced())
                .textSelection(.enabled)
            Button("Hiện file trong Finder") {
                NSWorkspace.shared.activateFileViewerSelecting([URL(filePath: instance.log)])
            }
            .disabled(text.isEmpty)
            .controlSize(.large)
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
