import Foundation

/// An app the instances run. One app has many instances.
public struct AppInfo: Identifiable, Hashable, Codable, Sendable {
    /// The package name; for an APK that was chosen and has no instance yet, its path.
    public var id: String
    public var name: String
    public var apk: String
    /// An SF Symbol, or the app's own icon as the window keeps it (`Style.keep`).
    public var symbol: String
    /// What it was called before its label was known: a saved filter may still say that.
    public var alias = ""
    /// Why apksim cannot read its APK.
    public var problem: String?

    public init(id: String, name: String, apk: String, symbol: String = "app") {
        self.id = id
        self.name = name
        self.apk = apk
        self.symbol = symbol
    }

    /// A package as instances have it. Until its APK has been read its name is the package's last telling part.
    public init(package: String, apk: String) {
        let parts = package.split(separator: ".").map(String.init)
        let last = parts.last { !["android", "app", "debug", "release", "mobile"].contains($0) } ?? package
        self.init(id: package, name: last.prefix(1).uppercased() + last.dropFirst(), apk: apk)
    }

    /// An APK somebody chose. Creating an instance says its package.
    public init(file apk: String) {
        self.init(id: apk, name: URL(filePath: apk).deletingPathExtension().lastPathComponent, apk: apk, symbol: "doc")
    }

    /// The same app, called and shown as its APK says.
    public func described(by file: AppFile, icon: String?) -> AppInfo {
        var app = self
        app.problem = file.error.map { CoreWords.said($0) }
        guard file.error == nil else { return app }
        let label = file.label?.label(Labels.longestName) ?? ""
        if !label.isEmpty { (app.name, app.alias) = (label, name) }
        app.symbol = icon ?? "app"
        return app
    }
}

/// What `apksim instance inspect` says of one APK or set of splits.
public struct AppFile: Decodable, Hashable, Sendable {
    public struct Icon: Decodable, Hashable, Sendable {
        /// `image/png` and the like.
        public var type: String
        public var data: Data
    }

    /// The path that was asked about.
    public var apk: String
    public var package, label: String?
    public var icon: Icon?
    public var error: String?

    public init(apk: String, package: String? = nil, error: String? = nil) {
        (self.apk, self.package, self.error) = (apk, package, error)
    }
}

/// A device apksim can be (`--device`): the screen an app gets, and what is known of the real one.
public struct DeviceProfile: Identifiable, Hashable, Codable, Sendable {
    public enum Form: String, Codable, Sendable { case phone, fold, tablet, desktop, tv, watch, car, headset, glasses }

    public var id: String
    public var name: String
    public var width: Int
    public var height: Int
    public var density: Double
    public var form: Form
    /// What is known of the real device; nil for one of apksim's own shapes, or before apksim has been asked.
    public var real: Real?

    public struct Real: Hashable, Codable, Sendable {
        public var maker: String
        public var codename: String
        /// Its model code, when it is one.
        public var model: String?
        public var data: DeviceData
        /// It was never seen on Android 17, which apksim runs.
        public var android17Assumed: Bool
        /// The build's fingerprint is the real device's.
        public var fingerprint: Bool
    }

    public init(_ id: String, _ name: String, _ width: Int, _ height: Int, _ density: Double, _ form: Form = .phone) {
        self.id = id
        self.name = name
        self.width = width
        self.height = height
        self.density = density
        self.form = form
    }

