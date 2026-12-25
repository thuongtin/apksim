import Foundation

public struct Issue: Hashable, Identifiable, Sendable {
    public enum Severity: Int, Sendable { case warning, blocking }

    public var code: String
    public var severity: Severity
    public var message: String
    public var id: String { code + message }

    public init(_ code: String, _ severity: Severity, _ message: String) {
        self.code = code
        self.severity = severity
        self.message = message
    }
}

/// The form for creating many instances of one app, or of several.
public struct BatchSpec: Hashable, Sendable {
    public var appIDs: [String] = []
    /// The APK that was chosen with each of them: the file, or what the app in the list had then.
    public var apks: [String: String] = [:]
    /// Those whose chosen APK is no longer to be had: their app has another by now.
    public var replaced: Set<String> = []
    /// Android emulators: they have one size of display and none of the choices of device, region and adb.
    public var emulator = false
    public var deviceIDs: [String] = []
    /// Of each app.
    public var count = 1
    public var region = Region.home
    public var pattern = "{app} {n:03}"
    public var category: String?
    public var tags: [String] = []
    /// Whether adb and the Android CLI may drive them.
    public var adb = true

    public init() {}
}

public struct PlannedInstance: Identifiable, Hashable, Sendable {
    public var id: Int
    public var appID: String
    public var name: String
    public var deviceID: String
    public var issues: [Issue]
}

/// What one `apksim instance create` makes: the instances of one app, so one it refuses leaves the other apps alone.
public struct AppBatch: Hashable, Sendable {
    public var app: AppInfo
    public var instances: [NewInstance]
}

/// What a `BatchSpec` would create, with everything wrong with it. Nothing is created here.
public struct BatchPlan: Sendable {
    /// What `apksim instance create` takes at once.
    public static let most = 200
    /// The device whose display an Android emulator has.
    static let emulatorDisplay = "galaxy-a56"

    public var rows: [PlannedInstance] = []
    /// Problems with the form as a whole.
    public var issues: [Issue] = []

    public var blockingRows: Int { rows.count { $0.issues.contains { $0.severity == .blocking } } }
    public var canCreate: Bool {
        !rows.isEmpty && blockingRows == 0 && !issues.contains { $0.severity == .blocking }
    }