    /// apksim's own list (Device.java, Fold.java), folding ones as they are unfolded. DeviceTests holds the two together.
    public static let all = [
        DeviceProfile("phone", "Điện thoại", 822, 1782, 2),
        DeviceProfile("galaxy-s25", "Galaxy S25", 1080, 2340, 2.8125),
        DeviceProfile("galaxy-s25-plus", "Galaxy S25+", 1080, 2340, 2.8125),
        DeviceProfile("galaxy-s25-ultra", "Galaxy S25 Ultra", 1080, 2340, 2.8125),
        DeviceProfile("galaxy-a56", "Galaxy A56", 1080, 2340, 2.8125),
        DeviceProfile("pixel-10-pro-fold", "Pixel 10 Pro Fold", 2076, 2152, 2.4375, .fold),
        DeviceProfile("galaxy-z-fold7", "Galaxy Z Fold7", 1968, 2184, 2.625, .fold),
        DeviceProfile("galaxy-z-flip7", "Galaxy Z Flip7", 1080, 2520, 2.625, .fold),
        DeviceProfile("galaxy-z-trifold", "Galaxy Z TriFold", 2160, 1584, 2, .fold),
        DeviceProfile("foldable", "Máy gập", 1682, 1402, 2, .fold),
        DeviceProfile("tablet", "Tablet", 2560, 1600, 2, .tablet),
        DeviceProfile("desktop", "Máy tính", 2880, 1800, 2, .desktop),
        DeviceProfile("tv", "TV", 1920, 1080, 2, .tv),
        DeviceProfile("auto", "Màn hình ô tô", 1920, 1080, 1, .car),
        DeviceProfile("watch", "Đồng hồ", 454, 454, 2, .watch),
        DeviceProfile("wear", "Đồng hồ Wear OS", 454, 454, 2, .watch),
        DeviceProfile("watch-small", "Đồng hồ nhỏ", 384, 384, 2, .watch),
        DeviceProfile("watch-large", "Đồng hồ lớn", 480, 480, 2, .watch),
        DeviceProfile("xr", "Kính thực tế XR", 2048, 1280, 2, .headset),
        DeviceProfile("glasses", "Kính AI", 450, 394, 1, .glasses),
    ]

    /// What an instance that is an Android emulator has in place of a device. Only its display is a Galaxy A56's: apps
    /// see the emulator's own model (scripts/android_emulator.py).
    public static let emulator = DeviceProfile("android-emulator", "Máy ảo Android", 1080, 2340, 2.8125)

    /// The shapes in `all` that are nobody's real device.
    public static let own = all.filter { !$0.id.hasPrefix("galaxy-") && !$0.id.hasPrefix("pixel-") }
}

/// Where an instance's traffic is meant to go. apksim cannot do it yet, so one that has a proxy is not opened.
public struct Proxy: Identifiable, Hashable, Codable, Sendable {
    public var scheme: String
    public var host: String
    public var port: Int
    /// The name of the Keychain item with its password; the password itself is never here.
    public var secret: String?

    public init(scheme: String, host: String, port: Int, secret: String? = nil) {
        self.scheme = scheme
        self.host = host
        self.port = port
        self.secret = secret
    }

    public var id: String { "\(scheme)://\(name)" }
    public var name: String { "\(host):\(port)" }
}

/// A category is its name: that is all an instance keeps of it.
public struct Category: Identifiable, Hashable, Codable, Sendable {
    public var name: String
    public var id: String { name }

    public init(name: String) { self.name = name }
}

public enum RunState: String, Codable, CaseIterable, Sendable {
    case running, starting, queued, stopping, failed, stopped

    public var title: String {
        switch self {
        case .running: "Đang chạy"
        case .starting: "Đang mở"
        case .queued: "Đang chờ"
        case .stopping: "Đang dừng"
        case .failed: "Lỗi"
        case .stopped: "Đã dừng"
        }
    }

    public var isOpen: Bool { self != .failed && self != .stopped }
}

/// Why an instance is in `.failed`, or why its Android emulator is open without the app.
public struct Fault: Hashable, Sendable {
    public var title: String
    public var explanation: String
    /// What apksim itself said.
    public var detail: String?
    public var exitCode: Int?
    /// It opens again once somebody chooses its APK.
    public private(set) var needsAPK = false

    /// The statuses are apksim's (docs/exit-statuses.md).
    public init(exitCode: Int?, reason: String?) {
        self.exitCode = exitCode
        detail = reason.flatMap { $0.isEmpty ? nil : $0 }
        let saved = "Dữ liệu trong slot còn nguyên."
        (title, explanation) = switch exitCode {
        case 1: ("apksim dừng vì lỗi", "Vòng lặp chính kết thúc với lỗi. Xem tab Log. \(saved)")
        case 2: ("apksim không mở được app", "Tùy chọn hoặc file APK không dùng được. App chưa chạy.")
        case 10: ("App dừng đột ngột", "App có exception không được bắt. \(saved)")
        case 11: ("App không phản hồi", "Luồng chính bị treo quá thời hạn. \(saved)")
        case 12: ("Slot dữ liệu đang được dùng", "Một tiến trình khác giữ slot này. App chưa chạy.")
        case 124: ("Quá thời gian chạy", "apksim kết thúc phiên này vì quá thời hạn. \(saved)")
        // apksim always says what a native crash was: without that, something outside ended the process.
        case 134 where detail != nil: ("Lỗi thư viện native", "Thư viện native của app làm tiến trình dừng. \(saved)")
        case 134, 137: ("Tiến trình bị kết thúc", "App tự kết thúc tiến trình hoặc nó bị kết thúc từ ngoài. \(saved)")
        case 143: ("Tiến trình bị yêu cầu dừng", "Có tín hiệu dừng gửi từ ngoài app quản lý. \(saved)")
        case let code?: ("App thoát với mã \(code)", "App tự thoát với mã này. \(saved)")
        case nil: ("Dừng không rõ lý do", "Tiến trình kết thúc mà không để lại mã thoát. \(saved)")
        }
    }