    /// `reserved`: names that instances about to be made have.
    public init(_ spec: BatchSpec, _ library: Library, reserved: [String] = []) {
        let apps = Self.apps(spec, library)
        guard apps.count <= Self.most else {
            issues.append(Issue("apps", .blocking, "Mỗi lần thêm tối đa \(Self.most) app, đang chọn \(apps.count)"))
            return
        }
        let devices = spec.emulator ? [.emulator] : spec.deviceIDs.compactMap { id in library.devices.first { $0.id == id } }
        // Said before a device is chosen, while the file is still what one has in mind.
        // Those that can be read are made, whatever the others are.
        let unread = apps.filter { $0.problem != nil }, severity: Issue.Severity = unread.count == apps.count ? .blocking : .warning
        if apps.count == 1, let problem = unread.first?.problem {
            issues.append(Issue("apk", severity, problem))
        } else if !unread.isEmpty {
            issues.append(Issue("apk", severity, "\(unread.count) app không đọc được: \(unread.map(\.name).joined(separator: ", "))"))
        }
        let replaced = apps.filter { spec.replaced.contains($0.id) }.map(\.name)
        if !replaced.isEmpty {
            issues.append(Issue("replaced", .warning, "APK của \(replaced.joined(separator: ", ")) đã đổi sang bản khác từ lúc bạn chọn"))
        }
        guard !apps.isEmpty, !devices.isEmpty else { return }
        let count = min(max(spec.count, 0), Self.most / apps.count)

        var names = Set((library.instances.map(\.name) + reserved).map(\.folded))
        let numbered = NamePattern.isNumbered(spec.pattern)
        for app in apps {
            // Every app has numbers of its own.
            var number = 1
            for row in 0..<count {
                let device = devices[row % devices.count]
                var problems: [Issue] = []

                func name(_ n: Int) -> String { NamePattern.fill(spec.pattern, app: app.name, device: device.name, number: n) }
                var made = name(number)
                // Numbers already taken are skipped, so a second batch continues where the first one ended.
                while numbered && names.contains(made.folded) {
                    number += 1
                    made = name(number)
                }
                number += 1
                if made.isEmpty {
                    problems.append(Issue("name-empty", .blocking, "Tên trống"))
                } else if made.unicodeScalars.count > Labels.longestName {
                    problems.append(Issue("name-long", .blocking, "Tên dài quá \(Labels.longestName) ký tự"))
                } else if !names.insert(made.folded).inserted {
                    problems.append(Issue("name-taken", .blocking, "Trùng tên"))
                }
                if apps.count > 1, let problem = app.problem { problems.append(Issue("apk", severity, problem)) }
                rows.append(PlannedInstance(id: rows.count, appID: app.id, name: made, deviceID: device.id, issues: problems))
            }
        }

        if spec.count < 1 {
            issues.append(Issue("count", .blocking, "Nhập số lượng từ 1 đến \(Self.most / apps.count)"))
        } else if spec.count > Self.most / apps.count {
            issues.append(Issue("count", .blocking, "Mỗi lần tạo tối đa \(Self.most) instance"
                                + (apps.count > 1 ? ", nên mỗi app tối đa \(Self.most / apps.count)" : "")))
        }
        if let category = spec.category?.label(), category.unicodeScalars.count > Labels.longestCategory {
            issues.append(Issue("category-long", .blocking, "Category dài quá \(Labels.longestCategory) ký tự"))
        }
        if spec.tags.count > Labels.mostTags {
            issues.append(Issue("tags", .blocking, "Mỗi instance có tối đa \(Labels.mostTags) tag"))
        }
        if spec.tags.contains(where: { $0.label().unicodeScalars.count > Labels.longestTag }) {
            issues.append(Issue("tag-long", .blocking, "Tag dài quá \(Labels.longestTag) ký tự"))
        }
        if rows.count > 1 && !numbered && rows.contains(where: { $0.issues.contains { $0.code == "name-taken" } }) {
            issues.append(Issue("pattern", .blocking, count > 1 ? "Thêm {n} vào mẫu tên để các tên khác nhau" : "Thêm {app} hoặc {n} vào mẫu tên để các tên khác nhau"))
        }
    }

    private static func apps(_ spec: BatchSpec, _ library: Library) -> [AppInfo] {
        spec.appIDs.compactMap { id in library.apps.first { $0.id == id } }
    }

    /// The planned rows as `apksim instance create --json` takes them, app by app. Their identities are apksim's to make.
    public func batches(_ spec: BatchSpec, _ library: Library) -> [AppBatch] {
        let category = spec.category.map { $0.label() }.flatMap { $0.isEmpty ? nil : $0.name(in: library.categories.map(\.name)) ?? $0 }
        let tags = library.tags(spec.tags.map { $0.label() })
        let planned = Dictionary(grouping: rows, by: \.appID)
        return Self.apps(spec, library).map { app in
            AppBatch(app: app, instances: (planned[app.id] ?? []).map {
                spec.emulator
                    ? NewInstance(apk: app.apk, name: $0.name, device: Self.emulatorDisplay, category: category, tags: tags,
                                  kind: NewInstance.emulator)
                    : NewInstance(apk: app.apk, name: $0.name, device: $0.deviceID, locale: spec.region.locale,
                                  timezone: spec.region.timezone, category: category, tags: tags, adb: spec.adb ? nil : false)
            })
        }
    }
}

/// `{app} {device} {n:03}`: braces hold a field, and `:03` pads the number.
public enum NamePattern {
    public static let fields = ["{app}", "{device}", "{n}", "{n:03}"]

    public static func isNumbered(_ pattern: String) -> Bool { pattern.contains(/\{n(:0\d)?\}/) }

    public static func fill(_ pattern: String, app: String, device: String, number: Int) -> String {
        pattern.replacing(/\{(app|device|n)(?::0(\d))?\}/) { match in
            switch match.1 {
            case "app": return app
            case "device": return device
            default:
                let digits = String(number), width = match.2.flatMap { Int($0) } ?? 0
                return String(repeating: "0", count: max(0, width - digits.count)) + digits
            }
        }.printable().split(separator: " ").joined(separator: " ")
    }
}