    init(title: String, explanation: String, detail: String?) {
        (self.title, self.explanation, self.detail) = (title, explanation, detail)
    }

    /// An Android emulator that ended by itself, or did not get as far as its app.
    public static func emulator(exitCode: Int?, reason: String?) -> Fault {
        let same = Fault(exitCode: exitCode, reason: reason), saved = "Dữ liệu trong máy ảo còn nguyên."
        guard exitCode != 143, exitCode != nil else { return same }
        var fault = Fault(title: "Máy ảo Android dừng vì lỗi", explanation: "Xem tab Log. \(saved)", detail: same.detail)
        fault.exitCode = exitCode
        return fault
    }

    /// Android is on and did not take the APK. What is in the way is its person's to uninstall: nothing does it for them.
    public static func notInstalled(_ why: String?) -> Fault {
        let again = "Gỡ app đó trong máy ảo (dữ liệu của nó sẽ mất), rồi dừng và mở lại máy này."
        let said = why ?? ""
        let explanation = if said.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE") {
            "App đang có trong máy ảo được ký bằng khóa khác. \(again)"
        } else if said.contains("INSTALL_FAILED_VERSION_DOWNGRADE") {
            "App đang có trong máy ảo là bản mới hơn. \(again)"
        } else if said.contains("INSTALL_FAILED_TEST_ONLY") {
            "APK này là bản chỉ để thử (testOnly). Dừng máy này, đổi sang file APK tạo bằng Build APK rồi mở lại."
        } else {
            "Máy ảo vẫn mở, app chưa được cài."
        }
        return Fault(title: "Android không cài app", explanation: explanation, detail: why)
    }

    /// The refusals apksim gives a name (docs/instances.md); nil for one that has no words of its own here.
    public init?(code: String, why: String) {
        let studio = "Mở Android Studio, vào Settings > Languages & Frameworks > Android SDK"
        switch code {
        case "no-sdk":
            self.init(title: "Chưa có Android SDK",
                      explanation: "Máy ảo Android cần Android SDK. \(studio) > SDK Tools, cài Android Emulator và Android SDK Platform-Tools rồi thử lại.",
                      detail: why)
        case "no-image":
            self.init(title: "Thiếu bản Android cho máy ảo",
                      explanation: "\(studio) > SDK Platforms, bật Show Package Details, cài Google Play ARM 64 v8a System Image của Android 16 (API 36.1) rồi thử lại.",
                      detail: why)
        case "limit":
            self.init(title: "Đã đủ \(Self.mostEmulators) máy ảo Android",
                      explanation: "Mỗi lúc chỉ mở được \(Self.mostEmulators) máy ảo Android. Dừng một máy đang mở rồi mở lại máy này.",
                      detail: why)
        case "no-port":
            self.init(title: "Hết cổng cho máy ảo Android",
                      explanation: "Các cổng dành cho máy ảo đang được chương trình khác dùng. Tắt bớt máy ảo khác rồi thử lại.",
                      detail: why)
        case "no-apk":
            self.init(title: "Không tìm thấy file APK", explanation: "Dữ liệu app còn nguyên. Chọn lại file APK để mở tiếp.", detail: why)
            needsAPK = true
        case "other-app":
            self.init(title: "File APK là của app khác", explanation: "Dữ liệu app còn nguyên. Chọn lại file APK của app này để mở tiếp.",
                      detail: why)
            needsAPK = true
        default: return nil
        }
    }

    /// How many Android emulators apksim opens at a time.
    public static let mostEmulators = 2

    public static func refused(_ why: String) -> Fault {
        Fault(title: "Không mở được", explanation: "apksim từ chối mở instance này. App chưa chạy.", detail: why)
    }

    public static func broken(_ why: String) -> Fault {
        Fault(title: "Không đọc được instance",
              explanation: "instance.json hoặc thư mục dữ liệu không hợp lệ. App quản lý không đụng vào nó.", detail: why)
    }
}

/// What makes two instances on the same device different ones. apksim makes it when the instance is created.
public struct Identity: Hashable, Codable, Sendable {
    /// nil for an Android emulator, which makes its own.
    public var serial: String?
    public var androidID: String?
    /// nil: apksim's own default.
    public var locale: String?
    public var timezone: String?

    public init(serial: String?, androidID: String?, locale: String? = nil, timezone: String? = nil) {
        self.serial = serial
        self.androidID = androidID
        self.locale = locale
        self.timezone = timezone
    }
}

/// What an Android emulator is doing when its app is not open yet, or while its device is copied; `backup` and `restore`
/// also while an apksim instance's data is.
public enum Stage: String, Sendable {
    case copying, booting, installing, starting, refused, unopened, backup, restore

    public var title: String {
        switch self {
        case .copying: "Đang chép APK"
        case .booting: "Đang khởi động Android"
        case .installing: "Đang cài app"
        case .starting: "Đang mở app"
        case .refused: "Android không cài app"
        case .unopened: "App tự dừng khi mở"
        case .backup: "Đang sao lưu"
        case .restore: "Đang khôi phục"
        }
    }

    public var isCopying: Bool { self == .backup || self == .restore }
}

public struct Instance: Identifiable, Hashable, Sendable {
    public var id: String
    public var name: String
    public var appID: String
    /// Where the APK it runs from is: a copy that apksim keeps and others with the same one share.
    public var apk: String
    /// What the file it was made from was called. nil from an apksim that does not say.
    public var apkFile: String?
    public var deviceID: String
    public var proxy: Proxy?
    /// apksim refuses to open it as it is.
    public var blocked: Bool
    public var categoryID: String?
    public var tags: [String]
    public var note: String
    public var identity: Identity
    public var slot: String
    public var state: RunState
    public var fault: Fault?
    /// Its files cannot be read: it is shown, and nothing can be done with it.
    public var broken: Bool
    public var created: Date?
    public var lastOpened: Date?
    public var pid: Int?
    public var controlPort: Int?
    public var firstFrameMs: Int?
    public var log: String
    public var data: String
    /// Whether adb and the Android CLI may drive it. nil from an apksim that does not say.
    public var adb: Bool?
    /// The adb device it is now, `emulator-5584`, or `localhost:PORT` when no emulator place was free.
    public var adbSerial: String?
    /// Whether apksim keeps a copy of its APK, so the file it was made from may go. nil from an apksim that keeps none.
    public var kept: Bool?
    /// It is a whole Android in Google's emulator, not an app in apksim's own process.
    public var isEmulator = false
    public var stage: Stage?
    /// Whether it was opened with a window. Said of an emulator only: apksim's own can always show one.
    public var windowed = true
    /// When its backup was made.
    public var backup: Date?
    /// Filled in here, not by the row: 0 until measured, and memory is 0 when it is not running.
    public var dataMB: Double = 0
    public var memoryMB: Int = 0

    public init(id: String, name: String, appID: String, apk: String = "", deviceID: String, proxy: Proxy? = nil,
                categoryID: String? = nil, tags: [String] = [], note: String = "",
                identity: Identity = Identity(serial: "", androidID: ""), slot: String = "", state: RunState = .stopped,
                fault: Fault? = nil, broken: Bool = false, created: Date? = nil, lastOpened: Date? = nil, pid: Int? = nil,
                controlPort: Int? = nil, firstFrameMs: Int? = nil, log: String = "", data: String = "") {
        self.id = id
        self.name = name
        self.appID = appID
        self.apk = apk
        self.deviceID = deviceID
        self.proxy = proxy
        blocked = proxy != nil
        self.categoryID = categoryID
        self.tags = tags
        self.note = note
        self.identity = identity
        self.slot = slot
        self.state = state
        self.fault = fault
        self.broken = broken
        self.created = created
        self.lastOpened = lastOpened
        self.pid = pid
        self.controlPort = controlPort
        self.firstFrameMs = firstFrameMs
        self.log = log
        self.data = data
    }

    public var proxyID: String? { proxy?.id }
    public var apkName: String { apkFile ?? (apk as NSString).lastPathComponent }
    /// It ended by itself, or its Android is on without the app.
    public var didNotOpen: Bool { state == .failed || state == .running && (stage == .refused || stage == .unopened) }
    /// The state it is shown, filtered and counted with. What can be done with it goes by `state`: an Android without its
    /// app is stopped like any other that is on.
    public var mark: RunState { didNotOpen ? .failed : state }
    private var isCopying: Bool { stage?.isCopying == true }
    public var canOpen: Bool { !broken && !blocked && !state.isOpen && !isCopying }
    public var canStop: Bool { !broken && state.isOpen && state != .stopping }
    public var canDelete: Bool { !broken && !state.isOpen && !isCopying }
    /// It gets another file of the same app, or its lost one again. Its data stays.
    public var canChangeAPK: Bool { kept != nil && canDelete }
    /// It becomes another device, and its data stays. An Android emulator has one display only.
    public var canChangeDevice: Bool { !isEmulator && canDelete }
    /// All its data is copied (an Android emulator's whole device), so it has to be closed. One that apksim refuses to
    /// open as it is has nothing new to copy, but a backup it has can still be put back.
    public var canBackUp: Bool { canDelete && !blocked }
    public var canRestore: Bool { canDelete && backup != nil }
    /// The line under the buttons of the backup tab.
    public var backupNote: String {
        if broken { return "Không đọc được instance này nên chưa sao lưu hay khôi phục được." }
        if state.isOpen { return "Dừng \(isEmulator ? "máy ảo" : "instance") trước khi sao lưu hoặc khôi phục." }
        if blocked { return "apksim chưa mở được instance có proxy, nên chưa sao lưu được." }
        return isEmulator
            ? "Mỗi máy giữ một bản sao lưu, bản mới thay bản cũ. Chỉ khôi phục được vào chính máy ảo này."
            : "Mỗi instance giữ một bản sao lưu dữ liệu app, bản mới thay bản cũ. Chỉ khôi phục được vào chính instance này."
    }
    /// What to call these in a sentence: "máy ảo" only when each of them is an Android emulator.
    public static func noun(_ list: [Instance]) -> String {
        !list.isEmpty && list.allSatisfy(\.isEmulator) ? "máy ảo Android" : "instance"
    }
    /// It is an ordinary network device, which another adb server finds only after `adb connect`.
    public var needsConnect: Bool { adbSerial.map { !$0.hasPrefix("emulator-") } ?? false }
}

/// A language and a time zone to create instances with.
public struct Region: Identifiable, Hashable, Sendable {
    public var id: String
    public var name: String
    public var locale: String?
    public var timezone: String?

    public static let all = [
        Region(id: "VN", name: "Việt Nam", locale: "vi-VN", timezone: "Asia/Ho_Chi_Minh"),
        Region(id: "SG", name: "Singapore", locale: "en-SG", timezone: "Asia/Singapore"),
        Region(id: "TH", name: "Thái Lan", locale: "th-TH", timezone: "Asia/Bangkok"),
        Region(id: "JP", name: "Nhật Bản", locale: "ja-JP", timezone: "Asia/Tokyo"),
        Region(id: "US", name: "Hoa Kỳ", locale: "en-US", timezone: "America/New_York"),
        Region(id: "DE", name: "Đức", locale: "de-DE", timezone: "Europe/Berlin"),
        Region(id: "", name: "Mặc định của apksim", locale: nil, timezone: nil),
    ]
    public static let home = all[0]

    public static func of(_ id: String) -> Region { all.first { $0.id == id } ?? home }
}

/// Everything the window shows.
public struct Library: Sendable {
    public var apps: [AppInfo]
    public var devices: [DeviceProfile]
    public var categories: [Category]
    public var instances: [Instance]

    public init(apps: [AppInfo] = [], devices: [DeviceProfile] = DeviceProfile.all, categories: [Category] = [],
                instances: [Instance] = []) {
        self.apps = apps
        self.devices = devices
        self.categories = categories
        self.instances = instances
    }

    /// The tags an instance that has `had` gets: each once, and spelled as some instance has it already. What it had
    /// itself stays as it is, also two that are one name.
    public func tags(_ wanted: [String], had: [String] = []) -> [String] {
        let known = had + instances.flatMap(\.tags)
        return wanted.reduce(into: []) { tags, tag in
            if had.contains(tag) {
                if !tags.contains(tag) { tags.append(tag) }
            } else if !tag.isEmpty, tag.name(in: tags) == nil {
                tags.append(tag.name(in: known) ?? tag)
            }
        }
    }
}
